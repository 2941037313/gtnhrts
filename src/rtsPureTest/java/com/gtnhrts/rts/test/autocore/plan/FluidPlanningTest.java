package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import com.gtnhrts.rts.autocore.plan.fluid.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FluidPlanningTest {

    @Test
    void stock1500ForWholeUnitStart2000IsMissingFluid007AndCreditsNothing() {
        var water = PlanFixtures.fluid("water");
        FluidDemand demand = FluidFixtures.demand(water, 600, FluidContainerKind.BUCKET, 1_000,
                true);
        FluidStageSpec spec = FluidFixtures.stage(0, 2, List.of(demand), List.of(), 2_000, 800);
        FluidPlanResult result = FluidPlanPass.plan(spec, FluidFixtures.stock(water, 1_500));
        assertFalse(result.feasible());
        assertEquals("RTS-PLAN-007", result.statusCode());
        assertTrue(result.allocations().isEmpty());
        assertTrue(result.byproducts().isEmpty());
        assertTrue(result.consumedMb().isEmpty());
        assertTrue(result.guaranteedOutputsMb().isEmpty());
        assertTrue(result.chancedOutputsMb().isEmpty());
        assertTrue(result.drainResidueMb().isEmpty());
        assertTrue(result.requiredPorts().isEmpty() && result.flags().isEmpty());
        PlanDiagnostic diagnostic = result.diagnostics().get(0);
        assertEquals("RTS-PLAN-007", diagnostic.code());
        assertEquals("rts.automation.plan.fluid.diag.missing_fluid", diagnostic.messageKey());
        assertEquals(1_200, diagnostic.args().get("requiredMb"));
        assertEquals(2_000, diagnostic.args().get("startMb"));
        assertEquals(1_500, diagnostic.args().get("availableMb"));
    }

    @Test
    void sharedFluidGroupIsExplicitOneFluidOnlyAndConsumedCountedOnce() {
        var water = PlanFixtures.fluid("water");
        var lava = PlanFixtures.fluid("lava");
        var shared = new com.gtnhrts.rts.api.machine.PortId("p:shared_fluid");
        FluidDemand waterDemand = FluidFixtures.demand(water, 300, FluidContainerKind.TANK, 1_000,
                false);
        FluidStageSpec oneFluid = FluidFixtures.stage(0, 1, List.of(waterDemand), List.of(),
                300, 0, Set.of(shared), Set.of(shared));
        FluidPlanResult merged = FluidPlanPass.plan(oneFluid, FluidFixtures.stock(water, 300));
        assertTrue(merged.feasible());
        assertEquals(Map.of(water, 300), merged.consumedMb());
        assertEquals(Set.of(shared), merged.requiredPorts());
        assertTrue(merged.flags().containsAll(Set.of(StageFlag.FLUID, StageFlag.SHARED_PORT)));
        assertEquals(1, merged.allocations().size());

        // Two same-fluid draws on one explicit shared feed are counted at their real combined
        // amount once per draw, never duplicated merely because the port is shared.
        FluidStageSpec twoDraws = FluidFixtures.stage(0, 1, List.of(waterDemand, waterDemand),
                List.of(), 600, 0, Set.of(shared), Set.of(shared));
        FluidPlanResult combined = FluidPlanPass.plan(twoDraws,
                FluidFixtures.stock(water, 600));
        assertTrue(combined.feasible());
        assertEquals(Map.of(water, 600), combined.consumedMb());
        assertEquals(2, combined.allocations().size());
        assertTrue(combined.flags().contains(StageFlag.SHARED_PORT));
        assertEquals(300, combined.allocations().get(0).consumedMb());
        assertEquals(300, combined.allocations().get(1).consumedMb());

        FluidDemand lavaDemand = FluidFixtures.demand(lava, 300, FluidContainerKind.TANK, 1_000,
                false);
        FluidStageSpec mixed = FluidFixtures.stage(0, 1, List.of(waterDemand, lavaDemand),
                List.of(), 600, 0, Set.of(shared), Set.of(shared));
        FluidPlanResult conflict = FluidPlanPass.plan(mixed,
                FluidFixtures.stock(water, 300, lava, 300));
        assertFalse(conflict.feasible());
        assertEquals("RTS-PLAN-015", conflict.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.shared_fluid_conflict",
                conflict.diagnostics().get(0).messageKey());
        assertTrue(conflict.consumedMb().isEmpty());

        // Without explicit sharedPorts, equal ports are not inferred to be shared.
        FluidStageSpec unshared = FluidFixtures.stage(0, 1, List.of(waterDemand, lavaDemand),
                List.of(), 600, 0, Set.of(shared), Set.of());
        FluidPlanResult parallel = FluidPlanPass.plan(unshared,
                FluidFixtures.stock(water, 300, lava, 300));
        assertTrue(parallel.feasible());
        assertFalse(parallel.flags().contains(StageFlag.SHARED_PORT));
        assertEquals(Map.of(lava, 300, water, 300), parallel.consumedMb());
    }

    @Test
    void inputCapacityAndMixedItemFluidStockAreRejectedWithoutHalfResults() {
        var water = PlanFixtures.fluid("water");
        var lava = PlanFixtures.fluid("lava");
        FluidDemand waterDemand = FluidFixtures.demand(water, 600, FluidContainerKind.TANK, 1_000,
                false);
        FluidDemand lavaDemand = FluidFixtures.demand(lava, 600, FluidContainerKind.TANK, 1_000,
                false);
        FluidStageSpec overInput = FluidFixtures.stage(0, 1, List.of(waterDemand, lavaDemand),
                List.of(), 1_000, 0);
        FluidPlanResult capacity = FluidPlanPass.plan(overInput,
                FluidFixtures.stock(water, 600, lava, 600));
        assertFalse(capacity.feasible());
        assertEquals("RTS-PLAN-015", capacity.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.input_capacity",
                capacity.diagnostics().get(0).messageKey());
        assertTrue(capacity.allocations().isEmpty() && capacity.consumedMb().isEmpty());

        ItemKey ingot = PlanFixtures.item("ingot");
        LinkedHashMap<ResourceKey, Integer> mixedStock = new LinkedHashMap<>();
        mixedStock.put(ingot, 64);
        mixedStock.put(water, 600);
        FluidStageSpec waterOnly = FluidFixtures.stage(0, 1, List.of(waterDemand), List.of(),
                1_000, 0);
        FluidPlanResult mixed = FluidPlanPass.plan(waterOnly, mixedStock);
        assertFalse(mixed.feasible());
        assertEquals("RTS-PLAN-015", mixed.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.mixed_unit_stock",
                mixed.diagnostics().get(0).messageKey());
        assertTrue(mixed.consumedMb().isEmpty() && mixed.guaranteedOutputsMb().isEmpty());
    }

    @Test
    void unknownKindsAndInvalidConstructorArgumentsAreRejectedNotGuessed() {
        var water = PlanFixtures.fluid("water");
        FluidDemand unknownDemand = FluidFixtures.demand(water, 100,
                FluidContainerKind.UNKNOWN, 1_000, false);
        FluidStageSpec demandSpec = FluidFixtures.stage(0, 1, List.of(unknownDemand), List.of(),
                1_000, 0);
        FluidPlanResult demandResult = FluidPlanPass.plan(demandSpec,
                FluidFixtures.stock(water, 100));
        assertFalse(demandResult.feasible());
        assertEquals("RTS-PLAN-002", demandResult.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.unknown_container",
                demandResult.diagnostics().get(0).messageKey());

        FluidOutput unknownOutput = new FluidOutput(water, 100, true,
                FluidContainerKind.UNKNOWN, 1_000);
        FluidStageSpec outputSpec = FluidFixtures.stage(0, 1, List.of(),
                List.of(unknownOutput), 0, 1_000);
        FluidPlanResult outputResult = FluidPlanPass.plan(outputSpec, Map.of());
        assertFalse(outputResult.feasible());
        assertEquals("RTS-PLAN-002", outputResult.statusCode());
        assertTrue(outputResult.guaranteedOutputsMb().isEmpty());

        assertThrows(IllegalArgumentException.class, () -> FluidFixtures.demand(water, 0,
                FluidContainerKind.TANK, 1_000, false));
        assertThrows(IllegalArgumentException.class, () -> FluidFixtures.stage(0, 0,
                List.of(), List.of(), 0, 0));
        assertThrows(IllegalArgumentException.class, () -> FluidFixtures.stage(0, 1,
                List.of(), List.of(), -1, 0));
        assertThrows(IllegalArgumentException.class, () -> FluidFixtures.stage(0, 1, 0,
                List.of(), List.of(), 0, 0, Set.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new FluidCarrier(water,
                FluidContainerKind.BUCKET, 1_000, 1, 500, true));
        assertThrows(IllegalArgumentException.class, () -> new FluidCarrier(water,
                FluidContainerKind.BUCKET, 1_000, 1, 1_001, false));
    }

    @Test
    void outputMapAndAllocationOrderAreDeterministicByCanonicalKey() {
        var water = PlanFixtures.fluid("water");
        var lava = PlanFixtures.fluid("lava");
        FluidDemand waterDemand = FluidFixtures.demand(water, 240, FluidContainerKind.TANK, 1_000,
                false);
        FluidDemand lavaDemand = FluidFixtures.demand(lava, 170, FluidContainerKind.SUPER_TANK,
                1_000, false);
        FluidStageSpec spec = FluidFixtures.stage(0, 2, List.of(waterDemand, lavaDemand),
                List.of(), 1_000, 0);
        Map<ResourceKey, Integer> stock = FluidFixtures.stock(water, 480, lava, 340);
        FluidPlanResult first = FluidPlanPass.plan(spec, stock);
        FluidPlanResult second = FluidPlanPass.plan(spec, stock);
        assertTrue(first.feasible());
        assertEquals(first, second);
        List<String> keys = new ArrayList<>();
        for (ResourceKey key : first.consumedMb().keySet()) {
            keys.add(key.canonical());
        }
        List<String> sorted = new ArrayList<>(keys);
        sorted.sort(String::compareTo);
        assertEquals(sorted, keys);
        assertEquals(Map.of(water, 480, lava, 340), first.consumedMb());
        assertEquals(2, first.allocations().size());
        assertTrue(first.drainResidueMb().isEmpty());
    }
}

final class FluidFixtures {

    private FluidFixtures() {
    }

    static FluidDemand demand(com.gtnhrts.rts.api.resource.FluidKey fluid, int mbPerBatch,
            FluidContainerKind kind, int capacityMb, boolean wholeUnitOnly) {
        return new FluidDemand(fluid, mbPerBatch, kind, capacityMb, wholeUnitOnly);
    }

    static FluidOutput output(com.gtnhrts.rts.api.resource.FluidKey fluid, int mbPerBatch,
            boolean guaranteed, FluidContainerKind kind, int capacityMb) {
        return new FluidOutput(fluid, mbPerBatch, guaranteed, kind, capacityMb);
    }

    static FluidStageSpec stage(int index, int batches, List<FluidDemand> demands,
            List<FluidOutput> outputs, int inCap, int outCap) {
        return new FluidStageSpec(index, batches, 1, demands, outputs, inCap, outCap, Set.of(),
                Set.of());
    }

    static FluidStageSpec stage(int index, int batches, List<FluidDemand> demands,
            List<FluidOutput> outputs, int inCap, int outCap, Set<com.gtnhrts.rts.api.machine.PortId> fluidPorts,
            Set<com.gtnhrts.rts.api.machine.PortId> sharedPorts) {
        return stage(index, batches, 1, demands, outputs, inCap, outCap, fluidPorts, sharedPorts);
    }

    static FluidStageSpec stage(int index, int batches, int quantum, List<FluidDemand> demands,
            List<FluidOutput> outputs, int inCap, int outCap, Set<com.gtnhrts.rts.api.machine.PortId> fluidPorts,
            Set<com.gtnhrts.rts.api.machine.PortId> sharedPorts) {
        return new FluidStageSpec(index, batches, quantum, demands, outputs, inCap, outCap,
                fluidPorts, sharedPorts);
    }

    static Map<ResourceKey, Integer> stock(Object... pairs) {
        LinkedHashMap<ResourceKey, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((ResourceKey) pairs[i], (Integer) pairs[i + 1]);
        }
        return map;
    }
}
