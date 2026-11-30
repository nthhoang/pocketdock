package com.pocketdock.rmi;

import java.io.IOException;
import java.io.Serial;
import java.io.Serializable;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.rmi.server.RMIClientSocketFactory;
import java.rmi.server.RMIServerSocketFactory;
import java.util.Objects;

/** Each exported object carries its own reachable address, without global JVM properties. */
public final class EndpointSockets implements RMIClientSocketFactory, RMIServerSocketFactory, Serializable {
    @Serial private static final long serialVersionUID = 1L;
    private final String advertisedHost;
    private final String bindAddress;

    public EndpointSockets(String advertisedHost, String bindAddress) {
        if (advertisedHost == null || advertisedHost.isBlank()
                || advertisedHost.equals("0.0.0.0") || advertisedHost.equals("::")) {
            throw new IllegalArgumentException("RMI requires a reachable host, not a wildcard address");
        }
        this.advertisedHost = advertisedHost;
        this.bindAddress = Objects.requireNonNull(bindAddress);
    }

    @Override public Socket createSocket(String ignoredHost, int port) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(advertisedHost, port), 5000);
            socket.setSoTimeout(10000);
            return socket;
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    @Override public ServerSocket createServerSocket(int port) throws IOException {
        return new ServerSocket(port, 50, InetAddress.getByName(bindAddress));
    }

    @Override public boolean equals(Object other) {
        return other instanceof EndpointSockets that && advertisedHost.equals(that.advertisedHost)
                && bindAddress.equals(that.bindAddress);
    }
    @Override public int hashCode() { return Objects.hash(advertisedHost, bindAddress); }
}
