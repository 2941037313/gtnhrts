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
 * 多阶段生产链求解器：支持类似 NEI-RecipeTree 的分层树状输出、一等公民级流体合成链、
 * 多方块/EBF 炉温/超净间校验、GT 工具自动合成、按物品绑定用户指定配方以及有界搜索开销保证。
 */
public final class ProductionPlanner {
    private static final int MAX_DEPTH = 32;
    private static final int MAX_SEARCH_NODES = 60000;
    private static final long MAX_SEARCH_TIME_MS = 4500L;
    private static final int MAX_CRAFT_ALTS_PER_INGREDIENT = 24;
    private static final int MAX_CANDIDATES_PER_NODE = 300;
    /** 将消耗单一流体超过 16,000L 的多批次阶段拆分为子块，使约 24 个通用流体单元即可胜任任意规模的生产。 */
    private static final int MAX_FLUID_CHUNK_MB = 16000;
    /** 将重复的固体加工阶段合并为单次批量运行，单阶段最多合并 4 整组（256 个物品）。 */
    private static final int MAX_SOLID_CONSOLIDATED_ITEMS = 256;
    /**
     * Bug #8：单个工作台合成/接水/凿子阶段允许同时占用的最大背包输入槽位数
     * （玩家总共 36 格背包；将单阶段输入占用上限设为 18 格，可为快捷栏工具、随身背包和产物留出充裕空间，
     * 防止 32 个不可堆叠的水桶把箱子取物流程彻底卡死！）。
     */
    public static final int MAX_INVENTORY_SLOTS_PER_STAGE = 18;
    private static final int MAX_REUSABLE_CONTAINER_CHUNKS = 64;

    /**
     * 纯 Java、支持无头测试的工作站距离与并行同级分片策略：
     * <ul>
     *   <li>{@link RecipeStep.Kind#CRAFTING_2X2} 默认采用零走位的 {@code station == null}（{@code INV2X2} 背包合成），
     *       除非在距离 {@code origin} {@code <= 4} 格范围内就存在工作台站点。</li>
     *   <li>{@link RecipeStep.Kind#CRAFTING_3X3} 仅当距离差在 {@code <= 10} 格以内时，才会优先选择
     *       {@link WorldStation#isTinkersCraftingStation()} 而非更近的原版工作台。</li>
     *   <li>并行同级分片会跳过距离 {@code primaryPos} 超过 {@code > 36} 格的同级工作站，除非
     *       {@code estimatedStageDurationTicks >= 1600L}。</li>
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

    /** 若 {@code key} 是任意 GT 撬棍或铁路（Railcraft）撬棍，则返回 true（Bug #9 跨模组工具家族）。 */
    public static boolean isCrowbarKey(ItemKey key) {
        if (key == null || key.registryId == null) return false;
        if ("gregtech:gt.metatool.01".equals(key.registryId) && key.meta == 20) return true;
        return key.registryId.startsWith("Railcraft:tool.crowbar");
    }

    /** 若 {@code key} 是应当根据现有库存自动挑选最佳材质的可合成 GT 元工具或撬棍，则返回 true。 */
    public static boolean isBestMaterialToolTarget(ItemKey key) {
        if (key == null || key.registryId == null) return false;
        return isCrowbarKey(key) || key.registryId.contains("gt.metatool.");
    }

    /** 若 {@code recipeOut} 直接满足 {@code target}，或通过统一撬棍家族满足（Bug #9），则返回 true。 */
    static boolean matchesTargetOrToolFamily(ItemKey recipeOut, ItemKey target) {
        if (recipeOut == null || target == null) return false;
        if (recipeOut.matches(target)) return true;
        return isCrowbarKey(recipeOut) && isCrowbarKey(target);
    }

