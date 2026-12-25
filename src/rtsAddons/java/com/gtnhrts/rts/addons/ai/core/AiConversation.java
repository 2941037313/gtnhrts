package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.ext.ai.ConversationState;
import java.util.Objects;

/** Immutable sanitized conversation summary: no prompt/result plaintext, only state, round count and partial flag. */
public record AiConversation(String conversationId, ConversationState state, int toolRounds, boolean partialReply,
        String argsDigest, long updatedAtMs) {
    public AiConversation {
        Objects.requireNonNull(conversationId, "conversationId"); Objects.requireNonNull(state, "state");
        Objects.requireNonNull(argsDigest, "argsDigest");
        if (toolRounds < 0 || updatedAtMs < 0) throw new IllegalArgumentException("negative conversation metadata");
    }
    public static AiConversation idle(String id, long atMs) {
        return new AiConversation(id, ConversationState.IDLE, 0, false,
                ApprovalService.hashCanonical(java.util.Map.of()), atMs);
    }
}
