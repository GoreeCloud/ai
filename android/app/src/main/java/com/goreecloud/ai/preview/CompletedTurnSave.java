package com.goreecloud.ai.preview;

/** One explicit review gate per volatile turn session. Not an account authorization boundary. */
final class CompletedTurnSave {
    interface Destination {
        void append(long conversationId, long revision, String prompt, String reply);
    }

    static final class Review {
        final long conversationId, revision, turnId;
        final String prompt, reply;
        private Review(long conversationId, long revision, LocalTurnController.Snapshot turn) {
            this.conversationId=conversationId; this.revision=revision; this.turnId=turn.id;
            this.prompt=turn.prompt; this.reply=turn.reply;
        }
    }

    private final LocalTurnSession session;
    private final Destination destination;
    private Review pending;
    private long lastAttempted;

    CompletedTurnSave(LocalTurnSession session, Destination destination) {
        this.session=java.util.Objects.requireNonNull(session);
        this.destination=java.util.Objects.requireNonNull(destination);
    }

    /** No storage write occurs until the caller explicitly confirms this exact review. */
    synchronized Review prepare(long conversationId,long revision) {
        pending=null;
        if(conversationId<=0 || revision<0 || revision==Long.MAX_VALUE)
            throw new IllegalArgumentException("Select an available conversation");
        LocalTurnController.Snapshot current=session.snapshot();
        if(current.phase!=LocalTurnController.Phase.COMPLETE || current.id<=lastAttempted)
            throw new IllegalStateException("No new completed response to save");
        WorkspaceRules.text(current.prompt,PersonalConversationStore.MAX_PROMPT_BYTES,true);
        WorkspaceRules.text(current.reply,PersonalConversationStore.MAX_REPLY_BYTES,true);
        pending=new Review(conversationId,revision,current);
        return pending;
    }

    synchronized void cancel() { pending=null; }

    synchronized void cancel(Review review) {
        if(pending==review) pending=null;
    }

    /** Caller presents reviewed destination and text before invocation, on its owning thread. */
    synchronized void confirm(Review approved) {
        if(approved==null || pending!=approved)
            throw new IllegalStateException("Save review is no longer active");
        pending=null;
        synchronized(session) {
            LocalTurnController.Snapshot current=session.snapshot();
            if(current.phase!=LocalTurnController.Phase.COMPLETE || current.id!=approved.turnId
                    || current.id<=lastAttempted || !current.prompt.equals(approved.prompt)
                    || !current.reply.equals(approved.reply))
                throw new IllegalStateException("Response changed; review again");
            // Do not silently retry even if a persistence failure leaves the outcome uncertain.
            lastAttempted=current.id;
            destination.append(approved.conversationId,approved.revision,approved.prompt,approved.reply);
        }
    }
}
