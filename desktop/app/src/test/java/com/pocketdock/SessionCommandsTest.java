package com.pocketdock;

import com.google.gson.JsonObject;
import com.pocketdock.rmi.SessionControl;
import com.pocketdock.rmi.SessionTicket;
import com.pocketdock.rmi.SessionCallback;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import com.pocketdock.rmi.EndpointSockets;
import static org.junit.jupiter.api.Assertions.*;

class SessionCommandsTest {
    @Test void acceptsLanServerButDoesNotSendManagementTokenToAnotherSignalingHost() {
        try (SessionCommands commands = new SessionCommands(new FakeControl())) {
            commands.validateServer(java.net.URI.create("ws://localhost:8081/ws"));
            commands.validateServer(java.net.URI.create("ws://127.0.0.1:8081/ws"));
            commands.validateServer(java.net.URI.create("ws://192.168.1.20:8081/ws"));
        }
        try (SessionCommands commands = new SessionCommands(new FakeControl(),
                Map.of("POCKETDOCK_RMI_HOST", "192.168.1.20"))) {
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

    @Test void receivesRealRemoteCallbacksAndIgnoresReplacedSessionAndConnection() throws Exception {
        FakeControl remote = new FakeControl();
        List<JsonObject> first = new ArrayList<>();
        List<JsonObject> resumed = new ArrayList<>();
        try (SessionCommands commands = new SessionCommands(remote)) {
            commands.prepare(message("create_session"), first::add);
            SessionCallback old = remote.callback;
            remote.callback.onJoinRequested("room", "iPhone");
            assertEquals("join_request", first.getLast().get("type").getAsString());
            remote.callback.onJoinRequested("wrong-room", "stale");
            assertEquals(2, first.size()); // Initial WAITING and the valid join request.
            remote.checkPreviousCallback = true;
            commands.prepare(message("resume"), resumed::add);
            assertEquals(2, first.size(), "Old receiver stays reachable during registration but discards old events");
            assertThrows(RemoteException.class, () -> old.onJoinRequested("room", "stale"));
            remote.callback.onStateChanged("room", "CONNECTED");
            assertEquals("CONNECTED", resumed.getLast().get("state").getAsString());
            commands.prepare(message("bye"));
            assertThrows(RemoteException.class, () -> remote.callback.onJoinRequested("room", "after-close"));
        }
    }

    @Test void unreachableCallbackAbortsCreationWithoutAttachingOrLeakingSession() {
        FakeControl remote = new FakeControl();
        remote.callbackFailure = true;
        try (SessionCommands commands = new SessionCommands(remote)) {
            assertThrows(RemoteException.class, () -> commands.prepare(message("create_session")));
            assertEquals(List.of("create", "end"), remote.calls);
            assertThrows(RemoteException.class, () -> remote.callback.onStateChanged("room", "late"));
        }
    }

    @Test void connectsToLanRegistryAndAutomaticallySelectsReachableCallbackAddress() throws Exception {
        InetAddress address = NetworkInterface.networkInterfaces().flatMap(NetworkInterface::inetAddresses)
                .filter(a -> a instanceof Inet4Address && a.isSiteLocalAddress() && !a.isLoopbackAddress())
                .findFirst().orElse(null);
        org.junit.jupiter.api.Assumptions.assumeTrue(address != null, "No LAN IPv4 interface available");
        String host = address.getHostAddress();
        EndpointSockets sockets = new EndpointSockets(host, host);
        FakeControl target = new FakeControl();
        SessionControl stub = (SessionControl) UnicastRemoteObject.exportObject(target, 0, sockets, sockets);
        Registry registry = null;
        try {
            int registryPort;
            int callbackPort;
            try (ServerSocket first = new ServerSocket(0); ServerSocket second = new ServerSocket(0)) {
                registryPort = first.getLocalPort();
                callbackPort = second.getLocalPort();
            }
            registry = LocateRegistry.createRegistry(registryPort, sockets, sockets);
            registry.rebind(SessionControl.BINDING, stub);
            try (SessionCommands commands = new SessionCommands(null,
                    Map.of("POCKETDOCK_RMI_REGISTRY_PORT", Integer.toString(registryPort),
                            "POCKETDOCK_RMI_CALLBACK_PORT", Integer.toString(callbackPort)))) {
                commands.validateServer(java.net.URI.create("ws://" + host + ":8081/ws"));
                List<JsonObject> events = new ArrayList<>();
                commands.prepare(message("create_session"), events::add);
                assertEquals("WAITING", events.getFirst().get("state").getAsString());
                target.callback.onJoinRequested("room", "LAN phone");
                assertEquals("LAN phone", events.getLast().get("device").getAsString());
                target.checkPreviousCallback = true;
                commands.prepare(message("resume"), events::add);
                assertEquals("WAITING", events.getLast().get("state").getAsString());
                commands.prepare(message("bye"));
            }
        } finally {
            if (registry != null) UnicastRemoteObject.unexportObject(registry, true);
            UnicastRemoteObject.unexportObject(target, true);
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
        boolean callbackFailure;
        boolean checkPreviousCallback;
        SessionCallback callback;
        @Override public SessionTicket createSession() { calls.add("create"); return new SessionTicket("room", "owner-secret"); }
        @Override public void registerCallback(String id, String token, SessionCallback callback) throws RemoteException {
            check(id, token);
            if (checkPreviousCallback && this.callback != null) this.callback.onStateChanged(id, "DESKTOP_AWAY");
            this.callback = callback;
            if (callbackFailure) throw new RemoteException("Callback unreachable");
            callback.onStateChanged(id, "WAITING");
        }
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
