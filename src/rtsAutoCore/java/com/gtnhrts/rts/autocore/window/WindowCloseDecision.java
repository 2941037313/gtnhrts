package com.gtnhrts.rts.autocore.window;

import com.gtnhrts.rts.api.interact.CloseStatus;
import java.util.List;
import java.util.Objects;

/** Close/closed/window-lost cursor outcome; closeAllowed=true is required before sending a close. */
public record WindowCloseDecision(CloseStatus status, boolean closeAllowed, boolean cursorPending,
        String code, String messageKey, List<CursorRestoreStep> restorePlan) {
    public WindowCloseDecision {
        Objects.requireNonNull(status, "status");
        restorePlan = List.copyOf(Objects.requireNonNull(restorePlan, "restorePlan"));
        if (closeAllowed && status != CloseStatus.CLOSED) throw new IllegalArgumentException("closeAllowed requires CLOSED status decision");
    }
}
