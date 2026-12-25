package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.plan.budget.*;
import com.gtnhrts.rts.autocore.plan.cost.PlanHashes;
import com.gtnhrts.rts.core.runtime.*;
import com.gtnhrts.rts.test.testkit.FakeClock;
import java.util.*;
import org.junit.jupiter.api.Test;

/** P062-P061 hash alignment cross-checks after the P061 authority hotfix. */
final class P061HashAlignTest {
    private static final Goal GOAL = new Goal(PlanFixtures.item("align_target"), 1);
    private static final Goal OTHER_GOAL = new Goal(PlanFixtures.item("align_other"), 1);

    private static PlanRequest request() {
        return PlanFixtures.request(GOAL, PlanFixtures.stock(), List.of(), List.of());
    }
    private static boolean isHash(String text) { return text != null && text.matches("[0-9a-f]{64}"); }
    private static String policyHash(PlanRequest request) {
        return PlanHashes.policyHash(request.policy(), request.budget());
    }
    private static Plan build(PlanRequest request, String id, PlanStatus status, Goal goal, List<PlanStage> stages,
            List<PlanEdge> edges, Map<ResourceKey, Integer> base, List<PlanDiagnostic> diagnostics,
            PlanId previewOf, long nodes, long elapsed, String inputHash, String policyHash, String planHashOverride) {
        Plan placeholder = new Plan(new PlanId(id), request.generation(), request.worldRevision(), status, goal,
                inputHash, policyHash, "placeholder", previewOf, stages, edges, base, List.of(), diagnostics, nodes, elapsed);
        String planHash = planHashOverride == null ? PlanHashes.planHash(placeholder) : planHashOverride;
        return new Plan(new PlanId(id), request.generation(), request.worldRevision(), status, goal, inputHash,
                policyHash, planHash, previewOf, stages, edges, base, List.of(), diagnostics, nodes, elapsed);
    }
    private static Plan plan(PlanRequest request, String id, Goal goal, List<PlanStage> stages, List<PlanEdge> edges,
            Map<ResourceKey, Integer> base, List<PlanDiagnostic> diagnostics, PlanId previewOf, long nodes, long elapsed) {
        return build(request, id, PlanStatus.READY, goal, stages, edges, base, diagnostics, previewOf, nodes, elapsed,
                PlanHashes.inputHash(request), policyHash(request), null);
    }
    private static Plan preview(PlanRequest request) {
        return plan(request, "align-preview", GOAL, List.of(), List.of(), Map.of(), List.of(), null, 1L, 1L);
    }
    private static Plan recomputed(PlanRequest request, PlanStatus status, Goal goal, List<PlanStage> stages,
            List<PlanEdge> edges, Map<ResourceKey, Integer> base, List<PlanDiagnostic> diagnostics) {
        return build(request, "align-recomputed", status, goal, stages, edges, base, diagnostics,
                new PlanId("align-preview"), 1L, 1L, PlanHashes.inputHash(request), policyHash(request), null);
    }
    private static PlanDiagnostic diagnostic(String code) {
        return new PlanDiagnostic(code, PlanSeverity.WARN, "rts.plan.test." + code, Map.of("n", 1), 0, "align");
    }

