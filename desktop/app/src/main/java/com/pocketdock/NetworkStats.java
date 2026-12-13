package com.pocketdock;

import dev.onvoid.webrtc.RTCStats;
import dev.onvoid.webrtc.RTCStatsReport;
import dev.onvoid.webrtc.RTCStatsType;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parses W3C WebRTC RTCStatsReport into human-readable live network telemetry
 * (RTT current/avg/max, video bitrate, FPS, packet loss %, jitter, ICE route).
 */
final class NetworkStats {
    record Entry(String id, RTCStatsType type, Map<String, Object> attributes) {}

    record Snapshot(
            String route,
            Double rttMs,
            Double avgRttMs,
            Double maxRttMs,
            String videoSize,
            Integer fps,
            Double bitrateKbps,
            Double packetLossPct,
            Double jitterMs,
            String qualityLimitation
    ) {
        String formatTelemetry() {
            StringBuilder sb = new StringBuilder();
            sb.append("Tuyến ICE: ").append(route != null ? route : "đang thương lượng");
            sb.append("\nĐộ trễ WebRTC (RTT): ");
            if (rttMs != null) {
                sb.append(String.format(Locale.ROOT, "%.1f ms (TB %.1f ms, cao nhất %.1f ms)",
                        rttMs, avgRttMs != null ? avgRttMs : rttMs, maxRttMs != null ? maxRttMs : rttMs));
            } else {
                sb.append("chưa đo");
            }
            sb.append("\nLuồng hình: ");
            sb.append(videoSize != null ? videoSize : "—");
            if (fps != null) sb.append(" @ ").append(fps).append(" fps");
            if (bitrateKbps != null) sb.append(" · ").append(formatBitrate(bitrateKbps));
            sb.append("\nMất gói / Jitter: ");
            if (packetLossPct != null || jitterMs != null) {
                sb.append(packetLossPct != null ? String.format(Locale.ROOT, "%.2f%%", packetLossPct) : "—");
                sb.append(" / ");
                sb.append(jitterMs != null ? String.format(Locale.ROOT, "%.1f ms", jitterMs) : "—");
            } else {
                sb.append("chưa đo");
            }
            return sb.toString();
        }

        String formatLogLine() {
            return "Telemetry: " + (videoSize != null ? videoSize : "?")
                    + " @ " + (fps != null ? fps : 0) + " fps"
                    + (bitrateKbps != null ? ", " + formatBitrate(bitrateKbps) : "")
                    + (rttMs != null ? String.format(Locale.ROOT, ", RTT=%.1fms", rttMs) : "")
                    + (packetLossPct != null ? String.format(Locale.ROOT, ", loss=%.2f%%", packetLossPct) : "")
                    + (qualityLimitation != null ? ", han che=" + qualityLimitation : "");
        }
    }

    private long prevBytesSent = -1;
    private long prevSampleNs = -1;
    private double rttSum;
    private int rttCount;
    private double rttMax;

    Snapshot sample(RTCStatsReport report) {
        List<Entry> entries = new ArrayList<>();
        for (RTCStats s : report.getStats().values()) {
            entries.add(new Entry(s.getId(), s.getType(), s.getAttributes()));
        }
        return sampleRaw(entries, System.nanoTime());
    }

