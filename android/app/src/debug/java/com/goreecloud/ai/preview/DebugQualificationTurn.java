package com.goreecloud.ai.preview;

import java.util.concurrent.Executor;

/** An explicitly started, single debug turn. Never persists or retries a prompt. */
final class DebugQualificationTurn implements AutoCloseable {
    private final LocalTurnSession session = new LocalTurnSession();
    private final long id;
    private boolean closed;

    static DebugQualificationTurn begin(int port, String credential, String prompt,
            Executor reader, Executor stopWorker) {
        return new DebugQualificationTurn(prompt, prepareCall(port, credential, prompt, reader, stopWorker));
    }

    /** Prepare a prompt-only call for a caller's session without starting any network work. */
    static LocalTurnSession.ProviderCall prepareCall(int port, String credential, String prompt,
            Executor reader, Executor stopWorker) {
        return makeCall(prompt, LocalQualificationRequest.create(port, credential, prompt), reader, stopWorker);
    }

    static LocalTurnSession.ProviderCall prepareCallWithPrevious(int port, String credential, String prompt,
            Executor reader, Executor stopWorker, LocalTurnController.Snapshot previous) {
        return makeCall(prompt, LocalQualificationRequest.createWithSelectedHistory(port, credential, prompt, previous),
                reader, stopWorker);
    }

    static DebugQualificationTurn beginWithSelectedHistory(int port, String credential, String prompt,
            Executor reader, Executor stopWorker, LocalTurnController.Snapshot... selected) {
        // Validate and copy the explicitly selected context before any network work can be queued.
        LocalQualificationRequest request =
                LocalQualificationRequest.createWithSelectedHistory(port, credential, prompt, selected);
        return new DebugQualificationTurn(prompt, makeCall(prompt, request, reader, stopWorker));
    }

    private static LocalTurnSession.ProviderCall makeCall(String prompt, LocalQualificationRequest request,
            Executor reader, Executor stopWorker) {
        return new LocalGatewayTurnCall(reader,
                LocalQualificationHttpSource.prepared(prompt, request, stopWorker));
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