    @Test
    void attemptPolicyAndInputHashesAreExactlyP061CanonicalAndEveryPolicyBudgetFieldChangesThem() {
        PlanRequest request = request();
        PlanPolicy policy = request.policy();
        PlanBudget budget = request.budget();
        String policyHash = PlanAttempt.policyHash(policy, budget);
        assertTrue(isHash(policyHash));
        assertFalse(policyHash.startsWith("sha256:"));
        assertEquals(PlanHashes.policyHash(policy, budget), policyHash);
        PlanAttempt attempt = PlanAttempt.start(request, budget, new FakeClock(0L), new CancelSource().token(),
                request.generation(), request.worldRevision());
        assertEquals(policyHash, attempt.policyHash());
        assertEquals(PlanHashes.inputHash(request), attempt.inputHash());
        assertTrue(isHash(attempt.inputHash()));
        assertTrue(attempt.checkLive(Generation.of(request.generation()), request.worldRevision(), policyHash).current());
        GenerationVerdict oldEncoding = attempt.checkLive(Generation.of(request.generation()), request.worldRevision(),
                "sha256:" + policyHash);
        assertFalse(oldEncoding.current());
        assertEquals(BudgetCodes.PLAN_STALE, oldEncoding.code());
        assertEquals("policyHashMismatch", oldEncoding.reason());
        PlanAttempt inputAttempt = PlanAttempt.start(request, budget, new FakeClock(0L), new CancelSource().token(),
                request.generation(), request.worldRevision());
        GenerationVerdict inputChanged = inputAttempt.checkLive(Generation.of(request.generation()),
                request.worldRevision(), "f".repeat(64), policyHash);
        assertFalse(inputChanged.current());
        assertEquals(BudgetCodes.PLAN_STALE, inputChanged.code());
        assertEquals("inputHashMismatch", inputChanged.reason());
        assertThrows(IllegalArgumentException.class, () -> inputAttempt.checkLive(
                Generation.of(request.generation()), request.worldRevision(), null, policyHash));
        assertThrows(IllegalArgumentException.class, () -> inputAttempt.checkLive(
                Generation.of(request.generation()), request.worldRevision(), PlanHashes.inputHash(request), null));
        List<PlanPolicy> policies = List.of(
                new PlanPolicy(PlanMode.MANUAL_TREE, policy.pins(), policy.allowRecycle(), policy.allowChancedTarget(),
                        policy.allowUnverifiedStation(), policy.costOrder(), policy.tieBreakVersion()),
                new PlanPolicy(policy.mode(), Map.of(GOAL.key(), new RecipeId("test:pin")), policy.allowRecycle(),
                        policy.allowChancedTarget(), policy.allowUnverifiedStation(), policy.costOrder(), policy.tieBreakVersion()),
                new PlanPolicy(policy.mode(), policy.pins(), !policy.allowRecycle(), policy.allowChancedTarget(),
                        policy.allowUnverifiedStation(), policy.costOrder(), policy.tieBreakVersion()),
                new PlanPolicy(policy.mode(), policy.pins(), policy.allowRecycle(), !policy.allowChancedTarget(),
                        policy.allowUnverifiedStation(), policy.costOrder(), policy.tieBreakVersion()),
                new PlanPolicy(policy.mode(), policy.pins(), policy.allowRecycle(), policy.allowChancedTarget(),
                        !policy.allowUnverifiedStation(), policy.costOrder(), policy.tieBreakVersion()),
                new PlanPolicy(policy.mode(), policy.pins(), policy.allowRecycle(), policy.allowChancedTarget(),
                        policy.allowUnverifiedStation(), List.of(CostTerm.MATERIAL, CostTerm.RECIPE_ID),
                        policy.tieBreakVersion()));
        for (PlanPolicy variant : policies) {
            String hash = PlanHashes.policyHash(variant, budget);
            assertEquals(hash, PlanAttempt.policyHash(variant, budget));
            assertNotEquals(policyHash, hash);
            assertTrue(isHash(hash));
        }
        List<PlanBudget> budgets = List.of(
                new PlanBudget(budget.maxDepth() + 1, budget.maxNodes(), budget.maxMillis(), budget.maxStages(),
                        budget.maxCandidatesPerNode(), budget.maxAlternativesPerIngredient()),
                new PlanBudget(budget.maxDepth(), budget.maxNodes() + 1, budget.maxMillis(), budget.maxStages(),
                        budget.maxCandidatesPerNode(), budget.maxAlternativesPerIngredient()),
                new PlanBudget(budget.maxDepth(), budget.maxNodes(), budget.maxMillis() + 1, budget.maxStages(),
                        budget.maxCandidatesPerNode(), budget.maxAlternativesPerIngredient()),
                new PlanBudget(budget.maxDepth(), budget.maxNodes(), budget.maxMillis(), budget.maxStages() + 1,
                        budget.maxCandidatesPerNode(), budget.maxAlternativesPerIngredient()),
                new PlanBudget(budget.maxDepth(), budget.maxNodes(), budget.maxMillis(), budget.maxStages(),
                        budget.maxCandidatesPerNode() + 1, budget.maxAlternativesPerIngredient()),
                new PlanBudget(budget.maxDepth(), budget.maxNodes(), budget.maxMillis(), budget.maxStages(),
                        budget.maxCandidatesPerNode(), budget.maxAlternativesPerIngredient() + 1));
        for (PlanBudget variant : budgets) {
            String hash = PlanHashes.policyHash(policy, variant);
            assertEquals(hash, PlanAttempt.policyHash(policy, variant));
            assertNotEquals(policyHash, hash);
            assertTrue(attempt.checkLive(Generation.of(request.generation()), request.worldRevision(), hash).current() == false);
        }
        assertEquals(policyHash, PlanAttempt.policyHash(policy, budget));
        assertThrows(IllegalArgumentException.class, () -> PlanAttempt.policyHash(null, budget));
        assertThrows(IllegalArgumentException.class, () -> PlanAttempt.policyHash(policy, null));
    }

