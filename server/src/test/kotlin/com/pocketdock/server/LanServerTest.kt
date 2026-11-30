package com.pocketdock.server

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

class LanServerTest {
    @Test fun publishesLanSettingsAndExistingHttpsWithoutStartingTunnel() {
        LanServer.fromEnv(mapOf("POCKETDOCK_RMI_HOST" to "192.168.1.12", "PORT" to "9000",
            "POCKETDOCK_RMI_REGISTRY_PORT" to "12099", "POCKETDOCK_RMI_SERVICE_PORT" to "12100",
            "POCKETDOCK_PUBLIC_URL" to "https://phone.example")).use { lan ->
            lan.start()
            assertEquals("192.168.1.12", lan.rmiPorts.host)
            assertEquals(9000, lan.port)
            val info = lan.connectionInfo()
            assertEquals("ready", info.getValue("status").jsonPrimitive.content)
            assertEquals(12099, info.getValue("registryPort").jsonPrimitive.int)
            assertEquals("https://phone.example", info.getValue("publicUrl").jsonPrimitive.content)
        }
    }

    @Test fun missingCloudflaredProducesActionableStatusInsteadOfEmptyQrUrl() {
        LanServer("127.0.0.1", 8081, RmiPorts(), mapOf("POCKETDOCK_CLOUDFLARED" to "missing-pocketdock-cloudflared")).use { lan ->
            assertEquals("starting", lan.connectionInfo().getValue("status").jsonPrimitive.content)
            lan.start()
            assertEquals("error", lan.connectionInfo().getValue("status").jsonPrimitive.content)
            assertTrue(lan.connectionInfo().getValue("message").jsonPrimitive.content.contains("cloudflared"))
        }
    }

    @Test fun actualHttpEndpointLetsDesktopFetchConfiguration() {
        val port = ServerSocket(0).use { it.localPort }
        LanServer("127.0.0.1", port, RmiPorts(), mapOf("POCKETDOCK_PUBLIC_URL" to "https://phone.example")).use { lan ->
            val server = embeddedServer(Netty, host = "127.0.0.1", port = port) {
                module(connectionInfo = { lan.connectionInfo() })
            }
            server.start(wait = false)
            try {
                HttpClient.newHttpClient().use { client ->
                    val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/connection-info"))
                        .timeout(Duration.ofSeconds(5)).GET().build()
                    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
                    assertEquals(200, response.statusCode())
                    val info = Json.parseToJsonElement(response.body()).jsonObject
                    assertEquals("PocketDock", info.getValue("app").jsonPrimitive.content)
                    assertEquals("rmi", info.getValue("transport").jsonPrimitive.content)
                    assertFalse(response.body().contains("controlToken"))
                }
            } finally { server.stop(0, 1000) }
        }
    }
}
