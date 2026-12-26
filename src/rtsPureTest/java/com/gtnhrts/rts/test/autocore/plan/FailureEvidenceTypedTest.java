package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanMode;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.plan.core.*;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P057 typed evidence extension: real solver facts, backward compatibility, conservative absence. */
class FailureEvidenceTypedTest {
    private static PlanCoreDraft solve(ItemKey product, Map<ItemKey, Integer> stock, List<Recipe> recipes,
            List<String> stations) {
        LinkedHashMap<com.gtnhrts.rts.api.resource.ResourceKey, Integer> amounts = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> entry : stock.entrySet()) amounts.put(entry.getKey(), entry.getValue());
        return new PlanCoreSolver().solve(PlanFixtures.request(new Goal(product, 1),
                amounts, recipes, stations.stream().map(id -> PlanFixtures.station(id)).toList()));
    }

    @Test
    void legacyConstructorsRemainValidAndTypedExtensionIsExplicitlyUnspecified() {
        ItemKey ore = PlanFixtures.item("legacy_ore");
        AltAttempt oldAttempt = new AltAttempt(ore, 2, false, "legacy_reason");
        assertEquals(AlternativeOutcome.LEGACY_UNSPECIFIED, oldAttempt.outcome());
        assertEquals("legacy_reason", oldAttempt.reason());
        FailureEvidence legacy = new FailureEvidence(ore, 4, 1, 2, 3,
                List.of(RouteRejectionReason.SELF_LOOP), List.of(oldAttempt), List.of(), true, 4,
                List.of("slot:0", "sum:missing=4"));
        assertEquals(ore, legacy.resource());
        assertEquals(4, legacy.required());
        assertEquals(1, legacy.available());
        assertEquals(2, legacy.depth());
        assertEquals(3, legacy.stageIndex());
        assertEquals(List.of(RouteRejectionReason.SELF_LOOP), legacy.routeRejects());
        assertEquals(List.of(oldAttempt), legacy.alternatives());
        assertTrue(legacy.quantumBlocked());
        assertEquals(4, legacy.quantum());
        assertEquals(List.of("slot:0", "sum:missing=4"), legacy.steps());
        assertEquals(RouteFailureCause.QUANTUM_BLOCKED, legacy.rootCause());
        assertTrue(legacy.candidateRoutes().isEmpty());
        assertTrue(legacy.slotEvidence().isEmpty());
        assertTrue(legacy.portConstraints().isEmpty());
        assertTrue(legacy.terminal().unspecified());
        assertEquals(SearchTerminationKind.UNSPECIFIED, legacy.terminal().kind());
        assertFalse(legacy.terminal().failuresAuthoritative());
        assertTrue(legacy.typedAlternatives().isEmpty());

        FailureEvidence cycle = new FailureEvidence(ore, 1, 0, 0, 0, List.of(RouteRejectionReason.SELF_LOOP),
                List.of(), List.of(), false, 1, List.of("legacy_cycle"));
        assertEquals(RouteFailureCause.CYCLE, cycle.rootCause());
        assertEquals(RouteFailureCause.LEGACY_UNSPECIFIED, new FailureEvidence(ore, 1, 0, 0, 0, List.of(),
                List.of(), List.of(), false, 1, List.of("legacy")).rootCause());
    }

    @Test
    void realMissingRouteProducesTypedCandidateOutcomeRootCodeAndSlotProductionFailure() {
        ItemKey product = PlanFixtures.item("typed_product");
        ItemKey ore = PlanFixtures.item("typed_ore");
        Recipe recipe = PlanFixtures.recipe("r:typed_product", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(ore, 2)), List.of(PlanFixtures.guaranteed(product, 1)));
        PlanCoreDraft draft = solve(product, Map.of(), List.of(recipe), List.of("s1"));
        assertEquals(SearchOutcome.EXHAUSTED, draft.outcome());
        assertEquals(SearchTerminationKind.EXHAUSTED, draft.terminal().kind());
        assertTrue(draft.terminal().exhaustive());
        assertTrue(draft.terminal().failuresAuthoritative());
        assertEquals(draft.nodesVisited(), draft.terminal().nodesVisited());
        assertEquals(draft.elapsedMillis(), draft.terminal().elapsedMillis());
        assertFalse(draft.failures().isEmpty());
        for (FailureEvidence failure : draft.failures()) {
            assertFalse(failure.terminal().unspecified());
            assertEquals(SearchTerminationKind.EXHAUSTED, failure.terminal().kind());
            assertEquals(draft.terminal(), failure.terminal());
        }
        FailureEvidence parent = draft.failures().stream()
                .filter(f -> f.resource().equals(product) && !f.candidateRoutes().isEmpty())
                .findFirst().orElseThrow();
        assertEquals(RouteFailureCause.MISSING_RESOURCE, parent.rootCause());
        CandidateRouteEvidence route = parent.candidateRoutes().get(0);
        assertEquals(0, route.order());
        assertEquals(recipe.id(), route.recipeId());
        assertEquals(RouteAttemptOutcome.MISSING, route.outcome());
        assertEquals(RouteFailureCause.MISSING_RESOURCE, route.cause());
        assertEquals("RTS-PLAN-007", route.code());
        assertEquals(ore, route.missingResource());
        assertFalse(route.succeeded());
        assertEquals(1, parent.slotEvidence().size());
        SlotAllocationEvidence slot = parent.slotEvidence().get(0);
        assertEquals(0, slot.slotOrdinal());
        assertEquals(2, slot.required());
        assertEquals(0, slot.available());
        assertFalse(slot.satisfied());
        List<AltAttempt> failed = slot.productionFailures();
        assertEquals(1, failed.size());
        assertEquals(ore, failed.get(0).resource());
        assertEquals(2, failed.get(0).required());
        assertEquals(AlternativeOutcome.PLAN_PRODUCTION_FAILED, failed.get(0).outcome());
        assertFalse(failed.get(0).success());
        assertTrue(slot.stockHeld().isEmpty());
        assertTrue(slot.planProduced().isEmpty());
        assertTrue(parent.typedAlternatives().stream()
                .anyMatch(a -> a.resource().equals(ore) && a.outcome() == AlternativeOutcome.PLAN_PRODUCTION_FAILED));
    }

    @Test
    void realAllocationRecordsTypedStockHeldAndPlanProducedSeparatelyFromFailedSlot() {
        ItemKey product = PlanFixtures.item("slot_product");
        ItemKey stocked = PlanFixtures.item("slot_a_stocked");
        ItemKey missingTool = PlanFixtures.item("slot_z_missing_tool");
        Recipe stockRecipe = PlanFixtures.recipe("r:slot_stock_product", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(stocked, 1), PlanFixtures.catalyst(missingTool)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanCoreDraft stockDraft = solve(product, Map.of(stocked, 1), List.of(stockRecipe), List.of("s1"));
        assertEquals(SearchOutcome.EXHAUSTED, stockDraft.outcome());
        FailureEvidence stockParent = stockDraft.failures().stream()
                .filter(f -> f.resource().equals(missingTool) && f.slotEvidence().size() == 1)
                .findFirst().orElseThrow(() -> new AssertionError(stockDraft.failures().toString()));
        assertEquals(RouteFailureCause.STAGE_INPUT_MISSING, stockParent.rootCause());
        CandidateRouteEvidence stockRoute = stockParent.candidateRoutes().get(0);
        assertEquals(RouteAttemptOutcome.MISSING, stockRoute.outcome());
        assertEquals(RouteFailureCause.STAGE_INPUT_MISSING, stockRoute.cause());
        assertEquals("RTS-PLAN-008", stockRoute.code());
        SlotAllocationEvidence first = stockParent.slotEvidence().get(0);
        assertTrue(first.satisfied());
        assertEquals(List.of(stocked), first.chosenResources());
        assertEquals(1, first.stockHeld().size());
        assertEquals(AlternativeOutcome.STOCK_HELD, first.stockHeld().get(0).outcome());
        assertEquals(1, first.stockHeld().get(0).required());
        assertTrue(first.stockHeld().get(0).success());
        assertEquals(stocked, first.stockHeld().get(0).resource());
        assertTrue(first.planProduced().isEmpty());

        ItemKey made = PlanFixtures.item("slot_b_made");
        Recipe make = PlanFixtures.recipe("r:slot_b_make", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(stocked, 1)), List.of(PlanFixtures.guaranteed(made, 1)));
        ItemKey tool2 = PlanFixtures.item("slot_z_tool2");
        Recipe consumeMade = PlanFixtures.recipe("r:slot_consume_made", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(made, 1), PlanFixtures.catalyst(tool2)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanCoreDraft producedDraft = solve(product, Map.of(stocked, 1), List.of(make, consumeMade), List.of("s1"));
        assertEquals(SearchOutcome.EXHAUSTED, producedDraft.outcome());
        FailureEvidence producedParent = producedDraft.failures().stream()
                .filter(f -> f.resource().equals(tool2) && f.slotEvidence().size() == 1)
                .findFirst().orElseThrow(() -> new AssertionError(producedDraft.failures().toString()));
        SlotAllocationEvidence producedSlot = producedParent.slotEvidence().get(0);
        assertTrue(producedSlot.satisfied());
        assertEquals(List.of(made), producedSlot.chosenResources());
        assertEquals(1, producedSlot.planProduced().size());
        assertEquals(AlternativeOutcome.PLAN_PRODUCED, producedSlot.planProduced().get(0).outcome());
        assertEquals(1, producedSlot.planProduced().get(0).required());
        assertTrue(producedSlot.planProduced().get(0).success());
        assertEquals(made, producedSlot.planProduced().get(0).resource());
        assertTrue(producedSlot.stockHeld().isEmpty());
        assertTrue(producedDraft.stages().isEmpty(), "stage rejection rolls back all planned stages");
    }
    @Test
    void realQuantumStockPartialRecordsTypedQuantumEvidenceWithoutParsingLegacySteps() {
        ItemKey product = PlanFixtures.item("quantum_product");
        ItemKey copper = PlanFixtures.item("quantum_copper");
        Recipe recipe = PlanFixtures.recipe("r:quantum_product", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consumeAny(List.of(copper), 4, 10_000, 4)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        PlanCoreDraft draft = solve(product, Map.of(copper, 3), List.of(recipe), List.of("s1"));
        assertEquals(SearchOutcome.EXHAUSTED, draft.outcome());
        FailureEvidence parent = draft.failures().stream()
                .filter(f -> f.resource().equals(copper) && f.quantumBlocked()).findFirst().orElseThrow();
        assertEquals(RouteFailureCause.QUANTUM_BLOCKED, parent.rootCause());
        CandidateRouteEvidence route = parent.candidateRoutes().get(0);
        assertEquals(RouteAttemptOutcome.QUANTUM, route.outcome());
        assertEquals(RouteFailureCause.QUANTUM_BLOCKED, route.cause());
        assertEquals("RTS-PLAN-010", route.code());
        SlotAllocationEvidence slot = parent.slotEvidence().get(0);
        assertFalse(slot.satisfied());
        assertTrue(slot.quantumBlocked());
        assertEquals(4, slot.quantum());
        assertEquals(4, slot.required());
        assertEquals(3, slot.available());
        assertEquals(1, slot.stockHeld().size());
        assertEquals(3, slot.stockHeld().get(0).required());
        assertEquals(AlternativeOutcome.STOCK_HELD, slot.stockHeld().get(0).outcome());
        assertTrue(parent.typedAlternatives().stream().anyMatch(a -> a.resource().equals(copper)
                && a.outcome() == AlternativeOutcome.STOCK_HELD));
    }

    @Test
    void realDistinguishedDisabledAndSelfCycleRoutesUseTypedRejectionReasons() {
        ItemKey product = PlanFixtures.item("disabled_product");
        ItemKey raw = PlanFixtures.item("disabled_raw");
        Recipe chanced = PlanFixtures.recipe("r:disabled_product", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)), List.of(PlanFixtures.chanced(product, 1, 5_000)));
        PlanPolicy disallow = PlanFixtures.policy(PlanMode.AUTO, Map.of(), false, false, false);
        PlanCoreDraft denied = new PlanCoreSolver().solve(PlanFixtures.request(new Goal(product, 1),
                PlanFixtures.stock(raw, 1), PlanFixtures.catalog(chanced), List.of(PlanFixtures.station("s1")),
                disallow));
        assertEquals(SearchOutcome.EXHAUSTED, denied.outcome());
        FailureEvidence disabled = denied.failures().stream().filter(f -> f.resource().equals(product))
                .findFirst().orElseThrow();
        assertEquals(RouteFailureCause.CHANCED_TARGET_DISALLOWED, disabled.rootCause());
        assertTrue(disabled.terminal().failuresAuthoritative());
        CandidateRouteEvidence off = disabled.candidateRoutes().get(0);
        assertEquals(RouteAttemptOutcome.DISABLED, off.outcome());
        assertEquals(RouteFailureCause.CHANCED_TARGET_DISALLOWED, off.cause());
        assertEquals(RouteRejectionReason.CHANCED_TARGET_DISALLOWED, off.rejectionReason());
        assertEquals(chanced.id(), off.recipeId());
        assertNull(off.kind());
        assertFalse(off.succeeded());

        ItemKey loop = PlanFixtures.item("loop_product");
        ItemKey byproduct = PlanFixtures.item("loop_byproduct");
        Recipe self = PlanFixtures.recipe("r:loop_product", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(byproduct, 1)),
                List.of(PlanFixtures.guaranteed(loop, 1), PlanFixtures.guaranteedExtra(byproduct, 1)));
        PlanCoreDraft cyclic = solve(loop, Map.of(), List.of(self), List.of("s1"));
        assertEquals(SearchOutcome.EXHAUSTED, cyclic.outcome());
        FailureEvidence cycle = cyclic.failures().stream().filter(f -> f.resource().equals(loop))
                .findFirst().orElseThrow();
        assertEquals(RouteFailureCause.CYCLE, cycle.rootCause());
        assertEquals(RouteAttemptOutcome.CYCLE, cycle.candidateRoutes().get(0).outcome());
        assertEquals(RouteFailureCause.CYCLE, cycle.candidateRoutes().get(0).cause());
        assertEquals(RouteRejectionReason.SELF_LOOP, cycle.candidateRoutes().get(0).rejectionReason());
        assertTrue(cycle.steps().contains("no_eligible_route"));
    }

    @Test
    void realSharedPortConflictDiagnosticBecomesTypedPortConstraintEvidence() {
        ItemKey product = PlanFixtures.item("port_typed_product");
        ItemKey raw = PlanFixtures.item("port_typed_raw");
        Recipe recipe = PlanFixtures.recipe("r:port_typed", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)), List.of(PlanFixtures.guaranteed(product, 1)));
        PlanDiagnostic conflict = new PlanDiagnostic(PlanCoreDiagnostics.SHARED_PORT, PlanSeverity.WARN,
                "rts.test.shared.capacity", Map.of("reason", "capacity_exceeded", "capacity", 2,
                "demand", 4, "portId", "port:shared"), -1, recipe.id().canonical());
        PlanCoreHooks hooks = new PlanCoreHooks() {
            @Override public BatchPlanner batchPlanner() {
                return request -> BatchDecision.rejected("capacity_exceeded", null, List.of(conflict));
            }
        };
        PlanCoreDraft draft = new PlanCoreSolver().solve(PlanFixtures.request(new Goal(product, 1),
                PlanFixtures.stock(raw, 1), List.of(recipe), List.of(PlanFixtures.station("s1"))), hooks);
        assertEquals(SearchOutcome.EXHAUSTED, draft.outcome());
        FailureEvidence failure = draft.failures().stream().filter(f -> f.resource().equals(product))
                .findFirst().orElseThrow();
        assertEquals(RouteFailureCause.SHARED_PORT_CONFLICT, failure.rootCause());
        CandidateRouteEvidence route = failure.candidateRoutes().get(0);
        assertEquals(RouteAttemptOutcome.SHARED_PORT_CONFLICT, route.outcome());
        assertEquals(RouteFailureCause.SHARED_PORT_CONFLICT, route.cause());
        assertEquals(PlanCoreDiagnostics.SHARED_PORT, route.code());
        assertEquals(1, failure.portConstraints().size());
        PortConstraintEvidence port = failure.portConstraints().get(0);
        assertTrue(port.evaluated());
        assertFalse(port.feasible());
        assertTrue(port.sharedPortViolation());
        assertEquals(PlanCoreDiagnostics.SHARED_PORT, port.code());
        assertEquals("capacity_exceeded", port.reason());
        assertEquals(2, port.capacity());
        assertEquals(4, port.demand());
        assertTrue(draft.diagnostics().stream().anyMatch(d -> d.code().equals(PlanCoreDiagnostics.SHARED_PORT)));
    }

    @Test
    void realBudgetAndCancelAndTruncatedTerminalsNeverAuthorizeShortageProof() {
        ItemKey product = PlanFixtures.item("terminal_product");
        ItemKey raw = PlanFixtures.item("terminal_raw");
        Recipe recipe = PlanFixtures.recipe("r:terminal_product", PlanFixtures.goodGroup(),
                List.of(PlanFixtures.consume(raw, 1)), List.of(PlanFixtures.guaranteed(product, 1)));
        PlanRequest request = PlanFixtures.request(new Goal(product, 1), PlanFixtures.stock(raw, 1),
                List.of(recipe), List.of(PlanFixtures.station("s1")));

        CountingGuard exhausted = new CountingGuard(0, 0, 0, 0, 0);
        PlanCoreHooks budgetHooks = new PlanCoreHooks() {
            @Override public SearchGuard guard() { return exhausted; }
        };
        PlanCoreDraft budget = new PlanCoreSolver().solve(request, budgetHooks);
        assertEquals(SearchOutcome.BUDGET, budget.outcome());
        assertEquals(SearchTerminationKind.BUDGET_EXHAUSTED, budget.terminal().kind());
        assertEquals(PlanCoreDiagnostics.BUDGET_EXHAUSTED, budget.terminal().code());
        assertFalse(budget.terminal().exhaustive());
        assertFalse(budget.terminal().failuresAuthoritative());
        assertTrue(budget.failures().isEmpty());
        assertEquals(1, budget.terminal().nodesVisited());

        PlanCoreDraft cancelled = new PlanCoreSolver().solve(request, new PlanCoreHooks() {
            @Override public SearchGuard guard() { return stopGuard(SearchOutcome.CANCELLED, 7L); }
        });
        assertEquals(SearchOutcome.CANCELLED, cancelled.outcome());
        assertEquals(SearchTerminationKind.CANCELLED, cancelled.terminal().kind());
        assertEquals(PlanCoreDiagnostics.CANCELLED, cancelled.terminal().code());
        assertFalse(cancelled.terminal().exhaustive());
        assertFalse(cancelled.terminal().failuresAuthoritative());
        assertEquals(7L, cancelled.terminal().elapsedMillis());
        assertTrue(cancelled.failures().isEmpty());
        assertTrue(cancelled.diagnostics().stream().anyMatch(d -> d.code().equals(PlanCoreDiagnostics.CANCELLED)));

        PlanCoreDraft truncated = new PlanCoreSolver().solve(request, new PlanCoreHooks() {
            @Override public SearchGuard guard() { return stopGuard(SearchOutcome.TRUNCATED, 9L); }
        });
        assertEquals(SearchOutcome.TRUNCATED, truncated.outcome());
        assertEquals(SearchTerminationKind.TRUNCATED, truncated.terminal().kind());
        assertEquals(PlanCoreDiagnostics.BUDGET_EXHAUSTED, truncated.terminal().code());
        assertFalse(truncated.terminal().exhaustive());
        assertFalse(truncated.terminal().failuresAuthoritative());
        assertTrue(truncated.failures().isEmpty());
        assertTrue(truncated.stages().isEmpty());
        assertTrue(truncated.diagnostics().stream().anyMatch(d -> d.code().equals(PlanCoreDiagnostics.BUDGET_EXHAUSTED)
                && d.messageKey().endsWith("truncated")));

        PlanCoreDraft ready = new PlanCoreSolver().solve(request);
        assertEquals(SearchOutcome.READY, ready.outcome());
        assertEquals(SearchTerminationKind.READY, ready.terminal().kind());
        assertFalse(ready.terminal().failuresAuthoritative());
        assertFalse(ready.terminal().exhaustive());
        PlanCoreDraft unsupported = new PlanCoreSolver().solve(PlanFixtures.request(new Goal(product, 1),
                PlanFixtures.stock(), List.<Recipe>of(), List.of(PlanFixtures.station("s1"))));
        assertTrue(unsupported.outcome() == SearchOutcome.UNSUPPORTED
                || unsupported.outcome() == SearchOutcome.EXHAUSTED);
        assertEquals(unsupported.outcome(), unsupported.terminal().outcome());
    }

    @Test
    void terminalTypedInvariantsRejectFalseVerificationAndExhaustedCannotLackAuthorization() {
        assertTrue(SearchTerminationEvidence.ready(0, 0).failuresAuthoritative() == false);
        assertTrue(SearchTerminationEvidence.untyped().unspecified());
        assertThrows(IllegalArgumentException.class, () -> new SearchTerminationEvidence(
                SearchOutcome.BUDGET, SearchTerminationKind.BUDGET_EXHAUSTED, "RTS-PLAN-016", true, false, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new SearchTerminationEvidence(
                SearchOutcome.CANCELLED, SearchTerminationKind.CANCELLED, "RTS-PLAN-017", false, true, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new SearchTerminationEvidence(
                SearchOutcome.TRUNCATED, SearchTerminationKind.EXHAUSTED, "", false, false, 0, 0));
        SearchTerminationEvidence unauthorized = new SearchTerminationEvidence(SearchOutcome.EXHAUSTED,
                SearchTerminationKind.EXHAUSTED, "", true, false, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> new PlanCoreDraft(SearchOutcome.EXHAUSTED,
                List.of(), List.of(), Map.of(), List.of(), List.of(), 0, 0, unauthorized));
        assertThrows(IllegalArgumentException.class, () -> new CandidateRouteEvidence(0,
                RecipeId.parse("r:ok"), null, false, false, RouteAttemptOutcome.OK,
                RouteFailureCause.MISSING_RESOURCE, "", null, null));
        assertThrows(IllegalArgumentException.class, () -> new CandidateRouteEvidence(0,
                RecipeId.parse("r:bad"), null, false, false, RouteAttemptOutcome.MISSING,
                RouteFailureCause.NONE, "", null, null));
        assertThrows(IllegalArgumentException.class, () -> new PortConstraintEvidence(false, true, "", "",
                java.util.Set.of(), List.of(), -1, -1));
        assertTrue(new CandidateRouteEvidence(0, RecipeId.parse("r:ok"), null, false, false,
                RouteAttemptOutcome.OK, RouteFailureCause.NONE, "", null, null).succeeded());
    }

    private static SearchGuard stopGuard(SearchOutcome returned, long elapsed) {
        return new SearchGuard() {
            private boolean stopped;
            @Override public void reset() { stopped = false; }
            @Override public void beginNode(int depth, String nodeKey) { stopped = true; }
            @Override public void checkpoint(String nodeKey) { }
            @Override public void checkCandidates(int count) { }
            @Override public void checkAlternatives(int count) { }
            @Override public void checkStages(int count) { }
            @Override public boolean stopped() { return stopped; }
            @Override public SearchOutcome outcome() { return stopped ? returned : null; }
            @Override public long elapsedMillis() { return elapsed; }
        };
    }
}
