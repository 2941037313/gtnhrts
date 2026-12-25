package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import com.gtnhrts.rts.autocore.plan.fluid.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FluidByproductDrainTest {

    @Test
    void wholeUnitByproductCollectsFloorAndResidueRequiresStorageCapacity() {
        var water = PlanFixtures.fluid("water");
        FluidOutput whole = FluidFixtures.output(water, 1_200, true, FluidContainerKind.CELL,
                1_000);
        FluidStageSpec enough = FluidFixtures.stage(0, 1, List.of(), List.of(whole), 0, 1_200);
        FluidPlanResult result = FluidPlanPass.plan(enough, Map.of());
        assertTrue(result.feasible());
        assertEquals(1, result.byproducts().size());
        FluidByproduct byproduct = result.byproducts().get(0);
        assertEquals(1_200, byproduct.producedMb());
        assertEquals(1_000, byproduct.collectedMb());
        assertEquals(200, byproduct.residueMb());
        assertTrue(byproduct.guaranteed());
        assertEquals(1, byproduct.wholeUnits());
        assertEquals(FluidContainerKind.CELL, byproduct.carrierKind());
        assertEquals(Map.of(water, 1_000), result.guaranteedOutputsMb());
        assertTrue(result.chancedOutputsMb().isEmpty());
        assertEquals(Map.of(water, 200), result.drainResidueMb());
        assertTrue(result.consumedMb().isEmpty());
        assertTrue(result.allocations().isEmpty());
        assertTrue(result.flags().contains(StageFlag.FLUID));

        FluidStageSpec shortStorage = FluidFixtures.stage(0, 1, List.of(), List.of(whole), 0,
                1_199);
        FluidPlanResult rejected = FluidPlanPass.plan(shortStorage, Map.of());
        assertFalse(rejected.feasible());
        assertEquals("RTS-PLAN-015", rejected.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.output_capacity",
                rejected.diagnostics().get(0).messageKey());
        assertEquals(1_200, rejected.diagnostics().get(0).args().get("requiredMb"));
        assertEquals(1_199, rejected.diagnostics().get(0).args().get("capacityMb"));
        assertTrue(rejected.byproducts().isEmpty());
        assertTrue(rejected.guaranteedOutputsMb().isEmpty());
        assertTrue(rejected.drainResidueMb().isEmpty());

        assertEquals(new FluidStartRules.Collect(1_200, 1_000, 200, 1),
                FluidStartRules.collect(1_200, FluidContainerKind.CELL, 1_000));
        assertEquals(new FluidStartRules.Collect(1_200, 1_200, 0, 1),
                FluidStartRules.collect(1_200, FluidContainerKind.TANK, 1_000));
        assertEquals(new FluidStartRules.Collect(200, 0, 200, 0),
                FluidStartRules.collect(200, FluidContainerKind.BUCKET, 1_000));
    }

    @Test
    void tankAndBucketOutputsKeepActualVersusWholeUnitClassification() {
        var water = PlanFixtures.fluid("water");
        FluidOutput tank = FluidFixtures.output(water, 1_200, true, FluidContainerKind.TANK,
                1_000);
        FluidStageSpec tankSpec = FluidFixtures.stage(0, 1, List.of(), List.of(tank), 0, 1_200);
        FluidPlanResult tankResult = FluidPlanPass.plan(tankSpec, Map.of());
        assertTrue(tankResult.feasible());
        FluidByproduct tankByproduct = tankResult.byproducts().get(0);
        assertEquals(1_200, tankByproduct.collectedMb());
        assertEquals(0, tankByproduct.residueMb());
        assertEquals(1, tankByproduct.wholeUnits());
        assertEquals(Map.of(water, 1_200), tankResult.guaranteedOutputsMb());
        assertTrue(tankResult.drainResidueMb().isEmpty());

        FluidOutput bucket = FluidFixtures.output(water, 1_200, false,
                FluidContainerKind.BUCKET, 1_000);
        FluidStageSpec bucketSpec = FluidFixtures.stage(0, 1, List.of(), List.of(bucket), 0,
                1_200);
        FluidPlanResult bucketResult = FluidPlanPass.plan(bucketSpec, Map.of());
        assertTrue(bucketResult.feasible());
        assertTrue(bucketResult.guaranteedOutputsMb().isEmpty());
        assertEquals(Map.of(water, 1_000), bucketResult.chancedOutputsMb());
        assertEquals(Map.of(water, 200), bucketResult.drainResidueMb());
        assertEquals(1, bucketResult.byproducts().get(0).wholeUnits());
        assertFalse(bucketResult.byproducts().get(0).guaranteed());
    }

    @Test
    void probabilisticOutputsOnlyEnterChancedAndAreNeverPromotedToGuaranteed() {
        var water = PlanFixtures.fluid("water");
        FluidOutput chanced = FluidFixtures.output(water, 500, false, FluidContainerKind.TANK,
                1_000);
        FluidStageSpec spec = FluidFixtures.stage(0, 1, List.of(), List.of(chanced), 0, 500);
        FluidPlanResult result = FluidPlanPass.plan(spec, Map.of());
        assertTrue(result.feasible());
        assertTrue(result.guaranteedOutputsMb().isEmpty());
        assertEquals(Map.of(water, 500), result.chancedOutputsMb());
        assertFalse(result.byproducts().get(0).guaranteed());
        assertEquals(500, result.byproducts().get(0).collectedMb());
        assertTrue(result.drainResidueMb().isEmpty());
        assertTrue(result.consumedMb().isEmpty());
    }

    @Test
    void worstCaseOutputCapacityCountsGuaranteedChancedAndInputResidue() {
        var water = PlanFixtures.fluid("water");
        var lava = PlanFixtures.fluid("lava");
        FluidDemand input = FluidFixtures.demand(water, 600, FluidContainerKind.BUCKET, 1_000,
                true);
        FluidOutput guaranteed = FluidFixtures.output(water, 300, true, FluidContainerKind.TANK,
                1_000);
        FluidOutput chanced = FluidFixtures.output(lava, 200, false, FluidContainerKind.TANK,
                1_000);
        FluidStageSpec tooSmall = FluidFixtures.stage(0, 1, List.of(input),
                List.of(guaranteed, chanced), 1_000, 899);
        Map<com.gtnhrts.rts.api.resource.ResourceKey, Integer> stock =
                FluidFixtures.stock(water, 1_000);
        FluidPlanResult rejected = FluidPlanPass.plan(tooSmall, stock);
        assertFalse(rejected.feasible());
        assertEquals("RTS-PLAN-015", rejected.statusCode());
        assertEquals("rts.automation.plan.fluid.diag.output_capacity",
                rejected.diagnostics().get(0).messageKey());
        assertEquals(900, rejected.diagnostics().get(0).args().get("requiredMb"));
        assertEquals(899, rejected.diagnostics().get(0).args().get("capacityMb"));
        assertEquals(500, rejected.diagnostics().get(0).args().get("producedMb"));
        assertEquals(400, rejected.diagnostics().get(0).args().get("inputResidueMb"));
        assertTrue(rejected.allocations().isEmpty());
        assertTrue(rejected.byproducts().isEmpty());
        assertTrue(rejected.guaranteedOutputsMb().isEmpty());
        assertTrue(rejected.chancedOutputsMb().isEmpty());
        assertTrue(rejected.consumedMb().isEmpty());
        assertTrue(rejected.drainResidueMb().isEmpty());

        FluidStageSpec exact = FluidFixtures.stage(0, 1, List.of(input),
                List.of(guaranteed, chanced), 1_000, 900);
        FluidPlanResult ok = FluidPlanPass.plan(exact, stock);
        assertTrue(ok.feasible());
        assertEquals(Map.of(water, 600), ok.consumedMb());
        assertEquals(Map.of(water, 300), ok.guaranteedOutputsMb());
        assertEquals(Map.of(lava, 200), ok.chancedOutputsMb());
        assertEquals(Map.of(water, 400), ok.drainResidueMb());
        assertEquals(2, ok.byproducts().size());
    }

    @Test
    void inputResidueWithNoStorageOrDrainDestinationIs015AndNeverCredited() {
        var water = PlanFixtures.fluid("water");
        FluidDemand input = FluidFixtures.demand(water, 600, FluidContainerKind.BUCKET, 1_000,
                true);
        FluidStageSpec noStorage = FluidFixtures.stage(0, 1, List.of(input), List.of(), 1_000,
                0);
        FluidPlanResult result = FluidPlanPass.plan(noStorage,
                FluidFixtures.stock(water, 1_000));
        assertFalse(result.feasible());
        assertEquals("RTS-PLAN-015", result.statusCode());
        var diagnostic = result.diagnostics().get(0);
        assertEquals("output_capacity", diagnostic.messageKey()
                .substring("rts.automation.plan.fluid.diag.".length()));
        assertEquals(400, diagnostic.args().get("requiredMb"));
        assertEquals(0, diagnostic.args().get("capacityMb"));
        assertEquals(400, diagnostic.args().get("inputResidueMb"));
        assertTrue(result.allocations().isEmpty());
        assertTrue(result.consumedMb().isEmpty());
        assertTrue(result.drainResidueMb().isEmpty());
        assertTrue(result.requiredPorts().isEmpty());
        assertTrue(result.flags().isEmpty());
    }
}
