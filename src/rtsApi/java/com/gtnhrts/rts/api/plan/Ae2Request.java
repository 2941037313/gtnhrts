package com.gtnhrts.rts.api.plan;

import java.util.Objects;

/** C05 AE2 request draft/projection; continuationOf is null for a first request. */
public record Ae2Request(String requestId, String orderId, String stageId, String continuationOf, Ae2RequestKind kind,
        String gridIdentity, String terminalRef, String key, int requested, int confirmed, Ae2RequestState state,
        long submittedTick, String evidence) {
    public Ae2Request {
        requireText(requestId, "requestId");
        requireText(orderId, "orderId");
        requireText(stageId, "stageId");
        if (continuationOf != null && continuationOf.isBlank()) {
            throw new IllegalArgumentException("continuationOf must be null or non-blank");
        }
        Objects.requireNonNull(kind, "kind");
        requireText(gridIdentity, "gridIdentity");
        requireText(terminalRef, "terminalRef");
        requireText(key, "key");
        if (requested < 0 || confirmed < 0 || submittedTick < 0) {
            throw new IllegalArgumentException("requested, confirmed and submittedTick must be >= 0");
        }
        if (confirmed > requested) {
            throw new IllegalArgumentException("confirmed must not exceed requested");
        }
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(evidence, "evidence");
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
