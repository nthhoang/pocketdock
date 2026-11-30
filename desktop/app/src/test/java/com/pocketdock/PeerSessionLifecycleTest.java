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
}
