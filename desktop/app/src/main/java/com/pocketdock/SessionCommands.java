package com.pocketdock;

import com.google.gson.JsonObject;
import com.pocketdock.rmi.EndpointSockets;
import com.pocketdock.rmi.SessionCallback;
import com.pocketdock.rmi.SessionControl;
import com.pocketdock.rmi.SessionTicket;
import java.net.URI;
import java.net.InetAddress;
import java.net.Socket;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.server.UnicastRemoteObject;
import java.util.Map;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Ordered management calls shared by successive WebSocket connections, off the JavaFX thread. */
final class SessionCommands implements AutoCloseable {
    private final ExecutorService queue = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "session-commands");
        thread.setDaemon(true);
        return thread;
    });
    private final int registryPort;
    private final boolean websocketOnly;
    private final Map<String, String> environment;
    private String registryHost = "127.0.0.1";
    private SessionControl service;
    private volatile SessionTicket ticket;
    private volatile CallbackReceiver callbackReceiver;

    SessionCommands() {
        this(null, System.getenv());
    }

    SessionCommands(SessionControl service) {
        this(service, Map.of("POCKETDOCK_RMI_CALLBACK_PORT", "0"));
    }

    SessionCommands(SessionControl service, Map<String, String> environment) {
        this.service = service;
        this.environment = Map.copyOf(environment);
        String transport = environment.getOrDefault("POCKETDOCK_SESSION_TRANSPORT", "rmi");
        if (!transport.equals("rmi") && !transport.equals("websocket")) {
            throw new IllegalArgumentException("POCKETDOCK_SESSION_TRANSPORT phai la rmi hoac websocket");
        }
        websocketOnly = transport.equals("websocket");
        registryPort = Integer.parseInt(environment.getOrDefault("POCKETDOCK_RMI_REGISTRY_PORT", "1099"));
        if (registryPort < 1 || registryPort > 65535) throw new IllegalArgumentException("Cong RMI khong hop le");
    }

    void validateServer(URI uri) {
        String host = uri.getHost();
        if (websocketOnly) return;
        String configuredHost = environment.getOrDefault("POCKETDOCK_RMI_HOST", host);
        if (host == null || configuredHost == null || (!configuredHost.equalsIgnoreCase(host)
                && !(isLoopback(configuredHost) && isLoopback(host)))) {
            throw new IllegalArgumentException("POCKETDOCK_SERVER va POCKETDOCK_RMI_HOST phai tro den cung may chu. "
                    + "Dung POCKETDOCK_PUBLIC_URL rieng cho dia chi HTTPS cua dien thoai.");
        }
        registryHost = configuredHost;
    }

    void execute(Runnable task) { queue.execute(task); }

    String protocolSummary() {
        String controlPlane = websocketOnly
                ? "WebSocket (TCP)"
                : "Java RMI (:" + registryPort + ") + WebSocket (TCP)";
        return "Giao thức: " + controlPlane + " · WebRTC (UDP/DTLS/SCTP) · UDP LAN (:"
                + LanDiscoveryClient.DEFAULT_PORT + ")";
    }

    private SessionControl service() throws Exception {
        if (service == null) {
            service = (SessionControl) LocateRegistry.getRegistry(registryHost, registryPort,
                            new EndpointSockets(registryHost, "127.0.0.1"))
                    .lookup(SessionControl.BINDING);
        }
        return service;
    }

    /** Returns a signaling message, or null when the command was completed entirely via RMI. */
    JsonObject prepare(JsonObject message) throws Exception {
        return prepare(message, ignored -> {});
    }

    JsonObject prepare(JsonObject message, Consumer<JsonObject> onCallback) throws Exception {
        if (websocketOnly) return message;
        String type = message.get("type").getAsString();
        try {
            switch (type) {
                case "create_session" -> {
                    endPrevious();
                    ticket = service().createSession();
                    try {
                        registerCallback(onCallback);
                    } catch (Exception error) {
                        try { endPrevious(); } catch (Exception cleanup) { error.addSuppressed(cleanup); }
                        throw error;
                    }
                    JsonObject attach = new JsonObject();
                    attach.addProperty("type", "attach_session");
                    attach.addProperty("sessionId", ticket.sessionId());
                    attach.addProperty("controlToken", ticket.controlToken());
                    return attach;
                }
                case "approve" -> {
                    requireTicket();
                    if (!service().approve(ticket.sessionId(), ticket.controlToken())) {
                        throw new IllegalStateException("Phien khong con cho phe duyet");
                    }
                    return null;
                }
                case "reject" -> {
                    requireTicket();
                    service().reject(ticket.sessionId(), ticket.controlToken());
                    ticket = null;
                    return null;
                }
                case "bye" -> {
                    endPrevious();
                    return null;
                }
                case "resume" -> {
                    requireTicket();
                    registerCallback(onCallback);
                    return message;
                }
                default -> { return message; }
            }
        } catch (RemoteException e) {
            service = null; // Next connection looks up the service again after a server restart.
            throw e;
        }
    }

    private void requireTicket() {
        if (ticket == null) throw new IllegalStateException("Chua co quyen quan ly phien RMI");
    }

    private void endPrevious() throws Exception {
        releaseCallback();
        if (ticket == null) return;
        try {
            service().endSession(ticket.sessionId(), ticket.controlToken());
        } catch (Exception e) {
            // The phone may have left or the server may have already removed the room.
            Throwable cause = e;
            while (cause.getCause() != null) cause = cause.getCause();
            if (!(cause instanceof SecurityException)) throw e;
        }
        ticket = null;
    }

    private static boolean isLoopback(String host) {
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
                || "::1".equals(host) || "[::1]".equals(host);
    }

    private void registerCallback(Consumer<JsonObject> consumer) throws Exception {
        CallbackReceiver previous = callbackReceiver;
        String host = environment.get("POCKETDOCK_RMI_CALLBACK_HOST");
        if (host == null) {
            if (isLoopback(registryHost)) host = "127.0.0.1";
            else {
                try (Socket socket = new EndpointSockets(registryHost, "127.0.0.1").createSocket(registryHost, registryPort)) {
                    host = socket.getLocalAddress().getHostAddress();
                }
            }
        }
        if (!isLoopback(registryHost) && InetAddress.getByName(host).isLoopbackAddress()) {
            throw new IllegalArgumentException("RMI callback can dia chi LAN cua desktop khi server o may khac");
        }
        int port = Integer.parseInt(environment.getOrDefault("POCKETDOCK_RMI_CALLBACK_PORT", "1101"));
        if (port < 0 || port > 65535) throw new IllegalArgumentException("Cong RMI callback khong hop le");
        EndpointSockets sockets = new EndpointSockets(host, environment.getOrDefault("POCKETDOCK_RMI_CALLBACK_BIND", host));
        CallbackReceiver receiver = new CallbackReceiver(ticket.sessionId(), consumer);
        SessionCallback stub = (SessionCallback) UnicastRemoteObject.exportObject(receiver, port, sockets, sockets);
        callbackReceiver = receiver;
        try {
            service().registerCallback(ticket.sessionId(), ticket.controlToken(), stub);
        } catch (Exception error) {
            callbackReceiver = previous;
            unexport(receiver);
            throw error;
        }
        // Keep the old endpoint reachable until the server has installed the replacement. Otherwise
        // an in-flight DESKTOP_AWAY callback could fail and delete a session that is being resumed.
        unexport(previous);
    }

    private void releaseCallback() {
        CallbackReceiver receiver = callbackReceiver;
        callbackReceiver = null;
        unexport(receiver);
    }

    private void unexport(CallbackReceiver receiver) {
        if (receiver != null) {
            try { UnicastRemoteObject.unexportObject(receiver, true); }
            catch (java.rmi.NoSuchObjectException ignored) { /* Already released. */ }
        }
    }

    private final class CallbackReceiver implements SessionCallback {
        private final String sessionId;
        private final Consumer<JsonObject> consumer;
        CallbackReceiver(String sessionId, Consumer<JsonObject> consumer) {
            this.sessionId = sessionId;
            this.consumer = consumer;
        }
        private void deliver(String id, String type, String key, String value) {
            SessionTicket current = ticket;
            if (callbackReceiver != this || current == null || !sessionId.equals(id)
                    || !sessionId.equals(current.sessionId())) return;
            JsonObject message = new JsonObject();
            message.addProperty("type", type);
            message.addProperty("sessionId", id);
            message.addProperty(key, value);
            consumer.accept(message);
        }
        @Override public void onJoinRequested(String id, String device) {
            deliver(id, "join_request", "device", device);
        }
        @Override public void onStateChanged(String id, String state) {
            deliver(id, "rmi_state", "state", state);
        }
    }

    @Override public void close() {
        queue.execute(() -> {
            try { endPrevious(); } catch (Exception ignored) { /* Server may already be stopped. */ }
            finally { releaseCallback(); }
        });
        queue.shutdown();
    }
}
