package com.gtnhrts.rts.test.autocore.fluid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.autocore.fluid.ContainerReturn;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import com.gtnhrts.rts.autocore.fluid.FluidTransferMath;
import com.gtnhrts.rts.autocore.fluid.FluidTransferMath.FillInput;
import com.gtnhrts.rts.autocore.fluid.FluidTransferPlan;
import com.gtnhrts.rts.autocore.fluid.SuperTankState;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class SuperTankReturnTest {
    private static final StorageId TANK_ID = new StorageId("fluid:supertank");
    private static final SlotRef TANK_SLOT = new SlotRef(TANK_ID, -1);
    private static final FluidKey WATER = FluidKey.of("water", "");
    private static final ItemKey CELL = ItemKey.of("ic2:cell", 0, "");
    private static final SlotRef SOURCE = new SlotRef(new StorageId("fluid:src"), 2);
    private static final SlotRef DEST = new SlotRef(new StorageId("fluid:dst"), 0);

    @Test
    void singleFluidStateRecordsActualMbAndUnknownIsNotZeroFact() {
        SuperTankState full = new SuperTankState(TANK_ID, TANK_SLOT, WATER, 2500L, 2500L, 100L,
                Confidence.OBSERVED);
        assertEquals(0L, full.freeMb());
        assertFalse(full.isUnknown());
        SuperTankState partial = new SuperTankState(TANK_ID, TANK_SLOT, WATER, 600L, 2500L, 101L,
                Confidence.OBSERVED);
        assertEquals(1900L, partial.freeMb());
        assertEquals(600L, partial.amountMb());
        SuperTankState unknown = new SuperTankState(TANK_ID, TANK_SLOT, null, 0L, 2500L, 102L,
                Confidence.UNKNOWN);
        assertTrue(unknown.isUnknown());
        assertTrue(unknown.fluid() == null);
        assertThrows(IllegalArgumentException.class, () -> new SuperTankState(TANK_ID, TANK_SLOT,
                WATER, 2501L, 2500L, 0L, Confidence.OBSERVED));
        assertThrows(IllegalArgumentException.class, () -> new SuperTankState(TANK_ID, TANK_SLOT,
                WATER, 0L, 2500L, 0L, Confidence.OBSERVED));
        assertThrows(IllegalArgumentException.class, () -> new SuperTankState(TANK_ID, TANK_SLOT,
                null, 1L, 2500L, 0L, Confidence.UNKNOWN));
        assertThrows(IllegalArgumentException.class, () -> new SuperTankState(TANK_ID,
                new SlotRef(new StorageId("other"), 0), WATER, 1L, 2500L, 0L, Confidence.OBSERVED));
        assertThrows(IllegalArgumentException.class, () -> new SuperTankState(TANK_ID, TANK_SLOT,
                WATER, 1L, 0L, 0L, Confidence.OBSERVED));
    }

    @Test
    void boundary05ThreeFullCellsInto2500TankMoves2000ReturnsTwoShellsAndKeepsOneFull() {
        FluidTransferPlan plan = FluidTransferMath.planDrain(3000L, new FluidTransferMath.DrainInput(
                SOURCE, TANK_SLOT, WATER, CELL, FluidContainerKind.CELL, 1000L, 1000L, 3, true,
                2500L, 3, 64));
        assertEquals(2000L, plan.movedMb());
        assertEquals(2, plan.moves().size());
        assertEquals(2, plan.shellsReturned());
        assertEquals(3 - plan.shellsReturned(), 1, "one full cell was not partially drained");
        assertEquals(1000L, plan.shortfallMb());
        for (FluidTransferPlan.FluidMove move : plan.moves()) {
            assertEquals(1000L, move.mb());
            assertEquals(CELL, move.containerItem());
            assertEquals(1, move.containerCount());
            assertTrue(move.wholeUnit());
        }
        SuperTankState after = new SuperTankState(TANK_ID, TANK_SLOT, WATER,
                2000L, 2500L, 10L, Confidence.OBSERVED);
        assertEquals(500L, after.freeMb(), "2500 capacity leaves 500 mB headroom, no rounding");
    }

    @Test
    void boundary06Tank2500FillsOnlyTwoFullCellsLeaving500InTank() {
        FluidTransferPlan plan = FluidTransferMath.planFill(2500L, new FillInput(TANK_SLOT, DEST,
                WATER, CELL, FluidContainerKind.CELL, 1000L, 3, 2500L, true, 64));
        assertEquals(2000L, plan.movedMb());
        assertEquals(500L, plan.remainderMb());
        assertEquals(0L, plan.shortfallMb());
        assertEquals(2, plan.moves().size());
        for (FluidTransferPlan.FluidMove move : plan.moves()) {
            assertEquals(1000L, move.mb());
            assertEquals(CELL, move.containerItem());
            assertTrue(move.wholeUnit());
        }
        assertEquals("", plan.errorCode());
        SuperTankState after = new SuperTankState(TANK_ID, TANK_SLOT, WATER,
                500L, 2500L, 11L, Confidence.OBSERVED);
        assertEquals(500L, after.amountMb());
        assertEquals(2, plan.moves().size(), "third cell is not invented for the 500 mB remainder");
    }

    @Test
    void boundary07NoEmptyShellDestinationMeansNoDrainAndNoShellInvented() {
        FluidTransferPlan blocked = FluidTransferMath.planDrain(1000L, new FluidTransferMath.DrainInput(
                SOURCE, TANK_SLOT, WATER, CELL, FluidContainerKind.CELL, 1000L, 1000L, 1, true,
                2500L, 0, 64));
        assertEquals(0L, blocked.movedMb());
        assertEquals(0, blocked.shellsReturned());
        assertTrue(blocked.moves().isEmpty());
        assertEquals(1000L, blocked.shortfallMb());
        assertEquals("RTS-RES-016", blocked.errorCode());
        ContainerReturn none = ContainerReturn.notReturnable(SOURCE, CELL, 1);
        assertFalse(none.placeable());
        assertTrue(none.allowedDestinations().isEmpty());
        assertEquals(1, none.shellCount());
        assertEquals("", blocked.moves().stream().filter(m -> m.containerItem() != null).map(Object::toString)
                .reduce("", (a, b) -> a + b));
    }

    @Test
    void shellReturnRequiresConfirmedAllowedDestinationsAndDefensiveCopies() {
        List<SlotRef> allowed = new ArrayList<>(List.of(SOURCE, new SlotRef(new StorageId("fluid:bag"), 8), SOURCE));
        ContainerReturn placeable = new ContainerReturn(SOURCE, CELL, 2, allowed, true);
        allowed.clear();
        assertEquals(2, placeable.allowedDestinations().size());
        assertTrue(placeable.placeable());
        assertEquals(2, placeable.shellCount());
        assertThrows(UnsupportedOperationException.class, () -> placeable.allowedDestinations().add(DEST));
        assertThrows(IllegalArgumentException.class, () -> new ContainerReturn(SOURCE, CELL, 1, List.of(), true));
        assertThrows(IllegalArgumentException.class, () -> new ContainerReturn(SOURCE, CELL, 0, List.of(SOURCE), true));
        assertThrows(IllegalArgumentException.class, () -> new ContainerReturn(null, CELL, 1, List.of(SOURCE), true));
        assertThrows(IllegalArgumentException.class, () -> new ContainerReturn(SOURCE, CELL, -1, List.of(SOURCE), false));
        assertThrows(IllegalArgumentException.class, () -> new ContainerReturn(SOURCE, CELL, 1, null, false));
    }
}
