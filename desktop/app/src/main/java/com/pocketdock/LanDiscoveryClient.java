package com.pocketdock;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * UDP broadcast client for locating PocketDock LAN servers without manually entering an IP.
 */
final class LanDiscoveryClient {
    static final int DEFAULT_PORT = 48081;
    static final String PROBE = "POCKETDOCK_DISCOVER_V1";

    record Server(String name, String host, int httpPort, int rmiPort) {
        String addressText() {
            return httpPort == 8081 ? host : host + ":" + httpPort;
        }
    }

    private LanDiscoveryClient() {}

    static List<Server> scan(int port, int timeoutMs) throws IOException {
        return scan(port, timeoutMs, broadcastTargets());
    }

    static List<Server> scan(int port, int timeoutMs, List<InetAddress> targets) throws IOException {
        byte[] probe = PROBE.getBytes(StandardCharsets.UTF_8);
        Map<String, Server> found = new LinkedHashMap<>();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            for (InetAddress target : targets) {
                try {
                    socket.send(new DatagramPacket(probe, probe.length, target, port));
                } catch (IOException ignored) {
                    // Some interfaces reject broadcast packets; continue with remaining targets.
                }
            }
            long deadline = System.nanoTime() + Math.max(100, timeoutMs) * 1_000_000L;
            byte[] buf = new byte[1024];
            while (true) {
                long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0) break;
                socket.setSoTimeout((int) Math.min(remainingMs, 300L));
                DatagramPacket reply = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(reply);
                } catch (SocketTimeoutException ignored) {
                    continue;
                }
                Server server = parseReply(
                        new String(reply.getData(), reply.getOffset(), reply.getLength(), StandardCharsets.UTF_8),
                        reply.getAddress().getHostAddress());
                if (server != null) {
                    found.putIfAbsent(server.host() + ":" + server.httpPort(), server);
                }
            }
        }
        return new ArrayList<>(found.values());
    }

    static Server parseReply(String json, String fallbackHost) {
        try {
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            if (!obj.has("app") || !"PocketDock".equals(obj.get("app").getAsString())) return null;
            if (!obj.has("version") || obj.get("version").getAsInt() != 1) return null;
            String host = obj.has("host") && !obj.get("host").getAsString().isBlank()
                    ? obj.get("host").getAsString().trim() : fallbackHost;
            int httpPort = obj.has("httpPort") ? obj.get("httpPort").getAsInt() : 8081;
            int rmiPort = obj.has("rmiPort") ? obj.get("rmiPort").getAsInt() : 1099;
            if (host == null || host.isBlank() || httpPort < 1 || httpPort > 65535
                    || rmiPort < 1 || rmiPort > 65535) return null;
            String name = obj.has("name") && !obj.get("name").getAsString().isBlank()
                    ? obj.get("name").getAsString().trim() : host;
            return new Server(name, host, httpPort, rmiPort);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static String formatFound(List<Server> servers) {
        if (servers == null || servers.isEmpty()) {
            return "Không tìm thấy máy chủ PocketDock trong mạng LAN (UDP :" + DEFAULT_PORT + ").";
        }
        Server first = servers.getFirst();
        String base = "Tìm thấy qua UDP: " + first.name() + " (" + first.addressText()
                + ", RMI :" + first.rmiPort() + ")";
        return servers.size() == 1 ? base : base + " · +" + (servers.size() - 1) + " máy khác";
    }

    private static List<InetAddress> broadcastTargets() {
        Set<InetAddress> targets = new LinkedHashSet<>();
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp() || nic.isLoopback() || nic.isVirtual()) continue;
                for (InterfaceAddress ia : nic.getInterfaceAddresses()) {
                    if (ia.getBroadcast() != null) targets.add(ia.getBroadcast());
                }
            }
        } catch (IOException ignored) {
            // Fall back to limited broadcast and loopback below.
        }
        try { targets.add(InetAddress.getByName("255.255.255.255")); } catch (IOException ignored) {}
        targets.add(InetAddress.getLoopbackAddress());
        return new ArrayList<>(targets);
    }
}
