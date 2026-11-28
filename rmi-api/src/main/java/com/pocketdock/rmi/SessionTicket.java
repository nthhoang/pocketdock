package com.pocketdock.rmi;

import java.io.Serial;
import java.io.Serializable;

/** Capability for one session. Must never appear in a QR code or log. */
public record SessionTicket(String sessionId, String controlToken) implements Serializable {
    @Serial private static final long serialVersionUID = 1L;

    @Override public String toString() { return "SessionTicket[redacted]"; }
}
