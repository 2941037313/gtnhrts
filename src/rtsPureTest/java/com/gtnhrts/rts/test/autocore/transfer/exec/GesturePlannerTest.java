package com.gtnhrts.rts.test.autocore.transfer.exec;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.autocore.transfer.exec.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class GesturePlannerTest {
    private static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    private static final SlotRef FROM = new SlotRef(new StorageId("chest"), 0);
    private static final SlotRef TO = new SlotRef(new StorageId("player"), 3);
    private static TransferStep step(long amount) { return new TransferStep(0, FROM, TO, STONE, amount, Unit.COUNT, false); }
    private static StepObservation before(long source, long dest) {
        return new StepObservation(0, source, source, dest, dest, "", 0, "", 0, List.of(), true, false, 10L, false);
    }
    private static StepObservation before(long source, long dest, boolean confirmed) {
        return new StepObservation(0, source, source, dest, dest, "", 0, "", 0, List.of(), confirmed, !confirmed, 10L, false);
    }
    @Test void policyDefaultsAndBoundsAreTickBased() {
        TransferExecPolicy p = TransferExecPolicy.defaults();
        assertEquals(20, p.clickTimeoutTicks()); assertEquals(2, p.settleTicks()); assertEquals(10, p.maxClicksPerStep());
        assertEquals(8, p.maxSinglePlaceClicks()); assertEquals(10, p.cursorResolveTicks()); assertEquals(16, p.maxCachedRuns());
        assertThrows(IllegalArgumentException.class, () -> new TransferExecPolicy(0, 2, 10, 8, 10, 16));
        assertThrows(IllegalArgumentException.class, () -> new TransferExecPolicy(20, 2, 4, 8, 10, 16));
    }
    @Test void wholeStackUsesOneLeftPickupAndOneLeftPlace() {
        GesturePlanner planner = new GesturePlanner();
        StepGesture g = planner.plan(step(16), before(16, 0), TransferExecPolicy.defaults());
        assertTrue(g.supported()); assertEquals(2, g.intents().size());
        assertEquals(new ClickIntent(ClickKind.PICKUP, 0, 0, STONE.canonical(), 16), g.intents().get(0));
        assertEquals(new ClickIntent(ClickKind.PLACE, 3, 0, "", 0), g.intents().get(1));
    }
    @Test void rightHalfPickupThenLeftPlaceIsMinimalForOddAndEvenStacks() {
        GesturePlanner planner = new GesturePlanner();
        for (int source : new int[]{15, 16}) {
            long half = (source + 1L) / 2L;
            StepGesture g = planner.plan(step(half), before(source, 0), TransferExecPolicy.defaults());
            assertTrue(g.supported()); assertEquals(2, g.intents().size());
            // P041 authorizeClick validates expectedCount against the pre-click slot count; the
            // right-click half pickup therefore carries the full source stack, not the taken half.
            assertEquals(ClickKind.PICKUP, g.intents().get(0).kind()); assertEquals(1, g.intents().get(0).button()); assertEquals(source, g.intents().get(0).expectedCount());
            assertEquals(ClickKind.PLACE, g.intents().get(1).kind()); assertEquals(0, g.intents().get(1).button()); assertEquals(0, g.intents().get(1).expectedCount());
        }
    }
    @Test void exactSmallBatchIsLeftPickupRightPlacesAndRemainderBackToSource() {
        GesturePlanner planner = new GesturePlanner();
        StepGesture g = planner.plan(step(3), before(16, 0), TransferExecPolicy.defaults());
        assertTrue(g.supported()); assertEquals(5, g.intents().size());
        assertEquals(new ClickIntent(ClickKind.PICKUP, 0, 0, STONE.canonical(), 16), g.intents().get(0));
        for (int i = 1; i <= 3; i++) { assertEquals(ClickKind.PLACE, g.intents().get(i).kind()); assertEquals(3, g.intents().get(i).slot()); assertEquals(1, g.intents().get(i).button()); assertEquals(i - 1, g.intents().get(i).expectedCount()); assertEquals(i == 1 ? "" : STONE.canonical(), g.intents().get(i).expectedItemToken()); }
        assertEquals(new ClickIntent(ClickKind.PLACE, 0, 0, "", 0), g.intents().get(4));
        assertEquals(13L, 16L - 3L);
    }
    @Test void batchBeyondSinglePlaceOrStepBudgetFailsClosedWithZeroClicks() {
        GesturePlanner planner = new GesturePlanner();
        StepGesture tooManySingles = planner.plan(step(9), before(16, 0), TransferExecPolicy.defaults());
        assertFalse(tooManySingles.supported()); assertEquals("RTS-INT-016", tooManySingles.unsupportedCode()); assertTrue(tooManySingles.intents().isEmpty());
        TransferExecPolicy fourMax = new TransferExecPolicy(20, 2, 4, 3, 10, 16);
        StepGesture tooManyClicks = planner.plan(step(3), before(16, 0), fourMax);
        assertFalse(tooManyClicks.supported()); assertEquals("RTS-INT-016", tooManyClicks.unsupportedCode());
    }
    @Test void sourceDestCapacityWholeContainerAndWindowPreconditionsUseExistingCodes() {
        GesturePlanner planner = new GesturePlanner();
        assertEquals("RTS-RES-017", planner.plan(step(32), before(20, 0), TransferExecPolicy.defaults()).unsupportedCode());
        assertEquals("RTS-RES-016", planner.plan(step(8), before(16, 60), TransferExecPolicy.defaults()).unsupportedCode());
        TransferStep wholeContainer = new TransferStep(0, FROM, TO, STONE, 8, Unit.COUNT, true);
        assertEquals("RTS-RES-016", planner.plan(wholeContainer, before(16, 0), TransferExecPolicy.defaults()).unsupportedCode());
        assertEquals("RTS-INT-006", planner.plan(step(16), before(16, 0, false), TransferExecPolicy.defaults()).unsupportedCode());
        StepObservation dirty = new StepObservation(0, 16, 16, 0, 0, STONE.canonical(), 2, STONE.canonical(), 2, List.of(), true, false, 10L, false);
        assertEquals("RTS-INT-016", planner.plan(step(16), dirty, TransferExecPolicy.defaults()).unsupportedCode());
        FluidKey water = FluidKey.of("water", "");
        TransferStep fluid = new TransferStep(0, FROM, TO, water, 1000, Unit.MB, false);
        assertEquals("RTS-INT-016", planner.plan(fluid, before(1000, 0), TransferExecPolicy.defaults()).unsupportedCode());
    }
    @Test void clickIntentAndGestureShapesRejectUnsafeValues() {
        assertThrows(IllegalArgumentException.class, () -> new ClickIntent(ClickKind.DROP, 0, 0, STONE.canonical(), 1));
        assertThrows(IllegalArgumentException.class, () -> new ClickIntent(ClickKind.QUICK_MOVE, 0, 0, STONE.canonical(), 1));
        assertThrows(IllegalArgumentException.class, () -> new ClickIntent(ClickKind.PICKUP, -1, 0, STONE.canonical(), 1));
        assertThrows(IllegalArgumentException.class, () -> new ClickIntent(ClickKind.PICKUP, 0, 2, STONE.canonical(), 1));
        assertThrows(IllegalArgumentException.class, () -> new StepGesture(0, List.of(), null));
        assertThrows(IllegalArgumentException.class, () -> new StepGesture(0, List.of(new ClickIntent(ClickKind.PICKUP, 0, 0, STONE.canonical(), 1)), "RTS-INT-016"));
    }
}
