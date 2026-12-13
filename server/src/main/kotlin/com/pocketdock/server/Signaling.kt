package com.pocketdock.server

import io.ktor.server.routing.Route
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import com.pocketdock.rmi.SessionTicket
import com.pocketdock.rmi.SessionCallback
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.cancel
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

private val json = Json { ignoreUnknownKeys = true }

private class Room(val session: SessionStore.Session, val controlToken: String? = null) {
    var callback: CallbackDelivery? = null
    var waitingExpiry: Job? = null
    val awayExpiries = java.util.EnumMap<SessionStore.Role, Job>(SessionStore.Role::class.java)
    fun cancelTimers() {
        waitingExpiry?.cancel()
        waitingExpiry = null
        awayExpiries.values.forEach { it.cancel() }
        awayExpiries.clear()
    }
    // Một bên đang tạm vắng thì trường tương ứng là null
    @Volatile
    var desktop: ClientSocket? = null

    @Volatile
    var phone: ClientSocket? = null
}

private sealed interface Outbound {
    data class Text(val text: String) : Outbound
    data class Close(val reason: String) : Outbound
}

/** Hàng đợi gửi ra theo từng kết nối để gửi/đóng WebSocket không giữ khóa chung của coordinator. */
private class ClientSocket(private val session: WebSocketSession) {
    private val queue = Channel<Outbound>(64)

    fun sendMsg(text: String) {
        enqueue(Outbound.Text(text))
    }

    fun closeQuietly(reason: String) {
        enqueue(Outbound.Close(reason))
        queue.close()
    }

    private fun enqueue(item: Outbound) {
        val result = queue.trySend(item)
        if (result.isFailure && !result.isClosed) {
            queue.cancel()
            session.cancel("WebSocket outbound queue is full")
        }
    }

    fun finish() {
        queue.close()
    }

