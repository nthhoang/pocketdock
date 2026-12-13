package com.pocketdock;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/** Kết nối WebSocket tới máy chủ, dùng WebSocket có sẵn trong Java. */
public final class SignalingClient implements WebSocket.Listener {
    public interface Handler {
        void onOpen();
        void onMessage(JsonObject message);
        void onClosed(String reason);
        void onError(Throwable error);
    }

    private final Handler handler;
    private final SessionCommands commands;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
    private final StringBuilder partial = new StringBuilder();
    private final AtomicBoolean ended = new AtomicBoolean();
    private final Duration responseTimeout;
    private volatile WebSocket socket;
    // Giữ nhịp với máy chủ: ping định kỳ, quá hạn không nghe gì thì coi như kết nối chết nửa vời
    private static final Duration KEEPALIVE_PERIOD = Duration.ofSeconds(8);
    private static final Duration KEEPALIVE_DEADLINE = Duration.ofSeconds(25);
    private final Duration keepalivePeriod;
    private final Duration keepaliveDeadline;
    private final LongSupplier nanoTime;
    private volatile long lastReceivedNs;
    private java.util.concurrent.ScheduledExecutorService keepalive;
    private CompletableFuture<?> handshakeTimeout;
    private CompletableFuture<Object> sendChain = CompletableFuture.completedFuture(null);

    public SignalingClient(Handler handler, SessionCommands commands) {
        this(handler, commands, Duration.ofSeconds(20));
    }

    SignalingClient(Handler handler, SessionCommands commands, Duration responseTimeout) {
        this(handler, commands, responseTimeout, KEEPALIVE_PERIOD, KEEPALIVE_DEADLINE, System::nanoTime);
    }

    SignalingClient(Handler handler, SessionCommands commands, Duration responseTimeout,
                    Duration keepalivePeriod, Duration keepaliveDeadline, LongSupplier nanoTime) {
        this.handler = handler;
        this.commands = commands;
        this.responseTimeout = responseTimeout;
        this.keepalivePeriod = keepalivePeriod;
        this.keepaliveDeadline = keepaliveDeadline;
        this.nanoTime = nanoTime;
    }

    private synchronized void startKeepalive() {
        if (keepalive != null || ended.get()) return;
        keepalive = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "signaling-keepalive");
            t.setDaemon(true);
            return t;
        });
        keepalive.scheduleWithFixedDelay(this::checkKeepalive,
                keepalivePeriod.toMillis(), keepalivePeriod.toMillis(), TimeUnit.MILLISECONDS);
    }

    void checkKeepalive() {
        if (ended.get()) return;
        long silentNs = nanoTime.getAsLong() - lastReceivedNs;
        if (silentNs > keepaliveDeadline.toNanos()) {
            fail(new TimeoutException("May chu khong tra loi trong " + keepaliveDeadline.toSeconds() + " giay"));
            return;
        }
        sendText("{\"type\":\"ping\"}");
    }

    private synchronized void stopKeepalive() {
        if (keepalive != null) keepalive.shutdownNow();
        keepalive = null;
    }

    public void connect(URI uri) {
        if (ended.get()) return;
        try {
            commands.validateServer(uri);
            http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(6)).buildAsync(uri, this)
                    .whenComplete((ws, error) -> { if (error != null) fail(error); });
        } catch (RuntimeException error) {
            fail(error);
        }
    }

    public void send(String type) {
        JsonObject object = new JsonObject();
        object.addProperty("type", type);
        send(object);
    }

    public void send(JsonObject object) {
        if (ended.get()) return;
        JsonObject copy = object.deepCopy();
        String type = copy.has("type") ? copy.get("type").getAsString() : "";
        if (type.equals("create_session") || type.equals("resume")) beginHandshake();
        try {
            commands.execute(() -> {
                if (ended.get()) return;
                try {
                    JsonObject outgoing = commands.prepare(copy, message -> {
                        if (!ended.get()) handler.onMessage(message);
                    });
                    if (outgoing != null && !ended.get()) sendText(outgoing.toString());
                } catch (Exception error) {
                    fail(error);
                }
            });
        } catch (RuntimeException error) {
            fail(error);
        }
    }

    private synchronized void sendText(String text) {
        WebSocket ws = socket;
        if (ws == null || ended.get()) return;
        sendChain = sendChain.thenCompose(v -> ended.get()
                ? CompletableFuture.completedFuture(null)
                : ws.sendText(text, true).thenApply(w -> (Object) w));
        sendChain.whenComplete((v, error) -> { if (error != null) fail(error); });
    }

    private synchronized void beginHandshake() {
        finishHandshake();
        if (ended.get()) return;
        handshakeTimeout = CompletableFuture.runAsync(
                () -> fail(new TimeoutException("May chu khong xac nhan phien trong thoi gian cho")),
                CompletableFuture.delayedExecutor(responseTimeout.toMillis(), TimeUnit.MILLISECONDS));
    }

    private synchronized void finishHandshake() {
        if (handshakeTimeout != null) handshakeTimeout.cancel(false);
        handshakeTimeout = null;
    }

    private void fail(Throwable error) {
        if (!ended.compareAndSet(false, true)) return;
        release();
        handler.onError(error);
    }

    private void release() {
        stopKeepalive();
        finishHandshake();
        WebSocket ws = socket;
        if (ws != null) ws.abort();
        http.shutdownNow();
    }

    public void close() {
        ended.set(true);
        release();
    }

    @Override public void onOpen(WebSocket webSocket) {
        socket = webSocket;
        if (ended.get()) {
            webSocket.abort();
            return;
        }
        lastReceivedNs = nanoTime.getAsLong();
        startKeepalive();
        beginHandshake();
        webSocket.request(1);
        handler.onOpen();
    }

    @Override public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        if (ended.get()) return null;
        lastReceivedNs = nanoTime.getAsLong();
        if (data.length() > 65536 - partial.length()) {
            fail(new IllegalArgumentException("Tin nhan may chu vuot qua 64 KB"));
            return null;
        }
        partial.append(data);
        if (last) {
            String text = partial.toString();
            partial.setLength(0);
            try {
                JsonObject message = JsonParser.parseString(text).getAsJsonObject();
                String type = message.has("type") ? message.get("type").getAsString() : "";
                if (type.equals("pong")) { // chỉ để giữ nhịp, không chuyển lên giao diện
                    webSocket.request(1);
                    return null;
                }
                if (type.equals("rmi_callback_failed")) {
                    handler.onMessage(message);
                    fail(new java.rmi.RemoteException("May chu khong goi duoc RMI callback. Kiem tra IP va cong callback cua desktop."));
                    return null;
                }
                if (type.equals("session_created") || type.equals("resumed")
                        || type.equals("resume_rejected") || type.equals("control_rejected")) finishHandshake();
                if (!ended.get()) handler.onMessage(message);
            } catch (RuntimeException ignored) {
                // tin nhắn hỏng thì bỏ qua
            }
        }
        webSocket.request(1);
        return null;
    }

    @Override public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        if (ended.compareAndSet(false, true)) {
            release();
            handler.onClosed(reason);
        }
        return null;
    }

    @Override public void onError(WebSocket webSocket, Throwable error) { fail(error); }
}
