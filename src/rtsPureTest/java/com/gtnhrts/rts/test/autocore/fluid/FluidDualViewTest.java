package com.gtnhrts.rts.test.autocore.fluid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import com.gtnhrts.rts.autocore.fluid.FluidDualView;
import com.gtnhrts.rts.autocore.fluid.FluidEntity;
import com.gtnhrts.rts.autocore.fluid.FluidUnit;
import com.gtnhrts.rts.autocore.fluid.FluidViewMode;
import java.util.List;
import org.junit.jupiter.api.Test;

final class FluidDualViewTest {
    private static final StorageId STORAGE = new StorageId("fluid:test");
    private static final FluidKey WATER = FluidKey.of("water", "");
    private static final ItemKey CELL = ItemKey.of("ic2:cell", 0, "");
    private static final ItemKey BUCKET = ItemKey.of("minecraft:bucket", 0, "");

    private static FluidEntity entity(int slot, FluidContainerKind kind, ItemKey item, int count,
            FluidKey fluid, long mb, long cap, boolean whole) {
        return new FluidEntity(new SlotRef(STORAGE, slot == -1 ? -1 : slot), kind, item, count,
                fluid, mb, cap, whole, Confidence.OBSERVED, 100L);
    }

    @Test
    void fullCellHasExactlyOneEntryInEachSelectedViewAndSamePhysicalSlot() {
        FluidEntity cell = entity(3, FluidContainerKind.CELL, CELL, 1, WATER, 1000, 1000, true);
        List<StorageEntry> itemView = FluidDualView.project(List.of(cell), FluidViewMode.ITEM, STORAGE, 500L);
        List<StorageEntry> fluidView = FluidDualView.project(List.of(cell), FluidViewMode.FLUID, STORAGE, 500L);
        assertEquals(1, itemView.size());
        assertEquals(1, fluidView.size());
        StorageEntry item = itemView.get(0);
        assertEquals(new SlotRef(STORAGE, 3), item.slot());
        assertEquals(CELL, item.key());
        assertEquals(1L, item.amount());
        assertEquals(Unit.COUNT, item.unit());
        assertEquals(1, item.slotCapacity());
        assertEquals(500L, item.observedAt());
        assertEquals(Confidence.OBSERVED, item.confidence());
        StorageEntry fluid = fluidView.get(0);
        assertEquals(new SlotRef(STORAGE, 3), fluid.slot());
        assertEquals(WATER, fluid.key());
        assertEquals(1000L, fluid.amount());
        assertEquals(Unit.MB, fluid.unit());
        assertEquals(1000, fluid.slotCapacity());
        assertEquals(500L, fluid.observedAt());
        assertEquals(cell.slot(), FluidDualView.sourceSlotForFluid(cell));
        assertEquals(FluidUnit.MB_PER_BUCKET, FluidUnit.MB_PER_CELL);
        assertEquals(1000L, FluidUnit.MB_PER_BUCKET);
    }

    @Test
    void duplicatePhysicalSlotInInputIsRejectedWith010InsteadOfDoubleCounted() {
        FluidEntity first = entity(1, FluidContainerKind.CELL, CELL, 1, WATER, 1000, 1000, true);
        FluidEntity second = entity(1, FluidContainerKind.CELL, CELL, 1, WATER, 1000, 1000, true);
        for (FluidViewMode mode : FluidViewMode.values()) {
            IllegalArgumentException conflict = assertThrows(IllegalArgumentException.class,
                    () -> FluidDualView.project(List.of(first, second), mode, STORAGE, 1L));
            assertEquals("RTS-RES-010", conflict.getMessage());
        }
    }

    @Test
    void emptyContainersProjectItemOnlyAndTanksNeverProjectAsItems() {
        FluidEntity emptyBucket = entity(0, FluidContainerKind.BUCKET, BUCKET, 1, null, 0, 1000, true);
        FluidEntity emptyTank = entity(-1, FluidContainerKind.TANK, null, 1, null, 0, 8000, false);
        List<FluidEntity> entities = List.of(emptyTank, emptyBucket);
        List<StorageEntry> items = FluidDualView.project(entities, FluidViewMode.ITEM, STORAGE, 7L);
        assertEquals(1, items.size());
        assertEquals(BUCKET, items.get(0).key());
        assertEquals(0, items.get(0).slot().index());
        assertTrue(FluidDualView.project(entities, FluidViewMode.FLUID, STORAGE, 7L).isEmpty());
        FluidEntity filledTank = entity(-1, FluidContainerKind.TANK, null, 1, WATER, 600, 8000, false);
        assertTrue(FluidDualView.project(List.of(filledTank), FluidViewMode.ITEM, STORAGE, 7L).isEmpty());
        List<StorageEntry> out = FluidDualView.project(List.of(filledTank), FluidViewMode.FLUID, STORAGE, 7L);
        assertEquals(new SlotRef(STORAGE, -1), out.get(0).slot());
        assertEquals(600L, out.get(0).amount());
        assertEquals(8000, out.get(0).slotCapacity());
    }

