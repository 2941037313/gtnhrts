package com.gtnhrts.rts.api.ui;

import java.util.Objects;

public record UiResult(
        String requestId,
        boolean ok,
        String code,
        String messageKey,
        boolean pending,
        String nextRevision,
        Object data) {

    public UiResult {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isEmpty()) {
            throw new IllegalArgumentException("requestId must not be empty");
        }
    }
}
