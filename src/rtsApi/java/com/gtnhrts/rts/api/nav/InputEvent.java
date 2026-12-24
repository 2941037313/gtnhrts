package com.gtnhrts.rts.api.nav;

import java.util.Objects;

public record InputEvent(
        long tick,
        InputKind kind,
        InputOwner owner,
        int keyCode,
        int mouseButton,
        double cursorX,
        double cursorY,
        boolean synthetic) {

    public InputEvent {
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(owner, "owner");
        if (!Double.isFinite(cursorX) || !Double.isFinite(cursorY)) {
            throw new IllegalArgumentException("cursor coordinates must be finite");
        }
    }
}
