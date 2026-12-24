package com.gtnhrts.rts.api.ext.ai;

import java.util.Objects;

public record ApprovalBinding(String approvalId, String requestId, String tool, String target, long quantity,
        String scope, String planHash, String argsHash, String playerId, String sessionId, long expiresAtMs) {
    public ApprovalBinding {
        Objects.requireNonNull(approvalId, "approvalId"); Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(tool, "tool"); Objects.requireNonNull(target, "target");
        Objects.requireNonNull(scope, "scope"); Objects.requireNonNull(planHash, "planHash");
        Objects.requireNonNull(argsHash, "argsHash"); Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(sessionId, "sessionId");
        if (approvalId.isBlank() || planHash.length() != 64 || argsHash.length() != 64 || quantity < 0) {
            throw new IllegalArgumentException("invalid approval binding");
        }
    }
}
