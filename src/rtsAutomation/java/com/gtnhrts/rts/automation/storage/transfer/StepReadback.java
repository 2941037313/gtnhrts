package com.gtnhrts.rts.automation.storage.transfer;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.autocore.transfer.exec.StepObservation;
import java.util.*;

/** Pure slot projection of an already observed P041 window snapshot; no separate inventory cache. */
public final class StepReadback {
    private StepReadback() { }
    public record SlotView(boolean exists, String token, int count, int maxStack) {
        public boolean empty() { return count == 0; }
    }
    private static final SlotView MISSING = new SlotView(false, "", 0, 0);
    public static int containerWindowSlots(WindowSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        return snapshot.identity().slotCount() - 36;
    }
    public static SlotView slot(WindowSnapshot snapshot, boolean playerSide, int storageIndex) {
        if (snapshot == null || storageIndex < 0) return MISSING;
        int containerSlots = containerWindowSlots(snapshot);
        if (containerSlots < 0) return MISSING;
        int windowIndex = playerSide ? containerSlots + storageIndex : storageIndex;
        if (playerSide && storageIndex >= 36 || windowIndex < 0 || windowIndex >= snapshot.identity().slotCount()) return MISSING;
        for (WindowSlot slot : snapshot.slots()) if (slot.index() == windowIndex)
            return new SlotView(true, slot.itemToken() == null ? "" : slot.itemToken(), slot.count(), slot.maxStack());
        return MISSING;
    }
    /** Builds the before facts for one step from a single confirmed window snapshot. */
    public static StepObservation before(int stepIndex, String sourceToken, int sourceCount, int sourceMax,
            String destToken, int destCount, String cursorToken, int cursorCount, long tick) {
        return new StepObservation(stepIndex, sourceCount, sourceCount, destCount, destCount,
                cursorToken, cursorCount, cursorToken, cursorCount, List.of(), true, false, tick, false);
    }
    public static boolean sameStableView(WindowSnapshot a, WindowSnapshot b, boolean sourceIsPlayer, int sourceIndex,
            boolean destIsPlayer, int destIndex) {
        if (a == null || b == null || !a.identity().equals(b.identity())) return false;
        SlotView as = slot(a, sourceIsPlayer, sourceIndex), bs = slot(b, sourceIsPlayer, sourceIndex);
        SlotView ad = slot(a, destIsPlayer, destIndex), bd = slot(b, destIsPlayer, destIndex);
        return as.equals(bs) && ad.equals(bd) && a.cursor().equals(b.cursor());
    }
}
