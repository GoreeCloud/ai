package com.goreecloud.ai.preview;

import java.util.concurrent.Executor;

/** An explicitly started, single debug turn. Never persists or retries a prompt. */
final class DebugQualificationTurn implements AutoCloseable {
    private final LocalTurnSession session = new LocalTurnSession();
    private final long id;
    private boolean closed;

    static DebugQualificationTurn begin(int port, String credential, String prompt,
            Executor reader, Executor stopWorker) {
        // Fail before enqueueing if the operator-supplied request is invalid.
        LocalQualificationRequest.create(port, credential, prompt);
        return new DebugQualificationTurn(prompt, new LocalGatewayTurnCall(reader,
                new LocalQualificationHttpSource(port, credential, stopWorker)));
    }

    DebugQualificationTurn(String prompt, LocalTurnSession.ProviderCall selected) {
        id = session.start(prompt, selected);
    }

    synchronized LocalTurnController.Snapshot snapshot() {
        return session.snapshot();
    }

    synchronized LocalTurnSession.Cancellation cancel() {
        return closed ? LocalTurnSession.Cancellation.NOT_RUNNING : session.cancel(id);
    }

    synchronized LocalTurnSession.Cancellation abandon() {
        if (closed) return LocalTurnSession.Cancellation.NOT_RUNNING;
        closed = true;
        try {
            return session.cancel(id);
        } finally {
            // A view or account change drops the in-memory turn, even when transport stop fails.
            session.clear();
        }
    }

    @Override public void close() {
        abandon();
    }
}
