package com.gtnhrts.rts.autocore.window;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import java.util.Objects;

/** Result of one snapshot or window-lost observation. Only CONFIRMED + clickable may click. */
public record WindowReadDecision(WindowPhase phase, boolean clickable, boolean fresh,
        boolean identityMatched, boolean synced, WindowIdentity identity, String code, String messageKey) {
    public WindowReadDecision {
        Objects.requireNonNull(phase, "phase");
        if (clickable && phase != WindowPhase.CONFIRMED) throw new IllegalArgumentException("only confirmed window is clickable");
    }
}