    suspend fun pump() {
        try {
            for (item in queue) {
                when (item) {
                    is Outbound.Text -> {
                        val sent = withTimeoutOrNull(5_000) {
                            session.send(Frame.Text(item.text))
                        }
                        if (sent == null) {
                            session.cancel("WebSocket send timed out")
                            return
                        }
                    }
                    is Outbound.Close -> {
                        val closed = withTimeoutOrNull(2_000) {
                            session.close(CloseReason(CloseReason.Codes.NORMAL, item.reason))
                        }
                        if (closed == null) session.cancel("WebSocket close timed out")
                        break
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            session.cancel("WebSocket writer failed")
        } finally {
            queue.cancel()
        }
    }
}

private data class CallbackEvent(val state: String? = null, val device: String? = null)

private class CallbackDelivery(val remote: SessionCallback) {
    val events = Channel<CallbackEvent>(32)
    @Volatile var active = true
    fun discard() { active = false; events.cancel() }
}

private fun parse(text: String): JsonObject? =
    try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (e: Exception) {
        null
    }

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun msg(type: String, vararg fields: Pair<String, Any?>): String = buildJsonObject {
    put("type", type)
    for ((key, value) in fields) {
        when (value) {
            null -> put(key, JsonNull)
            is JsonElement -> put(key, value)
            is Boolean -> put(key, value)
            is Number -> put(key, value)
            else -> put(key, value.toString())
        }
    }
}.toString()

internal fun resolveClientKey(remoteHost: String, cfConnectingIp: String?, forwardedFor: String?): String {
    val loopback = remoteHost == "127.0.0.1" || remoteHost == "::1"
        || remoteHost == "0:0:0:0:0:0:0:1" || remoteHost.equals("localhost", ignoreCase = true)
    if (!loopback) return remoteHost
    val header = cfConnectingIp?.trim()?.takeIf { it.isNotEmpty() }
        ?: forwardedFor?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }
    return header ?: remoteHost
}

class SessionCoordinator(
    private val store: SessionStore,
    private val iceServers: JsonArray,
    private val maxRooms: Int = 64,
) : AutoCloseable {
    private val mutex = Mutex()
    private val legacyIceServers = stunOnly(iceServers)
    private class Connection(val self: ClientSocket, val clientKey: String) {
        var myRoom: Room? = null
        var joinedRoom: Room? = null
    }
    private val rooms = ConcurrentHashMap<String, Room>()
    private val windowSec = store.resumeWindowMillis / 1000
    // Việc đếm giờ giữ phòng phải sống lâu hơn kết nối WebSocket của bên vừa rời
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var closed = false

    init {
        scope.launch {
            while (isActive) { delay(30_000); store.pruneFailures() }
        }
    }

    internal fun backgroundTaskCount(): Int = scope.coroutineContext[Job]!!.children.count { it.isActive }

    private fun forgetRoom(room: Room) {
        rooms.remove(room.session.id, room)
        store.remove(room.session.id)
        room.cancelTimers()
        room.callback?.events?.close()
        room.callback = null
        room.desktop = null
        room.phone = null
    }

    // Network calls never run under the session mutex. One queue preserves each desktop's event order.
    private fun emit(room: Room, event: CallbackEvent) {
        val delivery = room.callback ?: return
        if (delivery.events.trySend(event).isFailure) callbackFailed(room, delivery)
    }

    private fun callbackFailed(room: Room, delivery: CallbackDelivery) {
        scope.launch {
            mutex.withLock {
                if (rooms[room.session.id] !== room || room.callback !== delivery) return@withLock
                delivery.discard()
                // Khi máy tính đã tạm vắng trong phiên đang kết nối (ví dụ rớt mạng LAN), lỗi gọi ngược
                // DESKTOP_AWAY là bình thường: giữ nguyên phòng trong cửa sổ 90 giây để máy tính đăng ký lại
                // callback khi nối lại.
                if (room.desktop == null && room.session.state == SessionStore.State.CONNECTED) {
                    room.callback = null
                    return@withLock
                }
                room.desktop?.sendMsg(msg("rmi_callback_failed"))
                dropRoom(room, "rmi_callback_failed")
            }
        }
    }

    suspend fun registerCallback(id: String, token: String, callback: SessionCallback) {
        val state = mutex.withLock {
            (authenticatedRoom(id, token) ?: throw SecurityException("Invalid session credentials")).session.state.name
        }
        // Confirm the server can reach the exported desktop object before the desktop displays a QR.
        withContext(Dispatchers.IO) { callback.onStateChanged(id, state) }
        mutex.withLock {
            val room = authenticatedRoom(id, token) ?: throw SecurityException("Invalid session credentials")
            room.callback?.discard()
            val delivery = CallbackDelivery(callback)
            room.callback = delivery
            scope.launch(Dispatchers.IO) {
                try {
                    for (event in delivery.events) {
                        if (!delivery.active) break
                        if (event.device != null) callback.onJoinRequested(id, event.device)
                        else callback.onStateChanged(id, requireNotNull(event.state))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    callbackFailed(room, delivery)
                }
            }
            if (room.session.state.name != state) emit(room, CallbackEvent(state = room.session.state.name))
        }
    }

    private fun dropRoom(room: Room, reason: String) {
        val phone = room.phone
        room.session.state = SessionStore.State.EXPIRED
        emit(room, CallbackEvent(state = "ENDED"))
        forgetRoom(room)
        phone?.let {
            it.sendMsg(msg("bye", "reason" to reason))
            it.closeQuietly(reason)
        }
    }

    // Hết thời gian giữ phòng mà bên vắng mặt chưa quay lại thì xóa phòng và báo bên còn lại
    private fun scheduleAwayExpiry(room: Room, role: SessionStore.Role) {
        room.awayExpiries.remove(role)?.cancel()
        room.awayExpiries[role] = scope.launch {
            delay(store.resumeWindowMillis + 1_000)
            mutex.withLock {
                if (rooms[room.session.id] !== room) return@withLock
                if (!store.expireAway(room.session.id, role)) return@withLock
                room.awayExpiries.remove(role)
                val desktop = room.desktop
                val phone = room.phone
                room.session.state = SessionStore.State.EXPIRED
                emit(room, CallbackEvent(state = "EXPIRED"))
                forgetRoom(room)
                if (role == SessionStore.Role.PHONE) {
                    desktop?.sendMsg(msg("device_left"))
                } else {
                    phone?.let {
                        it.sendMsg(msg("bye", "reason" to "desktop_timeout"))
                        it.closeQuietly("desktop_timeout")
                    }
                }
            }
        }
    }

    private fun scheduleWaitingExpiry(room: Room) {
        room.waitingExpiry?.cancel()
        room.waitingExpiry = scope.launch {
            delay(store.ttlMillis)
            mutex.withLock {
                if (rooms[room.session.id] !== room) return@withLock
                room.waitingExpiry = null
                // join có thể đã đánh dấu EXPIRED trước khi tác vụ đếm giờ lấy được khóa.
                if (store.expireIfWaiting(room.session.id) || room.session.state == SessionStore.State.EXPIRED) {
                    emit(room, CallbackEvent(state = "EXPIRED"))
                    if (room.desktop == null) dropRoom(room, "expired")
                    else room.desktop?.sendMsg(msg("session_expired"))
                }
            }
        }
    }

    private fun authenticatedRoom(id: String?, token: String?): Room? {
        val room = id?.let { rooms[it] } ?: return null
        val expected = room.controlToken ?: return null
        return if (token != null && MessageDigest.isEqual(expected.toByteArray(), token.toByteArray())) room else null
    }

    suspend fun createManaged(): SessionTicket = mutex.withLock {
        check(!closed) { "Session coordinator is closed" }
        check(rooms.size < maxRooms) { "Too many active sessions" }
        val session = store.create()
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val controlToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val room = Room(session, controlToken)
        rooms[session.id] = room
        scheduleWaitingExpiry(room)
        SessionTicket(session.id, controlToken)
    }

    suspend fun manage(id: String?, token: String?, action: String): String = mutex.withLock {
        val room = authenticatedRoom(id, token) ?: throw SecurityException("Invalid session credentials")
        when (action) {
            "approve" -> if (!approveRoom(room)) return@withLock "INVALID_STATE"
            "reject" -> rejectRoom(room)
            "end" -> dropRoom(room, "desktop_disconnect")
            "status" -> {}
            else -> throw IllegalArgumentException("Unknown action")
        }
        room.session.state.name
    }

    private fun roomIceServers(room: Room): JsonArray =
        if (room.controlToken == null) legacyIceServers else iceServers

    private fun approveRoom(room: Room): Boolean {
        if (room.desktop == null || room.phone == null || !store.approve(room.session.id)) return false
        room.waitingExpiry?.cancel()
        room.waitingExpiry = null
        room.phone?.sendMsg(msg("joined", "iceServers" to roomIceServers(room),
            "resumeToken" to store.resumeToken(room.session.id, SessionStore.Role.PHONE),
            "resumeWindowSec" to windowSec))
        room.desktop?.sendMsg(msg("resume_info",
            "resumeToken" to store.resumeToken(room.session.id, SessionStore.Role.DESKTOP),
            "resumeWindowSec" to windowSec))
        emit(room, CallbackEvent(state = "CONNECTED"))
        return true
    }

    private fun rejectRoom(room: Room) {
        val phone = room.phone
        emit(room, CallbackEvent(state = "REJECTED"))
        store.reject(room.session.id)
        forgetRoom(room)
        phone?.let { it.sendMsg(msg("rejected")); it.closeQuietly("rejected") }
    }

    fun install(route: Route) {
        route.webSocket("/ws") {
            val client = ClientSocket(this)
            val sender = launch { client.pump() }
            val connection = Connection(
                client,
                resolveClientKey(
                    call.request.local.remoteHost,
                    call.request.headers["CF-Connecting-IP"],
                    call.request.headers["X-Forwarded-For"],
                ),
            )
            try {
                for (frame in incoming) {
                    if (frame !is Frame.Text) continue
                    val m = parse(frame.readText()) ?: continue
                    if (!mutex.withLock { process(connection, m) }) break
                }
            } finally {
                withContext(NonCancellable) {
                    mutex.withLock { disconnected(connection) }
                    client.finish()
                    withTimeoutOrNull(1_500) { sender.join() }
                    sender.cancel()
                }
            }
        }
    }

    private fun process(connection: Connection, m: JsonObject): Boolean = with(connection) {
        val self = connection.self
        // All events and RMI commands share the coordinator mutex; network writes run on each socket's sender.
        fun sendMsg(text: String) = self.sendMsg(text)
        fun closeQuietly(reason: String) = self.closeQuietly(reason)
        when (m.str("type")) {
            "create_session" -> {
                if (joinedRoom != null) return@with true
                myRoom?.let { dropRoom(it, "new_session") }
                myRoom = null
                if (rooms.size >= maxRooms) {
                    sendMsg(msg("control_rejected"))
                    closeQuietly("too_many_sessions")
                    return@with false
                }
                val session = store.create()
                val room = Room(session)
                room.desktop = self
                rooms[session.id] = room
                myRoom = room
                sendMsg(
                    msg(
                        "session_created",
                        "sessionId" to session.id,
                        "token" to session.token,
                        "expiresInSec" to store.ttlMillis / 1000,
                        "iceServers" to legacyIceServers,
                    )
                )
                scheduleWaitingExpiry(room)
            }

            "attach_session" -> {
                if (joinedRoom != null || myRoom?.let { rooms[it.session.id] === it } == true) return@with true
                val room = authenticatedRoom(m.str("sessionId"), m.str("controlToken"))
                val remaining = room?.let { store.remainingTtlMillis(it.session.id) } ?: 0
                if (room == null || room.desktop != null || room.session.state != SessionStore.State.WAITING || remaining <= 0) {
                    sendMsg(msg("control_rejected"))
                    return@with false
                }
                room.desktop = self
                myRoom = room
                sendMsg(msg("session_created", "sessionId" to room.session.id,
                    "token" to room.session.token, "expiresInSec" to (remaining + 999) / 1000,
                    "iceServers" to iceServers))
            }

            "join" -> {
                if (myRoom != null || joinedRoom != null) return@with true
                val result = store.join(m.str("sessionId"), m.str("token"), clientKey)
                val session = when (result) {
                    is SessionStore.JoinResult.Failed -> {
                        sendMsg(msg("join_rejected", "reason" to result.error.name.lowercase()))
                        closeQuietly("join_rejected")
                        return@with false
                    }
                    is SessionStore.JoinResult.Ok -> result.session
                }
                val room = rooms[session.id]
                if (room == null) {
                    sendMsg(msg("join_rejected", "reason" to "not_found"))
                    closeQuietly("join_rejected")
                    return@with false
                }
                room.phone = self
                room.waitingExpiry?.cancel()
                room.waitingExpiry = null
                joinedRoom = room
                val device = (m.str("deviceInfo") ?: "Thiết bị không rõ").take(60)
                sendMsg(msg("waiting_approval"))
                if (room.callback != null) {
                    emit(room, CallbackEvent(device = device))
                    emit(room, CallbackEvent(state = "PENDING_APPROVAL"))
                } else {
                    room.desktop?.sendMsg(msg("join_request", "device" to device))
                }
            }

            "approve" -> {
                val room = myRoom ?: return@with true
                if (room.desktop !== self) return@with true
                if (room.controlToken == null) approveRoom(room)
            }

            "reject" -> {
                val room = myRoom ?: return@with true
                if (room.controlToken == null && room.desktop === self) {
                    rejectRoom(room)
                    myRoom = null
                }
            }

            // Nối lại phòng sau khi tạm vắng, bằng mã tiếp tục được cấp lúc bấm Cho phép
            "resume" -> {
                if (myRoom != null || joinedRoom != null) return@with true
                val role = when (m.str("role")) {
                    "desktop" -> SessionStore.Role.DESKTOP
                    else -> SessionStore.Role.PHONE
                }
                when (val result = store.resume(m.str("sessionId"), role, m.str("resumeToken"), clientKey)) {
                    is SessionStore.ResumeResult.Failed -> {
                        sendMsg(msg("resume_rejected", "reason" to result.error.name.lowercase()))
                        closeQuietly("resume_rejected")
                        return@with false
                    }
                    is SessionStore.ResumeResult.Ok -> {
                        val room = rooms[result.session.id]
                        if (room == null) {
                            sendMsg(msg("resume_rejected", "reason" to "not_found"))
                            closeQuietly("resume_rejected")
                            return@with false
                        }
                        room.awayExpiries.remove(role)?.cancel()
                        if (role == SessionStore.Role.PHONE) {
                            val old = room.phone
                            room.phone = self
                            joinedRoom = room
                            val device = (m.str("deviceInfo") ?: "Thiết bị không rõ").take(60)
                            sendMsg(
                                msg(
                                    "resumed",
                                    "role" to "phone",
                                    "iceServers" to roomIceServers(room),
                                    "resumeToken" to result.newToken,
                                    "resumeWindowSec" to windowSec,
                                )
                            )
                            room.desktop?.sendMsg(msg("device_back", "device" to device))
                            emit(room, CallbackEvent(state = "PHONE_BACK"))
                            if (old != null && old !== self) old.closeQuietly("replaced")
                        } else {
                            val old = room.desktop
                            room.desktop = self
                            myRoom = room
                            sendMsg(
                                msg(
                                    "resumed",
                                    "role" to "desktop",
                                    "iceServers" to roomIceServers(room),
                                    "resumeToken" to result.newToken,
                                    "resumeWindowSec" to windowSec,
                                    "phonePresent" to (room.phone != null),
                                )
                            )
                            room.phone?.sendMsg(msg("desktop_back"))
                            emit(room, CallbackEvent(state = "DESKTOP_BACK"))
                            if (old != null && old !== self) old.closeQuietly("replaced")
                        }
                    }
                }
            }

            // Chuyển tiếp thông tin nối. Chỉ làm khi máy tính đã bấm Cho phép,
            // và chỉ chuyển các trường cần thiết, không chuyển nguyên văn tin nhận được.
            "offer" -> {
                val room = myRoom ?: return@with true
                if (room.desktop !== self) return@with true
                if (room.session.state != SessionStore.State.CONNECTED) return@with true
                val sdp = m.str("sdp") ?: return@with true
                room.phone?.sendMsg(msg("offer", "sdp" to sdp))
            }

            "answer" -> {
                val room = joinedRoom ?: return@with true
                if (room.phone !== self) return@with true
                if (room.session.state != SessionStore.State.CONNECTED) return@with true
                val sdp = m.str("sdp") ?: return@with true
                room.desktop?.sendMsg(msg("answer", "sdp" to sdp))
            }

            "ice" -> {
                val room = myRoom ?: joinedRoom ?: return@with true
                if (room.session.state != SessionStore.State.CONNECTED) return@with true
                if (myRoom != null && room.desktop !== self) return@with true
                if (myRoom == null && room.phone !== self) return@with true
                val candidate = m.str("candidate") ?: return@with true
                val out = msg(
                    "ice",
                    "candidate" to candidate,
                    "sdpMid" to m.str("sdpMid"),
                    "sdpMLineIndex" to (m["sdpMLineIndex"] as? JsonPrimitive)?.intOrNull,
                )
                val target = if (myRoom != null) room.phone else room.desktop
                target?.sendMsg(out)
            }

            // Máy tính muốn dựng lại kết nối trực tiếp: báo điện thoại tạo kết nối mới
            "restart" -> {
                val room = myRoom ?: return@with true
                if (room.desktop !== self) return@with true
                if (room.session.state != SessionStore.State.CONNECTED) return@with true
                room.phone?.sendMsg(msg("restart"))
            }

            // Điện thoại báo kết nối trực tiếp thất bại trong khi WebSocket vẫn mở: chuyển cho máy tính dựng lại
            "restart_request" -> {
                val room = joinedRoom ?: return@with true
                if (room.phone !== self) return@with true
                if (room.session.state != SessionStore.State.CONNECTED) return@with true
                room.desktop?.sendMsg(msg("restart_request"))
            }

            // Điện thoại hỏi thăm định kỳ để biết đường truyền tới máy chủ còn sống không
            "ping" -> sendMsg(msg("pong"))

            "leave" -> {
                val room = joinedRoom ?: return@with true
                if (room.phone !== self || room.session.state != SessionStore.State.CONNECTED) return@with true
                val desktop = room.desktop
                dropRoom(room, "phone_left")
                desktop?.sendMsg(msg("device_left"))
                return@with false
            }

            "bye" -> {
                myRoom?.let {
                    if (it.controlToken == null && it.desktop === self) {
                        dropRoom(it, "desktop_disconnect")
                        myRoom = null
                    }
                }
            }

            else -> {}
        }
        true
    }

    private fun disconnected(connection: Connection) = with(connection) {
        val self = connection.self
        myRoom?.let { room ->
            if (rooms[room.session.id] === room && room.desktop === self) {
                if (room.session.state == SessionStore.State.CONNECTED &&
                    store.markAway(room.session.id, SessionStore.Role.DESKTOP)
                ) {
                    room.desktop = null
                    emit(room, CallbackEvent(state = "DESKTOP_AWAY"))
                    room.phone?.sendMsg(msg("desktop_away", "resumeWindowSec" to windowSec))
                    scheduleAwayExpiry(room, SessionStore.Role.DESKTOP)
                } else {
                    dropRoom(room, "desktop_left")
                }
            }
        }
        joinedRoom?.let { room ->
            if (rooms[room.session.id] === room && room.phone === self) {
                if (room.session.state == SessionStore.State.CONNECTED &&
                    store.markAway(room.session.id, SessionStore.Role.PHONE)
                ) {
                    room.phone = null
                    emit(room, CallbackEvent(state = "PHONE_AWAY"))
                    room.desktop?.sendMsg(msg("device_away", "resumeWindowSec" to windowSec))
                    scheduleAwayExpiry(room, SessionStore.Role.PHONE)
                } else {
                    val desktop = room.desktop
                    emit(room, CallbackEvent(state = "ENDED"))
                    forgetRoom(room)
                    desktop?.sendMsg(msg("device_left"))
                }
            }
        }
    }

    override fun close() {
        scope.cancel()
        runBlocking {
            mutex.withLock {
                closed = true
                rooms.values.toList().forEach { room -> room.callback?.discard(); forgetRoom(room) }
            }
        }
    }
}
