package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.ext.ai.ConversationState;
import java.util.Objects;

/** Bounded ordered tool rounds; partial provider replies are retained but never reported COMPLETED. */
public final class ConversationController {
    private final int maxToolRounds;
    private ConversationState state = ConversationState.IDLE;
    private final StringBuilder partial = new StringBuilder();
    private int rounds;
    private boolean partialReply;
    public ConversationController(int maxToolRounds) {
        if (maxToolRounds <= 0) throw new IllegalArgumentException("maxToolRounds must be positive");
        this.maxToolRounds = maxToolRounds;
    }
    public synchronized ConversationState state() { return state; }
    public synchronized int rounds() { return rounds; }
    public synchronized int maxToolRounds() { return maxToolRounds; }
    public synchronized boolean partialReply() { return partialReply; }
    public synchronized String partialText() { return partial.toString(); }
    public synchronized boolean beginProvider() {
        if (state != ConversationState.IDLE && state != ConversationState.COMPLETED && state != ConversationState.STREAMING
                && state != ConversationState.CALLING_PROVIDER) return false;
        if (rounds > maxToolRounds) return false;
        state = ConversationState.CALLING_PROVIDER; return true;
    }
    public synchronized boolean startStreaming() {
        if (state != ConversationState.CALLING_PROVIDER) return false;
        state = ConversationState.STREAMING; return true;
    }
    public synchronized boolean appendPartial(String chunk) {
        if (state != ConversationState.STREAMING || chunk == null) return false;
        if (partial.length() + chunk.length() > 65536) return false;
        partial.append(chunk); partialReply = true; return true;
    }
    public synchronized boolean providerCompleted() {
        if (state != ConversationState.STREAMING && state != ConversationState.CALLING_PROVIDER) return false;
        state = ConversationState.COMPLETED; return true;
    }
    public synchronized boolean providerInterrupted() {
        if (state != ConversationState.STREAMING && state != ConversationState.CALLING_PROVIDER) return false;
        state = ConversationState.FAILED; return true;
    }
    public synchronized boolean beginToolRound(boolean approvalPending) {
        if (state != ConversationState.STREAMING && state != ConversationState.CALLING_PROVIDER) return false;
        if (rounds >= maxToolRounds) { state = ConversationState.FAILED; return false; }
        rounds++;
        state = approvalPending ? ConversationState.WAITING_APPROVAL : ConversationState.EXECUTING_TOOL;
        return true;
    }
    public synchronized boolean toolApproved() {
        if (state != ConversationState.WAITING_APPROVAL) return false;
        state = ConversationState.EXECUTING_TOOL; return true;
    }
    public synchronized boolean toolFinished(boolean success) {
        if (state != ConversationState.EXECUTING_TOOL) return false;
        if (!success) { state = ConversationState.FAILED; return true; }
        state = rounds < maxToolRounds ? ConversationState.CALLING_PROVIDER : ConversationState.COMPLETED;
        return true;
    }
    public synchronized boolean cancel() {
        if (state == ConversationState.CANCELLED) return true;
        if (state == ConversationState.COMPLETED || state == ConversationState.FAILED) return false;
        state = ConversationState.CANCELLED; return true;
    }
}
