package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.autocore.plan.cost.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class PlanDeterminismTest {
    static final ItemKey STONE = ItemKey.of("test:stone", 0, "");
    static final ItemKey IRON = ItemKey.of("test:iron", 0, "");
    static final ItemKey TIN = ItemKey.of("test:tin", 0, "");
    static final FluidKey WATER = FluidKey.of("test:water", "");
    static final RecipeId RECIPE_A = new RecipeId("test:recipe-a");
    static final RecipeId RECIPE_B = new RecipeId("test:b-recipe");
    static final Goal DEFAULT_GOAL = new Goal(STONE, 2);
    static final Observation OBS = new Observation(10L, 7L, "test-source", Confidence.CONFIRMED);
    static final PlanPolicy DEFAULT_POLICY = policy(List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS,
            CostTerm.MATERIAL, CostTerm.DURATION, CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID));

    static PlanPolicy policy(List<CostTerm> order) {
        return new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false, order, "v1");
    }
    static PlanPolicy policy(List<CostTerm> order, PlanMode mode, Map<ResourceKey, RecipeId> pins,
            boolean allowRecycle, boolean allowChanced, boolean allowUnverified) {
        return new PlanPolicy(mode, pins, allowRecycle, allowChanced, allowUnverified, order, "v1");
    }
    static Recipe recipe(String path, int duration) {
        Ingredient input = new Ingredient(List.of(STONE), List.of(), 1, IngredientUse.CONSUME, 10_000, 0, 0);
        OutputSpec output = new OutputSpec(STONE, null, 1, 10_000, OutputRole.PRIMARY);
        return new Recipe(new RecipeId("test:" + path), "test-source", RecipeKind.MACHINE, "test-group",
                List.of(input), List.of(output),
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false), null, duration, Set.of());
    }
    static RecipeCatalog catalog(String id, long revision, int duration) {
        return new RecipeCatalog(id, revision, List.of(recipe("recipe-a", duration)), List.of());
    }
    static PortTopology topology(String id, long revision) {
        return new PortTopology(id, revision, List.of(), Map.of(), List.of(), OBS);
    }
    static PlanRequest request(String requestId, long generation, long worldRevision, Goal goal,
            Map<ResourceKey, Integer> stock, Observation observation, RecipeCatalog catalog, PortTopology topology,
            PlanPolicy policy, PlanBudget budget) {
        return new PlanRequest(new PlanId(requestId), generation, worldRevision, goal, stock, observation, catalog,
                List.of(), topology, policy, budget);
    }
    static PlanRequest defaultRequest() {
        return request("req-1", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), OBS, catalog("catalog-1", 1L, 20),
                topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard());
    }
    static RouteCandidate candidate(RecipeId recipeId, int stageIndex, String stageId, int depth, boolean pinned,
            boolean recycle, int tinkersUses, Map<ResourceKey, Long> materialBase, long durationTicks, int machineTier,
            boolean feasible, String statusCode) {
        return new RouteCandidate(recipeId, stageIndex, stageId, depth, pinned, recycle, tinkersUses, materialBase,
                durationTicks, machineTier, feasible, statusCode);
    }
    static RouteCandidate candidate(String recipePath, int stageIndex, String stageId, long duration,
            Map<ResourceKey, Long> materialBase) {
        return candidate(new RecipeId(recipePath), stageIndex, stageId, 0, false, false, 0, materialBase,
                duration, 1, true, "");
    }
    static PlanStage stage(int index, String stageId, RecipeId recipeId, int batches,
            Map<ResourceKey, Integer> consumed) {
        return new PlanStage(index, stageId, recipeId, batches, consumed, Map.of(), Map.of(), List.of(), 0,
                Optional.empty(), Set.of(), Set.of());
    }
    static Plan makePlan(PlanId id, long generation, long worldRevision, Goal goal, PlanId previewOf,
            List<PlanStage> stages, List<PlanEdge> edges, Map<ResourceKey, Integer> baseUsed,
            List<PlanDiagnostic> diagnostics, long nodesVisited, long elapsedMillis,
            String inputHash, String policyHash) {
        String computed = PlanHashes.planHash(new Plan(id, generation, worldRevision, PlanStatus.READY, goal,
                inputHash, policyHash, "placeholder", previewOf, stages, edges, baseUsed, List.of(), diagnostics,
                nodesVisited, elapsedMillis));
        return new Plan(id, generation, worldRevision, PlanStatus.READY, goal, inputHash, policyHash, computed,
                previewOf, stages, edges, baseUsed, List.of(), diagnostics, nodesVisited, elapsedMillis);
    }
    static Plan samplePlan(PlanId id, PlanId previewOf, List<PlanStage> stages, List<PlanEdge> edges,
            Map<ResourceKey, Integer> baseUsed, List<PlanDiagnostic> diagnostics, long nodes, long elapsed) {
        PlanRequest request = defaultRequest();
        return makePlan(id, request.generation(), request.worldRevision(), request.goal(), previewOf, stages, edges,
                baseUsed, diagnostics, nodes, elapsed, PlanHashes.inputHash(request),
                PlanHashes.policyHash(request.policy(), request.budget()));
    }
    private static boolean isHash(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    @Test
    void inputHashCoversCanonicalInputContentsButNotRequestIdentityPolicyOrBudget() {
        PlanRequest base = defaultRequest();
        String hash = PlanHashes.inputHash(base);
        assertTrue(isHash(hash));
        assertEquals(hash, PlanHashes.inputHash(defaultRequest()));
        // requestId is not part of inputHash.
        PlanRequest otherId = request("req-other", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), OBS,
                catalog("catalog-1", 1L, 20), topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard());
        assertEquals(hash, PlanHashes.inputHash(otherId));
        // Policy and budget are covered by policyHash, not inputHash.
        PlanPolicy otherPolicy = policy(List.of(CostTerm.MATERIAL, CostTerm.RECIPE_ID));
        PlanBudget otherBudget = new PlanBudget(1, 2, 3L, 4, 5, 6);
        PlanRequest otherPolicyRequest = request("req-1", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), OBS,
                catalog("catalog-1", 1L, 20), topology("topology-1", 1L), otherPolicy, otherBudget);
        assertEquals(hash, PlanHashes.inputHash(otherPolicyRequest));
        // Every covered input component is sensitive.
        Map<ResourceKey, Integer> reversedStock = new LinkedHashMap<>();
        reversedStock.put(IRON, 4);
        reversedStock.put(STONE, 3);
        Map<ResourceKey, Integer> forwardStock = new LinkedHashMap<>();
        forwardStock.put(STONE, 3);
        forwardStock.put(IRON, 4);
        assertEquals(PlanHashes.inputHash(request("req-1", 1L, 7L, DEFAULT_GOAL, forwardStock, OBS,
                        catalog("catalog-1", 1L, 20), topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard())),
                PlanHashes.inputHash(request("req-1", 1L, 7L, DEFAULT_GOAL, reversedStock, OBS,
                        catalog("catalog-1", 1L, 20), topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard())),
                "confirmedStock map insertion order must not affect inputHash");
        List<PlanRequest> variants = List.of(
                request("req-1", 2L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), OBS, catalog("catalog-1", 1L, 20),
                        topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard()),
                request("req-1", 1L, 8L, DEFAULT_GOAL, Map.of(STONE, 3), OBS, catalog("catalog-1", 1L, 20),
                        topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard()),
                request("req-1", 1L, 7L, new Goal(STONE, 3), Map.of(STONE, 3), OBS, catalog("catalog-1", 1L, 20),
                        topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard()),
                request("req-1", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 4), OBS, catalog("catalog-1", 1L, 20),
                        topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard()),
                request("req-1", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), new Observation(11L, 7L, "test-source", Confidence.CONFIRMED),
                        catalog("catalog-1", 1L, 20), topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard()),
                request("req-1", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), new Observation(10L, 7L, "test-source", Confidence.OBSERVED),
                        catalog("catalog-1", 1L, 20), topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard()),
                request("req-1", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), OBS, catalog("catalog-2", 1L, 20),
                        topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard()),
                request("req-1", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), OBS, catalog("catalog-1", 2L, 20),
                        topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard()),
                request("req-1", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), OBS, catalog("catalog-1", 1L, 21),
                        topology("topology-1", 1L), DEFAULT_POLICY, PlanBudget.standard()),
                request("req-1", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), OBS, catalog("catalog-1", 1L, 20),
                        topology("topology-2", 1L), DEFAULT_POLICY, PlanBudget.standard()),
                request("req-1", 1L, 7L, DEFAULT_GOAL, Map.of(STONE, 3), OBS, catalog("catalog-1", 1L, 20),
                        topology("topology-1", 2L), DEFAULT_POLICY, PlanBudget.standard()));
        Set<String> hashes = new HashSet<>();
        hashes.add(hash);
        for (PlanRequest variant : variants) {
            String h = PlanHashes.inputHash(variant);
            assertTrue(isHash(h));
            assertNotEquals(hash, h);
            hashes.add(h);
        }
        assertEquals(variants.size() + 1, hashes.size());
    }

    @Test
    void policyHashCoversEveryPolicyAndBudgetFieldAndStaysHex64() {
        PlanPolicy policy = DEFAULT_POLICY;
        PlanBudget budget = PlanBudget.standard();
        String hash = PlanHashes.policyHash(policy, budget);
        assertTrue(isHash(hash));
        assertEquals(hash, PlanHashes.policyHash(DEFAULT_POLICY, PlanBudget.standard()));
        List<PlanPolicy> policies = List.of(
                policy(List.of(CostTerm.DURATION, CostTerm.RECIPE_ID)),
                policy(List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL, CostTerm.DURATION,
                        CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), PlanMode.MANUAL_TREE, Map.of(), false, true, false),
                policy(List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL, CostTerm.DURATION,
                        CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), PlanMode.AUTO, Map.of(STONE, RECIPE_A), false, true, false),
                policy(List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL, CostTerm.DURATION,
                        CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), PlanMode.AUTO, Map.of(), true, true, false),
                policy(List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL, CostTerm.DURATION,
                        CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), PlanMode.AUTO, Map.of(), false, false, false),
                policy(List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL, CostTerm.DURATION,
                        CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), PlanMode.AUTO, Map.of(), false, true, true));
        Set<String> hashes = new HashSet<>();
        hashes.add(hash);
        for (PlanPolicy variant : policies) {
            String h = PlanHashes.policyHash(variant, budget);
            assertTrue(isHash(h));
            assertNotEquals(hash, h);
            hashes.add(h);
        }
        List<PlanBudget> budgets = List.of(
                new PlanBudget(49, 120_000, 6_000L, 2_048, 300, 64),
                new PlanBudget(48, 120_001, 6_000L, 2_048, 300, 64),
                new PlanBudget(48, 120_000, 6_001L, 2_048, 300, 64),
                new PlanBudget(48, 120_000, 6_000L, 2_049, 300, 64),
                new PlanBudget(48, 120_000, 6_000L, 2_048, 301, 64),
                new PlanBudget(48, 120_000, 6_000L, 2_048, 300, 65));
        for (PlanBudget b : budgets) {
            String h = PlanHashes.policyHash(policy, b);
            assertTrue(isHash(h));
            assertNotEquals(hash, h);
            hashes.add(h);
        }
        assertEquals(1 + policies.size() + budgets.size(), hashes.size());
        // Map insertion order must not affect policy hash.
        Map<ResourceKey, RecipeId> pins1 = new LinkedHashMap<>();
        pins1.put(STONE, RECIPE_A);
        pins1.put(IRON, RECIPE_B);
        Map<ResourceKey, RecipeId> pins2 = new LinkedHashMap<>();
        pins2.put(IRON, RECIPE_B);
        pins2.put(STONE, RECIPE_A);
        assertEquals(PlanHashes.policyHash(policy(List.of(CostTerm.PIN, CostTerm.RECIPE_ID), PlanMode.AUTO, pins1,
                        false, true, false), budget),
                PlanHashes.policyHash(policy(List.of(CostTerm.PIN, CostTerm.RECIPE_ID), PlanMode.AUTO, pins2,
                        false, true, false), budget));
    }

    @Test
    void planHashCoversRouteContentButNeverIdsPreviewElapsedOrVisitedNodes() {
        List<PlanStage> stages = List.of(stage(0, "s0", RECIPE_A, 2, Map.of(STONE, 2)),
                stage(1, "s1", RECIPE_B, 1, Map.of(IRON, 1)));
        List<PlanEdge> edges = List.of(new PlanEdge(0, 1, IRON, 1, EdgeKind.MATERIAL));
        Map<ResourceKey, Integer> base = Map.of(STONE, 2, IRON, 1);
        Plan preview = samplePlan(new PlanId("plan-preview"), null, stages, edges, base, List.of(), 10, 5);
        Plan sameContent = samplePlan(new PlanId("plan-new"), preview.id(), stages, edges, base, List.of(), 99, 777);
        assertTrue(isHash(preview.planHash()));
        assertEquals(preview.planHash(), sameContent.planHash());
        PlanHashes.Diff sameDiff = PlanHashes.diff(preview, sameContent);
        assertFalse(sameDiff.changed());
        assertTrue(sameDiff.differences().isEmpty());
        // Swapping only id/previewOf/timing/node counts never changes plan hash or diff.
        Plan swappedMeta = makePlan(new PlanId("plan-z"), preview.generation(), preview.worldRevision(), preview.goal(),
                new PlanId("another-preview"), stages, edges, base, List.of(), 1, 2, preview.inputHash(), preview.policyHash());
        assertEquals(preview.planHash(), swappedMeta.planHash());
        assertFalse(PlanHashes.diff(preview, swappedMeta).changed());
        // Diagnostics are covered by planHash, but not by route/quantity diff.
        Plan diagnosticChanged = samplePlan(preview.id(), null, stages, edges, base,
                List.of(new PlanDiagnostic("RTS-PLAN-006", PlanSeverity.WARN, "test.diag", Map.of("x", 1), 0, "n")),
                preview.nodesVisited(), preview.elapsedMillis());
        assertNotEquals(preview.planHash(), diagnosticChanged.planHash());
        assertFalse(PlanHashes.diff(preview, diagnosticChanged).changed());
        // Hash content changes: generation, revision, goal, input/policy hash, stages, edges, base resources.
        Plan generationChanged = makePlan(preview.id(), preview.generation() + 1, preview.worldRevision(), preview.goal(),
                null, stages, edges, base, List.of(), 0, 0, preview.inputHash(), preview.policyHash());
        assertNotEquals(preview.planHash(), generationChanged.planHash());
        Plan revisionChanged = makePlan(preview.id(), preview.generation(), preview.worldRevision() + 1, preview.goal(),
                null, stages, edges, base, List.of(), 0, 0, preview.inputHash(), preview.policyHash());
        assertNotEquals(preview.planHash(), revisionChanged.planHash());
        Plan goalChanged = makePlan(preview.id(), preview.generation(), preview.worldRevision(), new Goal(STONE, 3),
                null, stages, edges, base, List.of(), 0, 0, preview.inputHash(), preview.policyHash());
        assertNotEquals(preview.planHash(), goalChanged.planHash());
        Plan inputChanged = makePlan(preview.id(), preview.generation(), preview.worldRevision(), preview.goal(),
                null, stages, edges, base, List.of(), 0, 0, "a".repeat(64), preview.policyHash());
        assertNotEquals(preview.planHash(), inputChanged.planHash());
        Plan policyChanged = makePlan(preview.id(), preview.generation(), preview.worldRevision(), preview.goal(),
                null, stages, edges, base, List.of(), 0, 0, preview.inputHash(), "b".repeat(64));
        assertNotEquals(preview.planHash(), policyChanged.planHash());
        Plan stagesChanged = samplePlan(preview.id(), null,
                List.of(stage(0, "s0", RECIPE_A, 3, Map.of(STONE, 3))), edges, base, List.of(), 0, 0);
        assertNotEquals(preview.planHash(), stagesChanged.planHash());
        Plan edgesChanged = samplePlan(preview.id(), null, stages, List.of(), base, List.of(), 0, 0);
        assertNotEquals(preview.planHash(), edgesChanged.planHash());
        Plan baseChanged = samplePlan(preview.id(), null, stages, edges, Map.of(STONE, 9), List.of(), 0, 0);
        assertNotEquals(preview.planHash(), baseChanged.planHash());
    }

    @Test
    void diffReportsOnlyValueSectionsForStagesEdgesQuantitiesAndGoal() {
        List<PlanStage> stages = List.of(stage(0, "s0", RECIPE_A, 2, Map.of(STONE, 2)));
        List<PlanEdge> edges = List.of(new PlanEdge(0, 0, STONE, 2, EdgeKind.MATERIAL));
        Map<ResourceKey, Integer> base = Map.of(STONE, 2);
        Plan basePlan = samplePlan(new PlanId("p1"), null, stages, edges, base, List.of(), 0, 0);
        Plan changedStage = samplePlan(basePlan.id(), null,
                List.of(stage(0, "s0", RECIPE_A, 3, Map.of(STONE, 3))), edges, base, List.of(), 0, 0);
        PlanHashes.Diff stageDiff = PlanHashes.diff(basePlan, changedStage);
        assertTrue(stageDiff.changed());
        assertEquals(List.of("stages"), stageDiff.differences());
        Plan changedEdge = samplePlan(basePlan.id(), null, stages, List.of(), base, List.of(), 0, 0);
        assertEquals(List.of("edges"), PlanHashes.diff(basePlan, changedEdge).differences());
        Plan changedBase = samplePlan(basePlan.id(), null, stages, edges, Map.of(STONE, 7), List.of(), 0, 0);
        assertEquals(List.of("baseResourcesUsed"), PlanHashes.diff(basePlan, changedBase).differences());
        Plan changedGoal = makePlan(basePlan.id(), basePlan.generation(), basePlan.worldRevision(), new Goal(STONE, 5),
                null, stages, edges, base, List.of(), 0, 0, basePlan.inputHash(), basePlan.policyHash());
        assertEquals(List.of("goal"), PlanHashes.diff(basePlan, changedGoal).differences());
        assertThrows(IllegalArgumentException.class, () -> PlanHashes.diff(null, basePlan));
    }

    @Test
    void stagesEdgesMapsAreCanonicallyOrderedWithoutMutatingShuffledInputs() {
        PlanStage a = stage(1, "s-a", RECIPE_A, 1, Map.of(IRON, 1, STONE, 2));
        PlanStage b = stage(0, "s-b", RECIPE_B, 1, Map.of());
        PlanStage c = stage(0, "s-c", RECIPE_A, 1, Map.of());
        List<PlanStage> shuffledStages = new ArrayList<>(List.of(b, c, a));
        List<PlanStage> ordered = DeterministicOrder.orderStages(shuffledStages);
        // Tie-break identity sorts by recipeId.canonical, then stage index, then stageId.
        assertEquals(List.of(b, c, a), ordered);
        assertEquals(List.of(b, c, a), shuffledStages);
        assertThrows(UnsupportedOperationException.class, () -> ordered.add(a));
        PlanEdge e1 = new PlanEdge(1, 2, STONE, 1, EdgeKind.MATERIAL);
        PlanEdge e2 = new PlanEdge(0, 1, IRON, 2, EdgeKind.MATERIAL);
        PlanEdge e3 = new PlanEdge(0, 1, STONE, 1, EdgeKind.TOOL);
        PlanEdge e4 = new PlanEdge(0, 1, STONE, 2, EdgeKind.MATERIAL);
        List<PlanEdge> shuffledEdges = List.of(e1, e2, e3, e4);
        List<PlanEdge> orderedEdges = DeterministicOrder.orderEdges(shuffledEdges);
        assertEquals(List.of(e4, e2, e3, e1), orderedEdges);
        assertThrows(UnsupportedOperationException.class, () -> orderedEdges.add(e1));
        LinkedHashMap<ResourceKey, Integer> reverse = new LinkedHashMap<>();
        reverse.put(IRON, 1);
        reverse.put(STONE, 2);
        Map<ResourceKey, Integer> canonical = DeterministicOrder.canonicalMap(reverse);
        List<ResourceKey> keys = new ArrayList<>(canonical.keySet());
        List<ResourceKey> sortedKeys = new ArrayList<>(List.of(STONE, IRON));
        sortedKeys.sort(Comparator.comparing(ResourceKey::canonical));
        assertEquals(sortedKeys, keys);
        assertThrows(UnsupportedOperationException.class, () -> canonical.put(STONE, 0));
        assertThrows(IllegalArgumentException.class, () -> DeterministicOrder.canonicalMap(Map.of(STONE, -1)));
    }
}
