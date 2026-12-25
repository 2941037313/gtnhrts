package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.batch.*;
import com.gtnhrts.rts.autocore.plan.core.BatchChain;
import com.gtnhrts.rts.autocore.plan.core.BatchDecision;
import com.gtnhrts.rts.autocore.plan.core.BatchShard;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BatchSlotShardTest {

    @Test
    void itemInputSlotLimitUsesSpecMinusCapabilityAndReportsSlotsInsufficient() {
        ItemKey raw = PlanFixtures.item("slot_raw");
        ItemKey product = PlanFixtures.item("slot_product");
        List<Ingredient> many = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            many.add(PlanFixtures.consume(raw, 1));
        }
        Recipe tenInputs = BatchFixtures.recipe("r:ten_inputs", many,
                List.of(PlanFixtures.guaranteed(product, 1)));
        Station nine = BatchFixtures.station("s-nine", PlanFixtures.goodGroup(), 9, 16, 16, 16,
                1_000_000);
        SlotFit fit = SlotLayout.fit(tenInputs, nine, 1);
        assertFalse(fit.fits());
        assertEquals(List.of("itemInSlots"), fit.exceeded());
        assertEquals(10, fit.required().itemInSlots());
        assertEquals(9, fit.capacity().itemInSlots());
        BatchDecision rejected = new SlotBatchPlanner().decide(
                BatchFixtures.request(tenInputs, product, 1, 100, List.of(nine)));
        assertFalse(rejected.feasible());
        assertEquals("slots_insufficient", rejected.rejectReason());
        assertEquals("RTS-PLAN-005", rejected.code());
        assertEquals(0, rejected.batches());
        assertTrue(rejected.shards().isEmpty());

        Recipe singleSlotDoubleCount = BatchFixtures.recipe("r:single_slot",
                List.of(PlanFixtures.consume(raw, 2)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        Station oneSlot = BatchFixtures.station("s-one-slot", PlanFixtures.goodGroup(), 1, 16, 16,
                16, 1_000_000);
        SlotFit fits = SlotLayout.fit(singleSlotDoubleCount, oneSlot, 5);
        assertTrue(fits.fits());
        assertEquals(1, fits.required().itemInSlots());
        assertEquals(1, fits.capacity().itemInSlots());
        assertTrue(new SlotBatchPlanner().decide(BatchFixtures.request(singleSlotDoubleCount,
                product, 1, 100, List.of(oneSlot))).feasible());
    }

    @Test
    void fluidSlotsAndMillibucketsAreBoundedSeparatelyByConservativeCapacity() {
        ItemKey product = PlanFixtures.item("fluid_slot_product");
        Recipe fluids = BatchFixtures.recipe("r:three_fluids",
                List.of(PlanFixtures.consumeAnyFluid(List.of(PlanFixtures.fluid("water")), 600),
                        PlanFixtures.consumeAnyFluid(List.of(PlanFixtures.fluid("lava")), 600),
                        PlanFixtures.consumeAnyFluid(List.of(PlanFixtures.fluid("oil")), 600)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        Station twoSlots = BatchFixtures.station("s-two-fluids", PlanFixtures.goodGroup(), 16, 16,
                2, 16, 1_000);
        SlotFit both = SlotLayout.fit(fluids, twoSlots, 1);
        assertFalse(both.fits());
        assertEquals(List.of("fluidInSlots", "fluidInCapMb"), both.exceeded());
        assertEquals(3, both.required().fluidInSlots());
        assertEquals(1_800, both.required().fluidInMb());
        Station enoughSlots = BatchFixtures.station("s-three-fluids", PlanFixtures.goodGroup(), 16,
                16, 3, 16, 1_000);
        SlotFit capOnly = SlotLayout.fit(fluids, enoughSlots, 1);
        assertEquals(List.of("fluidInCapMb"), capOnly.exceeded());
        Station exact = BatchFixtures.station("s-exact-fluids", PlanFixtures.goodGroup(), 16, 16,
                3, 16, 1_800);
        assertTrue(SlotLayout.fit(fluids, exact, 1).fits());

        // Input capacity takes min(spec, capability); fluid output capacity falls back to the
        // catalog bound because MachineCapability exposes no live output-capacity field.
        Station minCap = BatchFixtures.stationCaps("s-min-cap", PlanFixtures.goodGroup(),
                9, 16, 16, 16, 200, 1_000_000, 3, 16, 16, 16, 100);
        Recipe fourInputs = BatchFixtures.recipe("r:four_inputs",
                List.of(PlanFixtures.consume(PlanFixtures.item("a"), 1),
                        PlanFixtures.consume(PlanFixtures.item("b"), 1),
                        PlanFixtures.consume(PlanFixtures.item("c"), 1),
                        PlanFixtures.consume(PlanFixtures.item("d"), 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        SlotFit minFit = SlotLayout.fit(fourInputs, minCap, 1);
        assertEquals(3, minFit.capacity().itemInSlots());
        assertEquals(List.of("itemInSlots"), minFit.exceeded());
        SlotBatchPlanner planner = new SlotBatchPlanner();
        assertFalse(planner.decide(BatchFixtures.request(fourInputs, product, 1, 100,
                List.of(minCap))).feasible());
    }

    @Test
    void allGuaranteedAndChancedOutputsConsumeSlotsAndFluidOutputCapacity() {
        ItemKey product = PlanFixtures.item("slot_out_product");
        ItemKey extra = PlanFixtures.item("slot_out_extra");
        ItemKey chanced = PlanFixtures.item("slot_out_chanced");
        Recipe outputHeavy = BatchFixtures.recipe("r:output_heavy",
                List.of(PlanFixtures.consume(PlanFixtures.item("slot_in"), 1)),
                List.of(PlanFixtures.guaranteed(product, 1),
                        PlanFixtures.guaranteedExtra(extra, 1),
                        PlanFixtures.chanced(chanced, 1, 5_000),
                        new OutputSpec(null, PlanFixtures.fluid("water"), 101, 10_000,
                                OutputRole.EXTRA)));
        Station specLimited = BatchFixtures.stationCaps("s-out-limited",
                PlanFixtures.goodGroup(), 16, 2, 16, 1, 1_000_000, 100,
                16, 2, 16, 1, 1_000_000);
        SlotUsage required = SlotLayout.perBatch(outputHeavy);
        assertEquals(3, required.itemOutSlots());
        assertEquals(1, required.fluidOutSlots());
        assertEquals(101, required.fluidOutMb());
        SlotFit fit = SlotLayout.fit(outputHeavy, specLimited, 1);
        assertFalse(fit.fits());
        assertEquals(List.of("itemOutSlots", "fluidOutCapMb"), fit.exceeded());
        assertEquals(2, fit.capacity().itemOutSlots());
        assertEquals(100, fit.capacity().fluidOutMb());
        BatchDecision decision = new SlotBatchPlanner().decide(
                BatchFixtures.request(outputHeavy, product, 1, 100, List.of(specLimited)));
        assertFalse(decision.feasible());
        assertEquals("slots_insufficient", decision.rejectReason());
        assertEquals("RTS-PLAN-005", decision.code());
        assertTrue(decision.guaranteedPerBatch().isEmpty());
        assertTrue(decision.chancedPerBatch().isEmpty());
    }

    @Test
    void shardDistributionAndStationSelectionAreExact() {
        ItemKey raw = PlanFixtures.item("shard_raw");
        ItemKey product = PlanFixtures.item("shard_product");
        Recipe recipe = BatchFixtures.recipe("r:shard", List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        SlotBatchPlanner planner = new SlotBatchPlanner();
        assertShardBatches(planner, recipe, product, 5, List.of("s1", "s2"), 100,
                List.of(3, 2), List.of("s1", "s2"));
        assertShardBatches(planner, recipe, product, 10, List.of("s1", "s2", "s3", "s4"), 100,
                List.of(3, 3, 2, 2), List.of("s1", "s2", "s3", "s4"));
        assertShardBatches(planner, recipe, product, 2, List.of("s1", "s2", "s3", "s4", "s5"),
                100, List.of(1, 1), List.of("s1", "s2"));
        assertShardBatches(planner, recipe, product, 5, List.of("only"), 100, List.of(5),
                List.of("only"));
        assertShardBatches(planner, recipe, product, 1, List.of("s1", "s2", "s3"), 100,
                List.of(1), List.of("s1"));

        SlotBatchPlanner twoShards = new SlotBatchPlanner(new BatchLimits(4096, 2, 1024));
        assertShardBatches(twoShards, recipe, product, 5, List.of("s1", "s2", "s3", "s4"), 100,
                List.of(3, 2), List.of("s1", "s2"));
        assertShardBatches(planner, recipe, product, 5, List.of("s1", "s2", "s3", "s4"), 2,
                List.of(3, 2), List.of("s1", "s2"));
        assertEquals(List.of(3, 2, 2), BatchMath.shardDistribution(7, 3));
        assertThrows(IllegalArgumentException.class, () -> BatchMath.shardDistribution(2, 3));
        assertThrows(IllegalArgumentException.class, () -> BatchMath.shardDistribution(2, 0));
    }

    @Test
    void preferredFittingStationIsFirstBadStationIsSkippedAndInputOrderIsStable() {
        ItemKey raw = PlanFixtures.item("shard_order_raw");
        ItemKey product = PlanFixtures.item("shard_order_product");
        Recipe recipe = BatchFixtures.recipe("r:shard_order",
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        Station bad = BatchFixtures.station("bad", PlanFixtures.goodGroup(), 0, 16, 16, 16,
                1_000_000);
        Station s1 = PlanFixtures.station("s1");
        Station s2 = PlanFixtures.station("s2");
        Station s3 = PlanFixtures.station("s3");
        SlotBatchPlanner planner = new SlotBatchPlanner();
        BatchDecision skipped = planner.decide(BatchFixtures.request(recipe, product, 2, 100,
                List.of(bad, s1)));
        assertTrue(skipped.feasible());
        assertEquals(List.of(2), batches(skipped));
        assertEquals(List.of("s1"), stations(skipped));

        BatchDecision unordered = planner.decide(new com.gtnhrts.rts.autocore.plan.core.BatchRequest(
                recipe, product, 5, 0, Optional.of(s3.id()), List.of(s3, s1, s2),
                BatchFixtures.topology(List.of(), List.of()), PlanFixtures.policy(), 100));
        assertEquals(List.of("s3", "s1", "s2"), stations(unordered));
        assertEquals(List.of(2, 2, 1), batches(unordered));
        BatchDecision again = planner.decide(new com.gtnhrts.rts.autocore.plan.core.BatchRequest(
                recipe, product, 5, 0, Optional.of(s3.id()), List.of(s3, s1, s2),
                BatchFixtures.topology(List.of(), List.of()), PlanFixtures.policy(), 100));
        assertEquals(unordered, again);

        List<BatchShard> shards = new ArrayList<>();
        List<Integer> distribution = List.of(3, 2, 2);
        List<Station> ordered = List.of(s1, s2, s3);
        for (int i = 0; i < distribution.size(); i++) {
            shards.add(new BatchShard(i, distribution.get(i), ordered.get(i).id(), 0));
        }
        ShardPlan plan = ShardPlan.of(shards, List.of());
        assertEquals(3, plan.shardCount());
        assertEquals(1, plan.remainder());
        assertEquals(7, plan.shards().stream().mapToInt(BatchShard::batches).sum());
        assertThrows(IllegalArgumentException.class, () -> ShardPlan.of(shards,
                List.of(new BatchChain(0, 1, true), new BatchChain(0, 1, false))));
    }

    @Test
    void slotBatchPlannerCanBeInjectedThroughP057Hooks() {
        ItemKey raw = PlanFixtures.item("hook_raw");
        ItemKey product = PlanFixtures.item("hook_product");
        Recipe recipe = BatchFixtures.recipe("r:hook", List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        com.gtnhrts.rts.autocore.plan.core.PlanCoreHooks hooks =
                new com.gtnhrts.rts.autocore.plan.core.PlanCoreHooks() {
                    @Override
                    public com.gtnhrts.rts.autocore.plan.core.BatchPlanner batchPlanner() {
                        return new SlotBatchPlanner();
                    }
                };
        com.gtnhrts.rts.autocore.plan.core.PlanCoreDraft draft =
                new com.gtnhrts.rts.autocore.plan.core.PlanCoreSolver().solve(
                        PlanFixtures.request(new com.gtnhrts.rts.api.plan.Goal(product, 3),
                                PlanFixtures.stock(raw, 3), List.of(recipe),
                                List.of(PlanFixtures.station("s1"))), hooks);
        assertEquals(com.gtnhrts.rts.autocore.plan.core.SearchOutcome.READY, draft.outcome());
        assertEquals(1, draft.stages().size());
        assertEquals(3, draft.stages().get(0).batches());
        assertEquals(0, draft.stages().get(0).toolUses());
        assertEquals(Map.of(product, 3), draft.stages().get(0).guaranteedOutputs());
        assertEquals(Map.of(raw, 3), draft.stages().get(0).consumed());
        assertEquals(Map.of(raw, 3), draft.baseResourcesUsed());
    }

    private static void assertShardBatches(SlotBatchPlanner planner, Recipe recipe,
            ResourceKey product, int need, List<String> stationIds, int budget,
            List<Integer> expectedBatches, List<String> expectedStations) {
        List<Station> stations = new ArrayList<>();
        for (String id : stationIds) {
            stations.add(PlanFixtures.station(id));
        }
        BatchDecision decision = planner.decide(BatchFixtures.request(recipe, product, need,
                budget, stations));
        assertTrue(decision.feasible());
        assertEquals(need, decision.batches());
        assertEquals(expectedBatches, batches(decision));
        assertEquals(expectedStations, stations(decision));
        assertEquals(expectedBatches.size(), decision.shards().size());
    }

    private static List<Integer> batches(BatchDecision decision) {
        return decision.shards().stream().map(BatchShard::batches).toList();
    }

    private static List<String> stations(BatchDecision decision) {
        return decision.shards().stream().map(shard -> shard.preferredStation().value()).toList();
    }
}
