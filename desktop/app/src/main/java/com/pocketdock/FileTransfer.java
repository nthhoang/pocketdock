package com.pocketdock;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bidirectional P2P chunked file transfer over a dedicated WebRTC DataChannel.
 * Uses 16 KB binary chunks, bufferedAmount backpressure, and streaming SHA-256 integrity verification.
 */
final class FileTransfer {
    static final int CHUNK_SIZE = 16 * 1024;
    static final long MAX_FILE_BYTES = 50L * 1024 * 1024;
    static final long HIGH_WATER_MARK = 256 * 1024;
    static final long LOW_WATER_MARK = 64 * 1024;
    private static final long BACKPRESSURE_TIMEOUT_MS = 15_000;

    interface Transport {
        boolean isOpen();
        long bufferedAmount();
        void sendText(String json) throws Exception;
        void sendBinary(byte[] data, int length) throws Exception;
    }

    interface Callbacks {
        void onProgress(String text);
        void onComplete(Path savedFile, String summary);
        void onError(String message);
    }

    private static final class Incoming {
        final String id;
        final String name;
        final long size;
        final String expectedSha256;
        final Path partFile;
        final OutputStream out;
        final MessageDigest sha;
        final long startedNs;
        long received;
        long lastUiNs;

        Incoming(String id, String name, long size, String expectedSha256, Path partFile) throws IOException {
            this.id = id;
            this.name = name;
            this.size = size;
            this.expectedSha256 = expectedSha256;
            this.partFile = partFile;
            this.out = Files.newOutputStream(partFile);
            this.sha = newSha256();
            this.startedNs = System.nanoTime();
        }
    }

    private final Path inboxDir;
    private final Transport transport;
    private final Callbacks callbacks;
    private final Object rxLock = new Object();
    private final Object bufferMonitor = new Object();
    private final AtomicBoolean sending = new AtomicBoolean();
    private volatile boolean closed;
    private Incoming incoming;
    private volatile String activeSendId;
    private volatile String activeSendName;
    private volatile long activeSendSize;
    private volatile long activeSendStartNs;

    FileTransfer(Path inboxDir, Transport transport, Callbacks callbacks) {
        this.inboxDir = inboxDir;
        this.transport = transport;
        this.callbacks = callbacks;
    }

    static Path defaultInboxDir() {
        return Path.of(System.getProperty("user.home"), "Downloads", "PocketDock");
    }

    void onBufferedAmountChange() {
        synchronized (bufferMonitor) {
            bufferMonitor.notifyAll();
        }
    }

    void onTextMessage(String text) {
        if (closed || text == null || text.isBlank()) return;
        JsonObject msg;
        try {
            msg = JsonParser.parseString(text).getAsJsonObject();
        } catch (RuntimeException ignored) {
            return;
        }
        String type = str(msg, "t");
        switch (type) {
            case "file-start" -> startIncoming(msg);
            case "file-cancel" -> abortIncoming("Thiết bị đã hủy truyền tệp.");
            case "file-ack" -> handleAck(msg);
            default -> { }
        }
    }

    private void startIncoming(JsonObject msg) {
        String id = str(msg, "id");
        String name = sanitizeName(str(msg, "name"));
        long size = msg.has("size") ? msg.get("size").getAsLong() : -1;
        String expectedSha = str(msg, "sha256").toLowerCase(Locale.ROOT);
        if (id.isEmpty() || size < 0 || size > MAX_FILE_BYTES) {
            sendAck(id, false, "", "Kích thước tệp vượt giới hạn " + formatBytes(MAX_FILE_BYTES));
            callbacks.onError("Từ chối tệp không hợp lệ hoặc quá " + formatBytes(MAX_FILE_BYTES) + ".");
            return;
        }
        synchronized (rxLock) {
            cleanupIncomingLocked();
            try {
                Files.createDirectories(inboxDir);
                Path part = Files.createTempFile(inboxDir, "pd-", ".part");
                incoming = new Incoming(id, name, size, expectedSha, part);
                callbacks.onProgress("Đang nhận " + name + " (" + formatBytes(size) + ")…");
                if (size == 0) finalizeIncomingLocked();
            } catch (IOException e) {
                cleanupIncomingLocked();
                sendAck(id, false, "", "Không tạo được tệp nhận");
                callbacks.onError("Không lưu được tệp nhận: " + e.getMessage());
            }
        }
    }

