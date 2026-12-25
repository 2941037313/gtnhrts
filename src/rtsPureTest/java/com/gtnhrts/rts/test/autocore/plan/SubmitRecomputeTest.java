package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanEdge;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.plan.budget.BudgetCodes;
import com.gtnhrts.rts.autocore.plan.budget.GenerationVerdict;
import com.gtnhrts.rts.autocore.plan.budget.PlanAttempt;
import com.gtnhrts.rts.autocore.plan.budget.SubmitRecomputer;
import com.gtnhrts.rts.autocore.plan.budget.SubmitVerdict;
import com.gtnhrts.rts.autocore.plan.cost.PlanHashes;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P062 submit recompute/value comparison tests (boundaries 8-10): 006 vs 018, never reuse. */
final class SubmitRecomputeTest {

    private static final Goal OLD_GOAL = new Goal(PlanFixtures.item("old_target"), 1);
    private static final Goal NEW_GOAL = new Goal(PlanFixtures.item("new_target"), 1);

    private static PlanRequest request(Goal goal) {
        return PlanFixtures.request(goal, PlanFixtures.stock(), List.of(), List.of());
    }

    private static PlanDiagnostic diagnostic(String code) {
        return new PlanDiagnostic(code, PlanSeverity.ERROR, "rts.plan.test." + code, Map.of(), -1, "");
    }

