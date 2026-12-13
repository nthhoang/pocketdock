package com.pocketdock;

import com.google.gson.JsonObject;
import com.pocketdock.rmi.SessionControl;
import com.pocketdock.rmi.SessionTicket;
import java.io.IOException;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.*;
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

    @Test void silentServerIsDetectedByKeepaliveAndPongKeepsConnectionAlive() throws Exception {
        Handler silent = new Handler();
        Socket silentSocket = new Socket();
        try (SessionCommands commands = new SessionCommands(new Control())) {
            SignalingClient client = new SignalingClient(silent, commands, java.time.Duration.ofSeconds(30),
                    java.time.Duration.ofMillis(20), java.time.Duration.ofMillis(150));
            try {
                client.onOpen(silentSocket);
                assertTrue(silent.terminal.await(2, TimeUnit.SECONDS), "Server im lang phai bi coi la chet");
                assertEquals(1, silent.errors);
                assertTrue(silentSocket.aborted);
                assertTrue(silentSocket.sentTexts.stream().anyMatch(t -> t.contains("\"ping\"")));
            } finally { client.close(); }
        }

        Handler alive = new Handler();
        Socket aliveSocket = new Socket();
        try (SessionCommands commands = new SessionCommands(new Control())) {
            SignalingClient client = new SignalingClient(alive, commands, java.time.Duration.ofSeconds(30),
                    java.time.Duration.ofMillis(50), java.time.Duration.ofMillis(500));
            try {
                client.onOpen(aliveSocket);
                for (int i = 0; i < 10; i++) {
                    Thread.sleep(75);
                    client.onText(aliveSocket, "{\"type\":\"pong\"}", true);
                }
                assertEquals(0, alive.errors);
                assertFalse(aliveSocket.aborted);
                assertNull(alive.lastMessage, "pong chi de giu nhip, khong chuyen len giao dien");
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
