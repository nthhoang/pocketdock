package com.pocketdock;

import com.google.gson.JsonObject;
import com.pocketdock.rmi.LoopbackSockets;
import com.pocketdock.rmi.SessionControl;
import com.pocketdock.rmi.SessionTicket;
import java.net.URI;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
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
    private SessionControl service;
    private SessionTicket ticket;

    SessionCommands() {
        String transport = System.getenv().getOrDefault("POCKETDOCK_SESSION_TRANSPORT", "rmi");
        if (!transport.equals("rmi") && !transport.equals("websocket")) {
            throw new IllegalArgumentException("POCKETDOCK_SESSION_TRANSPORT phai la rmi hoac websocket");
        }
        websocketOnly = transport.equals("websocket");
        registryPort = Integer.parseInt(System.getenv().getOrDefault("POCKETDOCK_RMI_REGISTRY_PORT", "1099"));
        if (registryPort < 1 || registryPort > 65535) throw new IllegalArgumentException("Cong RMI khong hop le");
    }

    SessionCommands(SessionControl service) {
        this.service = service;
        registryPort = 1099;
        websocketOnly = false;
    }

    void validateServer(URI uri) {
        String host = uri.getHost();
        if (!websocketOnly && !("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
                || "[::1]".equals(host) || "::1".equals(host))) {
            throw new IllegalArgumentException("RMI hien chi ho tro may chu tren cung may tinh. "
                    + "Voi may chu tu xa, dat POCKETDOCK_SESSION_TRANSPORT=websocket");
        }
    }

    void execute(Runnable task) { queue.execute(task); }

    private SessionControl service() throws Exception {
        if (service == null) {
            service = (SessionControl) LocateRegistry.getRegistry("127.0.0.1", registryPort, new LoopbackSockets())
                    .lookup(SessionControl.BINDING);
        }
        return service;
    }

    /** Returns a signaling message, or null when the command was completed entirely via RMI. */
    JsonObject prepare(JsonObject message) throws Exception {
        if (websocketOnly) return message;
        String type = message.get("type").getAsString();
        try {
            switch (type) {
                case "create_session" -> {
                    endPrevious();
                    ticket = service().createSession();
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

    @Override public void close() {
        queue.execute(() -> {
            try { endPrevious(); } catch (Exception ignored) { /* Server may already be stopped. */ }
        });
        queue.shutdown();
    }
}
