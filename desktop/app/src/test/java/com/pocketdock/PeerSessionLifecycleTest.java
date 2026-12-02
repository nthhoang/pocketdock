package com.pocketdock;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

class PeerSessionLifecycleTest {
    @Test void implicitOfferPreservesFourMediaLanesAndControlChannel() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        AtomicReference<String> offer = new AtomicReference<>();
        PeerSession peer = new PeerSession(new JsonArray(), new PeerSession.Listener() {
            public void onSignal(JsonObject message) {
                if (message.get("type").getAsString().equals("offer")) {
                    offer.set(message.get("sdp").getAsString());
                    ready.countDown();
                }
            }
            public void onPeerState(String text) {}
            public void onChannelState(String text) {}
            public void onControlMessage(String text) {}
            public void onRemoteMedia(String kind, boolean on, String detail) {}
        });
        try {
            peer.start();
            assertTrue(ready.await(5, TimeUnit.SECONDS), "WebRTC must create the offer without a separate createOffer callback");
            String sdp = offer.get();
            assertEquals(2, sdp.lines().filter(line -> line.startsWith("m=video ")).count());
            assertEquals(2, sdp.lines().filter(line -> line.startsWith("m=audio ")).count());
            assertEquals(1, sdp.lines().filter(line -> line.startsWith("m=application ")).count());
            assertEquals(2, sdp.lines().filter(line -> line.equals("a=sendonly")).count());
            assertEquals(2, sdp.lines().filter(line -> line.equals("a=recvonly")).count());
        } finally { peer.close(); RtcRuntime.shutdown(); }
        assertEquals(0, peer.cleanupFailureCount());
    }

    @Test void closingRepeatedNativeSessionsReleasesTracksWithoutOutstandingRtpReferences() {
        try {
            for (int i = 0; i < 12; i++) {
                PeerSession peer = new PeerSession(new JsonArray(), new PeerSession.Listener() {
                    public void onSignal(JsonObject message) {}
                    public void onPeerState(String text) {}
                    public void onChannelState(String text) {}
                    public void onControlMessage(String text) {}
                    public void onRemoteMedia(String kind, boolean on, String detail) {}
                });
                try { peer.start(); }
                finally { peer.close(); }
                peer.close();
                assertEquals(0, peer.cleanupFailureCount(),
                        "Native tracks must release their last references after the connection closes");
            }
        } finally { RtcRuntime.shutdown(); }
    }

    @Test void systemAudioToggleControlsNativeTrackAndCaptureWithoutChangingOtherLanes() throws Exception {
        PeerSession peer = new PeerSession(new JsonArray(), new PeerSession.Listener() {
            public void onSignal(JsonObject message) {}
            public void onPeerState(String text) {}
            public void onChannelState(String text) {}
            public void onControlMessage(String text) {}
            public void onRemoteMedia(String kind, boolean on, String detail) {}
        });
        try {
            peer.setSystemAudioEnabled(false);
            peer.start();
            var audio = (dev.onvoid.webrtc.media.audio.AudioTrack) field(peer, "audioTrack");
            var video = (dev.onvoid.webrtc.media.video.VideoTrack) field(peer, "videoTrack");
            var mic = (dev.onvoid.webrtc.media.audio.AudioTrack) field(peer, "rxAudioTrack");
            assertFalse(audio.isEnabled(), "A restarted peer must respect the disabled preference before connecting");
            peer.onConnectionChange(dev.onvoid.webrtc.RTCPeerConnectionState.CONNECTED);
            Object beep = field(peer, "beep");
            if (beep != null) assertNull(field(beep, "executor"), "Muted audio must not capture/generate samples");
            peer.setSystemAudioEnabled(true);
            assertTrue(audio.isEnabled());
            if (beep != null) assertNotNull(field(beep, "executor"));
            peer.setSystemAudioEnabled(false);
            assertFalse(audio.isEnabled());
            if (beep != null) assertNull(field(beep, "executor"));
            assertTrue(video.isEnabled(), "Muting system audio must preserve screen sharing");
            assertTrue(mic.isEnabled(), "Muting system audio must preserve the phone microphone lane");
            peer.setSystemAudioEnabled(true);
            assertTrue(audio.isEnabled(), "The existing track can resume without renegotiation");
            peer.onConnectionChange(dev.onvoid.webrtc.RTCPeerConnectionState.FAILED);
            peer.setSystemAudioEnabled(true);
            if (beep != null) assertNull(field(beep, "executor"), "Toggling while disconnected must not restart capture");
            peer.close();
            peer.setSystemAudioEnabled(false); // stale UI work after teardown is harmless
        } finally { peer.close(); RtcRuntime.shutdown(); }
        assertEquals(0, peer.cleanupFailureCount());
    }

    private static Object field(Object target, String name) throws Exception {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

}
