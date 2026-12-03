package com.gtnhrts.recipe;

import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compiled multi-stage production plan in topological execution order (leaf resources -> machines/stations -> final target),
 * along with its hierarchical {@link RecipeTreeNode} and flat Bill of Materials (BoM) for RTS GUI display.
 */
public final class ProductionPlan {
    public static final class PlannedStage {
        public final int stageIndex;
        public final RecipeStep recipe;
        /** Assigned world station, or null only for 2x2 hand-crafting. */
        public final WorldStation station;
        public final int batches;
        public final int expectedOutputCount;
        /** Concrete consumed inputs chosen for this stage (total across all batches). */
        public final Map<ItemKey, Integer> consumedInputs;
        /** Non-consumed tools/catalysts required in inventory for this stage. */
        public final List<ItemKey> requiredTools;
        /** Indices of earlier stages whose produced outputs or tools must finish before this stage starts (for parallel DAG scheduling). */
        public final Set<Integer> dependsOn;

        public PlannedStage(int stageIndex, RecipeStep recipe, WorldStation station, int batches,
                            int expectedOutputCount, Map<ItemKey, Integer> consumedInputs,
                            List<ItemKey> requiredTools) {
            this(stageIndex, recipe, station, batches, expectedOutputCount, consumedInputs, requiredTools, Collections.emptySet());
        }

        public PlannedStage(int stageIndex, RecipeStep recipe, WorldStation station, int batches,
                            int expectedOutputCount, Map<ItemKey, Integer> consumedInputs,
                            List<ItemKey> requiredTools, Set<Integer> dependsOn) {
            this.stageIndex = stageIndex;
            this.recipe = recipe;
            this.station = station;
            this.batches = batches;
            this.expectedOutputCount = expectedOutputCount;
            this.consumedInputs = Collections.unmodifiableMap(new LinkedHashMap<>(consumedInputs));
            this.requiredTools = Collections.unmodifiableList(new ArrayList<>(requiredTools));
            this.dependsOn = dependsOn == null || dependsOn.isEmpty()
                    ? Collections.emptySet()
                    : Collections.unmodifiableSet(new LinkedHashSet<>(dependsOn));
        }

        /**
         * Rough overclock-adjusted runtime estimate in ticks (used by the parallel dispatcher to decide
         * whether to load-and-leave asynchronously vs wait 1-2s inline).
         */
        public int estimatedDurationTicks() {
            int base = Math.max(1, recipe.durationTicks);
            int stationTier = station != null ? station.tier : recipe.minTier;
            int overclocks = Math.max(0, stationTier - Math.max(1, recipe.minTier));
            int divisor = 1 << Math.min(4, overclocks);
            int perBatch = Math.max(1, base / divisor);
            long total = (long) perBatch * Math.max(1, batches);
            return (int) Math.min(Integer.MAX_VALUE, total);
        }

        @Override
        public String toString() {
            String where = station != null ? station.displayName
                    : (recipe.kind == RecipeStep.Kind.CHISEL
                            ? com.gtnhrts.client.RtsI18n.machineName("chisel:chisel")
                            : com.gtnhrts.client.RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2"));
            return "#" + (stageIndex + 1) + " [" + where + "] "
                    + batches + "x -> " + expectedOutputCount + "x " + recipe.primaryOutput.displayName;
        }
    }

    public static final class MissingRequirement {
        public final ItemKey item;
        public final int missingCount;
        public final String reason;

        public MissingRequirement(ItemKey item, int missingCount, String reason) {
            this.item = item;
            this.missingCount = missingCount;
            this.reason = reason;
        }

        @Override
        public String toString() {
            return (missingCount > 0 ? missingCount + "x " : "") + item.displayName + " (" + reason + ")";
        }
    }

    public final ItemKey target;
    public final int targetCount;
    public final boolean success;
    public final List<PlannedStage> stages;
    public final Map<ItemKey, Integer> baseResourcesUsed;
    public final Map<ItemKey, Integer> initialStockSnapshot;
    public final List<MissingRequirement> missing;
    public final RecipeTreeNode rootTree;
    public final String summary;
    /** Stage index that finishes crafting bootstrap Universal Fluid Cells (-1 if none). */
    public final int fluidCellBootstrapStageIndex;
    /** Bottom-up DAG critical-path duration (ticks) from each stage to the final target. */
    private final int[] criticalPathTicks;

    private ProductionPlan(ItemKey target, int targetCount, boolean success,
                           List<PlannedStage> stages, Map<ItemKey, Integer> baseResourcesUsed,
                           Map<ItemKey, Integer> initialStockSnapshot,
                           List<MissingRequirement> missing, RecipeTreeNode rootTree, String summary,
                           int fluidCellBootstrapStageIndex) {
        this.target = target;
        this.targetCount = targetCount;
        this.success = success;
        this.stages = Collections.unmodifiableList(stages);
        this.baseResourcesUsed = Collections.unmodifiableMap(baseResourcesUsed);
        this.initialStockSnapshot = Collections.unmodifiableMap(initialStockSnapshot);
        this.missing = Collections.unmodifiableList(missing);
        this.rootTree = rootTree;
        this.summary = summary;
        this.fluidCellBootstrapStageIndex = fluidCellBootstrapStageIndex;
        this.criticalPathTicks = computeCriticalPaths(this.stages);
    }

