package com.pocketdock;

import com.google.gson.JsonObject;
import com.pocketdock.rmi.SessionControl;
import com.pocketdock.rmi.SessionTicket;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SessionCommandsTest {
    @Test void localRmiCredentialsCannotBeSentToRemoteSignalingServer() {
        try (SessionCommands commands = new SessionCommands(new FakeControl())) {
            commands.validateServer(java.net.URI.create("ws://localhost:8081/ws"));
            commands.validateServer(java.net.URI.create("ws://127.0.0.1:8081/ws"));
            assertThrows(IllegalArgumentException.class,
                    () -> commands.validateServer(java.net.URI.create("wss://example.com/ws")));
        }
    }

    @Test void managesSessionsThroughRmiAndKeepsSignalingOnWebSocket() throws Exception {
        FakeControl remote = new FakeControl();
        try (SessionCommands commands = new SessionCommands(remote)) {
            JsonObject attach = commands.prepare(message("create_session"));
            assertEquals("attach_session", attach.get("type").getAsString());
            assertEquals("owner-secret", attach.get("controlToken").getAsString());
            assertNull(commands.prepare(message("approve")));
            JsonObject offer = message("offer");
            assertSame(offer, commands.prepare(offer));
            // Resume does not replace the RMI ownership token.
            assertEquals("resume", commands.prepare(message("resume")).get("type").getAsString());
            assertNull(commands.prepare(message("bye")));
            commands.prepare(message("create_session"));
            assertNull(commands.prepare(message("reject")));
            assertEquals(List.of("create", "approve", "end", "create", "reject"), remote.calls);
        }
    }

    @Test void approvalFailureIsReportedInsteadOfSendingWebSocketApproval() throws Exception {
        FakeControl remote = new FakeControl();
        remote.canApprove = false;
        try (SessionCommands commands = new SessionCommands(remote)) {
            assertThrows(IllegalStateException.class, () -> commands.prepare(message("approve")));
            commands.prepare(message("create_session"));
            assertThrows(IllegalStateException.class, () -> commands.prepare(message("approve")));
        }
    }

    @Test void replacesAlreadyRemovedSession() throws Exception {
        FakeControl remote = new FakeControl();
        try (SessionCommands commands = new SessionCommands(remote)) {
            commands.prepare(message("create_session"));
            remote.removed = true;
            assertEquals("attach_session", commands.prepare(message("create_session")).get("type").getAsString());
        }
    }

    private static JsonObject message(String type) {
        JsonObject object = new JsonObject();
        object.addProperty("type", type);
        return object;
    }
    private static class FakeControl implements SessionControl {
        final List<String> calls = new ArrayList<>();
        boolean canApprove = true;
        boolean removed;
        @Override public SessionTicket createSession() { calls.add("create"); return new SessionTicket("room", "owner-secret"); }
        private void check(String id, String token) { assertEquals("room", id); assertEquals("owner-secret", token); }
        @Override public boolean approve(String id, String token) { check(id, token); calls.add("approve"); return canApprove; }
        @Override public void reject(String id, String token) { check(id, token); calls.add("reject"); }
        @Override public void endSession(String id, String token) {
            check(id, token);
            if (removed) throw new SecurityException("gone");
            calls.add("end");
        }
        @Override public String status(String id, String token) { check(id, token); return "WAITING"; }
    }
}