    @Test
    void stackedCellsMultiplyPerContainerFluidAndCapacityWithoutLosingRemainder() {
        FluidEntity stack = entity(4, FluidContainerKind.CELL, CELL, 3, WATER, 1000, 1000, true);
        List<StorageEntry> items = FluidDualView.project(List.of(stack), FluidViewMode.ITEM, STORAGE, 5L);
        assertEquals(3L, items.get(0).amount());
        assertEquals(3, items.get(0).slotCapacity());
        List<StorageEntry> fluids = FluidDualView.project(List.of(stack), FluidViewMode.FLUID, STORAGE, 5L);
        assertEquals(3000L, fluids.get(0).amount());
        assertEquals(3000, fluids.get(0).slotCapacity());
        FluidEntity partialCells = entity(5, FluidContainerKind.ITEM_CONTAINER,
                ItemKey.of("mod:tank_cell", 0, ""), 2, WATER, 400, 1000, false);
        assertEquals(800L, FluidDualView.project(List.of(partialCells), FluidViewMode.FLUID, STORAGE, 5L)
                .get(0).amount());
        assertEquals(2L, FluidDualView.project(List.of(partialCells), FluidViewMode.ITEM, STORAGE, 5L)
                .get(0).amount());
    }

    @Test
    void projectionOrderIsPhysicalSlotOrderNotInputOrder() {
        FluidEntity slot5 = entity(5, FluidContainerKind.CELL, CELL, 1, WATER, 1000, 1000, true);
        FluidEntity slot2 = entity(2, FluidContainerKind.BUCKET, BUCKET, 1, WATER, 1000, 1000, true);
        List<StorageEntry> entries = FluidDualView.project(List.of(slot5, slot2), FluidViewMode.FLUID, STORAGE, 1L);
        assertEquals(List.of(2, 5), entries.stream().map(e -> e.slot().index()).toList());
        assertThrows(UnsupportedOperationException.class, () -> entries.clear());
        assertThrows(IllegalArgumentException.class, () -> FluidDualView.project(null, FluidViewMode.ITEM, STORAGE, 1L));
        assertThrows(IllegalArgumentException.class, () -> FluidDualView.project(List.of(), null, STORAGE, 1L));
        assertThrows(IllegalArgumentException.class, () -> FluidDualView.project(List.of(), FluidViewMode.ITEM, null, 1L));
        assertThrows(IllegalArgumentException.class, () -> FluidDualView.project(List.of(), FluidViewMode.ITEM, STORAGE, -1L));
        assertThrows(IllegalArgumentException.class, () -> FluidDualView.sourceSlotForFluid(null));
    }

    @Test
    void entityInvariantsRejectIllegalAmountsCountsKindsAndWholeUnitSplits() {
        assertThrows(IllegalArgumentException.class, () -> entity(0, FluidContainerKind.UNKNOWN, CELL, 1, WATER, 1, 1000, false));
        assertThrows(IllegalArgumentException.class, () -> entity(0, FluidContainerKind.CELL, CELL, 0, WATER, 1000, 1000, true));
        assertThrows(IllegalArgumentException.class, () -> entity(0, FluidContainerKind.CELL, CELL, 1, WATER, 1001, 1000, false));
        assertThrows(IllegalArgumentException.class, () -> entity(0, FluidContainerKind.CELL, CELL, 1, WATER, 500, 1000, true));
        assertThrows(IllegalArgumentException.class, () -> entity(0, FluidContainerKind.CELL, CELL, 1, null, 1, 1000, false));
        assertThrows(IllegalArgumentException.class, () -> entity(0, FluidContainerKind.CELL, CELL, 1, WATER, 0, 1000, true));
        assertThrows(IllegalArgumentException.class, () -> new FluidEntity(new SlotRef(STORAGE, 0),
                FluidContainerKind.CELL, CELL, 1, WATER, 1000, 1000, true, null, 0L));
        assertThrows(IllegalArgumentException.class, () -> new FluidEntity(new SlotRef(STORAGE, 0),
                FluidContainerKind.TANK, CELL, 1, WATER, 1000, 1000, false, Confidence.OBSERVED, 0L));
    }

    @Test
    void overflowWhenMultiplyingStackFluidOrCapacityNeverWraps() {
        FluidEntity huge = new FluidEntity(new SlotRef(STORAGE, 0), FluidContainerKind.TANK, null, 2,
                WATER, Long.MAX_VALUE, Long.MAX_VALUE, true, Confidence.OBSERVED, 0L);
        assertThrows(IllegalArgumentException.class,
                () -> FluidDualView.project(List.of(huge), FluidViewMode.FLUID, STORAGE, 0L));
        assertTrue(FluidDualView.project(List.of(huge), FluidViewMode.ITEM, STORAGE, 0L).isEmpty());
    }
}
