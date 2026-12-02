package com.pocketdock;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VideoFrameStoreTest {
    @Test void steadyVideoReusesTwoBuffersInsteadOfAllocatingForEveryFrame() {
        VideoFrameStore store = new VideoFrameStore();
        Set<byte[]> allocated = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; i < 5000; i++) {
            var write = store.acquire(640 * 360 * 4);
            allocated.add(write.pixels());
            assertTrue(store.publish(write, 640, 360, 0));
        }
        assertEquals(2, allocated.size());
        assertEquals(2 * 640 * 360 * 4, store.retainedBytes());
    }

    @Test void closingPreviewReleasesBuffersAndDiscardsFrameThatWasStillBeingConverted() {
        VideoFrameStore store = new VideoFrameStore();
        store.publish(store.acquire(1920 * 1080 * 4), 1920, 1080, 90);
        var inFlight = store.acquire(1920 * 1080 * 4);
        store.clear();
        assertEquals(0, store.retainedBytes());
        assertFalse(store.publish(inFlight, 1920, 1080, 270));
        store.read((pixels, width, height, rotation) -> fail("A stale frame must not restore the closed preview"));
        assertEquals(0, store.retainedBytes());
        assertTrue(store.publish(store.acquire(16), 2, 2, 0));
        store.read((pixels, width, height, rotation) -> assertEquals(2, width));
    }

    @Test void cameraOrientationStaysWithThePublishedFrameAndChangesWithoutReallocating() {
        VideoFrameStore store = new VideoFrameStore();
        Set<byte[]> allocated = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int degrees : new int[]{0, 90, 180, 270, -90, 360, 450, 0}) {
            var frame = store.acquire(640 * 480 * 4);
            allocated.add(frame.pixels());
            frame.pixels()[0] = (byte)(degrees / 90);
            assertTrue(store.publish(frame, 640, 480, degrees));
            store.read((pixels, width, height, rotation) -> {
                assertEquals(640, width);
                assertEquals(480, height);
                assertEquals(Math.floorMod(degrees, 360), rotation);
                assertEquals((byte)(degrees / 90), pixels[0]);
            });
        }
        assertEquals(2, allocated.size());
    }

    @Test void clearingCameraAlsoResetsThePreviousOrientation() {
        VideoFrameStore store = new VideoFrameStore();
        store.publish(store.acquire(16), 2, 2, 90);
        store.clear();
        store.publish(store.acquire(16), 2, 2, 0);
        store.read((pixels, width, height, rotation) -> assertEquals(0, rotation));
        assertThrows(IllegalArgumentException.class,
                () -> store.publish(store.acquire(16), 2, 2, 45));
    }

}
