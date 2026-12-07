package com.gtnhrts.recipe;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Multi-stage production chain solver with NEI-RecipeTree-style hierarchical tree output,
 * first-class fluid synthesis chains, multiblock/EBF-heat/Cleanroom validation,
 * automatic GT tool crafting, per-item user recipe pinning, and bounded search guarantees.
 */
public final class ProductionPlanner {
    private static final int MAX_DEPTH = 32;
    private static final int MAX_SEARCH_NODES = 60000;
    private static final long MAX_SEARCH_TIME_MS = 4500L;
    private static final int MAX_CRAFT_ALTS_PER_INGREDIENT = 24;
    private static final int MAX_CANDIDATES_PER_NODE = 300;
    /** Chunk any multi-batch stage consuming > 16,000L of a single fluid so ~24 Universal Fluid Cells suffice for any scale. */
    private static final int MAX_FLUID_CHUNK_MB = 16000;
    /** Consolidate duplicate solid stages up to 4 full stacks (256 items) into one bulk machine run. */
    private static final int MAX_SOLID_CONSOLIDATED_ITEMS = 256;
    /**
     * Bug #8: Maximum inventory input slots a single crafting/water-fill/chisel stage may demand simultaneously
     * (player has 36 slots total; capping single-stage input footprint at 18 slots leaves generous room for
     * hotbar tools, backpacks, and outputs so 32 unstackable water buckets never lock up chest fetching!).
     */
    public static final int MAX_INVENTORY_SLOTS_PER_STAGE = 18;
    private static final int MAX_REUSABLE_CONTAINER_CHUNKS = 64;

    /**
     * Pure-Java headless-testable station distance &amp; parallel-peer sharding policy:
     * <ul>
     *   <li>{@link RecipeStep.Kind#CRAFTING_2X2} defaults to zero-walk {@code station == null} ({@code INV2X2})
     *       unless a Crafting Station sits within {@code <= 4} blocks of {@code origin}.</li>
     *   <li>{@link RecipeStep.Kind#CRAFTING_3X3} only prefers {@link WorldStation#isTinkersCraftingStation()}
     *       over a closer Vanilla Crafting Table within {@code <= 10} blocks distance difference.</li>
     *   <li>Parallel peer sharding skips peer stations {@code > 36} blocks from {@code primaryPos} unless
     *       {@code estimatedStageDurationTicks >= 1600L}.</li>
     * </ul>
     */
    public static final class StationSelectionPolicy {
        public static final double CRAFTING_2X2_MAX_STATION_DIST = 4.0D;
        public static final double TINKERS_3X3_MAX_EXTRA_DIST = 10.0D;
        public static final double PARALLEL_LOCAL_PEER_MAX_DIST = 36.0D;
        public static final long PARALLEL_DISTANT_MIN_DURATION_TICKS = 1600L;

        private StationSelectionPolicy() {}

        public static WorldStation selectCrafting2x2Station(List<WorldStation> stations, BlockPos3 origin) {
            if (origin == null || stations == null || stations.isEmpty()) {
                return null;
            }
            double maxDistSq = CRAFTING_2X2_MAX_STATION_DIST * CRAFTING_2X2_MAX_STATION_DIST;
            WorldStation best = null;
            double bestDistSq = Double.MAX_VALUE;
            for (WorldStation s : stations) {
                if (s == null || s.type != StationType.CRAFTING_STATION) continue;
                double dSq = s.pos.distSq(origin);
                if (dSq > maxDistSq) continue;
                if (best == null) {
                    best = s;
                    bestDistSq = dSq;
                } else {
                    boolean candTc = s.isTinkersCraftingStation();
                    boolean bestTc = best.isTinkersCraftingStation();
                    if (candTc != bestTc) {
                        if (candTc) {
                            best = s;
                            bestDistSq = dSq;
                        }
                    } else if (dSq < bestDistSq - 1e-6D) {
                        best = s;
                        bestDistSq = dSq;
                    }
                }
            }
            return best;
        }

        public static boolean isBetterCrafting3x3Station(WorldStation cand, WorldStation best, BlockPos3 origin) {
            boolean candTc = cand.isTinkersCraftingStation();
            boolean bestTc = best.isTinkersCraftingStation();
            if (origin != null) {
                double candDist = Math.sqrt(cand.pos.distSq(origin));
                double bestDist = Math.sqrt(best.pos.distSq(origin));
                if (candTc && !bestTc) {
                    return (candDist - bestDist) <= TINKERS_3X3_MAX_EXTRA_DIST;
                }
                if (!candTc && bestTc) {
                    return (bestDist - candDist) > TINKERS_3X3_MAX_EXTRA_DIST;
                }
                return candDist < bestDist - 1e-6D;
            }
            if (candTc && !bestTc) {
                return Math.sqrt(cand.pos.distSq(best.pos)) <= TINKERS_3X3_MAX_EXTRA_DIST;
            }
            return false;
        }

        public static boolean shouldIncludeParallelPeer(BlockPos3 primaryPos, BlockPos3 candidatePos,
                                                        long estimatedStageDurationTicks) {
            if (primaryPos == null || candidatePos == null) return false;
            if (estimatedStageDurationTicks >= PARALLEL_DISTANT_MIN_DURATION_TICKS) {
                return true;
            }
            return candidatePos.distSq(primaryPos) <= PARALLEL_LOCAL_PEER_MAX_DIST * PARALLEL_LOCAL_PEER_MAX_DIST;
        }
    }

    private ProductionPlanner() {}

    /** True if {@code key} is any GT or Railcraft Crowbar (Bug #9 cross-mod tool family). */
    public static boolean isCrowbarKey(ItemKey key) {
        if (key == null || key.registryId == null) return false;
        if ("gregtech:gt.metatool.01".equals(key.registryId) && key.meta == 20) return true;
        return key.registryId.startsWith("Railcraft:tool.crowbar");
    }

    /** True if {@code key} is a craftable GT MetaTool or Crowbar that should auto-pick the best owned material. */
    public static boolean isBestMaterialToolTarget(ItemKey key) {
        if (key == null || key.registryId == null) return false;
        return isCrowbarKey(key) || key.registryId.contains("gt.metatool.");
    }

    /** True if {@code recipeOut} satisfies {@code target} directly or via the unified Crowbar family (Bug #9). */
    static boolean matchesTargetOrToolFamily(ItemKey recipeOut, ItemKey target) {
        if (recipeOut == null || target == null) return false;
        if (recipeOut.matches(target)) return true;
        return isCrowbarKey(recipeOut) && isCrowbarKey(target);
    }

    /**
     * Estimates the real Minecraft stack size of an {@link ItemKey} (pure-Java headless safe!).
     * Filled fluid buckets & tools have maxStackSize=1; empty buckets/pearls=16; normal items=64.
     */
    public static int estimateMaxStackSize(ItemKey key) {
        if (key == null || key.isFluid() || key.isSmelteryFluid()) return 64;
        try {
            net.minecraft.item.ItemStack st = ItemKeyAdapter.toStack(key);
            if (st != null && st.getItem() != null) {
                return Math.max(1, st.getMaxStackSize());
            }
        } catch (Throwable ignored) {}
        String id = key.registryId != null ? key.registryId.toLowerCase(java.util.Locale.ROOT) : "";
        boolean isChiselTool = id.equals("chisel:chisel") || id.equals("chisel:diamondchisel")
                || id.equals("chisel:obsidianchisel") || id.equals("chisel:netherstarchisel")
                || id.endsWith(":chisel") || id.endsWith("_chisel");
        if (id.contains("water_bucket") || id.contains("lava_bucket") || id.contains("milk_bucket")
                || id.contains("claybucketwater") || id.contains("claybucketlava") || id.contains("claybucketmilk")
                || id.contains("bucketwater") || id.contains("bucketlava") || id.contains("bucketmilk")
                || id.contains("bucket_water") || id.contains("bucket_lava")
                || id.contains("gt.metatool") || id.contains("tool.crowbar")
                || id.contains("pickaxe") || id.contains("shovel") || id.contains("sword")
                || isChiselTool || id.contains("wrench")) {
            return 1;
        }
        if (id.equals("minecraft:bucket") || id.contains("claybucketfired") || id.contains("claybucketunfired")
                || id.contains("ender_pearl") || id.contains("snowball") || id.contains("minecraft:egg")) {
            return 16;
        }
        return 64;
    }

    /** Computes how many inventory slots a stage needs simultaneously for its consumed inputs + tools (Bug #8). */
    public static int estimateStageInputSlots(RecipeStep recipe, int batches) {
        if (recipe == null) return 0;
        int safeBatches = Math.max(1, batches);
        int slots = 0;
        for (IngredientSpec spec : recipe.inputs) {
            if (spec.isProgrammedCircuit || spec.alternatives.isEmpty()) continue;
            ItemKey rep = spec.alternatives.get(0);
            if (rep.isFluid() || rep.isSmelteryFluid()) continue;
            if (spec.nonConsumed) {
                slots += 1;
            } else {
                int maxStack = Math.max(1, estimateMaxStackSize(rep));
                int req = Math.max(1, spec.count * safeBatches);
                slots += Math.max(1, (req + maxStack - 1) / maxStack);
            }
        }
        int outputSlots = 0;
        if (!recipe.primaryOutput.isFluid() && !recipe.primaryOutput.isSmelteryFluid()) {
            int outMax = Math.max(1, estimateMaxStackSize(recipe.primaryOutput));
            if (outMax <= 1) {
                outputSlots = Math.max(1, recipe.primaryOutputCount * safeBatches);
            }
        }
        return Math.max(slots, outputSlots);
    }

    public static ProductionPlan plan(ItemKey target, int count,
                                      Map<ItemKey, Integer> initialStock,
                                      List<WorldStation> availableStations,
                                      IRecipeSource recipeSource) {
        return plan(target, count, true, initialStock, availableStations, recipeSource, Collections.emptyMap());
    }

    public static ProductionPlan plan(ItemKey target, int count, boolean produceAdditional,
                                      Map<ItemKey, Integer> initialStock,
                                      List<WorldStation> availableStations,
                                      IRecipeSource recipeSource) {
        return plan(target, count, produceAdditional, initialStock, availableStations, recipeSource, Collections.emptyMap());
    }

    public static ProductionPlan plan(ItemKey target, int count, boolean produceAdditional,
                                      Map<ItemKey, Integer> initialStock,
                                      List<WorldStation> availableStations,
                                      IRecipeSource recipeSource,
                                      Map<String, String> pinnedRecipes) {
        return plan(target, count, produceAdditional, initialStock, availableStations, recipeSource, pinnedRecipes, null);
    }

    public static ProductionPlan plan(ItemKey target, int count, boolean produceAdditional,
                                      Map<ItemKey, Integer> initialStock,
                                      List<WorldStation> availableStations,
                                      IRecipeSource recipeSource,
                                      Map<String, String> pinnedRecipes,
                                      ItemKey autoFluidCellKey) {
        return plan(target, count, produceAdditional, initialStock, availableStations, recipeSource,
                pinnedRecipes, autoFluidCellKey, resolveLivePlayerOriginOrNull());
    }

    public static ProductionPlan plan(ItemKey target, int count, boolean produceAdditional,
                                      Map<ItemKey, Integer> initialStock,
                                      List<WorldStation> availableStations,
                                      IRecipeSource recipeSource,
                                      Map<String, String> pinnedRecipes,
                                      ItemKey autoFluidCellKey,
                                      BlockPos3 origin) {
        Map<ItemKey, Integer> initialCopy = copyPositiveStock(initialStock);
        if (target == null || count <= 0) {
            ItemKey safeTarget = target != null ? target : ItemKey.of("unknown");
            return ProductionPlan.fail(safeTarget, count, initialCopy,
                    Collections.emptyList(),
                    RecipeTreeNode.missingLeaf(safeTarget, Math.max(1, count), 0, false,
                            RtsI18n.tr("gtnhrts.plan.invalid_target", "Invalid target")),
                    RtsI18n.tr("gtnhrts.plan.invalid_target_desc", "Invalid production target or count"));
        }

        ReachabilityMap reachability = recipeSource.computeReachability(initialCopy, availableStations);
        PlannerState state = new PlannerState(initialCopy, availableStations, recipeSource, pinnedRecipes, reachability, origin);
        int needed = count;
        if (!produceAdditional) {
            int have = state.countMatching(target);
            if (have >= count) {
                return ProductionPlan.ok(target, count, Collections.emptyList(), Collections.emptyMap(),
                        initialCopy, RecipeTreeNode.fromStock(target, count, false));
            }
            needed = count - have;
        }

        RecipeTreeNode solvedTree = state.produce(target, needed, 0, new HashSet<>());
        if (solvedTree != null) {
            // If the plan actually needs fluid collection/transfer (primary fluid output, fluid input, or >16kL byproduct),
            // and we have too few empty fluid cells on hand, auto-craft Universal Fluid Cells first!
            int prependedCellStages = 0;
            if (autoFluidCellKey != null && planRequiresFluidCells(state.stages)) {
                int existingEmptyCells = countEmptyCellsInStock(initialCopy, autoFluidCellKey);
                int maxStageCells = maxFluidOutputCells(state.stages);
                int targetCells = Math.max(64, Math.min(64, maxStageCells * 3));
                if (existingEmptyCells < targetCells) {
                    int[] attempts = {
                            targetCells - existingEmptyCells,
                            Math.max(0, 48 - existingEmptyCells),
                            Math.max(0, 36 - existingEmptyCells),
                            Math.max(0, 24 - existingEmptyCells),
                            Math.max(0, 16 - existingEmptyCells)
                    };
                    for (int wantCells : attempts) {
                        if (wantCells <= 0) break;
                        PlannerState.Snapshot snap = new PlannerState.Snapshot(state);
                        int beforeStages = state.stages.size();
                        RecipeTreeNode cellNode = state.produce(autoFluidCellKey, wantCells, 0, new HashSet<>());
                        if (cellNode != null && state.stages.size() > beforeStages) {
                            List<RawStage> cellStages = new ArrayList<>(state.stages.subList(beforeStages, state.stages.size()));
                            state.stages.subList(beforeStages, state.stages.size()).clear();
                            state.stages.addAll(0, cellStages);
                            prependedCellStages = cellStages.size();
                            break;
                        }
                        snap.restore(state);
                    }
                }
            }

            List<ProductionPlan.PlannedStage> rawPlanned = buildPlannedStagesWithDependencies(
                    state.stages, initialCopy, prependedCellStages);
            boolean[] keepUnmergedFlags = new boolean[state.stages.size()];
            for (int i = 0; i < state.stages.size(); i++) {
                keepUnmergedFlags[i] = state.stages.get(i).keepUnmerged;
            }
            int[] remappedUfcIdx = new int[]{prependedCellStages > 0 ? (prependedCellStages - 1) : -1};
            List<ProductionPlan.PlannedStage> stages = consolidateStages(
                    rawPlanned, prependedCellStages, keepUnmergedFlags, remappedUfcIdx);
            stages = splitSlowStagesAcrossParallelStations(stages, availableStations, remappedUfcIdx);
            return ProductionPlan.ok(target, count, stages, state.baseUsed, initialCopy, solvedTree, remappedUfcIdx[0]);
        }

        RecipeTreeNode diagTree = state.buildDiagnosticTree(target, needed, 0, new HashSet<>());
        List<ProductionPlan.MissingRequirement> leafMissing = collectLeafMissingRequirements(diagTree);
        List<ProductionPlan.MissingRequirement> missing;
        if (!leafMissing.isEmpty()) {
            missing = leafMissing;
        } else {
            if (state.deepestFailure != null && !state.bestMissing.contains(state.deepestFailure)) {
                state.bestMissing.add(0, state.deepestFailure);
            }
            missing = state.bestMissing.isEmpty()
                    ? Collections.singletonList(new ProductionPlan.MissingRequirement(target, needed,
                    RtsI18n.tr("gtnhrts.plan.no_recipe_or_station", "No satisfiable recipe or missing base resources/stations")))
                    : state.bestMissing;
        }
        StringBuilder sb = new StringBuilder(RtsI18n.trf("gtnhrts.plan.cannot_produce_final",
                "Cannot produce %dx %s — Final missing: ", count, target.displayName));
        for (int i = 0; i < Math.min(5, missing.size()); i++) {
            if (i > 0) sb.append(", ");
            ProductionPlan.MissingRequirement mr = missing.get(i);
            sb.append(formatConciseMissingItem(mr));
        }
        if (missing.size() > 5) {
            sb.append(" (+").append(missing.size() - 5).append(")");
        }
        return ProductionPlan.fail(target, count, initialCopy, missing, diagTree, sb.toString());
    }

