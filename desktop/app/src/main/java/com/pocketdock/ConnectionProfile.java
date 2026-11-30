package com.pocketdock;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.function.BooleanSupplier;

/** Reads the running Linux server's settings; only its address is saved locally. */
record ConnectionProfile(String serverUrl, String publicUrl, Map<String, String> environment) {
    @Override public String toString() { return "ConnectionProfile[server=" + serverUrl + ", publicUrl=" + publicUrl + "]"; }
    static URI serverUri(String input) {
        try {
            String value = input.trim();
            URI uri = URI.create(value.contains("://") ? value : "http://" + value);
            if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || (uri.getPath() != null && !uri.getPath().isEmpty() && !uri.getPath().equals("/"))) {
                throw new IllegalArgumentException();
            }
            int port = uri.getPort() == -1 && uri.getScheme().equals("http") ? 8081 : uri.getPort();
            if (port == 0 || port > 65535) throw new IllegalArgumentException();
            return new URI(uri.getScheme(), null, uri.getHost(), port, null, null, null);
        } catch (Exception e) {
            throw new IllegalArgumentException("Nhập IP máy Linux, ví dụ 192.168.1.12 hoặc 192.168.1.12:8081.");
        }
    }

    static ConnectionProfile discover(String input, Map<String, String> base, BooleanSupplier cancelled) throws Exception {
        URI server = serverUri(input);
        long deadline = System.nanoTime() + Duration.ofSeconds(360).toNanos();
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            while (!cancelled.getAsBoolean()) {
                HttpRequest request = HttpRequest.newBuilder(server.resolve("/connection-info"))
                        .timeout(Duration.ofSeconds(6)).GET().build();
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) throw new IOException(
                        "Server chưa hỗ trợ kết nối tự động. Hãy chạy ./chay-server.sh bằng mã nguồn mới nhất trên Linux.");
                JsonObject info;
                try { info = JsonParser.parseString(response.body()).getAsJsonObject(); }
                catch (RuntimeException error) { throw new IOException("Địa chỉ này không trả về cấu hình PocketDock."); }
                if (!info.has("app") || !"PocketDock".equals(info.get("app").getAsString())
                        || !info.has("version") || info.get("version").getAsInt() != 1
                        || !info.has("transport") || !"rmi".equals(info.get("transport").getAsString())) {
                    throw new IOException("Cấu hình server không tương thích với phiên bản PocketDock này.");
                }
                String status = info.get("status").getAsString();
                if (status.equals("ready")) return fromInfo(server, info, base);
                if (status.equals("error")) throw new IOException(info.has("message")
                        ? info.get("message").getAsString() : "Server không bật được HTTPS.");
                if (!status.equals("starting") || System.nanoTime() > deadline)
                    throw new IOException("Server chưa tạo được HTTPS. Xem terminal trên Linux rồi thử lại.");
                Thread.sleep(1000);
            }
        }
        throw new InterruptedException("Đã hủy kết nối");
    }

    private static ConnectionProfile fromInfo(URI server, JsonObject info, Map<String, String> base) throws IOException {
        String publicUrl = info.get("publicUrl").getAsString();
        URI publicUri = URI.create(publicUrl);
        if (!"https".equals(publicUri.getScheme()) || publicUri.getHost() == null
                || publicUri.getUserInfo() != null || publicUri.getFragment() != null || publicUri.getQuery() != null)
            throw new IOException("Server chưa cung cấp địa chỉ HTTPS hợp lệ cho điện thoại.");
        int registryPort = info.get("registryPort").getAsInt();
        if (registryPort < 1 || registryPort > 65535) throw new IOException("Cổng RMI trên server không hợp lệ.");
        Map<String, String> options = new HashMap<>(base);
        options.put("POCKETDOCK_SESSION_TRANSPORT", "rmi");
        options.put("POCKETDOCK_RMI_HOST", server.getHost());
        options.put("POCKETDOCK_RMI_REGISTRY_PORT", Integer.toString(registryPort));
        // A saved environment from another network must not override automatic address selection.
        options.remove("POCKETDOCK_RMI_CALLBACK_HOST");
        options.remove("POCKETDOCK_RMI_CALLBACK_BIND");
        options.put("POCKETDOCK_RMI_CALLBACK_PORT", "1101");
        return new ConnectionProfile(server.toString(), publicUrl.replaceAll("/+$", ""), Map.copyOf(options));
    }

    static Path savedFile() { return Path.of(System.getProperty("user.home"), ".pocketdock", "connection.properties"); }

    static String loadAddress(Path file) {
        Properties saved = new Properties();
        try (var in = Files.newInputStream(file)) { saved.load(in); }
        catch (IOException ignored) { return ""; }
        return saved.getProperty("server", "");
    }

    void save(Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Properties saved = new Properties();
        saved.setProperty("server", serverUrl);
        try (var out = Files.newOutputStream(file)) { saved.store(out, "PocketDock Linux server"); }
    }
}