    @Test
    void previewAndRecomputedMustCarryConsistentP061HashesAndSelfConsistentPlanHash() {
        PlanRequest request = request();
        Plan preview = preview(request);
        Plan same = recomputed(request, PlanStatus.READY, GOAL, List.of(), List.of(), Map.of(), List.of());
        SubmitVerdict ready = SubmitRecomputer.evaluate(preview, same, request, request.generation(),
                request.worldRevision(), policyHash(request));
        assertTrue(ready.executable());
        assertFalse(ready.changedRouteOrQuantity());
        assertEquals("", ready.code());
        assertTrue(PlanHashes.diff(preview, same).isEmpty());
        assertEquals(preview.planHash(), same.planHash());
        // P061 previewCurrent validates canonical live hash, inputHash shape and planHash integrity.
        assertTrue(SubmitRecomputer.previewCurrent(preview, request.generation(), request.worldRevision(),
                policyHash(request)).current());
        assertEquals("policyHashMismatch", SubmitRecomputer.previewCurrent(preview, request.generation(),
                request.worldRevision(), "sha256:" + policyHash(request)).reason());
        Plan tamperedPlanHash = build(request, "tampered-preview", PlanStatus.READY, GOAL, List.of(), List.of(), Map.of(),
                List.of(), null, 1L, 1L, PlanHashes.inputHash(request), policyHash(request), "0".repeat(64));
        assertEquals("planHashMismatch", SubmitRecomputer.previewCurrent(tamperedPlanHash, request.generation(),
                request.worldRevision(), policyHash(request)).reason());
        assertFalse(isHash(tamperedPlanHash.planHash()) && tamperedPlanHash.planHash().equals(PlanHashes.planHash(tamperedPlanHash)));
        Plan badInputPreview = build(request, "bad-input-preview", PlanStatus.READY, GOAL, List.of(), List.of(), Map.of(),
                List.of(), null, 1L, 1L, "not-a-P061-hash", policyHash(request), null);
        assertEquals("inputHashInvalid", SubmitRecomputer.previewCurrent(badInputPreview, request.generation(),
                request.worldRevision(), policyHash(request)).reason());

        // Bad preview hashes are stale 018 with explicit reasons.
        Plan badPreviewInput = build(request, "align-preview", PlanStatus.READY, GOAL, List.of(), List.of(), Map.of(),
                List.of(), null, 1L, 1L, "a".repeat(64), policyHash(request), null);
        assertEquals(PlanStatus.STALE, SubmitRecomputer.evaluate(badPreviewInput, same, request, request.generation(),
                request.worldRevision(), policyHash(request)).status());
        assertTrue(SubmitRecomputer.evaluate(badPreviewInput, same, request, request.generation(),
                request.worldRevision(), policyHash(request)).reasons().contains("previewInputHashMismatch"));
        Plan badPreviewPolicy = build(request, "align-preview", PlanStatus.READY, GOAL, List.of(), List.of(), Map.of(),
                List.of(), null, 1L, 1L, PlanHashes.inputHash(request), "b".repeat(64), null);
        assertTrue(SubmitRecomputer.evaluate(badPreviewPolicy, same, request, request.generation(),
                request.worldRevision(), policyHash(request)).reasons().contains("previewPolicyHashMismatch"));
        assertTrue(SubmitRecomputer.evaluate(tamperedPlanHash, same, request, request.generation(),
                request.worldRevision(), policyHash(request)).reasons().contains("previewPlanHashMismatch"));

        // Bad recomputed input/policy/plan hashes are stale 018 as well.
        Plan badRecomputedInput = build(request, "align-recomputed", PlanStatus.READY, GOAL, List.of(), List.of(), Map.of(),
                List.of(), new PlanId("align-preview"), 1L, 1L, "c".repeat(64), policyHash(request), null);
        SubmitVerdict badInputVerdict = SubmitRecomputer.evaluate(preview, badRecomputedInput, request,
                request.generation(), request.worldRevision(), policyHash(request));
        assertEquals(PlanStatus.STALE, badInputVerdict.status());
        assertEquals(BudgetCodes.PLAN_STALE, badInputVerdict.code());
        assertTrue(badInputVerdict.reasons().contains("recomputedInputHashMismatch"));
        Plan badRecomputedPolicy = build(request, "align-recomputed", PlanStatus.READY, GOAL, List.of(), List.of(), Map.of(),
                List.of(), new PlanId("align-preview"), 1L, 1L, PlanHashes.inputHash(request), "d".repeat(64), null);
        assertTrue(SubmitRecomputer.evaluate(preview, badRecomputedPolicy, request, request.generation(),
                request.worldRevision(), policyHash(request)).reasons().contains("recomputedPolicyStale"));
        Plan badRecomputedPlan = build(request, "align-recomputed", PlanStatus.READY, GOAL, List.of(), List.of(), Map.of(),
                List.of(), new PlanId("align-preview"), 1L, 1L, PlanHashes.inputHash(request), policyHash(request), "e".repeat(64));
        assertTrue(SubmitRecomputer.evaluate(preview, badRecomputedPlan, request, request.generation(),
                request.worldRevision(), policyHash(request)).reasons().contains("recomputedPlanHashMismatch"));
    }