    private static BlockPos3 resolveLivePlayerOriginOrNull() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            if (mc != null && mc.thePlayer != null) {
                return new BlockPos3(
                        (int) Math.floor(mc.thePlayer.posX),
                        (int) Math.floor(mc.thePlayer.posY + 0.52D),
                        (int) Math.floor(mc.thePlayer.posZ));
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean planRequiresFluidCells(List<RawStage> stages) {
        long totalByproductFluidMb = 0L;
        for (RawStage s : stages) {
            if (s.recipe.primaryOutput.isFluid() || s.recipe.hasFluidInputs()) {
                return true;
            }
            for (RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                if (ex.item.isFluid() && ex.count > 0) {
                    totalByproductFluidMb += (long) ex.count * Math.max(1, s.batches);
                }
            }
        }
        return totalByproductFluidMb > 16000L;
    }

    /**
     * Computes exact producer-consumer stage dependencies ({@code dependsOn}) via FIFO lot accounting
     * so {@link com.gtnhrts.execution.ProductionJob} can safely run all independent machines in parallel!
     */
    private static List<ProductionPlan.PlannedStage> buildPlannedStagesWithDependencies(
            List<RawStage> rawStages, Map<ItemKey, Integer> initialStock, int prependedCellStages) {
        Map<ItemKey, List<int[]>> lots = new LinkedHashMap<>();
        Map<ItemKey, Integer> toolProducer = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
            if (e.getValue() > 0) {
                List<int[]> list = new ArrayList<>();
                list.add(new int[]{-1, e.getValue()});
                lots.put(e.getKey(), list);
                toolProducer.put(e.getKey(), -1);
            }
        }

        int ufcFinalStageIdx = prependedCellStages > 0 ? (prependedCellStages - 1) : -1;
        List<ProductionPlan.PlannedStage> stages = new ArrayList<>(rawStages.size());

        for (int i = 0; i < rawStages.size(); i++) {
            RawStage r = rawStages.get(i);
            Set<Integer> deps = new java.util.LinkedHashSet<>();

            // 1. Non-consumed tool/catalyst dependencies
            for (ItemKey tool : r.requiredTools) {
                Integer prod = findToolProducer(toolProducer, tool);
                if (prod != null && prod >= 0 && prod < i) {
                    deps.add(prod);
                }
            }

            // 1b. Explicit producer dependencies (e.g. dedicated exact <=1000L small fluid batch split for Fluid Solidifier)
            for (int explicitProd : r.explicitDeps) {
                if (explicitProd >= 0 && explicitProd < i) {
                    deps.add(explicitProd);
                }
            }

            // 2. Consumed item & fluid dependencies using exact plannerReservedInputs (FIFO, prioritizing explicitDeps lots first!)
            Map<ItemKey, Integer> reservationMap = (r.plannerReservedInputs != null && !r.plannerReservedInputs.isEmpty())
                    ? r.plannerReservedInputs : r.consumedInputs;
            for (Map.Entry<ItemKey, Integer> req : reservationMap.entrySet()) {
                int need = req.getValue();
                if (need <= 0) continue;
                ItemKey key = req.getKey();
                // Deduct from explicit dedicated-batch producers first so bulk initial stock stays untouched
                if (!r.explicitDeps.isEmpty()) {
                    for (Map.Entry<ItemKey, List<int[]>> lotEntry : lots.entrySet()) {
                        if (need <= 0) break;
                        if (!lotEntry.getKey().matches(key) && !key.matches(lotEntry.getKey())) continue;
                        for (int[] lot : lotEntry.getValue()) {
                            if (need <= 0) break;
                            if (lot[1] <= 0 || !r.explicitDeps.contains(lot[0])) continue;
                            int take = Math.min(lot[1], need);
                            lot[1] -= take;
                            need -= take;
                            if (lot[0] >= 0 && lot[0] < i) {
                                deps.add(lot[0]);
                            }
                        }
                    }
                }
                for (Map.Entry<ItemKey, List<int[]>> lotEntry : lots.entrySet()) {
                    if (need <= 0) break;
                    if (!lotEntry.getKey().matches(key) && !key.matches(lotEntry.getKey())) continue;
                    for (int[] lot : lotEntry.getValue()) {
                        if (need <= 0) break;
                        if (lot[1] <= 0) continue;
                        int take = Math.min(lot[1], need);
                        lot[1] -= take;
                        need -= take;
                        if (lot[0] >= 0 && lot[0] < i) {
                            deps.add(lot[0]);
                        }
                    }
                }
            }

            // 3. Do NOT block fluid-producing stages from STARTING on Universal Fluid Cells —
            //    machines can immediately begin processing into their internal output tanks in parallel
            //    while Universal Fluid Cells are being crafted; collection waits until UFCs finish!

            // 4. Register this stage's primary & extra outputs as available lots for downstream stages
            lots.computeIfAbsent(r.recipe.primaryOutput, k -> new ArrayList<>())
                    .add(new int[]{i, Math.max(1, r.expectedOutputCount)});
            toolProducer.putIfAbsent(r.recipe.primaryOutput, i);
            for (RecipeStep.ItemAmount extra : r.recipe.extraOutputs) {
                if (extra.count > 0) {
                    int extraTotal = extra.count * Math.max(1, r.batches);
                    lots.computeIfAbsent(extra.item, k -> new ArrayList<>()).add(new int[]{i, extraTotal});
                    toolProducer.putIfAbsent(extra.item, i);
                }
            }

            stages.add(new ProductionPlan.PlannedStage(
                    i, r.recipe, r.station, r.batches, r.expectedOutputCount,
                    r.consumedInputs, r.requiredTools, deps));
        }
        return stages;
    }

    private static final class MutableMergedStage {
        final int origId;
        final RecipeStep recipe;
        final WorldStation station;
        final boolean keepUnmerged;
        int batches;
        int expectedOutputCount;
        final Map<ItemKey, Integer> consumedInputs;
        final List<ItemKey> requiredTools;
        final Set<Integer> deps;
        boolean removed;

        MutableMergedStage(ProductionPlan.PlannedStage s, boolean keepUnmerged) {
            this.origId = s.stageIndex;
            this.recipe = s.recipe;
            this.station = s.station;
            this.keepUnmerged = keepUnmerged;
            this.batches = s.batches;
            this.expectedOutputCount = s.expectedOutputCount;
            this.consumedInputs = new LinkedHashMap<>(s.consumedInputs);
            this.requiredTools = new ArrayList<>(s.requiredTools);
            this.deps = new java.util.LinkedHashSet<>(s.dependsOn);
        }

        String mergeKey() {
            String stKey = station != null ? station.pos.toString() : "INV2X2";
            return recipe.recipeId + "@" + stKey;
        }
    }

    /**
     * Exact DAG-preserving stage consolidation (material demand aggregation):
     * merges identical (recipe, station) stages across independent branches into a single bulk run
     * (e.g., 8 fragmented Tin Plate stages -> 1x bulk 132x Tin Plate; multiple Electrum Ingot stages -> 1x bulk 56x)
     * while guaranteeing acyclicity, exact producer-consumer dependencies, exact <=1000L small-fluid-batch isolation,
     * and fluid-cell capacity limits.
     */
    private static List<ProductionPlan.PlannedStage> consolidateStages(List<ProductionPlan.PlannedStage> initialStages,
                                                                       int protectedBootstrapCount,
                                                                       boolean[] keepUnmergedFlags,
                                                                       int[] remappedUfcIdxOut) {
        if (initialStages.size() <= 1) return initialStages;

        int n = initialStages.size();
        MutableMergedStage[] nodes = new MutableMergedStage[n];
        for (int i = 0; i < n; i++) {
            boolean keep = keepUnmergedFlags != null && i < keepUnmergedFlags.length && keepUnmergedFlags[i];
            nodes[i] = new MutableMergedStage(initialStages.get(i), keep);
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            outer:
            for (int i = 0; i < n; i++) {
                MutableMergedStage a = nodes[i];
                if (a.removed || a.keepUnmerged) continue;
                // Keep fast-track Universal Fluid Cell bootstrap stages tiny so UFCs complete immediately!
                if (a.origId < protectedBootstrapCount) continue;
                String keyA = a.mergeKey();
                for (int j = i + 1; j < n; j++) {
                    MutableMergedStage b = nodes[j];
                    if (b.removed || b.keepUnmerged) continue;
                    if (b.origId < protectedBootstrapCount) continue;
                    if (!keyA.equals(b.mergeKey())) continue;
                    if (!withinConsolidatedCapacity(a, b)) continue;
                    // Merging incomparable DAG nodes (no path a->b and no path b->a) is mathematically guaranteed acyclic!
                    if (dependsTransitively(nodes, b.origId, a.origId) || dependsTransitively(nodes, a.origId, b.origId)) {
                        continue;
                    }
                    // Absorb b into a
                    a.batches += b.batches;
                    a.expectedOutputCount += b.expectedOutputCount;
                    for (Map.Entry<ItemKey, Integer> e : b.consumedInputs.entrySet()) {
                        a.consumedInputs.merge(e.getKey(), e.getValue(), Integer::sum);
                    }
                    for (ItemKey t : b.requiredTools) {
                        if (!a.requiredTools.contains(t)) a.requiredTools.add(t);
                    }
                    a.deps.addAll(b.deps);
                    a.deps.remove(a.origId);
                    a.deps.remove(b.origId);
                    b.removed = true;
                    // Redirect all downstream references from b -> a
                    for (int k = 0; k < n; k++) {
                        if (!nodes[k].removed && nodes[k].deps.remove(b.origId)) {
                            if (k != a.origId) {
                                nodes[k].deps.add(a.origId);
                            }
                        }
                    }
                    changed = true;
                    break outer;
                }
            }
        }

        // Kahn's topological sort over surviving consolidated nodes (preserving original priority order)
        Map<Integer, Integer> inDegree = new LinkedHashMap<>();
        Map<Integer, List<Integer>> children = new LinkedHashMap<>();
        for (MutableMergedStage m : nodes) {
            if (m.removed) continue;
            inDegree.put(m.origId, m.deps.size());
            children.putIfAbsent(m.origId, new ArrayList<>());
        }
        for (MutableMergedStage m : nodes) {
            if (m.removed) continue;
            for (int dep : m.deps) {
                children.computeIfAbsent(dep, k -> new ArrayList<>()).add(m.origId);
            }
        }

        // Compute bottom-up critical-path durations across surviving DAG nodes so slow chains
        // (e.g., Electrolyzer Oxygen, EBF smelting, Chemical Reactor) are ordered FIRST in topological execution!
        Map<Integer, Long> cpTicks = new LinkedHashMap<>();
        List<Integer> survivingIds = new ArrayList<>(inDegree.keySet());
        // Topological order via Kahn first, then reverse pass to compute exact critical-path length
        Map<Integer, Integer> tmpInDeg = new LinkedHashMap<>(inDegree);
        java.util.ArrayDeque<Integer> q = new java.util.ArrayDeque<>();
        for (Map.Entry<Integer, Integer> e : tmpInDeg.entrySet()) {
            if (e.getValue() == 0) q.add(e.getKey());
        }
        List<Integer> topoIds = new ArrayList<>(survivingIds.size());
        while (!q.isEmpty()) {
            int cur = q.poll();
            topoIds.add(cur);
            for (int child : children.getOrDefault(cur, Collections.emptyList())) {
                int nd = tmpInDeg.get(child) - 1;
                tmpInDeg.put(child, nd);
                if (nd == 0) q.add(child);
            }
        }
        for (int idx = topoIds.size() - 1; idx >= 0; idx--) {
            int id = topoIds.get(idx);
            MutableMergedStage m = nodes[id];
            long own = estimateMergedDurationTicks(m);
            long maxChild = 0L;
            for (int child : children.getOrDefault(id, Collections.emptyList())) {
                long c = cpTicks.getOrDefault(child, 0L);
                if (c > maxChild) maxChild = c;
            }
            cpTicks.put(id, own + maxChild);
        }

        // Priority Kahn topological sort:
        // 1. UFC bootstrap stages FIRST (origId < protectedBootstrapCount)
        // 2. Longest critical-path stages NEXT (so slow Electrolyzer Oxygen / EBF kick off at t=0!)
        // 3. Original stage order as deterministic tie-breaker
        java.util.PriorityQueue<Integer> ready = new java.util.PriorityQueue<>((aId, bId) -> {
            boolean aBoot = aId < protectedBootstrapCount;
            boolean bBoot = bId < protectedBootstrapCount;
            if (aBoot != bBoot) return aBoot ? -1 : 1;
            long cpA = cpTicks.getOrDefault(aId, 0L);
            long cpB = cpTicks.getOrDefault(bId, 0L);
            int cmp = Long.compare(cpB, cpA);
            return cmp != 0 ? cmp : Integer.compare(aId, bId);
        });
        for (Map.Entry<Integer, Integer> e : inDegree.entrySet()) {
            if (e.getValue() == 0) ready.add(e.getKey());
        }

        List<MutableMergedStage> ordered = new ArrayList<>(inDegree.size());
        while (!ready.isEmpty()) {
            int id = ready.poll();
            ordered.add(nodes[id]);
            for (int child : children.getOrDefault(id, Collections.emptyList())) {
                int nextDeg = inDegree.get(child) - 1;
                inDegree.put(child, nextDeg);
                if (nextDeg == 0) ready.add(child);
            }
        }
        if (ordered.size() != inDegree.size()) {
            // Safety fallback: should never happen due to acyclicity proof
            return initialStages;
        }

        Map<Integer, Integer> newIndexMap = new LinkedHashMap<>();
        for (int idx = 0; idx < ordered.size(); idx++) {
            newIndexMap.put(ordered.get(idx).origId, idx);
        }
        if (remappedUfcIdxOut != null && remappedUfcIdxOut.length > 0 && remappedUfcIdxOut[0] >= 0) {
            Integer mapped = newIndexMap.get(remappedUfcIdxOut[0]);
            remappedUfcIdxOut[0] = mapped != null ? mapped : -1;
        }

        List<ProductionPlan.PlannedStage> result = new ArrayList<>(ordered.size());
        for (int idx = 0; idx < ordered.size(); idx++) {
            MutableMergedStage m = ordered.get(idx);
            Set<Integer> remappedDeps = new java.util.LinkedHashSet<>();
            for (int dep : m.deps) {
                Integer mapped = newIndexMap.get(dep);
                if (mapped != null && mapped < idx) {
                    remappedDeps.add(mapped);
                }
            }
            result.add(new ProductionPlan.PlannedStage(
                    idx, m.recipe, m.station, m.batches, m.expectedOutputCount,
                    m.consumedInputs, m.requiredTools, remappedDeps));
        }
        return result;
    }

    /**
     * Shards large slow machine/furnace stages across identical peer stations (same type, tier, recipe map, cleanroom/heat)
     * so {@link com.gtnhrts.execution.ProductionJob} runs all N furnaces/machines in parallel at N× throughput.
     */
    private static List<ProductionPlan.PlannedStage> splitSlowStagesAcrossParallelStations(
            List<ProductionPlan.PlannedStage> stages,
            List<WorldStation> availableStations,
            int[] remappedUfcIdxOut) {
        if (stages == null || stages.isEmpty() || availableStations == null || availableStations.size() < 2) {
            return stages;
        }
        List<ProductionPlan.PlannedStage> out = new ArrayList<>(stages.size());
        Map<Integer, List<Integer>> oldToNew = new LinkedHashMap<>();

        for (ProductionPlan.PlannedStage st : stages) {
            Set<Integer> mappedDeps = new java.util.LinkedHashSet<>();
            for (int dep : st.dependsOn) {
                List<Integer> subs = oldToNew.get(dep);
                if (subs != null) mappedDeps.addAll(subs);
            }

            List<WorldStation> peers = findParallelPeerStations(st, availableStations);
            int k = Math.min(peers.size(), st.batches);
            boolean fluidPrimary = st.recipe.primaryOutput.isFluid();
            boolean evenlyOut = st.batches > 0 && (st.expectedOutputCount % st.batches == 0);
            if (fluidPrimary && evenlyOut && k >= 2) {
                int outPerBatchCheck = st.expectedOutputCount / st.batches;
                int maxFluidShards = Math.min(k, st.expectedOutputCount / 1000);
                while (maxFluidShards >= 2 && (st.batches / maxFluidShards) * outPerBatchCheck < 1000) {
                    maxFluidShards--;
                }
                k = maxFluidShards;
            }
            boolean canSplit = k >= 2
                    && st.station != null
                    && st.batches >= 2
                    && (!fluidPrimary || st.expectedOutputCount >= 2000)
                    && !hasAnyFluidConsumed(st.consumedInputs)
                    && estimateStageDurationTicks(st) >= 400L
                    && isEvenlyDivisibleByBatches(st.consumedInputs, st.batches)
                    && evenlyOut;

            if (!canSplit) {
                int newIdx = out.size();
                out.add(new ProductionPlan.PlannedStage(
                        newIdx, st.recipe, st.station, st.batches, st.expectedOutputCount,
                        st.consumedInputs, st.requiredTools, mappedDeps));
                oldToNew.put(st.stageIndex, Collections.singletonList(newIdx));
                continue;
            }

            int outPerBatch = st.expectedOutputCount / st.batches;
            int[] batchAlloc = allocateSpeedWeightedBatches(peers, k, st.batches);
            List<Integer> siblingIndices = new ArrayList<>(k);
            for (int p = 0; p < k; p++) {
                int subBatches = batchAlloc[p];
                if (subBatches <= 0) continue;
                Map<ItemKey, Integer> subConsumed = new LinkedHashMap<>();
                for (Map.Entry<ItemKey, Integer> e : st.consumedInputs.entrySet()) {
                    int perBatch = e.getValue() / st.batches;
                    if (perBatch > 0) {
                        subConsumed.put(e.getKey(), perBatch * subBatches);
                    }
                }
                int newIdx = out.size();
                out.add(new ProductionPlan.PlannedStage(
                        newIdx, st.recipe, peers.get(p), subBatches, outPerBatch * subBatches,
                        subConsumed, st.requiredTools, mappedDeps));
                siblingIndices.add(newIdx);
            }
            oldToNew.put(st.stageIndex, siblingIndices);
        }

        if (remappedUfcIdxOut != null && remappedUfcIdxOut.length > 0 && remappedUfcIdxOut[0] >= 0) {
            List<Integer> mapped = oldToNew.get(remappedUfcIdxOut[0]);
            remappedUfcIdxOut[0] = (mapped != null && !mapped.isEmpty()) ? mapped.get(mapped.size() - 1) : -1;
        }
        return out;
    }