    /**
     * 估算 {@link ItemKey} 在 Minecraft 中的真实最大堆叠数（纯 Java 无头安全！）。
     * 满流体桶与工具的 maxStackSize=1；空桶/末影珍珠=16；普通物品=64。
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

    /** 计算某个阶段同时携带其全部消耗输入与工具所需的背包槽位总数（Bug #8）。 */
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
            // 若生产计划确实需要流体收集/转运（主产物为流体、包含流体输入，或副产物流体 >16kL），
            // 且当前手头的空流体单元数量不足，则优先自动合成一批通用流体单元！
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
        if (produceAdditional && diagTree != null && diagTree.missing && diagTree.recipe == null
                && diagTree.isLeaf() && diagTree.fromStockCount >= needed) {
            String reason = RtsI18n.zhEnf("未找到匹配的制造配方，库存已有 %d", "No matching production recipe; %d in stock",
                    diagTree.fromStockCount);
            RecipeTreeNode root = RecipeTreeNode.missingLeaf(target, needed, diagTree.fromStockCount, false, reason);
            return ProductionPlan.fail(target, count, initialCopy, Collections.emptyList(), root,
                    RtsI18n.zhEnf("无法增产 %d × %s（%s）", "Cannot produce %d additional %s (%s)", count, target.displayName, reason));
        }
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
     * 通过 FIFO 批次台账计算精确的“生产者-消费者”阶段依赖关系（{@code dependsOn}），
     * 使 {@link com.gtnhrts.execution.ProductionJob} 能够安全地让所有互不依赖的机器并行运转！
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

            // 1. 不消耗工具/催化剂的前置依赖
            for (ItemKey tool : r.requiredTools) {
                Integer prod = findToolProducer(toolProducer, tool);
                if (prod != null && prod >= 0 && prod < i) {
                    deps.add(prod);
                }
            }

            // 1b. 显式指定的生产者依赖（例如专为流体固化机拆分出的 <=1000L 精确小批量流体阶段）
            for (int explicitProd : r.explicitDeps) {
                if (explicitProd >= 0 && explicitProd < i) {
                    deps.add(explicitProd);
                }
            }

            // 2. 基于精确 plannerReservedInputs 的消耗物品与流体依赖（采用 FIFO 核算，优先扣减 explicitDeps 专属批次！）
            Map<ItemKey, Integer> reservationMap = (r.plannerReservedInputs != null && !r.plannerReservedInputs.isEmpty())
                    ? r.plannerReservedInputs : r.consumedInputs;
            for (Map.Entry<ItemKey, Integer> req : reservationMap.entrySet()) {
                int need = req.getValue();
                if (need <= 0) continue;
                ItemKey key = req.getKey();
                // 优先从显式拆分的专属批次生产者中扣减，避免动用大宗初始库存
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

            // 3. 切勿因等待通用流体单元而阻塞产液阶段的【启动】——
            //    在合成通用流体单元的同时，机器可以立即并行开机并将产出的流体暂存在内部输出储罐中；
            //    只需在最终用单元收集流体时等待通用流体单元就绪即可！

            // 4. 将本阶段的主产物与额外副产物注册为可供下游阶段消费的库存批次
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
     * 严格保持 DAG 拓扑结构的阶段合并（物料需求聚合）：
     * 将互不依赖分支上具有相同（配方, 工作站）的零散阶段合并为单次批量运行
     * （例如：8 个零散的锡板阶段 -> 1 次批量加工 132 个锡板；多个琥珀金锭阶段 -> 1 次批量加工 56 个），
     * 同时严格保证无环性、精确的生产者-消费者依赖、<=1000L 小批量流体隔离以及流体单元容量上限。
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
                // 保持快速通道的通用流体单元前置引导阶段足够精简，以便第一时间产出可用单元！
                if (a.origId < protectedBootstrapCount) continue;
                String keyA = a.mergeKey();
                for (int j = i + 1; j < n; j++) {
                    MutableMergedStage b = nodes[j];
                    if (b.removed || b.keepUnmerged) continue;
                    if (b.origId < protectedBootstrapCount) continue;
                    if (!keyA.equals(b.mergeKey())) continue;
                    if (!withinConsolidatedCapacity(a, b)) continue;
                    // 合并 DAG 中不可比的两个节点（既无 a->b 路径也无 b->a 路径）在数学上严格保证不会引入环路！
                    if (dependsTransitively(nodes, b.origId, a.origId) || dependsTransitively(nodes, a.origId, b.origId)) {
                        continue;
                    }
                    // 将节点 b 吸收合并进节点 a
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
                    // 将所有下游对 b 的依赖引用重定向到 a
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

        // 对合并后存活的节点执行 Kahn 拓扑排序（保留原始优先级顺序）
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

        // 在存活的 DAG 节点上自底向上计算关键路径耗时，使慢速长链路
        // （例如电解水制氧、EBF 高炉烧炼、化学反应器）在拓扑执行序列中优先启动！
        Map<Integer, Long> cpTicks = new LinkedHashMap<>();
        List<Integer> survivingIds = new ArrayList<>(inDegree.keySet());
        // 先通过 Kahn 算法求得拓扑序，再逆序遍历计算精确的关键路径长度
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

        // 带优先级的 Kahn 拓扑排序：
        // 1. 通用流体单元前置引导阶段最优先（origId < protectedBootstrapCount）
        // 2. 关键路径最长的阶段次优先（确保慢速的电解制氧 / EBF 高炉在 t=0 时刻立即点火！）
        // 3. 原始阶段顺序作为确定性平局决胜条件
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
            // 安全兜底：由无环性数学证明保证正常情况下绝不会触发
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
     * 将大批量慢速机器/熔炉阶段分片到多台完全对等的同级工作站（同类型、同电压等级、同配方表、同超净间/炉温），
     * 使 {@link com.gtnhrts.execution.ProductionJob} 能够让全部 N 台熔炉/机器并行运转，获得 N 倍吞吐量。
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

    /** 当同级最高等级机器达到该数量阈值时，彻底淘汰停用旧的低等级机器。 */
    public static final int ENOUGH_TOP_TIER_PEERS = 4;

    private static int peerRelativeSpeedWeight(WorldStation s, int minTier, int minRank) {
        if (s == null) return 1;
        int rank = s.getMachineSpeedRank();
        if (rank >= 100) return 8;
        if (s.tier > minTier) {
            return 1 << Math.min(4, s.tier - minTier);
        }
        if (rank >= 15 && minRank <= 10) return 2; // 高压蒸汽机器速度 = 2 倍青铜蒸汽机器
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
            // 当 totalBatches >= k 时，按速度权重分配并确保每台参与分片的同级机器至少分到 1 个批次
            int share = (int) Math.floor((double) totalBatches * weights[i] / Math.max(1, weightSum));
            if (share < 1 && totalBatches >= k) share = 1;
            alloc[i] = share;
            assigned += share;
        }
        // 修正取整误差增量（优先分配给下标靠前的高等级同级机器！）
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
                // 在电压升级过渡期允许低等级蒸汽/电力机器协助分担（但跳过已淘汰的原版熔炉 rank=1！）
                lowerAssistPeers.add(cand);
            }
        }

