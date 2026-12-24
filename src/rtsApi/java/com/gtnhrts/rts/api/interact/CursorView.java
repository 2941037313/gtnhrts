package com.gtnhrts.rts.api.interact;

/** Read-only cursor stack; itemToken may be null/empty only when count is 0. */
public record CursorView(String itemToken, int count) {

    public CursorView {
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0");
        }
        if (count > 0 && (itemToken == null || itemToken.isEmpty())) {
            throw new IllegalArgumentException("non-empty cursor needs an itemToken");
        }
    }
}
