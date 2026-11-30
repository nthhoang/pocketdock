package com.pocketdock.rmi;

import java.rmi.registry.LocateRegistry;
import java.rmi.server.UnicastRemoteObject;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Console demonstration of client -> server calls and server -> client RMI callbacks. */
public final class SessionControlProbe {
    private SessionControlProbe() {}

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("POCKETDOCK_RMI_REGISTRY_PORT", "1099"));
        String host = System.getenv().getOrDefault("POCKETDOCK_RMI_HOST", "127.0.0.1");
        EndpointSockets serverSockets = new EndpointSockets(host, "127.0.0.1");
        SessionControl service = (SessionControl) LocateRegistry.getRegistry(host, port, serverSockets)
                .lookup(SessionControl.BINDING);
        String callbackHost = System.getenv("POCKETDOCK_RMI_CALLBACK_HOST");
        if (callbackHost == null) {
            try (Socket socket = serverSockets.createSocket(host, port)) {
                callbackHost = socket.getLocalAddress().getHostAddress();
            }
        }
        int callbackPort = Integer.parseInt(System.getenv().getOrDefault("POCKETDOCK_RMI_CALLBACK_PORT", "1101"));
        EndpointSockets callbackSockets = new EndpointSockets(callbackHost,
                System.getenv().getOrDefault("POCKETDOCK_RMI_CALLBACK_BIND", callbackHost));
        CountDownLatch registered = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        SessionCallback callback = new SessionCallback() {
            @Override public void onJoinRequested(String id, String device) {
                System.out.println("RMI callback: join requested by " + device);
            }
            @Override public void onStateChanged(String id, String state) {
                System.out.println("RMI callback: " + state);
                if (state.equals("WAITING")) registered.countDown();
                if (state.equals("ENDED")) ended.countDown();
            }
        };
        SessionCallback stub = (SessionCallback) UnicastRemoteObject.exportObject(callback, callbackPort, callbackSockets, callbackSockets);
        try {
            SessionTicket ticket = service.createSession();
            try {
                service.registerCallback(ticket.sessionId(), ticket.controlToken(), stub);
                if (!registered.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Missing registration callback");
                if (!"WAITING".equals(service.status(ticket.sessionId(), ticket.controlToken()))) {
                    throw new IllegalStateException("Unexpected initial session state");
                }
                if (service.approve(ticket.sessionId(), ticket.controlToken())) {
                    throw new IllegalStateException("Approved a session without a phone");
                }
            } finally {
                service.endSession(ticket.sessionId(), ticket.controlToken());
            }
            if (!ended.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Missing end-session callback");
            System.out.println("RMI: create/status/approval guard/end + callbacks OK (server " + host + ")");
        } finally {
            UnicastRemoteObject.unexportObject(callback, true);
        }
    }
}
