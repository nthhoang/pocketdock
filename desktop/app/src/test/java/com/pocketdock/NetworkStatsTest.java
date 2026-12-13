package com.pocketdock;

import dev.onvoid.webrtc.RTCStatsType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NetworkStatsTest {
    @Test void computesBitrateDeltaRttStatsPacketLossAndIceRoute() {
        NetworkStats tracker = new NetworkStats();
        long t0 = 1_000_000_000L;
        long t1 = 3_000_000_000L; // +2 seconds

        List<NetworkStats.Entry> first = List.of(
                new NetworkStats.Entry("lc", RTCStatsType.LOCAL_CANDIDATE, Map.of("candidateType", "host", "protocol", "udp")),
                new NetworkStats.Entry("rc", RTCStatsType.REMOTE_CANDIDATE, Map.of("candidateType", "host", "protocol", "udp")),
                new NetworkStats.Entry("cp", RTCStatsType.CANDIDATE_PAIR, Map.of(
                        "state", "succeeded", "nominated", true, "localCandidateId", "lc",
                        "remoteCandidateId", "rc", "currentRoundTripTime", 0.008)),
                new NetworkStats.Entry("out", RTCStatsType.OUTBOUND_RTP, Map.of(
                        "kind", "video", "frameWidth", 1280, "frameHeight", 720,
                        "framesPerSecond", 30.0, "bytesSent", 1_000_000L, "packetsSent", 1000L)),
                new NetworkStats.Entry("rin", RTCStatsType.REMOTE_INBOUND_RTP, Map.of(
                        "kind", "video", "packetsLost", 5L, "jitter", 0.0025))
        );

        NetworkStats.Snapshot s1 = tracker.sampleRaw(first, t0);
        assertEquals("UDP · LAN trực tiếp ↔ LAN trực tiếp", s1.route());
        assertEquals(8.0, s1.rttMs(), 0.01);
        assertEquals(8.0, s1.avgRttMs(), 0.01);
        assertEquals(8.0, s1.maxRttMs(), 0.01);
        assertNull(s1.bitrateKbps()); // Need 2 samples for delta
        assertEquals(0.5, s1.packetLossPct(), 0.01);
        assertEquals(2.5, s1.jitterMs(), 0.01);

        List<NetworkStats.Entry> second = List.of(
                new NetworkStats.Entry("lc", RTCStatsType.LOCAL_CANDIDATE, Map.of("candidateType", "srflx", "protocol", "udp")),
                new NetworkStats.Entry("rc", RTCStatsType.REMOTE_CANDIDATE, Map.of("candidateType", "relay", "protocol", "tcp")),
                new NetworkStats.Entry("cp", RTCStatsType.CANDIDATE_PAIR, Map.of(
                        "state", "succeeded", "selected", true, "localCandidateId", "lc",
                        "remoteCandidateId", "rc", "currentRoundTripTime", 0.020)),
                new NetworkStats.Entry("out", RTCStatsType.OUTBOUND_RTP, Map.of(
                        "kind", "video", "frameWidth", 1280, "frameHeight", 720,
                        "framesPerSecond", 60.0, "bytesSent", 2_000_000L, "packetsSent", 2000L))
        );

        NetworkStats.Snapshot s2 = tracker.sampleRaw(second, t1);
        assertEquals("UDP · STUN ↔ TURN relay", s2.route());
        assertEquals(20.0, s2.rttMs(), 0.01);
        assertEquals(14.0, s2.avgRttMs(), 0.01);
        assertEquals(20.0, s2.maxRttMs(), 0.01);
        // 1_000_000 bytes in 2s = 4_000 kbps = 4.00 Mbps
        assertEquals(4000.0, s2.bitrateKbps(), 0.1);
        String text = s2.formatTelemetry();
        assertTrue(text.contains("4.00 Mbps"));
        assertTrue(text.contains("1280×720 @ 60 fps"));
        assertTrue(text.contains("20.0 ms (TB 14.0 ms, cao nhất 20.0 ms)"));
    }
}
