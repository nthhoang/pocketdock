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

/** Both registry and exported service stay on IPv4 loopback; calls have bounded I/O. */
public final class LoopbackSockets implements RMIClientSocketFactory, RMIServerSocketFactory, Serializable {
    @Serial private static final long serialVersionUID = 1L;

    @Override public Socket createSocket(String host, int port) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            socket.setSoTimeout(10000);
            return socket;
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    @Override public ServerSocket createServerSocket(int port) throws IOException {
        return new ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"));
    }

    @Override public boolean equals(Object other) { return other instanceof LoopbackSockets; }
    @Override public int hashCode() { return LoopbackSockets.class.hashCode(); }
}