    synchronized Snapshot sampleRaw(Collection<Entry> entries, long nowNs) {
        Map<String, Object> outboundVideo = null;
        Map<String, Object> remoteInboundVideo = null;
        Map<String, Object> selectedPair = null;
        Map<String, Map<String, Object>> candidates = new HashMap<>();

        for (Entry e : entries) {
            Map<String, Object> a = e.attributes();
            if (e.type() == RTCStatsType.OUTBOUND_RTP && isVideo(a)) {
                outboundVideo = a;
            } else if (e.type() == RTCStatsType.REMOTE_INBOUND_RTP && isVideo(a)) {
                remoteInboundVideo = a;
            } else if (e.type() == RTCStatsType.CANDIDATE_PAIR
                    && "succeeded".equals(str(a, "state"))
                    && (bool(a, "nominated") || bool(a, "selected"))) {
                selectedPair = a;
            } else if (e.type() == RTCStatsType.LOCAL_CANDIDATE || e.type() == RTCStatsType.REMOTE_CANDIDATE) {
                candidates.put(e.id(), a);
            }
        }

        String route = null;
        Double rttMs = null;
        if (selectedPair != null) {
            Map<String, Object> local = candidates.get(str(selectedPair, "localCandidateId"));
            Map<String, Object> remote = candidates.get(str(selectedPair, "remoteCandidateId"));
            String proto = local != null && !str(local, "protocol").isEmpty()
                    ? str(local, "protocol").toUpperCase(Locale.ROOT) : "UDP";
            String lt = local != null ? str(local, "candidateType") : "?";
            String rt = remote != null ? str(remote, "candidateType") : "?";
            route = proto + " · " + candidateLabel(lt) + " ↔ " + candidateLabel(rt);
            Double pairRtt = num(selectedPair, "currentRoundTripTime");
            if (pairRtt != null && pairRtt >= 0) rttMs = pairRtt * 1000.0;
        }
        if (rttMs == null && remoteInboundVideo != null) {
            Double fallbackRtt = num(remoteInboundVideo, "roundTripTime");
            if (fallbackRtt != null && fallbackRtt >= 0) rttMs = fallbackRtt * 1000.0;
        }

        Double avgRtt = null;
        Double maxRtt = null;
        if (rttMs != null) {
            rttSum += rttMs;
            rttCount++;
            rttMax = Math.max(rttMax, rttMs);
            avgRtt = rttSum / rttCount;
            maxRtt = rttMax;
        }

        String videoSize = null;
        Integer fps = null;
        Double bitrateKbps = null;
        Long packetsSent = null;
        String limitation = null;
        if (outboundVideo != null) {
            Double w = num(outboundVideo, "frameWidth");
            Double h = num(outboundVideo, "frameHeight");
            if (w != null && h != null && w > 0 && h > 0) {
                videoSize = Math.round(w) + "×" + Math.round(h);
            }
            Double f = num(outboundVideo, "framesPerSecond");
            if (f != null) fps = (int) Math.round(f);
            Double sent = num(outboundVideo, "bytesSent");
            if (sent != null) {
                long bytes = sent.longValue();
                if (prevBytesSent >= 0 && bytes >= prevBytesSent && nowNs > prevSampleNs) {
                    double sec = (nowNs - prevSampleNs) / 1e9;
                    bitrateKbps = ((bytes - prevBytesSent) * 8.0) / (sec * 1000.0);
                }
                prevBytesSent = bytes;
                prevSampleNs = nowNs;
            }
            Double ps = num(outboundVideo, "packetsSent");
            if (ps != null) packetsSent = ps.longValue();
            String q = str(outboundVideo, "qualityLimitationReason");
            if (!q.isEmpty()) limitation = q;
        }

        Double lossPct = null;
        Double jitterMs = null;
        if (remoteInboundVideo != null) {
            Double lost = num(remoteInboundVideo, "packetsLost");
            Double received = num(remoteInboundVideo, "packetsReceived");
            if (lost != null) {
                double clampedLost = Math.max(0.0, lost);
                double total = received != null ? (received + clampedLost)
                        : (packetsSent != null ? packetsSent : 0.0);
                if (total > 0) lossPct = Math.min(100.0, (clampedLost * 100.0) / total);
            }
            Double jit = num(remoteInboundVideo, "jitter");
            if (jit != null && jit >= 0) jitterMs = jit * 1000.0;
        }

        return new Snapshot(route, rttMs, avgRtt, maxRtt, videoSize, fps, bitrateKbps, lossPct, jitterMs, limitation);
    }

    static String formatBitrate(double kbps) {
        if (kbps >= 1000.0) return String.format(Locale.ROOT, "%.2f Mbps", kbps / 1000.0);
        return String.format(Locale.ROOT, "%.0f kbps", kbps);
    }

    private static String candidateLabel(String type) {
        return switch (type) {
            case "host" -> "LAN trực tiếp";
            case "srflx" -> "STUN";
            case "prflx" -> "P2P (prflx)";
            case "relay" -> "TURN relay";
            default -> type.isEmpty() ? "?" : type;
        };
    }

    private static boolean isVideo(Map<String, Object> a) {
        return "video".equals(str(a, "kind")) || "video".equals(str(a, "mediaType"));
    }

    private static String str(Map<String, Object> a, String key) {
        Object v = a.get(key);
        return v == null ? "" : String.valueOf(v);
    }

    private static boolean bool(Map<String, Object> a, String key) {
        Object v = a.get(key);
        return v instanceof Boolean b && b;
    }

    private static Double num(Map<String, Object> a, String key) {
        Object v = a.get(key);
        if (v instanceof Number n) return n.doubleValue();
        return null;
    }
}