        if (topPeers.size() > 2) {
            topPeers.subList(1, topPeers.size())
                    .sort(Comparator.comparingDouble(s -> s.pos.distSq(st.station.pos)));
        }

        // 优先级原则：始终优先启用最高等级的机器。
        // 一旦高等级机器数量充足（>= 4 台同级机、或是 rank>=100 的 8 倍速多方块、或顶级机器已能覆盖全部批次），
        // 立即彻底停用旧的低等级机器；而在升级过渡期（例如 1 台 MV + 8 台 LV），则让它们并行协作！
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
        // 流体产出总量必须控制在 MAX_FLUID_CHUNK_MB 以内，防止可复用的通用流体单元溢出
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
        // 检查消耗输入上限（同时校验流体储罐/单元上限、固体 4 组携带上限以及背包真实槽位占用！）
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
                // O(1) Horn-SAT 剪枝：直接跳过从当前库存出发在数学上不可达的候选配方！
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
                // Bug #19：当存在不可达的回退候选配方时，切勿丢弃 missingStationHint 缺失机器提示
                // （例如：缺少合金炉，而熔炉烧炼红合金粉的回退路线又缺少红合金粉时，仍应提示缺少合金炉）！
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
            // 排序优先级（用户显式钉选配方最高优先 —— 包含 GT 工具/撬棍！其次收率优先、杆类挤压机优先、未钉选工具按现有最佳材质优先）：
            if (bestMaterialToolTarget && (pinned == null || pinned.isEmpty())) {
                // Bug #9：当未显式钉选特定材质时，自动挑选当前库存可直接合成出的最高耐久/最高等级工具材质！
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

            // 构建多样化尝试列表（每个 machineId 最多保留 10 个候选），防止同一机器上的 400 种金属变体
            // 挤占掉其他机器类型的尝试机会（例如 LCR 对比单方块，或工作台对比组装机）！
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
                        // Bug #18：按库存覆盖比例线性缩放部分库存就绪度得分，
                        // 使库存已有 10/12 金属锭的路线显著优于仅剩 2/12 残余矿粉的路线（避免无谓地把锭磨成粉）！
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
         * 快速 O(1) 一层前瞻（1-ply lookahead）：检查是否存在单步直接配方，其所需配料在当前库存中已全部备齐，
         * 可一步直接产出 {@code needed} 数量的 {@code spec}。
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
            // 多批次阶段的分块拆分检查：
            // 1. 流体体积分块（单一流体消耗量 > MAX_FLUID_CHUNK_MB）
            // 2. 背包槽位占用分块（Bug #8：例如合成 128 个水泥需要 32 个不可堆叠的粘土水桶，超过 18 格上限！）
            // 3. 可复用返还容器分波次执行（Bug #7：例如仅靠手头 1-4 个可复用空桶 + 水源循环合成 128 个水泥！）
            if (minBatches > 1 && recipe.outputChance >= 10000) {
                int maxChunkBatches = minBatches;
                boolean isReusableContainerWave = false;

                // 1) 流体单批体积上限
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

                // 2) 背包槽位容量上限（Bug #8）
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

                // 3) 可复用返还容器单波次上限（Bug #7）：
                // 若该配方会在 extraOutputs 中返还空容器（如 clayBucketFired / minecraft:bucket），
                // 且消耗可通过 WATER_FILL 水源重灌的盛水容器（如 clayBucketWater / water_bucket），
                // 则将每波次大小限制为当前实际拥有的物理桶数量，使 1-4 个桶即可循环跑完全程！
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
                        // 将分波次阶段标记为 keepUnmerged 并按序串联到上一波次之后，防止 consolidateStages
                        // 将它们重新合并到超出背包容量，同时确保上一波返还的空桶完成后才开始下一波接水！
                        int waveMainStageIdx = stages.size() - 1;
                        if (waveMainStageIdx >= stageBefore) {
                            RawStage waveMain = stages.get(waveMainStageIdx);
                            waveMain.keepUnmerged = true;
                            if (prevWaveStageIdx >= 0) {
                                // 将当前波次最早的子阶段（例如 WATER_FILL 接水阶段）挂载到 prevWaveStageIdx 之后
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

            // 对于概率产出配方（如高压釜 80%、化学浸洗机 70%、洗矿机 33%、筛选机 15-50%），
            // 适度超额投料以保证高可靠性，同时保持 expectedOutputCount = neededCount，
            // 使实际执行一旦凑够 neededCount 即可提前完成！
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

            // 识别“纯流体输入 + 不消耗催化剂”的机器配方（例如带板模/锭模的流体固化机）：
            // 严格区分 144L 熔融金属单单元精确小批次与 >1000L 大宗整桶流体池：
            // 1) 若 totalRequired <= 1000L 且不存在 >1000L 大宗流体池 -> 按 1:1 精确计量，零浪费（标记为 keepUnmerged）。
            // 2) 若 totalRequired <= 1000L 但已存在 >1000L 大宗流体池 -> 优先尝试拆分出一个专属的 <=1000L
            //    上游小批次（例如单独熔化 1 个铂锭 -> 144L 装入 1 个精确非满单元，实现 0L 贵金属浪费！）。
            // 3) 仅当从 >1000L 大宗流体池取液（或 totalRequired > 1000L）时 -> 按可整除固化的精确余量预留
            //    (maxPoured / batchFluid) * batchFluid（如 2160L -> 2880L，仅多预留 +720L 而非 +840L），并做精确 FIFO 批次追踪！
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
                        // 用基础材料自动合成缺失的 GT 工具 / 模具 / 透镜！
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
                            // 精确 1:1 小批次（如 144L 熔融铂或 576L 熔融钢）：直接抽取装入 1 个精确容量的非满单元！
                            int stageStart = stages.size();
                            childNode = satisfyConsumedIngredient(spec, totalRequired, depth + 1, visiting, consumedForStage, reservedForStage);
                            if (childNode != null) {
                                markExactSmallFluidProducers(stageStart, spec);
                            }
                        } else {
                            // 已存在大宗流体池（>1000L）：优先尝试拆分一个专属的 <=1000L 精确小批次，
                            // 避免为了 144L 的固化需求而浪费掉整整 1000L 珍贵熔融金属单元！
                            childNode = tryProduceDedicatedSmallFluidBatch(
                                    spec, totalRequired, depth + 1, visiting,
                                    consumedForStage, reservedForStage, explicitDepsForStage);
                            if (childNode == null) {
                                // 无可用的小批次上游生产配方：从大宗流体池取液，并预留可完全固化的整数倍余量
                                int maxSolidifiable = Math.max(totalRequired, (1000 / batchFluid) * batchFluid);
                                childNode = satisfyBufferedBulkFluid(
                                        spec, totalRequired, maxSolidifiable, depth + 1, visiting,
                                        consumedForStage, reservedForStage);
                            }
                        }
                    } else {
                        // totalRequired > 1000L（将倾倒 ceil(req/1000) * 1000L 单元）：按 batchFluid 的整数倍预留可完全固化的余量
                        // （例如 2160L @ 144L -> 2880L，+720L 而非 +840L；剩余不足 144L 的 120L 会被自动回收！）。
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
         * 尝试绕过现有的 {@code > 1000L} 大宗流体库存，单独拆分出一个精确的 {@code <= 1000L} 上游小批量流体生产阶段，
         * 使需要例如 144L 珍贵熔融金属的流体固化机能够拿到专属的 144L 通用流体单元，实现零浪费、零人工干预。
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
                    // 在规划器虚拟库存与 FIFO 批次依赖中预留完整的可固化流体量，
                    // 而机器执行阶段本身仅要求倾倒 totalRequired 的实际需求量！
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
                    // Bug #2：严禁直接从现有库存中消耗当前正处于递归栈 `visiting` 中的祖先目标物品
                    // （阻断诸如“圆石 -> 锻造锤敲石头 -> 熔炉烧库存里的圆石”这类库存自循环！）。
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

            // 跨多种合法替代材料拼凑部分批次（例如：1 个橡木原木 + 1 个白桦原木 -> 合成木板）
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
                        // 向上指数倍增探测直至 splitRemaining，保留最大的合法 Snapshot 快照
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

            // 当 depth > 0、未被用户显式钉选、且库存中完全没有任何非回收类的上游合成原料时，在规范化基础材料处停止下钻
            // （例如铁锭、黄铜锭、青铜锭、红石、原木、圆石）—— 使板材/导线/外壳的诊断树干净地收敛到“缺失某某金属锭”，
            // 而不是把缺失的黄铜锭进一步拆成“缺失 90 个黄铜粒”或“缺失 1 个黄铜块”！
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

            // Bug #19：在诊断树中，用户显式钉选的配方始终排在第一位（即使缺少机器站点或上游原料！）；
            // 其次优先展示输入材料已在库存中备齐的机器（stockReadiness >= 140，直接提示缺失该机器站点），并将零库存块/粒解包排在最后。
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
                            // 递归展开缺失的样板/模具/铸模/工具，以揭示真正缺失的底层基础材料！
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

            // 将多产出批次产生的盈余产物（例如只需 2 块木板但 1 原木产 4 木板）记入 diagStock 诊断库存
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
         * 尝试利用现有基础原料合成缺失的不消耗 GT 工具、模具或激光透镜。
         * 对相同 ItemKey 去重，并优先尝试 GT 元工具或低成本配方。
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
                // 强制执行物理流体储罐与物品槽位容量约束！
                if (s.type == StationType.GT_SINGLEBLOCK) {
                    if (fluidInCount > 1 || fluidOutCount > 1) {
                        continue; // 单方块机器只有 1 个输入流体储罐和 1 个输出流体储罐
                    }
                    // Bug #125：单方块物品输入槽上限校验（例如 6 槽 HV 搅拌机无法运行 7 种输入的充能合金配方！）
                    if (itemInCount > s.getItemInputSlots()) {
                        continue;
                    }
                    // Bug #97b：LV/MV 单输出槽研磨机绝不可能产出 mOutputs[1+] 副产物槽中的物品！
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
            // 0. 对于工作台站点，仅当距离差 <= 10 格以内时，才允许匠魂工作站优先于更近的原版工作台
            //    避免为了省一点操作而跑远路！
            if (cand.type == StationType.CRAFTING_STATION && best.type == StationType.CRAFTING_STATION) {
                return StationSelectionPolicy.isBetterCrafting3x3Station(cand, best, origin);
            }
            // 1. 始终优先选用更新、更快的机器等级/类别（多方块冶炼炉/蒸汽烤箱 > IV > EV > HV > MV > LV
            //    > 高压钢蒸汽 > 青铜蒸汽 > 原版熔炉），让老旧慢速机器立即退居二线！
            int candRank = cand.getMachineSpeedRank();
            int bestRank = best.getMachineSpeedRank();
            if (candRank != bestRank) {
                return candRank > bestRank;
            }
            // 2. 在速度等级相同时，简单配方优先选单方块而非多方块（减少走向各个仓室的跑路开销！）
            boolean candSingle = cand.type == StationType.GT_SINGLEBLOCK;
            boolean bestSingle = best.type == StationType.GT_SINGLEBLOCK;
            if (candSingle != bestSingle) {
                return candSingle;
            }
            // 3. 优先选用已配置好对应编程电路编号的机器
            boolean curCircuitMatch = step.requiredCircuit >= 0 && cand.configuredCircuit == step.requiredCircuit;
            boolean bestCircuitMatch = step.requiredCircuit >= 0 && best.configuredCircuit == step.requiredCircuit;
            if (curCircuitMatch != bestCircuitMatch) {
                return curCircuitMatch;
            }
            // 4. 优先选用更高电压等级的机器（超频速度更快！）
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
            // Bug #18：ReachabilityMap.getRecipeDepth() 返回值恒 >= 1（绝不为 0！）。
            // 哪怕库存里只剩极少量残余（例如需要 32 个青铜粉时手头有 1 个青铜粉），也会使 Horn-SAT 深度变为 1，
            // 尽管缺口部分仍需磨粉混料 —— 因此当 stockReadiness < 140 时上调惩罚，
            // 确保原料现成的合金炉直炼路线（stockReadiness >= 140）绝对优先于“磨粉 -> 混粉 -> 熔炉”路线！
            if (rd <= 1 && opt.stockReadiness < 140) {
                rd = rd + 1;
            }
            if (opt.recipe.isMachineRecipe()) return rd;
            // Bug #2：凿子雕琢是一键直接转换，不应将其排在“圆石 -> 烧石头 -> 锻造锤”循环之后。
            if (opt.recipe.kind == RecipeStep.Kind.CHISEL) return rd;
            // 优先选用 GT 机器（如 GT 挤压机 / 流体固化机 / 合金炉 / LV 离心机），而非匠魂冶炼炉/浇筑台或炼药锅
            if (opt.recipe.isTinkersSmelteryRecipe()) return rd + 2;
            return rd + 1;
        }

        private static boolean matchesAnyVisiting(ItemKey key, Set<ItemKey> visiting) {
            if (key == null || visiting == null || visiting.isEmpty()) return false;
            for (ItemKey v : visiting) {
                if (v == null) continue;
                if (key.equals(v)) return true;
                // 仅当具体的候选物品键被递归栈 visiting 中的通配/精确目标完全覆盖时才判定为成环拦截；
                // 切勿仅仅因为某个具体子变体（如 TConstruct:pickaxeHead@2）正在 visiting 中，就把通配符原料
                // （如 TConstruct:pickaxeHead@*）误判为环路（此时用石镐头 stoneHead@1 依然合法可用！）。
                if (key.meta != ItemKey.WILDCARD_META && key.matches(v)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * 若 {@code step} 存在某项消耗性配料，其所有可选替代项全部位于当前活动递归栈（{@code visiting}）上，
         * 则返回 true —— 同时剪除直接递归死循环（铁板 -> 铁锭 -> 铁板）与依赖库存的自循环
         * （Bug #2：圆石 -> 锻造锤敲石头 -> 熔炉烧库存圆石）。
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
         * 材料充足时的“收率优先”代价惩罚：
         * 强烈倾向于更高的材料转化率（单位产物的消耗输入更少，外加少量副产物奖励），
         * 例如卷板机 1:1（+90）优于锻造锤 1.5:1（+135）及工作台 2:1（+180），同时设有上限，
         * 绝不会为了省一点点材料而选择不可达或极度繁琐的偏门路线。
         * 对于无现成库存的压缩块/凿子解包配方（1 块 -> 9 锭），绝不给予虚假的高收率奖励，而是排在正常冶炼/合成路线之后。
         */
        private static int yieldPenalty(CandidateOption opt) {
            if (opt == null || opt.recipe == null) return 0;
            double costPerOut = Math.min(8.0, Math.max(0.0, opt.recipe.consumedInputsPerOutput()));
            // 匠魂冶炼炉/浇筑转换（例如 1000mB 熔融玻璃 -> 1 个澄澈玻璃）属于 1:1 等体积浇筑，
            // 并非 1000/144=6.94 倍材料浪费 —— 对 costPerOut 封顶，防止库存有 5000mB 时反而惩罚浇筑路线（#66）！
            if (opt.recipe.isTinkersSmelteryRecipe()) {
                costPerOut = Math.min(1.5, costPerOut);
            }
            // Bug #18 / #19：合金炉的化学计量多输入配方（例如 1 铜 + 4 红石 -> 1 红合金）属于正常直接合金化，
            // 并非材料浪费 —— 对 costPerOut 封顶，确保合金炉直炼优先于
            // “把锭磨成粉 + 搅拌混粉 + 熔炉烧制”的繁琐路线！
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
            // 仅在库存充足且属于常规比例配方时施加更强的收率优先权重，
            // 确保更高的 stockReadiness 绝不会导致 (-stockReadiness + yieldPenalty) 综合评分反而变差！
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
            // 在不同机器组之间按轮询（Round-Robin）方式抽取候选，确保每种可用机器/工作台都能公平获得早期搜索机会，
            // 同时充分用满整个 maxTotal 预算（例如工作台取完后，电解机可使用全部剩余名额）。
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
     * 从诊断 {@link RecipeTreeNode} 中收集并汇总真正的叶节点瓶颈（缺失的基础材料、无法合成的工具/催化剂
     * 以及缺失的必需机器），跨所有分支累加相同基础材料的总缺口，避免板材/导线等中间产物掩盖真正缺失的金属锭！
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
     * 识别规范化的原生/冶炼基础材料（金属锭、宝石、矿石、原木、红石、煤炭、圆石等），
     * 同时绝不匹配加工中间产物（板材、双倍/三倍/炽热锭、杆、导线、螺栓、环、齿轮、外壳、电路、工具、金属粒、存储块）。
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

        // 加工成型的零件或炽热锭/多倍锭一律视为中间产物，绝不归为基础材料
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
            return true; // 1 个存储块 -> 9 个锭 / 1 个锭 -> 9 个粒（解包配方）
        }
        if (step.primaryOutputCount == 1 && (totalConsumedItems == 9 || totalConsumedItems == 4) && consumedSpecs == 1) {
            return true; // 9 个粒 -> 1 个锭 / 4 个小撮粉 -> 1 个粉（打包配方）
        }
        if (step.primaryOutputCount == 1 && consumedSpecs == 9 && totalConsumedItems == 9) {
                // 9 个相同金属粒/小撮粉摆满 3x3 合成 1 个锭/粉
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
     * 纯无头可测策略：对所有短杆与长杆类物品（{@code stick*}、{@code stickLong*}、{@code rod*}、{@code *杆}），
     * 优先选择挤压机（{@code gt.recipe.extruder}），排在车床（{@code gt.recipe.lathe}）、锻造锤和工作台锉刀之前。
     */
    public static final class RodPriorityPolicy {
        private RodPriorityPolicy() {}

        public static boolean isRodTypeTarget(ItemKey target) {
            if (target == null || target.isFluid() || target.isSmelteryFluid()) return false;
            String id = target.registryId != null ? target.registryId.toLowerCase(java.util.Locale.ROOT) : "";
            if ("minecraft:stick".equals(id) || "minecraft:blaze_rod".equals(id) || "minecraft:fishing_rod".equals(id)) {
                return false;
            }
            // 排除 GT 模具与挤压机模具（gregtech:gt.metaitem.01@32300..32399）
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