    void onBinaryChunk(byte[] data) {
        if (closed || data == null || data.length == 0) return;
        synchronized (rxLock) {
            Incoming rx = incoming;
            if (rx == null) return;
            if (rx.received + data.length > rx.size) {
                String id = rx.id;
                cleanupIncomingLocked();
                sendAck(id, false, "", "Vượt quá kích thước khai báo");
                callbacks.onError("Tệp nhận bị vượt kích thước khai báo.");
                return;
            }
            try {
                rx.out.write(data);
                rx.sha.update(data);
                rx.received += data.length;
                long now = System.nanoTime();
                if (rx.received < rx.size && now - rx.lastUiNs > 150_000_000L) {
                    rx.lastUiNs = now;
                    int pct = (int) Math.min(99, (rx.received * 100L) / Math.max(1, rx.size));
                    callbacks.onProgress("Đang nhận " + rx.name + ": " + pct + "% ("
                            + formatBytes(rx.received) + " / " + formatBytes(rx.size) + ")");
                }
                if (rx.received == rx.size) {
                    finalizeIncomingLocked();
                }
            } catch (IOException e) {
                String id = rx.id;
                cleanupIncomingLocked();
                sendAck(id, false, "", "Lỗi ghi tệp");
                callbacks.onError("Lỗi khi ghi tệp: " + e.getMessage());
            }
        }
    }

    private void finalizeIncomingLocked() {
        Incoming rx = incoming;
        incoming = null;
        if (rx == null) return;
        try {
            rx.out.close();
            String actualSha = hex(rx.sha.digest());
            if (!rx.expectedSha256.isEmpty() && !rx.expectedSha256.equalsIgnoreCase(actualSha)) {
                Files.deleteIfExists(rx.partFile);
                sendAck(rx.id, false, actualSha, "Sai mã kiểm tra SHA-256");
                callbacks.onError("Lỗi toàn vẹn SHA-256 cho " + rx.name + " (tệp đã bị hủy).");
                return;
            }
            Path dest = uniqueTarget(inboxDir, rx.name);
            Files.move(rx.partFile, dest, StandardCopyOption.REPLACE_EXISTING);
            long elapsedMs = Math.max(1, (System.nanoTime() - rx.startedNs) / 1_000_000L);
            sendAck(rx.id, true, actualSha, null);
            String summary = "Đã nhận " + dest.getFileName() + " (" + formatBytes(rx.size)
                    + ", " + formatRate(rx.size, elapsedMs) + ", SHA-256 "
                    + (rx.expectedSha256.isEmpty() ? shortHash(actualSha) : "khớp") + ")";
            EventLog.add("File P2P: " + summary + " -> " + dest);
            callbacks.onComplete(dest, summary);
        } catch (IOException e) {
            quietDelete(rx.partFile);
            sendAck(rx.id, false, "", "Không hoàn tất được tệp");
            callbacks.onError("Không lưu được tệp: " + e.getMessage());
        }
    }

    private void handleAck(JsonObject msg) {
        String id = str(msg, "id");
        if (id.isEmpty() || !id.equals(activeSendId)) return;
        boolean ok = msg.has("ok") && msg.get("ok").getAsBoolean();
        String name = activeSendName != null ? activeSendName : "tệp";
        long size = activeSendSize;
        long elapsedMs = Math.max(1, (System.nanoTime() - activeSendStartNs) / 1_000_000L);
        activeSendId = null;
        if (ok) {
            String sha = str(msg, "sha256");
            String summary = "Đã gửi " + name + " (" + formatBytes(size) + ", "
                    + formatRate(size, elapsedMs) + ", SHA-256 " + (sha.isEmpty() ? "OK" : "khớp") + ")";
            EventLog.add("File P2P: " + summary);
            callbacks.onProgress(summary);
        } else {
            String err = str(msg, "error");
            callbacks.onError("Thiết bị báo lỗi nhận " + name + (err.isEmpty() ? "." : ": " + err));
        }
    }

    /** Sends a local file to the remote peer. Run off the UI and WebRTC signaling threads. */
    void sendFile(Path file) {
        if (closed || !transport.isOpen()) {
            callbacks.onError("Kênh truyền tệp P2P chưa mở.");
            return;
        }
        if (!sending.compareAndSet(false, true)) {
            callbacks.onError("Đang có một tệp khác được gửi, hãy chờ xong.");
            return;
        }
        String id = UUID.randomUUID().toString().substring(0, 8);
        try {
            if (!Files.isRegularFile(file)) {
                callbacks.onError("Không đọc được tệp đã chọn.");
                return;
            }
            long size = Files.size(file);
            if (size > MAX_FILE_BYTES) {
                callbacks.onError("Tệp vượt giới hạn " + formatBytes(MAX_FILE_BYTES) + ".");
                return;
            }
            String name = sanitizeName(file.getFileName().toString());
            callbacks.onProgress("Đang tính mã kiểm tra SHA-256 cho " + name + "…");
            String sha256 = sha256(file);

            activeSendId = id;
            activeSendName = name;
            activeSendSize = size;
            activeSendStartNs = System.nanoTime();

            JsonObject start = new JsonObject();
            start.addProperty("t", "file-start");
            start.addProperty("id", id);
            start.addProperty("name", name);
            start.addProperty("size", size);
            start.addProperty("sha256", sha256);
            transport.sendText(start.toString());

            byte[] buf = new byte[CHUNK_SIZE];
            long sent = 0;
            long lastUiNs = 0;
            try (InputStream in = Files.newInputStream(file)) {
                int read;
                while ((read = in.read(buf)) != -1) {
                    if (closed || !transport.isOpen()) {
                        callbacks.onError("Mất kết nối trong lúc gửi " + name + ".");
                        return;
                    }
                    waitForBackpressure();
                    transport.sendBinary(buf, read);
                    sent += read;
                    long now = System.nanoTime();
                    if (now - lastUiNs > 150_000_000L || sent == size) {
                        lastUiNs = now;
                        int pct = size == 0 ? 100 : (int) ((sent * 100L) / size);
                        callbacks.onProgress("Đang gửi " + name + ": " + pct + "% ("
                                + formatBytes(sent) + " / " + formatBytes(size) + ")");
                    }
                }
            }
            callbacks.onProgress("Đã gửi đủ " + name + ", đang chờ xác nhận SHA-256…");
        } catch (Exception e) {
            sendCancel(id);
            callbacks.onError("Lỗi khi gửi tệp: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        } finally {
            sending.set(false);
        }
    }

    private void waitForBackpressure() throws InterruptedException, IOException {
        if (transport.bufferedAmount() <= HIGH_WATER_MARK) return;
        long deadline = System.nanoTime() + BACKPRESSURE_TIMEOUT_MS * 1_000_000L;
        synchronized (bufferMonitor) {
            while (!closed && transport.isOpen() && transport.bufferedAmount() > LOW_WATER_MARK) {
                long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0) throw new IOException("Hết thời gian chờ bộ đệm mạng giải phóng");
                bufferMonitor.wait(Math.min(remainingMs, 100L));
            }
        }
    }

