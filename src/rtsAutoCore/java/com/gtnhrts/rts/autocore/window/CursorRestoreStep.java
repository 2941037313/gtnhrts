package com.gtnhrts.rts.autocore.window;

import com.gtnhrts.rts.api.interact.SlotRole;
import java.util.Objects;

/** One legal PLACE return step for restoring the cursor before closing; never a DROP. */
public record CursorRestoreStep(int windowSlot, SlotRole role, int amount, int maxStack) {
    public CursorRestoreStep {
        Objects.requireNonNull(role, "role");
        if (windowSlot < 0 || amount <= 0 || maxStack <= 0 || amount > maxStack) {
            throw new IllegalArgumentException("cursor restore step");
        }
    }
}
