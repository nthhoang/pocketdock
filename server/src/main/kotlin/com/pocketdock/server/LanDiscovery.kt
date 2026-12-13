package com.pocketdock.server

import kotlinx.serialization.json.JsonObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException

/**
 * UDP broadcast responder (inspired by KDE Connect / LocalSend) so desktop clients
 * on the same LAN can locate a running PocketDock server without typing its IP.
 */
class LanDiscovery(
    port: Int = DEFAULT_PORT,
    private val payload: () -> JsonObject,
) : AutoCloseable {
    private val socket = DatagramSocket(null).apply {
        reuseAddress = true
        broadcast = true
        bind(InetSocketAddress(port))
    }
    @Volatile private var closing = false
    private val worker = Thread(::serve, "pocketdock-udp-discovery").apply {
        isDaemon = true
        start()
    }

    val localPort: Int get() = socket.localPort

    private fun serve() {
        val buf = ByteArray(128)
        while (!closing && !socket.isClosed) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                val probe = String(packet.data, packet.offset, packet.length, Charsets.UTF_8).trim()
                if (probe != PROBE) continue
                val reply = payload().toString().toByteArray(Charsets.UTF_8)
                socket.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
            } catch (_: SocketException) {
                if (closing || socket.isClosed) return
            } catch (_: Exception) {
                // Ignore malformed packets and keep listening.
            }
        }
    }

    override fun close() {
        closing = true
        socket.close()
        worker.interrupt()
    }

    companion object {
        const val DEFAULT_PORT = 48081
        const val PROBE = "POCKETDOCK_DISCOVER_V1"
    }
}
