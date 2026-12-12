package com.pocketdock.server

import com.pocketdock.rmi.LoopbackSockets
import com.pocketdock.rmi.SessionControl
import com.pocketdock.rmi.SessionTicket
import com.pocketdock.rmi.SessionCallback
import com.pocketdock.rmi.EndpointSockets
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import kotlinx.serialization.json.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.rmi.registry.LocateRegistry
import java.rmi.server.UnicastRemoteObject
import java.rmi.RemoteException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch

/** Exercises the actual RMI registry/stub and WebSocket endpoints against one shared coordinator. */
class RmiSignalingTest {
    private val iceServers = iceServersFromEnv(mapOf(
        "STUN_URLS" to "stun:stun.example.test",
        "TURN_URLS" to "turn:relay.example.test",
        "TURN_USERNAME" to "test-user",
        "TURN_CREDENTIAL" to "test-credential",
    ))
    private val coordinator = SessionCoordinator(SessionStore(resumeWindowMillis = 3_000), iceServers)
    private val httpPort = freePort()
    private val ports = RmiPorts(freePort(), freePort())
    private val server = embeddedServer(Netty, port = httpPort, host = "127.0.0.1") {
        install(WebSockets)
        routing { coordinator.install(this) }
    }
    private lateinit var rmi: RmiServer
    private lateinit var control: SessionControl
    private val clients = mutableListOf<Ws>()

    @BeforeEach
    fun start() {
        server.start(wait = false)
        rmi = RmiServer(coordinator, ports)
        control = LocateRegistry.getRegistry("127.0.0.1", ports.registry, LoopbackSockets())
            .lookup(SessionControl.BINDING) as SessionControl
    }

    @AfterEach
    fun stop() {
        clients.forEach { it.close() }
        rmi.close()
        server.stop(0, 1_000)
        coordinator.close()
    }

    private fun ws(): Ws = Ws(httpPort).also { clients.add(it) }
    private fun attach(ticket: SessionTicket): Pair<Ws, JsonObject> {
        val desktop = ws()
        desktop.send("attach_session", "sessionId" to ticket.sessionId(), "controlToken" to ticket.controlToken())
        return desktop to desktop.receive("session_created")
    }
    private fun join(created: JsonObject): Ws {
        val phone = ws()
        phone.send("join", "sessionId" to created.text("sessionId"), "token" to created.text("token"))
        phone.receive("waiting_approval")
        return phone
    }

    private class Callback : SessionCallback, AutoCloseable {
        val states = LinkedBlockingQueue<String>()
        val joins = LinkedBlockingQueue<String>()
        var onState: (String) -> Unit = {}
        var onJoin: () -> Unit = {}
        private var exported = false
        fun export(host: String = "127.0.0.1"): SessionCallback {
            val sockets = EndpointSockets(host, host)
            val stub = UnicastRemoteObject.exportObject(this, 0, sockets, sockets) as SessionCallback
            exported = true
            return stub
        }
        override fun onJoinRequested(sessionId: String, device: String) {
            onJoin()
            joins.add(device)
        }
        override fun onStateChanged(sessionId: String, state: String) {
            onState(state)
            states.add(state)
        }
        override fun close() {
            if (exported) { UnicastRemoteObject.unexportObject(this, true); exported = false }
        }
    }

    @Test
    fun joinAndStateChangesUseActualRmiCallbackAndAllowReentrantCalls() {
        val ticket = control.createSession()
        Callback().use { callback ->
            callback.onState = { state ->
                if (state == "WAITING") assertEquals("WAITING", control.status(ticket.sessionId(), ticket.controlToken()))
            }
            control.registerCallback(ticket.sessionId(), ticket.controlToken(), callback.export())
            assertEquals("WAITING", callback.states.poll(2, TimeUnit.SECONDS))
            val (desktop, created) = attach(ticket)
            val phone = join(created)
            assertEquals("Thiết bị không rõ", callback.joins.poll(2, TimeUnit.SECONDS))
            assertEquals("PENDING_APPROVAL", callback.states.poll(2, TimeUnit.SECONDS))
            // The WS receive helper fails on unexpected messages: no duplicate join_request is sent there.
            desktop.send("ping")
            desktop.receive("pong")
            assertTrue(control.approve(ticket.sessionId(), ticket.controlToken()))
            phone.receive("joined")
            desktop.receive("resume_info")
            assertEquals("CONNECTED", callback.states.poll(2, TimeUnit.SECONDS))
            control.endSession(ticket.sessionId(), ticket.controlToken())
            phone.receive("bye")
            assertEquals("ENDED", callback.states.poll(2, TimeUnit.SECONDS))
        }
    }

