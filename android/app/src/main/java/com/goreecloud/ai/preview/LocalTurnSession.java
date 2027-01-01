package com.goreecloud.ai.preview;

import java.util.Objects;

/** A single explicitly supplied provider, with no selection, fallback, or storage. */
final class LocalTurnSession {
    interface ProviderCall {
        // Initiate promptly and return. Implementations must not wait for callbacks.
        void start(String prompt, Listener listener);
        // Request a stop promptly. This does not certify that the provider has stopped.
        void requestStop();
    }

    interface Listener {
        void onText(String delta);
        void onComplete();
        void onFailure();
        default void onFailure(LocalTurnController.Failure reason) { onFailure(); }
    }

    enum Cancellation { NOT_RUNNING, REQUESTED, PROVIDER_STOP_FAILED }

    private final LocalTurnController turns = new LocalTurnController();
    private ProviderCall active;
    private long activeId;

    synchronized long start(String prompt, ProviderCall call) {
        Objects.requireNonNull(call, "provider call");
        long id = turns.begin(prompt);
        active = call;
        activeId = id;
        try {
            call.start(prompt, new Listener() {
                @Override public void onText(String text) { receive(id, text); }
                @Override public void onComplete() { finish(id, true); }
                @Override public void onFailure() { finish(id, false); }
                @Override public void onFailure(LocalTurnController.Failure reason) {
                    finish(id, false, reason);
                }
            });
        } catch (RuntimeException ignored) {
            if (finish(id, false)) stop(call);
        }
        return id;
    }

    Cancellation cancel(long id) {
        ProviderCall toStop;
        synchronized (this) {
            if (!isActive(id) || !turns.cancel(id)) return Cancellation.NOT_RUNNING;
            toStop = active;
            active = null;
        }
        return stop(toStop);
    }

    synchronized LocalTurnController.Snapshot snapshot() {
        return turns.snapshot();
    }

    synchronized boolean clear() {
        return turns.clear();
    }

    private void receive(long id, String text) {
        ProviderCall toStop = null;
        synchronized (this) {
            if (!isActive(id)) return;
            if (!turns.append(id, text) && turns.snapshot().failure == LocalTurnController.Failure.REPLY_LIMIT) {
                toStop = active;
                active = null;
            }
        }
        if (toStop != null) stop(toStop);
    }

    private boolean finish(long id, boolean completed) {
        return finish(id, completed, LocalTurnController.Failure.TRANSPORT);
    }

    private synchronized boolean finish(long id, boolean completed, LocalTurnController.Failure reason) {
        if (!isActive(id)) return false;
        if (completed) turns.complete(id);
        else turns.fail(id, reason);
        active = null;
        return true;
    }

    private boolean isActive(long id) {
        return active != null && activeId == id;
    }

    private static Cancellation stop(ProviderCall call) {
        try {
            call.requestStop();
            return Cancellation.REQUESTED;
        } catch (RuntimeException ignored) {
            return Cancellation.PROVIDER_STOP_FAILED;
        }
    }
}
