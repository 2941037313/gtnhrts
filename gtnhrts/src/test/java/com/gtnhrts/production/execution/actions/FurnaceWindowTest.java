package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FurnaceWindowTest {
    @Test
    void partiallyCollectedBrickBatchNeedsOneMoreSmeltAfterFlameWentOut() {
        FurnaceWindow window = new FurnaceWindow(1, 0, 0, 130, false);
        assertTrue(window.needsFuel());
        assertEquals(200, window.fuelDeficit(1, 200, 0));
    }

    @Test
    void twoUnfiredBricksCannotFinishOnOneLog() {
        FurnaceWindow window = new FurnaceWindow(2, 0, 0, 0, false);
        assertTrue(window.needsFuel());
        int ticks = window.fuelDeficit(2, 200, 0);
        assertEquals(2, MachineProcessAction.FurnaceFuelLogic.computeFuelItemsToLoad(ticks, 300, 6, 64));
        assertEquals(100, new FurnaceWindow(2, 1, 0, 0, false).fuelDeficit(2, 200, 300));
    }

    @Test
    void eitherBurnProgressOrLitBlockKeepsAnOccupiedFurnaceActive() {
        FurnaceWindow active = new FurnaceWindow(2, 0, 300, 100, false);
        assertTrue(active.cooking());
        assertFalse(active.needsFuel());
        assertEquals(0, active.fuelDeficit(2, 200, 0));
        FurnaceWindow delayed = new FurnaceWindow(1, 0, 0, 0, true);
        assertTrue(delayed.cooking());
        assertFalse(delayed.needsFuel());
    }

    @Test
    void spentOrStillLitEmptyFurnaceDoesNotRequestFuelOrBlockCollection() {
        for (boolean lit : new boolean[]{false, true}) {
            FurnaceWindow empty = new FurnaceWindow(0, 0, lit ? 150 : 0, 0, lit);
            assertFalse(empty.needsFuel());
            assertFalse(empty.cooking());
        }
        assertFalse(new FurnaceWindow(2, 1, 0, 0, false).needsFuel());
    }
    @Test
    void frozenFuelSlotNeedsOneFreshWindowPerCollectedBatch() {
        var refresh = new FurnaceWindow.Refresh();
        var stale = new FurnaceWindow(64, 1, 0, 0, false);
        for (int i = 0; i < 29; i++) assertFalse(refresh.needed(stale, 0));
        assertTrue(refresh.needed(stale, 0));
        for (int i = 0; i < 600; i++) assertFalse(refresh.needed(stale, 0));
        var partial = new FurnaceWindow(1, 1, 0, 0, false);
        for (int i = 0; i < 29; i++) assertFalse(refresh.needed(partial, 3));
        assertTrue(refresh.needed(partial, 3));
    }

    @Test
    void realProgressEmptyAndKnownFuelShortagesDoNotCauseReopens() {
        var refresh = new FurnaceWindow.Refresh();
        for (int i = 0; i < 200; i++) {
            assertFalse(refresh.needed(new FurnaceWindow(1, 0, 300 - i, i, true), 0));
        }
        for (int i = 0; i < 80; i++) assertFalse(refresh.needed(new FurnaceWindow(1, 0, 0, 0, false), 0));
        for (int i = 0; i < 80; i++) assertFalse(refresh.needed(new FurnaceWindow(0, 1, 0, 0, false), 0));
    }
}
