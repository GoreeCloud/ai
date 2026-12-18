package com.goreecloud.ai.preview;

/** One explicit review gate per volatile turn session. Not an account authorization boundary. */
final class CompletedTurnSave {
    interface Destination {
        void append(long conversationId, long revision, String prompt, String reply);
    }

    enum Outcome { SAVED, REVIEW_EXPIRED, SAVE_UNCONFIRMED }

    private static final class ReviewExpired extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        ReviewExpired(String message) { super(message); }
    }

    static final class Review {
        final long conversationId, revision, turnId;
        final String prompt, reply;
        private final CompletedTurnSave owner;
        private Outcome outcome;
        private Review(CompletedTurnSave owner, long conversationId, long revision, LocalTurnController.Snapshot turn) {
            this.owner = owner;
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
        pending=new Review(this,conversationId,revision,current);
        return pending;
    }

    /** Read-only eligibility; does not prepare a review, read storage or write data. */
    synchronized boolean canReview(long turnId) {
        LocalTurnController.Snapshot current=session.snapshot();
        return current.id==turnId && current.phase==LocalTurnController.Phase.COMPLETE
                && current.id>lastAttempted;
    }

    synchronized Outcome outcomeOf(Review review) {
        return review!=null && review.owner==this ? review.outcome : null;
    }

    synchronized void cancel() { pending=null; }

    synchronized void cancel(Review review) {
        if(pending==review) pending=null;
    }

    /** A stale review never attempts a write; a storage exception leaves the outcome unconfirmed. */
    synchronized Outcome confirmForReview(Review approved) {
        if (approved == null || approved.owner != this) return Outcome.REVIEW_EXPIRED;
        if (approved.outcome != null) return approved.outcome;
        try {
            confirm(approved);
            return Outcome.SAVED;
        } catch (ReviewExpired ignored) {
            return Outcome.REVIEW_EXPIRED;
        } catch (RuntimeException ignored) {
            return Outcome.SAVE_UNCONFIRMED;
        }
    }

    /** Caller presents reviewed destination and text before invocation, on its owning thread. */
    synchronized void confirm(Review approved) {
        if(approved==null || pending!=approved)
            throw new ReviewExpired("Save review is no longer active");
        pending=null;
        synchronized(session) {
            LocalTurnController.Snapshot current=session.snapshot();
            if(current.phase!=LocalTurnController.Phase.COMPLETE || current.id!=approved.turnId
                    || current.id<=lastAttempted || !current.prompt.equals(approved.prompt)
                    || !current.reply.equals(approved.reply))
                throw new ReviewExpired("Response changed; review again");
            // Do not silently retry even if a persistence failure leaves the outcome uncertain.
            lastAttempted=current.id;
            try {
                destination.append(approved.conversationId,approved.revision,approved.prompt,approved.reply);
                approved.outcome = Outcome.SAVED;
            } catch (RuntimeException error) {
                approved.outcome = Outcome.SAVE_UNCONFIRMED;
                throw error;
            }
        }
    }
}
