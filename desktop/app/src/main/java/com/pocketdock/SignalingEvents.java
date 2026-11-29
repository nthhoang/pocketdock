package com.pocketdock;

import com.google.gson.JsonObject;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Apply callbacks only while their connection is still current, on the UI thread. */
final class SignalingEvents implements SignalingClient.Handler {
    private final SignalingClient.Handler target;
    private final BooleanSupplier current;
    private final Consumer<Runnable> dispatch;

    SignalingEvents(SignalingClient.Handler target, BooleanSupplier current, Consumer<Runnable> dispatch) {
        this.target = target;
        this.current = current;
        this.dispatch = dispatch;
    }
    private void deliver(Runnable event) { dispatch.accept(() -> { if (current.getAsBoolean()) event.run(); }); }
    @Override public void onOpen() { deliver(target::onOpen); }
    @Override public void onMessage(JsonObject message) { deliver(() -> target.onMessage(message)); }
    @Override public void onClosed(String reason) { deliver(() -> target.onClosed(reason)); }
    @Override public void onError(Throwable error) { deliver(() -> target.onError(error)); }
}
