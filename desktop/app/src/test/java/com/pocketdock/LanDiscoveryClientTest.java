package com.pocketdock;

import org.junit.jupiter.api.Test;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LanDiscoveryClientTest {
    @Test void discoversRespondingUdpServerAndDeduplicates() throws Exception {
        try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            Thread responder = new Thread(() -> {
                try {
                    byte[] buf = new byte[128];
                    DatagramPacket req = new DatagramPacket(buf, buf.length);
                    server.receive(req);
                    String text = new String(req.getData(), req.getOffset(), req.getLength(), StandardCharsets.UTF_8).trim();
                    if (!LanDiscoveryClient.PROBE.equals(text)) return;
                    byte[] payload = ("{\"app\":\"PocketDock\",\"version\":1,\"name\":\"vku-lab\","
                            + "\"host\":\"192.168.1.25\",\"httpPort\":8081,\"rmiPort\":1099}")
                            .getBytes(StandardCharsets.UTF_8);
                    server.send(new DatagramPacket(payload, payload.length, req.getAddress(), req.getPort()));
                    // Duplicate reply should be deduplicated by host:port.
                    server.send(new DatagramPacket(payload, payload.length, req.getAddress(), req.getPort()));
                } catch (Exception ignored) { }
            });
            responder.setDaemon(true);
            responder.start();

            List<LanDiscoveryClient.Server> found = LanDiscoveryClient.scan(
                    server.getLocalPort(), 500, List.of(InetAddress.getLoopbackAddress()));
            assertEquals(1, found.size());
            LanDiscoveryClient.Server s = found.getFirst();
            assertEquals("vku-lab", s.name());
            assertEquals("192.168.1.25", s.host());
            assertEquals("192.168.1.25", s.addressText());
            assertEquals(1099, s.rmiPort());
            assertTrue(LanDiscoveryClient.formatFound(found).contains("vku-lab"));
            assertTrue(LanDiscoveryClient.formatFound(found).contains("RMI :1099"));
        }
    }

    @Test void rejectsInvalidPayloadsAndFormatsCustomPort() {
        assertNull(LanDiscoveryClient.parseReply("{\"app\":\"Other\",\"version\":1}", "10.0.0.1"));
        assertNull(LanDiscoveryClient.parseReply("not-json", "10.0.0.1"));
        LanDiscoveryClient.Server custom = LanDiscoveryClient.parseReply(
                "{\"app\":\"PocketDock\",\"version\":1,\"host\":\"10.0.0.5\",\"httpPort\":9090,\"rmiPort\":12099}",
                "127.0.0.1");
        assertNotNull(custom);
        assertEquals("10.0.0.5:9090", custom.addressText());
        assertEquals("10.0.0.5", custom.name());
    }
}
