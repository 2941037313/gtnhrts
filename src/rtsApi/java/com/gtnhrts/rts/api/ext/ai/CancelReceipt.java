package com.gtnhrts.rts.api.ext.ai;

import java.util.Objects;

public record CancelReceipt(String requestId, ToolRequestState state, boolean cancelRequested, String code) {
    public CancelReceipt {
        Objects.requireNonNull(requestId, "requestId"); Objects.requireNonNull(state, "state");
        code = code == null ? "" : code;
    }
}
