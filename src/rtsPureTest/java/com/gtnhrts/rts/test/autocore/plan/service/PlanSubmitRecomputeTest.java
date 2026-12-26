package com.gtnhrts.rts.test.autocore.plan.service;

import static com.gtnhrts.rts.test.autocore.plan.service.PlanHashDeterminismTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreDraft;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreSolver;
import com.gtnhrts.rts.autocore.plan.core.SearchOutcome;
import com.gtnhrts.rts.autocore.plan.service.PlanHashCanonicalizer;
import com.gtnhrts.rts.autocore.plan.service.PlanServiceEngine;
import com.gtnhrts.rts.autocore.plan.service.PlanSession;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class PlanSubmitRecomputeTest {
    private static List<String> codes(Plan plan) {
        return plan.diagnostics().stream().map(PlanDiagnostic::code).toList();
    }

    private static PlanDiagnostic diagnostic(Plan plan, String code) {
        return plan.diagnostics().stream().filter(d -> d.code().equals(code)).findFirst().orElse(null);
    }

    private static PlanServiceEngine queued(MutableRevision revision, StepClock clock, Deque<PlanCoreDraft> queue,
            AtomicInteger calls) {
        return engine(revision, clock, (request, hooks) -> {
            calls.incrementAndGet();
            PlanCoreDraft next = queue.pollFirst();
            if (next == null) throw new AssertionError("unexpected extra planner call");
            return next;
        });
    }

    private static void assertNonExecutable(Plan plan, PlanStatus expected, String expectedCode) {
        assertEquals(expected, plan.status());
        assertTrue(plan.stages().isEmpty());
        assertTrue(plan.edges().isEmpty());
        assertTrue(plan.baseResourcesUsed().isEmpty());
        assertTrue(plan.shortages().isEmpty());
        assertTrue(codes(plan).contains(expectedCode), "diagnostics=" + plan.diagnostics());
        assertEquals(PlanHashCanonicalizer.planHash(plan), plan.planHash());
    }

    @Test
    void submitSameLatestRecomputesFreshReadyPlanAndConsumesPreview() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        AtomicInteger calls = new AtomicInteger();
        List<PlanRequest> seen = Collections.synchronizedList(new ArrayList<>());
        PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
            calls.incrementAndGet();
            seen.add(request);
            return readyDraft(press(1));
        });
        PlanRequest latest = baseRequest();
        Plan preview = engine.preview(latest);
        assertEquals(PlanStatus.READY, preview.status());
        Plan submitted = engine.submit(latest, preview.id());
        assertEquals(PlanStatus.READY, submitted.status(), "diagnostics=" + submitted.diagnostics());
        assertNotEquals(preview.id(), submitted.id());
        assertEquals(preview.id(), submitted.previewOf());
        assertEquals(preview.stages(), submitted.stages());
        assertEquals(preview.planHash(), submitted.planHash(), "same values/hashes, ids excluded");
        assertEquals(PlanHashCanonicalizer.planHash(submitted), submitted.planHash());
        assertEquals(PlanStatus.READY, submitted.status());
        assertTrue(codes(submitted).isEmpty(), "unchanged recompute has no 006");
        assertEquals(2, calls.get());
        assertSame(latest, seen.get(0));
        assertSame(latest, seen.get(1));
        assertEquals(2, engine.sessions().size());
        PlanSession old = engine.sessions().find(preview.id()).orElseThrow();
        assertTrue(old.consumed());
        assertEquals(PlanSession.State.STALE, old.state());
        assertEquals(PlanStatus.STALE, engine.status(preview.id()));
        assertNonExecutable(old.plan(), PlanStatus.STALE, "RTS-PLAN-018");
        assertEquals(PlanStatus.READY, engine.status(submitted.id()));
        assertFalse(engine.sessions().find(submitted.id()).orElseThrow().consumed());
        assertEquals(PlanStatus.READY, preview.status(), "returned preview value is immutable");
        assertEquals(1, preview.stages().get(0).batches());
        assertEquals(2, calls.get(), "status never replans");
    }

    @Test
    void submitUsesLatestSnapshotAndMarksQuantityOrRouteChanges006WithoutReusingPreviewValues() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        StepClock clock = new StepClock();
        AtomicInteger calls = new AtomicInteger();
        Deque<PlanCoreDraft> quantityQueue = new ArrayDeque<>(List.of(readyDraft(press(1)), readyDraft(press(2))));
        PlanServiceEngine quantityEngine = queued(revision, clock, quantityQueue, calls);
        PlanRequest latest = request("request-latest", GENERATION, WORLD_REVISION, GOAL, Map.of(ORE, 2),
                Confidence.OBSERVED, catalog("catalog-1", 1L), autoPolicy(), PlanBudget.standard());
        Plan preview = quantityEngine.preview(request("request-old", GENERATION, WORLD_REVISION, GOAL,
                Map.of(ORE, 1), Confidence.OBSERVED, catalog("catalog-1", 1L), autoPolicy(), PlanBudget.standard()));
        Plan changed = quantityEngine.submit(latest, preview.id());
        assertEquals(PlanStatus.READY, changed.status(), "diagnostics=" + changed.diagnostics());
        assertEquals(preview.id(), changed.previewOf());
        assertNotEquals(preview.id(), changed.id());
        assertEquals(2, changed.stages().get(0).batches(), "fresh stage values, not old preview values");
        assertEquals(2, changed.baseResourcesUsed().get(ORE));
        assertNotEquals(preview.stages(), changed.stages());
        PlanDiagnostic changedDiag = diagnostic(changed, "RTS-PLAN-006");
        assertNotNull(changedDiag, "diagnostics=" + changed.diagnostics());
        assertEquals("quantity", changedDiag.args().get("changed"));
        assertEquals(PlanHashCanonicalizer.inputHash(latest), changed.inputHash());
        assertEquals(PlanHashCanonicalizer.policyHash(latest.policy(), latest.budget()), changed.policyHash());
        assertEquals(PlanHashCanonicalizer.planHash(changed), changed.planHash());
        assertNotEquals(preview.planHash(), changed.planHash());
        assertEquals(2, calls.get());
        assertEquals(1, preview.stages().get(0).batches(), "preview object remains immutable");
        assertEquals(PlanStatus.READY, preview.status());
        assertEquals(PlanStatus.STALE, quantityEngine.status(preview.id()));
        assertEquals(PlanStatus.READY, quantityEngine.status(changed.id()));

        AtomicInteger routeCalls = new AtomicInteger();
        Deque<PlanCoreDraft> routeQueue = new ArrayDeque<>(List.of(readyDraft(press(1)), readyDraft(hammer(1))));
        PlanServiceEngine routeEngine = queued(new MutableRevision(GENERATION, WORLD_REVISION), new StepClock(),
                routeQueue, routeCalls);
        Plan basePreview = routeEngine.preview(baseRequest());
        Plan routeChanged = routeEngine.submit(baseRequest(), basePreview.id());
        assertEquals(PlanStatus.READY, routeChanged.status(), "diagnostics=" + routeChanged.diagnostics());
        assertEquals(HAMMER, routeChanged.stages().get(0).recipeId());
        assertNotEquals(PRESS, routeChanged.stages().get(0).recipeId());
        PlanDiagnostic routeDiag = diagnostic(routeChanged, "RTS-PLAN-006");
        assertNotNull(routeDiag, "diagnostics=" + routeChanged.diagnostics());
        assertEquals("route", routeDiag.args().get("changed"));
        assertEquals(PlanHashCanonicalizer.planHash(routeChanged), routeChanged.planHash());
        assertEquals(2, routeCalls.get());
        assertNonExecutable(routeEngine.sessions().find(basePreview.id()).orElseThrow().plan(), PlanStatus.STALE, "RTS-PLAN-018");
        assertEquals(PlanStatus.READY, routeEngine.status(routeChanged.id()));
    }

    @Test
    void previewNonReadyToReadyMarks006RoutesAndKeepsFreshStages() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        AtomicInteger calls = new AtomicInteger();
        Deque<PlanCoreDraft> queue = new ArrayDeque<>(List.of(outcome(SearchOutcome.WAITING_FOR_SELECTION),
                readyDraft(press(1))));
        PlanServiceEngine engine = queued(revision, new StepClock(), queue, calls);
        Plan preview = engine.preview(baseRequest());
        assertEquals(PlanStatus.WAITING_FOR_SELECTION, preview.status());
        Plan submitted = engine.submit(baseRequest(), preview.id());
        assertEquals(PlanStatus.READY, submitted.status(), "diagnostics=" + submitted.diagnostics());
        assertEquals(preview.id(), submitted.previewOf());
        assertEquals(press(1).recipeId(), submitted.stages().get(0).recipeId());
        PlanDiagnostic diag = diagnostic(submitted, "RTS-PLAN-006");
        assertNotNull(diag);
        assertEquals("routes", diag.args().get("changed"));
        assertEquals(PlanHashCanonicalizer.planHash(submitted), submitted.planHash());
        assertEquals(2, calls.get());
    }

    @Test
    void reusedOrUnknownPreviewCannotReturnSecondReadyAndNeverRecomputesAgain() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        AtomicInteger calls = new AtomicInteger();
        PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
            calls.incrementAndGet();
            return readyDraft(press(1));
        });
        Plan preview = engine.preview(baseRequest());
        Plan first = engine.submit(baseRequest(), preview.id());
        assertEquals(PlanStatus.READY, first.status());
        assertEquals(2, calls.get());
        Plan second = engine.submit(baseRequest(), preview.id());
        assertNotEquals(first.id(), second.id());
        assertNonExecutable(second, PlanStatus.STALE, "RTS-PLAN-018");
        assertEquals(2, calls.get(), "reused preview fails before any recompute");
        Plan unknown = engine.submit(baseRequest(), new PlanId("unknown-preview"));
        assertEquals(PlanStatus.STALE, unknown.status());
        assertNonExecutable(unknown, PlanStatus.STALE, "RTS-PLAN-018");
        assertTrue(codes(unknown).stream().noneMatch(c -> c.equals("RTS-PLAN-006")));
        Plan nullPreview = engine.submit(baseRequest(), null);
        assertEquals(PlanStatus.STALE, nullPreview.status());
        assertTrue(nullPreview.stages().isEmpty());
        assertEquals(2, calls.get());
        assertEquals(PlanStatus.READY, first.status(), "first returned READY value not mutated by later rejection");
        assertEquals(5, engine.sessions().size());
    }

    @Test
    void olderLatestOrAdvancedLiveRevisionIsStale018WithoutRecompute() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        AtomicInteger calls = new AtomicInteger();
        PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
            calls.incrementAndGet();
            return readyDraft(press(1));
        });
        Plan preview = engine.preview(baseRequest());
        PlanRequest older = request("older-generation", GENERATION - 1L, WORLD_REVISION, GOAL, Map.of(),
                Confidence.OBSERVED, catalog("catalog-1", 1L), autoPolicy(), PlanBudget.standard());
        Plan stale = engine.submit(older, preview.id());
        assertNonExecutable(stale, PlanStatus.STALE, "RTS-PLAN-018");
        assertEquals(1, calls.get(), "regressing latest request rejected before planner");
        assertTrue(engine.sessions().find(preview.id()).orElseThrow().consumed());
        assertEquals(PlanStatus.STALE, engine.status(preview.id()));
        assertEquals(PlanStatus.STALE, engine.status(stale.id()));

        AtomicInteger liveCalls = new AtomicInteger();
        MutableRevision moved = new MutableRevision(GENERATION, WORLD_REVISION);
        PlanServiceEngine liveEngine = engine(moved, new StepClock(), (request, hooks) -> {
            liveCalls.incrementAndGet();
            return readyDraft(press(1));
        });
        Plan freshPreview = liveEngine.preview(baseRequest());
        moved.advanceRevision(WORLD_REVISION + 1L);
        Plan movedResult = liveEngine.submit(baseRequest(), freshPreview.id());
        assertNonExecutable(movedResult, PlanStatus.STALE, "RTS-PLAN-018");
        assertEquals(1, liveCalls.get(), "revision moved after preview: recompute not started");
        assertTrue(liveEngine.sessions().find(freshPreview.id()).orElseThrow().consumed());
        assertEquals(PlanStatus.STALE, liveEngine.status(freshPreview.id()));
        assertNotEquals("", movedResult.diagnostics().get(0).code());
    }

    @Test
    void unknownLatestObservationSubmitIsUnsupported001WithNoShortageOrRecompute() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        AtomicInteger calls = new AtomicInteger();
        PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
            calls.incrementAndGet();
            return readyDraft(press(1));
        });
        Plan preview = engine.preview(baseRequest());
        PlanRequest latest = request("latest-unknown", GENERATION, WORLD_REVISION, GOAL, Map.of(),
                Confidence.UNKNOWN, catalog("catalog-1", 1L), autoPolicy(), PlanBudget.standard());
        Plan unsupported = engine.submit(latest, preview.id());
        assertNonExecutable(unsupported, PlanStatus.UNSUPPORTED, "RTS-PLAN-001");
        assertFalse(codes(unsupported).contains("RTS-PLAN-007"));
        assertEquals("RTS-PLAN-001", unsupported.diagnostics().get(0).code());
        assertEquals(1, calls.get(), "unknown latest is rejected without using old preview or planner");
        assertEquals(PlanStatus.UNSUPPORTED, engine.status(unsupported.id()));
        assertEquals(PlanStatus.STALE, engine.status(preview.id()));
        assertTrue(engine.sessions().find(preview.id()).orElseThrow().consumed());
    }

    @Test
    void recomputeNonReadyIsStale018RetainingRootDiagnosticsAndEmptyShortages() {
        for (SearchOutcome outcome : List.of(SearchOutcome.BUDGET, SearchOutcome.TRUNCATED,
                SearchOutcome.WAITING_FOR_SELECTION, SearchOutcome.UNSUPPORTED)) {
            MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
            AtomicInteger calls = new AtomicInteger();
            Deque<PlanCoreDraft> queue = new ArrayDeque<>(List.of(readyDraft(press(1)), outcome(outcome)));
            PlanServiceEngine engine = queued(revision, new StepClock(), queue, calls);
            Plan preview = engine.preview(baseRequest());
            Plan submitted = engine.submit(baseRequest(), preview.id());
            assertNonExecutable(submitted, PlanStatus.STALE, "RTS-PLAN-018");
            assertFalse(codes(submitted).contains("RTS-PLAN-006"), "changed flag never hides non-executable result");
            assertTrue(codes(submitted).contains("RTS-PLAN-018"), outcome.name());
            if (outcome == SearchOutcome.BUDGET || outcome == SearchOutcome.TRUNCATED) {
                assertTrue(codes(submitted).contains("RTS-PLAN-016"), outcome.name());
            }
            if (outcome == SearchOutcome.UNSUPPORTED) {
                assertTrue(codes(submitted).contains("RTS-PLAN-002"), outcome.name());
            }
            assertEquals(2, calls.get(), outcome.name());
            assertEquals(PlanStatus.STALE, engine.status(submitted.id()), outcome.name());
            assertFalse(codes(submitted).contains("RTS-PLAN-007"), "WAITING/budget/unsupported never invent shortage");
        }

        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        PlanRequest noRecipe = request("no-recipe", GENERATION, WORLD_REVISION, GOAL, Map.of(), Confidence.OBSERVED,
                catalog("empty", 1L), autoPolicy(), PlanBudget.standard());
        PlanCoreDraft noSolution = new PlanCoreSolver().solve(noRecipe);
        assertEquals(SearchOutcome.EXHAUSTED, noSolution.outcome());
        AtomicInteger calls = new AtomicInteger();
        PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
            int call = calls.incrementAndGet();
            return call == 1 ? readyDraft(press(1)) : noSolution;
        });
        Plan preview = engine.preview(baseRequest());
        Plan submitted = engine.submit(baseRequest(), preview.id());
        assertNonExecutable(submitted, PlanStatus.STALE, "RTS-PLAN-018");
        assertTrue(codes(submitted).contains("RTS-PLAN-003"), "root proof diagnostic retained: " + submitted.diagnostics());
        assertEquals(2, calls.get());
        assertEquals(PlanStatus.STALE, engine.status(submitted.id()));
    }

    @Test
    void policyOrBudgetChangeRecomputesUnderLatestPolicyHashAndMatchesFreshPreview() {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        AtomicInteger calls = new AtomicInteger();
        List<PlanRequest> seen = Collections.synchronizedList(new ArrayList<>());
        PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
            calls.incrementAndGet();
            seen.add(request);
            return readyDraft(press(1));
        });
        Plan preview = engine.preview(baseRequest());
        PlanPolicy changedPolicy = policy(PlanMode.AUTO, Map.of(), true, false, false, defaultCostOrder());
        PlanBudget changedBudget = new PlanBudget(32, 4000, 3000L, 512, 64, 16);
        PlanRequest latest = request("policy-changed", GENERATION, WORLD_REVISION, GOAL, Map.of(), Confidence.OBSERVED,
                catalog("catalog-1", 1L), changedPolicy, changedBudget);
        Plan result = engine.submit(latest, preview.id());
        assertEquals(PlanStatus.READY, result.status(), "diagnostics=" + result.diagnostics());
        assertEquals(2, calls.get());
        assertSame(latest, seen.get(1));
        assertNotEquals(preview.policyHash(), result.policyHash());
        assertEquals(PlanHashCanonicalizer.policyHash(changedPolicy, changedBudget), result.policyHash());
        assertEquals(preview.inputHash(), result.inputHash(), "inputHash excludes policy/budget");
        assertEquals(PlanHashCanonicalizer.planHash(result), result.planHash());
        assertNull(diagnostic(result, "RTS-PLAN-006"), "same route/quantity does not report 006");
        Plan fresh = engine.preview(latest);
        assertEquals(PlanStatus.READY, fresh.status());
        assertEquals(preview.inputHash(), fresh.inputHash());
        assertEquals(result.policyHash(), fresh.policyHash());
        assertEquals(result.planHash(), fresh.planHash(), "fresh latest-policy preview matches submit values/hash");
        assertEquals(3, calls.get());
        assertEquals(PlanStatus.STALE, engine.status(preview.id()));
        assertEquals(PlanStatus.READY, engine.status(result.id()));
    }

    @Test
    void overBudgetThrowingAndNullPlannerResultsFailClosedAsBudgetExhausted016() {
        PlanBudget tinyNodes = new PlanBudget(10, 2, 100L, 4, 8, 4);
        List<PlanServiceEngine.CorePlanner> badPlanners = List.of(
                (request, hooks) -> readyDraft(press(1), 3L, 1L),
                (request, hooks) -> readyDraft(press(1), 1L, 101L),
                (request, hooks) -> { throw new IllegalStateException("fixture-secret-solver-error"); },
                (request, hooks) -> null);
        for (int i = 0; i < badPlanners.size(); i++) {
            MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
            PlanServiceEngine.CorePlanner planner = badPlanners.get(i);
            PlanServiceEngine engine = engine(revision, new StepClock(), planner);
            PlanRequest request = request("tiny-" + i, GENERATION, WORLD_REVISION, GOAL, Map.of(),
                    Confidence.OBSERVED, catalog("catalog-1", 1L), autoPolicy(), tinyNodes);
            Plan plan = engine.preview(request);
            assertEquals(PlanStatus.BUDGET_EXHAUSTED, plan.status(), "case " + i + " diagnostics=" + plan.diagnostics());
            assertTrue(plan.stages().isEmpty());
            assertTrue(plan.shortages().isEmpty());
            assertTrue(codes(plan).contains("RTS-PLAN-016"));
            assertFalse(codes(plan).contains("RTS-PLAN-007"));
            assertFalse(plan.toString().contains("fixture-secret-solver-error"));
            assertEquals(PlanStatus.BUDGET_EXHAUSTED, engine.status(plan.id()));
            assertEquals(PlanHashCanonicalizer.planHash(plan), plan.planHash());
            assertEquals(PlanSession.State.BUDGET_EXHAUSTED, engine.sessions().find(plan.id()).orElseThrow().state());
        }
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        PlanBudget zeroStages = new PlanBudget(10, 100, 1000L, 0, 8, 4);
        PlanServiceEngine stageEngine = engine(revision, new StepClock(),
                (request, hooks) -> readyDraft(press(1), 1L, 1L));
        Plan noStagesBudget = stageEngine.preview(request("zero-stages", GENERATION, WORLD_REVISION, GOAL, Map.of(),
                Confidence.OBSERVED, catalog("catalog-1", 1L), autoPolicy(), zeroStages));
        assertEquals(PlanStatus.BUDGET_EXHAUSTED, noStagesBudget.status());
        assertTrue(noStagesBudget.stages().isEmpty());
        assertTrue(codes(noStagesBudget).contains("RTS-PLAN-016"));
    }

    @Test
    void cancelDuringSubmitWinsAndDiscardsLateReady017() throws Exception {
        for (boolean cancelPreview : List.of(true, false)) {
            MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            AtomicBoolean blocking = new AtomicBoolean(false);
            AtomicInteger calls = new AtomicInteger();
            PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
                calls.incrementAndGet();
                if (blocking.get()) {
                    entered.countDown();
                    try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
                }
                return readyDraft(press(1));
            });
            PlanRequest latest = baseRequest();
            Plan preview = engine.preview(latest);
            blocking.set(true);
            AtomicReference<Plan> result = new AtomicReference<>();
            AtomicReference<Throwable> thrown = new AtomicReference<>();
            Thread submitter = new Thread(() -> {
                try { result.set(engine.submit(latest, preview.id())); }
                catch (Throwable failure) { thrown.set(failure); }
            }, "p064-submit-" + cancelPreview);
            submitter.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            PlanId target;
            if (cancelPreview) {
                target = preview.id();
            } else {
                target = engine.sessions().snapshot().stream()
                        .filter(s -> !s.planId().equals(preview.id())).findFirst().orElseThrow().planId();
                assertEquals(PlanSession.State.PLANNING, engine.sessions().find(target).orElseThrow().state());
            }
            engine.cancel(target);
            release.countDown();
            submitter.join(5000);
            assertFalse(submitter.isAlive());
            assertNull(thrown.get());
            Plan cancelled = result.get();
            assertNotNull(cancelled);
            assertNonExecutable(cancelled, PlanStatus.CANCELLED, "RTS-PLAN-017");
            assertEquals(preview.id(), cancelled.previewOf());
            assertNotEquals(preview.id(), cancelled.id());
            assertEquals(2, calls.get());
            assertEquals(PlanStatus.CANCELLED, engine.status(cancelled.id()));
            assertEquals(PlanSession.State.CANCELLED, engine.sessions().find(cancelled.id()).orElseThrow().state());
            if (cancelPreview) {
                assertEquals(PlanStatus.CANCELLED, engine.status(preview.id()));
            } else {
                assertEquals(PlanStatus.STALE, engine.status(preview.id()));
                assertTrue(engine.sessions().find(preview.id()).orElseThrow().consumed());
            }
            assertTrue(engine.sessions().snapshot().stream().noneMatch(s -> s.plan() != null
                    && s.plan().status() == PlanStatus.READY && s.plan().id().equals(cancelled.id())));
        }
    }

    @Test
    void concurrentSubmitSamePreviewHasOneReadyWinnerAndOneStaleWithoutExtraReplan() throws Exception {
        MutableRevision revision = new MutableRevision(GENERATION, WORLD_REVISION);
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean blocking = new AtomicBoolean(false);
        AtomicInteger calls = new AtomicInteger();
        PlanServiceEngine engine = engine(revision, new StepClock(), (request, hooks) -> {
            calls.incrementAndGet();
            if (blocking.get()) {
                entered.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
            }
            return readyDraft(press(1));
        });
        PlanRequest latest = baseRequest();
        Plan preview = engine.preview(latest);
        blocking.set(true);
        AtomicReference<Plan> firstResult = new AtomicReference<>();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread first = new Thread(() -> {
            try { firstResult.set(engine.submit(latest, preview.id())); }
            catch (Throwable failure) { thrown.set(failure); }
        }, "p064-first-submit");
        first.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        Plan loser = engine.submit(latest, preview.id());
        assertNonExecutable(loser, PlanStatus.STALE, "RTS-PLAN-018");
        assertFalse(codes(loser).contains("RTS-PLAN-006"));
        assertEquals(2, calls.get(), "loser did not invoke planner");
        release.countDown();
        first.join(5000);
        assertFalse(first.isAlive());
        assertNull(thrown.get());
        Plan winner = firstResult.get();
        assertNotNull(winner);
        assertEquals(PlanStatus.READY, winner.status(), "diagnostics=" + winner.diagnostics());
        assertNotEquals(winner.id(), loser.id());
        assertNotEquals(preview.id(), winner.id());
        assertEquals(preview.id(), winner.previewOf());
        assertEquals(PlanStatus.STALE, loser.status());
        assertEquals(PlanStatus.STALE, engine.status(preview.id()));
        assertEquals(PlanStatus.READY, engine.status(winner.id()));
        assertEquals(PlanStatus.STALE, engine.status(loser.id()));
        assertEquals(3, engine.sessions().size());
        assertEquals(2, calls.get(), "one preview solve and one submit recompute only");
        assertEquals(1, engine.sessions().snapshot().stream()
                .filter(s -> s.plan() != null && s.plan().status() == PlanStatus.READY).count());
    }
}
