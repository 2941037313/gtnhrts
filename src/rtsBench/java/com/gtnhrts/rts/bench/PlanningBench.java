package com.gtnhrts.rts.bench;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.plan.CostTerm;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.PlanMode;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.budget.*;
import com.gtnhrts.rts.autocore.plan.cost.*;
import com.gtnhrts.rts.autocore.plan.probability.*;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** B1/B2/B3/B8 fixed synthetic planning, cost-ranking, budget and cancellation workloads. */
public final class PlanningBench {
    private PlanningBench() { }
    private static final ItemKey PLASTIC_A = ItemKey.of("bench:plastic-a", 0, "");
    private static final ItemKey PLASTIC_B = ItemKey.of("bench:plastic-b", 0, "");
    private static final ItemKey PLASTIC_C = ItemKey.of("bench:plastic-c", 0, "");
    private static final ItemKey COAL = ItemKey.of("bench:coal", 0, "");
    private static final FluidKey STEAM = FluidKey.of("bench:steam", "");
    private static final FluidKey PTFE = FluidKey.of("bench:ptfe", "");
    private static final ItemKey TAR = ItemKey.of("bench:tar", 0, "");
    private static final Clock ZERO_CLOCK = new Clock() {
        @Override public long epochMillis() { return 0L; }
        @Override public long monotonicNanos() { return 0L; }
    };

