package com.gtnhrts.rts.test.autocore.plan.service;

import static com.gtnhrts.rts.test.autocore.plan.service.PlanHashDeterminismTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreDraft;
import com.gtnhrts.rts.autocore.plan.core.SearchOutcome;
import com.gtnhrts.rts.autocore.plan.service.PlanRevisionGuard;
import com.gtnhrts.rts.autocore.plan.service.PlanHashCanonicalizer;
import com.gtnhrts.rts.autocore.plan.service.PlanServiceEngine;
import com.gtnhrts.rts.autocore.plan.service.PlanSession;
import com.gtnhrts.rts.autocore.plan.service.PlanSessionStore;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class PlanSessionStateTest {
    private static List<String> codes(Plan plan) { return plan.diagnostics().stream().map(PlanDiagnostic::code).toList(); }
    private static PlanDiagnostic find(Plan plan, String code) {
        return plan.diagnostics().stream().filter(d -> d.code().equals(code)).findFirst().orElse(null);
    }

    @Test
    void previewReturnsReadOnlyReadyPlanAndRegistersSessionWithoutExtraCalls() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        AtomicReference<PlanRequest> seen = new AtomicReference<>();
        AtomicReference<Integer> calls = new AtomicReference<>(0);
        PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
            seen.set(request);
            calls.set(calls.get() + 1);
            return readyDraft(press(1));
        });
        PlanRequest request = baseRequest();
        Plan plan = engine.preview(request);
        assertEquals(PlanStatus.READY, plan.status());
        assertNull(plan.previewOf());
        assertSame(request, seen.get());
        assertEquals(1, plan.stages().size());
        assertEquals(1, plan.stages().get(0).batches());
        assertEquals(1, plan.baseResourcesUsed().get(ORE));
        assertEquals(request.goal(), plan.goal());
        assertEquals(PlanHashCanonicalizer.inputHash(request), plan.inputHash());
        assertEquals(PlanHashCanonicalizer.policyHash(request.policy(), request.budget()), plan.policyHash());
        assertEquals(PlanHashCanonicalizer.planHash(plan), plan.planHash());
        assertTrue(codes(plan).isEmpty());
        assertEquals(1, engine.sessions().size());
        PlanSession session = engine.sessions().find(plan.id()).orElseThrow();
        assertEquals(PlanSession.State.READY, session.state());
        assertFalse(session.consumed());
        assertNull(session.previewOf());
        assertEquals(request.requestId().value(), session.requestId());
        assertEquals(GENERATION, session.generation());
        assertEquals(WORLD_REVISION, session.worldRevision());
        assertEquals(1, calls.get());
        assertEquals(PlanStatus.READY, engine.status(plan.id()));
        assertEquals(1, calls.get(), "status is a read, never a re-plan");
        assertEquals(1, engine.sessions().size());
        assertThrows(UnsupportedOperationException.class, () -> plan.stages().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.baseResourcesUsed().clear());
        assertThrows(UnsupportedOperationException.class, () -> plan.diagnostics().clear());

        Plan again = engine.preview(request);
        assertNotEquals(plan.id(), again.id());
        assertEquals(plan.planHash(), again.planHash());
        assertEquals(plan.stages(), again.stages());
        assertEquals(2, calls.get());
        assertEquals(2, engine.sessions().size());
    }

    @Test
    void manualWithoutPinsWaitsForSelectionAndPinnedPreviewCanBecomeReady() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        StepClock clock = new StepClock();
        PlanServiceEngine engine = new PlanServiceEngine(revision, clock);
        var catalog = catalog("smelt-catalog", 1L, smeltRecipe());
        PlanRequest waitingRequest = request("manual-wait", GENERATION, WORLD_REVISION, GOAL, Map.of(ORE, 1),
                Confidence.OBSERVED, catalog, manualPolicy(Map.of()), PlanBudget.standard());
        Plan waiting = engine.preview(waitingRequest);
        assertEquals(PlanStatus.WAITING_FOR_SELECTION, waiting.status());
        assertTrue(waiting.stages().isEmpty());
        assertTrue(waiting.edges().isEmpty());
        assertTrue(waiting.shortages().isEmpty());
        assertTrue(waiting.baseResourcesUsed().isEmpty());
        assertEquals(0L, waiting.nodesVisited());
        assertTrue(codes(waiting).isEmpty(), "unselected manual tree is not a material shortage");
        assertEquals(PlanStatus.WAITING_FOR_SELECTION, engine.status(waiting.id()));

        PlanRequest pinnedRequest = request("manual-pinned", GENERATION, WORLD_REVISION, GOAL, Map.of(ORE, 1),
                Confidence.OBSERVED, catalog, manualPolicy(Map.of(INGOT, SMELT)), PlanBudget.standard(),
                List.of(smeltStation()));
        Plan pinned = engine.preview(pinnedRequest);
        assertEquals(PlanStatus.READY, pinned.status(), "diagnostics=" + pinned.diagnostics());
        assertFalse(pinned.stages().isEmpty());
        assertEquals(SMELT, pinned.stages().get(0).recipeId());
        assertEquals(1, pinned.stages().get(0).batches());
        assertEquals(PlanStatus.READY, engine.status(pinned.id()));
    }

    @Test
    void infeasibleManualPinIsNoSolution012WithProofAndNoStages() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        PlanServiceEngine engine = new PlanServiceEngine(revision, new StepClock());
        PlanRequest pinnedMissing = request("manual-bad-pin", GENERATION, WORLD_REVISION, GOAL, Map.of(ORE, 1),
                Confidence.OBSERVED, catalog("smelt-catalog", 1L, smeltRecipe()),
                manualPolicy(Map.of(INGOT, new RecipeId("test:missing"))), PlanBudget.standard());
        Plan plan = engine.preview(pinnedMissing);
        assertEquals(PlanStatus.NO_SOLUTION, plan.status(), "diagnostics=" + plan.diagnostics());
        assertTrue(plan.stages().isEmpty());
        assertTrue(plan.edges().isEmpty());
        assertFalse(plan.shortages().isEmpty(), "complete exhausted proof required for NO_SOLUTION");
        assertTrue(plan.shortages().stream().allMatch(p -> p.required() > p.available()));
        assertTrue(plan.shortages().stream().allMatch(p -> !p.proofSteps().isEmpty()));
        assertTrue(codes(plan).contains("RTS-PLAN-012"), "diagnostics=" + plan.diagnostics());
        assertEquals(PlanStatus.NO_SOLUTION, engine.status(plan.id()));
    }

    @Test
    void unknownOrEstimatedObservationIsUnsupported001WithoutShortageProof() {
        for (Confidence confidence : List.of(Confidence.UNKNOWN, Confidence.ESTIMATED)) {
            MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
            PlanServiceEngine engine = new PlanServiceEngine(revision, new StepClock());
            PlanRequest unknown = request("unknown-" + confidence, GENERATION, WORLD_REVISION, GOAL, Map.of(),
                    confidence, catalog("empty", 1L), autoPolicy(), PlanBudget.standard());
            Plan plan = engine.preview(unknown);
            assertEquals(PlanStatus.UNSUPPORTED, plan.status(), confidence.name());
            assertTrue(plan.stages().isEmpty());
            assertTrue(plan.shortages().isEmpty(), "unknown stock is never zero-filled into shortage proof");
            assertTrue(codes(plan).contains("RTS-PLAN-001"), "diagnostics=" + plan.diagnostics());
            assertFalse(codes(plan).contains("RTS-PLAN-007"));
            assertEquals(PlanStatus.UNSUPPORTED, engine.status(plan.id()));
        }
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        PlanRequest badRequest = request("bad-observation-revision", GENERATION, WORLD_REVISION, GOAL, Map.of(),
                Confidence.OBSERVED, catalog("empty", 1L), autoPolicy(), PlanBudget.standard());
        PlanRequest mismatched = new PlanRequest(badRequest.requestId(), badRequest.generation(), badRequest.worldRevision(),
                badRequest.goal(), badRequest.confirmedStock(), observation(WORLD_REVISION + 1L, Confidence.OBSERVED),
                badRequest.catalog(), badRequest.stations(), badRequest.topology(), badRequest.policy(), badRequest.budget());
        Plan invalid = new PlanServiceEngine(revision, new StepClock()).preview(mismatched);
        assertEquals(PlanStatus.UNSUPPORTED, invalid.status());
        assertTrue(codes(invalid).contains("RTS-PLAN-001"));
        assertTrue(invalid.shortages().isEmpty());
    }

    @Test
    void budgetAndTruncatedAreBudgetExhausted016WithNoStagesOrShortages() {
        for (SearchOutcome outcome : List.of(SearchOutcome.BUDGET, SearchOutcome.TRUNCATED)) {
            MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
            PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> outcome(outcome));
            Plan plan = engine.preview(baseRequest());
            assertEquals(PlanStatus.BUDGET_EXHAUSTED, plan.status(), outcome.name());
            assertTrue(plan.stages().isEmpty());
            assertTrue(plan.edges().isEmpty());
            assertTrue(plan.baseResourcesUsed().isEmpty());
            assertTrue(plan.shortages().isEmpty(), "incomplete/truncated search never reports shortage proof");
            assertTrue(codes(plan).contains("RTS-PLAN-016"), "diagnostics=" + plan.diagnostics());
            assertFalse(codes(plan).contains("RTS-PLAN-007"));
            assertEquals(PlanStatus.BUDGET_EXHAUSTED, engine.status(plan.id()));
        }
    }

    @Test
    void realExhaustedSearchProducesNoSolutionWithTypedProofAndNoStages() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        PlanServiceEngine engine = new PlanServiceEngine(revision, new StepClock());
        PlanRequest noRecipe = request("no-recipe", GENERATION, WORLD_REVISION, GOAL, Map.of(), Confidence.OBSERVED,
                catalog("empty-catalog", 1L), autoPolicy(), PlanBudget.standard());
        Plan plan = engine.preview(noRecipe);
        assertEquals(PlanStatus.NO_SOLUTION, plan.status(), "diagnostics=" + plan.diagnostics());
        assertTrue(plan.stages().isEmpty());
        assertTrue(plan.shortages().size() > 0);
        assertEquals(GOAL.key(), plan.shortages().get(0).resource());
        assertEquals(1, plan.shortages().get(0).required());
        assertEquals(0, plan.shortages().get(0).available());
        assertFalse(plan.shortages().get(0).proofSteps().isEmpty());
        assertTrue(codes(plan).contains("RTS-PLAN-003"), "diagnostics=" + plan.diagnostics());
        assertFalse(codes(plan).contains("RTS-PLAN-016"));
        assertEquals(PlanStatus.NO_SOLUTION, engine.status(plan.id()));
    }

    @Test
    void cancelReadyIsIdempotentClearsStagesAndUnknownIdsAreNoop() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        AtomicReference<Integer> calls = new AtomicReference<>(0);
        PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
            calls.set(calls.get() + 1);
            return readyDraft(press(1));
        });
        Plan plan = engine.preview(baseRequest());
        PlanId id = plan.id();
        engine.cancel(id);
        assertEquals(PlanStatus.CANCELLED, engine.status(id));
        assertEquals(PlanStatus.READY, plan.status(), "returned Plan value remains immutable");
        PlanSession session = engine.sessions().find(id).orElseThrow();
        assertEquals(PlanSession.State.CANCELLED, session.state());
        assertEquals(PlanStatus.CANCELLED, session.plan().status());
        assertTrue(session.plan().stages().isEmpty());
        assertTrue(session.plan().shortages().isEmpty());
        assertTrue(codes(session.plan()).contains("RTS-PLAN-017"));
        assertEquals(PlanHashCanonicalizer.planHash(session.plan()), session.plan().planHash());
        Plan stored = session.plan();
        engine.cancel(id);
        assertSame(stored, session.plan(), "second cancel is idempotent");
        assertEquals(1, calls.get());
        PlanId unknown = new PlanId("no-such-plan");
        assertEquals(PlanStatus.STALE, engine.status(unknown));
        engine.cancel(unknown);
        engine.cancel(null);
        assertEquals(1, engine.sessions().size());
        assertEquals(1, calls.get());
    }

    @Test
    void cancelWhilePlanningDiscardsLateReadyResultAndLeavesCancelled017() throws Exception {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
            entered.countDown();
            try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
            return readyDraft(press(1));
        });
        AtomicReference<Plan> result = new AtomicReference<>();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread solver = new Thread(() -> {
            try { result.set(engine.preview(baseRequest())); }
            catch (Throwable failure) { thrown.set(failure); }
        }, "p064-slow-preview");
        solver.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertEquals(1, engine.sessions().size());
        PlanSession planning = engine.sessions().snapshot().get(0);
        PlanId id = planning.planId();
        assertEquals(PlanSession.State.PLANNING, planning.state());
        assertEquals(PlanStatus.STALE, engine.status(id), "planning is not yet READY");
        engine.cancel(id);
        assertEquals(PlanStatus.CANCELLED, engine.status(id));
        release.countDown();
        solver.join(5000);
        assertFalse(solver.isAlive());
        assertNull(thrown.get());
        Plan late = result.get();
        assertNotNull(late);
        assertEquals(PlanStatus.CANCELLED, late.status());
        assertTrue(late.stages().isEmpty(), "late READY solver result is discarded");
        assertTrue(late.shortages().isEmpty());
        assertTrue(codes(late).contains("RTS-PLAN-017"));
        assertEquals(PlanHashCanonicalizer.planHash(late), late.planHash());
        assertEquals(late, engine.sessions().find(id).orElseThrow().plan());
        assertEquals(PlanStatus.CANCELLED, engine.status(id));
        assertEquals(1, engine.sessions().size());
    }

    @Test
    void statusExpiryOnRevisionOrGenerationChangeMarksStale018WithoutRecomputing() {
        for (int mode = 0; mode < 2; mode++) {
            MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
            AtomicReference<Integer> calls = new AtomicReference<>(0);
            PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
                calls.set(calls.get() + 1);
                return readyDraft(press(1));
            });
            Plan plan = engine.preview(baseRequest());
            PlanId id = plan.id();
            if (mode == 0) revision.advanceRevision(WORLD_REVISION + 1L); else revision.advanceGeneration(GENERATION + 1L);
            assertEquals(1, calls.get());
            assertEquals(PlanStatus.STALE, engine.status(id));
            Plan stored = engine.sessions().find(id).orElseThrow().plan();
            assertEquals(PlanStatus.STALE, stored.status());
            assertTrue(stored.stages().isEmpty());
            assertTrue(stored.edges().isEmpty());
            assertTrue(stored.shortages().isEmpty());
            assertTrue(codes(stored).contains("RTS-PLAN-018"));
            assertFalse(codes(stored).contains("RTS-PLAN-007"));
            assertEquals(PlanHashCanonicalizer.planHash(stored), stored.planHash());
            assertEquals(1, calls.get(), "expiry is lazy status-only, no auto re-plan");
            assertEquals(PlanStatus.STALE, engine.status(id));
            Plan storedAfterSecondStatus = engine.sessions().find(id).orElseThrow().plan();
            assertEquals(stored.planHash(), storedAfterSecondStatus.planHash());
            assertEquals(1, calls.get());
        }
    }

    @Test
    void sessionStoreCasIsSingleWinnerAndSnapshotIsDeterministic() {
        PlanRequest request = baseRequest();
        PlanSessionStore store = new PlanSessionStore();
        PlanId a = new PlanId("session-a"), b = new PlanId("session-b");
        PlanSession first = store.create(b, request, null);
        PlanSession second = store.create(a, request, null);
        assertThrows(IllegalStateException.class, () -> store.create(a, request, null));
        assertEquals(PlanSession.State.REQUESTED, first.state());
        assertTrue(store.cas(first, PlanSession.State.REQUESTED, PlanSession.State.PLANNING));
        assertFalse(store.cas(first, PlanSession.State.REQUESTED, PlanSession.State.READY));
        assertTrue(store.cas(first, PlanSession.State.PLANNING, PlanSession.State.CANCELLED));
        assertFalse(store.cas(first, PlanSession.State.PLANNING, PlanSession.State.CANCELLED));
        assertEquals(PlanSession.State.CANCELLED, first.state());
        assertEquals(List.of(a, b), store.snapshot().stream().map(PlanSession::planId).toList());
        assertTrue(store.find(null).isEmpty());
        assertTrue(store.find(new PlanId("missing")).isEmpty());
        assertEquals(second, store.find(a).orElseThrow());
        assertSame(first, store.snapshot().get(1));
        assertThrows(UnsupportedOperationException.class, () -> store.snapshot().clear());
    }
}