    private void sendAck(String id, boolean ok, String sha256, String error) {
        if (closed || !transport.isOpen() || id == null || id.isEmpty()) return;
        JsonObject ack = new JsonObject();
        ack.addProperty("t", "file-ack");
        ack.addProperty("id", id);
        ack.addProperty("ok", ok);
        if (sha256 != null && !sha256.isEmpty()) ack.addProperty("sha256", sha256);
        if (error != null && !error.isEmpty()) ack.addProperty("error", error);
        try { transport.sendText(ack.toString()); } catch (Exception ignored) { }
    }

    private void sendCancel(String id) {
        if (closed || !transport.isOpen()) return;
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "file-cancel");
        msg.addProperty("id", id);
        try { transport.sendText(msg.toString()); } catch (Exception ignored) { }
    }

    private void abortIncoming(String reason) {
        synchronized (rxLock) {
            if (incoming == null) return;
            cleanupIncomingLocked();
        }
        callbacks.onError(reason);
    }

    private void cleanupIncomingLocked() {
        Incoming rx = incoming;
        incoming = null;
        if (rx == null) return;
        try { rx.out.close(); } catch (IOException ignored) { }
        quietDelete(rx.partFile);
    }

    void close() {
        closed = true;
        synchronized (rxLock) {
            cleanupIncomingLocked();
        }
        synchronized (bufferMonitor) {
            bufferMonitor.notifyAll();
        }
    }

    // ---------- pure helpers ----------

    static String sanitizeName(String raw) {
        if (raw == null || raw.isBlank()) return "tep-pocketdock";
        String base = raw.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        StringBuilder clean = new StringBuilder(base.length());
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (c < 0x20 || c == 0x7f || c == ':' || c == '*' || c == '?' || c == '"'
                    || c == '<' || c == '>' || c == '|') {
                clean.append('_');
            } else {
                clean.append(c);
            }
        }
        String name = clean.toString().trim();
        while (name.startsWith(".")) name = name.substring(1).trim();
        if (name.isEmpty() || name.equals("..")) return "tep-pocketdock";
        return name.length() > 120 ? name.substring(0, 120) : name;
    }

    static Path uniqueTarget(Path dir, String name) {
        Path candidate = dir.resolve(name);
        if (!Files.exists(candidate)) return candidate;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 10_000; i++) {
            Path next = dir.resolve(stem + " (" + i + ")" + ext);
            if (!Files.exists(next)) return next;
        }
        return dir.resolve(stem + "-" + System.currentTimeMillis() + ext);
    }

    static String sha256(Path file) throws IOException {
        MessageDigest md = newSha256();
        byte[] buf = new byte[CHUNK_SIZE];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buf)) != -1) md.update(buf, 0, read);
        }
        return hex(md.digest());
    }

    static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return sb.toString();
    }

    static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    private static String formatRate(long bytes, long elapsedMs) {
        double bps = bytes * 1000.0 / Math.max(1, elapsedMs);
        if (bps < 1024 * 1024) return String.format(Locale.ROOT, "%.0f KB/s", bps / 1024.0);
        return String.format(Locale.ROOT, "%.2f MB/s", bps / (1024.0 * 1024.0));
    }

    private static String shortHash(String sha) {
        return sha.length() >= 8 ? sha.substring(0, 8) : sha;
    }

    private static MessageDigest newSha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static String str(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : "";
    }

    private static void quietDelete(Path p) {
        if (p != null) {
            try { Files.deleteIfExists(p); } catch (IOException ignored) { }
        }
    }
}