    @Test
    void diffDrives006ForRouteQuantityChangesWhileDiagnosticsAndEvidenceOnlyStayReadyWithout006() {
        PlanRequest request = request();
        Plan preview = preview(request);
        // Only diagnostics differ: planHash is allowed to differ (P061 covers diagnostics), but diff ignores it.
        Plan diagnosticsOnly = recomputed(request, PlanStatus.READY, GOAL, List.of(), List.of(), Map.of(),
                List.of(diagnostic("RTS-PLAN-011")));
        assertNotEquals(preview.planHash(), diagnosticsOnly.planHash());
        SubmitVerdict diagnosticVerdict = SubmitRecomputer.evaluate(preview, diagnosticsOnly, request,
                request.generation(), request.worldRevision(), policyHash(request));
        assertTrue(diagnosticVerdict.executable());
        assertFalse(diagnosticVerdict.changedRouteOrQuantity());
        assertEquals("", diagnosticVerdict.code());
        assertTrue(diagnosticVerdict.reasons().isEmpty());
        // id/nodesVisited/elapsedMillis changes are excluded from P061 planHash and from diff.
        Plan metadataOnly = plan(request, "align-recomputed", GOAL, List.of(), List.of(), Map.of(), List.of(),
                new PlanId("align-preview"), 999L, 999L);
        assertEquals(preview.planHash(), metadataOnly.planHash());
        SubmitVerdict metadataVerdict = SubmitRecomputer.evaluate(preview, metadataOnly, request,
                request.generation(), request.worldRevision(), policyHash(request));
        assertTrue(metadataVerdict.executable());
        assertFalse(metadataVerdict.changedRouteOrQuantity());
        assertEquals("", metadataVerdict.code());
        // Stages/quantities changed -> P061 diff sections and READY/006.
        PlanStage changedStage = new PlanStage(0, "align-stage", new RecipeId("test:align"), 2,
                Map.of(GOAL.key(), 2), Map.of(), Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
        Plan stageChanged = recomputed(request, PlanStatus.READY, GOAL, List.of(changedStage), List.of(), Map.of(), List.of());
        SubmitVerdict stageVerdict = SubmitRecomputer.evaluate(preview, stageChanged, request, request.generation(),
                request.worldRevision(), policyHash(request));
        assertTrue(stageVerdict.executable());
        assertTrue(stageVerdict.changedRouteOrQuantity());
        assertEquals(PlanStatus.READY, stageVerdict.status());
        assertEquals(BudgetCodes.PLAN_RECOMPUTED_CHANGED, stageVerdict.code());
        assertEquals(PlanHashes.diff(preview, stageChanged).differences(), stageVerdict.reasons());
        assertEquals(List.of("stages"), stageVerdict.reasons());
        // Edges changed only.
        PlanEdge edge = new PlanEdge(0, 0, GOAL.key(), 1, EdgeKind.MATERIAL);
        Plan edgeChanged = recomputed(request, PlanStatus.READY, GOAL, List.of(), List.of(edge), Map.of(), List.of());
        SubmitVerdict edgeVerdict = SubmitRecomputer.evaluate(preview, edgeChanged, request, request.generation(),
                request.worldRevision(), policyHash(request));
        assertEquals(List.of("edges"), edgeVerdict.reasons());
        assertEquals(BudgetCodes.PLAN_RECOMPUTED_CHANGED, edgeVerdict.code());
        // Base quantities changed only.
        Plan baseChanged = recomputed(request, PlanStatus.READY, GOAL, List.of(), List.of(), Map.of(GOAL.key(), 3), List.of());
        SubmitVerdict baseVerdict = SubmitRecomputer.evaluate(preview, baseChanged, request, request.generation(),
                request.worldRevision(), policyHash(request));
        assertEquals(List.of("baseResourcesUsed"), baseVerdict.reasons());
        assertEquals(BudgetCodes.PLAN_RECOMPUTED_CHANGED, baseVerdict.code());
        // Goal changed only.
        Plan goalChanged = recomputed(request, PlanStatus.READY, OTHER_GOAL, List.of(), List.of(), Map.of(), List.of());
        SubmitVerdict goalVerdict = SubmitRecomputer.evaluate(preview, goalChanged, request, request.generation(),
                request.worldRevision(), policyHash(request));
        assertEquals(List.of("goal"), goalVerdict.reasons());
        assertEquals(BudgetCodes.PLAN_RECOMPUTED_CHANGED, goalVerdict.code());
        // Non-READY semantics remain stale 018/executable=false with underlying state reason.
        Plan notReady = recomputed(request, PlanStatus.CANCELLED, GOAL, List.of(), List.of(), Map.of(),
                List.of(diagnostic(BudgetCodes.PLAN_CANCELLED)));
        SubmitVerdict cancelled = SubmitRecomputer.evaluate(preview, notReady, request, request.generation(),
                request.worldRevision(), policyHash(request));
        assertFalse(cancelled.executable());
        assertEquals(PlanStatus.STALE, cancelled.status());
        assertEquals(BudgetCodes.PLAN_STALE, cancelled.code());
        assertTrue(cancelled.reasons().contains("recomputedStatus:CANCELLED"));
    }
}
