package com.gtnhrts.rts.test.autocore.fluid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import com.gtnhrts.rts.autocore.fluid.FluidTransferMath;
import com.gtnhrts.rts.autocore.fluid.FluidTransferMath.DrainInput;
import com.gtnhrts.rts.autocore.fluid.FluidTransferMath.FillInput;
import com.gtnhrts.rts.autocore.fluid.FluidTransferPlan;
import java.util.List;
import org.junit.jupiter.api.Test;

final class FluidTransferMathTest {
    private static final StorageId STORAGE = new StorageId("fluid:math");
    private static final SlotRef SOURCE = new SlotRef(STORAGE, 0);
    private static final SlotRef TARGET = new SlotRef(STORAGE, 1);
    private static final FluidKey WATER = FluidKey.of("water", "");
    private static final ItemKey BUCKET = ItemKey.of("minecraft:bucket", 0, "");
    private static final ItemKey CELL = ItemKey.of("ic2:cell", 0, "");

    private static FillInput fill(FluidContainerKind kind, long cap, int containers, long source,
            ItemKey item, boolean whole, int steps) {
        return new FillInput(SOURCE, TARGET, WATER, item, kind, cap, containers, source, whole, steps);
    }

    private static DrainInput drain(FluidContainerKind kind, long cap, long per, int containers,
            boolean whole, long targetFree, int shells, int steps) {
        return new DrainInput(SOURCE, TARGET, WATER, CELL, kind, cap, per, containers, whole, targetFree, shells, steps);
    }

    private static void assertInvariant(FluidTransferPlan plan) {
        assertEquals(plan.requestedMb() - plan.movedMb() - plan.remainderMb(), plan.shortfallMb());
        assertEquals(plan.movedMb(), plan.moves().stream().mapToLong(FluidTransferPlan.FluidMove::mb).sum());
        for (int i = 0; i < plan.moves().size(); i++) assertEquals(i, plan.moves().get(i).index());
    }

    @Test
    void boundary02Requested600WithOnlyWholeBucketsIsRefused008WithNoHalfMove() {
        FluidTransferPlan plan = FluidTransferMath.planFill(600L, fill(FluidContainerKind.BUCKET, 1000,
                1, 1000, BUCKET, true, 64));
        assertInvariant(plan);
        assertEquals(0L, plan.movedMb());
        assertEquals(0L, plan.remainderMb());
        assertEquals(600L, plan.shortfallMb());
        assertEquals("RTS-RES-008", plan.errorCode());
        assertTrue(plan.moves().isEmpty());
        assertEquals(0, plan.shellsReturned());
    }

    @Test
    void boundary03TankWithOnly600CannotPretendToFillAWhole1000Bucket() {
        FluidTransferPlan plan = FluidTransferMath.planFill(1000L, fill(FluidContainerKind.BUCKET, 1000,
                1, 600, BUCKET, true, 64));
        assertInvariant(plan);
        assertEquals("RTS-RES-008", plan.errorCode());
        assertEquals(0L, plan.movedMb());
        assertEquals(0L, plan.remainderMb());
        assertTrue(plan.moves().isEmpty());
        // The partialable tank case may move only what really exists.
        FluidTransferPlan partial = FluidTransferMath.planFill(1000L, fill(FluidContainerKind.TANK, 1000,
                1, 600, null, false, 64));
        assertInvariant(partial);
        assertEquals(600L, partial.movedMb());
        assertEquals(400L, partial.remainderMb());
        assertEquals(0L, partial.shortfallMb());
        assertEquals("", partial.errorCode());
        assertEquals(600L, partial.moves().get(0).mb());
        assertTrue(!partial.moves().get(0).wholeUnit());
    }

    @Test
    void boundary04PartialContainerRecordsActual400AndLeavesRemainder600() {
        ItemKey partial = ItemKey.of("mod:fluid_canister", 0, "");
        FluidTransferPlan plan = FluidTransferMath.planFill(1000L, fill(FluidContainerKind.ITEM_CONTAINER,
                1000, 1, 400, partial, false, 64));
        assertInvariant(plan);
        assertEquals(400L, plan.movedMb());
        assertEquals(600L, plan.remainderMb());
        assertEquals(0L, plan.shortfallMb());
        assertEquals(1, plan.moves().size());
        assertEquals(400L, plan.moves().get(0).mb());
        assertEquals(partial, plan.moves().get(0).containerItem());
        assertEquals(1, plan.moves().get(0).containerCount());
        assertEquals("", plan.errorCode());
        assertEquals(0, plan.shellsReturned());
        assertThrows(UnsupportedOperationException.class, () -> plan.moves().clear());
    }

    @Test
    void wholeCellsProduceOneFullContainerMovePerUnitAndNeverRoundTheTankRemainder() {
        FluidTransferPlan plan = FluidTransferMath.planFill(2500L, fill(FluidContainerKind.CELL, 1000,
                3, 2500, CELL, true, 64));
        assertInvariant(plan);
        assertEquals(2000L, plan.movedMb());
        assertEquals(500L, plan.remainderMb());
        assertEquals(0L, plan.shortfallMb());
        assertEquals(2, plan.moves().size());
        for (FluidTransferPlan.FluidMove move : plan.moves()) {
            assertEquals(1000L, move.mb());
            assertEquals(CELL, move.containerItem());
            assertEquals(1, move.containerCount());
            assertTrue(move.wholeUnit());
        }
        assertEquals("", plan.errorCode());
        assertEquals(2000L, plan.movedMb(), "never emits an unsupported third partial cell");
    }

