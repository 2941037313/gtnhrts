package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.core.*;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PlanCoreSeamTest {

    @Test
    void injectedBatchAndStageHooksAreUsedAndSharedPortDecisionReachesTheStage() {
        ItemKey raw = PlanFixtures.item("port_raw");
        ItemKey product = PlanFixtures.item("port_product");
        Recipe recipe = PlanFixtures.recipe("r:port", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        AtomicInteger batchCalls = new AtomicInteger();
        AtomicInteger stageCalls = new AtomicInteger();
        CoreBatchPlanner coreBatch = new CoreBatchPlanner();
        CoreStagePass coreStage = new CoreStagePass();
        PortId sharedPort = new PortId("port:shared");
        PlanCoreHooks hooks = new PlanCoreHooks() {
            @Override
            public BatchPlanner batchPlanner() {
                return request -> {
                    batchCalls.incrementAndGet();
                    BatchDecision base = coreBatch.decide(request);
                    if (!base.feasible() || base.batches() < 2) {
                        return base;
                    }
                    List<BatchShard> shards = List.of(new BatchShard(0, 1, null, 0),
                            new BatchShard(1, base.batches() - 1, null, 0));
                    List<BatchChain> chains = List.of(new BatchChain(0, 1, true));
                    EnumSet<StageFlag> flags = EnumSet.noneOf(StageFlag.class);
                    flags.addAll(base.flags());
                    flags.add(StageFlag.SHARED_PORT);
                    return BatchDecision.feasible(base.batches(), base.yieldPerBatch(),
                            base.surplus(), base.slotFit(), shards, base.perBatchConsumed(),
                            base.guaranteedPerBatch(), base.chancedPerBatch(), base.tools(),
                            base.toolUsesPerBatch(), base.totalToolUses(), flags,
                            Set.of(sharedPort), chains, base.diagnostics());
                };
            }

            @Override
            public StagePass stagePass() {
                return request -> {
                    stageCalls.incrementAndGet();
                    return coreStage.apply(request);
                };
            }
        };
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 2), PlanFixtures.stock(raw, 2), List.of(recipe),
                List.of(PlanFixtures.station("s1"))), hooks);
        assertEquals(SearchOutcome.READY, draft.outcome(), draft::toString);
        assertEquals(1, batchCalls.get());
        assertEquals(1, stageCalls.get());
        PlanStage stage = draft.stages().get(0);
        assertEquals(2, stage.batches());
        assertTrue(stage.requiredPorts().contains(sharedPort));
        assertTrue(stage.flags().contains(StageFlag.SHARED_PORT));
        assertTrue(draft.edges().stream().anyMatch(e -> e.kind() == EdgeKind.SHARED_PORT
                && e.fromStage() == 0 && e.toStage() == 0 && e.resource().equals(product)
                && e.amount() == 2));
    }

    @Test
    void probabilisticTargetIsMarkedAndDisallowedPolicyRejectsIt() {
        ItemKey raw = PlanFixtures.item("prob_raw");
        ItemKey product = PlanFixtures.item("prob_product");
        Recipe recipe = PlanFixtures.recipe("r:prob", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.chanced(product, 1, 5_000)));
        PlanCoreDraft allowed = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), List.of(recipe),
                List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.READY, allowed.outcome());
        assertTrue(allowed.stages().get(0).flags().contains(StageFlag.PROBABILISTIC));
        assertTrue(allowed.stages().get(0).guaranteedOutputs().isEmpty());
        assertEquals(Map.of(product, 1), allowed.stages().get(0).chancedOutputs());
        assertTrue(allowed.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-013")));

        PlanPolicy disallow = PlanFixtures.policy(PlanMode.AUTO, Map.of(), false, false, false);
        PlanCoreDraft denied = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1),
                PlanFixtures.catalog(recipe), List.of(PlanFixtures.station("s1")), disallow));
        assertEquals(SearchOutcome.EXHAUSTED, denied.outcome());
        assertTrue(denied.failures().stream().anyMatch(f -> f.routeRejects()
                .contains(RouteRejectionReason.CHANCED_TARGET_DISALLOWED)));
    }

    @Test
    void guaranteedExtraIsCreditedButChancedExtraNeverFeedsDownstream() {
        ItemKey raw = PlanFixtures.item("extra_raw");
        ItemKey product = PlanFixtures.item("extra_product");
        ItemKey guaranteedExtra = PlanFixtures.item("extra_guaranteed");
        ItemKey chancedExtra = PlanFixtures.item("extra_chanced");
        Recipe withExtras = PlanFixtures.recipe("r:extras", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1),
                        PlanFixtures.guaranteedExtra(guaranteedExtra, 1),
                        PlanFixtures.chanced(chancedExtra, 2, 5_000)));
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), List.of(withExtras),
                List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.READY, draft.outcome());
        PlanStage stage = draft.stages().get(0);
        assertEquals(1, stage.guaranteedOutputs().get(product));
        assertEquals(1, stage.guaranteedOutputs().get(guaranteedExtra));
        assertFalse(stage.guaranteedOutputs().containsKey(chancedExtra));
        assertEquals(2, stage.chancedOutputs().get(chancedExtra));

        ItemKey finalProduct = PlanFixtures.item("extra_final");
        Recipe usesChanced = PlanFixtures.recipe("r:uses_chanced", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(chancedExtra, 1)),
                List.of(PlanFixtures.guaranteed(finalProduct, 1)));
        PlanCoreDraft blocked = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(finalProduct, 1), PlanFixtures.stock(raw, 1),
                List.of(withExtras, usesChanced), List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.EXHAUSTED, blocked.outcome());
        assertTrue(blocked.failures().stream().anyMatch(f -> f.resource().equals(chancedExtra)));
        assertTrue(blocked.stages().isEmpty());
    }

    @Test
    void missingToolFuelAndCircuitFailAtPlanningTimeAndPassWhenPresent() {
        ItemKey raw = PlanFixtures.item("need_raw");
        ItemKey product = PlanFixtures.item("need_product");
        ItemKey tool = PlanFixtures.item("need_tool");
        ItemKey coal = PlanFixtures.item("need_coal");
        ItemKey circuit = PlanFixtures.item("need_circuit");
        Recipe toolRecipe = PlanFixtures.recipe("r:need_tool", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1), PlanFixtures.tool(tool, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanCoreDraft noTool = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), List.of(toolRecipe),
                List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.EXHAUSTED, noTool.outcome());
        assertTrue(noTool.failures().stream().anyMatch(f -> f.resource().equals(tool)
                && f.steps().stream().anyMatch(s -> s.contains("missing_tool"))));
        assertTrue(noTool.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-008")));
        PlanCoreDraft withTool = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1, tool, 1), List.of(toolRecipe),
                List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.READY, withTool.outcome());
        assertEquals(List.of(tool), withTool.stages().get(0).tools());
        assertEquals(1, withTool.stages().get(0).toolUses());
        assertFalse(withTool.baseResourcesUsed().containsKey(tool));

        FuelSpec fuel = new FuelSpec(List.of(coal), List.of(), 1, 100, false);
        Recipe fuelRecipe = PlanFixtures.recipeWith("r:need_fuel", PlanFixtures.goodGroup(),
                RecipeKind.MACHINE, List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)),
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false),
                fuel, Set.of());
        PlanCoreDraft noFuel = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), List.of(fuelRecipe),
                List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.EXHAUSTED, noFuel.outcome());
        assertTrue(noFuel.failures().stream().anyMatch(f -> f.resource().equals(coal)
                && f.steps().stream().anyMatch(s -> s.contains("missing_fuel"))));
        assertTrue(noFuel.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-009")));
        PlanCoreDraft withFuel = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1, coal, 1), List.of(fuelRecipe),
                List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.READY, withFuel.outcome());

        Recipe circuitRecipe = PlanFixtures.recipe("r:need_circuit", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1), PlanFixtures.circuit(circuit)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanCoreDraft noCircuit = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1), List.of(circuitRecipe),
                List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.EXHAUSTED, noCircuit.outcome());
        assertTrue(noCircuit.failures().stream().anyMatch(f -> f.resource().equals(circuit)
                && f.steps().stream().anyMatch(s -> s.contains("missing_circuit"))));
        PlanCoreDraft withCircuit = new PlanCoreSolver().solve(PlanFixtures.request(
                new Goal(product, 1), PlanFixtures.stock(raw, 1, circuit, 1),
                List.of(circuitRecipe), List.of(PlanFixtures.station("s1"))));
        assertEquals(SearchOutcome.READY, withCircuit.outcome());
        assertTrue(withCircuit.stages().get(0).tools().contains(circuit));
        assertFalse(withCircuit.baseResourcesUsed().containsKey(circuit));
    }
}
