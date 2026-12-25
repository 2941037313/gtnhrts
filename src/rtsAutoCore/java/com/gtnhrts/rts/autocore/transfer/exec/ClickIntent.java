package com.gtnhrts.rts.autocore.transfer.exec;

import com.gtnhrts.rts.api.interact.ClickKind;
import java.util.Objects;

/** Deliberately only PICKUP/PLACE: destructive/aggregate click kinds are outside this version. */
public record ClickIntent(ClickKind kind, int slot, int button, String expectedItemToken, int expectedCount) {
    public ClickIntent {
        Objects.requireNonNull(kind, "kind");
        if (kind != ClickKind.PICKUP && kind != ClickKind.PLACE) throw new IllegalArgumentException("unsupported click intent");
        if (slot < 0 || (button != 0 && button != 1) || expectedCount < 0) throw new IllegalArgumentException("click intent");
        if (expectedCount > 0 && (expectedItemToken == null || expectedItemToken.isEmpty())) throw new IllegalArgumentException("expected token required");
        if (expectedItemToken == null) expectedItemToken = "";
    }
}
