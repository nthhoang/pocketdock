package com.pocketdock.server

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Collections
import java.util.concurrent.TimeUnit

/** Starts HTTPS alongside the server and publishes connection settings for the desktop launcher. */
class LanServer(
    val host: String,
    val port: Int,
    val rmiPorts: RmiPorts,
    private val environment: Map<String, String> = System.getenv(),
) : AutoCloseable {
    @Volatile private var publicUrl: String? = environment["POCKETDOCK_PUBLIC_URL"]
    @Volatile private var error: String? = null
    @Volatile private var closing = false
    @Volatile private var tunnel: Process? = null
    @Volatile private var pendingUrl: String? = null
    @Volatile private var readiness: Thread? = null
    @Volatile private var retry: Thread? = null
    @Volatile private var discovery: LanDiscovery? = null
    private var attempts = 0

    fun connectionInfo() = buildJsonObject {
        put("app", "PocketDock")
        put("version", 1)
        put("status", if (error != null) "error" else if (publicUrl == null) "starting" else "ready")
        put("transport", "rmi")
        put("registryPort", rmiPorts.registry)
        put("servicePort", rmiPorts.service)
        put("publicUrl", publicUrl ?: "")
        error?.let { put("message", it) }
    }

    fun discoveryInfo() = buildJsonObject {
        put("app", "PocketDock")
        put("version", 1)
        put("name", runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("PocketDock"))
        put("host", host)
        put("httpPort", port)
        put("rmiPort", rmiPorts.registry)
    }

    @Synchronized fun start() {
        if (closing) return
        startDiscovery()
        println("\nPocketDock server: http://$host:$port")
        println("Tren Windows: mo PocketDock, nhap $host${if (port == 8081) "" else ":$port"} va bam Ket noi.")
        if (publicUrl != null) {
            println("HTTPS: $publicUrl")
            return
        }
        try {
            attempts++
            val process = ProcessBuilder(environment["POCKETDOCK_CLOUDFLARED"] ?: "cloudflared",
                "tunnel", "--url", "http://127.0.0.1:$port").redirectErrorStream(true).start()
            tunnel = process
            val log = Path.of("ketqua", "duong-ham.log")
            Files.createDirectories(log.parent)
            Thread({
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            Files.writeString(log, "$line\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                            val found = Regex("https://(?!api\\.)[a-z0-9-]+\\.trycloudflare\\.com").find(line)?.value
                            if (found != null && pendingUrl != found) {
                                pendingUrl = found
                                println("Dang cho DNS/HTTPS san sang (co the mat 1-2 phut)...")
                                readiness = Thread({ verifyHttps(found) }, "lan-https-ready")
                                    .apply { isDaemon = true; start() }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // The process stream is closed during shutdown.
                } finally {
                    if (!closing) {
                        publicUrl = null
                        pendingUrl = null
                        process.destroy()
                        if (attempts < 3) {
                            error = null
                            println("Cloudflared chua san sang. Tu thu lai sau 60 giay (${attempts}/3); khong can chay lai lenh.")
                            retry = Thread({
                                try { Thread.sleep(60_000) } catch (_: InterruptedException) { return@Thread }
                                if (!closing) start()
                            }, "lan-cloudflared-retry").apply { isDaemon = true; start() }
                        } else {
                            error = "Khong tao duoc HTTPS sau 3 lan. Kiem tra Internet va server/ketqua/duong-ham.log."
                            System.err.println(error)
                        }
                    }
                }
            }, "lan-cloudflared").apply { isDaemon = true; start() }
        } catch (e: Exception) {
            tunnel?.destroy()
            error = "Khong bat duoc cloudflared: ${e.message}"
            System.err.println(error)
        }
    }

    private fun verifyHttps(url: String) {
        val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build()
        try {
            val deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos()
            while (!closing && pendingUrl == url && tunnel?.isAlive == true && System.nanoTime() < deadline) {
                try {
                    val request = HttpRequest.newBuilder(URI("$url/health")).timeout(Duration.ofSeconds(5)).GET().build()
                    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
                    if (response.statusCode() == 200 && response.body() == "ok" && !closing && tunnel?.isAlive == true) {
                        publicUrl = url
                        println("HTTPS da san sang. Windows tu lay dia chi nay: $url")
                        return
                    }
                } catch (_: Exception) { }
                if (closing) return
                try { Thread.sleep(2000) } catch (_: InterruptedException) { return }
            }
            if (!closing && pendingUrl == url && tunnel?.isAlive == true) {
                error = "HTTPS chua truy cap duoc sau 2 phut. Kiem tra Internet/DNS tren Linux roi khoi dong lai server."
                System.err.println(error)
            }
        } finally { client.shutdownNow() }
    }

    private fun startDiscovery() {
        if (discovery != null) return
        val raw = environment["POCKETDOCK_DISCOVERY_PORT"]?.trim()
        if (raw.equals("off", ignoreCase = true)) return
        val udpPort = raw?.toIntOrNull() ?: LanDiscovery.DEFAULT_PORT
        try {
            discovery = LanDiscovery(udpPort, ::discoveryInfo)
            println("UDP LAN discovery dang lang nghe cong ${discovery?.localPort}")
        } catch (e: Exception) {
            System.err.println("Khong bat duoc UDP LAN discovery tren cong $udpPort: ${e.message}")
        }
    }

    @Synchronized override fun close() {
        closing = true
        discovery?.close()
        discovery = null
        retry?.interrupt()
        readiness?.interrupt()
        tunnel?.let {
            it.destroy()
            if (!it.waitFor(3, TimeUnit.SECONDS)) it.destroyForcibly()
        }
    }

    companion object {
        fun fromEnv(environment: Map<String, String> = System.getenv()): LanServer {
            val host = environment["POCKETDOCK_RMI_HOST"] ?: detectHost()
            return LanServer(host, environment["PORT"]?.toInt() ?: 8081,
                RmiPorts(environment["POCKETDOCK_RMI_REGISTRY_PORT"]?.toInt() ?: 1099,
                    environment["POCKETDOCK_RMI_SERVICE_PORT"]?.toInt() ?: 1100,
                    host, environment["POCKETDOCK_RMI_BIND"] ?: host), environment)
        }

        private fun detectHost(): String {
            // connect() selects the default route; no UDP packet is sent.
            try {
                DatagramSocket().use {
                    it.connect(InetAddress.getByName("1.1.1.1"), 53)
                    val address = it.localAddress
                    if (address is Inet4Address && !address.isAnyLocalAddress && !address.isLoopbackAddress)
                        return address.hostAddress
                }
            } catch (_: Exception) { }
            return Collections.list(NetworkInterface.getNetworkInterfaces())
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .flatMap { Collections.list(it.inetAddresses) }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
                ?: throw IllegalStateException("Khong tim thay IP LAN. Dat POCKETDOCK_RMI_HOST bang IP may Linux.")
        }
    }
}