    @Test
    fun callbackRegistrationRequiresManagementToken() {
        val ticket = control.createSession()
        Callback().use { callback ->
            val stub = callback.export()
            assertThrows(Exception::class.java) { control.registerCallback(ticket.sessionId(), "wrong", stub) }
            assertTrue(callback.states.isEmpty())
            control.endSession(ticket.sessionId(), ticket.controlToken())
        }
    }

    @Test
    fun disconnectedCallbackEndsRoomAndReportsFailureInsteadOfLeavingPhoneWaiting() {
        val ticket = control.createSession()
        Callback().use { callback ->
            control.registerCallback(ticket.sessionId(), ticket.controlToken(), callback.export())
            val (desktop, created) = attach(ticket)
            callback.close()
            val phone = join(created)
            desktop.receive("rmi_callback_failed")
            assertEquals("rmi_callback_failed", phone.receive("bye").text("reason"))
            assertThrows(Exception::class.java) { control.status(ticket.sessionId(), ticket.controlToken()) }
        }
    }

    @Test
    fun slowOrReplacedCallbackCannotBlockManagementOrDeleteReplacementRegistration() {
        val ticket = control.createSession()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        Callback().use { old -> Callback().use { replacement ->
            old.onJoin = {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                throw RemoteException("old callback failed")
            }
            control.registerCallback(ticket.sessionId(), ticket.controlToken(), old.export())
            val (desktop, created) = attach(ticket)
            val phone = join(created)
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS))
                assertEquals("PENDING_APPROVAL", control.status(ticket.sessionId(), ticket.controlToken()))
                control.registerCallback(ticket.sessionId(), ticket.controlToken(), replacement.export())
                release.countDown()
                assertTrue(control.approve(ticket.sessionId(), ticket.controlToken()))
                phone.receive("joined")
                desktop.receive("resume_info")
                assertEquals("PENDING_APPROVAL", replacement.states.poll(2, TimeUnit.SECONDS))
                assertEquals("CONNECTED", replacement.states.poll(2, TimeUnit.SECONDS))
                assertEquals("CONNECTED", control.status(ticket.sessionId(), ticket.controlToken()))
                control.endSession(ticket.sessionId(), ticket.controlToken())
                phone.receive("bye")
            } finally { release.countDown() }
        } }
    }

    @Test
    fun registryServiceAndCallbackCanUseANonLoopbackAddress() {
        val address = Collections.list(NetworkInterface.getNetworkInterfaces())
            .flatMap { Collections.list(it.inetAddresses) }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && it.isSiteLocalAddress }
        org.junit.jupiter.api.Assumptions.assumeTrue(address != null, "No LAN IPv4 interface available")
        val host = address!!.hostAddress
        val networkPorts = RmiPorts(freePort(), freePort(), host, host)
        RmiServer(coordinator, networkPorts).use {
            val network = LocateRegistry.getRegistry(host, networkPorts.registry, EndpointSockets(host, host))
                .lookup(SessionControl.BINDING) as SessionControl
            val ticket = network.createSession()
            Callback().use { callback ->
                network.registerCallback(ticket.sessionId(), ticket.controlToken(), callback.export(host))
                assertEquals("WAITING", callback.states.poll(2, TimeUnit.SECONDS))
                assertEquals("WAITING", network.status(ticket.sessionId(), ticket.controlToken()))
                network.endSession(ticket.sessionId(), ticket.controlToken())
                assertEquals("ENDED", callback.states.poll(2, TimeUnit.SECONDS))
            }
        }
    }

    @Test
    fun rmiControlsTheSameRoomAsWebSocketWithoutGivingPhoneManagementRights() {
        val ticket = control.createSession()
        assertEquals("WAITING", control.status(ticket.sessionId(), ticket.controlToken()))
        assertFalse(control.approve(ticket.sessionId(), ticket.controlToken()))
        val (desktop, created) = attach(ticket)
        assertFalse(created.containsKey("controlToken"))
        assertEquals(iceServers, created["iceServers"])
        assertNotEquals(ticket.controlToken(), created.text("token"))
        assertThrows(Exception::class.java) { control.status(ticket.sessionId(), created.text("token")) }
        assertThrows(Exception::class.java) { control.endSession(ticket.sessionId(), "wrong") }
        val phone = join(created)
        desktop.receive("join_request")
        // A legacy management command must not bypass RMI for a managed room.
        desktop.send("approve")
        desktop.send("ping")
        desktop.receive("pong")
        assertEquals("PENDING_APPROVAL", control.status(ticket.sessionId(), ticket.controlToken()))
        assertTrue(control.approve(ticket.sessionId(), ticket.controlToken()))
        assertEquals(iceServers, phone.receive("joined")["iceServers"])
        desktop.receive("resume_info")
        desktop.send("offer", "sdp" to "test-offer")
        assertEquals("test-offer", phone.receive("offer").text("sdp"))
        control.endSession(ticket.sessionId(), ticket.controlToken())
        phone.receive("bye")
        assertThrows(Exception::class.java) { control.status(ticket.sessionId(), ticket.controlToken()) }
        // The same desktop socket can attach a replacement after ending the previous room.
        val next = control.createSession()
        desktop.send("attach_session", "sessionId" to next.sessionId(), "controlToken" to next.controlToken())
        assertEquals(next.sessionId(), desktop.receive("session_created").text("sessionId"))
    }

    @Test
    fun rmiRejectNotifiesPhoneAndInvalidatesControlToken() {
        val ticket = control.createSession()
        val (desktop, created) = attach(ticket)
        val phone = join(created)
        desktop.receive("join_request")
        control.reject(ticket.sessionId(), ticket.controlToken())
        phone.receive("rejected")
        assertThrows(Exception::class.java) { control.approve(ticket.sessionId(), ticket.controlToken()) }
    }

    @Test
    fun qrTokenCannotAttachAsDesktop() {
        val ticket = control.createSession()
        val (desktop, created) = attach(ticket)
        val impostor = ws()
        impostor.send("attach_session", "sessionId" to ticket.sessionId(), "controlToken" to created.text("token"))
        impostor.receive("control_rejected")
        desktop.send("ping")
        desktop.receive("pong")
        assertEquals("WAITING", control.status(ticket.sessionId(), ticket.controlToken()))
    }

    @Test
    fun rmiOwnershipSurvivesDesktopWebSocketResume() {
        val ticket = control.createSession()
        val (desktop, created) = attach(ticket)
        val phone = join(created)
        desktop.receive("join_request")
        assertTrue(control.approve(ticket.sessionId(), ticket.controlToken()))
        phone.receive("joined")
        val resumeToken = desktop.receive("resume_info").text("resumeToken")
        desktop.close()
        phone.receive("desktop_away")
        val replacement = ws()
        replacement.send("resume", "role" to "desktop", "sessionId" to ticket.sessionId(), "resumeToken" to resumeToken)
        val resumed = replacement.receive("resumed")
        assertNotEquals(resumeToken, resumed.text("resumeToken"))
        phone.receive("desktop_back")
        assertEquals("CONNECTED", control.status(ticket.sessionId(), ticket.controlToken()))
        control.endSession(ticket.sessionId(), ticket.controlToken())
        phone.receive("bye")
    }

    @Test
    fun repeatedPhoneResumeDoesNotAccumulateAwayTimers() {
        val ticket = control.createSession()
        val (desktop, created) = attach(ticket)
        var phone = join(created)
        desktop.receive("join_request")
        assertTrue(control.approve(ticket.sessionId(), ticket.controlToken()))
        var token = phone.receive("joined").text("resumeToken")
        desktop.receive("resume_info")
        repeat(15) {
            phone.close()
            desktop.receive("device_away")
            phone = ws()
            phone.send("resume", "role" to "phone", "sessionId" to ticket.sessionId(), "resumeToken" to token)
            token = phone.receive("resumed").text("resumeToken")
            desktop.receive("device_back")
            assertTrue(coordinator.backgroundTaskCount() <= 1, "Resume must cancel the old away timer")
        }
        control.endSession(ticket.sessionId(), ticket.controlToken())
        phone.receive("bye")
    }

    @Test
    fun explicitLegacyWebSocketFlowStillWorks() {
        val desktop = ws()
        desktop.send("create_session")
        val created = desktop.receive("session_created")
        val expectedIceServers = Json.parseToJsonElement("""[{"urls":["stun:stun.example.test"]}]""")
        assertEquals(expectedIceServers, created["iceServers"])
        val phone = join(created)
        desktop.receive("join_request")
        desktop.send("approve")
        assertEquals(expectedIceServers, phone.receive("joined")["iceServers"])
        desktop.receive("resume_info")
        desktop.send("bye")
        phone.receive("bye")
    }

    @Test
    fun onlyTheApprovedPhoneCanAskItsDesktopToRestartWebRtc() {
        val ticket = control.createSession()
        val (desktop, created) = attach(ticket)
        val phone = join(created)
        desktop.receive("join_request")

        phone.send("restart_request")
        phone.send("ping")
        phone.receive("pong")
        desktop.send("ping")
        desktop.receive("pong")

        assertTrue(control.approve(ticket.sessionId(), ticket.controlToken()))
        phone.receive("joined")
        desktop.receive("resume_info")
        desktop.send("restart_request")
        desktop.send("ping")
        desktop.receive("pong")

        phone.send("restart_request")
        desktop.receive("restart_request")
        desktop.send("restart")
        desktop.send("offer", "sdp" to "new-offer")
        phone.receive("restart")
        assertEquals("new-offer", phone.receive("offer").text("sdp"))
        assertEquals("CONNECTED", control.status(ticket.sessionId(), ticket.controlToken()))
    }

    @Test
    fun leavingFromThePhoneEndsTheRoomWithoutWaitingForResume() {
        val ticket = control.createSession()
        val (desktop, created) = attach(ticket)
        val phone = join(created)
        desktop.receive("join_request")
        assertTrue(control.approve(ticket.sessionId(), ticket.controlToken()))
        val resumeToken = phone.receive("joined").text("resumeToken")
        desktop.receive("resume_info")

        phone.send("leave")
        desktop.receive("device_left")
        assertEquals("phone_left", phone.receive("bye").text("reason"))
        val returning = ws()
        returning.send("resume", "role" to "phone", "sessionId" to ticket.sessionId(), "resumeToken" to resumeToken)
        assertEquals("not_found", returning.receive("resume_rejected").text("reason"))

        val replacement = control.createSession()
        desktop.send("attach_session", "sessionId" to replacement.sessionId(), "controlToken" to replacement.controlToken())
        assertEquals(replacement.sessionId(), desktop.receive("session_created").text("sessionId"))
    }

    @Test
    fun rejectedExpiredJoinStillNotifiesDesktopToRefreshQr() {
        val clock = java.util.concurrent.atomic.AtomicLong()
        withStore(SessionStore(clock = clock::get, ttlMillis = 1_500)) { _, port ->
            Ws(port).use { desktop ->
                desktop.send("create_session")
                val created = desktop.receive("session_created")
                clock.set(1_500)
                Ws(port).use { phone ->
                    phone.send("join", "sessionId" to created.text("sessionId"), "token" to created.text("token"))
                    assertEquals("expired", phone.receive("join_rejected").text("reason"))
                    desktop.receive("session_expired")
                }
            }
        }
    }

    @Test
    fun delayedAttachReportsRemainingQrLifetime() {
        val clock = java.util.concurrent.atomic.AtomicLong()
        withStore(SessionStore(clock = clock::get)) { local, port ->
            val ticket = kotlinx.coroutines.runBlocking { local.createManaged() }
            clock.set(119_000)
            Ws(port).use { desktop ->
                desktop.send("attach_session", "sessionId" to ticket.sessionId(), "controlToken" to ticket.controlToken())
                assertEquals(1, desktop.receive("session_created")["expiresInSec"]!!.jsonPrimitive.int)
            }
        }
    }

    @Test
    fun expiredTicketCannotAttachEvenBeforeExpiryJobRuns() {
        val clock = java.util.concurrent.atomic.AtomicLong()
        withStore(SessionStore(clock = clock::get)) { local, port ->
            val ticket = kotlinx.coroutines.runBlocking { local.createManaged() }
            clock.set(120_000)
            Ws(port).use { desktop ->
                desktop.send("attach_session", "sessionId" to ticket.sessionId(), "controlToken" to ticket.controlToken())
                desktop.receive("control_rejected")
            }
        }
    }

    private fun withStore(store: SessionStore, block: (SessionCoordinator, Int) -> Unit) {
        val local = SessionCoordinator(store, JsonArray(emptyList()))
        val port = freePort()
        val http = embeddedServer(Netty, port = port, host = "127.0.0.1") {
            install(WebSockets)
            routing { local.install(this) }
        }
        try {
            http.start(wait = false)
            block(local, port)
        } finally {
            http.stop(0, 1_000)
            local.close()
        }
    }

    private class Ws(port: Int) : WebSocket.Listener, AutoCloseable {
        private val messages = LinkedBlockingQueue<JsonObject>()
        private val partial = StringBuilder()
        private val client = HttpClient.newHttpClient()
        private val socket = client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5))
            .buildAsync(URI("ws://127.0.0.1:$port/ws"), this).get(5, TimeUnit.SECONDS)
        override fun onOpen(webSocket: WebSocket) { webSocket.request(1) }
        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): java.util.concurrent.CompletionStage<*>? {
            partial.append(data)
            if (last) {
                messages.add(Json.parseToJsonElement(partial.toString()).jsonObject)
                partial.setLength(0)
            }
            webSocket.request(1)
            return null
        }
        fun send(type: String, vararg fields: Pair<String, String>) {
            val message = buildJsonObject {
                put("type", type)
                fields.forEach { (key, value) -> put(key, value) }
            }
            socket.sendText(message.toString(), true).get(5, TimeUnit.SECONDS)
        }
        fun receive(type: String): JsonObject {
            val message = messages.poll(5, TimeUnit.SECONDS) ?: fail("No $type message")
            assertEquals(type, message.text("type"), message.toString())
            return message
        }
        override fun close() { socket.abort(); client.close() }
    }
    companion object {
        private fun freePort(): Int = ServerSocket(0).use { it.localPort }
        private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content
    }
}
