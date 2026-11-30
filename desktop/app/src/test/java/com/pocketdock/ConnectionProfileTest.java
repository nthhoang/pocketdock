package com.pocketdock;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ConnectionProfileTest {
    @TempDir Path temporary;
    private static final String READY = "{\"app\":\"PocketDock\",\"version\":1,\"status\":\"ready\",\"transport\":\"rmi\","
            + "\"publicUrl\":\"https://phone.trycloudflare.com\",\"registryPort\":12099}";

    @Test void acceptsServerAddressWithoutRequiringSchemeOrPort() {
        assertEquals("http://192.168.1.12:8081", ConnectionProfile.serverUri(" 192.168.1.12 ").toString());
        assertEquals("http://linux.local:9000", ConnectionProfile.serverUri("linux.local:9000/").toString());
        assertEquals("https://server.example", ConnectionProfile.serverUri("https://server.example").toString());
        for (String invalid : new String[]{"", "file:///tmp/a", "http://user:password@host", "host/path", "host?token=x", "host:70000"})
            assertThrows(IllegalArgumentException.class, () -> ConnectionProfile.serverUri(invalid));
    }

    @Test void readsCurrentServerSettingsAndReplacesStaleCallbackEnvironment() throws Exception {
        withServer(() -> READY, address -> {
            ConnectionProfile profile = ConnectionProfile.discover(address, Map.of(
                    "POCKETDOCK_RMI_HOST", "old-server", "POCKETDOCK_SESSION_TRANSPORT", "websocket",
                    "POCKETDOCK_RMI_CALLBACK_HOST", "192.168.50.5", "POCKETDOCK_RMI_CALLBACK_BIND", "192.168.50.5"), () -> false);
            assertEquals(address, profile.serverUrl());
            assertEquals("https://phone.trycloudflare.com", profile.publicUrl());
            assertEquals("127.0.0.1", profile.environment().get("POCKETDOCK_RMI_HOST"));
            assertEquals("12099", profile.environment().get("POCKETDOCK_RMI_REGISTRY_PORT"));
            assertEquals("rmi", profile.environment().get("POCKETDOCK_SESSION_TRANSPORT"));
            assertFalse(profile.environment().containsKey("POCKETDOCK_RMI_CALLBACK_HOST"));
            assertFalse(profile.environment().containsKey("POCKETDOCK_RMI_CALLBACK_BIND"));
            Path file = temporary.resolve("connection.properties");
            profile.save(file);
            assertEquals(address, ConnectionProfile.loadAddress(file));
            assertFalse(Files.readString(file).contains("trycloudflare"), "A changing tunnel URL must be fetched again next time");
        });
    }

    @Test void waitsForHttpsToBecomeReadyWithoutAskingUserToCopyUrl() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        withServer(() -> requests.incrementAndGet() == 1 ? READY.replace("ready", "starting") : READY, address -> {
            assertEquals("https://phone.trycloudflare.com", ConnectionProfile.discover(address, Map.of(), () -> false).publicUrl());
            assertEquals(2, requests.get());
        });
    }

    @Test void rejectsUnrelatedServersAndInsecurePhoneUrls() throws Exception {
        for (String response : new String[]{"<html>Not PocketDock</html>", READY.replace("PocketDock", "Other"),
                READY.replace("https://phone", "http://phone"), READY.replace("12099", "70000")}) {
            withServer(() -> response, address -> assertThrows(Exception.class,
                    () -> ConnectionProfile.discover(address, Map.of(), () -> false)));
        }
    }

    @Test void reportsTunnelFailureAndAllowsCancellation() throws Exception {
        withServer(() -> READY.replace("ready", "error"), address -> {
            assertThrows(java.io.IOException.class, () -> ConnectionProfile.discover(address, Map.of(), () -> false));
            assertThrows(InterruptedException.class, () -> ConnectionProfile.discover(address, Map.of(), () -> true));
        });
    }

    private interface Check { void run(String address) throws Exception; }
    private void withServer(Supplier<String> body, Check check) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/connection-info", exchange -> {
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.start();
        try { check.run("http://127.0.0.1:" + server.getAddress().getPort()); }
        finally { server.stop(0); }
    }
}