    private static Recipe ptfeRecipe() {
        Ingredient alternatives = new Ingredient(List.of(PLASTIC_A, PLASTIC_B, PLASTIC_C), List.of(), 1,
                IngredientUse.CONSUME, 10_000, 0, 0);
        Ingredient steam = new Ingredient(List.of(), List.of(STEAM), 2, IngredientUse.CONSUME, 5_000, 0, 0);
        Ingredient coal = new Ingredient(List.of(COAL), List.of(), 1, IngredientUse.CONSUME, 10_000, 0, 0);
        return new Recipe(new RecipeId("bench:ptfe-sheet"), "rts-bench", RecipeKind.MACHINE, "bench:chemical",
                List.of(alternatives, steam, coal),
                List.of(new OutputSpec(null, PTFE, 5, 10_000, OutputRole.PRIMARY),
                        new OutputSpec(TAR, null, 1, 2_500, OutputRole.EXTRA)),
                new RecipeConditions(0, 0, false, -1, List.of(), Set.of(), false, false), null, 20, Set.of());
    }
    private static ProbabilityInput ptfeInput() {
        Map<ResourceKey, Integer> stock = new LinkedHashMap<>();
        stock.put(PLASTIC_A, 400); stock.put(PLASTIC_B, 400); stock.put(PLASTIC_C, 400);
        stock.put(STEAM, 1_000); stock.put(COAL, 400);
        return new ProbabilityInput(0, ptfeRecipe(), 200, stock, Map.of(), Map.of(STEAM, 20), Map.of(),
                List.of(), Set.of(), FuelStock.empty(), true);
    }
    private static PlanPolicy policy() {
        return new PlanPolicy(PlanMode.AUTO, Map.of(), true, true, false,
                List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL, CostTerm.DURATION,
                        CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), "v1");
    }
    private static RouteCandidate candidate(String key, boolean pinned, boolean recycle, boolean feasible,
            long duration, int tier, long material) {
        return new RouteCandidate(new RecipeId("bench:" + key), 0, "stage-" + key, 0, pinned, recycle, recycle ? 2 : 0,
                material == 0L ? Map.of() : Map.of(PLASTIC_A, material), duration, tier, feasible,
                feasible ? "" : "RTS-PLAN-007");
    }

    public static BenchmarkResult b1(int warmup, int measure, String env) {
        ProbabilityInput input = ptfeInput();
        ProbabilityPlanPass pass = new ProbabilityPlanPass();
        Map<Integer, ResourceKey> selections = Map.of(0, PLASTIC_B);
        AtomicInteger checksum = new AtomicInteger();
        Runnable workload = () -> {
            ProbabilityPlan plan = pass.plan(input, selections);
            if (!plan.feasible() || plan.guaranteedOutputs().getOrDefault(PTFE, 0) != 1_000
                    || plan.consumed().getOrDefault(PLASTIC_B, 0) != 200
                    || plan.consumed().getOrDefault(STEAM, 0) != 202
                    || plan.chancedOutputs().getOrDefault(TAR, 0) != 200
                    || !plan.flags().contains(StageFlag.PROBABILISTIC)) {
                throw new AssertionError("B1 correctness failed: " + plan);
            }
            checksum.accumulateAndGet(plan.guaranteedOutputs().hashCode() ^ plan.diagnostics().size(), (a, b) -> a ^ b);
        };
        BenchmarkResult result = BenchmarkResult.measure(BenchmarkScenario.B1, warmup, measure,
                input.recipe().inputs().size(), 0L,
                "real ProbabilityPlanPass; 3-item anyOf selection=plastic-b, chance-bp steam, 200 batches, 1000mB PTFE; not actual GregTech recipe", workload, workload);
        if (checksum.get() == 0) throw new AssertionError("B1 checksum must not be zero");
        return result;
    }

    public static BenchmarkResult b2(int warmup, int measure, String env) {
        List<RouteCandidate> candidates = List.of(
                candidate("normal", false, false, true, 100L, 2, 10L),
                candidate("pinned-recycle", true, true, true, 40L, 3, 2L),
                candidate("infeasible", false, false, false, 1L, 0, 0L),
                candidate("recycle", false, true, true, 20L, 1, 1L),
                candidate("alternate", false, false, true, 100L, 2, 5L));
        PlanPolicy policy = policy();
        AtomicInteger checksum = new AtomicInteger();
        Runnable workload = () -> {
            RouteRanking ranking = RouteRanker.rank(candidates, policy);
            List<String> ids = ranking.ordered().stream().map(c -> c.recipeId().canonical()).toList();
            if (!ids.equals(List.of("bench:pinned-recycle", "bench:alternate", "bench:normal", "bench:recycle"))
                    || ranking.ordered().stream().anyMatch(c -> !c.feasible())) {
                throw new AssertionError("B2 cost ranking wrong: " + ids);
            }
            checksum.accumulateAndGet(ids.hashCode(), (a, b) -> a ^ b);
        };
        BenchmarkResult result = BenchmarkResult.measure(BenchmarkScenario.B2, warmup, measure, candidates.size(), 0L,
                "real P061 RouteRanker/CostModel; recycle+pin+infeasible fixed candidates; backtracks=0 (P057 solver instrumentation not available); no cycle search", workload, workload);
        if (checksum.get() == 0) throw new AssertionError("B2 checksum must not be zero");
        return result;
    }

    public static BenchmarkResult b3(int warmup, int measure, String env) {
        PlanBudget budget = new PlanBudget(8, 32, 5_000L, 100, 64, 16);
        AtomicInteger nodesOut = new AtomicInteger();
        Runnable workload = () -> {
            PlanBudgetGuard guard = PlanBudgetGuard.start(budget, ZERO_CLOCK, CancelToken.none());
            int i = 0;
            while (!guard.terminal() && i < 100) {
                guard.beginNode(i % 8, "n" + i);
                i++;
            }
            if (guard.outcome() != BudgetOutcome.NODES_EXHAUSTED || guard.snapshot().nodesVisited() != 32L
                    || guard.snapshot().stagesBuilt() != 0) {
                throw new AssertionError("B3 node-budget semantics wrong: " + guard.snapshot());
            }
            nodesOut.set((int) guard.snapshot().nodesVisited());
        };
        return BenchmarkResult.measure(BenchmarkScenario.B3, warmup, measure, 32L, 0L,
                "real P062 PlanBudgetGuard, maxNodes=32 with fixed zero clock; nodes exhausted with no shortage/partial stages; no solver attached", workload, workload);
    }

    public static BenchmarkResult b8(int warmup, int measure, String env) {
        PlanBudget budget = PlanBudget.standard();
        AtomicInteger lastNodes = new AtomicInteger();
        Runnable workload = () -> {
            AtomicInteger cancels = new AtomicInteger();
            CancelToken token = () -> cancels.incrementAndGet() >= 8;
            PlanBudgetGuard guard = PlanBudgetGuard.start(budget, ZERO_CLOCK, token);
            int i = 0;
            while (!guard.terminal() && i < 10_000) {
                guard.beginNode(i % 8, "long-" + i);
                i++;
            }
            BudgetSnapshot snapshot = guard.snapshot();
            if (guard.outcome() != BudgetOutcome.CANCELLED || snapshot.nodesVisited() > 8L || snapshot.stagesBuilt() != 0) {
                throw new AssertionError("B8 cancellation not cooperative/frozen: " + snapshot);
            }
            lastNodes.set((int) snapshot.nodesVisited());
        };
        return BenchmarkResult.measure(BenchmarkScenario.B8, warmup, measure, 8L, 0L,
                "real P062 PlanBudgetGuard cooperative cancel token threshold 8; no threads, residual stages or partial plan; cancellation response in token checks (not game ticks)", workload, workload);
    }
}
