package com.gtnhrts.rts.autocore.transfer.exec;

import com.gtnhrts.rts.api.interact.ClickReceipt;
import java.util.List;

/** Same-endpoint before/after facts. Counts are readback evidence, not planned amounts. */
public record StepObservation(int stepIndex, long beforeSourceAmount, long afterSourceAmount,
        long beforeDestAmount, long afterDestAmount, String cursorBeforeToken, int cursorBeforeCount,
        String cursorAfterToken, int cursorAfterCount, List<ClickReceipt> clickReceipts,
        boolean windowConfirmed, boolean windowLost, long observedAtTick, boolean dualViewFluid) {
    public StepObservation {
        if (stepIndex < 0 || beforeSourceAmount < 0 || afterSourceAmount < 0 || beforeDestAmount < 0
                || afterDestAmount < 0 || cursorBeforeCount < 0 || cursorAfterCount < 0 || observedAtTick < 0)
            throw new IllegalArgumentException("observation bounds");
        cursorBeforeToken = cursorBeforeToken == null ? "" : cursorBeforeToken;
        cursorAfterToken = cursorAfterToken == null ? "" : cursorAfterToken;
        clickReceipts = List.copyOf(java.util.Objects.requireNonNull(clickReceipts, "clickReceipts"));
    }
}
