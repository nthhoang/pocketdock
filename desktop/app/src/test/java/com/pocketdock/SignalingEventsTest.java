package com.pocketdock;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SignalingEventsTest {
    @Test void queuedCallbacksFromReplacedConnectionCannotAffectNewSession() {
        ArrayDeque<Runnable> ui = new ArrayDeque<>();
        List<String> events = new ArrayList<>();
        AtomicBoolean current = new AtomicBoolean(true);
        SignalingEvents handler = new SignalingEvents(new SignalingClient.Handler() {
            @Override public void onOpen() { events.add("open"); }
            @Override public void onMessage(JsonObject m) { events.add("message"); }
            @Override public void onClosed(String reason) { events.add("close"); }
            @Override public void onError(Throwable error) { events.add("error"); }
        }, current::get, ui::add);
        handler.onOpen();
        handler.onMessage(new JsonObject());
        handler.onClosed("old");
        handler.onError(new IOException("old"));
        assertTrue(events.isEmpty(), "Network callbacks must wait for UI dispatch");
        current.set(false); // A new connection is installed before the queued events execute.
        while (!ui.isEmpty()) ui.remove().run();
        assertTrue(events.isEmpty());
        current.set(true);
        handler.onOpen();
        handler.onMessage(new JsonObject());
        while (!ui.isEmpty()) ui.remove().run();
        assertEquals(List.of("open", "message"), events);
    }
}