    /** Threshold of same-rank top-tier machines at which older lower-tier machines are fully retired. */
    public static final int ENOUGH_TOP_TIER_PEERS = 4;

    private static int peerRelativeSpeedWeight(WorldStation s, int minTier, int minRank) {
        if (s == null) return 1;
        int rank = s.getMachineSpeedRank();
        if (rank >= 100) return 8;
        if (s.tier > minTier) {
            return 1 << Math.min(4, s.tier - minTier);
        }
        if (rank >= 15 && minRank <= 10) return 2; // High Pressure Steam = 2x Bronze Steam
        return 1;
    }

    private static int[] allocateSpeedWeightedBatches(List<WorldStation> peers, int k, int totalBatches) {
        int[] alloc = new int[k];
        int minTier = Integer.MAX_VALUE;
        int minRank = Integer.MAX_VALUE;
        for (int i = 0; i < k; i++) {
            WorldStation s = peers.get(i);
            if (s.tier < minTier) minTier = s.tier;
            if (s.getMachineSpeedRank() < minRank) minRank = s.getMachineSpeedRank();
        }
        int[] weights = new int[k];
        int weightSum = 0;
        for (int i = 0; i < k; i++) {
            weights[i] = peerRelativeSpeedWeight(peers.get(i), minTier, minRank);
            weightSum += weights[i];
        }
        int assigned = 0;
        for (int i = 0; i < k; i++) {
            // Ensure every included peer gets at least 1 batch when totalBatches >= k, scaled by speed weight
            int share = (int) Math.floor((double) totalBatches * weights[i] / Math.max(1, weightSum));
            if (share < 1 && totalBatches >= k) share = 1;
            alloc[i] = share;
            assigned += share;
        }
        // Adjust rounding delta (prioritizing highest-rank peers at lower indices!)
        while (assigned > totalBatches) {
            boolean reduced = false;
            for (int i = k - 1; i >= 0 && assigned > totalBatches; i--) {
                if (alloc[i] > 1) {
                    alloc[i]--;
                    assigned--;
                    reduced = true;
                }
            }
            if (!reduced) {
                for (int i = k - 1; i >= 0 && assigned > totalBatches; i--) {
                    if (alloc[i] > 0) {
                        alloc[i]--;
                        assigned--;
                    }
                }
            }
        }
        int idx = 0;
        while (assigned < totalBatches) {
            alloc[idx % k]++;
            assigned++;
            idx++;
        }
        return alloc;
    }

    private static List<WorldStation> findParallelPeerStations(ProductionPlan.PlannedStage st,
                                                               List<WorldStation> availableStations) {
        if (st == null || st.station == null || st.recipe == null) return Collections.emptyList();
        RecipeStep.Kind kind = st.recipe.kind;
        if (kind != RecipeStep.Kind.SMELTING && kind != RecipeStep.Kind.GT_MACHINE) {
            return Collections.emptyList();
        }
        long estDurationTicks = estimateStageDurationTicks(st);
        int targetRank = st.station.getMachineSpeedRank();
        List<WorldStation> topPeers = new ArrayList<>();
        topPeers.add(st.station);
        List<WorldStation> lowerAssistPeers = new ArrayList<>();

        for (WorldStation cand : availableStations) {
            if (cand == null || cand.pos.equals(st.station.pos)) continue;
            if (!StationSelectionPolicy.shouldIncludeParallelPeer(st.station.pos, cand.pos, estDurationTicks)) {
                continue;
            }
            if (!cand.supportsMachine(st.recipe.machineId, st.recipe.minTier, st.recipe.requiredHeat, st.recipe.requiresCleanroom)) {
                continue;
            }
            if (!cand.supportsCircuit(st.recipe.requiredCircuit)) continue;
            if (st.recipe.requiredHeat > 0 && cand.heatCapacity < st.station.heatCapacity) continue;

            int candRank = cand.getMachineSpeedRank();
            if (cand.type == st.station.type && cand.tier == st.station.tier && candRank == targetRank) {
                topPeers.add(cand);
            } else if (candRank >= 10 && candRank < targetRank
                    && (cand.type == StationType.GT_SINGLEBLOCK || cand.type == StationType.GT_MULTIBLOCK)) {
                // Powered Steam/Electric lower-tier machines can assist during tier upgrades (skip retired Vanilla Furnaces rank=1!)
                lowerAssistPeers.add(cand);
            }
        }

        if (topPeers.size() > 2) {
            topPeers.subList(1, topPeers.size())
                    .sort(Comparator.comparingDouble(s -> s.pos.distSq(st.station.pos)));
        }

        // Priority rule: always use highest-tier machines first.
        // Once we have enough top-tier machines (>= 4 peers, or an 8x+ Multiblock rank>=100, or top peers cover all batches),
        // retire older lower-tier machines completely. While upgrading (e.g. 1x MV + 8x LV), combine them in parallel!
        List<WorldStation> result = new ArrayList<>(Math.min(32, topPeers.size() + lowerAssistPeers.size()));
        for (WorldStation tp : topPeers) {
            result.add(tp);
            if (result.size() >= 32) return result;
        }
        boolean enoughTopTier = topPeers.size() >= ENOUGH_TOP_TIER_PEERS
                || targetRank >= 100
                || topPeers.size() >= st.batches;
        if (!enoughTopTier && !lowerAssistPeers.isEmpty()) {
            lowerAssistPeers.sort(Comparator.comparingInt(WorldStation::getMachineSpeedRank).reversed()
                    .thenComparingInt(s -> -s.tier)
                    .thenComparingDouble(s -> s.pos.distSq(st.station.pos)));
            for (WorldStation lp : lowerAssistPeers) {
                result.add(lp);
                if (result.size() >= 32) break;
            }
        }
        return result;
    }

    private static boolean hasAnyFluidConsumed(Map<ItemKey, Integer> consumed) {
        for (ItemKey k : consumed.keySet()) {
            if (k.isFluid() || k.isSmelteryFluid()) return true;
        }
        return false;
    }

    private static boolean isEvenlyDivisibleByBatches(Map<ItemKey, Integer> consumed, int batches) {
        if (batches <= 0) return false;
        for (int v : consumed.values()) {
            if (v % batches != 0) return false;
        }
        return true;
    }

    private static long estimateStageDurationTicks(ProductionPlan.PlannedStage st) {
        if (st == null || st.recipe == null) return 1L;
        int base = Math.max(1, st.recipe.durationTicks);
        int stationTier = st.station != null ? st.station.tier : st.recipe.minTier;
        int overclocks = Math.max(0, stationTier - Math.max(1, st.recipe.minTier));
        int divisor = 1 << Math.min(4, overclocks);
        int perBatch = Math.max(1, base / divisor);
        return (long) perBatch * Math.max(1, st.batches);
    }

    private static long estimateMergedDurationTicks(MutableMergedStage m) {
        if (m == null || m.recipe == null) return 1L;
        int base = Math.max(1, m.recipe.durationTicks);
        int stationTier = m.station != null ? m.station.tier : m.recipe.minTier;
        int overclocks = Math.max(0, stationTier - Math.max(1, m.recipe.minTier));
        int divisor = 1 << Math.min(4, overclocks);
        int perBatch = Math.max(1, base / divisor);
        return (long) perBatch * Math.max(1, m.batches);
    }

    private static boolean withinConsolidatedCapacity(MutableMergedStage a, MutableMergedStage b) {
        int mergedBatches = a.batches + b.batches;
        int mergedOut = a.expectedOutputCount + b.expectedOutputCount;
        // Fluid outputs must stay within MAX_FLUID_CHUNK_MB so reusable Universal Fluid Cells never overflow
        if (a.recipe.primaryOutput.isFluid() || a.recipe.primaryOutput.isSmelteryFluid()) {
            if (mergedOut > MAX_FLUID_CHUNK_MB) return false;
        } else {
            if (mergedOut > MAX_SOLID_CONSOLIDATED_ITEMS) return false;
        }
        for (RecipeStep.ItemAmount extra : a.recipe.extraOutputs) {
            if ((extra.item.isFluid() || extra.item.isSmelteryFluid())
                    && (long) extra.count * mergedBatches > MAX_FLUID_CHUNK_MB) {
                return false;
            }
        }
        // Check consumed inputs (both fluid tank/cell cap, solid 4-stack carry cap, and real inventory slot footprint!)
        Set<ItemKey> allKeys = new HashSet<>(a.consumedInputs.keySet());
        allKeys.addAll(b.consumedInputs.keySet());
        int totalSolidSlots = a.requiredTools.size();
        for (ItemKey k : allKeys) {
            int sum = a.consumedInputs.getOrDefault(k, 0) + b.consumedInputs.getOrDefault(k, 0);
            if (k.isFluid() || k.isSmelteryFluid()) {
                if (sum > MAX_FLUID_CHUNK_MB) return false;
            } else {
                if (sum > MAX_SOLID_CONSOLIDATED_ITEMS) return false;
                int maxStack = Math.max(1, estimateMaxStackSize(k));
                totalSolidSlots += Math.max(1, (sum + maxStack - 1) / maxStack);
            }
        }
        if (totalSolidSlots > MAX_INVENTORY_SLOTS_PER_STAGE) {
            return false;
        }
        return true;
    }

    private static boolean dependsTransitively(MutableMergedStage[] nodes, int startId, int targetId) {
        if (startId == targetId) return true;
        boolean[] visited = new boolean[nodes.length];
        java.util.ArrayDeque<Integer> stack = new java.util.ArrayDeque<>();
        stack.push(startId);
        visited[startId] = true;
        while (!stack.isEmpty()) {
            int cur = stack.pop();
            for (int dep : nodes[cur].deps) {
                if (dep == targetId) return true;
                if (dep >= 0 && dep < nodes.length && !nodes[dep].removed && !visited[dep]) {
                    visited[dep] = true;
                    stack.push(dep);
                }
            }
        }
        return false;
    }

    private static Integer findToolProducer(Map<ItemKey, Integer> toolProducer, ItemKey tool) {
        Integer exact = toolProducer.get(tool);
        if (exact != null) return exact;
        for (Map.Entry<ItemKey, Integer> e : toolProducer.entrySet()) {
            if (e.getKey().matches(tool) || tool.matches(e.getKey())) {
                return e.getValue();
            }
        }
        return null;
    }

    private static int maxFluidOutputCells(List<RawStage> stages) {
        int max = 16;
        for (RawStage s : stages) {
            if (s.recipe.primaryOutput.isFluid()) {
                int cells = (s.expectedOutputCount + 999) / 1000;
                if (cells > max) max = cells;
            }
        }
        return max;
    }