    private static PlanStage stage(String id, ResourceKey consumed, ResourceKey produced) {
        return new PlanStage(0, id, RecipeId.parse("test:" + id), 1, Map.of(consumed, 1), Map.of(produced, 1),
                Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
    }

    private static Plan build(String id, long generation, long worldRevision, PlanStatus status, Goal goal,
            List<PlanStage> stages, List<PlanEdge> edges, Map<ResourceKey, Integer> base, String inputHash,
            String policyHash, PlanId previewOf, List<PlanDiagnostic> diagnostics, long nodes, long elapsed) {
        Plan placeholder = new Plan(new PlanId(id), generation, worldRevision, status, goal, inputHash, policyHash,
                "placeholder", previewOf, stages, edges, base, List.of(), diagnostics, nodes, elapsed);
        String planHash = PlanHashes.planHash(placeholder);
        return new Plan(new PlanId(id), generation, worldRevision, status, goal, inputHash, policyHash, planHash,
                previewOf, stages, edges, base, List.of(), diagnostics, nodes, elapsed);
    }

    private static Plan plan(String id, PlanStatus status, Goal goal, List<PlanStage> stages, List<PlanEdge> edges,
            Map<ResourceKey, Integer> base, String inputHash, String policyHash, PlanId previewOf,
            List<PlanDiagnostic> diagnostics) {
        return build(id, 1L, 1L, status, goal, stages, edges, base, inputHash, policyHash, previewOf,
                diagnostics, 1L, 1L);
    }

    private static Plan preview(PlanRequest latest) {
        return plan("preview-1", PlanStatus.READY, OLD_GOAL, List.of(), List.of(), Map.of(),
                PlanHashes.inputHash(latest), PlanAttempt.policyHash(latest.policy(), latest.budget()), null, List.of());
    }

    private static Plan recomputed(PlanRequest latest, PlanStatus status, Goal goal, List<PlanStage> stages,
            List<PlanEdge> edges, Map<ResourceKey, Integer> base, List<PlanDiagnostic> diagnostics) {
        return plan("recomputed-2", status, goal, stages, edges, base, PlanHashes.inputHash(latest),
                PlanAttempt.policyHash(latest.policy(), latest.budget()), new PlanId("preview-1"), diagnostics);
    }

    @Test
    void previewCurrentRequiresGenerationWorldRevisionAndLivePolicyHash() {
        PlanRequest latest = request(OLD_GOAL);
        String hash = PlanAttempt.policyHash(latest.policy(), latest.budget());
        Plan preview = preview(latest);
        GenerationVerdict current = SubmitRecomputer.previewCurrent(preview, 1L, 1L, hash);
        assertTrue(current.current());
        assertEquals("", current.code());
        assertEquals("", current.reason());
        GenerationVerdict generation = SubmitRecomputer.previewCurrent(preview, 2L, 1L, hash);
        assertFalse(generation.current());
        assertEquals(BudgetCodes.PLAN_STALE, generation.code());
        assertEquals("generationMismatch", generation.reason());
        assertEquals("worldRevisionMismatch", SubmitRecomputer.previewCurrent(preview, 1L, 2L, hash).reason());
        assertEquals("policyHashMismatch", SubmitRecomputer.previewCurrent(preview, 1L, 1L, "sha256:other").reason());
        assertEquals("policyHashMismatch", SubmitRecomputer.previewCurrent(preview, 1L, 1L, null).reason());
        assertEquals("previewMissing", SubmitRecomputer.previewCurrent(null, 1L, 1L, hash).reason());
    }

    @Test
    void submitRejectsReusedPreviewIdBadPreviewOfStaleLatestAndWrongLiveHash() {
        PlanRequest latest = request(OLD_GOAL);
        String hash = PlanAttempt.policyHash(latest.policy(), latest.budget());
        Plan preview = preview(latest);
        Plan reused = plan("preview-1", PlanStatus.READY, OLD_GOAL, List.of(), List.of(), Map.of(),
                PlanHashes.inputHash(latest), hash,
                new PlanId("preview-1"), List.of());
        SubmitVerdict reusedVerdict = SubmitRecomputer.evaluate(preview, reused, latest, 1L, 1L, hash);
        assertFalse(reusedVerdict.executable());
        assertFalse(reusedVerdict.changedRouteOrQuantity());
        assertEquals(PlanStatus.STALE, reusedVerdict.status());
        assertEquals(BudgetCodes.PLAN_STALE, reusedVerdict.code());
        assertTrue(reusedVerdict.reasons().contains("recomputedIdNotNew"));

        Plan noPreviewOf = plan("recomputed-2", PlanStatus.READY, OLD_GOAL, List.of(), List.of(), Map.of(),
                PlanHashes.inputHash(latest), hash,
                null, List.of());
        assertTrue(SubmitRecomputer.evaluate(preview, noPreviewOf, latest, 1L, 1L, hash).reasons()
                .contains("previewOfMismatch"));
        Plan wrongPreviewOf = plan("recomputed-2", PlanStatus.READY, OLD_GOAL, List.of(), List.of(), Map.of(),
                PlanHashes.inputHash(latest), hash, new PlanId("other-preview"), List.of());
        assertTrue(SubmitRecomputer.evaluate(preview, wrongPreviewOf, latest, 1L, 1L, hash).reasons()
                .contains("previewOfMismatch"));

        Plan wrongGeneration = build("recomputed-2", 2L, 1L, PlanStatus.READY, OLD_GOAL, List.of(), List.of(),
                Map.of(), PlanHashes.inputHash(latest), hash, new PlanId("preview-1"), List.of(), 1L, 1L);
        SubmitVerdict gen = SubmitRecomputer.evaluate(preview, wrongGeneration, latest, 1L, 1L, hash);
        assertEquals(PlanStatus.STALE, gen.status());
        assertEquals(BudgetCodes.PLAN_STALE, gen.code());
        assertTrue(gen.reasons().contains("recomputedGenerationMismatch"));
        Plan wrongRevision = build("recomputed-2", 1L, 2L, PlanStatus.READY, OLD_GOAL, List.of(), List.of(),
                Map.of(), PlanHashes.inputHash(latest), hash, new PlanId("preview-1"), List.of(), 1L, 1L);
        assertTrue(SubmitRecomputer.evaluate(preview, wrongRevision, latest, 1L, 1L, hash).reasons()
                .contains("recomputedWorldRevisionMismatch"));

        Plan normal = recomputed(latest, PlanStatus.READY, OLD_GOAL, List.of(), List.of(), Map.of(), List.of());
        SubmitVerdict wrongLiveHash = SubmitRecomputer.evaluate(preview, normal, latest, 1L, 1L, "sha256:wrong");
        assertEquals(PlanStatus.STALE, wrongLiveHash.status());
        assertEquals(BudgetCodes.PLAN_STALE, wrongLiveHash.code());
        assertTrue(wrongLiveHash.reasons().contains("latestPolicyStale"));
        assertTrue(wrongLiveHash.reasons().contains("recomputedPolicyStale"));

        PlanRequest staleLatest = new PlanRequest(latest.requestId(), 2L, 1L, latest.goal(),
                latest.confirmedStock(), latest.observation(), latest.catalog(), latest.stations(),
                latest.topology(), latest.policy(), latest.budget());
        SubmitVerdict latestStale = SubmitRecomputer.evaluate(preview, normal, staleLatest, 1L, 1L, hash);
        assertEquals(PlanStatus.STALE, latestStale.status());
        assertTrue(latestStale.reasons().contains("latestGenerationStale"));
    }

    @Test
    void readyRecomputedWithChangedGoalOrStagesIsExecutableWith006AndUnchangedHasNoCode() {
        PlanRequest oldLatest = request(OLD_GOAL);
        String oldHash = PlanAttempt.policyHash(oldLatest.policy(), oldLatest.budget());
        Plan oldPreview = preview(oldLatest);
        Plan same = recomputed(oldLatest, PlanStatus.READY, OLD_GOAL, List.of(), List.of(), Map.of(), List.of());
        SubmitVerdict unchanged = SubmitRecomputer.evaluate(oldPreview, same, oldLatest, 1L, 1L, oldHash);
        assertTrue(unchanged.executable());
        assertFalse(unchanged.changedRouteOrQuantity());
        assertEquals(PlanStatus.READY, unchanged.status());
        assertEquals("", unchanged.code());
        assertTrue(unchanged.reasons().isEmpty());

        // Id/nodes/elapsed differences are excluded from P061 hashes and do not change route values.
        Plan sameValuesDifferentEvidence = build("recomputed-3", 1L, 1L, PlanStatus.READY, OLD_GOAL,
                List.of(), List.of(), Map.of(), PlanHashes.inputHash(oldLatest), oldHash,
                new PlanId("preview-1"), List.of(), 9999L, 9999L);
        SubmitVerdict evidenceOnly = SubmitRecomputer.evaluate(oldPreview, sameValuesDifferentEvidence, oldLatest,
                1L, 1L, oldHash);
        assertTrue(evidenceOnly.executable());
        assertFalse(evidenceOnly.changedRouteOrQuantity());
        assertEquals("", evidenceOnly.code());

        Plan newer = recomputed(oldLatest, PlanStatus.READY, NEW_GOAL,
                List.of(stage("new_stage", NEW_GOAL.key(), PlanFixtures.item("result"))),
                List.of(new PlanEdge(0, 0, NEW_GOAL.key(), 1, com.gtnhrts.rts.api.plan.EdgeKind.MATERIAL)),
                Map.of(NEW_GOAL.key(), 1), List.of());
        SubmitVerdict changed = SubmitRecomputer.evaluate(oldPreview, newer, oldLatest, 1L, 1L, oldHash);
        assertTrue(changed.executable());
        assertTrue(changed.changedRouteOrQuantity());
        assertEquals(PlanStatus.READY, changed.status());
        assertEquals(BudgetCodes.PLAN_RECOMPUTED_CHANGED, changed.code());
        assertTrue(changed.reasons().contains("goal"));
        assertTrue(changed.reasons().contains("stages"));
        assertTrue(changed.reasons().contains("edges"));
        assertTrue(changed.reasons().contains("baseResourcesUsed"));
        assertEquals(new PlanId("recomputed-2"), newer.id());
        assertEquals(new PlanId("preview-1"), newer.previewOf());
        assertEquals(1L, newer.generation());
        assertEquals(1L, newer.worldRevision());
    }

    @Test
    void nonReadyRecomputedIsStale018WithUnderlyingDiagnosticReasonsPreserved() {
        PlanRequest latest = request(OLD_GOAL);
        String hash = PlanAttempt.policyHash(latest.policy(), latest.budget());
        Plan preview = preview(latest);
        for (PlanStatus status : List.of(PlanStatus.NO_SOLUTION, PlanStatus.BUDGET_EXHAUSTED,
                PlanStatus.CANCELLED, PlanStatus.UNSUPPORTED, PlanStatus.STALE)) {
            String underlying = switch (status) {
                case BUDGET_EXHAUSTED -> BudgetCodes.PLAN_BUDGET_EXHAUSTED;
                case CANCELLED -> BudgetCodes.PLAN_CANCELLED;
                case UNSUPPORTED -> BudgetCodes.PLAN_INPUT_UNKNOWN;
                case STALE -> BudgetCodes.PLAN_STALE;
                default -> BudgetCodes.PLAN_UNSUPPORTED;
            };
            Plan recomputed = recomputed(latest, status, OLD_GOAL, List.of(), List.of(), Map.of(),
                    List.of(diagnostic(underlying)));
            SubmitVerdict verdict = SubmitRecomputer.evaluate(preview, recomputed, latest, 1L, 1L, hash);
            assertFalse(verdict.executable(), status.name());
            assertFalse(verdict.changedRouteOrQuantity(), status.name());
            assertEquals(PlanStatus.STALE, verdict.status(), status.name());
            assertEquals(BudgetCodes.PLAN_STALE, verdict.code(), status.name());
            assertTrue(verdict.reasons().contains("recomputedStatus:" + status.name()), status.name());
            assertTrue(verdict.reasons().contains(underlying), status.name() + " " + verdict.reasons());
        }
        // Even a READY result with changed values remains READY/006; no reservations are created here.
        Plan changedReady = recomputed(latest, PlanStatus.READY, OLD_GOAL,
                List.of(stage("s", OLD_GOAL.key(), PlanFixtures.item("x"))), List.of(), Map.of(), List.of());
        SubmitVerdict ready = SubmitRecomputer.evaluate(preview, changedReady, latest, 1L, 1L, hash);
        assertTrue(ready.executable());
        assertEquals(BudgetCodes.PLAN_RECOMPUTED_CHANGED, ready.code());
        assertEquals(1, changedReady.stages().size(), "SubmitRecomputer never mutates the recomputed plan");
    }

    @Test
    void verdictValueTypesRejectContradictionsAndExposeStableFields() {
        SubmitVerdict ready = SubmitVerdict.ready(true, List.of("stages"));
        assertTrue(ready.executable());
        assertTrue(ready.changedRouteOrQuantity());
        assertEquals(BudgetCodes.PLAN_RECOMPUTED_CHANGED, ready.code());
        assertEquals(PlanStatus.READY, ready.status());
        SubmitVerdict stale = SubmitVerdict.stale(List.of(BudgetCodes.PLAN_UNSUPPORTED));
        assertFalse(stale.executable());
        assertFalse(stale.changedRouteOrQuantity());
        assertEquals(PlanStatus.STALE, stale.status());
        assertEquals(BudgetCodes.PLAN_STALE, stale.code());
        assertThrows(IllegalArgumentException.class, () -> new SubmitVerdict(false, false, PlanStatus.READY, "", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new SubmitVerdict(true, false, PlanStatus.STALE,
                BudgetCodes.PLAN_STALE, List.of("x")));
        assertThrows(IllegalArgumentException.class, () -> new SubmitVerdict(true, true, PlanStatus.READY, "", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new SubmitVerdict(true, false, PlanStatus.READY,
                BudgetCodes.PLAN_STALE, List.of("x")));
        assertTrue(GenerationVerdict.live().current());
        assertFalse(GenerationVerdict.stale(BudgetCodes.PLAN_STALE, "x").current());
        assertThrows(IllegalArgumentException.class, () -> new GenerationVerdict(true, BudgetCodes.PLAN_STALE, "x"));
        assertThrows(IllegalArgumentException.class, () -> new GenerationVerdict(false, "", "x"));
        assertThrows(IllegalArgumentException.class, () -> SubmitRecomputer.evaluate(null,
                SubmitVerdictTestFixtures.readY(request(OLD_GOAL)), request(OLD_GOAL), 1L, 1L, "h"));
    }

    private static final class SubmitVerdictTestFixtures {
        static Plan readY(PlanRequest latest) {
            return recomputed(latest, PlanStatus.READY, OLD_GOAL, List.of(), List.of(), Map.of(), List.of());
        }

    }
}
