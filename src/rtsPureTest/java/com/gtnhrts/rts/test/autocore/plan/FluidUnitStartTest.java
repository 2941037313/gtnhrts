package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import com.gtnhrts.rts.autocore.plan.fluid.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FluidUnitStartTest {

    @Test
    void sixHundredPerBatchTwiceWithWholeUnitsGivesStart2000Consumed1200Residue800() {
        var water = PlanFixtures.fluid("water");
        FluidDemand demand = FluidFixtures.demand(water, 600, FluidContainerKind.BUCKET, 1_000,
                true);
        FluidStageSpec spec = FluidFixtures.stage(0, 2, List.of(demand), List.of(), 2_000, 800);
        FluidPlanResult result = FluidPlanPass.plan(spec, FluidFixtures.stock(water, 2_000));
        assertTrue(result.feasible());
        assertEquals(1, result.allocations().size());
        FluidAllocation allocation = result.allocations().get(0);
        assertEquals(0, allocation.stageIndex());
        assertEquals(water, allocation.fluid());
        assertEquals(1_200, allocation.requiredMb());
        assertEquals(2_000, allocation.startMb());
        assertEquals(1_200, allocation.consumedMb());
        assertEquals(800, allocation.residueMb());
        assertEquals(2, allocation.wholeUnits());
        assertEquals(2, allocation.returnedShells());
        assertEquals(FluidContainerKind.BUCKET, allocation.carrierKind());
        assertEquals(1_000, allocation.containerCapacityMb());
        assertEquals(Map.of(water, 1_200), result.consumedMb());
        assertEquals(Map.of(water, 800), result.drainResidueMb());
        assertTrue(result.guaranteedOutputsMb().isEmpty());
        assertTrue(result.chancedOutputsMb().isEmpty());
        assertTrue(result.byproducts().isEmpty());
        assertTrue(result.flags().contains(StageFlag.FLUID));
        assertFalse(result.flags().contains(StageFlag.SHARED_PORT));
        assertEquals(new FluidStartRules.Start(2_000, 1_200, 800, 2, 2),
                FluidStartRules.start(1_200, FluidContainerKind.BUCKET, 1_000, false));
    }

    @Test
    void tankAndCellAndItemContainerFollowTheirOwnWholeUnitAndShellRules() {
        var water = PlanFixtures.fluid("water");
        FluidStageSpec tankSpec = FluidFixtures.stage(0, 1,
                List.of(FluidFixtures.demand(water, 600, FluidContainerKind.TANK, 1_000, false)),
                List.of(), 600, 0);
        FluidPlanResult tank = FluidPlanPass.plan(tankSpec, FluidFixtures.stock(water, 600));
        assertTrue(tank.feasible());
        FluidAllocation tankAllocation = tank.allocations().get(0);
        assertEquals(new FluidStartRules.Start(600, 600, 0, 0, 0),
                new FluidStartRules.Start(tankAllocation.startMb(), tankAllocation.consumedMb(),
                        tankAllocation.residueMb(), tankAllocation.wholeUnits(),
                        tankAllocation.returnedShells()));
        assertTrue(tank.drainResidueMb().isEmpty());
        // wholeUnits is floor(startMb/unitMb) for every carrier kind; TANK still returns no shell.
        assertEquals(new FluidStartRules.Start(1_200, 1_200, 0, 1, 0),
                FluidStartRules.start(1_200, FluidContainerKind.TANK, 1_000, false));

        FluidStageSpec superSpec = FluidFixtures.stage(0, 1, List.of(FluidFixtures.demand(water,
                600, FluidContainerKind.SUPER_TANK, 1_000, false)), List.of(), 600, 0);
        FluidPlanResult superTank = FluidPlanPass.plan(superSpec,
                FluidFixtures.stock(water, 600));
        assertTrue(superTank.feasible());
        assertEquals(0, superTank.allocations().get(0).wholeUnits());
        assertEquals(0, superTank.allocations().get(0).returnedShells());
        assertEquals(0, superTank.allocations().get(0).residueMb());

        FluidStageSpec cellSpec = FluidFixtures.stage(0, 1,
                List.of(FluidFixtures.demand(water, 500, FluidContainerKind.CELL, 1_000, false)),
                List.of(), 1_000, 500);
        FluidPlanResult cell = FluidPlanPass.plan(cellSpec, FluidFixtures.stock(water, 1_000));
        assertTrue(cell.feasible());
        assertEquals(1_000, cell.allocations().get(0).startMb());
        assertEquals(500, cell.allocations().get(0).residueMb());
        assertEquals(1, cell.allocations().get(0).wholeUnits());
        assertEquals(1, cell.allocations().get(0).returnedShells());
        assertEquals(Map.of(water, 500), cell.drainResidueMb());

        FluidStageSpec itemContainerSpec = FluidFixtures.stage(0, 1, List.of(
                FluidFixtures.demand(water, 500, FluidContainerKind.ITEM_CONTAINER, 1_000, false)),
                List.of(), 1_000, 500);
        FluidPlanResult itemContainer = FluidPlanPass.plan(itemContainerSpec,
                FluidFixtures.stock(water, 1_000));
        assertTrue(itemContainer.feasible());
        assertEquals(1, itemContainer.allocations().get(0).wholeUnits());
        assertEquals(0, itemContainer.allocations().get(0).returnedShells());
    }

    @Test
    void indivisibleWholeUnitShortageIs010AndOneFullUnitMakesResidueFeasible() {
        var water = PlanFixtures.fluid("water");
        FluidDemand demand = FluidFixtures.demand(water, 600, FluidContainerKind.BUCKET, 1_000,
                true);
        FluidStageSpec spec = FluidFixtures.stage(0, 1, List.of(demand), List.of(), 1_000, 400);
        FluidPlanResult shortage = FluidPlanPass.plan(spec, FluidFixtures.stock(water, 600));
        assertFalse(shortage.feasible());
        assertEquals("RTS-PLAN-010", shortage.statusCode());
        PlanDiagnosticLike diagnostic = PlanDiagnosticLike.of(shortage);
        assertEquals("whole_unit_shortage", diagnostic.reason());
        assertEquals("rts.automation.plan.fluid.diag.whole_unit_shortage", diagnostic.messageKey());
        assertEquals(600, diagnostic.arg("requiredMb"));
        assertEquals(1_000, diagnostic.arg("startMb"));
        assertEquals(600, diagnostic.arg("availableMb"));
        assertEquals(1_000, diagnostic.arg("unitMb"));
        assertTrue(shortage.allocations().isEmpty());
        assertTrue(shortage.consumedMb().isEmpty());
        assertTrue(shortage.drainResidueMb().isEmpty());

        FluidPlanResult enough = FluidPlanPass.plan(spec, FluidFixtures.stock(water, 1_000));
        assertTrue(enough.feasible());
        FluidAllocation allocation = enough.allocations().get(0);
        assertEquals(1_000, allocation.startMb());
        assertEquals(600, allocation.consumedMb());
        assertEquals(400, allocation.residueMb());
        assertEquals(1, allocation.wholeUnits());
        assertEquals(1, allocation.returnedShells());
        assertEquals(Map.of(water, 600), enough.consumedMb());
        assertEquals(Map.of(water, 400), enough.drainResidueMb());
    }

    @Test
    void quantumOverOneIsOnlyAcceptedWhenDivisibleAndCapacityCompatible() {
        var water = PlanFixtures.fluid("water");
        FluidDemand divisible = FluidFixtures.demand(water, 600, FluidContainerKind.TANK, 1_000,
                false);
        FluidStageSpec compatible = FluidFixtures.stage(0, 1, 2, List.of(divisible), List.of(),
                600, 0, java.util.Set.of(), java.util.Set.of());
        FluidPlanResult accepted = FluidPlanPass.plan(compatible,
                FluidFixtures.stock(water, 600));
        assertTrue(accepted.feasible());
        assertEquals(Map.of(water, 600), accepted.consumedMb());

        FluidDemand indivisible = FluidFixtures.demand(water, 601, FluidContainerKind.TANK,
                1_000, false);
        FluidStageSpec badDivisibility = FluidFixtures.stage(0, 1, 2, List.of(indivisible),
                List.of(), 600, 0, java.util.Set.of(), java.util.Set.of());
        FluidPlanResult rejected = FluidPlanPass.plan(badDivisibility,
                FluidFixtures.stock(water, 601));
        assertFalse(rejected.feasible());
        assertEquals("RTS-PLAN-010", rejected.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.quantum_incompatible",
                rejected.diagnostics().get(0).messageKey());

        FluidStageSpec badCapacity = FluidFixtures.stage(0, 1, 2, List.of(divisible), List.of(),
                500, 0, java.util.Set.of(), java.util.Set.of());
        FluidPlanResult incompatible = FluidPlanPass.plan(badCapacity,
                FluidFixtures.stock(water, 600));
        assertFalse(incompatible.feasible());
        assertEquals("RTS-PLAN-010", incompatible.statusCode());
        assertEquals(2, incompatible.diagnostics().get(0).args().get("quantum"));
    }

    @Test
    void overflowAndUnknownStartRulesFailWithStableCodes() {
        var water = PlanFixtures.fluid("water");
        FluidDemand large = FluidFixtures.demand(water, 2, FluidContainerKind.TANK, 1_000, false);
        FluidStageSpec overflowSpec = FluidFixtures.stage(0, Integer.MAX_VALUE, List.of(large),
                List.of(), 1_000, 0);
        FluidPlanResult overflow = FluidPlanPass.plan(overflowSpec,
                FluidFixtures.stock(water, Integer.MAX_VALUE));
        assertFalse(overflow.feasible());
        assertEquals("RTS-PLAN-010", overflow.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.quantity_overflow",
                overflow.diagnostics().get(0).messageKey());

        assertThrows(IllegalArgumentException.class, () -> FluidStartRules.start(100,
                FluidContainerKind.UNKNOWN, 1_000, false));
        assertThrows(IllegalArgumentException.class, () -> FluidStartRules.start(0,
                FluidContainerKind.TANK, 1_000, false));
        assertThrows(IllegalArgumentException.class, () -> FluidStartRules.start(100,
                FluidContainerKind.TANK, 0, false));
        assertThrows(IllegalArgumentException.class, () -> FluidStartRules.collect(100,
                FluidContainerKind.UNKNOWN, 1_000));
    }

    /** Converts the stable diagnostic into compact assertions without exposing private details. */
    private record PlanDiagnosticLike(String reason, String messageKey, Map<String, Object> args) {
        static PlanDiagnosticLike of(FluidPlanResult result) {
            var diagnostic = result.diagnostics().get(0);
            String key = diagnostic.messageKey();
            String prefix = "rts.automation.plan.fluid.diag.";
            return new PlanDiagnosticLike(key.startsWith(prefix) ? key.substring(prefix.length())
                    : key, key, diagnostic.args());
        }

        Object arg(String key) {
            return args.get(key);
        }
    }
}