    private static int countEmptyCellsInStock(Map<ItemKey, Integer> stock, ItemKey cellKey) {
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getValue() > 0 && e.getKey().matches(cellKey)) {
                sum += e.getValue();
            }
        }
        return sum;
    }

    private static Map<ItemKey, Integer> copyPositiveStock(Map<ItemKey, Integer> initialStock) {
        Map<ItemKey, Integer> copy = new LinkedHashMap<>();
        if (initialStock != null) {
            for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    copy.merge(e.getKey(), e.getValue(), Integer::sum);
                }
            }
        }
        return copy;
    }

    private static final class RawStage {
        final RecipeStep recipe;
        final WorldStation station;
        final int batches;
        final int expectedOutputCount;
        final Map<ItemKey, Integer> consumedInputs;
        final Map<ItemKey, Integer> plannerReservedInputs;
        final List<ItemKey> requiredTools;
        final Set<Integer> explicitDeps;
        boolean keepUnmerged;

        RawStage(RecipeStep recipe, WorldStation station, int batches, int expectedOutputCount,
                 Map<ItemKey, Integer> consumedInputs, Map<ItemKey, Integer> plannerReservedInputs,
                 List<ItemKey> requiredTools, Set<Integer> explicitDeps) {
            this.recipe = recipe;
            this.station = station;
            this.batches = batches;
            this.expectedOutputCount = expectedOutputCount;
            this.consumedInputs = consumedInputs;
            this.plannerReservedInputs = plannerReservedInputs;
            this.requiredTools = requiredTools;
            this.explicitDeps = explicitDeps != null ? explicitDeps : Collections.emptySet();
        }
    }

    private static final class PlannerState {
        final Map<ItemKey, Integer> stock;
        final Map<ItemKey, Integer> baseUsed;
        final List<WorldStation> stations;
        final IRecipeSource recipeSource;
        final Map<String, String> pinnedRecipes;
        final ReachabilityMap reachability;
        final BlockPos3 origin;
        final List<RawStage> stages;
        final Set<ItemKey> reservedTools = new HashSet<>();
        final Set<String> uncraftableMemo = new HashSet<>();
        final long deadlineMs;
        int searchNodes;
        int deepestFailureDepth = -1;
        ProductionPlan.MissingRequirement deepestFailure;
        List<ProductionPlan.MissingRequirement> bestMissing = new ArrayList<>();

        PlannerState(Map<ItemKey, Integer> initialStock, List<WorldStation> stations,
                     IRecipeSource recipeSource, Map<String, String> pinnedRecipes,
                     ReachabilityMap reachability, BlockPos3 origin) {
            this.stock = new LinkedHashMap<>(initialStock);
            this.baseUsed = new LinkedHashMap<>();
            this.stations = stations == null ? Collections.emptyList() : stations;
            this.recipeSource = recipeSource;
            this.pinnedRecipes = pinnedRecipes == null ? Collections.emptyMap() : pinnedRecipes;
            this.reachability = reachability;
            this.origin = origin;
            this.stages = new ArrayList<>();
            this.deadlineMs = System.currentTimeMillis() + MAX_SEARCH_TIME_MS;
        }

        private boolean budgetExceeded() {
            searchNodes++;
            return searchNodes > MAX_SEARCH_NODES
                    || stages.size() >= 160
                    || ((searchNodes & 15) == 0 && System.currentTimeMillis() > deadlineMs);
        }

        private static final class Snapshot {
            final Map<ItemKey, Integer> stock;
            final Map<ItemKey, Integer> baseUsed;
            final Set<ItemKey> reservedTools;
            final int stageCount;

            Snapshot(PlannerState s) {
                this.stock = new LinkedHashMap<>(s.stock);
                this.baseUsed = new LinkedHashMap<>(s.baseUsed);
                this.reservedTools = new HashSet<>(s.reservedTools);
                this.stageCount = s.stages.size();
            }

            void restore(PlannerState s) {
                s.stock.clear();
                s.stock.putAll(stock);
                s.baseUsed.clear();
                s.baseUsed.putAll(baseUsed);
                s.reservedTools.clear();
                s.reservedTools.addAll(reservedTools);
                while (s.stages.size() > stageCount) {
                    s.stages.remove(s.stages.size() - 1);
                }
            }
        }

        int countMatching(ItemKey pattern) {
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if (e.getValue() > 0 && e.getKey().matches(pattern)) {
                    sum += e.getValue();
                }
            }
            return sum;
        }

        RecipeTreeNode produce(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting) {
            if (neededCount <= 0) return RecipeTreeNode.fromStock(target, 0, false);
            if (budgetExceeded()) {
                recordFailure(depth, new ProductionPlan.MissingRequirement(target, neededCount,
                        RtsI18n.trf("gtnhrts.plan.budget_exceeded", "Planner search budget exceeded (nodes=%d)", searchNodes)));
                return null;
            }
            if (depth > MAX_DEPTH || visiting.contains(target)) {
                recordFailure(depth, new ProductionPlan.MissingRequirement(target, neededCount,
                        RtsI18n.tr("gtnhrts.plan.cycle_depth", "Recipe cycle or max depth exceeded")));
                return null;
            }
            String memoKey = target.canonicalKey();
            if (depth > 0 && uncraftableMemo.contains(memoKey)) {
                return null;
            }

            List<RecipeStep> rawCandidates = recipeSource.findRecipesProducing(target);
            if (rawCandidates == null || rawCandidates.isEmpty()) {
                uncraftableMemo.add(memoKey);
                recordFailure(depth, new ProductionPlan.MissingRequirement(target, neededCount,
                        RtsI18n.tr("gtnhrts.plan.base_missing", "Base material missing (no recipe)")));
                return null;
            }

            String pinned = lookupPinned(target);
            List<RecipeStep> targetCandidates = new ArrayList<>(rawCandidates.size());
            for (RecipeStep step : rawCandidates) {
                if (matchesTargetOrToolFamily(step.primaryOutput, target)) {
                    targetCandidates.add(step);
                }
            }
            // Strict Pin Enforcement: when the user explicitly pinned a recipe or machine for this item,
            // restrict candidate selection strictly to matching recipe(s) so we NEVER silently fall back
            // to an unpinned recipe (e.g. Crafting Table) when the pinned machine/input is missing!
            if (pinned != null && !pinned.isEmpty()) {
                List<RecipeStep> exactMatches = new ArrayList<>();
                List<RecipeStep> machineMatches = new ArrayList<>();
                for (RecipeStep step : targetCandidates) {
                    if (PinnedRecipeSpec.matchesExactRecipe(step, pinned)) {
                        exactMatches.add(step);
                    } else if (PinnedRecipeSpec.matchesMachine(step, pinned)) {
                        machineMatches.add(step);
                    }
                }
                if (!exactMatches.isEmpty()) {
                    targetCandidates = exactMatches;
                } else if (!machineMatches.isEmpty()) {
                    targetCandidates = machineMatches;
                }
            }

            List<CandidateOption> options = new ArrayList<>();
            boolean sawUnavailableMachine = false;
            String missingStationHint = null;
            List<RecipeStep> unreachableCandidates = null;

            for (RecipeStep step : targetCandidates) {
                WorldStation assigned = findBestStationFor(step);
                if (assigned == null && step.kind != RecipeStep.Kind.CRAFTING_2X2 && step.kind != RecipeStep.Kind.CHISEL) {
                    sawUnavailableMachine = true;
                    if (missingStationHint == null) {
                        StringBuilder hint = new StringBuilder(RtsI18n.machineName(step.machineId));
                        if (step.minTier > 0) hint.append(" (T").append(step.minTier).append("+)");
                        if (step.requiredHeat > 0) hint.append(" (").append(step.requiredHeat).append("K)");
                        if (step.requiresCleanroom) hint.append(" (").append(RtsI18n.tr("gtnhrts.cleanroom", "Cleanroom")).append(")");
                        missingStationHint = hint.toString();
                    }
                    continue;
                }
                int reachDepth = reachability != null ? reachability.getRecipeDepth(step) : 0;
                // O(1) Horn-SAT pruning: skip recipes whose inputs are mathematically unreachable from current stock!
                if (reachability != null && reachDepth < 0) {
                    if (unreachableCandidates == null) unreachableCandidates = new ArrayList<>(4);
                    if (unreachableCandidates.size() < 4) unreachableCandidates.add(step);
                    continue;
                }
                int estBatches = (neededCount + step.primaryOutputCount - 1) / step.primaryOutputCount;
                if (hasImmediateCycleInput(step, estBatches, visiting)) {
                    continue;
                }
                options.add(new CandidateOption(step, assigned, scoreStockReadiness(step, estBatches), reachDepth));
            }

            if (options.isEmpty()) {
                uncraftableMemo.add(memoKey);
                String reason;
                String detail = describeUnreachableInputs(unreachableCandidates, reachability);
                // Bug #19: Never discard missingStationHint when unreachable fallback candidates exist
                // (e.g. Alloy Smelter unavailable while Furnace(dustRedAlloy) has missing dust)!
                if (sawUnavailableMachine && missingStationHint != null) {
                    String missSt = RtsI18n.trf("gtnhrts.plan.missing_station",
                            "Missing station: %s and no crafting fallback", missingStationHint);
                    reason = detail.isEmpty() ? missSt : (missSt + " (" + detail + ")");
                } else {
                    String base = RtsI18n.tr("gtnhrts.plan.inputs_unreachable", "Inputs unreachable from current base materials");
                    reason = detail.isEmpty() ? base : (base + " [" + detail + "]");
                }
                recordFailure(depth, new ProductionPlan.MissingRequirement(target, neededCount, reason));
                return null;
            }

            boolean bestMaterialToolTarget = isBestMaterialToolTarget(target);
            boolean rodTarget = RodPriorityPolicy.isRodTypeTarget(target);
            // Sort priority (User Pin ALWAYS first — even on GT tools/Crowbars! Then Yield-First, Extruder-First for Rods, Best-Material for unpinned tools):
            if (bestMaterialToolTarget && (pinned == null || pinned.isEmpty())) {
                // Bug #9: When NOT explicitly pinned, pick the highest-durability/tier tool material directly craftable from current stock!
                options.sort(Comparator
                        .comparingInt((CandidateOption o) -> o.recipe.isRecycle ? 1 : 0)
                        .thenComparingInt(o -> o.reachDepth <= 2 ? 0 : 1)
                        .thenComparingInt(o -> -o.recipe.toolQualityScore)
                        .thenComparingInt(o -> effectiveDepth(o) * 100 - o.stockReadiness + yieldPenalty(o))
                        .thenComparingInt(o -> kindPriority(o.recipe.kind))
                        .thenComparingInt(o -> o.recipe.minTier)
                        .thenComparingInt(o -> o.recipe.inputs.size()));
            } else {
                options.sort(Comparator
                        .comparingInt((CandidateOption o) -> PinnedRecipeSpec.matchRank(o.recipe, pinned))
                        .thenComparingInt(o -> o.recipe.isRecycle ? 1 : 0)
                        .thenComparingInt(o -> o.recipe.outputChance >= 10000 ? 0 : (10001 - o.recipe.outputChance))
                        .thenComparingInt(o -> RodPriorityPolicy.extruderPriorityRank(rodTarget, o.recipe.machineId))
                        .thenComparingInt(o -> effectiveDepth(o) * 100 - o.stockReadiness + yieldPenalty(o))
                        .thenComparingInt(o -> kindPriority(o.recipe.kind))
                        .thenComparingInt(o -> countCellItemInputs(o.recipe))
                        .thenComparingDouble(o -> o.recipe.consumedInputsPerOutput())
                        .thenComparingInt(o -> o.recipe.minTier)
                        .thenComparingInt(o -> o.recipe.inputs.size()));
            }

            // Build diverse trial list (at most 10 candidates per machineId) so 400 metal variants on one machine
            // never crowd out another machine (e.g. LCR vs singleblock, or Crafting Table vs Assembler)!
            List<CandidateOption> diverse = selectDiverseCandidates(options, MAX_CANDIDATES_PER_NODE, 10);

            visiting.add(target);
            try {
                for (int i = 0; i < diverse.size(); i++) {
                    CandidateOption opt = diverse.get(i);
                    Snapshot snap = new Snapshot(this);
                    RecipeTreeNode node = tryExecuteCandidate(opt, neededCount, depth, visiting);
                    if (node != null) {
                        return node;
                    }
                    snap.restore(this);
                    if (searchNodes > MAX_SEARCH_NODES) break;
                }
            } finally {
                visiting.remove(target);
            }

            if (depth > 0 && visiting.isEmpty()) {
                uncraftableMemo.add(memoKey);
            }
            return null;
        }

        private static String describeUnreachableInputs(List<RecipeStep> candidates, ReachabilityMap reach) {
            if (candidates == null || candidates.isEmpty() || reach == null) return "";
            StringBuilder sb = new StringBuilder();
            Set<String> seen = new java.util.LinkedHashSet<>();
            for (RecipeStep step : candidates) {
                for (IngredientSpec spec : step.inputs) {
                    if (spec.isProgrammedCircuit || spec.alternatives.isEmpty()) continue;
                    boolean anyReach = false;
                    for (ItemKey alt : spec.alternatives) {
                        if (reach.isReachable(alt)) {
                            anyReach = true;
                            break;
                        }
                    }
                    if (!anyReach) {
                        ItemKey rep = spec.alternatives.get(0);
                        String label = (spec.label != null && !spec.label.isEmpty()) ? spec.label : rep.displayName;
                        if (seen.add(label) && seen.size() <= 4) {
                            if (sb.length() > 0) sb.append(", ");
                            sb.append(spec.count).append("x ").append(label);
                        }
                    }
                }
            }
            return sb.toString();
        }

        private int scoreStockReadiness(RecipeStep recipe, int batches) {
            int safeBatches = Math.max(1, batches);
            int totalSpecs = 0;
            int scoreSum = 0;
            int missingTools = 0;
            for (IngredientSpec spec : recipe.inputs) {
                if (spec.isProgrammedCircuit) continue;
                totalSpecs++;
                if (spec.nonConsumed) {
                    if (findExistingAlternative(spec) != null) {
                        scoreSum += 140;
                    } else {
                        missingTools++;
                    }
                } else {
                    int reqTotal = Math.max(1, spec.count * safeBatches);
                    int have = countMatchingAny(spec, reqTotal);
                    if (have >= reqTotal) {
                        scoreSum += 220;
                    } else if (have >= spec.count) {
                        // Bug #18: Scale partial-stock readiness proportionally by coverage ratio so
                        // 10/12 ingots in stock strongly beats 2/12 leftover dust (avoiding unnecessary grinding!).
                        scoreSum += 40 + (int) (120L * have / reqTotal);
                    } else if (canSatisfyInOneStepFromStock(spec, reqTotal - have)) {
                        scoreSum += 90;
                    }
                }
            }
            if (recipe.kind == RecipeStep.Kind.PASSIVE_LINE) return 400;
            if (totalSpecs == 0) return 0;
            int bonus = (recipe.kind == RecipeStep.Kind.BLACKBOX_LINE) ? 120 : 0;
            return (scoreSum / totalSpecs) - missingTools * 35 + bonus;
        }

        /**
         * Fast O(1) 1-ply lookahead: checks whether an immediate 1-step recipe produces {@code needed} of {@code spec}
         * using ingredients that are ALL already available in current stock in sufficient quantity.
         */
        private boolean canSatisfyInOneStepFromStock(IngredientSpec spec, int needed) {
            if (spec == null || spec.alternatives.isEmpty() || needed <= 0) return false;
            ItemKey target = null;
            for (ItemKey alt : spec.alternatives) {
                if (reachability == null || reachability.isReachable(alt)) {
                    target = alt;
                    break;
                }
            }
            if (target == null) return false;
            List<RecipeStep> subRecipes = recipeSource.findRecipesProducing(target);
            if (subRecipes == null || subRecipes.isEmpty()) return false;
            int checked = 0;
            for (RecipeStep sub : subRecipes) {
                if (checked >= 8) break;
                if (sub.isRecycle || !sub.primaryOutput.matches(target)) continue;
                if (reachability != null && reachability.getRecipeDepth(sub) < 0) continue;
                if (findBestStationFor(sub) == null && sub.kind != RecipeStep.Kind.CRAFTING_2X2 && sub.kind != RecipeStep.Kind.CHISEL) continue;
                checked++;
                int subBatches = (needed + sub.primaryOutputCount - 1) / sub.primaryOutputCount;
                boolean allInStock = true;
                for (IngredientSpec subIn : sub.inputs) {
                    if (subIn.isProgrammedCircuit) continue;
                    if (subIn.nonConsumed) {
                        if (findExistingAlternative(subIn) == null) {
                            allInStock = false;
                            break;
                        }
                    } else {
                        int subReq = Math.max(1, subIn.count * subBatches);
                        if (countMatchingAny(subIn, subReq) < subReq) {
                            allInStock = false;
                            break;
                        }
                    }
                }
                if (allInStock) return true;
            }
            return false;
        }

        private int countMatchingAny(IngredientSpec spec, int cap) {
            int sum = 0;
            for (ItemKey alt : spec.alternatives) {
                sum += countMatching(alt);
                if (sum >= cap) return sum;
            }
            return sum;
        }

        private RecipeTreeNode tryExecuteCandidate(CandidateOption opt, int neededCount, int depth, Set<ItemKey> visiting) {
            RecipeStep recipe = opt.recipe;
            int minBatches = (neededCount + recipe.primaryOutputCount - 1) / recipe.primaryOutputCount;
            // Chunking checks for multi-batch stages:
            // 1. Fluid chunking (> MAX_FLUID_CHUNK_MB of a single fluid)
            // 2. Inventory slot footprint chunking (Bug #8: e.g. 32 unstackable Water Clay Buckets for 128x Cement > 18 slots!)
            // 3. Reusable container-return chunking (Bug #7: e.g. crafting 128x Cement with only 1-4 reusable buckets + Water Source!)
            if (minBatches > 1 && recipe.outputChance >= 10000) {
                int maxChunkBatches = minBatches;
                boolean isReusableContainerWave = false;

                // 1) Fluid volume cap
                int maxFluidInPerBatch = 0;
                for (IngredientSpec spec : recipe.inputs) {
                    if (!spec.isProgrammedCircuit && !spec.nonConsumed && !spec.alternatives.isEmpty()
                            && spec.alternatives.get(0).isFluid()) {
                        if (spec.count > maxFluidInPerBatch) {
                            maxFluidInPerBatch = spec.count;
                        }
                    }
                }
                if (maxFluidInPerBatch > 0 && (long) maxFluidInPerBatch * minBatches > MAX_FLUID_CHUNK_MB) {
                    maxChunkBatches = Math.min(maxChunkBatches, Math.max(1, MAX_FLUID_CHUNK_MB / maxFluidInPerBatch));
                }

                // 2) Inventory slot capacity cap (Bug #8)
                int totalSlotsNeeded = estimateStageInputSlots(recipe, minBatches);
                if (totalSlotsNeeded > MAX_INVENTORY_SLOTS_PER_STAGE) {
                    int lo = 1, hi = minBatches;
                    while (lo < hi) {
                        int mid = (lo + hi + 1) >>> 1;
                        if (estimateStageInputSlots(recipe, mid) <= MAX_INVENTORY_SLOTS_PER_STAGE) {
                            lo = mid;
                        } else {
                            hi = mid - 1;
                        }
                    }
                    maxChunkBatches = Math.min(maxChunkBatches, Math.max(1, lo));
                }

                // 3) Reusable container-return wave cap (Bug #7):
                // If this recipe returns empty containers in extraOutputs (e.g. clayBucketFired / minecraft:bucket)
                // and consumes filled containers (e.g. clayBucketWater / water_bucket) which can be refilled via
                // WATER_FILL, cap each wave to the physical buckets currently owned so 1-4 buckets can loop!
                if (!recipe.extraOutputs.isEmpty()) {
                    for (RecipeStep.ItemAmount ret : recipe.extraOutputs) {
                        if (ret == null || ret.count <= 0 || ret.item.isFluid()) continue;
                        int ownedEmpty = countMatching(ret.item);
                        if ("minecraft:bucket".equals(ret.item.registryId)
                                || "IguanaTweaksTConstruct:clayBucketFired".equals(ret.item.registryId)) {
                            ownedEmpty = Math.max(ownedEmpty,
                                    countMatching(ItemKey.of("minecraft:bucket", 0, "Bucket"))
                                            + countMatching(ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket")));
                        }
                        for (IngredientSpec spec : recipe.inputs) {
                            if (spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) continue;
                            ItemKey inKey = spec.alternatives.get(0);
                            if (inKey.isFluid() || estimateMaxStackSize(inKey) > 1) continue;
                            int ownedFilled = countMatchingAny(spec, minBatches * spec.count);
                            int reqTotal = spec.count * minBatches;
                            if (ownedFilled < reqTotal) {
                                int physicalPool = ownedFilled + ownedEmpty;
                                int cycleBatches = Math.max(1, physicalPool / Math.max(1, spec.count));
                                if (cycleBatches < maxChunkBatches) {
                                    maxChunkBatches = cycleBatches;
                                    isReusableContainerWave = true;
                                }
                            }
                        }
                    }
                }

                if (maxChunkBatches < minBatches) {
                    int numChunks = (minBatches + maxChunkBatches - 1) / maxChunkBatches;
                    int maxAllowedChunks = isReusableContainerWave ? MAX_REUSABLE_CONTAINER_CHUNKS : 24;
                    int maxStageCap = isReusableContainerWave ? 220 : 160;
                    if (numChunks > maxAllowedChunks || stages.size() + numChunks > maxStageCap) {
                        return null;
                    }
                    int remainingBatches = minBatches;
                    RecipeTreeNode lastChunkNode = null;
                    int totalProduced = 0;
                    int prevWaveStageIdx = -1;
                    while (remainingBatches > 0) {
                        if (searchNodes > MAX_SEARCH_NODES || stages.size() >= maxStageCap) {
                            return null;
                        }
                        int chunkBatches = Math.min(remainingBatches, maxChunkBatches);
                        int chunkNeed = chunkBatches * recipe.primaryOutputCount;
                        int stageBefore = stages.size();
                        RecipeTreeNode chunkNode = executeSingleBatchGroup(
                                opt, chunkNeed, chunkBatches, chunkBatches, depth, visiting);
                        if (chunkNode == null) {
                            return null;
                        }
                        // Mark wave stages keepUnmerged & link sequentially to previous wave so consolidateStages
                        // never re-merges them past inventory capacity and reusable buckets finish before next wave!
                        int waveMainStageIdx = stages.size() - 1;
                        if (waveMainStageIdx >= stageBefore) {
                            RawStage waveMain = stages.get(waveMainStageIdx);
                            waveMain.keepUnmerged = true;
                            if (prevWaveStageIdx >= 0) {
                                // Chain the earliest sub-stage of this wave (e.g. WATER_FILL) onto prevWaveStageIdx
                                RawStage firstInWave = stages.get(stageBefore);
                                firstInWave.keepUnmerged = true;
                                if (firstInWave.explicitDeps instanceof java.util.HashSet
                                        || firstInWave.explicitDeps instanceof java.util.LinkedHashSet) {
                                    firstInWave.explicitDeps.add(prevWaveStageIdx);
                                }
                                if (waveMain != firstInWave && (waveMain.explicitDeps instanceof java.util.HashSet
                                        || waveMain.explicitDeps instanceof java.util.LinkedHashSet)) {
                                    waveMain.explicitDeps.add(prevWaveStageIdx);
                                }
                            }
                            prevWaveStageIdx = waveMainStageIdx;
                        }
                        lastChunkNode = chunkNode;
                        totalProduced += chunkNode.craftedCount;
                        remainingBatches -= chunkBatches;
                    }
                    if (lastChunkNode != null) {
                        String note = (opt.station != null ? opt.station.displayName : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2"))
                                + " x" + minBatches + " (" + RtsI18n.tr("gtnhrts.plan.chunked", "chunked") + ")"
                                + (recipe.requiredCircuit >= 0 ? " [C#" + recipe.requiredCircuit + "]" : "");
                        return new RecipeTreeNode(
                                recipe.primaryOutput, neededCount, 0, totalProduced,
                                recipe, opt.station, minBatches, false, false, note, lastChunkNode.children);
                    }
                }
            }

            // For chanced outputs (e.g. Autoclave 80%, Chemical Bath 70%, Ore Washer 33%, Sifter 15-50%),
            // over-provision batches for high reliability while keeping expectedOutputCount = neededCount
            // so execution completes as soon as neededCount is yielded!
            int batches = minBatches;
            if (recipe.outputChance < 10000) {
                int effChance = Math.max(1000, recipe.outputChance);
                batches = Math.max(minBatches + 2,
                        (int) Math.ceil(minBatches * 10000.0 / effChance * 1.5) + 2);
            }
            return executeSingleBatchGroup(opt, neededCount, minBatches, batches, depth, visiting);
        }

        private RecipeTreeNode executeSingleBatchGroup(CandidateOption opt, int neededCount, int minBatches, int batches,
                                                       int depth, Set<ItemKey> visiting) {
            RecipeStep recipe = opt.recipe;

            Map<ItemKey, Integer> consumedForStage = new LinkedHashMap<>();
            Map<ItemKey, Integer> reservedForStage = new LinkedHashMap<>();
            List<ItemKey> toolsForStage = new ArrayList<>();
            Set<Integer> explicitDepsForStage = new java.util.LinkedHashSet<>();
            List<RecipeTreeNode> childNodes = new ArrayList<>();

            // Detect fluid-only + non-consumed catalyst machines (e.g. Fluid Solidifier with Mold Plate/Ingot):
            // Distinguish 144L molten-ingot single-cell batches vs >1000L bulk-bucket pools:
            // 1) If totalRequired <= 1000L and no >1000L pool exists -> exact 1:1 with ZERO waste (marked keepUnmerged).
            // 2) If totalRequired <= 1000L and a >1000L bulk pool exists -> FIRST try splitting a dedicated exact
            //    <=1000L upstream small batch (e.g. melt 1x Platinum Ingot -> 144L into 1 exact partial cell, 0L waste!).
            // 3) Only when drawing from a >1000L bulk pool (or totalRequired > 1000L) -> reserve exact solidifiable margin
            //    (maxPoured / batchFluid) * batchFluid (e.g. 2160L -> 2880L, +720L instead of +840L) with exact FIFO lot tracking!
            boolean hasConsumedSolidInput = false;
            boolean hasNonConsumedCatalyst = false;
            for (IngredientSpec sp : recipe.inputs) {
                if (sp.isProgrammedCircuit) continue;
                if (sp.nonConsumed) {
                    hasNonConsumedCatalyst = true;
                } else if (!sp.alternatives.isEmpty() && !sp.alternatives.get(0).isFluid()) {
                    hasConsumedSolidInput = true;
                }
            }
            boolean fluidOnlyWithCatalyst = recipe.isMachineRecipe() && hasNonConsumedCatalyst && !hasConsumedSolidInput;

            for (IngredientSpec spec : recipe.inputs) {
                if (spec.isProgrammedCircuit) {
                    continue;
                }
                if (spec.nonConsumed) {
                    ItemKey matchedTool = findExistingAlternative(spec);
                    if (matchedTool != null) {
                        if (!toolsForStage.contains(matchedTool)) {
                            toolsForStage.add(matchedTool);
                        }
                        reservedTools.add(matchedTool);
                        childNodes.add(RecipeTreeNode.fromStock(matchedTool, 1, true));
                    } else {
                        // Automatically craft missing GT tools / molds / lenses from base materials!
                        ProducedAlt craftedTool = tryProduceToolOrCatalyst(spec, depth + 1, visiting);
                        if (craftedTool == null) {
                            recordFailure(depth + 1, new ProductionPlan.MissingRequirement(
                                    firstOrPlaceholder(spec), 1,
                                    RtsI18n.trf("gtnhrts.plan.missing_tool", "Missing tool/catalyst: %s", spec.label)));
                            return null;
                        }
                        if (!toolsForStage.contains(craftedTool.item)) {
                            toolsForStage.add(craftedTool.item);
                        }
                        reservedTools.add(craftedTool.item);
                        childNodes.add(craftedTool.node);
                    }
                    continue;
                }

                int totalRequired = spec.count * batches;
                if (totalRequired <= 0) continue;

                boolean isFluidInput = !spec.alternatives.isEmpty() && spec.alternatives.get(0).isFluid();
                RecipeTreeNode childNode = null;

                if (fluidOnlyWithCatalyst && isFluidInput && (totalRequired % 1000 != 0)) {
                    int batchFluid = Math.max(1, spec.count);
                    int existingFluidPool = countMatchingAny(spec, 1001);

                    if (totalRequired <= 1000) {
                        if (existingFluidPool <= 1000) {
                            // Exact 1:1 small batch (e.g. 144L Platinum or 576L Steel): drains into 1 exact partial cell!
                            int stageStart = stages.size();
                            childNode = satisfyConsumedIngredient(spec, totalRequired, depth + 1, visiting, consumedForStage, reservedForStage);
                            if (childNode != null) {
                                markExactSmallFluidProducers(stageStart, spec);
                            }
                        } else {
                            // Bulk pool (>1000L) already exists: first try splitting a dedicated exact <=1000L small batch
                            // so we don't burn a 1000L cell of precious molten metal on a 144L solidifier run!
                            childNode = tryProduceDedicatedSmallFluidBatch(
                                    spec, totalRequired, depth + 1, visiting,
                                    consumedForStage, reservedForStage, explicitDepsForStage);
                            if (childNode == null) {
                                // No small-batch upstream producer available: draw from bulk pool with exact solidifiable margin
                                int maxSolidifiable = Math.max(totalRequired, (1000 / batchFluid) * batchFluid);
                                childNode = satisfyBufferedBulkFluid(
                                        spec, totalRequired, maxSolidifiable, depth + 1, visiting,
                                        consumedForStage, reservedForStage);
                            }
                        }
                    } else {
                        // totalRequired > 1000L (will pour ceil(req/1000) * 1000L cells): reserve exact solidifiable multiple
                        // of batchFluid (e.g. 2160L @ 144L -> 2880L, +720L instead of +840L; final 120L < 144L is reclaimed!).
                        int maxPoured = ((totalRequired + 999) / 1000) * 1000;
                        int maxSolidifiable = Math.max(totalRequired, (maxPoured / batchFluid) * batchFluid);
                        childNode = satisfyBufferedBulkFluid(
                                spec, totalRequired, maxSolidifiable, depth + 1, visiting,
                                consumedForStage, reservedForStage);
                    }
                } else {
                    childNode = satisfyConsumedIngredient(spec, totalRequired, depth + 1, visiting, consumedForStage, reservedForStage);
                }

                if (childNode == null) {
                    return null;
                }
                childNodes.add(childNode);
            }

            int producedTotal = recipe.outputChance < 10000
                    ? Math.max(neededCount, minBatches * recipe.primaryOutputCount)
                    : batches * recipe.primaryOutputCount;
            stock.merge(recipe.primaryOutput, producedTotal, Integer::sum);
            for (RecipeStep.ItemAmount extra : recipe.extraOutputs) {
                if (extra.count > 0) {
                    ItemKey creditedKey = resolveActualReturnedContainer(extra.item, recipe.kind, consumedForStage);
                    if (creditedKey != null) {
                        stock.merge(creditedKey, extra.count * minBatches, Integer::sum);
                    }
                }
            }

            stages.add(new RawStage(recipe, opt.station, batches, producedTotal,
                    consumedForStage, reservedForStage, toolsForStage, explicitDepsForStage));
            String note = (opt.station != null ? opt.station.displayName : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2"))
                    + " x" + batches + (recipe.requiredCircuit >= 0 ? " [C#" + recipe.requiredCircuit + "]" : "");
            return new RecipeTreeNode(
                    recipe.primaryOutput,
                    neededCount,
                    0,
                    producedTotal,
                    recipe,
                    opt.station,
                    batches,
                    false,
                    false,
                    note,
                    childNodes
            );
        }

        private static ItemKey resolveActualReturnedContainer(ItemKey declaredReturn,
                                                              RecipeStep.Kind kind,
                                                              Map<ItemKey, Integer> consumedForStage) {
            if (declaredReturn == null) return null;
            if ((kind != RecipeStep.Kind.CRAFTING_2X2 && kind != RecipeStep.Kind.CRAFTING_3X3)
                    || consumedForStage == null || consumedForStage.isEmpty()) {
                return declaredReturn;
            }
            boolean isBucketReturn = "minecraft:bucket".equals(declaredReturn.registryId)
                    || "IguanaTweaksTConstruct:clayBucketFired".equals(declaredReturn.registryId);
            if (!isBucketReturn) {
                return declaredReturn;
            }
            boolean usedVanillaWaterBucket = false;
            boolean usedClayWaterBucket = false;
            boolean usedNonContainerWater = false;
            for (Map.Entry<ItemKey, Integer> e : consumedForStage.entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
                String reg = e.getKey().registryId;
                if ("minecraft:water_bucket".equals(reg) || "minecraft:milk_bucket".equals(reg) || "minecraft:lava_bucket".equals(reg)) {
                    usedVanillaWaterBucket = true;
                } else if ("IguanaTweaksTConstruct:clayBucketWater".equals(reg) || "IguanaTweaksTConstruct:clayBucketMilk".equals(reg)) {
                    usedClayWaterBucket = true;
                } else if (reg != null && reg.toLowerCase(java.util.Locale.ROOT).contains("freshwater")) {
                    usedNonContainerWater = true;
                }
            }
            if (usedVanillaWaterBucket && !usedClayWaterBucket) {
                return "minecraft:bucket".equals(declaredReturn.registryId)
                        ? declaredReturn
                        : ItemKey.of("minecraft:bucket", 0, "Bucket");
            }
            if (usedClayWaterBucket && !usedVanillaWaterBucket) {
                return "IguanaTweaksTConstruct:clayBucketFired".equals(declaredReturn.registryId)
                        ? declaredReturn
                        : ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket");
            }
            if (usedNonContainerWater && !usedVanillaWaterBucket && !usedClayWaterBucket) {
                return null;
            }
            return declaredReturn;
        }

        private void markExactSmallFluidProducers(int stageStart, IngredientSpec spec) {
            for (int i = stageStart; i < stages.size(); i++) {
                RawStage st = stages.get(i);
                if (st.recipe.primaryOutput.isFluid() && st.expectedOutputCount <= 1000) {
                    for (ItemKey alt : spec.alternatives) {
                        if (st.recipe.primaryOutput.matches(alt) || alt.matches(st.recipe.primaryOutput)) {
                            st.keepUnmerged = true;
                            break;
                        }
                    }
                }
            }
        }

        /**
         * Attempts to split a dedicated exact {@code <= 1000L} upstream fluid batch (bypassing any existing {@code > 1000L}
         * bulk fluid stock) so a Fluid Solidifier needing e.g. 144L of precious molten metal gets its own exact 144L
         * Universal Fluid Cell with zero waste and zero babysitting.
         */
        private RecipeTreeNode tryProduceDedicatedSmallFluidBatch(IngredientSpec spec, int totalRequired, int depth,
                                                                  Set<ItemKey> visiting,
                                                                  Map<ItemKey, Integer> consumedForStage,
                                                                  Map<ItemKey, Integer> reservedForStage,
                                                                  Set<Integer> explicitDepsForStage) {
            List<ItemKey> orderedAlts = new ArrayList<>(spec.alternatives);
            if (reachability != null) {
                orderedAlts.removeIf(alt -> !reachability.isReachable(alt));
                orderedAlts.sort(Comparator
                        .comparingInt((ItemKey alt) -> hasDirectPin(alt) ? 0 : 1)
                        .thenComparingInt(reachability::getDepth));
            } else if (orderedAlts.size() > 1 && !pinnedRecipes.isEmpty()) {
                orderedAlts.sort(Comparator.comparingInt(alt -> hasDirectPin(alt) ? 0 : 1));
            }
            int triedAlts = 0;
            for (ItemKey alt : orderedAlts) {
                if (triedAlts++ >= MAX_CRAFT_ALTS_PER_INGREDIENT) break;
                Snapshot snap = new Snapshot(this);
                int stageStart = stages.size();
                RecipeTreeNode sub = produce(alt, totalRequired, depth, visiting);
                if (sub != null && stages.size() > stageStart) {
                    ItemKey producedKey = sub.item;
                    int dedicatedStageIdx = -1;
                    for (int i = stages.size() - 1; i >= stageStart; i--) {
                        RawStage candidate = stages.get(i);
                        if ((candidate.recipe.primaryOutput.matches(producedKey) || producedKey.matches(candidate.recipe.primaryOutput))
                                && candidate.expectedOutputCount >= totalRequired
                                && candidate.expectedOutputCount <= 1000) {
                            dedicatedStageIdx = i;
                            break;
                        }
                    }
                    int have = stock.getOrDefault(producedKey, 0);
                    if (dedicatedStageIdx >= 0 && have >= totalRequired) {
                        stages.get(dedicatedStageIdx).keepUnmerged = true;
                        explicitDepsForStage.add(dedicatedStageIdx);
                        stock.put(producedKey, have - totalRequired);
                        consumedForStage.merge(producedKey, totalRequired, Integer::sum);
                        reservedForStage.merge(producedKey, totalRequired, Integer::sum);
                        return sub;
                    }
                }
                snap.restore(this);
                if (searchNodes > MAX_SEARCH_NODES) break;
            }
            return null;
        }

        private RecipeTreeNode satisfyBufferedBulkFluid(IngredientSpec spec, int totalRequired, int roundedFluidReq,
                                                        int depth, Set<ItemKey> visiting,
                                                        Map<ItemKey, Integer> consumedForStage,
                                                        Map<ItemKey, Integer> reservedForStage) {
            if (roundedFluidReq > totalRequired) {
                Snapshot bufSnap = new Snapshot(this);
                Map<ItemKey, Integer> bufConsumed = new LinkedHashMap<>();
                Map<ItemKey, Integer> bufReserved = new LinkedHashMap<>();
                RecipeTreeNode buffered = satisfyConsumedIngredient(spec, roundedFluidReq, depth, visiting, bufConsumed, bufReserved);
                if (buffered != null) {
                    // Reserve full solidifiable amount in planner stock & FIFO lot dependencies,
                    // while machine stage only requires pouring totalRequired!
                    for (Map.Entry<ItemKey, Integer> ce : bufConsumed.entrySet()) {
                        consumedForStage.merge(ce.getKey(), Math.min(ce.getValue(), totalRequired), Integer::sum);
                    }
                    for (Map.Entry<ItemKey, Integer> re : bufReserved.entrySet()) {
                        reservedForStage.merge(re.getKey(), re.getValue(), Integer::sum);
                    }
                    return buffered;
                }
                bufSnap.restore(this);
            }
            return satisfyConsumedIngredient(spec, totalRequired, depth, visiting, consumedForStage, reservedForStage);
        }

        private boolean isReservedTool(ItemKey concrete) {
            for (ItemKey t : reservedTools) {
                if (concrete.matches(t) || t.matches(concrete)) return true;
            }
            return false;
        }

        private RecipeTreeNode satisfyConsumedIngredient(IngredientSpec spec, int totalRequired, int depth,
                                                         Set<ItemKey> visiting,
                                                         Map<ItemKey, Integer> consumedForStage,
                                                         Map<ItemKey, Integer> reservedForStage) {
            int remaining = totalRequired;
            ItemKey lastUsedKey = null;

            List<ItemKey> stockOrder = spec.alternatives;
            if (spec.alternatives.size() > 1 && !pinnedRecipes.isEmpty()) {
                stockOrder = new ArrayList<>(spec.alternatives);
                stockOrder.sort(Comparator.comparingInt(alt -> hasDirectPin(alt) ? 0 : 1));
            }
            for (ItemKey alt : stockOrder) {
                if (remaining <= 0) break;
                List<ItemKey> matchingKeys = new ArrayList<>();
                for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                    // Bug #2: NEVER consume an ancestor target currently in `visiting` from existing stock
                    // (blocks self-loops like Cobblestone -> Hammer+Stone -> Furnace(Cobblestone from stock)!).
                    if (e.getValue() > 0 && e.getKey().matches(alt) && !matchesAnyVisiting(e.getKey(), visiting)) {
                        matchingKeys.add(e.getKey());
                    }
                }
                for (ItemKey concrete : matchingKeys) {
                    int have = stock.getOrDefault(concrete, 0);
                    int reserve = isReservedTool(concrete) ? 1 : 0;
                    int avail = have - reserve;
                    if (avail <= 0) continue;
                    int take = Math.min(avail, remaining);
                    stock.put(concrete, have - take);
                    baseUsed.merge(concrete, take, Integer::sum);
                    consumedForStage.merge(concrete, take, Integer::sum);
                    reservedForStage.merge(concrete, take, Integer::sum);
                    lastUsedKey = concrete;
                    remaining -= take;
                    if (remaining <= 0) break;
                }
            }

            int takenFromStock = totalRequired - remaining;
            if (remaining <= 0) {
                return RecipeTreeNode.fromStock(lastUsedKey != null ? lastUsedKey : firstOrPlaceholder(spec), totalRequired, false);
            }

            List<ItemKey> orderedAlts = new ArrayList<>(spec.alternatives);
            if (reachability != null) {
                orderedAlts.removeIf(alt -> !reachability.isReachable(alt));
                orderedAlts.sort(Comparator
                        .comparingInt((ItemKey alt) -> hasDirectPin(alt) ? 0 : 1)
                        .thenComparingInt(reachability::getDepth));
            } else if (orderedAlts.size() > 1 && !pinnedRecipes.isEmpty()) {
                orderedAlts.sort(Comparator.comparingInt(alt -> hasDirectPin(alt) ? 0 : 1));
            }
            int triedAlts = 0;
            for (ItemKey alt : orderedAlts) {
                if (triedAlts++ >= MAX_CRAFT_ALTS_PER_INGREDIENT) break;
                Snapshot snap = new Snapshot(this);
                RecipeTreeNode sub = produce(alt, remaining, depth, visiting);
                if (sub != null) {
                    ItemKey producedKey = sub.item;
                    int have = stock.getOrDefault(producedKey, 0);
                    if (have >= remaining) {
                        stock.put(producedKey, have - remaining);
                        consumedForStage.merge(producedKey, remaining, Integer::sum);
                        reservedForStage.merge(producedKey, remaining, Integer::sum);
                        if (takenFromStock > 0) {
                            return new RecipeTreeNode(
                                    producedKey, totalRequired, takenFromStock, sub.craftedCount,
                                    sub.recipe, sub.station, sub.batches, false, false,
                                    sub.statusNote + " (" + RtsI18n.trf("gtnhrts.plan.plus_stock", "+%d stock", takenFromStock) + ")", sub.children);
                        }
                        return sub;
                    }
                }
                snap.restore(this);
                if (searchNodes > MAX_SEARCH_NODES) break;
            }

            // Combine partial batches across multiple valid alternatives (e.g. 1x Oak Log + 1x Birch Log -> Planks)
            if (remaining > 1 && orderedAlts.size() > 1 && searchNodes <= MAX_SEARCH_NODES) {
                Snapshot splitOuter = new Snapshot(this);
                int splitRemaining = remaining;
                List<RecipeTreeNode> splitNodes = new ArrayList<>();
                ItemKey firstSplitKey = null;
                int splitTried = 0;
                for (ItemKey alt : orderedAlts) {
                    if (splitRemaining <= 0 || splitTried++ >= MAX_CRAFT_ALTS_PER_INGREDIENT || searchNodes > MAX_SEARCH_NODES) {
                        break;
                    }
                    int priorHave = stock.getOrDefault(alt, 0);
                    Snapshot minSnap = new Snapshot(this);
                    RecipeTreeNode probeNode = produce(alt, 1, depth, visiting);
                    if (probeNode == null) {
                        minSnap.restore(this);
                        continue;
                    }
                    ItemKey producedKey = probeNode.item;
                    int availAfterOne = stock.getOrDefault(producedKey, 0)
                            - (producedKey.equals(alt) ? priorHave : 0)
                            - (isReservedTool(producedKey) ? 1 : 0);
                    if (availAfterOne <= 0) {
                        availAfterOne = stock.getOrDefault(producedKey, 0);
                    }
                    if (availAfterOne <= 0) {
                        minSnap.restore(this);
                        continue;
                    }
                    RecipeTreeNode chosenNode = probeNode;
                    int want = Math.min(splitRemaining, availAfterOne);
                    if (availAfterOne < splitRemaining) {
                        // Exponentially probe up to splitRemaining, keeping the largest valid Snapshot
                        int bestStep = Math.max(availAfterOne, 1);
                        Snapshot bestSnap = new Snapshot(this);
                        int probeAmt = Math.min(splitRemaining, Math.max(bestStep + 1, bestStep * 2));
                        for (int p = 0; p < 5 && probeAmt <= splitRemaining; p++) {
                            minSnap.restore(this);
                            RecipeTreeNode cand = produce(alt, probeAmt, depth, visiting);
                            int candHave = cand != null ? stock.getOrDefault(cand.item, 0) : 0;
                            if (cand != null && candHave >= probeAmt) {
                                chosenNode = cand;
                                producedKey = cand.item;
                                bestStep = probeAmt;
                                bestSnap = new Snapshot(this);
                                if (probeAmt >= splitRemaining) break;
                                probeAmt = Math.min(splitRemaining, probeAmt * 2);
                            } else {
                                break;
                            }
                        }
                        bestSnap.restore(this);
                        want = Math.min(splitRemaining, stock.getOrDefault(producedKey, 0));
                    }
                    int curHave = stock.getOrDefault(producedKey, 0);
                    int take = Math.min(want, curHave);
                    if (take <= 0) {
                        minSnap.restore(this);
                        continue;
                    }
                    stock.put(producedKey, curHave - take);
                    consumedForStage.merge(producedKey, take, Integer::sum);
                    reservedForStage.merge(producedKey, take, Integer::sum);
                    splitNodes.add(chosenNode);
                    if (firstSplitKey == null) firstSplitKey = producedKey;
                    splitRemaining -= take;
                }
                if (splitRemaining <= 0 && !splitNodes.isEmpty()) {
                    return new RecipeTreeNode(
                            firstSplitKey != null ? firstSplitKey : firstOrPlaceholder(spec),
                            totalRequired, takenFromStock, totalRequired - takenFromStock,
                            splitNodes.get(0).recipe, splitNodes.get(0).station,
                            splitNodes.stream().mapToInt(n -> n.batches).sum(),
                            false, false,
                            splitNodes.get(0).statusNote, splitNodes);
                }
                splitOuter.restore(this);
            }

            recordFailure(depth, new ProductionPlan.MissingRequirement(
                    firstOrPlaceholder(spec), remaining,
                    RtsI18n.tr("gtnhrts.plan.insufficient_material", "Insufficient base material or missing intermediate machine")));
            return null;
        }

        RecipeTreeNode buildDiagnosticTree(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting) {
            return buildDiagnosticTree(target, neededCount, depth, visiting, false, new LinkedHashMap<>(this.stock));
        }

        RecipeTreeNode buildDiagnosticTree(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting,
                                           boolean asCatalyst, Map<ItemKey, Integer> diagStock) {
            int have = takeOrCountDiagnosticStock(diagStock, target, neededCount, depth > 0 && !asCatalyst, asCatalyst);
            if (depth > 0 && have >= neededCount) {
                return RecipeTreeNode.fromStock(target, neededCount, asCatalyst);
            }
            if (depth >= 7 || matchesAnyVisiting(target, visiting)) {
                return RecipeTreeNode.missingLeaf(target, neededCount, have, asCatalyst,
                        asCatalyst
                                ? RtsI18n.tr("gtnhrts.plan.missing_tool_short", "Missing tool/catalyst")
                                : RtsI18n.trf("gtnhrts.plan.missing_amt", "Missing %d", Math.max(0, neededCount - have)));
            }
            List<RecipeStep> candidates = recipeSource.findRecipesProducing(target);
            if (candidates == null || candidates.isEmpty()) {
                return RecipeTreeNode.missingLeaf(target, neededCount, have, asCatalyst,
                        asCatalyst
                                ? RtsI18n.tr("gtnhrts.plan.missing_tool_short", "Missing tool/catalyst")
                                : RtsI18n.trf("gtnhrts.plan.need_have", "Need %d (have %d)", neededCount, have));
            }

            int toProduce = depth == 0 ? neededCount : Math.max(1, neededCount - have);
            String pinned = lookupPinned(target);
            List<CandidateOption> nonCycle = new ArrayList<>();
            List<CandidateOption> cycleFallback = new ArrayList<>();
            for (RecipeStep s : candidates) {
                if (!matchesTargetOrToolFamily(s.primaryOutput, target)) continue;
                int rd = reachability != null ? reachability.getRecipeDepth(s) : 0;
                int estBatches = (toProduce + s.primaryOutputCount - 1) / s.primaryOutputCount;
                CandidateOption opt = new CandidateOption(
                        s, findBestStationFor(s),
                        scoreDiagnosticStockReadiness(s, estBatches, diagStock),
                        rd >= 0 ? rd : 999);
                if (hasImmediateCycleInput(s, estBatches, visiting)) {
                    cycleFallback.add(opt);
                } else {
                    nonCycle.add(opt);
                }
            }
            List<CandidateOption> all = !nonCycle.isEmpty() ? nonCycle : cycleFallback;
            if (all.isEmpty()) {
                return RecipeTreeNode.missingLeaf(target, neededCount, have, asCatalyst,
                        asCatalyst
                                ? RtsI18n.tr("gtnhrts.plan.missing_tool_short", "Missing tool/catalyst")
                                : RtsI18n.trf("gtnhrts.plan.need_have", "Need %d (have %d)", neededCount, have));
            }

            // Stop at canonical base stock materials (e.g. Iron Ingot, Brass Ingot, Bronze Ingot, Redstone, Logs, Cobblestone)
            // when depth > 0, NOT explicitly pinned, and NONE of their non-recycle synthesis inputs exist in stock — so plates/wires/casings
            // drill cleanly down to missing Ingots instead of turning Brass Ingot into 90x Brass Nuggets or 1x Brass Block!
            if (depth > 0 && !asCatalyst && (pinned == null || pinned.isEmpty()) && isCanonicalBaseMaterial(target)) {
                boolean hasStockBackedSynthesis = false;
                for (CandidateOption o : all) {
                    if (o.recipe.isRecycle || isTrivialStorageUnpackOrNuggetRecipe(o.recipe)) continue;
                    boolean stOk = o.station != null
                            || o.recipe.kind == RecipeStep.Kind.CRAFTING_2X2
                            || o.recipe.kind == RecipeStep.Kind.CHISEL;
                    if (stOk && (o.reachDepth < 999 || o.stockReadiness >= 60)) {
                        hasStockBackedSynthesis = true;
                        break;
                    }
                }
                if (!hasStockBackedSynthesis) {
                    return RecipeTreeNode.missingLeaf(target, neededCount, have, false,
                            RtsI18n.trf("gtnhrts.plan.need_have", "Need %d (have %d)", neededCount, have));
                }
            }

            // Bug #19: In diagnostic tree, user-pinned recipe ALWAYS ranks first (even if its station or inputs are missing!),
            // followed by ready-input machine recipes (missing station) and real crafting/machine synthesis.
            all.sort(Comparator
                    .comparingInt((CandidateOption o) -> PinnedRecipeSpec.matchRank(o.recipe, pinned))
                    .thenComparingInt(o -> o.recipe.isRecycle ? 1 : 0)
                    .thenComparingInt(o -> (o.reachDepth >= 999 && o.stockReadiness == 0
                            && isTrivialStorageUnpackOrNuggetRecipe(o.recipe)) ? 1 : 0)
                    .thenComparingInt(o -> ((o.station != null
                            || o.recipe.kind == RecipeStep.Kind.CRAFTING_2X2
                            || o.recipe.kind == RecipeStep.Kind.CHISEL) && o.reachDepth < 999)
                            ? 0 : ((o.stockReadiness >= 140) ? 1 : 2))
                    .thenComparingInt(o -> (o.station != null || o.recipe.kind == RecipeStep.Kind.CRAFTING_2X2 || o.recipe.kind == RecipeStep.Kind.CHISEL) ? 0 : 1)
                    .thenComparingInt(o -> o.reachDepth < 999 ? 0 : 1)
                    .thenComparingInt(o -> effectiveDepth(o) * 100 - o.stockReadiness)
                    .thenComparingInt(o -> kindPriority(o.recipe.kind))
                    .thenComparingInt(o -> o.recipe.minTier)
                    .thenComparingDouble(o -> o.recipe.consumedInputsPerOutput()));

            CandidateOption best = all.get(0);
            RecipeStep recipe = best.recipe;
            boolean stationMissing = best.station == null && recipe.kind != RecipeStep.Kind.CRAFTING_2X2 && recipe.kind != RecipeStep.Kind.CHISEL;
            int batches = (toProduce + recipe.primaryOutputCount - 1) / recipe.primaryOutputCount;

            List<RecipeTreeNode> children = new ArrayList<>();
            boolean anyChildMissing = false;
            visiting.add(target);
            try {
                for (IngredientSpec spec : recipe.inputs) {
                    if (spec.isProgrammedCircuit) continue;
                    ItemKey rep = firstOrPlaceholder(spec);
                    if (spec.nonConsumed) {
                        ItemKey existing = findExistingAlternativeInMap(spec, diagStock);
                        if (existing != null) {
                            children.add(RecipeTreeNode.fromStock(existing, 1, true));
                        } else {
                            // Recursively expand missing patterns/stencils/casts/tools to reveal actual missing materials!
                            RecipeTreeNode toolDiag = null;
                            ItemKey bestToolAlt = selectDiagnosticAlternative(spec, 1, visiting, diagStock, true);
                            if (bestToolAlt != null) {
                                List<RecipeStep> altRecs = recipeSource.findRecipesProducing(bestToolAlt);
                                if (altRecs != null && !altRecs.isEmpty()) {
                                    toolDiag = buildDiagnosticTree(bestToolAlt, 1, depth + 1, visiting, true, diagStock);
                                }
                            }
                            if (toolDiag == null) {
                                toolDiag = RecipeTreeNode.missingLeaf(rep, 1, 0, true,
                                        RtsI18n.tr("gtnhrts.plan.missing_tool_short", "Missing tool/catalyst"));
                            }
                            if (toolDiag.missing) anyChildMissing = true;
                            children.add(toolDiag);
                        }
                    } else {
                        int req = spec.count * batches;
                        ConsumedStockMatch matched = consumeAnySpecFromDiagnosticStock(spec, req, visiting, diagStock);
                        if (matched.taken >= req) {
                            children.add(RecipeTreeNode.fromStock(
                                    matched.lastKey != null ? matched.lastKey : rep, req, false));
                        } else {
                            int remReq = req - matched.taken;
                            ItemKey chosenAlt = selectDiagnosticAlternative(spec, remReq, visiting, diagStock, false);
                            RecipeTreeNode child = buildDiagnosticTree(
                                    chosenAlt != null ? chosenAlt : rep, remReq, depth + 1, visiting, false, diagStock);
                            if (matched.taken > 0) {
                                child = new RecipeTreeNode(
                                        child.item, req, matched.taken + child.fromStockCount, child.craftedCount,
                                        child.recipe, child.station, child.batches, child.catalyst, child.missing,
                                        child.statusNote, child.children);
                            }
                            if (child.missing) anyChildMissing = true;
                            children.add(child);
                        }
                    }
                }
            } finally {
                visiting.remove(target);
            }

            // Credit surplus produced by multi-output batches (e.g. 1 Log -> 4 Planks when only 2 needed) into diagStock
            int producedTotal = batches * recipe.primaryOutputCount;
            if (!asCatalyst && !stationMissing && !anyChildMissing && producedTotal > toProduce) {
                diagStock.merge(recipe.primaryOutput, producedTotal - toProduce, Integer::sum);
            }

            String note = stationMissing
                    ? RtsI18n.trf("gtnhrts.plan.missing_station_short", "Missing: %s", RtsI18n.machineName(recipe.machineId))
                            + (recipe.requiredHeat > 0 ? " (" + recipe.requiredHeat + "K)" : "")
                            + (recipe.requiresCleanroom ? " [" + RtsI18n.tr("gtnhrts.cleanroom_short", "CR") + "]" : "")
                    : ((best.station != null ? best.station.displayName : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2")) + " x" + batches);
            return new RecipeTreeNode(
                    recipe.primaryOutput, neededCount, Math.min(have, neededCount), producedTotal,
                    recipe, best.station, batches, asCatalyst, stationMissing || anyChildMissing, note, children);
        }

        private static final class ConsumedStockMatch {
            final int taken;
            final ItemKey lastKey;
            ConsumedStockMatch(int taken, ItemKey lastKey) {
                this.taken = taken;
                this.lastKey = lastKey;
            }
        }

        private int takeOrCountDiagnosticStock(Map<ItemKey, Integer> diagStock, ItemKey target, int needed,
                                               boolean deduct, boolean asCatalyst) {
            if (diagStock == null || target == null) return 0;
            int rem = Math.max(0, needed);
            int totalAvail = 0;
            for (Map.Entry<ItemKey, Integer> e : diagStock.entrySet()) {
                int v = e.getValue() != null ? e.getValue() : 0;
                if (v <= 0 || !e.getKey().matches(target)) continue;
                int reserve = (!asCatalyst && isReservedTool(e.getKey())) ? 1 : 0;
                int avail = Math.max(0, v - reserve);
                if (avail <= 0) continue;
                totalAvail += avail;
                if (deduct && rem > 0) {
                    int take = Math.min(avail, rem);
                    e.setValue(v - take);
                    rem -= take;
                }
            }
            return totalAvail;
        }

        private ConsumedStockMatch consumeAnySpecFromDiagnosticStock(IngredientSpec spec, int needed,
                                                                     Set<ItemKey> visiting,
                                                                     Map<ItemKey, Integer> diagStock) {
            int rem = needed;
            ItemKey lastKey = null;
            for (ItemKey alt : spec.alternatives) {
                if (rem <= 0) break;
                for (Map.Entry<ItemKey, Integer> e : diagStock.entrySet()) {
                    int v = e.getValue() != null ? e.getValue() : 0;
                    if (v <= 0 || !e.getKey().matches(alt) || matchesAnyVisiting(e.getKey(), visiting)) continue;
                    int reserve = isReservedTool(e.getKey()) ? 1 : 0;
                    int avail = Math.max(0, v - reserve);
                    if (avail <= 0) continue;
                    int take = Math.min(avail, rem);
                    e.setValue(v - take);
                    lastKey = e.getKey();
                    rem -= take;
                    if (rem <= 0) break;
                }
            }
            return new ConsumedStockMatch(needed - rem, lastKey);
        }

        private ItemKey findExistingAlternativeInMap(IngredientSpec spec, Map<ItemKey, Integer> map) {
            for (ItemKey alt : spec.alternatives) {
                for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
                    if (e.getValue() != null && e.getValue() > 0 && e.getKey().matches(alt)) {
                        return e.getKey();
                    }
                }
            }
            return null;
        }

        private ItemKey selectDiagnosticAlternative(IngredientSpec spec, int needed, Set<ItemKey> visiting,
                                                    Map<ItemKey, Integer> diagStock, boolean forTool) {
            if (spec == null || spec.alternatives.isEmpty()) return null;
            if (spec.alternatives.size() == 1) return spec.alternatives.get(0);
            ItemKey best = null;
            int bestScore = Integer.MIN_VALUE;
            for (ItemKey alt : spec.alternatives) {
                if (alt == null || matchesAnyVisiting(alt, visiting)) continue;
                int score = hasDirectPin(alt) ? 50000 : 0;
                if (reachability != null && reachability.isReachable(alt)) {
                    score += 10000 - Math.min(500, reachability.getDepth(alt) * 10);
                }
                List<RecipeStep> recs = recipeSource.findRecipesProducing(alt);
                if (recs != null && !recs.isEmpty()) {
                    score += 500;
                    boolean hasAvailableStation = false;
                    int maxReadiness = 0;
                    for (RecipeStep r : recs) {
                        if (r.isRecycle || !matchesTargetOrToolFamily(r.primaryOutput, alt)) continue;
                        int estB = Math.max(1, (needed + r.primaryOutputCount - 1) / r.primaryOutputCount);
                        if (hasImmediateCycleInput(r, estB, visiting)) continue;
                        if (findBestStationFor(r) != null
                                || r.kind == RecipeStep.Kind.CRAFTING_2X2
                                || r.kind == RecipeStep.Kind.CHISEL) {
                            hasAvailableStation = true;
                        }
                        int sr = scoreDiagnosticStockReadiness(r, estB, diagStock);
                        if (sr > maxReadiness) maxReadiness = sr;
                    }
                    if (hasAvailableStation) score += 2000;
                    score += maxReadiness;
                }
                String reg = alt.registryId != null ? alt.registryId.toLowerCase(java.util.Locale.ROOT) : "";
                if (forTool && reg.contains("metatool")) score += 400;
                else if (reg.startsWith("gregtech:") || reg.startsWith("minecraft:")) score += 150;
                if (score > bestScore) {
                    bestScore = score;
                    best = alt;
                }
            }
            return best != null ? best : spec.alternatives.get(0);
        }

        private int scoreDiagnosticStockReadiness(RecipeStep recipe, int batches, Map<ItemKey, Integer> diagStock) {
            int safeBatches = Math.max(1, batches);
            int totalSpecs = 0;
            int scoreSum = 0;
            int missingTools = 0;
            for (IngredientSpec spec : recipe.inputs) {
                if (spec.isProgrammedCircuit) continue;
                totalSpecs++;
                if (spec.nonConsumed) {
                    if (findExistingAlternativeInMap(spec, diagStock) != null) {
                        scoreSum += 140;
                    } else {
                        missingTools++;
                    }
                } else {
                    int reqTotal = Math.max(1, spec.count * safeBatches);
                    int have = 0;
                    for (ItemKey alt : spec.alternatives) {
                        for (Map.Entry<ItemKey, Integer> e : diagStock.entrySet()) {
                            if (e.getValue() != null && e.getValue() > 0 && e.getKey().matches(alt)) {
                                have += e.getValue();
                            }
                        }
                        if (have >= reqTotal) break;
                    }
                    if (have >= reqTotal) scoreSum += 220;
                    else if (have > 0) scoreSum += 60 + (int) (100L * Math.min(have, reqTotal) / reqTotal);
                }
            }
            if (recipe.kind == RecipeStep.Kind.PASSIVE_LINE) return 400;
            if (totalSpecs == 0) return 0;
            return (scoreSum / totalSpecs) - missingTools * 35;
        }

        private ItemKey findExistingAlternative(IngredientSpec spec) {
            for (ItemKey alt : spec.alternatives) {
                for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                    if (e.getValue() > 0 && e.getKey().matches(alt)) {
                        return e.getKey();
                    }
                }
            }
            return null;
        }

        /**
         * Attempts to synthesize a missing non-consumed GT tool, mold, or laser lens from raw stock.
         * Deduplicates identical ItemKeys and tries GT metatools / cheap items first.
         */
        private ProducedAlt tryProduceToolOrCatalyst(IngredientSpec spec, int depth, Set<ItemKey> visiting) {
            List<ItemKey> ordered = new ArrayList<>(spec.alternatives);
            if (reachability != null) {
                ordered.removeIf(alt -> !reachability.isReachable(alt));
            }
            ordered.sort(Comparator
                    .comparingInt((ItemKey k) -> hasDirectPin(k) ? 0 : 1)
                    .thenComparingInt(k -> k.registryId.contains("metatool") ? 0 : 1)
                    .thenComparingInt(k -> reachability != null ? reachability.getDepth(k) : 0));
            int tried = 0;
            for (ItemKey alt : ordered) {
                if (tried++ >= 6) break;
                Snapshot snap = new Snapshot(this);
                RecipeTreeNode node = produce(alt, 1, depth, visiting);
                if (node != null) {
                    return new ProducedAlt(node.item, node);
                }
                snap.restore(this);
                if (searchNodes > MAX_SEARCH_NODES) break;
            }
            return null;
        }

        private WorldStation findBestStationFor(RecipeStep step) {
            if (step.kind == RecipeStep.Kind.CRAFTING_2X2) {
                return StationSelectionPolicy.selectCrafting2x2Station(stations, origin);
            }

            int fluidInCount = countDistinctFluidInputs(step);
            int fluidOutCount = countDistinctFluidOutputs(step);
            int itemInCount = countDistinctItemInputs(step);
            int itemOutCount = countDistinctItemOutputs(step);

            WorldStation best = null;
            for (WorldStation s : stations) {
                if (!s.supportsMachine(step.machineId, step.minTier, step.requiredHeat, step.requiresCleanroom)) {
                    continue;
                }
                if (!s.supportsCircuit(step.requiredCircuit)) {
                    continue;
                }
                // Enforce physical fluid/item slot capacity constraints!
                if (s.type == StationType.GT_SINGLEBLOCK) {
                    if (fluidInCount > 1 || fluidOutCount > 1) {
                        continue; // Singleblocks only have 1 input fluid tank and 1 output fluid tank
                    }
                    // Bug #125: Singleblock item input slot cap (e.g. 6-slot HV Mixer cannot run 7-input Energetic Alloy recipe!)
                    if (itemInCount > s.getItemInputSlots()) {
                        continue;
                    }
                    // Bug #97b: LV/MV 1-slot Macerator can NEVER emit mOutputs[1+] byproducts!
                    if (!step.primaryOutput.isFluid() && step.primaryOutputSlotIndex >= s.getItemOutputSlots()) {
                        continue;
                    }
                } else if (s.type == StationType.GT_MULTIBLOCK) {
                    if (fluidInCount > s.getInputFluidTankCapacity() || fluidOutCount > s.outputHatches.size()) {
                        continue;
                    }
                    if ((itemInCount > 0 || step.requiredCircuit >= 0) && s.inputBuses.isEmpty()) continue;
                    if (itemOutCount > 0 && s.outputBuses.isEmpty()) continue;
                }

                if (best == null) {
                    best = s;
                } else if (isBetterStation(s, best, step)) {
                    best = s;
                }
            }
            return best;
        }

        private boolean isBetterStation(WorldStation cand, WorldStation best, RecipeStep step) {
            // 0. For crafting stations, only let Tinkers' Crafting Station beat a closer Vanilla Crafting Table
            //    when within <= 10 blocks distance difference!
            if (cand.type == StationType.CRAFTING_STATION && best.type == StationType.CRAFTING_STATION) {
                return StationSelectionPolicy.isBetterCrafting3x3Station(cand, best, origin);
            }
            // 1. Always prefer newer, faster machine tier/class (Multi-Smelter/Steam Oven > IV > EV > HV > MV > LV
            //    > High-Pressure Steel Steam > Bronze Steam > Vanilla Furnace) so old slow machines are immediately retired!
            int candRank = cand.getMachineSpeedRank();
            int bestRank = best.getMachineSpeedRank();
            if (candRank != bestRank) {
                return candRank > bestRank;
            }
            // 2. At equal speed rank, prefer singleblock over multiblock for simple recipes (fewer hatches to walk!)
            boolean candSingle = cand.type == StationType.GT_SINGLEBLOCK;
            boolean bestSingle = best.type == StationType.GT_SINGLEBLOCK;
            if (candSingle != bestSingle) {
                return candSingle;
            }
            // 3. Prefer configured circuit match
            boolean curCircuitMatch = step.requiredCircuit >= 0 && cand.configuredCircuit == step.requiredCircuit;
            boolean bestCircuitMatch = step.requiredCircuit >= 0 && best.configuredCircuit == step.requiredCircuit;
            if (curCircuitMatch != bestCircuitMatch) {
                return curCircuitMatch;
            }
            // 4. Prefer higher voltage tier (faster overclocking!)
            if (cand.tier != best.tier) {
                return cand.tier > best.tier;
            }
            if (cand.heatCapacity != best.heatCapacity) {
                return cand.heatCapacity > best.heatCapacity;
            }
            return origin != null && cand.pos.distSq(origin) < best.pos.distSq(origin) - 1e-6D;
        }

        private static int effectiveDepth(CandidateOption opt) {
            int rd = opt.reachDepth;
            // Bug #18: ReachabilityMap.getRecipeDepth() returns >= 1 (never 0!).
            // A tiny partial-stock leftover (e.g. 1x Bronze Dust when needing 32x) gives Horn-SAT depth=1
            // even though we still must grind/mix the shortfall — bump when stockReadiness < 140 so
            // direct Alloy Smelter (ready ingots, stockReadiness >= 140) decisively beats Dust->Furnace!
            if (rd <= 1 && opt.stockReadiness < 140) {
                rd = rd + 1;
            }
            if (opt.recipe.isMachineRecipe()) return rd;
            // Bug #2: Chisel is a direct 1-click conversion; do not penalize it behind Stone->Hammer loops.
            if (opt.recipe.kind == RecipeStep.Kind.CHISEL) return rd;
            // Prefer GT machines (e.g. GT Extruder / Fluid Solidifier / Alloy Smelter / LV Centrifuge) over Tinkers' Smeltery/Casting or Cauldron
            if (opt.recipe.isTinkersSmelteryRecipe()) return rd + 2;
            return rd + 1;
        }

        private static boolean matchesAnyVisiting(ItemKey key, Set<ItemKey> visiting) {
            if (key == null || visiting == null || visiting.isEmpty()) return false;
            for (ItemKey v : visiting) {
                if (v == null) continue;
                if (key.equals(v)) return true;
                // Only block when a concrete key is covered by a visiting wildcard/exact target;
                // NEVER treat a wildcard ingredient (e.g. TConstruct:pickaxeHead@*) as a cycle just because
                // a concrete sibling (TConstruct:pickaxeHead@2) is in visiting (stoneHead@1 is still valid!).
                if (key.meta != ItemKey.WILDCARD_META && key.matches(v)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Returns true if {@code step} has a consumed ingredient whose alternatives are ALL on the active
         * recursion stack ({@code visiting}) — pruning BOTH recursive cycles (Iron Plate -> Iron Ingot -> Iron Plate)
         * AND stock-backed self-loops (Bug #2: Cobblestone -> Hammer+Stone -> Furnace(Cobblestone from stock)).
         */
        private boolean hasImmediateCycleInput(RecipeStep step, int estBatches, Set<ItemKey> visiting) {
            if (visiting == null || visiting.isEmpty()) return false;
            for (IngredientSpec spec : step.inputs) {
                if (spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) continue;
                boolean allVisiting = true;
                for (ItemKey alt : spec.alternatives) {
                    if (!matchesAnyVisiting(alt, visiting)) {
                        allVisiting = false;
                        break;
                    }
                }
                if (allVisiting) return true;
            }
            return false;
        }

        /**
         * Yield-first penalty when materials are sufficiently available:
         * strongly prefers higher material yield (lower consumed inputs per output, plus small byproduct bonus),
         * e.g. Bender 1:1 (+90) beats Forge Hammer 1.5:1 (+135) and Crafting Table 2:1 (+180), while bounded
         * so it never prefers an unreachable or deeply convoluted route over an abundant direct route.
         * Out-of-stock storage-block/chisel unpacking recipes (1x Block -> 9x Ingot) never receive a fake yield bonus
         * and are penalized behind primary smelting/synthesis routes.
         */
        private static int yieldPenalty(CandidateOption opt) {
            if (opt == null || opt.recipe == null) return 0;
            double costPerOut = Math.min(8.0, Math.max(0.0, opt.recipe.consumedInputsPerOutput()));
            // Tinkers' Smeltery/Casting conversions (e.g. 1000mB molten glass -> 1 Clear Glass) are 1:1 volume casts,
            // NOT 1000/144=6.94x waste — cap costPerOut so having 5000/5000mB stock never penalizes casting (#66)!
            if (opt.recipe.isTinkersSmelteryRecipe()) {
                costPerOut = Math.min(1.5, costPerOut);
            }
            // Bug #18 / #19: Alloy Smelter stoichiometric multi-input recipes (e.g. 1 Copper + 4 Redstone -> 1 Red Alloy)
            // are direct alloying, NOT material waste — cap costPerOut and give direct Alloy Smelter priority over
            // grinding ingots to dust + mixing + furnace!
            int alloyBonus = 0;
            if ("gt.recipe.alloysmelter".equals(opt.recipe.machineId)) {
                costPerOut = Math.min(1.5, costPerOut);
                alloyBonus = 30;
            }
            int rodBonus = 0;
            boolean isRodOut = RodPriorityPolicy.isRodTypeTarget(opt.recipe.primaryOutput);
            if (isRodOut && "gt.recipe.extruder".equals(opt.recipe.machineId)) {
                rodBonus = 60;
            }
            int unpackPenalty = 0;
            if (opt.stockReadiness < 200 && isStorageBlockUnpack(opt.recipe)) {
                costPerOut = Math.max(1.0, costPerOut);
                unpackPenalty = 240;
            }
            int byproductBonus = (isRodOut && "gt.recipe.lathe".equals(opt.recipe.machineId))
                    ? 0
                    : Math.min(24, opt.recipe.extraOutputs.size() * 8);
            // Apply stronger yield-first weighting only for normal-ratio recipes when stock is ready,
            // so higher stockReadiness never makes (-stockReadiness + yieldPenalty) worse!
            double weight = (opt.stockReadiness >= 140 && costPerOut <= 2.5) ? 90.0 : 40.0;
            return (int) Math.round(costPerOut * weight) - byproductBonus - alloyBonus - rodBonus + unpackPenalty;
        }

        private static boolean isStorageBlockUnpack(RecipeStep recipe) {
            if (recipe == null || recipe.primaryOutputCount < 4) return false;
            int consumedInputs = 0;
            IngredientSpec single = null;
            for (IngredientSpec sp : recipe.inputs) {
                if (sp.isProgrammedCircuit || sp.nonConsumed) continue;
                consumedInputs += Math.max(1, sp.count);
                single = sp;
            }
            if (consumedInputs != 1 || single == null || single.alternatives.isEmpty()) return false;
            ItemKey in = single.alternatives.get(0);
            if (in.isFluid() || in.isSmelteryFluid()) return false;
            String id = in.registryId != null ? in.registryId.toLowerCase(java.util.Locale.ROOT) : "";
            String dn = in.displayName != null ? in.displayName.toLowerCase(java.util.Locale.ROOT) : "";
            if (id.contains("chisel") || id.contains("block") || id.contains("storage") || id.contains("compressed")
                    || dn.contains("block") || dn.contains("块") || dn.contains("砖块")) {
                return true;
            }
            for (String tag : in.oreTags) {
                if (tag != null && tag.startsWith("block")) return true;
            }
            return false;
        }

        private static List<CandidateOption> selectDiverseCandidates(List<CandidateOption> sorted, int maxTotal, int maxPerMachine) {
            if (sorted.size() <= maxTotal) {
                return sorted;
            }
            // Round-robin across distinct machine groups so every available machine/crafting station gets fair early trials
            // while still utilizing the entire maxTotal budget (e.g. Electrolyzer gets all remaining slots after Crafting Table).
            Map<String, List<CandidateOption>> buckets = new LinkedHashMap<>();
            for (CandidateOption opt : sorted) {
                String mKey = opt.recipe.machineId + ":" + opt.recipe.kind;
                buckets.computeIfAbsent(mKey, k -> new ArrayList<>()).add(opt);
            }
            List<CandidateOption> selected = new ArrayList<>(maxTotal);
            int round = 0;
            while (selected.size() < maxTotal) {
                boolean addedAny = false;
                for (List<CandidateOption> bucket : buckets.values()) {
                    if (round < bucket.size()) {
                        selected.add(bucket.get(round));
                        addedAny = true;
                        if (selected.size() >= maxTotal) break;
                    }
                }
                if (!addedAny) break;
                round++;
            }
            return selected;
        }

        private static int countCellItemInputs(RecipeStep step) {
            int c = 0;
            for (IngredientSpec in : step.inputs) {
                if (in.isProgrammedCircuit || in.alternatives.isEmpty()) continue;
                ItemKey k = in.alternatives.get(0);
                if (!k.isFluid()) {
                    if (k.registryId != null && k.registryId.contains("#fluid=")) {
                        c++;
                        continue;
                    }
                    boolean hasCellOre = false;
                    for (String tag : k.oreTags) {
                        if (tag != null && tag.startsWith("cell") && !tag.equalsIgnoreCase("cellEmpty")) {
                            hasCellOre = true;
                            break;
                        }
                    }
                    if (hasCellOre) {
                        c++;
                        continue;
                    }
                    String name = k.displayName != null ? k.displayName.toLowerCase() : "";
                    if ((name.endsWith(" cell") || name.contains("cell ")) && !name.contains("empty")) {
                        c++;
                    }
                }
            }
            return c;
        }

        private static int countDistinctFluidInputs(RecipeStep step) {
            int c = 0;
            for (IngredientSpec in : step.inputs) {
                if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && in.alternatives.get(0).isFluid()) {
                    c++;
                }
            }
            return c;
        }

        private static int countDistinctFluidOutputs(RecipeStep step) {
            if (step.actualFluidOutputSlots >= 0) {
                return step.actualFluidOutputSlots;
            }
            int c = step.primaryOutput.isFluid() ? 1 : 0;
            for (RecipeStep.ItemAmount ex : step.extraOutputs) {
                if (ex.item.isFluid()) c++;
            }
            return c;
        }

        private static int countDistinctItemInputs(RecipeStep step) {
            int c = 0;
            for (IngredientSpec in : step.inputs) {
                if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && !in.alternatives.get(0).isFluid()) {
                    c++;
                }
            }
            return c;
        }

        private static int countDistinctItemOutputs(RecipeStep step) {
            int c = step.primaryOutput.isFluid() ? 0 : 1;
            for (RecipeStep.ItemAmount ex : step.extraOutputs) {
                if (!ex.item.isFluid()) c++;
            }
            return c;
        }

        private void recordFailure(int depth, ProductionPlan.MissingRequirement req) {
            if (depth >= deepestFailureDepth) {
                deepestFailureDepth = depth;
                deepestFailure = req;
            }
            if (bestMissing.isEmpty() || bestMissing.size() > 3) {
                bestMissing = new ArrayList<>();
                bestMissing.add(req);
            } else {
                for (ProductionPlan.MissingRequirement existing : bestMissing) {
                    if (existing.item.equals(req.item)) return;
                }
                bestMissing.add(req);
            }
        }

        private String lookupPinned(ItemKey target) {
            return ProductionQueue.lookupPinnedValue(pinnedRecipes, target);
        }

        private boolean hasDirectPin(ItemKey alt) {
            return ProductionQueue.hasDirectPinForAlternative(pinnedRecipes, alt);
        }

        private static boolean matchesPinned(RecipeStep step, String pinned) {
            return PinnedRecipeSpec.matchesPinned(step, pinned);
        }

        private static int kindPriority(RecipeStep.Kind kind) {
            switch (kind) {
                case GT_MACHINE:
                    return 0;
                case SMELTING:
                    return 1;
                case CRAFTING_2X2:
                    return 2;
                case TIC_STENCIL:
                case TIC_PART_BUILDER:
                case TIC_TOOL_ASSEMBLY:
                case TIC_SMELTERY_MELT:
                case TIC_SMELTERY_ALLOY:
                case TIC_CASTING_TABLE:
                case TIC_CASTING_BASIN:
                case CAULDRON_WASH:
                case WATER_FILL:
                case CHISEL:
                    return 2;
                case CRAFTING_3X3:
                    return 3;
                default:
                    return 4;
            }
        }

        private static ItemKey firstOrPlaceholder(IngredientSpec spec) {
            return spec.alternatives.isEmpty() ? ItemKey.of("unknown:" + spec.label) : spec.alternatives.get(0);
        }
    }

    private static final class ProducedAlt {
        final ItemKey item;
        final RecipeTreeNode node;

        ProducedAlt(ItemKey item, RecipeTreeNode node) {
            this.item = item;
            this.node = node;
        }
    }

    private static final class CandidateOption {
        final RecipeStep recipe;
        final WorldStation station;
        final int stockReadiness;
        final int reachDepth;

        CandidateOption(RecipeStep recipe, WorldStation station, int stockReadiness, int reachDepth) {
            this.recipe = recipe;
            this.station = station;
            this.stockReadiness = stockReadiness;
            this.reachDepth = reachDepth;
        }
    }

    /**
     * Collects and aggregates the true leaf bottlenecks (missing base materials, non-craftable tools/catalysts,
     * and missing required machines) from a diagnostic {@link RecipeTreeNode}, summing identical base-material
     * shortfalls across all branches so intermediate items like Plates/Wires never mask missing Ingots!
     */
    public static List<ProductionPlan.MissingRequirement> collectLeafMissingRequirements(RecipeTreeNode root) {
        if (root == null || !root.missing) {
            return Collections.emptyList();
        }
        Map<String, LeafMissingAcc> aggregated = new LinkedHashMap<>();
        collectLeafMissingRecursive(root, aggregated);
        if (aggregated.isEmpty()) {
            return Collections.emptyList();
        }
        List<ProductionPlan.MissingRequirement> out = new ArrayList<>(aggregated.size());
        for (LeafMissingAcc acc : aggregated.values()) {
            out.add(new ProductionPlan.MissingRequirement(acc.item, acc.missingCount, acc.reason));
        }
        return out;
    }

    private static final class LeafMissingAcc {
        final ItemKey item;
        int missingCount;
        final String reason;
        final boolean isCatalystOrStation;

        LeafMissingAcc(ItemKey item, int missingCount, String reason, boolean isCatalystOrStation) {
            this.item = item;
            this.missingCount = missingCount;
            this.reason = reason;
            this.isCatalystOrStation = isCatalystOrStation;
        }
    }

    private static void collectLeafMissingRecursive(RecipeTreeNode node, Map<String, LeafMissingAcc> out) {
        if (node == null || !node.missing || node.item == null) return;
        boolean nodeStationMissing = node.recipe != null
                && node.station == null
                && node.recipe.kind != RecipeStep.Kind.CRAFTING_2X2
                && node.recipe.kind != RecipeStep.Kind.CHISEL;
        boolean anyMissingChild = false;
        for (RecipeTreeNode ch : node.children) {
            if (ch != null && ch.missing) {
                anyMissingChild = true;
                break;
            }
        }

        if (nodeStationMissing) {
            String stKey = "station:" + node.item.canonicalKey() + ":" + node.statusNote;
            if (!out.containsKey(stKey)) {
                int shortfall = Math.max(1, node.requiredCount - node.fromStockCount);
                out.put(stKey, new LeafMissingAcc(node.item, shortfall, node.statusNote, true));
            }
            if (anyMissingChild) {
                for (RecipeTreeNode ch : node.children) {
                    collectLeafMissingRecursive(ch, out);
                }
            }
            return;
        }

        if (anyMissingChild) {
            for (RecipeTreeNode ch : node.children) {
                collectLeafMissingRecursive(ch, out);
            }
            return;
        }

        int shortfall = node.catalyst ? 1 : Math.max(1, node.requiredCount - node.fromStockCount);
        String key = (node.catalyst ? "cat:" : "mat:") + node.item.canonicalKey();
        LeafMissingAcc prev = out.get(key);
        if (prev == null) {
            String reason = node.statusNote != null && !node.statusNote.isEmpty()
                    ? node.statusNote
                    : RtsI18n.trf("gtnhrts.plan.missing_amt", "Missing %d", shortfall);
            out.put(key, new LeafMissingAcc(node.item, shortfall, reason, node.catalyst));
        } else if (!prev.isCatalystOrStation) {
            prev.missingCount += shortfall;
        }
    }

    private static String formatConciseMissingItem(ProductionPlan.MissingRequirement mr) {
        if (mr == null || mr.item == null) return "";
        String r = mr.reason != null ? mr.reason : "";
        boolean isMissingStation = r.startsWith("Missing:") || r.startsWith("缺少:")
                || r.startsWith("Missing station") || r.startsWith("缺少机器");
        if (isMissingStation) {
            return mr.item.displayName + " (" + r + ")";
        }
        return mr.item.displayName + " ×" + Math.max(1, mr.missingCount);
    }

    /**
     * Identifies canonical raw/smelted base materials (Ingots, Gems, Ores, Logs, Redstone, Coal, Cobblestone, etc.)
     * while NEVER matching manufactured intermediates (Plates, Double/Triple/Hot Ingots, Rods, Wires, Bolts, Rings,
     * Gears, Casings, Circuits, Tools, Nuggets, Storage Blocks).
     */
    public static boolean isCanonicalBaseMaterial(ItemKey key) {
        if (key == null || key.isFluid()) return false;
        if (key.oreTags != null && !key.oreTags.isEmpty()) {
            for (String tag : key.oreTags) {
                if (tag == null || tag.isEmpty()) continue;
                if (tag.startsWith("ingot")) {
                    if (tag.startsWith("ingotHot") || tag.startsWith("ingotDouble")
                            || tag.startsWith("ingotTriple") || tag.startsWith("ingotQuadruple")
                            || tag.startsWith("ingotQuintuple")) {
                        return false;
                    }
                    return true;
                }
                if (tag.startsWith("gem") && !tag.startsWith("gemChipped") && !tag.startsWith("gemFlawed")) {
                    return true;
                }
                if (tag.startsWith("ore") || tag.startsWith("crushed")
                        || "logWood".equals(tag) || "cobblestone".equals(tag)
                        || "sand".equals(tag) || "gravel".equals(tag)
                        || "dustRedstone".equals(tag) || "dustGlowstone".equals(tag)) {
                    return true;
                }
            }
        }
        String reg = key.registryId != null ? key.registryId.toLowerCase(java.util.Locale.ROOT) : "";
        int colon = reg.indexOf(':');
        String path = colon >= 0 ? reg.substring(colon + 1) : reg;
        String disp = key.displayName != null ? key.displayName.toLowerCase(java.util.Locale.ROOT) : "";
        String combined = path + " " + disp;

        // Manufactured shapes / hot or multi-ingots are ALWAYS intermediates, never base materials
        if (combined.contains("plate") || combined.contains("板")
                || combined.contains("hot") || combined.contains("热")
                || combined.contains("double") || combined.contains("双重")
                || combined.contains("triple") || combined.contains("三重")
                || combined.contains("quad") || combined.contains("四重")
                || combined.contains("quint") || combined.contains("五重")
                || combined.contains("rod") || combined.contains("杆") || combined.contains("stick") || combined.contains("木棍")
                || combined.contains("wire") || combined.contains("线") || combined.contains("cable")
                || combined.contains("pipe") || combined.contains("管")
                || combined.contains("bolt") || combined.contains("screw") || combined.contains("ring")
                || combined.contains("gear") || combined.contains("齿轮") || combined.contains("rotor")
                || combined.contains("foil") || combined.contains("spring")
                || combined.contains("casing") || combined.contains("frame") || combined.contains("hull")
                || combined.contains("circuit") || combined.contains("电路")
                || combined.contains("motor") || combined.contains("piston") || combined.contains("pump")
                || combined.contains("tool") || combined.contains("mold") || combined.contains("shape")
                || combined.contains("nugget") || combined.contains("粒")
                || combined.contains("tiny") || combined.contains("small")) {
            return false;
        }
        if (path.contains("ingot") || disp.endsWith(" ingot") || disp.equals("ingot") || disp.endsWith("锭")) {
            return true;
        }
        if ("minecraft:coal".equals(reg) || "minecraft:diamond".equals(reg) || "minecraft:emerald".equals(reg)
                || "minecraft:redstone".equals(reg) || "minecraft:glowstone_dust".equals(reg)
                || "minecraft:quartz".equals(reg) || "minecraft:clay_ball".equals(reg)
                || "minecraft:cobblestone".equals(reg) || "minecraft:sand".equals(reg)
                || "minecraft:gravel".equals(reg) || "minecraft:log".equals(reg) || "minecraft:log2".equals(reg)
                || "minecraft:leather".equals(reg) || "minecraft:slime_ball".equals(reg)
                || "minecraft:ender_pearl".equals(reg) || "minecraft:blaze_rod".equals(reg)) {
            return true;
        }
        return path.startsWith("ore_") || path.endsWith("_ore");
    }

    private static boolean isTrivialStorageUnpackOrNuggetRecipe(RecipeStep step) {
        if (step == null || step.isMachineRecipe()) return false;
        if (step.kind != RecipeStep.Kind.CRAFTING_2X2 && step.kind != RecipeStep.Kind.CRAFTING_3X3) return false;
        int consumedSpecs = 0;
        int totalConsumedItems = 0;
        for (IngredientSpec sp : step.inputs) {
            if (sp.isProgrammedCircuit || sp.nonConsumed) continue;
            consumedSpecs++;
            totalConsumedItems += sp.count;
        }
        if (consumedSpecs == 1 && totalConsumedItems == 1 && step.primaryOutputCount == 9) {
            return true; // 1x Storage Block -> 9x Ingots / 1x Ingot -> 9x Nuggets
        }
        if (step.primaryOutputCount == 1 && (totalConsumedItems == 9 || totalConsumedItems == 4) && consumedSpecs == 1) {
            return true; // 9x Nuggets -> 1x Ingot / 4x Small Dust -> 1x Dust
        }
        if (step.primaryOutputCount == 1 && consumedSpecs == 9 && totalConsumedItems == 9) {
                // Shaped 3x3 of 9 identical nuggets/tiny dusts -> 1 ingot/dust
                ItemKey first = step.inputs.get(0).alternatives.isEmpty() ? null : step.inputs.get(0).alternatives.get(0);
                if (first != null) {
                    boolean allSame = true;
                    for (IngredientSpec sp : step.inputs) {
                        if (sp.alternatives.isEmpty() || !sp.alternatives.get(0).matches(first)) {
                            allSame = false;
                            break;
                        }
                    }
                    if (allSame) return true;
                }
            }
            return false;
        }

    /**
     * Pure headless-testable policy prioritizing Extruder ({@code gt.recipe.extruder}) over Lathe ({@code gt.recipe.lathe}),
     * Forge Hammer, and Crafting Table (File) for all rod &amp; long-rod items ({@code stick*}, {@code stickLong*}, {@code rod*}, {@code *杆}).
     */
    public static final class RodPriorityPolicy {
        private RodPriorityPolicy() {}

        public static boolean isRodTypeTarget(ItemKey target) {
            if (target == null || target.isFluid() || target.isSmelteryFluid()) return false;
            String id = target.registryId != null ? target.registryId.toLowerCase(java.util.Locale.ROOT) : "";
            if ("minecraft:stick".equals(id) || "minecraft:blaze_rod".equals(id) || "minecraft:fishing_rod".equals(id)) {
                return false;
            }
            // Exclude GT Molds & Extruder Shapes (gregtech:gt.metaitem.01@32300..32399)
            if (("gregtech:gt.metaitem.01".equals(id) || "gregtech:gt.metaitem.02".equals(id)
                    || "gregtech:gt.metaitem.03".equals(id)) && target.meta >= 32300 && target.meta < 32400) {
                return false;
            }
            for (String tag : target.oreTags) {
                if (tag == null || tag.isEmpty()) continue;
                if ("stickWood".equals(tag) || tag.startsWith("craftingTool")) continue;
                if (tag.startsWith("stick") || tag.startsWith("rod")) {
                    return true;
                }
            }
            String dn = target.displayName != null ? target.displayName.trim().toLowerCase(java.util.Locale.ROOT) : "";
            if (dn.contains("mold") || dn.contains("shape") || dn.contains("模具") || dn.contains("fishing")) {
                return false;
            }
            if (dn.endsWith(" rod") || "rod".equals(dn) || (dn.endsWith("杆") && !dn.contains("活塞") && !dn.contains("拉杆"))) {
                return true;
            }
            return id.endsWith("_rod") || id.contains(":rod_") || id.contains(":stick_");
        }

        public static int extruderPriorityRank(boolean isRodTarget, String machineId) {
            if (!isRodTarget) return 0;
            return "gt.recipe.extruder".equals(machineId) ? 0 : 1;
        }
    }
}
