package com.pocketdock.rmi;

import java.rmi.registry.LocateRegistry;

/** Packaging check: run with the bundled runtime while the local server is running. */
public final class SessionControlProbe {
    private SessionControlProbe() {}

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("POCKETDOCK_RMI_REGISTRY_PORT", "1099"));
        SessionControl service = (SessionControl) LocateRegistry.getRegistry("127.0.0.1", port, new LoopbackSockets())
                .lookup(SessionControl.BINDING);
        SessionTicket ticket = service.createSession();
        try {
            if (!"WAITING".equals(service.status(ticket.sessionId(), ticket.controlToken()))) {
                throw new IllegalStateException("Unexpected initial session state");
            }
            if (service.approve(ticket.sessionId(), ticket.controlToken())) {
                throw new IllegalStateException("Approved a session without a phone");
            }
        } finally {
            service.endSession(ticket.sessionId(), ticket.controlToken());
        }
        System.out.println("RMI: create/status/approval guard/end OK");
    }
}
