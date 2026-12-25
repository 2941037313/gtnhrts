package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.resource.Unit;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.autocore.fluid.*;
import com.gtnhrts.rts.autocore.plan.fluid.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FluidDualViewPlanTest {

    @Test
    void fullCellIsOneEntryPerViewAndEmptyBucketIsNotFluid() {
        var water = PlanFixtures.fluid("water");
        StorageId storage = new StorageId("test:dual_view");
        SlotRef fullSlot = new SlotRef(storage, 0);
        SlotRef emptySlot = new SlotRef(storage, 1);
        FluidEntity full = new FluidEntity(fullSlot, FluidContainerKind.CELL,
                PlanFixtures.item("cell"), 1, water, 1_000, 1_000, true,
                Confidence.OBSERVED, 1);
        FluidEntity empty = new FluidEntity(emptySlot, FluidContainerKind.BUCKET,
                PlanFixtures.item("bucket"), 1, null, 0, 1_000, true,
                Confidence.OBSERVED, 1);
        List<StorageEntry> itemView = FluidDualView.project(List.of(full, empty),
                FluidViewMode.ITEM, storage, 1);
        List<StorageEntry> fluidView = FluidDualView.project(List.of(full, empty),
                FluidViewMode.FLUID, storage, 1);
        assertEquals(2, itemView.size());
        assertEquals(1, fluidView.size());
        StorageEntry fluidEntry = fluidView.get(0);
        assertEquals(fullSlot, fluidEntry.slot());
        assertEquals(water, fluidEntry.key());
        assertEquals(1_000, fluidEntry.amount());
        assertEquals(Unit.MB, fluidEntry.unit());
        assertEquals(1_000, fluidEntry.slotCapacity());
        assertEquals(PlanFixtures.item("cell"), itemView.get(0).key());
        assertEquals(Unit.COUNT, itemView.get(0).unit());
        assertEquals(1, itemView.get(0).amount());
        assertEquals(PlanFixtures.item("bucket"), itemView.get(1).key());
        assertEquals(Unit.COUNT, itemView.get(1).unit());
        assertEquals(0, fluidView.stream().filter(e -> e.slot().equals(emptySlot)).count());
    }

    @Test
    void samePhysicalSlotObservedTwiceIsRejectedByP038DualView() {
        var water = PlanFixtures.fluid("water");
        var lava = PlanFixtures.fluid("lava");
        StorageId storage = new StorageId("test:dual_occupied");
        SlotRef slot = new SlotRef(storage, 0);
        FluidEntity first = new FluidEntity(slot, FluidContainerKind.CELL,
                PlanFixtures.item("cell"), 1, water, 1_000, 1_000, true,
                Confidence.OBSERVED, 1);
        FluidEntity second = new FluidEntity(slot, FluidContainerKind.CELL,
                PlanFixtures.item("cell"), 1, lava, 1_000, 1_000, true,
                Confidence.OBSERVED, 1);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> FluidDualView.project(List.of(first, second), FluidViewMode.ITEM, storage, 1));
        assertTrue(error.getMessage().contains(FluidDualView.DUAL_OCCUPANCY));
        assertTrue(error.getMessage().contains("RTS-RES-010"));
    }

    @Test
    void matchingCarrierAnnotationCountsOnceButDoubleViewOrShortCarrierIs015() {
        var water = PlanFixtures.fluid("water");
        FluidStageSpec spec = FluidFixtures.stage(0, 1, List.of(FluidFixtures.demand(water,
                1_000, FluidContainerKind.BUCKET, 1_000, true)), List.of(), 1_000, 0);
        FluidCarrier full = new FluidCarrier(water, FluidContainerKind.BUCKET, 1_000, 1, 1_000,
                true);
        FluidPlanResult once = FluidPlanPass.plan(spec, FluidFixtures.stock(water, 1_000),
                List.of(full));
        assertTrue(once.feasible());
        assertEquals(Map.of(water, 1_000), once.consumedMb());
        assertEquals(1_000, once.allocations().get(0).startMb());
        assertEquals(0, once.allocations().get(0).residueMb());
        assertTrue(once.drainResidueMb().isEmpty());

        FluidPlanResult twice = FluidPlanPass.plan(spec, FluidFixtures.stock(water, 1_000),
                List.of(full, full));
        assertFalse(twice.feasible());
        assertEquals("RTS-PLAN-015", twice.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.carrier_stock_mismatch",
                twice.diagnostics().get(0).messageKey());
        assertEquals(1_000, twice.diagnostics().get(0).args().get("stockMb"));
        assertEquals(2_000, twice.diagnostics().get(0).args().get("carrierMb"));
        assertTrue(twice.consumedMb().isEmpty());
        assertTrue(twice.allocations().isEmpty());

        FluidCarrier half = new FluidCarrier(water, FluidContainerKind.BUCKET, 1_000, 1, 500,
                false);
        FluidPlanResult shortCarrier = FluidPlanPass.plan(spec,
                FluidFixtures.stock(water, 1_000), List.of(half));
        assertFalse(shortCarrier.feasible());
        assertEquals("RTS-PLAN-015", shortCarrier.statusCode());
        assertEquals(500, shortCarrier.diagnostics().get(0).args().get("carrierMb"));
        assertTrue(shortCarrier.consumedMb().isEmpty());
    }

    @Test
    void emptyCarrierNeverBecomesFluidAndUnknownCarrierIs002() {
        var water = PlanFixtures.fluid("water");
        FluidStageSpec spec = FluidFixtures.stage(0, 1, List.of(FluidFixtures.demand(water,
                1_000, FluidContainerKind.BUCKET, 1_000, true)), List.of(), 1_000, 0);
        FluidCarrier empty = new FluidCarrier(water, FluidContainerKind.BUCKET, 1_000, 1, 0,
                true);
        FluidPlanResult noFluid = FluidPlanPass.plan(spec, Map.of(), List.of(empty));
        assertFalse(noFluid.feasible());
        assertEquals("RTS-PLAN-007", noFluid.statusCode());
        assertTrue(noFluid.consumedMb().isEmpty());
        assertTrue(noFluid.allocations().isEmpty());

        FluidCarrier unknown = new FluidCarrier(water, FluidContainerKind.UNKNOWN, 1_000, 1,
                1_000, true);
        FluidStageSpec emptyStage = FluidFixtures.stage(0, 1, List.of(), List.of(), 0, 0);
        FluidPlanResult rejected = FluidPlanPass.plan(emptyStage,
                FluidFixtures.stock(water, 1_000), List.of(unknown));
        assertFalse(rejected.feasible());
        assertEquals("RTS-PLAN-002", rejected.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.unknown_carrier",
                rejected.diagnostics().get(0).messageKey());
        assertTrue(rejected.consumedMb().isEmpty());
    }

    @Test
    void superTankAnnotationUsesStockOnceAndRejectsUnknownMixedOrOverStock() {
        var water = PlanFixtures.fluid("water");
        var lava = PlanFixtures.fluid("lava");
        StorageId storage = new StorageId("test:super_tank");
        SlotRef slot = new SlotRef(storage, 0);
        SuperTankState known = new SuperTankState(storage, slot, water, 1_000, 2_000, 1,
                Confidence.OBSERVED);
        FluidStageSpec spec = FluidFixtures.stage(0, 1, List.of(FluidFixtures.demand(water,
                1_000, FluidContainerKind.TANK, 2_000, false)), List.of(), 1_000, 0);
        FluidPlanResult accepted = FluidPlanPass.plan(spec,
                FluidFixtures.stock(water, 1_000), List.of(), List.of(known));
        assertTrue(accepted.feasible());
        assertEquals(Map.of(water, 1_000), accepted.consumedMb());
        assertEquals(1_000, accepted.allocations().get(0).startMb());

        SuperTankState unknown = new SuperTankState(storage, slot, null, 0, 2_000, 1,
                Confidence.UNKNOWN);
        FluidPlanResult unknownResult = FluidPlanPass.plan(spec,
                FluidFixtures.stock(water, 1_000), List.of(), List.of(unknown));
        assertFalse(unknownResult.feasible());
        assertEquals("RTS-PLAN-002", unknownResult.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.unknown_super_tank",
                unknownResult.diagnostics().get(0).messageKey());
        assertTrue(unknownResult.consumedMb().isEmpty());

        SuperTankState lavaState = new SuperTankState(storage, slot, lava, 1_000, 2_000, 1,
                Confidence.OBSERVED);
        FluidPlanResult mixed = FluidPlanPass.plan(spec,
                FluidFixtures.stock(water, 1_000, lava, 1_000), List.of(),
                List.of(known, lavaState));
        assertFalse(mixed.feasible());
        assertEquals("RTS-PLAN-002", mixed.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.mixed_super_tank",
                mixed.diagnostics().get(0).messageKey());

        SuperTankState overStock = new SuperTankState(storage, slot, water, 1_500, 2_000, 1,
                Confidence.OBSERVED);
        FluidPlanResult over = FluidPlanPass.plan(spec, FluidFixtures.stock(water, 1_000),
                List.of(), List.of(overStock));
        assertFalse(over.feasible());
        assertEquals("RTS-PLAN-015", over.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.tank_stock_mismatch",
                over.diagnostics().get(0).messageKey());
        assertEquals(1_500, over.diagnostics().get(0).args().get("tankMb"));
    }
}