    @Test
    void partialFillingManyContainersRespectsAvailableContainersAndMaxSteps() {
        FluidTransferPlan enough = FluidTransferMath.planFill(2500L, fill(FluidContainerKind.ITEM_CONTAINER,
                1000, 3, 5000, CELL, false, 64));
        assertInvariant(enough);
        assertEquals(2500L, enough.movedMb());
        assertEquals(0L, enough.remainderMb());
        assertEquals(3, enough.moves().size());
        assertEquals(List.of(1000L, 1000L, 500L), enough.moves().stream().map(FluidTransferPlan.FluidMove::mb).toList());
        FluidTransferPlan capped = FluidTransferMath.planFill(3000L, fill(FluidContainerKind.ITEM_CONTAINER,
                1000, 3, 5000, CELL, false, 2));
        assertInvariant(capped);
        assertEquals("RTS-RES-016", capped.errorCode());
        assertEquals(2000L, capped.movedMb());
        assertEquals(0L, capped.remainderMb());
        assertEquals(1000L, capped.shortfallMb());
        assertEquals(2, capped.moves().size());
        FluidTransferPlan sourceLimited = FluidTransferMath.planFill(3000L, fill(FluidContainerKind.TANK,
                1000, 2, 1500, null, false, 64));
        assertInvariant(sourceLimited);
        assertEquals(1500L, sourceLimited.movedMb());
        assertEquals(1500L, sourceLimited.remainderMb());
        assertEquals(0L, sourceLimited.shortfallMb());
    }

    @Test
    void drainFullCellsIntoSuperTankStopsAtCapacityWithoutSplittingThirdCell() {
        FluidTransferPlan plan = FluidTransferMath.planDrain(3000L, drain(FluidContainerKind.CELL, 1000,
                1000, 3, true, 2500, 3, 64));
        assertInvariant(plan);
        assertEquals(2000L, plan.movedMb());
        assertEquals(1000L, plan.shortfallMb());
        assertEquals(2, plan.shellsReturned());
        assertEquals(2, plan.moves().size());
        for (FluidTransferPlan.FluidMove move : plan.moves()) {
            assertEquals(1000L, move.mb());
            assertEquals(CELL, move.containerItem());
            assertTrue(move.wholeUnit());
        }
        assertEquals("RTS-RES-016", plan.errorCode());
    }

    @Test
    void drainWholeUnitRefusesWhenDestinationHasLessThanOneFullUnit() {
        FluidTransferPlan plan = FluidTransferMath.planDrain(1000L, drain(FluidContainerKind.CELL, 1000,
                1000, 1, true, 500, 4, 64));
        assertInvariant(plan);
        assertEquals(0L, plan.movedMb());
        assertEquals(0, plan.shellsReturned());
        assertTrue(plan.moves().isEmpty());
        assertEquals("RTS-RES-016", plan.errorCode());
        FluidTransferPlan partialRequest = FluidTransferMath.planDrain(600L, drain(FluidContainerKind.CELL,
                1000, 1000, 1, true, 5000, 4, 64));
        assertEquals("RTS-RES-008", partialRequest.errorCode());
        assertEquals(0L, partialRequest.movedMb());
        assertEquals(0, partialRequest.shellsReturned());
    }

    @Test
    void partialDrainOf400EmptiesContainerAndCreatesExactlyOneShellOnlyBecauseItWasEmptied() {
        FluidTransferPlan partial = FluidTransferMath.planDrain(1000L, new DrainInput(SOURCE, TARGET,
                WATER, CELL, FluidContainerKind.ITEM_CONTAINER, 1000, 400, 1, false, 5000, 2, 64));
        assertInvariant(partial);
        assertEquals(400L, partial.movedMb());
        assertEquals(600L, partial.remainderMb());
        assertEquals(1, partial.shellsReturned());
        assertEquals(1, partial.moves().size());
        assertEquals(400L, partial.moves().get(0).mb());
        assertEquals(CELL, partial.moves().get(0).containerItem());
        assertEquals("", partial.errorCode());
    }

    @Test
    void invalidRequestsAndRecordsRejectWithoutProducingHalfPlan() {
        assertThrows(IllegalArgumentException.class, () -> FluidTransferMath.planFill(0L,
                fill(FluidContainerKind.BUCKET, 1000, 1, 1000, BUCKET, true, 1)));
        assertThrows(IllegalArgumentException.class, () -> FluidTransferMath.planFill(10L,
                fill(FluidContainerKind.TANK, 0, 1, 1000, null, false, 1)));
        assertThrows(IllegalArgumentException.class, () -> FluidTransferMath.planFill(10L, null));
        assertThrows(IllegalArgumentException.class, () -> FluidTransferMath.planDrain(10L, null));
        assertThrows(IllegalArgumentException.class, () -> new FluidTransferPlan(10L, 8L, 3L, 0L,
                List.of(), 0, ""));
        assertThrows(IllegalArgumentException.class, () -> new FluidTransferPlan(10L, 1L, 0L, 8L,
                List.of(), 0, ""));
        assertThrows(IllegalArgumentException.class, () -> new FluidTransferPlan(0L, 0L, 0L, 0L,
                List.of(), 0, "BAD"));
        FluidTransferPlan plan = FluidTransferMath.planFill(100L, fill(FluidContainerKind.TANK, 1000,
                1, 100, null, false, 64));
        assertEquals(1, plan.moves().size());
        assertEquals(0, plan.moves().get(0).index());
    }
}
