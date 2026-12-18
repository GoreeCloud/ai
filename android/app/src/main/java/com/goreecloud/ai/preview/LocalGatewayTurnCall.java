package com.goreecloud.ai.preview;

import java.io.IOException;
import java.io.Reader;
import java.net.SocketTimeoutException;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** Binds one selected gateway stream to one in-memory turn, without choosing a transport. */
final class LocalGatewayTurnCall implements LocalTurnSession.ProviderCall {
    interface StreamSource {
        Reader open(String prompt) throws IOException;
        // Nonblocking, thread-safe, and sticky even if open has not started.
        // The transport owns interruption of a blocked open or read.
        void requestStop();
    }

    /** Safe, body-free outcomes for explicit refusal before an event stream starts. */
    static final class OpenRejected extends IOException {
        private static final long serialVersionUID = 1L;
        final LocalTurnController.Failure reason;

        OpenRejected(LocalTurnController.Failure reason) {
            super("Local gateway did not accept the request");
            this.reason = reason;
        }
    }

    // Must enqueue asynchronous work and must not run it inline.
    private final Executor worker;
    private final StreamSource source;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean stopped = new AtomicBoolean();

    LocalGatewayTurnCall(Executor worker, StreamSource source) {
        this.worker = Objects.requireNonNull(worker);
        this.source = Objects.requireNonNull(source);
    }

    @Override public void start(String prompt, LocalTurnSession.Listener listener) {
        Objects.requireNonNull(listener);
        if (!started.compareAndSet(false, true)) throw new IllegalStateException("Call already used");
        worker.execute(() -> readReply(prompt, listener));
    }

    @Override public void requestStop() {
        if (stopped.compareAndSet(false, true)) source.requestStop();
    }

    private void readReply(String prompt, LocalTurnSession.Listener listener) {
        if (stopped.get()) return;
        LocalGatewayReply.Result result;
        try (Reader response = Objects.requireNonNull(source.open(prompt))) {
            result = LocalGatewayReply.read(response, stopped::get, text -> {
                if (stopped.get()) return false;
                listener.onText(text);
                return !stopped.get();
            });
        } catch (OpenRejected rejected) {
            if (!stopped.get()) listener.onFailure(rejected.reason);
            return;
        } catch (SocketTimeoutException ignored) {
            result = LocalGatewayReply.Result.TIMED_OUT;
        } catch (IOException | RuntimeException ignored) {
            result = LocalGatewayReply.Result.READ_FAILED;
        }
        if (stopped.get()) return;
        if (result == LocalGatewayReply.Result.COMPLETE) listener.onComplete();
        else listener.onFailure(failureFor(result));
    }

    static LocalTurnController.Failure failureFor(LocalGatewayReply.Result result) {
        switch (result) {
            case TIMED_OUT: return LocalTurnController.Failure.TIMEOUT;
            case INVALID_REPLY: return LocalTurnController.Failure.INVALID_REPLY;
            case INCOMPLETE: return LocalTurnController.Failure.INCOMPLETE_REPLY;
            case LIMIT: return LocalTurnController.Failure.REPLY_LIMIT;
            default: return LocalTurnController.Failure.TRANSPORT;
        }
    }
}
