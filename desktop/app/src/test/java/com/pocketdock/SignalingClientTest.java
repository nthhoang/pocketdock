package com.pocketdock;

import com.google.gson.JsonObject;
import com.pocketdock.rmi.SessionControl;
import com.pocketdock.rmi.SessionTicket;
import java.io.IOException;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SignalingClientTest {
    @Test void oversizedFragmentedMessageIsRejectedBeforeBufferCanGrowWithoutLimit() {
        Handler handler = new Handler();
        Socket socket = new Socket();
        try (SessionCommands commands = new SessionCommands(new Control())) {
            SignalingClient client = new SignalingClient(handler, commands);
            try {
                client.onOpen(socket);
                client.onText(socket, "a".repeat(32768), false);
                client.onText(socket, "a".repeat(32769), false);
                assertEquals(1, handler.errors);
                assertTrue(socket.aborted);
            } finally { client.close(); }
        }
    }

    @Test void failedSendReportsOneErrorAndStopsOldConnection() throws Exception {
        Handler handler = new Handler();
        Socket socket = new Socket();
        socket.sendFailure = new IOException("send failed");
        try (SessionCommands commands = new SessionCommands(new Control())) {
            SignalingClient client = new SignalingClient(handler, commands);
            try {
                client.onOpen(socket);
                client.send(message("offer"));
                assertTrue(handler.terminal.await(2, TimeUnit.SECONDS), "Send failure was lost");
                client.onError(socket, new IOException("later callback"));
                client.onClose(socket, 1006, "late close");
                assertEquals(1, handler.errors);
                assertEquals(0, handler.closes);
                assertTrue(socket.aborted);
            } finally { client.close(); }
        }
    }

    @Test void duplicateCloseAndErrorCallbacksHaveOnlyOneTerminalEvent() {
        Handler handler = new Handler();
        Socket socket = new Socket();
        try (SessionCommands commands = new SessionCommands(new Control())) {
            SignalingClient client = new SignalingClient(handler, commands);
            try {
                client.onOpen(socket);
                client.onClose(socket, 1006, "closed");
                client.onError(socket, new IOException("late error"));
                client.onClose(socket, 1006, "closed again");
                assertEquals(1, handler.closes);
                assertEquals(0, handler.errors);
            } finally { client.close(); }
        }
    }

    @Test void openSocketWithoutSessionReplyTimesOutAndReleasesResources() throws Exception {
        Handler handler = new Handler();
        Socket socket = new Socket();
        try (SessionCommands commands = new SessionCommands(new Control())) {
            SignalingClient client = new SignalingClient(handler, commands, java.time.Duration.ofMillis(100));
            try {
                client.onOpen(socket);
                assertTrue(handler.terminal.await(2, TimeUnit.SECONDS));
                assertEquals(1, handler.errors);
                assertTrue(socket.aborted);
            } finally { client.close(); }
        }
    }

    @Test void sessionReplyCancelsHandshakeTimeout() throws Exception {
        Handler handler = new Handler();
        Socket socket = new Socket();
        try (SessionCommands commands = new SessionCommands(new Control())) {
            SignalingClient client = new SignalingClient(handler, commands, java.time.Duration.ofMillis(200));
            try {
                client.onOpen(socket);
                client.onText(socket, "{\"type\":\"resumed\"}", true);
                assertFalse(handler.terminal.await(350, TimeUnit.MILLISECONDS));
                assertFalse(socket.aborted);
            } finally { client.close(); }
        }
    }

    @Test void callbackFailureTellsUiThatRoomWasDeletedBeforeReportingConnectionError() {
        Handler handler = new Handler();
        Socket socket = new Socket();
        try (SessionCommands commands = new SessionCommands(new Control())) {
            SignalingClient client = new SignalingClient(handler, commands);
            try {
                client.onOpen(socket);
                client.onText(socket, "{\"type\":\"rmi_callback_failed\"}", true);
                assertEquals("rmi_callback_failed", handler.lastMessage);
                assertEquals(1, handler.errors);
                assertTrue(socket.aborted);
            } finally { client.close(); }
        }
    }

    @Test void silentServerIsDetectedByKeepalive() {
        Handler handler = new Handler();
        Socket socket = new Socket();
        AtomicLong clock = new AtomicLong();
        try (SessionCommands commands = new SessionCommands(new Control())) {
            SignalingClient client = new SignalingClient(handler, commands, Duration.ofSeconds(30),
                    Duration.ofHours(1), Duration.ofSeconds(25), clock::get);
            try {
                client.onOpen(socket);
                clock.set(Duration.ofSeconds(8).toNanos());
                client.checkKeepalive();
                assertEquals(java.util.List.of("{\"type\":\"ping\"}"), socket.sentTexts);
                assertFalse(socket.aborted);

                clock.set(Duration.ofSeconds(26).toNanos());
                client.checkKeepalive();
                assertEquals(1, handler.errors);
                assertTrue(socket.aborted);
            } finally { client.close(); }
        }
    }

    @Test void pongRenewsKeepaliveDeadlineWithoutNotifyingUi() {
        Handler handler = new Handler();
        Socket socket = new Socket();
        AtomicLong clock = new AtomicLong();
        try (SessionCommands commands = new SessionCommands(new Control())) {
            SignalingClient client = new SignalingClient(handler, commands, Duration.ofSeconds(30),
                    Duration.ofHours(1), Duration.ofSeconds(25), clock::get);
            try {
                client.onOpen(socket);
                clock.set(Duration.ofSeconds(20).toNanos());
                client.onText(socket, "{\"type\":\"pong\"}", true);

                clock.set(Duration.ofSeconds(32).toNanos());
                client.checkKeepalive();
                assertEquals(0, handler.errors);
                assertFalse(socket.aborted);
                assertNull(handler.lastMessage);

                clock.set(Duration.ofSeconds(46).toNanos());
                client.checkKeepalive();
                assertEquals(1, handler.errors);
                assertTrue(socket.aborted);
            } finally { client.close(); }
        }
    }

    private static JsonObject message(String type) {
        JsonObject m = new JsonObject(); m.addProperty("type", type); return m;
    }
    static class Handler implements SignalingClient.Handler {
        final CountDownLatch terminal = new CountDownLatch(1);
        volatile int errors;
        volatile int closes;
        volatile String lastMessage;
        @Override public void onOpen() {}
        @Override public void onMessage(JsonObject m) { lastMessage = m.get("type").getAsString(); }
        @Override public void onClosed(String reason) { closes++; terminal.countDown(); }
        @Override public void onError(Throwable error) { errors++; terminal.countDown(); }
    }
    static class Control implements SessionControl {
        @Override public void registerCallback(String id, String token, com.pocketdock.rmi.SessionCallback callback) {}
        @Override public SessionTicket createSession() { return new SessionTicket("id", "owner"); }
        @Override public boolean approve(String id, String token) { return true; }
        @Override public void reject(String id, String token) {}
        @Override public void endSession(String id, String token) {}
        @Override public String status(String id, String token) { return "WAITING"; }
    }
    static class Socket implements WebSocket {
        volatile boolean aborted;
        Throwable sendFailure;
        final java.util.List<String> sentTexts = new java.util.concurrent.CopyOnWriteArrayList<>();
        @Override public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            sentTexts.add(data.toString());
            return sendFailure == null ? CompletableFuture.completedFuture(this) : CompletableFuture.failedFuture(sendFailure);
        }
        @Override public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) { return CompletableFuture.completedFuture(this); }
        @Override public CompletableFuture<WebSocket> sendPing(ByteBuffer data) { return CompletableFuture.completedFuture(this); }
        @Override public CompletableFuture<WebSocket> sendPong(ByteBuffer data) { return CompletableFuture.completedFuture(this); }
        @Override public CompletableFuture<WebSocket> sendClose(int code, String reason) { return CompletableFuture.completedFuture(this); }
        @Override public void request(long n) {}
        @Override public String getSubprotocol() { return ""; }
        @Override public boolean isOutputClosed() { return aborted; }
        @Override public boolean isInputClosed() { return aborted; }
        @Override public void abort() { aborted = true; }
    }
}
