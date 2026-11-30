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
            assertTrue(store.publish(write, 640, 360));
        }
        assertEquals(2, allocated.size());
        assertEquals(2 * 640 * 360 * 4, store.retainedBytes());
    }

    @Test void closingPreviewReleasesBuffersAndDiscardsFrameThatWasStillBeingConverted() {
        VideoFrameStore store = new VideoFrameStore();
        store.publish(store.acquire(1920 * 1080 * 4), 1920, 1080);
        var inFlight = store.acquire(1920 * 1080 * 4);
        store.clear();
        assertEquals(0, store.retainedBytes());
        assertFalse(store.publish(inFlight, 1920, 1080));
        store.read((pixels, width, height) -> fail("A stale frame must not restore the closed preview"));
        assertEquals(0, store.retainedBytes());
        assertTrue(store.publish(store.acquire(16), 2, 2));
        store.read((pixels, width, height) -> assertEquals(2, width));
    }
}
