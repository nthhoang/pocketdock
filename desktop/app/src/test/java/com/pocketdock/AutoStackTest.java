package com.pocketdock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AutoStackTest {

    @Test
    void nhanRaYeuCauAuto() {
        assertTrue(AutoStack.requested(new String[] {"--auto"}, Map.of()));
        assertTrue(AutoStack.requested(new String[] {}, Map.of("POCKETDOCK_AUTO", "1")));
        assertFalse(AutoStack.requested(new String[] {"--selftest"}, Map.of()));
        assertFalse(AutoStack.requested(null, Map.of()));
    }

    @Test
    void thongBaoKhiMayChuHoacDuongHamThoatBatNgo() {
        String text = AutoStack.describeFailure("Duong ham HTTPS (cloudflared)", 1);
        assertTrue(text.contains("cloudflared"));
        assertTrue(text.contains("ma 1"));
    }

    @Test
    void diaChiMangNoiBoLaIPv4RiengVaThongBaoNoiRoHanChe() {
        String ip = AutoStack.lanAddress();
        if (ip != null) assertTrue(ip.matches("(10|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\..*"), ip);
        String text = AutoStack.lanNoticeText();
        assertTrue(text.contains("HTTPS") && text.contains("webcam"));
    }

    @Test
    void docCong() {
        assertEquals(8081, AutoStack.parsePort(null, 8081));
        assertEquals(8081, AutoStack.parsePort("abc", 8081));
        assertEquals(8081, AutoStack.parsePort("70000", 8081));
        assertEquals(9000, AutoStack.parsePort(" 9000 ", 8081));
    }

    @Test
    void timThuMucMayChuHopLe(@TempDir Path dir) throws IOException {
        Path khongHopLe = Files.createDirectories(dir.resolve("a"));
        Path hopLe = Files.createDirectories(dir.resolve("b/lib"));
        Files.createDirectories(dir.resolve("b/bin"));
        Files.createFile(dir.resolve("b/bin/pocketdock-server"));
        assertEquals(dir.resolve("b").toAbsolutePath().normalize(),
                AutoStack.firstServerHome(List.of(khongHopLe, dir.resolve("b"))));
        assertNull(AutoStack.firstServerHome(List.of(khongHopLe)));
        assertNotNull(hopLe);
    }

    @Test
    void timThuMucWebCoIndexHtml(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("w1"));
        Files.createDirectories(dir.resolve("w2"));
        Files.createFile(dir.resolve("w2/index.html"));
        assertEquals(dir.resolve("w2").toAbsolutePath().normalize(),
                AutoStack.firstWebDir(List.of(dir.resolve("w1"), dir.resolve("w2"))));
        assertNull(AutoStack.firstWebDir(List.of(dir.resolve("w1"))));
    }

    /** Chạy đủ luồng với máy chủ HTTP và cloudflared giả qua launcher POSIX. */
    @Test
    void chayDuLuongVoiMayChuGiaVaCloudflaredGia(@TempDir Path dir) throws Exception {
        Assumptions.assumeFalse(SystemCheck.isWindows());

        Path home = Files.createDirectories(dir.resolve("server-gia"));
        Files.createDirectories(home.resolve("lib"));
        Files.createDirectories(home.resolve("bin"));
        Files.writeString(home.resolve("FakeServer.java"), """
                import com.sun.net.httpserver.HttpServer;
                import java.net.InetSocketAddress;

                class FakeServer {
                    public static void main(String[] args) throws Exception {
                        var address = new InetSocketAddress("localhost", Integer.parseInt(args[0]));
                        var server = HttpServer.create(address, 0);
                        server.createContext("/health", exchange -> {
                            try (exchange) {
                                exchange.sendResponseHeaders(200, -1);
                            }
                        });
                        server.start();
                    }
                }
                """);
        write(home.resolve("bin/pocketdock-server"),
                """
                #!/bin/sh
                set -eu
                cd "$(dirname "$0")/.."
                exec "$JAVA_HOME/bin/java" FakeServer.java "$PORT" > fake-server.log 2>&1
                """);
        Path cloudflared = dir.resolve("cloudflared-gia");
        write(cloudflared,
                "#!/bin/sh\n"
                + "echo 'INF Requesting new quick Tunnel on trycloudflare.com...'\n"
                + "echo 'INF |  https://demo-gia-chay-thu.trycloudflare.com  |'\n"
                + "exec sleep 300\n");
        Path web = Files.createDirectories(dir.resolve("web"));
        Files.createFile(web.resolve("index.html"));

        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        Map<String, String> env = Map.of(
                "PORT", String.valueOf(port),
                "POCKETDOCK_SERVER_HOME", home.toString(),
                "POCKETDOCK_CLOUDFLARED", cloudflared.toString(),
                "POCKETDOCK_AUTO_NO_PUBLIC_CHECK", "1",
                "WEB_DIR", web.toString());
        try {
            assertFalse(AutoStack.httpOk("http://localhost:" + port + "/health", 500));
            try {
                AutoStack.start(env);
            } catch (IOException e) {
                Path log = home.resolve("fake-server.log");
                String output = Files.exists(log) ? Files.readString(log) : "(chưa có nhật ký)";
                throw new IOException(e.getMessage() + "\nMáy chủ giả: " + output, e);
            }
            assertEquals("https://demo-gia-chay-thu.trycloudflare.com", AutoStack.override("POCKETDOCK_PUBLIC_URL"));
            assertEquals("http://localhost:" + port, AutoStack.override("POCKETDOCK_SERVER"));
            assertTrue(AutoStack.httpOk("http://localhost:" + port + "/health", 2000));
        } finally {
            AutoStack.stop();
        }
        assertNull(AutoStack.override("POCKETDOCK_PUBLIC_URL"));
        Thread.sleep(500);
        assertFalse(AutoStack.httpOk("http://localhost:" + port + "/health", 500));
    }

    private static void write(Path file, String text) throws IOException {
        Files.writeString(file, text);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
}
