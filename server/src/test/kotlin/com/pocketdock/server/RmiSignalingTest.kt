package com.pocketdock.server

import com.pocketdock.rmi.LoopbackSockets
import com.pocketdock.rmi.SessionControl
import com.pocketdock.rmi.SessionTicket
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
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Exercises the actual RMI registry/stub and WebSocket endpoints against one shared coordinator. */
class RmiSignalingTest {
    private val coordinator = SessionCoordinator(SessionStore(resumeWindowMillis = 3_000), JsonArray(emptyList()))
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

    @Test
    fun rmiControlsTheSameRoomAsWebSocketWithoutGivingPhoneManagementRights() {
        val ticket = control.createSession()
        assertEquals("WAITING", control.status(ticket.sessionId(), ticket.controlToken()))
        assertFalse(control.approve(ticket.sessionId(), ticket.controlToken()))
        val (desktop, created) = attach(ticket)
        assertFalse(created.containsKey("controlToken"))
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
        phone.receive("joined")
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
    fun explicitLegacyWebSocketFlowStillWorks() {
        val desktop = ws()
        desktop.send("create_session")
        val created = desktop.receive("session_created")
        val phone = join(created)
        desktop.receive("join_request")
        desktop.send("approve")
        phone.receive("joined")
        desktop.receive("resume_info")
        desktop.send("bye")
        phone.receive("bye")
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
