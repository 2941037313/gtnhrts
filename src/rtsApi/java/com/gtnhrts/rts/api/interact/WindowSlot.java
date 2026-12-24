package com.gtnhrts.rts.api.interact;

import java.util.Objects;

/** Read-only slot view; itemToken is the canonical item key and may be null/empty when count is 0. */
public record WindowSlot(int index, SlotRole role, String itemToken, int count, int maxStack) {

    public WindowSlot {
        if (index < 0) {
            throw new IllegalArgumentException("index must be >= 0");
        }
        Objects.requireNonNull(role, "role");
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0");
        }
        if (maxStack < 0) {
            throw new IllegalArgumentException("maxStack must be >= 0");
        }
        if (count > 0 && (itemToken == null || itemToken.isEmpty())) {
            throw new IllegalArgumentException("non-empty slot needs an itemToken");
        }
    }
}