    /** Returns the critical-path duration (own ticks + longest downstream chain) for {@code stageIdx}. */
    public int getCriticalPathTicks(int stageIdx) {
        if (stageIdx < 0 || stageIdx >= criticalPathTicks.length) return 0;
        return criticalPathTicks[stageIdx];
    }

    /** Returns the longest critical path across the entire plan in ticks. */
    public int getTotalCriticalPathTicks() {
        int max = 0;
        for (int cp : criticalPathTicks) {
            if (cp > max) max = cp;
        }
        return max;
    }

    private static int[] computeCriticalPaths(List<PlannedStage> stages) {
        int n = stages == null ? 0 : stages.size();
        int[] cp = new int[n];
        if (n == 0) return cp;
        // Stages are in topological order (deps < idx), so iterating backwards computes exact critical paths in O(V+E)!
        int[] maxChild = new int[n];
        for (int i = n - 1; i >= 0; i--) {
            PlannedStage s = stages.get(i);
            long total = (long) Math.max(1, s.estimatedDurationTicks()) + maxChild[i];
            cp[i] = (int) Math.min(Integer.MAX_VALUE, total);
            for (int dep : s.dependsOn) {
                if (dep >= 0 && dep < i && cp[i] > maxChild[dep]) {
                    maxChild[dep] = cp[i];
                }
            }
        }
        return cp;
    }

    public static ProductionPlan ok(ItemKey target, int targetCount, List<PlannedStage> stages,
                                    Map<ItemKey, Integer> baseResourcesUsed,
                                    Map<ItemKey, Integer> initialStockSnapshot,
                                    RecipeTreeNode rootTree) {
        return ok(target, targetCount, stages, baseResourcesUsed, initialStockSnapshot, rootTree, -1);
    }

    public static ProductionPlan ok(ItemKey target, int targetCount, List<PlannedStage> stages,
                                    Map<ItemKey, Integer> baseResourcesUsed,
                                    Map<ItemKey, Integer> initialStockSnapshot,
                                    RecipeTreeNode rootTree,
                                    int fluidCellBootstrapStageIndex) {
        return new ProductionPlan(target, targetCount, true, stages, baseResourcesUsed,
                initialStockSnapshot, Collections.emptyList(), rootTree,
                com.gtnhrts.client.RtsI18n.trf("gtnhrts.plan.ready",
                        "Plan ready: %d stage(s) to make %dx %s", stages.size(), targetCount, target.displayName),
                fluidCellBootstrapStageIndex);
    }

    public static ProductionPlan fail(ItemKey target, int targetCount,
                                      Map<ItemKey, Integer> initialStockSnapshot,
                                      List<MissingRequirement> missing, RecipeTreeNode diagnosticTree,
                                      String summary) {
        return new ProductionPlan(target, targetCount, false, Collections.emptyList(),
                Collections.emptyMap(), initialStockSnapshot, missing, diagnosticTree, summary, -1);
    }

    /**
     * Bug #107: Computes extra retry batches for a chanced-output stage that fell short due to RNG.
     * Scales by ~1.25x expected batches (+1) and caps each retry wave at 32 batches.
     */
    public static int computeChancedRetryBatches(int missingOutput, int outputPerBatch, int outputChance) {
        int safeMissing = Math.max(1, missingOutput);
        int safePerBatch = Math.max(1, outputPerBatch);
        int minBatches = (safeMissing + safePerBatch - 1) / safePerBatch;
        int effChance = Math.max(1000, Math.min(10000, outputChance));
        int scaled = (int) Math.ceil(minBatches * 10000.0 / effChance * 1.25) + 1;
        return Math.max(minBatches + 1, Math.min(32, scaled));
    }

    /**
     * Bug #107: Scales a stage's chosen consumed inputs (preserving selected OreDict alternatives)
     * from {@code stage.batches} to {@code extraBatches} for an in-place chanced-output retry wave.
     */
    public static Map<ItemKey, Integer> scaleStageInputsForBatches(PlannedStage stage, int extraBatches) {
        Map<ItemKey, Integer> scaled = new LinkedHashMap<>();
        if (stage == null || extraBatches <= 0 || stage.consumedInputs == null) return scaled;
        int origBatches = Math.max(1, stage.batches);
        for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            int qty = (int) Math.ceil(((double) e.getValue() * extraBatches) / origBatches);
            if (qty > 0) {
                scaled.put(e.getKey(), qty);
            }
        }
        return scaled;
    }
}
