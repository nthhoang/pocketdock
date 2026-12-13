package com.pocketdock.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

class LanDiscoveryTest {
    @Test fun repliesWithServerMetadataToValidProbeAndIgnoresNoise() {
        val meta = buildJsonObject {
            put("app", "PocketDock")
            put("version", 1)
            put("name", "lab-linux")
            put("host", "192.168.1.50")
            put("httpPort", 8081)
            put("rmiPort", 1099)
        }
        LanDiscovery(port = 0) { meta }.use { discovery ->
            DatagramSocket().use { client ->
                client.soTimeout = 250
                val target = InetAddress.getLoopbackAddress()

                val noise = "UNKNOWN_PACKET".toByteArray(Charsets.UTF_8)
                client.send(DatagramPacket(noise, noise.size, target, discovery.localPort))
                assertThrows(SocketTimeoutException::class.java) {
                    client.receive(DatagramPacket(ByteArray(256), 256))
                }

                client.soTimeout = 1000
                val probe = LanDiscovery.PROBE.toByteArray(Charsets.UTF_8)
                client.send(DatagramPacket(probe, probe.size, target, discovery.localPort))

                val reply = DatagramPacket(ByteArray(512), 512)
                client.receive(reply)
                val parsed = Json.parseToJsonElement(
                    String(reply.data, reply.offset, reply.length, Charsets.UTF_8)
                ).jsonObject
                assertEquals("PocketDock", parsed.getValue("app").jsonPrimitive.content)
                assertEquals("lab-linux", parsed.getValue("name").jsonPrimitive.content)
                assertEquals("192.168.1.50", parsed.getValue("host").jsonPrimitive.content)
                assertEquals(8081, parsed.getValue("httpPort").jsonPrimitive.int)
                assertEquals(1099, parsed.getValue("rmiPort").jsonPrimitive.int)
            }
        }
    }
}
