package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.production.recipe.ProductionPlanner.ChancedRecipePriorityPolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.ChiselPriorityPolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.DeepTreeBudgetPolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.DiagnosticBudgetPolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.FluidCellBootstrapPolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.FluidContainerStockMirrorPolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.ForwardWavePolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.OreDictVariantQuantizationPolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.RodPriorityPolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.StationSelectionPolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.ToolMaterialSelectionPolicy;
import com.gtnhrts.production.recipe.RecipeSelection.CandidateOption;
import com.gtnhrts.production.recipe.RecipeSelection.OrderCost;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** 一次配方搜索独占一份库存和工序列表。尝试其他路线前由 Snapshot 恢复现场。 */
final class RecipeSearch {
    // 面向 LV->IV 多组件深层机器合成树与多矿辞替代分支扩容的递归深度、节点预算与耗时上界
    private static final int MAX_DEPTH = 48;
    private static final int MAX_SEARCH_NODES = 120000;
    private static final long MAX_SEARCH_TIME_MS = 6000L;
    private static final long SHORT_SEARCH_TIME_MS = 600L;
    private static final long REPLAY_TIME_MS = 40L;
    private static final int MAX_CRAFT_ALTS_PER_INGREDIENT = 64;
    private static final int MAX_CANDIDATES_PER_NODE = 300;
    private static final int MAX_ROUTE_REPLAYS = 16;
    private static final int MAX_ROUTE_NODES = 512;
    private boolean paddedChance;
    private boolean minimumBatchesOnly;
    private boolean stageLimitReached;
    private boolean timedOut;
    private boolean candidateLimitReached;

    private final QuestRecipeHints questHints = QuestRecipeHints.current();
    /** 规划启动时刻（t=0）的只读初始库存快照，用于前置 UFC 隔离在途盈余与固化器绕路判定。 */
    private final Map<ItemKey, Integer> initialStock;
    private final Map<ItemKey, Integer> stock;
    /** 记录当前 stock 中仍与虚拟 fluid:<name> 共享镜像额度的 t=0 离散固定容量流体容器数量。 */
    private final Map<ItemKey, Integer> mirroredContainers;
    private final Map<ItemKey, Integer> baseUsed;
    private final List<WorldStation> stations;
    private IRecipeSource recipeSource;
    private final Map<String, String> pinnedRecipes;
    private final Set<ItemKey> freshInputs;
    private Map<String, String> replayPins;
    private final GtCraftTools craftTools;
    private final ReachabilityMap reachability;
    private ReachabilityMap materialReachability;
    private final BlockPos3 origin;
    private final List<RawStage> stages;
    private final Map<ItemKey, Integer> reservedTools = new HashMap<>();
    private final Map<ItemKey, Integer> remainingToolUses = new HashMap<>();
    private String wornToolReason = "";
    private final Set<String> uncraftableMemo = new HashSet<>();
    /** 按物理冶炼炉控制器坐标隔离的初始与实时炉缸熔融流体库存。 */
    private final Map<BlockPos3, Map<ItemKey, Integer>> initialSmelteryFluidStocks = new LinkedHashMap<>();
    private final Map<BlockPos3, Map<ItemKey, Integer>> smelteryFluidStocks = new LinkedHashMap<>();
    private final boolean strictPerSmelteryFluidStock;
    /** 当前递归子树强绑定锁定的目标冶炼炉控制器坐标及其允许产出的目标合金流体名。 */
    private BlockPos3 activeSmelteryLock = null;
    private String activeAllowedSmelteryAlloy = null;
    /** 当外部 ReachabilityMap 未附带全局固有波次时按需惰性构建的局部固有正向波次缓存。 */
    private boolean localIntrinsicInitialized = false;
    private Map<String, Integer> localIntrinsicExact = Collections.emptyMap();
    private Map<String, Integer> localIntrinsicWild = Collections.emptyMap();
    private long deadlineMs;
    private int maxDepth = MAX_DEPTH;
    private final BooleanSupplier cancelled;
    private final Map<ItemKey, List<RecipeStep>> recipesByTarget = new HashMap<>();
    private record StationChoice(RecipeStep recipe, WorldStation station, WorldStation metered) {
        StationChoice(RecipeStep recipe, WorldStation station) { this(recipe, station, null); }
    }
    private record StationInputs(Map<ItemKey, Integer> supplied,
                                 com.gtnhrts.production.lines.ProductionLine.Filters filters) {}
    private final Map<RecipeStep, List<StationChoice>> staticStationChoices = new IdentityHashMap<>();
    private final Map<RecipeStep, Set<IngredientSpec>> siblingProducts = new IdentityHashMap<>();
    private SiblingChoices choices;
    private ShortageClock optimizationClock;
    private boolean optionalReplay;
    private int optionalAttempts;
    private int searchNodes;
    /** 当前子分支被分配的局部节点上限，以及是否发生过预算截断的标记（防止截断误写入 uncraftableMemo）。 */
    private int activeBranchNodeLimit = MAX_SEARCH_NODES;
    private boolean sawBudgetAbort = false;
    /** 缺料诊断树的节点计数、环路探测计数、起始纳秒时间戳与诊断库存流体镜像账本。 */
    private int diagNodes = 0;
    private int diagCycleOps = 0;
    private ShortageClock diagnosticClock;
    private ShortageClock replayClock;
    private long diagTimeLimitMs;
    private Map<ItemKey, Integer> diagMirroredContainers = new LinkedHashMap<>();

    private final RecipeCostGraph costs;

    private List<RecipeStep> recipesFor(ItemKey item) {
        checkCancelled();
        return recipesByTarget.computeIfAbsent(item, key -> {
            // 只有工序候选被限制。此前的真实库存、工具及前序产出仍照常扣用。
            if (ProductionQueue.stockOnly(pinnedRecipes, key)) return List.of();
            List<RecipeStep> recipes = ProductionPlanner.uniqueRecipes(recipeSource.enabledProductionRecipes(key));
            // A direct order may explicitly request the generic item. Never press it as an intermediate.
            if (lookupPinned(key) != null || CircuitIngredient.generic(key)) return recipes;
            if (recipes.stream().anyMatch(step -> !RecipeDirection.automatic(step)))
                recipes = recipes.stream().filter(RecipeDirection::automatic).toList();
            return key.isFluid() ? FluidSupply.automaticSources(key, recipes) : recipes;
        });
    }

    private void checkCancelled() {
        if (cancelled.getAsBoolean()) throw new CancellationException();
    }

    RecipeSearch(Map<ItemKey, Integer> initialStock, List<WorldStation> stations,
                 IRecipeSource recipeSource, Map<String, String> pinnedRecipes,
                 ReachabilityMap reachability, BlockPos3 origin, BooleanSupplier cancelled) {
        this.cancelled = cancelled;
        this.initialStock = initialStock == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(initialStock));
        this.stock = new LinkedHashMap<>(this.initialStock);
        this.initialStock.keySet().forEach(key -> {
            if (key.remainingCraftUses >= 0) remainingToolUses.put(key, key.remainingCraftUses);
        });
        this.mirroredContainers = FluidContainerStockMirrorPolicy.initMirroredContainerCounts(this.stock);
        this.baseUsed = new LinkedHashMap<>();
        this.stations = stations == null ? Collections.emptyList() : stations;
        this.recipeSource = recipeSource;
        this.costs = recipeSource.costGraph(this.stations);
        this.pinnedRecipes = pinnedRecipes == null ? Collections.emptyMap()
                : recipeSource.disabledRecipes().activePins(pinnedRecipes);
        this.freshInputs = ProductionQueue.freshInputs(this.pinnedRecipes);
        this.craftTools = GtCraftTools.fromPlanningInput(this.pinnedRecipes);
        this.reachability = reachability;
        this.origin = origin;
        this.stages = new ArrayList<>();
        restartSearchTimer();

        // 构建按物理匠魂冶炼炉控制器隔离的炉缸流体台账：
        // 1) 若任一冶炼炉站点已携带精确炉缸流体快照，则启用严格单炉隔离并用各在线炉缸实有流体之和校准全局熔融流体库存；
        // 2) 若仅有唯一一座冶炼炉且无独立快照，则将全局熔融流体全部归入该炉缸；否则回退为非严格共享模式
        List<WorldStation> smelteries = new ArrayList<>();
        boolean anyExplicitTankSnapshot = false;
        for (WorldStation st : this.stations) {
            if (st != null && st.type == StationType.TIC_SMELTERY) {
                smelteries.add(st);
                if (st.isSmelteryFluidInventoryKnown()) {
                    anyExplicitTankSnapshot = true;
                }
            }
        }
        if (anyExplicitTankSnapshot) {
            this.strictPerSmelteryFluidStock = true;
            Map<ItemKey, Integer> activeSmelteryTotals = new LinkedHashMap<>();
            for (WorldStation st : smelteries) {
                Map<ItemKey, Integer> tank = new LinkedHashMap<>(st.getSmelteryFluids());
                if (!freshInputs.isEmpty()) tank.keySet().removeIf(freshInputs::contains);
                this.smelteryFluidStocks.put(st.pos, tank);
                this.initialSmelteryFluidStocks.put(st.pos, Collections.unmodifiableMap(new LinkedHashMap<>(tank)));
                for (Map.Entry<ItemKey, Integer> fe : tank.entrySet()) {
                    if (fe.getValue() != null && fe.getValue() > 0) {
                        activeSmelteryTotals.merge(fe.getKey(), fe.getValue(), RecipeSearch::addStock);
                    }
                }
            }
            this.stock.entrySet().removeIf(e -> e.getKey() != null && e.getKey().isSmelteryFluid());
            this.stock.putAll(activeSmelteryTotals);
        } else if (smelteries.size() == 1) {
            this.strictPerSmelteryFluidStock = true;
            BlockPos3 onlyPos = smelteries.get(0).pos;
            Map<ItemKey, Integer> tank = new LinkedHashMap<>();
            for (Map.Entry<ItemKey, Integer> e : this.stock.entrySet()) {
                if (e.getKey() != null && e.getKey().isSmelteryFluid() && e.getValue() != null && e.getValue() > 0) {
                    tank.put(e.getKey(), e.getValue());
                }
            }
            this.smelteryFluidStocks.put(onlyPos, tank);
            this.initialSmelteryFluidStocks.put(onlyPos, Collections.unmodifiableMap(new LinkedHashMap<>(tank)));
        } else {
            this.strictPerSmelteryFluidStock = false;
        }
    }

    void restartSearchTimer() {
        deadlineMs = System.currentTimeMillis() + MAX_SEARCH_TIME_MS;
    }

    boolean wasTruncated() {
        return sawBudgetAbort || candidateLimitReached;
    }

    /** Reserve each finished part immediately. Only batching surplus may feed another branch. */
    RecipeTreeNode solveKit(ItemKey controller, int sets, Map<ItemKey, Integer> needs) {
        var children = new ArrayList<RecipeTreeNode>();
        for (var part : needs.entrySet()) {
            checkCancelled();
            uncraftableMemo.clear();
            var key = part.getKey();
            int required = part.getValue();
            int earlier = earlierSupply(null, key, required);
            if (earlier > 0) consumeStockForCurrentLock(key, earlier, Set.of());
            int remaining = required - earlier;
            if (remaining == 0) {
                children.add(RecipeTreeNode.allocated(key, required, earlier, false));
                continue;
            }
            var node = solve(key, remaining);
            if (node == null || stock.getOrDefault(node.item, 0) < remaining) return null;
            consumeStockForCurrentLock(node.item, remaining, Set.of());
            children.add(earlier == 0 ? node : node.withAllocatedInputs(required, earlier, earlier));
        }
        return RecipeTreeNode.kit(controller, sets, children);
    }

    RecipeTreeNode diagnoseKit(ItemKey controller, int sets, Map<ItemKey, Integer> needs) {
        diagTimeLimitMs = DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_TIME_MS;
        diagnosticClock = new ShortageClock(diagTimeLimitMs);
        materialReachability = recipeSource.computeMaterialReachability(initialStock, stations);
        var routes = new ShortageRoutes(materialReachability);
        do {
            if (!routes.next()) break;
            var inventory = new ShortageInventory(stock, mirroredContainers,
                    strictPerSmelteryFluidStock ? initialSmelteryFluidStocks : null);
            diagMirroredContainers = inventory.mirrored;
            var children = new ArrayList<RecipeTreeNode>();
            needs.forEach((key, n) -> {
                int earlier = inventory.takeSurplus(key, n, Set.of());
                if (earlier == n) children.add(RecipeTreeNode.allocated(key, n, earlier, false));
                else {
                    var node = diagnose(key, n - earlier, new HashSet<>(), false, false, inventory, routes, null, false);
                    children.add(earlier == 0 ? node : node.withAllocatedInputs(n, earlier, earlier));
                }
            });
            var tree = RecipeTreeNode.kit(controller, sets, children);
            if (routes.consider(tree, inventory) || !tree.missing) return tree;
        } while (remainingDiagnosticMillis() > 0 && diagNodes < DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_NODES);
        return routes.best(tree -> true);
    }

    RecipeTreeNode solve(ItemKey target, int needed) {
        Snapshot start = new Snapshot(this);
        RecipeTreeNode result = produce(target, needed, 0, new HashSet<>());
        if (result != null || !paddedChance || minimumBatchesOnly) return result;
        // A sibling may need the stock spent on optional retries. Replay the whole order
        // once under the same deadline, leaving retries to actual collection shortfalls.
        start.restore(this);
        minimumBatchesOnly = true;
        uncraftableMemo.clear();
        return produce(target, needed, 0, new HashSet<>());
    }

    String limitReason() {
        if (stageLimitReached) return RtsI18n.zhEnf("订单分块超过 %d 个工序，请拆单。", "Order exceeds %d stages. Split the order.", ProductionPlanner.MAX_RAW_STAGES);
        if (timedOut) return RtsI18n.zhEn("查找做法超时，请为中间件指定做法。", "Search timed out. Choose methods for the components.");
        if (sawBudgetAbort || candidateLimitReached) return RtsI18n.zhEn("搜索达到上限，部分路线尚未检查。", "Search limit reached. Some routes remain unchecked.");
        return wornToolReason;
    }

    RecipeTreeNode solveShortRoute(ItemKey target, int needed, int depthFromStock) {
        maxDepth = Math.max(2, depthFromStock);
        return solveShortRoute(target, needed);
    }

    RecipeTreeNode solveShortRoute(ItemKey target, int needed) {
        deadlineMs = System.currentTimeMillis() + SHORT_SEARCH_TIME_MS;
        return solve(target, needed);
    }

    /** 仅检查本分支新增的工序。补料复算还会带有临时钉选，这里只认玩家的原始选择。 */
    boolean usedAutomaticSmeltery(int firstStage, Map<String, String> manualPins) {
        for (int i = firstStage; i < stages.size(); i++) {
            RecipeStep step = stages.get(i).recipe;
            if (step.isTinkersSmelteryRecipe()
                    && ProductionQueue.lookupPinnedValue(manualPins, step.primaryOutput) == null) return true;
        }
        return false;
    }

    boolean hasCostRoute(ItemKey target) {
        return costs != null && costs.bestRecipe(target) != null && lookupPinned(target) == null;
    }

    boolean usedAutomaticFallback(Map<String, String> manualPins) {
        if (usedAutomaticSmeltery(0, manualPins)) return true;
        for (RawStage stage : stages) {
            if (stage.recipe.usesDisposableTool()
                    && ProductionQueue.lookupPinnedValue(manualPins, stage.recipe.primaryOutput) == null) return true;
        }
        return false;
    }

    /** 沿用原订单中的玩家选择和工具偏好，不把自动提示登记成手选。 */
    RecipeSearch forReplay(PlanDiagnostics.Replay selection) {
        return new RecipeSearch(initialStock, stations, selection, pinnedRecipes, null, origin, cancelled);
    }

    /** 复算已选路线时直接核对每个槽位，避免再用初始库存的可达图剪掉中途产生的材料。 */
    RecipeTreeNode solveSelectedRoute(ItemKey target, int needed) {
        return solveSelectedRoute(target, needed, pinnedRecipes);
    }

    RecipeTreeNode solveSelectedRoute(ItemKey target, int needed, Map<String, String> guidedPins) {
        deadlineMs = System.currentTimeMillis() + SHORT_SEARCH_TIME_MS;
        return replaySelected(target, needed, guidedPins);
    }

    private RecipeTreeNode replaySelected(ItemKey target, int needed, Map<String, String> guidedPins) {
        localIntrinsicInitialized = true;
        activeBranchNodeLimit = DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_NODES;
        // 只在这棵树内固定预览选中的工序。之后补做周转单元时须以玩家原有的手选和样板重新选方。
        replayPins = guidedPins;
        try {
            return solve(target, needed);
        } finally {
            replayPins = null;
        }
    }

    ProductionPlan finishPlan(ItemKey target, int count, RecipeTreeNode solvedTree, ItemKey autoFluidCellKey,
                              Map<ItemKey, Integer> initialCopy, List<WorldStation> availableStations,
                              IRecipeSource allRecipes) {
        // 主订单复算必须与补料验证使用完全相同的候选。只有预制流体单元才重新开放树外配方。
        if (autoFluidCellKey != null && recipeSource != allRecipes) {
            recipeSource = allRecipes;
            recipesByTarget.clear();
            siblingProducts.clear();
            uncraftableMemo.clear();
        }
        int bootstrap = prependFluidCellStages(target, autoFluidCellKey, initialStock, availableStations);
        int prependedCellStages = Math.max(0, bootstrap);

        var resolved = StageDependencies.resolve(
                stages, initialStock, prependedCellStages,
                initialSmelteryFluidStocks, strictPerSmelteryFluidStock);
        int[] bootstrapIndex = new int[]{prependedCellStages > 0 ? (prependedCellStages - 1) : -1};
        List<ProductionPlan.PlannedStage> scheduled = StageMerger.merge(
                resolved.stages(), prependedCellStages, resolved.keepUnmerged(), bootstrapIndex);
        scheduled = ParallelScheduler.split(scheduled, availableStations, bootstrapIndex, stock);
        return ProductionPlan.ok(target, count, scheduled, baseUsed, initialCopy, solvedTree, bootstrapIndex[0],
                (bootstrap < 0 ? RtsI18n.zhEn(" · 未能自动补做周转单元，请备好空容器。",
                        " · Could not make transport cells. Have empty containers ready.") : "")
                        + (scheduled.stream().anyMatch(s -> s.recipe.hasChancedInputs())
                        ? RtsI18n.zhEn(" · 含概率消耗原料，按实际产出验收，可能需要补料。",
                                " · Random input consumption may require replenishment. Actual output is checked.") : ""));
    }

    private int prependFluidCellStages(ItemKey target, ItemKey autoFluidCellKey, Map<ItemKey, Integer> initialCopy,
                               List<WorldStation> availableStations) {
        Map<ItemKey, Integer> available = new LinkedHashMap<>(stock);
        FluidCellBootstrapPolicy.isolateRemainingInitialStock(available, initialCopy, baseUsed);
        List<Integer> attempts = FluidCellBootstrap.quantities(stages, availableStations, initialCopy, available, autoFluidCellKey);
        if (attempts.isEmpty()) return 0;
        searchNodes = 0;
        activeBranchNodeLimit = MAX_SEARCH_NODES;
        maxDepth = MAX_DEPTH;
        deadlineMs = System.currentTimeMillis() + SHORT_SEARCH_TIME_MS;
        sawBudgetAbort = false;
        uncraftableMemo.clear();
        for (int wantCells : attempts) {
            Snapshot snap = new Snapshot(this);
            // 前置插入到 t=0 的 UFC 合成工序仅允许动用尚未被主计划消耗的真实初始库存，暂时剥离主计划后续在途盈余并屏蔽主目标防自环
            Map<ItemKey, Integer> inFlightSurplus = FluidCellBootstrapPolicy.isolateRemainingInitialStock(
                    stock, initialCopy, baseUsed);
            int beforeStages = stages.size();
            Set<ItemKey> bootstrapVisiting = new HashSet<>();
            if (target != null) {
                bootstrapVisiting.add(target);
            }
            RecipeTreeNode cellNode = produce(autoFluidCellKey, wantCells, 0, bootstrapVisiting);
            if (cellNode != null && stages.size() > beforeStages) {
                // UFC 前置引导阶段求解成功后，原样归还先前剥离的主计划在途盈余
                for (Map.Entry<ItemKey, Integer> se : inFlightSurplus.entrySet()) {
                    stock.merge(se.getKey(), se.getValue(), RecipeSearch::addStock);
                }
                return prependBootstrap(stages, beforeStages);
            }
            snap.restore(this);
        }
        return -1;
    }

    /** 周转单元后算先做。主订单和周转单元各自的波次约束、专属流体依赖都需同步换下标。 */
    static int prependBootstrap(List<RawStage> stages, int beforeStages) {
        int prepended = stages.size() - beforeStages;
        Collections.rotate(stages, prepended);
        for (int i = 0; i < stages.size(); i++) {
            RawStage stage = stages.get(i);
            if (stage.explicitDeps.isEmpty()) continue;
            Set<Integer> mapped = new LinkedHashSet<>();
            for (int old : stage.explicitDeps) {
                mapped.add(old < beforeStages ? old + prepended : old - beforeStages);
            }
            stage.explicitDeps.clear();
            stage.explicitDeps.addAll(mapped);
        }
        return prepended;
    }

    List<RecipeStep> recipeChoiceCandidates(ItemKey item, int quantity) {
        Map<RecipeStep, CandidateOption> choices = new LinkedHashMap<>();
        // 右键仍可选择蒸馏取水等手动路线。
        for (RecipeStep step : ProductionPlanner.uniqueRecipes(recipeSource.enabledProductionRecipes(item))) for (var choice : stationChoices(step)) {
            if (choices.containsKey(step) || !ProductionPlanner.matchesTargetOrToolFamily(step.primaryOutput, item)) continue;
            WorldStation station = choice.station();
            if (step.kind != RecipeStep.Kind.CRAFTING_2X2 && step.kind != RecipeStep.Kind.CHISEL && station == null) continue;
            var carried = choice.recipe();
            if (reachability != null && carried.inputs.stream().anyMatch(input -> input.nonConsumed && !input.isProgrammedCircuit
                    && findExistingAlternative(input) == null && reachability.getIngredientDepth(input) < 0)) continue;
            int batches = orderBatches(step, quantity);
            CandidateOption candidate = new CandidateOption(carried, station, batches, 0);
            candidate.cost = OrderCost.estimate(candidate);
            candidate.stockReadiness = scoreDiagnosticStockReadiness(carried, batches, stock);
            candidate.questScore = questHints.score(step);
            choices.put(step, candidate);
        }
        List<CandidateOption> sorted = new ArrayList<>(choices.values());
        preferStockedProcessFluid(sorted, quantity, stock, Collections.singleton(item));
        sorted.sort(Comparator.comparing((CandidateOption o) -> o.needsFluidPreparation)
                .thenComparing(o -> o.cost)
                .thenComparingInt(o -> -o.stockReadiness)
                .thenComparingInt(o -> -o.questScore)
                .thenComparing(RecipeSelection::compareStable));
        List<RecipeStep> ordered = new ArrayList<>(sorted.size());
        for (CandidateOption option : sorted) ordered.add(option.recipe.physical());
        return ordered;
    }

    private static int batchesFor(RecipeStep step, int quantity) {
        return 1 + (Math.max(1, quantity) - 1) / Math.max(1, step.primaryOutputCount);
    }

    private int orderBatches(RecipeStep step, int quantity) {
        int batches = batchesFor(step, quantity);
        if (minimumBatchesOnly) return batches;
        return ChancedRecipePriorityPolicy.computeInitialChancedBatches(batches, step.outputChance);
    }

    private long searchMillis() {
        return replayClock == null ? System.currentTimeMillis() : replayClock.elapsedMillis();
    }

    private boolean budgetExceeded() {
        checkCancelled();
        searchNodes++;
        if (optionalReplay && optimizationClock.elapsedMillis() >= REPLAY_TIME_MS) return true;
        boolean exceeded = searchNodes > activeBranchNodeLimit
                || searchNodes > MAX_SEARCH_NODES
                || DeepTreeBudgetPolicy.isRawStageLimitExceeded(stages.size())
                || (searchMillis() > deadlineMs);
        if (exceeded) {
            timedOut |= searchMillis() > deadlineMs;
            stageLimitReached |= DeepTreeBudgetPolicy.isRawStageLimitExceeded(stages.size());
            // 标记本轮曾因预算或阶段上限中止，禁止外层将当前未穷尽的物品误缓存进 uncraftableMemo
            sawBudgetAbort = true;
        }
        return exceeded;
    }

    /** 深拷贝各座物理冶炼炉的炉缸流体库存映射，供搜索回溯快照安全保存与还原。 */
    private static Map<BlockPos3, Map<ItemKey, Integer>> deepCopySmelteryFluidStocks(
            Map<BlockPos3, Map<ItemKey, Integer>> src) {
        Map<BlockPos3, Map<ItemKey, Integer>> copy = new LinkedHashMap<>(src.size());
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : src.entrySet()) {
            copy.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        }
        return copy;
    }

    /**
     * 同一中间件在不同子树里可以选择不同来源。只记下已经成功的路径上还有下一项的分叉。
     * 兄弟节点分料失败时，从原库存重放最短的已选前缀，后面的候选按新库存重新排序。
     * 分叉序号按实际访问顺序生成，不按物品名合并。失败候选的分叉随库存快照一起撤销。
     */
    private static final class SiblingChoices {
        private record Point(int position, int next, int alternative, Point prior) {}
        private final ArrayDeque<Map<Integer, Integer>> alternatives = new ArrayDeque<>();
        private final Set<Map<Integer, Integer>> proposed = new HashSet<>();
        private Point latest;
        private final Map<Integer, Integer> prefix = new HashMap<>();
        private int cursor;

        int position(int size) { return size > 1 ? cursor++ : -1; }
        int first(int position) { return position < 0 ? 0 : prefix.getOrDefault(position, 0); }
        void remember(int position, int selected, int size) {
            if (position >= 0 && selected + 1 < size)
                latest = new Point(position, selected + 1, selected + 1, latest);
        }

        void remember(int position, int selected, List<CandidateOption> candidates) {
            if (position < 0 || selected + 1 >= candidates.size()) return;
            int alternative = selected + 1;
            while (alternative < candidates.size() && RecipeSelection.redundantAfterSuccess(
                    candidates.get(selected), candidates.get(alternative))) alternative++;
            latest = new Point(position, selected + 1, alternative < candidates.size() ? alternative : -1, latest);
        }

        // 只有整单仍然可行才能替换，避免抢走兄弟节点唯一的原料。
        boolean compareNext() {
            for (Point p = latest; p != null && proposed.size() < MAX_ROUTE_REPLAYS; p = p.prior) {
                if (p.alternative < 0) continue;
                var trial = new HashMap<>(prefix);
                int position = p.position;
                trial.keySet().removeIf(i -> i > position);
                trial.put(position, p.alternative);
                if (proposed.add(trial)) alternatives.addLast(trial);
            }
            if (alternatives.isEmpty()) return false;
            prefix.clear();
            prefix.putAll(alternatives.removeFirst());
            cursor = 0;
            return true;
        }

        boolean advance() {
            if (latest == null) return false;
            prefix.keySet().removeIf(i -> i > latest.position);
            prefix.put(latest.position, latest.next);
            cursor = 0;
            return true;
        }
    }

    private static final class Snapshot {
        final SiblingChoices.Point lastChoice;
        final int choiceCursor;
        final Map<ItemKey, Integer> stock;
        final Map<ItemKey, Integer> mirroredContainers;
        final Map<ItemKey, Integer> baseUsed;
        final Map<ItemKey, Integer> reservedTools;
        final Map<ItemKey, Integer> remainingToolUses;
        final Map<BlockPos3, Map<ItemKey, Integer>> smelteryFluidStocks;
        final BlockPos3 activeSmelteryLock;
        final String activeAllowedSmelteryAlloy;
        final int stageCount;

        Snapshot(RecipeSearch s) {
            this.lastChoice = s.choices == null ? null : s.choices.latest;
            this.choiceCursor = s.choices == null ? 0 : s.choices.cursor;
            this.stock = new LinkedHashMap<>(s.stock);
            this.mirroredContainers = new LinkedHashMap<>(s.mirroredContainers);
            this.baseUsed = new LinkedHashMap<>(s.baseUsed);
            this.reservedTools = new HashMap<>(s.reservedTools);
            this.remainingToolUses = new HashMap<>(s.remainingToolUses);
            this.smelteryFluidStocks = deepCopySmelteryFluidStocks(s.smelteryFluidStocks);
            this.activeSmelteryLock = s.activeSmelteryLock;
            this.activeAllowedSmelteryAlloy = s.activeAllowedSmelteryAlloy;
            this.stageCount = s.stages.size();
        }

        void restore(RecipeSearch s) {
            if (s.choices != null) {
                s.choices.latest = lastChoice;
                s.choices.cursor = choiceCursor;
            }
            s.stock.clear();
            s.stock.putAll(stock);
            s.mirroredContainers.clear();
            s.mirroredContainers.putAll(mirroredContainers);
            s.baseUsed.clear();
            s.baseUsed.putAll(baseUsed);
            s.reservedTools.clear();
            s.reservedTools.putAll(reservedTools);
            s.remainingToolUses.clear();
            s.remainingToolUses.putAll(remainingToolUses);
            s.smelteryFluidStocks.clear();
            s.smelteryFluidStocks.putAll(deepCopySmelteryFluidStocks(smelteryFluidStocks));
            s.activeSmelteryLock = activeSmelteryLock;
            s.activeAllowedSmelteryAlloy = activeAllowedSmelteryAlloy;
            while (s.stages.size() > stageCount) {
                s.stages.remove(s.stages.size() - 1);
            }
        }
    }

    /**
     * 查询在当前激活的物理冶炼炉绑定锁（{@code activeSmelteryLock}）与可选祖先递归栈（{@code visiting}）约束下，
     * 物品 {@code concrete} 的真实可用库存量。
     */
    private int getAvailableStockForCurrentLock(ItemKey concrete) {
        return getAvailableStockForCurrentLock(concrete, null);
    }

    private int getAvailableStockForCurrentLock(ItemKey concrete, Set<ItemKey> visiting) {
        if (concrete == null) return 0;
        int globalHave = stock.getOrDefault(concrete, 0);
        if (globalHave <= 0) {
            return 0;
        }
        if (concrete.isFluid()) {
            if (visiting != null && !visiting.isEmpty() && !mirroredContainers.isEmpty()) {
                int ancestorLockedMb = FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                        concrete.getFluidName(), mirroredContainers, visiting);
                if (ancestorLockedMb > 0) {
                    return Math.max(0, globalHave - ancestorLockedMb);
                }
            }
            return globalHave;
        }
        if (!concrete.isSmelteryFluid() || activeSmelteryLock == null) {
            return globalHave;
        }
        Map<ItemKey, Integer> lockedTank = smelteryFluidStocks.get(activeSmelteryLock);
        int inLockedTank = lockedTank != null ? lockedTank.getOrDefault(concrete, 0) : 0;
        if (strictPerSmelteryFluidStock) {
            return Math.max(0, Math.min(globalHave, inLockedTank));
        }
        int ownedElsewhere = 0;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> e : smelteryFluidStocks.entrySet()) {
            if (!activeSmelteryLock.equals(e.getKey()) && e.getValue() != null) {
                ownedElsewhere = addStock(ownedElsewhere, Math.max(0, e.getValue().getOrDefault(concrete, 0)));
            }
        }
        return Math.max(0, globalHave - ownedElsewhere);
    }

    /** 将新产出的物品或冶炼炉熔融金属记入全局库存，并同步累加至对应产出冶炼炉控制器的专属炉缸台账。 */
    private void creditProducedStock(ItemKey key, int amount, WorldStation producerStation) {
        if (key == null || amount <= 0) return;
        stock.merge(key, amount, RecipeSearch::addStock);
        if (key.isSmelteryFluid() && producerStation != null) {
            smelteryFluidStocks.computeIfAbsent(producerStation.pos, k -> new LinkedHashMap<>())
                    .merge(key, amount, RecipeSearch::addStock);
        }
    }

    /**
     * 从全局库存中扣减指定数量的物品、流体或熔融金属：
     * 同步核销离散流体容器与虚拟 {@code fluid:<name>} 的双向镜像额度，并在锁定冶炼炉时扣减对应炉缸存量。
     */
    private void consumeStockForCurrentLock(ItemKey key, int amount, Set<ItemKey> visiting) {
        if (key == null || amount <= 0) return;
        int globalHave = stock.getOrDefault(key, 0);
        stock.put(key, Math.max(0, globalHave - amount));
        FluidContainerStockMirrorPolicy.applyMirroredConsumption(
                stock, mirroredContainers, key, globalHave, amount, visiting);
        if (!key.isSmelteryFluid()) return;
        if (activeSmelteryLock != null) {
            Map<ItemKey, Integer> tank = smelteryFluidStocks.get(activeSmelteryLock);
            if (tank != null) {
                int th = tank.getOrDefault(key, 0);
                if (th > 0) {
                    tank.put(key, Math.max(0, th - amount));
                }
            }
            return;
        }
        int rem = amount;
        for (Map<ItemKey, Integer> tank : smelteryFluidStocks.values()) {
            if (rem <= 0) break;
            int th = tank.getOrDefault(key, 0);
            if (th > 0) {
                int take = Math.min(th, rem);
                tank.put(key, th - take);
                rem -= take;
            }
        }
    }

    private static int addStock(int a, int b) {
        return (int) Math.min(Integer.MAX_VALUE, (long) a + b);
    }

    int countMatching(ItemKey pattern) {
        return countMatching(pattern, null);
    }

    private int countMatching(ItemKey pattern, Set<ItemKey> visiting) {
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getValue() > 0 && e.getKey().matches(pattern)
                    && !RecipeSelection.matchesAnyVisiting(e.getKey(), visiting)) {
                int avail = getAvailableStockForCurrentLock(e.getKey(), visiting);
                if (avail > 0) {
                    sum = addStock(sum, avail);
                }
            }
        }
        return sum;
    }

    private RecipeTreeNode produce(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting) {
        return produce(target, neededCount, depth, visiting, false);
    }

    private RecipeTreeNode produce(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting,
                           boolean forbidChiselRecipes) {
        return produce(target, neededCount, depth, visiting, forbidChiselRecipes, false);
    }

    private RecipeTreeNode produce(ItemKey target, int neededCount, int depth, Set<ItemKey> visiting,
                                   boolean forbidChiselRecipes, boolean replacement) {
        if (neededCount <= 0) return RecipeTreeNode.fromStock(target, 0, false);
        if (depth == 0) {
            // 根节点入口：若外部未提供全局固有波次表（如无头单测），惰性构建局部固有正向合成波次表
            ensureLocalIntrinsicWaves(target);
        }
        if (budgetExceeded() || visiting.contains(target)) return null;
        if (depth > maxDepth) {
            sawBudgetAbort = true;
            return null;
        }
        String memoKey = target.canonicalKey();
        if (depth > 0 && uncraftableMemo.contains(memoKey)) {
            return null;
        }

        String pinned = lookupPinned(target);
        List<RecipeStep> rawCandidates = recipesFor(target);
        if (rawCandidates == null || rawCandidates.isEmpty()) {
            uncraftableMemo.add(memoKey);
            return null;
        }

        List<RecipeStep> targetCandidates = new ArrayList<>(rawCandidates.size());
        boolean skipPress = depth > 0 && pinned == null && CircuitIngredient.generic(target);
        for (RecipeStep step : rawCandidates) {
            if (skipPress && !step.isProductionLineRecipe()) continue;
            if (replacement && pinned == null && !craftTools.permits(target, step)) continue;
            if (ProductionPlanner.matchesTargetOrToolFamily(step.primaryOutput, target)) {
                targetCandidates.add(step);
            }
        }
        // 严格钉选执行：当玩家在配方树中显式钉选了该物品的配方或机器时，仅在匹配候选集中求解（诊断树同步遵循同一过滤规则）
        targetCandidates = applyStrictPinFilter(targetCandidates, pinned);
        if (pinned != null && targetCandidates.isEmpty()) return null;

        List<CandidateOption> options = new ArrayList<>();
        for (RecipeStep raw : targetCandidates) for (var choice : stationChoices(raw)) {
            var step = choice.recipe();
            // 同组雕琢可以一步到位，连续雕琢会反复尝试等价方块。
            if (forbidChiselRecipes && step.kind == RecipeStep.Kind.CHISEL) {
                continue;
            }
            WorldStation assigned = choice.station();
            if (assigned == null && step.kind != RecipeStep.Kind.CRAFTING_2X2 && step.kind != RecipeStep.Kind.CHISEL) {
                continue;
            }
            int reachDepth = reachability != null ? reachability.getRecipeDepth(step) : 0;
            // 初始可达图可能漏掉副产物，仍须核对已入账或同配方其他槽会带回的材料。
            if (reachability != null && reachDepth < 0) {
                if (!canUseNewOutputs(step, visiting)) continue;
                reachDepth = 0;
            }
            int estBatches = orderBatches(step, neededCount);
            if (pinned == null && GtCraftTools.requiresDisposableProduction(step, estBatches, stock)) continue;
            if (RecipeSelection.hasImmediateCycleInput(step, visiting)) {
                continue;
            }
            // 二阶祖先环路预过滤（阻断因箱内少量成品使下游配方在 Horn-SAT 变可达后诱发的「书 -> 书架 -> 书」两跳死循环）
            boolean exactPin = pinned != null && PinnedRecipeSpec.matchesExactRecipe(step, pinned);
            // 评分按完整备料量，环路检查只要求能启动，不能筛掉只有少量现货的路线。
            if (!exactPin && !canSatisfyStepWithoutAncestorCycle(step, batchesFor(step, neededCount),
                    target, visiting, stock, false)) {
                continue;
            }
            CandidateOption option = new CandidateOption(step, stationFor(choice, estBatches, stock, visiting),
                    estBatches, reachDepth);
            if (pinned == null && FluidSupply.needsStockedContainer(step)) {
                option.stockReadiness = scoreStockReadiness(step, estBatches, visiting);
                if (!canStartFromStock(option, estBatches, stock, visiting)) continue;
            }
            if (step.kind == RecipeStep.Kind.CHISEL && !exactPin) {
                int reqSrc = requiredChiselSourceCount(step, estBatches);
                int srcStock = countChiselSourceInStock(step, visiting, stock);
                option.chiselStock = srcStock;
                boolean srcSynthesizable = srcStock >= reqSrc || hasReachableNonChiselProducer(step, visiting);
                if (!ChiselPriorityPolicy.canChiselCandidateSucceedWithoutChiselChain(
                        forbidChiselRecipes, srcStock, reqSrc, srcSynthesizable)) {
                    continue;
                }
            }
            options.add(option);
        }

        if (options.isEmpty()) {
            // 仅在无祖先访问栈、无凿子禁令且未锁定特定冶炼炉的纯粹上下文中才允许写入全局不可合成记忆集
            if (visiting.isEmpty() && !forbidChiselRecipes && activeSmelteryLock == null) {
                uncraftableMemo.add(memoKey);
            }
            return null;
        }

        if (options.size() > 1) {
            if (pinned == null) RecipeSelection.preferIndustrialFurnace(options);
            rankOptions(options, target, neededCount, pinned, visiting);
            if (pinned == null) RecipeSelection.preferCost(options, costs, stock);
        }
        if (options.size() > 1 && recipeSource instanceof PlanDiagnostics.Replay) {
            // 同样是四个钢锭，第二批可能已有副产物可用。工序表会随失败分支一起回退。
            long completed = 0;
            for (RawStage stage : stages) {
                if (stage.recipe.primaryOutput.equals(target)) completed += stage.batches;
            }
            RecipeStep preferred = ((PlanDiagnostics.Replay) recipeSource).preferred(target, neededCount, completed);
            if (preferred != null) options.sort(Comparator.comparing(o -> o.recipe != preferred));
        }

        // 构建多样化尝试列表（每个 machineId 最多保留 10 个候选），防止同一机器上的 400 种金属变体
        // 挤占掉其他机器类型的尝试机会（例如 LCR 对比单方块，或工作台对比组装机）。
        candidateLimitReached |= options.size() > MAX_CANDIDATES_PER_NODE;
        List<CandidateOption> diverse = RecipeSelection.selectDiverseCandidates(options, MAX_CANDIDATES_PER_NODE);

        visiting.add(target);
        boolean hitBranchQuota = false;
        // 直接用现货的候选已经按整单耗材、耗时排好。需要补做中间件时，
        // 在根节点比较实际成功的生产链，防止一个昂贵的中间件被算成“一件原料”。
        boolean compareRootCosts = depth == 0 && !(recipeSource instanceof PlanDiagnostics.Replay)
                && !PinnedRecipeSpec.hasExplicitRecipeConstraint(pinned) && diverse.size() > 1
                && diverse.stream().anyMatch(option -> !option.readyFromStock);
        boolean checkUpstream = depth > 0 && !PinnedRecipeSpec.hasExplicitRecipeConstraint(pinned) && diverse.size() > 1
                && !(recipeSource instanceof PlanDiagnostics.Replay);
        Snapshot winningState = null;
        List<RawStage> winningStages = null;
        RecipeTreeNode winningTree = null;
        CandidateOption winningOption = null;
        OrderCost bestCost = null;
        int comparisonLimit = Integer.MAX_VALUE;
        int position = choices == null ? -1 : choices.position(diverse.size());
        int first = choices == null ? 0 : choices.first(position);
        try {
            for (int i = first; i < diverse.size(); i++) {
                if (searchMillis() > deadlineMs) {
                    sawBudgetAbort = true;
                    break;
                }
                CandidateOption opt = diverse.get(i);
                if (winningOption != null) {
                    if (searchNodes >= comparisonLimit || searchMillis() >= deadlineMs) break;
                    if (RecipeSelection.redundantAfterSuccess(winningOption, opt)) continue;
                    // 中间件只继续找普通工序。整单也已有普通路线时，跳过浇铸及其前置。
                    if (opt.cost.usesSmeltery && (!compareRootCosts || !bestCost.usesSmeltery)
                            || opt.recipe.isRecycle != winningOption.recipe.isRecycle
                            || opt.recipe.outputChance < winningOption.recipe.outputChance
                            || opt.backwardRank > winningOption.backwardRank
                            || opt.recipe.kind == RecipeStep.Kind.CHISEL && winningOption.recipe.kind != RecipeStep.Kind.CHISEL) continue;
                    if (opt.readyFromStock && !betterRoute(opt, opt.cost, winningOption, bestCost)) continue;
                }
                Snapshot snap = new Snapshot(this);
                if (choices != null) choices.remember(position, i, diverse);
                int prevBranchLimit = this.activeBranchNodeLimit;
                // 当后面仍有备选路线时，按 DeepTreeBudgetPolicy 为当前子分支划分受控预算，防止首条深层死分支耗光全局配额导致无法回退到次选路线
                boolean cappedSubBranch = (i + 1 < diverse.size());
                if (cappedSubBranch) {
                    int remGlobal = Math.max(0, prevBranchLimit - this.searchNodes);
                    if (remGlobal > 48) {
                        boolean isForwardPrimary = !opt.recipe.isRecycle
                                && opt.recipe.kind != RecipeStep.Kind.CHISEL
                                && opt.backwardRank == 0;
                        int share = DeepTreeBudgetPolicy.computeSubBranchNodeShare(remGlobal, i, isForwardPrimary);
                        this.activeBranchNodeLimit = this.searchNodes + share;
                    } else {
                        cappedSubBranch = false;
                    }
                }
                this.activeBranchNodeLimit = Math.min(this.activeBranchNodeLimit, comparisonLimit);
                RecipeTreeNode node;
                try {
                    node = depth == 0 && !(recipeSource instanceof PlanDiagnostics.Replay)
                            ? trySiblingRoutes(opt, neededCount, visiting, snap)
                            : tryExecuteCandidate(opt, neededCount, depth, visiting);
                } finally {
                    if (cappedSubBranch && this.searchNodes >= this.activeBranchNodeLimit) {
                        hitBranchQuota = true;
                    }
                    this.activeBranchNodeLimit = prevBranchLimit;
                }
                if (node != null) {
                    if (Double.isFinite(opt.unitCost)) return node;
                    if (winningTree == null && i + 1 == diverse.size()) return node;
                    if (!compareRootCosts && (!checkUpstream || opt.recipe.isTinkersSmelteryRecipe()
                            || !usedAutomaticSmeltery(snap.stageCount, pinnedRecipes))) return node;
                    OrderCost actual = chainCost(snap);
                    if (betterRoute(opt, actual, winningOption, bestCost)) {
                        if (winningTree == null) comparisonLimit = Math.min(activeBranchNodeLimit, searchNodes + MAX_ROUTE_NODES);
                        bestCost = actual;
                        winningOption = opt;
                        winningTree = node;
                        winningState = new Snapshot(this);
                        winningStages = new ArrayList<>(stages);
                    }
                }
                snap.restore(this);
                if (searchNodes > activeBranchNodeLimit || searchNodes > MAX_SEARCH_NODES
                        || DeepTreeBudgetPolicy.isRawStageLimitExceeded(stages.size())) {
                    break;
                }
            }
        } finally {
            visiting.remove(target);
        }

        if (winningState != null) {
            winningState.restore(this);
            stages.clear();
            stages.addAll(winningStages);
            return winningTree;
        }

        // 仅当未受祖先栈、凿子禁令、特定冶炼炉锁、局部子分支配额或全局预算截断影响时，才可安全缓存全局不可合成结论
        if (depth > 0 && visiting.isEmpty() && !forbidChiselRecipes
                && activeSmelteryLock == null && !hitBranchQuota && !sawBudgetAbort
                && searchNodes <= MAX_SEARCH_NODES) {
            uncraftableMemo.add(memoKey);
        }
        return null;
    }

    private static boolean betterRoute(CandidateOption option, OrderCost cost,
                                       CandidateOption best, OrderCost bestCost) {
        if (best == null) return true;
        if (cost.usesSingleUse != bestCost.usesSingleUse) return !cost.usesSingleUse;
        if (option.primitiveFallback && "gt.recipe.blastfurnace".equals(best.recipe.machineId)) return false;
        if (best.primitiveFallback && "gt.recipe.blastfurnace".equals(option.recipe.machineId)) return true;
        if (cost.usesSmeltery == bestCost.usesSmeltery && option.needsFluidPreparation != best.needsFluidPreparation) {
            return !option.needsFluidPreparation;
        }
        // 残料缩批会降低表面工时，不能因此反超同概率、备料更充足的路线。
        if (option.recipe.outputChance < 10000 && option.recipe.outputChance == best.recipe.outputChance
                && option.stockReadiness != best.stockReadiness) return option.stockReadiness > best.stockReadiness;
        int cmp = cost.compareTo(bestCost);
        return cmp < 0 || (cmp == 0 && option.questScore > best.questScore);
    }

    /** 只缓存当前节点的排序依据，回溯或换库存后会重新生成候选。 */
    private static final Comparator<CandidateOption> BASE_RANK = Comparator
            .comparingInt((CandidateOption o) -> o.pinRank)
            .thenComparing(o -> o.cost.usesSingleUse)
            .thenComparingInt(o -> o.recipe.isRecycle ? 1 : 0)
            .thenComparingInt(o -> o.unstockedRemelt ? 1 : 0)
            // 中间件通常采用第一条能做完的路线。即使炉缸已有余液，也先试普通工序。
            .thenComparing(o -> o.cost.usesSmeltery)
            .thenComparingInt(o -> o.primitiveFallback ? 1 : 0)
            .thenComparing(o -> o.needsFluidPreparation)
            .thenComparingInt(o -> o.backwardRank)
            .thenComparingInt(o -> o.chiselRank);

    private record FixedInput(List<ItemKey> alternatives, int count, boolean catalyst, boolean circuit, int number) {}
    private record ExtraOutput(ItemKey item, int count) {}
    private record ProcessKey(String machine, int circuit, List<FixedInput> inputs, ItemKey output,
                              int count, int chance, int slot, List<ExtraOutput> extras) {}

    /**
     * GT 会把用量不同的切削液等拆成独立配方。工件还要加工时，整批就绪度无法区分
     * 直接用蒸馏水和先制雪再取水。只比较同一工序的单流体变体，保留缺液方案供回溯。
     */
    private void preferStockedProcessFluid(List<CandidateOption> options, int quantity,
                                           Map<ItemKey, Integer> pool, Set<ItemKey> ancestors) {
        if (options.size() < 2 || pool.isEmpty()) return;
        Set<ProcessKey> stocked = new HashSet<>();
        Map<CandidateOption, ProcessKey> pending = new HashMap<>();
        for (CandidateOption option : options) {
            RecipeStep recipe = option.recipe;
            if (option.station == null || recipe.kind != RecipeStep.Kind.GT_MACHINE || recipe.isRecycle
                    || recipe.primaryOutput.isFluid() || !recipe.hasFluidInputs()) continue;
            IngredientSpec fluid = null;
            boolean hasWorkpiece = false;
            List<FixedInput> inputs = new ArrayList<>();
            for (IngredientSpec spec : recipe.inputs) {
                if (!spec.alternatives.isEmpty() && spec.alternatives.get(0).isFluid()) {
                    if (fluid != null || spec.nonConsumed || spec.count <= 0) {
                        fluid = null;
                        break;
                    }
                    fluid = spec;
                } else {
                    inputs.add(new FixedInput(spec.alternatives, spec.count, spec.nonConsumed,
                            spec.isProgrammedCircuit, spec.circuitNumber));
                    if (!spec.nonConsumed && !spec.isProgrammedCircuit) hasWorkpiece = true;
                }
            }
            if (fluid == null || !hasWorkpiece) continue;
            List<ExtraOutput> extras = new ArrayList<>();
            for (RecipeStep.ItemAmount extra : recipe.extraOutputs) extras.add(new ExtraOutput(extra.item, extra.count));
            ProcessKey key = new ProcessKey(recipe.machineId, recipe.requiredCircuit, inputs, recipe.primaryOutput,
                    recipe.primaryOutputCount, recipe.outputChance, recipe.primaryOutputSlotIndex, extras);
            long need = (long) fluid.count * orderBatches(recipe, quantity);
            if (need <= Integer.MAX_VALUE && countAvailableSpecInMap(pool, fluid, ancestors, (int) need) >= need) {
                stocked.add(key);
            } else {
                pending.put(option, key);
            }
        }
        pending.forEach((option, key) -> option.needsFluidPreparation = stocked.contains(key));
    }

    private void prepareRanks(List<CandidateOption> options, ItemKey target, String pinned,
                              Set<ItemKey> visiting, Map<ItemKey, Integer> pool) {
        int wave = getIntrinsicWave(target);
        // 无现货时回熔 PE 条会继续追溯到塑料燃料罐。保留手选、现货回熔和无化反配方时的回退。
        boolean preferSynthesis = pinned == null && ProductionPlanner.isMoltenPolyethylene(target)
                && options.stream().anyMatch(o -> ProductionPlanner.usesEthylene(o.recipe));
        boolean hasDirect = false;
        for (CandidateOption o : options) {
            o.pinRank = PinnedRecipeSpec.matchRank(o.recipe, pinned);
            o.readyFromStock = canStartFromStock(o, o.batches, pool, visiting);
            o.unstockedRemelt = preferSynthesis && "gt.recipe.fluidextractor".equals(o.recipe.machineId)
                    && !o.readyFromStock;
            o.backwardRank = computeCandidateBackwardWaveRank(o.recipe, o.batches, wave, visiting, pool);
            if (!o.recipe.isRecycle && o.recipe.kind != RecipeStep.Kind.CHISEL) hasDirect = true;
        }
        for (CandidateOption o : options) {
            if (o.recipe.kind != RecipeStep.Kind.CHISEL) continue;
            o.chiselRank = ChiselPriorityPolicy.computeChiselOrderingRank(true,
                    o.chiselStock >= 0 ? o.chiselStock : countChiselSourceInStock(o.recipe, visiting, pool),
                    requiredChiselSourceCount(o.recipe, o.batches), hasDirect);
        }
    }

    private void rankOptions(List<CandidateOption> options, ItemKey target, int neededCount,
                             String pinned, Set<ItemKey> visiting) {
        Set<ItemKey> ancestors = new HashSet<>(visiting);
        ancestors.add(target);
        for (CandidateOption o : options) {
            o.stockReadiness = scoreStockReadiness(o.recipe, o.batches, ancestors);
            o.cost = OrderCost.estimate(o);
            if (pinned == null) o.questScore = questHints.score(o.recipe);
        }
        if (ProductionPlanner.isBestMaterialToolTarget(target) && (pinned == null || pinned.isEmpty())) {
            // 同等成本下，优先使用现有材料可加工的工具。
            for (CandidateOption o : options) {
                o.stockedBaseReady = canMachineToolFromStockedMaterial(o.recipe, o.batches, visiting);
            }
            options.sort((a, b) -> {
                int cmp = Boolean.compare(a.recipe.isRecycle, b.recipe.isRecycle);
                if (cmp == 0) cmp = a.cost.compareTo(b.cost);
                if (cmp != 0) return cmp;
                cmp = ToolMaterialSelectionPolicy.compareToolCandidates(
                        a.recipe.isRecycle,
                        a.stockedBaseReady,
                        a.recipe.toolQualityScore,
                        RecipeSelection.effectiveDepth(a),
                        a.stockReadiness,
                        RecipeSelection.yieldPenalty(a),
                        b.recipe.isRecycle,
                        b.stockedBaseReady,
                        b.recipe.toolQualityScore,
                        RecipeSelection.effectiveDepth(b),
                        b.stockReadiness,
                        RecipeSelection.yieldPenalty(b));
                if (cmp != 0) return cmp;
                cmp = Integer.compare(RecipeSelection.kindPriority(a.recipe.kind), RecipeSelection.kindPriority(b.recipe.kind));
                if (cmp != 0) return cmp;
                cmp = Integer.compare(a.recipe.minTier, b.recipe.minTier);
                if (cmp != 0) return cmp;
                cmp = Integer.compare(a.recipe.inputs.size(), b.recipe.inputs.size());
                return cmp != 0 ? cmp : RecipeSelection.compareStable(a, b);
            });
        } else {
            boolean rodTarget = RodPriorityPolicy.isRodTypeTarget(target);
            prepareRanks(options, target, pinned, visiting, stock);
            // 限定机器后仍需要在该机器的不同用料方案中选路。具体配方已经由严格过滤锁定。
            boolean flexible = !PinnedRecipeSpec.hasExplicitRecipeConstraint(pinned);
            if (flexible) preferStockedProcessFluid(options, neededCount, stock, ancestors);
            options.sort(BASE_RANK
                    .thenComparingInt(o -> o.recipe.outputChance >= 10000 ? 0 : (10001 - o.recipe.outputChance))
                    // 每一层先比较整批现货，再比较还需补做的加工深度。显式钉选仍按原规则。
                    .thenComparingInt(o -> flexible ? stockRouteRank(o) : 0)
                    .thenComparing(o -> o.cost)
                    .thenComparingInt(o -> o.readyFromStock ? 0 : 1)
                    .thenComparingInt(o -> -o.questScore)
                    .thenComparingInt(o -> RodPriorityPolicy.extruderPriorityRank(rodTarget, o.recipe.machineId))
                    .thenComparingInt(o -> RecipeSelection.effectiveDepth(o) * 100 - o.stockReadiness + RecipeSelection.yieldPenalty(o)
                            + smelteryReactionPenalty(o, neededCount)
                            + fluidSolidifierIngotDetourPenalty(o, neededCount))
                    .thenComparingInt(o -> RecipeSelection.kindPriority(o.recipe.kind))
                    .thenComparingInt(o -> StageMetrics.countCellItemInputs(o.recipe))
                    .thenComparingDouble(o -> o.recipe.consumedInputsPerOutput())
                    .thenComparingInt(o -> o.recipe.minTier)
                    .thenComparingInt(o -> o.recipe.inputs.size())
                    .thenComparing(RecipeSelection::compareStable));
        }
    }

    private static int stockRouteRank(CandidateOption option) {
        if (option.readyFromStock) return 0;
        // 数量不足的材料在可达性图里也可能仅有一层，不能与整批有料等价。
        return option.reachDepth > 0 ? Math.min(4, option.reachDepth) : 4;
    }

    // 仅用于候选排序。用临时账本为每个槽预留数量，避免把一个库存同时算给两个槽。
    private boolean canStartFromStock(CandidateOption option, int batches, Map<ItemKey, Integer> pool,
                                      Set<ItemKey> visiting) {
        if (option.recipe.kind == RecipeStep.Kind.PASSIVE_LINE) return true;
        if (option.stockReadiness < 140 || pool.isEmpty()) return false;
        Map<ItemKey, Integer> allocated = new LinkedHashMap<>();
        for (IngredientSpec spec : IngredientSpec.allocationOrder(option.recipe.inputs)) {
            if (spec.isProgrammedCircuit) continue;
            long need = spec.nonConsumed ? 1 : (long) spec.count * batches;
            for (Map.Entry<ItemKey, Integer> entry : pool.entrySet()) {
                ItemKey key = entry.getKey();
                if (entry.getValue() <= 0 || !spec.accepts(key) || RecipeSelection.matchesAnyVisiting(key, visiting)) continue;
                int used = allocated.getOrDefault(key, 0);
                if (spec.nonConsumed) {
                    if (used >= entry.getValue()) continue;
                    allocated.put(key, used + 1);
                    need = 0;
                    break;
                }
                int reserved = Math.max(used, reservedCount(key));
                int take = (int) Math.min(need, Math.max(0, entry.getValue() - reserved));
                if (key.isFluid() && take < need) continue;
                if (take > 0) allocated.put(key, reserved + take);
                need -= take;
                if (need == 0) break;
            }
            if (need > 0) return false;
        }
        return true;
    }

    private int scoreStockReadiness(RecipeStep recipe, int batches, Set<ItemKey> visiting) {
        int safeBatches = Math.max(1, batches);
        int totalSpecs = 0;
        int scoreSum = 0;
        int missingTools = 0;
        List<ItemKey> occupied = new ArrayList<>();
        for (IngredientSpec spec : recipe.inputs) {
            if (spec.isProgrammedCircuit) continue;
            totalSpecs++;
            if (spec.nonConsumed) {
                if (allocateTool(spec, stock, occupied)) {
                    scoreSum += 140;
                } else {
                    missingTools++;
                }
            } else {
                int reqTotal = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, (long) spec.count * safeBatches));
                int have = countMatchingAny(spec, reqTotal, visiting);
                if (have >= reqTotal) {
                    scoreSum += 220;
                } else if (have >= spec.count) {
                    // 按库存覆盖比例线性缩放部分库存就绪度得分，
                    // 使库存已有 10/12 金属锭的路线显著优于仅剩 2/12 残余矿粉的路线（避免无谓地把锭磨成粉）。
                    scoreSum += 40 + (int) (120L * have / reqTotal);
                } else if (canSatisfyInOneStepFromStock(spec, reqTotal - have, visiting)) {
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
     * 快速一层前瞻（1-ply lookahead）：跨 {@code spec} 的可达替代项检查是否存在单步直接配方，
     * 其所需配料在当前库存中已全部备齐，可一步直接产出 {@code needed} 数量的 {@code spec}。
     */
    private boolean canSatisfyInOneStepFromStock(IngredientSpec spec, int needed, Set<ItemKey> visiting) {
        if (spec == null || spec.alternatives.isEmpty() || needed <= 0) return false;
        int checkedAlts = 0;
        for (ItemKey target : spec.alternatives) {
            if (target == null || RecipeSelection.matchesAnyVisiting(target, visiting)) continue;
            if (reachability != null && !reachability.isReachable(target)) continue;
            if (checkedAlts++ >= 24) break;
            List<RecipeStep> subRecipes = recipesFor(target);
            if (subRecipes == null || subRecipes.isEmpty()) continue;
            int checked = 0;
            for (RecipeStep sub : subRecipes) {
                if (checked >= 8) break;
                if (sub.isRecycle || !sub.primaryOutput.matches(target)) continue;
                if (reachability != null && reachability.getRecipeDepth(sub) < 0) continue;
                if (findBestStationFor(sub) == null
                        && sub.kind != RecipeStep.Kind.CRAFTING_2X2
                        && sub.kind != RecipeStep.Kind.CHISEL) {
                    continue;
                }
                checked++;
                int subBatches = orderBatches(sub, needed);
                boolean allInStock = true;
                List<ItemKey> occupied = new ArrayList<>();
                for (IngredientSpec subIn : sub.inputs) {
                    if (subIn.isProgrammedCircuit) continue;
                    if (subIn.nonConsumed) {
                        if (!allocateTool(subIn, stock, occupied)) {
                            allInStock = false;
                            break;
                        }
                    } else {
                        int subReq = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, (long) subIn.count * subBatches));
                        if (countMatchingAny(subIn, subReq, visiting) < subReq) {
                            allInStock = false;
                            break;
                        }
                    }
                }
                if (allInStock) return true;
            }
        }
        return false;
    }

    private int countMatchingAny(IngredientSpec spec, int cap) {
        return countMatchingAny(spec, cap, null);
    }

    private int countMatchingAny(IngredientSpec spec, int cap, Set<ItemKey> visiting) {
        int sum = 0;
        // 每份库存只计一次。矿辞中同一物品可能同时匹配具体材质和通配项。
        for (Map.Entry<ItemKey, Integer> entry : stock.entrySet()) {
            ItemKey item = entry.getKey();
            if (entry.getValue() <= 0 || !spec.accepts(item) || RecipeSelection.matchesAnyVisiting(item, visiting)) continue;
            int available = getAvailableStockForCurrentLock(item, visiting);
            if (available >= cap - sum) return cap;
            sum += available;
        }
        return sum;
    }

    private OrderCost chainCost(Snapshot start) {
        double material = 0;
        for (var used : baseUsed.entrySet()) {
            int delta = used.getValue() - start.baseUsed.getOrDefault(used.getKey(), 0);
            if (delta > 0) material += RecipeStep.materialUnits(used.getKey(), delta);
        }
        return OrderCost.forChain(material, stages.subList(start.stageCount, stages.size()));
    }

    /** 从同一份初始库存比较整单。只在根节点重放，避免每个中间件都再展开一棵搜索树。 */
    private RecipeTreeNode trySiblingRoutes(CandidateOption opt, int needed, Set<ItemKey> visiting, Snapshot start) {
        choices = new SiblingChoices();
        try {
            RecipeTreeNode best = null;
            Snapshot winner = null;
            List<RawStage> work = null;
            OrderCost cost = null;
            for (int trial = 0; ; trial++) {
                optionalReplay = best != null;
                RecipeTreeNode result = tryExecuteCandidate(opt, needed, 0, visiting);
                optionalReplay = false;
                if (result != null) {
                    if (best == null && (choices.latest == null || stages.size() == start.stageCount + 1)) return result;
                    OrderCost actual = chainCost(start);
                    if (best == null || actual.improvesRoute(cost, baseUsed.keySet(), winner.baseUsed.keySet())) {
                        best = result;
                        winner = new Snapshot(this);
                        work = new ArrayList<>(stages.subList(start.stageCount, stages.size()));
                        cost = actual;
                    }
                }
                // 尚无可执行路线时维持原来的最短回退。找到后只用剩余配额优化，超限仍可用已核对的方案。
                if (best == null) {
                    if (!choices.advance()) break;
                } else {
                    if (optionalAttempts >= MAX_ROUTE_REPLAYS || !choices.compareNext()) break;
                    // 全单共用一次优化额度。已得到可行结果后，不让可选的重放占满大仓库的整轮规划。
                    if (optimizationClock == null) optimizationClock = new ShortageClock(SHORT_SEARCH_TIME_MS);
                    if (optimizationClock.elapsedMillis() >= REPLAY_TIME_MS) break;
                    optionalAttempts++;
                }
                if (trial == 0) activeBranchNodeLimit = Math.min(activeBranchNodeLimit, searchNodes + MAX_ROUTE_NODES);
                if (trial >= MAX_ROUTE_REPLAYS || budgetExceeded()) {
                    if (best == null) sawBudgetAbort = true;
                    break;
                }
                start.restore(this);
            }
            if (winner != null) {
                start.restore(this);
                winner.restore(this);
                stages.addAll(work);
            }
            return best;
        } finally {
            optionalReplay = false;
            choices = null;
        }
    }

    private RecipeTreeNode tryExecuteCandidate(CandidateOption opt, int neededCount, int depth, Set<ItemKey> visiting) {
        RecipeStep recipe = opt.recipe;
        int minBatches = batchesFor(recipe, neededCount);
        if ((long) minBatches * recipe.primaryOutputCount > Integer.MAX_VALUE) {
            stageLimitReached = sawBudgetAbort = true;
            return null;
        }
        // 多批次阶段的分块拆分检查：
        // 1. 按实测输入仓单槽容量分波，未知容量沿用默认值。
        // 2. 背包槽位占用分块（例如合成 128 个水泥需要 32 个不可堆叠的粘土水桶，超过 18 格上限）
        // 3. 可复用返还容器分波次执行（例如仅靠手头 1-4 个可复用空桶 + 水源循环合成 128 个水泥）
        if (minBatches > 1 && recipe.outputChance >= 10000) {
            int bucketSlots = ProductionPlanner.bucketSlotsPerBatch(recipe);
            int maxChunkBatches = bucketSlots > 0
                    ? Math.min(minBatches, Math.max(1, ProductionPlanner.BUCKETS_PER_WAVE / bucketSlots)) : minBatches;
            maxChunkBatches = Math.min(maxChunkBatches, StageMetrics.handCraftWaveBatches(recipe));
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
            int inputLimit = StageMetrics.inputFluidLimit(recipe, opt.station, stations, maxFluidInPerBatch);
            if (maxFluidInPerBatch > 0 && (long) maxFluidInPerBatch * minBatches > inputLimit) {
                maxChunkBatches = Math.min(maxChunkBatches, Math.max(1, inputLimit / maxFluidInPerBatch));
            }

            // 2) 背包槽位容量上限
            int totalSlotsNeeded = ProductionPlanner.estimateStageInputSlots(recipe, minBatches);
            if (totalSlotsNeeded > ProductionPlanner.MAX_INVENTORY_SLOTS_PER_STAGE) {
                int lo = 1, hi = minBatches;
                while (lo < hi) {
                    int mid = (lo + hi + 1) >>> 1;
                    if (ProductionPlanner.estimateStageInputSlots(recipe, mid) <= ProductionPlanner.MAX_INVENTORY_SLOTS_PER_STAGE) {
                        lo = mid;
                    } else {
                        hi = mid - 1;
                    }
                }
                maxChunkBatches = Math.min(maxChunkBatches, Math.max(1, lo));
            }

            // 3) 可复用返还容器单波次上限：
            // 若该配方会在 extraOutputs 中返还非流体容器（如 clayBucketFired / minecraft:bucket），
            // 则按该槽实际接受的容器材质池估算单波次上限；当上游工序（如混凝土桶同时占用另一只空桶）
            // 仍需要更多并发桶位、或迫使上游多造本可循环复用的空桶时，波次循环会无损回滚并动态缩小单波次大小。
            List<IngredientSpec> stackOneContainerInputs = null;
            if (!recipe.extraOutputs.isEmpty()) {
                for (RecipeStep.ItemAmount ret : recipe.extraOutputs) {
                    if (ret == null || ret.count <= 0 || ret.item.isFluid() || ret.item.isSmelteryFluid()) continue;
                    for (IngredientSpec spec : recipe.inputs) {
                        if (spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) continue;
                        ItemKey inKey = spec.alternatives.get(0);
                        if (inKey.isFluid() || inKey.isSmelteryFluid() || ProductionPlanner.estimateMaxStackSize(inKey) > 1) continue;
                        int reqTotal = spec.count * minBatches;
                        int ownedFilled = countMatchingAny(spec, reqTotal, visiting);
                        if (ownedFilled < reqTotal) {
                            isReusableContainerWave = true;
                            if (stackOneContainerInputs == null) stackOneContainerInputs = new ArrayList<>(2);
                            if (!stackOneContainerInputs.contains(spec)) stackOneContainerInputs.add(spec);
                            int ownedEmpty = countOwnedEmptyContainersForSpec(ret.item, spec, visiting);
                            int physicalPool = ownedFilled + ownedEmpty;
                            int cycleBatches = Math.max(1, physicalPool / Math.max(1, spec.count));
                            if (cycleBatches < maxChunkBatches) {
                                maxChunkBatches = cycleBatches;
                            }
                        }
                    }
                }
            }

            if (maxChunkBatches < minBatches || (isReusableContainerWave && minBatches > 1)) {
                int numChunks = 1 + (minBatches - 1) / Math.max(1, maxChunkBatches);
                int maxStageCap = ProductionPlanner.MAX_RAW_STAGES;
                if (numChunks > maxStageCap - stages.size()) {
                    stageLimitReached = sawBudgetAbort = true;
                    return null;
                }
                int remainingBatches = minBatches;
                List<RecipeTreeNode> waves = new ArrayList<>(numChunks);
                int totalProduced = 0;
                int prevWaveStageIdx = -1;
                while (remainingBatches > 0) {
                    if (budgetExceeded() || stages.size() >= maxStageCap) {
                        return null;
                    }
                    int chunkBatches = Math.min(remainingBatches, maxChunkBatches);
                    // 库存里已有部分现成满桶（如 1 桶混凝土 + 1 只空桶）时，先消化现有满桶释放空桶，再进入循环周转。
                    if (isReusableContainerWave && stackOneContainerInputs != null) {
                        for (IngredientSpec spec : stackOneContainerInputs) {
                            int ownedFilled = countMatchingAny(spec, remainingBatches * spec.count, visiting);
                            int stockedBatches = ownedFilled / Math.max(1, spec.count);
                            if (stockedBatches > 0 && stockedBatches < chunkBatches) {
                                chunkBatches = stockedBatches;
                            }
                        }
                    }
                    int stageBefore = stages.size();
                    RecipeTreeNode chunkNode;
                    if (isReusableContainerWave && chunkBatches > 1) {
                        Snapshot waveSnap = new Snapshot(this);
                        chunkNode = null;
                        int attempt = chunkBatches;
                        while (attempt >= 1) {
                            chunkNode = executeSingleBatchGroup(
                                    opt, attempt * recipe.primaryOutputCount, attempt, attempt, depth, visiting);
                            if (chunkNode != null) {
                                if (attempt > 1 && craftedReturnedContainer(stageBefore, recipe)) {
                                    // 多批并发迫使上游新造了本可循环复用的空容器，回退并缩小单波次规模以优先复用已有容器。
                                    waveSnap.restore(this);
                                    chunkNode = null;
                                } else {
                                    chunkBatches = attempt;
                                    if (attempt < maxChunkBatches) maxChunkBatches = attempt;
                                    break;
                                }
                            } else {
                                waveSnap.restore(this);
                            }
                            if (attempt == 1) break;
                            attempt = attempt <= 3 ? attempt - 1 : attempt / 2;
                        }
                    } else {
                        chunkNode = executeSingleBatchGroup(
                                opt, chunkBatches * recipe.primaryOutputCount, chunkBatches, chunkBatches, depth, visiting);
                    }
                    if (chunkNode == null) {
                        return null;
                    }
                    // 按容量拆开的是本步，不是整棵原料树。让各波次独立的底层材料仍能合并。
                    int waveMainStageIdx = stages.size() - 1;
                    if (waveMainStageIdx >= stageBefore) {
                        RawStage waveMain = stages.get(waveMainStageIdx);
                        waveMain.keepUnmerged = true;
                        if (prevWaveStageIdx >= 0 && (isReusableContainerWave || bucketSlots > 0)) {
                            // 桶位和返还物由 StageDependencies 按实际消耗建边。只把周转步骤
                            // 挂在上一波之后，不能假定第一个子步骤就是打水或重装容器。
                            waveMain.explicitDeps.add(prevWaveStageIdx);
                            for (int j = stageBefore; j < waveMainStageIdx; j++) {
                                RawStage supply = stages.get(j);
                                if (supply.recipe.kind == RecipeStep.Kind.WATER_FILL
                                        || supply.recipe.primaryOutput.isWaterOrConcreteBucket()
                                        || (isReusableContainerWave && stageTouchesReturnedContainer(supply, waveMain))) {
                                    supply.keepUnmerged = true;
                                    supply.explicitDeps.add(prevWaveStageIdx);
                                }
                            }
                        }
                        prevWaveStageIdx = waveMainStageIdx;
                    }
                    waves.add(chunkNode);
                    totalProduced += chunkNode.craftedCount;
                    remainingBatches -= chunkBatches;
                }
                if (!waves.isEmpty()) {
                    String note = RecipeTreeNode.productionNote(recipe, opt.station, minBatches, true);
                    return new RecipeTreeNode(
                            recipe.primaryOutput, neededCount, 0, totalProduced,
                            recipe, opt.station, minBatches, false, false, note, RecipeTreeNode.waveInputs(waves));
                }
            }
        }

        // 对于概率产出配方（如高压釜 80%、化学浸洗机 70%、洗矿机 33%、筛选机 15-50%），
        // 适度超额投料以保证高可靠性，同时保持 expectedOutputCount = neededCount，
        // 使实际执行一旦凑够 neededCount 即可提前完成。
        int batches = orderBatches(recipe, neededCount);
        if (batches > minBatches) {
            int stockedBatches = batches;
            for (IngredientSpec input : recipe.inputs) {
                if (input.isProgrammedCircuit || input.nonConsumed || input.count <= 0) continue;
                int available = countMatchingAny(input, Integer.MAX_VALUE, visiting);
                stockedBatches = Math.min(stockedBatches, available / input.count);
            }
            if (stockedBatches >= minBatches && stockedBatches < batches) {
                // 现货本身也会使原料在可达图中亮起。用实际缺口试排上游，缺设备、缺矿或成环时退回现货。
                if (canSatisfyStepWithoutAncestorCycle(recipe, batches, recipe.primaryOutput, visiting, stock, false)) {
                    Snapshot before = new Snapshot(this);
                    paddedChance = true;
                    var full = executeSingleBatchGroup(opt, neededCount, minBatches, batches, depth, visiting);
                    if (full != null) return full;
                    before.restore(this);
                }
                batches = stockedBatches;
            }
            paddedChance |= batches > minBatches;
        }
        return executeSingleBatchGroup(opt, neededCount, minBatches, batches, depth, visiting);
    }

    private RecipeTreeNode executeSingleBatchGroup(CandidateOption opt, int neededCount, int minBatches, int batches,
                                                   int depth, Set<ItemKey> visiting) {
        RecipeStep recipe = opt.recipe;

        Map<ItemKey, Integer> consumedForStage = new LinkedHashMap<>();
        Map<ItemKey, Integer> reservedForStage = new LinkedHashMap<>();
        List<ItemKey> toolsForStage = new ArrayList<>();
        Set<Integer> explicitDepsForStage = new LinkedHashSet<>();
        List<RecipeTreeNode> childNodes = new ArrayList<>();
        boolean metered = false;

        // 识别“纯流体输入 + 不消耗催化剂”的机器配方（例如带板模/锭模的流体固化机）：
        // 严格区分 144L 熔融金属单单元精确小批次与 >1000L 大宗整桶流体池：
        // 1) 若 totalRequired <= 1000L 且不存在 >1000L 大宗流体池 -> 按 1:1 精确计量，零浪费（标记为 keepUnmerged）。
        // 2) 可控的直连固化器可按需使用背包中的 GT 大单元。其他大宗流体池优先尝试拆分出一个专属的 <=1000L
        //    上游小批次（例如单独熔化 1 个铂锭 -> 144L 装入 1 个精确非满单元，实现 0L 贵金属浪费）。
        // 3) 仅当从 >1000L 大宗流体池取液（或 totalRequired > 1000L）时 -> 按可整除固化的精确余量预留
        //    (maxPoured / batchFluid) * batchFluid（如 2160L -> 2880L，仅多预留 +720L 而非 +840L），并做精确 FIFO 批次追踪。
        boolean hasConsumedSolidInput = false;
        boolean hasNonConsumedCatalyst = false;
        int totalConsumedSolidSpecs = 0;
        for (IngredientSpec sp : recipe.inputs) {
            if (sp.isProgrammedCircuit) continue;
            if (sp.nonConsumed) {
                hasNonConsumedCatalyst = true;
            } else if (!sp.alternatives.isEmpty() && !sp.alternatives.get(0).isFluid()
                    && !sp.alternatives.get(0).isSmelteryFluid()) {
                hasConsumedSolidInput = true;
                totalConsumedSolidSpecs++;
            }
        }
        boolean fluidOnlyWithCatalyst = recipe.isMachineRecipe() && hasNonConsumedCatalyst && !hasConsumedSolidInput;
        // 记录目标站点的物理固体输入槽容量与机器/匠魂整批粒度标志，严控单阶段跨矿辞变体混装
        boolean isMachineOrTicRecipe = recipe.isMachineRecipe() || recipe.isTinkersRecipe() || recipe.isTinkersSmelteryRecipe();
        int stationSolidSlotCap = opt.station != null && (opt.station.type == StationType.GT_SINGLEBLOCK
                || opt.station.type == StationType.ENDER_IO)
                ? Math.max(1, opt.station.getItemInputSlots())
                : Integer.MAX_VALUE;
        // 配料表仍按实物扣空容器。预算中仅补回它自己占的那一项，不给普通配方额外槽位。
        if (stationSolidSlotCap != Integer.MAX_VALUE && recipe.inventoryOnlyContainer() != null) stationSolidSlotCap++;
        int seenConsumedSolidSpecs = 0;

        // 当下游工序为匠魂浇铸台/浇铸盆（携带 linkedSmelteryPos）或炉内合金（携带特定 TIC_SMELTERY 坐标）时，
        // 将其上游所有熔融金属（TIC_SMELTERY_ALLOY / TIC_SMELTERY_MELT）强绑定至同一座物理冶炼炉控制器。
        BlockPos3 prevSmelteryLock = this.activeSmelteryLock;
        String prevAllowedAlloy = this.activeAllowedSmelteryAlloy;
        if ((recipe.kind == RecipeStep.Kind.TIC_CASTING_TABLE || recipe.kind == RecipeStep.Kind.TIC_CASTING_BASIN)
                && opt.station != null && opt.station.getLinkedSmelteryPos() != null) {
            this.activeSmelteryLock = opt.station.getLinkedSmelteryPos();
            this.activeAllowedSmelteryAlloy = null;
        } else if (recipe.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY && opt.station != null) {
            this.activeSmelteryLock = opt.station.pos;
            this.activeAllowedSmelteryAlloy = recipe.primaryOutput != null
                    ? recipe.primaryOutput.getSmelteryFluidName()
                    : null;
        } else if (recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT && opt.station != null) {
            this.activeSmelteryLock = opt.station.pos;
        }
        try {
        List<IngredientSpec> allocationOrder = recipeSource instanceof PlanDiagnostics.Replay
                ? ((PlanDiagnostics.Replay) recipeSource).allocationOrder(recipe)
                : IngredientSpec.allocationOrder(recipe.inputs);
        int[] order = siblingOrder(recipe, allocationOrder, batches, visiting);
        List<List<RecipeTreeNode>> bySlot = order == null ? null
                : new ArrayList<>(Collections.nCopies(order.length, null));
        for (int i = 0; i < allocationOrder.size(); i++) {
            int slot = order == null ? i : order[i];
            IngredientSpec spec = chosenInput(allocationOrder.get(slot));
            List<RecipeTreeNode> slotNodes = childNodes;
            if (bySlot != null) {
                slotNodes = new ArrayList<>(1);
                bySlot.set(slot, slotNodes);
            }
            if (spec.isProgrammedCircuit) {
                continue;
            }
            if (spec.nonConsumed) {
                int uses = recipe.isCraftingRecipe() || recipe.isTreeFarm() ? batches : 0;
                GtCraftTools.Role handRole = recipe.isCraftingRecipe() ? GtCraftTools.roleOf(spec) : null;
                boolean handTool = handRole != null;
                // 若玩家已配置该工具的首选材质或直连样板，则按整单累计耐久缺口提前规划替换工具，避免中途碎裂引发整单重规划；
                // 未配置材质偏好时仍优先用完手头残损工具，不强行在开工前弹窗打断。
                boolean planReplacementUpfront = handTool && uses > 0
                        && (craftTools.get(handRole) != null || hasDirectPin(handRole.key()));
                ItemKey matchedTool = findExistingAlternative(spec, (handTool && !planReplacementUpfront) ? 1 : uses, toolsForStage);
                if (handTool && !planReplacementUpfront && matchedTool == null) matchedTool = observedTool(spec, toolsForStage);
                if (matchedTool != null) {
                    int left = remainingToolUses.getOrDefault(matchedTool, Integer.MAX_VALUE);
                    if (uses > 0) remainingToolUses.computeIfPresent(matchedTool, (k, n) -> Math.max(0, n - uses));
                    reserveTool(toolsForStage, matchedTool);
                    slotNodes.add(left < uses ? RecipeTreeNode.wornTool(matchedTool, left)
                            : RecipeTreeNode.fromStock(matchedTool, 1, true));
                } else {
                    // 用基础材料自动合成缺失的 GT 工具 / 模具 / 透镜。
                    ProducedAlt craftedTool = tryProduceToolOrCatalyst(spec, depth + 1, visiting, recipe.isCraftingRecipe());
                    if (craftedTool == null) {
                        ItemKey worn = findExistingAlternative(spec, 0, toolsForStage);
                        if (worn != null && uses > 0) {
                            wornToolReason = RtsI18n.zhEnf("工具 %s 剩余可用 %d 次，本工序需 %d 次，无法补做。",
                                    "Tool %s has %d uses left, this step needs %d and no replacement can be made.",
                                    worn.displayName, remainingToolUses.getOrDefault(worn, 0), uses);
                        }
                        return null;
                    }
                    // Fresh tool material and durability are only known once crafted. The crafting
                    // action checks the actual tool again before every batch.
                    remainingToolUses.remove(craftedTool.item);
                    reserveTool(toolsForStage, craftedTool.item);
                    slotNodes.add(handTool ? craftedTool.node.asTool() : craftedTool.node);
                }
                continue;
            }

            if ((long) spec.count * batches > Integer.MAX_VALUE) return null;
            int totalRequired = spec.count * batches;
            if (spec.consumptionChance < 10000 && recipe.hasFixedConsumption() && batches > 1) {
                paddedChance = true;
                if (minimumBatchesOnly || spec.consumptionChance == 0) {
                    totalRequired = spec.plannedAmount(batches, countMatchingAny(spec, totalRequired, visiting), true);
                }
            }
            if (totalRequired <= 0) continue;

            // 炉内熔液按 mB 补差额，不要求库存凑够整个浇铸量，也不走 GT 单元装卸。
            boolean isTankFluid = !spec.alternatives.isEmpty() && spec.alternatives.get(0).isFluid();
            boolean isFluidInput = isTankFluid || (!spec.alternatives.isEmpty() && spec.alternatives.get(0).isSmelteryFluid());
            // 递减剩余未解析固体配料数并计算当前配料的单批整倍数粒度单位
            if (!isFluidInput) {
                seenConsumedSolidSpecs++;
            }
            int remainingOtherSolidSpecs = isFluidInput
                    ? 0
                    : Math.max(0, totalConsumedSolidSpecs - seenConsumedSolidSpecs);
            int quantumUnit = OreDictVariantQuantizationPolicy.computeBatchQuantumUnit(
                    isMachineOrTicRecipe, isFluidInput, spec.count);
            RecipeTreeNode childNode = null;

            ItemKey carried = fluidOnlyWithCatalyst && isTankFluid && totalRequired <= SolidifierCycle.MAX_CELL_MB
                    && SolidifierCycle.canMeter(opt.station, recipe)
                    ? carriedFluid(spec, totalRequired, stock, visiting, opt.station) : null;
            if (carried != null) {
                // 已核验单件和本分支可用量，按实机选取足够的最小单元，不混入其他流体。
                metered = true;
                int earlier = takeAvailable(carried, totalRequired, visiting, spec.count);
                consumedForStage.merge(carried, totalRequired, Integer::sum);
                reservedForStage.merge(carried, totalRequired, Integer::sum);
                childNode = RecipeTreeNode.allocated(carried, totalRequired, earlier, false);
            } else if (fluidOnlyWithCatalyst && isTankFluid && (totalRequired % 1000 != 0)) {
                int batchFluid = Math.max(1, spec.count);
                int existingFluidPool = countMatchingAny(spec, 1001);

                if (totalRequired <= 1000) {
                    boolean inPlanProducerExists = hasInPlanFluidProducer(spec);
                    if (existingFluidPool <= 0) {
                        // 精确 1:1 小批次（如 144L 熔融铂或 576L 熔融钢）：直接抽取装入 1 个精确容量的非满单元。
                        int stageStart = stages.size();
                        childNode = satisfyConsumedIngredient(spec, totalRequired, depth + 1, visiting, consumedForStage, reservedForStage);
                        if (childNode != null) {
                            markExactSmallFluidProducers(stageStart, spec);
                            reserveSingleCellOverproductionForSolidifier(stageStart, spec, totalRequired, batchFluid,
                                    reservedForStage, visiting);
                        }
                    } else if (existingFluidPool <= 1000 && !inPlanProducerExists) {
                        // 纯 t=0 初始库存小量流体（无计划内上游产液阶段）：按实际需求扣减初始库存
                        childNode = satisfyConsumedIngredient(spec, totalRequired, depth + 1, visiting, consumedForStage, reservedForStage);
                    } else {
                        // 流体固化器会倒入整只单元。把小批次单独装入一个单元，避免误用其他工序预留的余量。
                        childNode = tryProduceDedicatedSmallFluidBatch(
                                spec, totalRequired, batchFluid, depth + 1, visiting,
                                consumedForStage, reservedForStage, explicitDepsForStage);
                        if (childNode == null) {
                            // 无可用的小批次上游生产配方：按单只单元可完全固化的整数倍上限整包预留，防止下游工序双花同一只 UFC
                            int maxSolidifiable = Math.max(totalRequired, (1000 / batchFluid) * batchFluid);
                            childNode = satisfyBufferedBulkFluid(
                                    spec, totalRequired, maxSolidifiable, depth + 1, visiting,
                                    consumedForStage, reservedForStage);
                        }
                    }
                } else {
                    // totalRequired > 1000L（将倾倒 ceil(req/1000) * 1000L 单元）：按 batchFluid 的整数倍预留可完全固化的余量
                    // （例如 2160L @ 144L -> 2880L，+720L 而非 +840L；剩余不足 144L 的 120L 会被自动回收）。
                    int maxPoured = ((totalRequired + 999) / 1000) * 1000;
                    int maxSolidifiable = Math.max(totalRequired, (maxPoured / batchFluid) * batchFluid);
                    childNode = satisfyBufferedBulkFluid(
                            spec, totalRequired, maxSolidifiable, depth + 1, visiting,
                            consumedForStage, reservedForStage);
                }
            } else {
                // 若当前步骤为 Chisel 雕琢，向子配料传递 forbidChiselChild=true 禁止连续二跳凿子雕琢；
                // 同时传入 整批粒度单位与剩余机器输入槽预算约束
                List<RecipeTreeNode> parts = allocateIngredient(spec, totalRequired, depth + 1, visiting,
                        consumedForStage, reservedForStage, recipe.kind == RecipeStep.Kind.CHISEL,
                        quantumUnit, remainingOtherSolidSpecs, toolsForStage.size(), stationSolidSlotCap);
                if (parts == null) return null;
                slotNodes.addAll(parts);
                continue;
            }

            if (childNode == null) {
                return null;
            }
            slotNodes.add(childNode);
        }
        if (bySlot != null) bySlot.forEach(childNodes::addAll);
        } finally {
            // 退出当前候选步骤时无条件还原外层冶炼炉绑定锁与允许合金上下文
            this.activeSmelteryLock = prevSmelteryLock;
            this.activeAllowedSmelteryAlloy = prevAllowedAlloy;
        }

        if (DeepTreeBudgetPolicy.isRawStageLimitExceeded(stages.size())) {
            stageLimitReached = sawBudgetAbort = true;
            return null;
        }
        // 持续供液按实际缺口收取，不能凭一份 1,000 L 的显示批量给后续工序预支余量。
        int producedTotal = recipe.kind == RecipeStep.Kind.PASSIVE_LINE && recipe.primaryOutput.isFluid()
                ? neededCount : recipe.outputChance < 10000
                ? Math.max(neededCount, minBatches * recipe.primaryOutputCount)
                : batches * recipe.primaryOutputCount;
        creditProducedStock(recipe.primaryOutput, producedTotal, opt.station);
        for (RecipeStep.ItemAmount actualExtra : resolveActualExtraOutputs(recipe, batches, consumedForStage)) {
            if (actualExtra.count > 0 && collectableExtra(recipe, opt.station, actualExtra.item)) {
                creditProducedStock(actualExtra.item, actualExtra.count, opt.station);
            }
        }

        RawStage raw = new RawStage(recipe, opt.station, batches, producedTotal,
                consumedForStage, reservedForStage, toolsForStage, explicitDepsForStage);
        raw.keepUnmerged = metered; // 每道工序都必须能由一只实装单元独立供应。
        raw.fallback = opt.fallback();
        stages.add(raw);
        String note = RecipeTreeNode.productionNote(recipe, opt.station, batches, false);
        for (var supply : recipe.supplied().entrySet()) {
            boolean fluid = supply.getKey().isFluid();
            note += (fluid ? RtsI18n.zhEn(" · 管道供应 ", " · Piped ")
                    : recipe.kind == RecipeStep.Kind.TIC_CASTING_TABLE ? RtsI18n.zhEn(" · 台上已有 ", " · On table ")
                    : RtsI18n.zhEn(" · 机内常驻 ", " · Installed "))
                    + supply.getKey().displayName + " ×" + supply.getValue() + (fluid ? " L" : "");
        }
        for (var input : recipe.inputs) {
            if (input.consumptionChance < 10000) note += RtsI18n.zhEn(" · 概率消耗 ", " · Chance to consume ")
                    + input.label + " " + input.consumptionChance / 100.0 + "%";
        }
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

    private static final ItemKey IRON_EMPTY_BUCKET = ItemKey.of("minecraft:bucket", 0, "Bucket");
    private static final ItemKey CLAY_EMPTY_BUCKET = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket");

    static boolean isEmptyBucketKey(ItemKey key) {
        if (key == null || key.registryId == null) return false;
        return "minecraft:bucket".equals(key.registryId)
                || "IguanaTweaksTConstruct:clayBucketFired".equals(key.registryId);
    }

    static ItemKey filledBucketEmptyContainer(ItemKey key) {
        if (key == null || key.registryId == null) return null;
        String reg = key.registryId;
        if ("minecraft:water_bucket".equals(reg)
                || "minecraft:milk_bucket".equals(reg)
                || "minecraft:lava_bucket".equals(reg)
                || "dreamcraft:dreamcraft_Concrete_bucket".equals(reg)) {
            return IRON_EMPTY_BUCKET;
        }
        if ("IguanaTweaksTConstruct:clayBucketWater".equals(reg)
                || "IguanaTweaksTConstruct:clayBucketMilk".equals(reg)
                || "dreamcraft:clayBucketConcrete".equals(reg)
                || "IguanaTweaksTConstruct:clayBucketConcrete".equals(reg)) {
            return CLAY_EMPTY_BUCKET;
        }
        return null;
    }

    private static boolean isNonContainerWaterItem(ItemKey key) {
        if (key == null || key.registryId == null) return false;
        if (filledBucketEmptyContainer(key) != null) return false;
        String lower = key.registryId.toLowerCase(Locale.ROOT);
        return lower.contains("freshwater")
                || (key.isFilledWaterBucket() && !isEmptyBucketKey(key));
    }

    private static boolean collectableExtra(RecipeStep recipe, WorldStation station, ItemKey item) {
        if (station == null || !recipe.isMachineRecipe() || recipe.isProductionLineRecipe()) return true;
        var proxy = com.gtnhrts.production.lines.ProductionLineStore.get().findSingleMachineProxy(station.pos);
        return proxy == null || !proxy.routesOutput(recipe.primaryOutput)
                || com.gtnhrts.production.lines.ProductionLineRecipeBridge.routedExtra(proxy, recipe.primaryOutput, item)
                && com.gtnhrts.production.lines.ProductionLineRecipeBridge.canDeliver(proxy, item);
    }

    /**
     * 按本阶段实际消耗的桶材质解析真实返还副产物（例如聚合配方默认声明返还铁桶，但实际消耗陶混凝土桶或陶水桶时
     * 必须按实际数量返还陶空桶；同一批混用铁/陶时按各自实耗数量分别返还；未声明返还的配方绝不虚增空桶）。
     */
    static List<RecipeStep.ItemAmount> resolveActualExtraOutputs(RecipeStep recipe,
                                                                 int batches,
                                                                 Map<ItemKey, Integer> consumedForStage) {
        if (recipe == null || recipe.extraOutputs.isEmpty() || batches <= 0) {
            return Collections.emptyList();
        }
        List<RecipeStep.ItemAmount> result = new ArrayList<>(recipe.extraOutputs.size());
        if (!recipe.isCraftingRecipe() || consumedForStage == null || consumedForStage.isEmpty()) {
            for (RecipeStep.ItemAmount extra : recipe.extraOutputs) {
                if (extra != null && extra.count > 0) {
                    result.add(new RecipeStep.ItemAmount(extra.item, extra.count * batches));
                }
            }
            return result;
        }

        int declaredBucketTotal = 0;
        int declaredIronBuckets = 0;
        int declaredClayBuckets = 0;
        ItemKey fallbackDeclaredBucket = null;
        for (RecipeStep.ItemAmount extra : recipe.extraOutputs) {
            if (extra == null || extra.count <= 0) continue;
            int total = extra.count * batches;
            if (isEmptyBucketKey(extra.item)) {
                declaredBucketTotal += total;
                if ("minecraft:bucket".equals(extra.item.registryId)) declaredIronBuckets += total;
                else if ("IguanaTweaksTConstruct:clayBucketFired".equals(extra.item.registryId)) declaredClayBuckets += total;
                if (fallbackDeclaredBucket == null) fallbackDeclaredBucket = extra.item;
            } else {
                result.add(new RecipeStep.ItemAmount(extra.item, total));
            }
        }
        if (declaredBucketTotal <= 0) {
            return result;
        }

        int ironFilled = 0;
        int clayFilled = 0;
        int nonContainerWater = 0;
        for (Map.Entry<ItemKey, Integer> e : consumedForStage.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            ItemKey container = filledBucketEmptyContainer(e.getKey());
            if (IRON_EMPTY_BUCKET.equals(container)) {
                ironFilled += e.getValue();
            } else if (CLAY_EMPTY_BUCKET.equals(container)) {
                clayFilled += e.getValue();
            } else if (isNonContainerWaterItem(e.getKey())) {
                nonContainerWater += e.getValue();
            }
        }

        int knownFilled = ironFilled + clayFilled;
        if (knownFilled > 0) {
            int emitIron;
            int emitClay;
            if (knownFilled <= declaredBucketTotal) {
                emitIron = ironFilled;
                emitClay = clayFilled;
                int unallocated = declaredBucketTotal - knownFilled;
                if (unallocated > 0 && nonContainerWater == 0 && fallbackDeclaredBucket != null) {
                    if ("minecraft:bucket".equals(fallbackDeclaredBucket.registryId)) emitIron += unallocated;
                    else emitClay += unallocated;
                }
            } else {
                // 优先满足配方已显式声明的桶种，再按剩余返还名额分配给实际消耗的桶。
                emitIron = Math.min(ironFilled, declaredIronBuckets);
                emitClay = Math.min(clayFilled, declaredClayBuckets);
                int rem = declaredBucketTotal - emitIron - emitClay;
                if (rem > 0) {
                    int addIron = Math.min(rem, ironFilled - emitIron);
                    emitIron += addIron;
                    rem -= addIron;
                }
                if (rem > 0) {
                    int addClay = Math.min(rem, clayFilled - emitClay);
                    emitClay += addClay;
                }
            }
            if (emitIron > 0) result.add(new RecipeStep.ItemAmount(IRON_EMPTY_BUCKET, emitIron));
            if (emitClay > 0) result.add(new RecipeStep.ItemAmount(CLAY_EMPTY_BUCKET, emitClay));
        } else if (nonContainerWater == 0) {
            if (declaredIronBuckets > 0) result.add(new RecipeStep.ItemAmount(IRON_EMPTY_BUCKET, declaredIronBuckets));
            if (declaredClayBuckets > 0) result.add(new RecipeStep.ItemAmount(CLAY_EMPTY_BUCKET, declaredClayBuckets));
        }
        return result;
    }

    private int countOwnedEmptyContainersForSpec(ItemKey declaredReturn, IngredientSpec spec, Set<ItemKey> visiting) {
        if (!isEmptyBucketKey(declaredReturn)) {
            return countMatching(declaredReturn, visiting);
        }
        boolean acceptsIron = false;
        boolean acceptsClay = false;
        for (ItemKey alt : spec.alternatives) {
            ItemKey empty = filledBucketEmptyContainer(alt);
            if (IRON_EMPTY_BUCKET.equals(empty)) acceptsIron = true;
            else if (CLAY_EMPTY_BUCKET.equals(empty)) acceptsClay = true;
        }
        if (!acceptsIron && !acceptsClay) {
            return countMatching(declaredReturn, visiting);
        }
        int total = 0;
        if (acceptsIron) total = addStock(total, countMatching(IRON_EMPTY_BUCKET, visiting));
        if (acceptsClay) total = addStock(total, countMatching(CLAY_EMPTY_BUCKET, visiting));
        return total;
    }

    private boolean craftedReturnedContainer(int stageBefore, RecipeStep parent) {
        if (parent == null || parent.extraOutputs.isEmpty()) return false;
        boolean returnsBucket = false;
        for (RecipeStep.ItemAmount ret : parent.extraOutputs) {
            if (ret != null && ret.count > 0 && isEmptyBucketKey(ret.item)) {
                returnsBucket = true;
                break;
            }
        }
        for (int j = stageBefore; j < stages.size(); j++) {
            RawStage st = stages.get(j);
            if (st == null || st.recipe == null || st.recipe.primaryOutput == null) continue;
            ItemKey out = st.recipe.primaryOutput;
            if (returnsBucket && isEmptyBucketKey(out)) return true;
            for (RecipeStep.ItemAmount ret : parent.extraOutputs) {
                if (ret != null && ret.count > 0 && !ret.item.isFluid() && !ret.item.isSmelteryFluid()
                        && (out.matches(ret.item) || ret.item.matches(out))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean stageTouchesReturnedContainer(RawStage supply, RawStage waveMain) {
        if (supply == null || waveMain == null || waveMain.recipe == null || waveMain.recipe.extraOutputs.isEmpty()) {
            return false;
        }
        List<RecipeStep.ItemAmount> actualReturns = resolveActualExtraOutputs(
                waveMain.recipe, waveMain.batches, waveMain.consumedInputs);
        for (RecipeStep.ItemAmount ret : actualReturns) {
            if (ret == null || ret.count <= 0 || ret.item.isFluid() || ret.item.isSmelteryFluid()) continue;
            for (ItemKey in : supply.consumedInputs.keySet()) {
                if (in != null && (in.matches(ret.item) || ret.item.matches(in))) return true;
            }
            for (RecipeStep.ItemAmount extra : resolveActualExtraOutputs(supply.recipe, supply.batches, supply.consumedInputs)) {
                if (extra != null && extra.item != null && (extra.item.matches(ret.item) || ret.item.matches(extra.item))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 检查当前已生成的计划内阶段列表中是否已存在产出匹配 {@code spec} 流体的上游产液阶段。 */
    private boolean hasInPlanFluidProducer(IngredientSpec spec) {
        if (spec == null || stages.isEmpty()) return false;
        for (RawStage st : stages) {
            if (st == null || st.recipe == null || st.recipe.primaryOutput == null) continue;
            if (!st.recipe.primaryOutput.isFluid()) continue;
            for (ItemKey alt : spec.alternatives) {
                if (alt != null && (st.recipe.primaryOutput.matches(alt) || alt.matches(st.recipe.primaryOutput))) {
                    return true;
                }
            }
        }
        return false;
    }

    private ItemKey carriedFluid(IngredientSpec spec, int need, Map<ItemKey, Integer> pool, Set<ItemKey> visiting,
                                WorldStation machine) {
        int capacity = SolidifierCycle.standardCapacity(machine);
        for (ItemKey item : pool.keySet()) {
            if (!item.canMeterFromCell(need, capacity) || !spec.accepts(item)
                    || RecipeSelection.matchesAnyVisiting(item, visiting)) continue;
            int available = pool == stock ? getAvailableStockForCurrentLock(item, visiting) - reservedCount(item)
                    : countAvailableInMap(pool, item, visiting);
            if (available >= need) return item;
        }
        return null;
    }

    /**
     * 当新建的 {@code <= 1000 mB} 单单元产液阶段存在配方最小粒度超产（如熔化 1 锭产 144 mB，或产 576 mB 而固化仅需 144 mB）时，
     * 按流体固化机整只 UFC 一次性倾倒会被连续固化的最大整数倍吞吐量预先从虚拟库存锁定超产余液，防止后续工序误将其当作独立可用流体双花。
     */
    private void reserveSingleCellOverproductionForSolidifier(int stageStart,
                                                              IngredientSpec spec,
                                                              int totalRequired,
                                                              int batchFluid,
                                                              Map<ItemKey, Integer> reservedForStage,
                                                              Set<ItemKey> visiting) {
        if (batchFluid <= 0) return;
        for (int i = stageStart; i < stages.size(); i++) {
            RawStage st = stages.get(i);
            if (!st.recipe.primaryOutput.isFluid()
                    || st.expectedOutputCount <= totalRequired
                    || st.expectedOutputCount > 1000) {
                continue;
            }
            for (ItemKey alt : spec.alternatives) {
                if (st.recipe.primaryOutput.matches(alt) || alt.matches(st.recipe.primaryOutput)) {
                    int maxSwallowed = Math.min(st.expectedOutputCount, (1000 / batchFluid) * batchFluid);
                    int extraToReserve = Math.max(0, maxSwallowed - totalRequired);
                    if (extraToReserve > 0) {
                        int avail = getAvailableStockForCurrentLock(st.recipe.primaryOutput, visiting);
                        int lockAmt = Math.min(avail, extraToReserve);
                        if (lockAmt > 0) {
                            consumeStockForCurrentLock(st.recipe.primaryOutput, lockAmt, visiting);
                            reservedForStage.merge(st.recipe.primaryOutput, lockAmt, Integer::sum);
                        }
                    }
                    break;
                }
            }
        }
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
     * 尝试绕过现有的 {@code > 1000L} 大宗流体库存（或其他工序产出的单只 UFC 余量），单独拆分出一个精确的 {@code <= 1000L} 上游小批量流体生产阶段，
     * 使需要例如 144L 珍贵熔融金属的流体固化机能够拿到专属的 144L 通用流体单元，实现零浪费、零抢液、零人工干预。
     */
    private RecipeTreeNode tryProduceDedicatedSmallFluidBatch(IngredientSpec spec, int totalRequired, int batchFluid, int depth,
                                                              Set<ItemKey> visiting,
                                                              Map<ItemKey, Integer> consumedForStage,
                                                              Map<ItemKey, Integer> reservedForStage,
                                                              Set<Integer> explicitDepsForStage) {
        List<ItemKey> orderedAlts = orderCraftableAlternatives(
                spec.alternatives, totalRequired, consumedForStage, visiting);
        int triedAlts = 0;
        for (ItemKey alt : orderedAlts) {
            if (triedAlts++ >= MAX_CRAFT_ALTS_PER_INGREDIENT) { candidateLimitReached = true; break; }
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
                int have = getAvailableStockForCurrentLock(producedKey, visiting);
                if (dedicatedStageIdx >= 0 && have >= totalRequired) {
                    RawStage dedicated = stages.get(dedicatedStageIdx);
                    dedicated.keepUnmerged = true;
                    explicitDepsForStage.add(dedicatedStageIdx);
                    consumeStockForCurrentLock(producedKey, totalRequired, visiting);
                    consumedForStage.merge(producedKey, totalRequired, Integer::sum);
                    reservedForStage.merge(producedKey, totalRequired, Integer::sum);
                    // 同步预留单只专属 UFC 中会被高速流体固化机一并吞掉的整数倍超产余液
                    if (batchFluid > 0 && dedicated.expectedOutputCount > totalRequired) {
                        int maxSwallowed = Math.min(dedicated.expectedOutputCount, (1000 / batchFluid) * batchFluid);
                        int extraToReserve = Math.min(getAvailableStockForCurrentLock(producedKey, visiting),
                                Math.max(0, maxSwallowed - totalRequired));
                        if (extraToReserve > 0) {
                            consumeStockForCurrentLock(producedKey, extraToReserve, visiting);
                            reservedForStage.merge(producedKey, extraToReserve, Integer::sum);
                        }
                    }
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
                // 而机器执行阶段本身仅要求倾倒 totalRequired 的实际需求量。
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

    private int reservedCount(ItemKey concrete) {
        int count = RecipeSelection.isProtectedReusableMoldShapeOrTool(concrete) ? 1 : 0;
        for (var entry : reservedTools.entrySet()) {
            ItemKey tool = entry.getKey();
            if (concrete.matches(tool) || tool.matches(concrete)) count = Math.max(count, entry.getValue());
        }
        return count;
    }

    // 同一道配方每个格子独占一件，前后工序则复用峰值数量。
    private void reserveTool(List<ItemKey> stage, ItemKey tool) {
        stage.add(tool);
        reservedTools.merge(tool, Collections.frequency(stage, tool), Math::max);
    }

    /**
     * 对常规非聚合物金属锭通过流体固化器铸锭（当 t=0 初始库存并无现成熔融金属时）施加 +320 绕路惩罚，
     * 确保常规金属优先走熔炉/高炉/合金炉直炼，同时完整保留橡胶/聚乙烯/硅橡胶棒的正统流体固化路线。
     */
    private int fluidSolidifierIngotDetourPenalty(CandidateOption opt, int neededCount) {
        if (opt == null || opt.recipe == null || !"gt.recipe.fluidsolidifier".equals(opt.recipe.machineId)) {
            return 0;
        }
        if (!RecipeSelection.isStandardMetalIngotKey(opt.recipe.primaryOutput)) {
            return 0;
        }
        int safeBatches = orderBatches(opt.recipe, neededCount);
        for (IngredientSpec sp : opt.recipe.inputs) {
            if (sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
            ItemKey first = sp.alternatives.get(0);
            if (first != null && first.isFluid()) {
                if (InGameRecipeSource.isPolymerOrRubberFluidName(first.getFluidName())) {
                    return 0; // 橡胶棒 / 聚乙烯棒 / 硅橡胶棒的正统生产路线正是流体固化机。
                }
                int reqMb = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, (long) sp.count * safeBatches));
                int initHave = 0;
                for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0 && e.getKey().matches(first)) {
                        initHave += e.getValue();
                    }
                }
                if (initHave < reqMb) {
                    return 320;
                }
            }
        }
        return 0;
    }

    private RecipeTreeNode satisfyConsumedIngredient(IngredientSpec spec, int totalRequired, int depth,
                                                     Set<ItemKey> visiting,
                                                     Map<ItemKey, Integer> consumedForStage,
                                                     Map<ItemKey, Integer> reservedForStage) {
        return satisfyConsumedIngredient(spec, totalRequired, depth, visiting, consumedForStage, reservedForStage,
                false);
    }

    private RecipeTreeNode satisfyConsumedIngredient(IngredientSpec spec, int totalRequired, int depth,
                                                     Set<ItemKey> visiting,
                                                     Map<ItemKey, Integer> consumedForStage,
                                                     Map<ItemKey, Integer> reservedForStage,
                                                     boolean forbidChiselChild) {
        // 直灌和流体缓冲只处理单一液体，不合并不同流体的余量。
        List<RecipeTreeNode> nodes = allocateIngredient(spec, totalRequired, depth, visiting, consumedForStage,
                reservedForStage, forbidChiselChild, 1, 0, 0, Integer.MAX_VALUE);
        return nodes == null ? null : nodes.get(0);
    }

    /** 已扣除整批后，只让本次准备生产的确切品种补足自己的零头。 */
    private int batchRemainder(ItemKey material, int batchSize, Set<ItemKey> visiting) {
        if (batchSize <= 1 || material.meta == ItemKey.WILDCARD_META || material.isFluid()
                || material.isSmelteryFluid() || RecipeSelection.matchesAnyVisiting(material, visiting)) return 0;
        int available = getAvailableStockForCurrentLock(material, visiting) - reservedCount(material);
        return available > 0 && available < batchSize ? available : 0;
    }
    /** 一个配料槽可以跨批次使用不同材料，每种材料独立列出实际用量。 */
    private List<RecipeTreeNode> allocateIngredient(IngredientSpec spec, int totalRequired, int depth,
                                                     Set<ItemKey> visiting,
                                                     Map<ItemKey, Integer> consumedForStage,
                                                     Map<ItemKey, Integer> reservedForStage,
                                                     boolean forbidChiselChild,
                                                     int quantumUnit,
                                                     int remainingOtherSolidSpecs,
                                                     int requiredToolsCount,
                                                     int stationSolidSlotCap) {
        boolean isFluidSpec = !spec.alternatives.isEmpty()
                && (spec.alternatives.get(0).isFluid() || spec.alternatives.get(0).isSmelteryFluid());
        Snapshot preStockSnap = new Snapshot(this);
        Map<ItemKey, Integer> preConsumedCopy = new LinkedHashMap<>(consumedForStage);
        Map<ItemKey, Integer> preReservedCopy = new LinkedHashMap<>(reservedForStage);

        int remaining = totalRequired;
        Map<ItemKey, Integer> taken = new LinkedHashMap<>();

        List<ItemKey> stockOrder = orderStockAlternatives(spec.stockAlternatives(stock.keySet()), visiting);
        if (isFluidSpec && stockOrder.size() > 1 && spec.alternatives.get(0).isFluid()) {
            // GT 的同一输入槽可用不同流体，但槽内只能放一种。每次用一种流体满足整单，失败后再换。
            int tried = 0;
            for (ItemKey fluid : stockOrder) {
                if (!fluid.isFluid() || RecipeSelection.matchesAnyVisiting(fluid, visiting)) continue;
                if (++tried > MAX_CRAFT_ALTS_PER_INGREDIENT || searchNodes > MAX_SEARCH_NODES) break;
                RecipeTreeNode result = satisfyConsumedIngredient(IngredientSpec.consumed(fluid, spec.count),
                        totalRequired, depth, visiting, consumedForStage, reservedForStage, forbidChiselChild);
                if (result != null) return List.of(result);
                preStockSnap.restore(this);
                consumedForStage.clear();
                consumedForStage.putAll(preConsumedCopy);
                reservedForStage.clear();
                reservedForStage.putAll(preReservedCopy);
            }
            return null;
        }
        // 优先快速路径：在机器配料场景下，若库存中已存在任一单一具体物品变体可独立覆盖完整 totalRequired，直接一次性锁定该变体
        if (!isFluidSpec && (quantumUnit > 1 || stationSolidSlotCap < Integer.MAX_VALUE)) {
            for (ItemKey alt : stockOrder) {
                for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                    ItemKey concrete = e.getKey();
                    if (e.getValue() <= 0 || !concrete.matches(alt) || RecipeSelection.matchesAnyVisiting(concrete, visiting)) {
                        continue;
                    }
                    int avail = getAvailableStockForCurrentLock(concrete) - reservedCount(concrete);
                    if (avail >= totalRequired) {
                        int earlier = takeAvailable(concrete, totalRequired, visiting);
                        consumedForStage.merge(concrete, totalRequired, Integer::sum);
                        reservedForStage.merge(concrete, totalRequired, Integer::sum);
                        return List.of(RecipeTreeNode.allocated(concrete, totalRequired, earlier, false));
                    }
                }
            }
        }

        for (ItemKey alt : stockOrder) {
            if (remaining <= 0) break;
            List<ItemKey> matchingKeys = new ArrayList<>();
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                // 目标物本身不能作为生产它的原料，否则可能出现库存自循环。
                if (e.getValue() > 0 && e.getKey().matches(alt) && !RecipeSelection.matchesAnyVisiting(e.getKey(), visiting)) {
                    matchingKeys.add(e.getKey());
                }
            }
            for (ItemKey concrete : matchingKeys) {
                // 按当前激活的物理冶炼炉锁与祖先递归防自噬约束查询并扣减库存
                int have = getAvailableStockForCurrentLock(concrete, visiting);
                int reserve = reservedCount(concrete);
                int avail = have - reserve;
                if (avail <= 0) continue;
                // 每批需要 4 个同种电阻时，某种电阻仅有 2 个不能算作半批。
                int take = OreDictVariantQuantizationPolicy.quantizeTakeToWholeBatches(avail, remaining, quantumUnit);
                if (take <= 0) continue;
                boolean alreadyInStageMap = consumedForStage.getOrDefault(concrete, 0) > 0;
                if (!isFluidSpec && !taken.isEmpty() && !alreadyInStageMap
                        && !OreDictVariantQuantizationPolicy.canFitAdditionalSolidVariantInStage(
                                StageMetrics.countDistinctSolidKeys(consumedForStage), remainingOtherSolidSpecs,
                                requiredToolsCount, stationSolidSlotCap)) {
                    continue;
                }
                takeAvailable(concrete, take, visiting);
                consumedForStage.merge(concrete, take, Integer::sum);
                reservedForStage.merge(concrete, take, Integer::sum);
                taken.merge(concrete, take, Integer::sum);
                remaining -= take;
                if (remaining <= 0) break;
            }
        }

        int takenFromStock = totalRequired - remaining;
        if (remaining <= 0) return ingredientParts(preStockSnap, taken, Collections.emptyList());
        ItemKey singleStockKey = taken.size() == 1 ? taken.keySet().iterator().next() : null;

        // 综合钉选、同阶段兄弟配料子材质亲和度与一步前瞻库存就绪度对可合成矿辞替代项排序，并向下传递凿子禁令
        List<ItemKey> orderedAlts = orderCraftableAlternatives(
                spec.alternatives, remaining, consumedForStage, visiting);
        int position = choices == null ? -1 : choices.position(orderedAlts.size());
        int first = choices == null ? 0 : choices.first(position);
        for (int index = first; index < orderedAlts.size(); index++) {
            if (index >= MAX_CRAFT_ALTS_PER_INGREDIENT) { candidateLimitReached = true; break; }
            ItemKey alt = orderedAlts.get(index);
            Snapshot snap = new Snapshot(this);
            if (choices != null) choices.remember(position, index, orderedAlts.size());
            // 若已从库存暂扣了部分旧变体（如 4x 电阻），但当前机器已无多余物理输入槽容纳第 2 种变体（如 6 槽电路组装机），
            // 则在尝试合成异种变体（如贴片电阻）前先回退库存暂扣，改为直接完整合成 totalRequired 的单一变体。
            boolean differentFromSingleStock = takenFromStock > 0
                    && (singleStockKey == null || !alt.equals(singleStockKey));
            boolean noRoomForSecondVariant = !isFluidSpec
                    && differentFromSingleStock
                    && consumedForStage.getOrDefault(alt, 0) <= 0
                    && !OreDictVariantQuantizationPolicy.canFitAdditionalSolidVariantInStage(
                            StageMetrics.countDistinctSolidKeys(consumedForStage), remainingOtherSolidSpecs,
                            requiredToolsCount, stationSolidSlotCap);
            if (noRoomForSecondVariant) {
                preStockSnap.restore(this);
                consumedForStage.clear();
                consumedForStage.putAll(preConsumedCopy);
                reservedForStage.clear();
                reservedForStage.putAll(preReservedCopy);
                RecipeTreeNode fullSub = produce(alt, totalRequired, depth, visiting, forbidChiselChild);
                if (fullSub != null) {
                    ItemKey producedKey = fullSub.item;
                    int have = getAvailableStockForCurrentLock(producedKey, visiting);
                    if (have >= totalRequired) {
                        consumeStockForCurrentLock(producedKey, totalRequired, visiting);
                        consumedForStage.merge(producedKey, totalRequired, Integer::sum);
                        reservedForStage.merge(producedKey, totalRequired, Integer::sum);
                        return List.of(fullSub);
                    }
                }
                snap.restore(this);
                consumedForStage.clear();
                consumedForStage.putAll(preConsumedCopy);
                reservedForStage.clear();
                reservedForStage.putAll(preReservedCopy);
                taken.forEach((key, amount) -> {
                    consumedForStage.merge(key, amount, Integer::sum);
                    reservedForStage.merge(key, amount, Integer::sum);
                });
                if (searchNodes > MAX_SEARCH_NODES) break;
                continue;
            }

            // 同一配方可接受 IC2 和 GT 锭。选定具体锭后才能把 8 个库存和同种的 88 个新锭拼成 32 批。
            int remainder = takenFromStock == 0 || alt.equals(singleStockKey)
                    ? batchRemainder(alt, quantumUnit, visiting) : 0;
            if (remainder > 0) takeAvailable(alt, remainder, visiting);
            RecipeTreeNode sub = produce(alt, remaining - remainder, depth, visiting, forbidChiselChild);
            if (remainder > 0 && sub != null && !alt.equals(sub.item)) {
                // 同类工具或通配配方可能给出另一种实物，退还零头后按完整批次重试。
                snap.restore(this);
                remainder = 0;
                sub = produce(alt, remaining, depth, visiting, forbidChiselChild);
            }
            if (sub != null) {
                ItemKey producedKey = sub.item;
                int have = getAvailableStockForCurrentLock(producedKey, visiting);
                // 若新合成批次产出的变体数量本身已 >= totalRequired（如 1 批贴片电阻直接产出 16x），
                // 自动退回先前从库存暂扣的异种旧变体，统一采用新合成的单一纯净变体以避免无谓占用第 2 个输入槽
                if (!isFluidSpec
                        && singleStockKey != null
                        && OreDictVariantQuantizationPolicy.shouldCoalesceStockIntoCraftedVariant(
                                takenFromStock, totalRequired, have, producedKey.equals(singleStockKey))) {
                    FluidContainerStockMirrorPolicy.refundMirroredSolidConsumption(
                            stock, mirroredContainers, singleStockKey, takenFromStock,
                            preStockSnap.mirroredContainers.getOrDefault(singleStockKey, 0));
                    subtractOrRemoveKey(baseUsed, singleStockKey,
                            takenFromStock - earlierSupply(preStockSnap, singleStockKey, takenFromStock));
                    subtractOrRemoveKey(consumedForStage, singleStockKey, takenFromStock);
                    subtractOrRemoveKey(reservedForStage, singleStockKey, takenFromStock);
                    consumeStockForCurrentLock(producedKey, totalRequired, visiting);
                    consumedForStage.merge(producedKey, totalRequired, Integer::sum);
                    reservedForStage.merge(producedKey, totalRequired, Integer::sum);
                    return List.of(sub.withAllocatedInputs(totalRequired, 0, 0));
                }
                boolean addsExtraSolidSlot = !isFluidSpec
                        && takenFromStock > 0
                        && consumedForStage.getOrDefault(producedKey, 0) <= 0;
                boolean fitsMachineSlots = !addsExtraSolidSlot
                        || OreDictVariantQuantizationPolicy.canFitAdditionalSolidVariantInStage(
                                StageMetrics.countDistinctSolidKeys(consumedForStage), remainingOtherSolidSpecs,
                                requiredToolsCount, stationSolidSlotCap);
                if (have >= remaining - remainder && fitsMachineSlots) {
                    if (remainder > 0) taken.merge(producedKey, remainder, Integer::sum);
                    consumeStockForCurrentLock(producedKey, remaining - remainder, visiting);
                    consumedForStage.merge(producedKey, remaining, Integer::sum);
                    reservedForStage.merge(producedKey, remaining, Integer::sum);
                    return ingredientParts(preStockSnap, taken, List.of(sub));
                }
            }
            snap.restore(this);
            if (searchNodes > MAX_SEARCH_NODES) break;
        }

        // 跨多种合法替代材料拼凑部分批次（例如：1 个橡木原木 + 1 个白桦原木 -> 合成木板；机器配料按整批 quantumUnit 对齐并受输入槽容量约束）
        if (remaining >= Math.max(1, quantumUnit) && remaining > 1 && orderedAlts.size() > 1 && searchNodes <= MAX_SEARCH_NODES) {
            Snapshot splitOuter = new Snapshot(this);
            Map<ItemKey, Integer> splitConsumedBackup = new LinkedHashMap<>(consumedForStage);
            Map<ItemKey, Integer> splitReservedBackup = new LinkedHashMap<>(reservedForStage);
            int splitRemaining = remaining;
            int splitVariantsUsed = taken.size();
            List<RecipeTreeNode> splitNodes = new ArrayList<>();
            int splitTried = 0;
            int minProbeUnit = Math.max(1, quantumUnit);
            for (ItemKey alt : orderedAlts) {
                if (splitRemaining <= 0 || splitTried++ >= MAX_CRAFT_ALTS_PER_INGREDIENT || searchNodes > MAX_SEARCH_NODES) {
                    break;
                }
                // 分批拼凑多替代项时同样遵循当前物理冶炼炉库存锁、禁止二跳凿子约束以及机器物理输入槽容量上限
                Snapshot minSnap = new Snapshot(this);
                RecipeTreeNode probeNode = produce(alt, minProbeUnit, depth, visiting, forbidChiselChild);
                if (probeNode == null) {
                    minSnap.restore(this);
                    continue;
                }
                ItemKey producedKey = probeNode.item;
                boolean alreadyInMap = consumedForStage.getOrDefault(producedKey, 0) > 0;
                if (!isFluidSpec && splitVariantsUsed >= 1 && !alreadyInMap
                        && !OreDictVariantQuantizationPolicy.canFitAdditionalSolidVariantInStage(
                                StageMetrics.countDistinctSolidKeys(consumedForStage), remainingOtherSolidSpecs,
                                requiredToolsCount, stationSolidSlotCap)) {
                    minSnap.restore(this);
                    continue;
                }
                int availAfterOne = availableFromProbe(minSnap, producedKey, visiting);
                if (availAfterOne < minProbeUnit) {
                    minSnap.restore(this);
                    continue;
                }
                RecipeTreeNode chosenNode = probeNode;
                int want = Math.min(splitRemaining, availAfterOne);
                if (availAfterOne < splitRemaining) {
                    // 按完整批次二分。只尝试 1、2、4 等数量会漏掉刚好能做 3 批的变体。
                    int low = availAfterOne / minProbeUnit;
                    int high = splitRemaining / minProbeUnit;
                    Snapshot bestSnap = new Snapshot(this);
                    // Snapshot 只能截断工序。后续试探会删掉先前成功的生产步骤，需同时保留这段工序。
                    List<RawStage> bestStages = new ArrayList<>(stages.subList(minSnap.stageCount, stages.size()));
                    while (low < high && searchNodes < activeBranchNodeLimit) {
                        int middle = low + (high - low + 1) / 2;
                        int probeAmt = middle * minProbeUnit;
                        minSnap.restore(this);
                        RecipeTreeNode cand = produce(alt, probeAmt, depth, visiting, forbidChiselChild);
                        int candHave = cand == null ? 0 : availableFromProbe(minSnap, cand.item, visiting);
                        if (candHave >= probeAmt && producedKey.equals(cand.item)) {
                            chosenNode = cand;
                            low = Math.min(high, candHave / minProbeUnit);
                            bestSnap = new Snapshot(this);
                            bestStages = new ArrayList<>(stages.subList(minSnap.stageCount, stages.size()));
                        } else {
                            high = middle - 1;
                        }
                    }
                    bestSnap.restore(this);
                    stages.subList(minSnap.stageCount, stages.size()).clear();
                    stages.addAll(bestStages);
                    want = Math.min(splitRemaining, availableFromProbe(minSnap, producedKey, visiting));
                }
                int curHave = getAvailableStockForCurrentLock(producedKey, visiting);
                int take = OreDictVariantQuantizationPolicy.quantizeTakeToWholeBatches(
                        Math.min(want, curHave), splitRemaining, quantumUnit);
                if (take <= 0) {
                    minSnap.restore(this);
                    continue;
                }
                consumeStockForCurrentLock(producedKey, take, visiting);
                consumedForStage.merge(producedKey, take, Integer::sum);
                reservedForStage.merge(producedKey, take, Integer::sum);
                if (!alreadyInMap) {
                    splitVariantsUsed++;
                }
                splitNodes.add(chosenNode.withAllocatedInputs(take, 0, 0));
                splitRemaining -= take;
            }
            if (splitRemaining <= 0 && !splitNodes.isEmpty()) {
                return ingredientParts(preStockSnap, taken, splitNodes);
            }
            // 多替代项分批拼凑未能凑满总需求时，一并无损回滚本阶段输入与预留快照
            splitOuter.restore(this);
            consumedForStage.clear();
            consumedForStage.putAll(splitConsumedBackup);
            reservedForStage.clear();
            reservedForStage.putAll(splitReservedBackup);
        }

        return null;
    }

    private int availableFromProbe(Snapshot before, ItemKey produced, Set<ItemKey> visiting) {
        // 只按本次新增量分摊，不能把原来用于工具保留或不足一整批的余量当成本次产出。
        int original = Math.max(before.stock.getOrDefault(produced, 0), reservedCount(produced));
        return Math.max(0, getAvailableStockForCurrentLock(produced, visiting) - original);
    }

    // 虚拟库存含前序余料、返还容器和副产物。优先复用这些产物，只向下一单预留实际动用的初始库存。
    private int earlierSupply(Snapshot before, ItemKey item, int count) {
        Map<ItemKey, Integer> available = before == null ? stock : before.stock;
        Map<ItemKey, Integer> used = before == null ? baseUsed : before.baseUsed;
        int initialLeft = Math.max(0, initialStock.getOrDefault(item, 0) - used.getOrDefault(item, 0));
        return Math.min(count, Math.max(0, available.getOrDefault(item, 0) - initialLeft));
    }

    private int takeAvailable(ItemKey item, int count, Set<ItemKey> visiting) {
        return takeAvailable(item, count, visiting, 0);
    }

    private int takeAvailable(ItemKey item, int count, Set<ItemKey> visiting, int perBatch) {
        int earlier = earlierSupply(null, item, count);
        consumeStockForCurrentLock(item, count, visiting);
        if (count > earlier) {
            item.reserveCarriedFluid(stock, count - earlier, perBatch);
            baseUsed.merge(item, count - earlier, Integer::sum);
        }
        return earlier;
    }

    private List<RecipeTreeNode> ingredientParts(Snapshot before, Map<ItemKey, Integer> taken,
                                                  List<RecipeTreeNode> made) {
        if (taken.isEmpty()) return made;
        List<RecipeTreeNode> parts = new ArrayList<>(taken.size() + made.size());
        for (RecipeTreeNode node : made) {
            Integer held = taken.remove(node.item);
            parts.add(held == null ? node : node.withAllocatedInputs(node.requiredCount + held, held,
                    earlierSupply(before, node.item, held)));
        }
        taken.forEach((item, count) -> parts.add(RecipeTreeNode.allocated(item, count,
                earlierSupply(before, item, count), false)));
        return parts;
    }

    /** 从数量映射表中安全扣减 {@code amount}，若扣减后不大于 0 则直接移除该键以免残留零计数占位。 */
    private static void subtractOrRemoveKey(Map<ItemKey, Integer> map, ItemKey key, int amount) {
        if (map == null || key == null || amount <= 0) return;
        Integer cur = map.get(key);
        if (cur == null) return;
        int next = cur - amount;
        if (next <= 0) {
            map.remove(key);
        } else {
            map.put(key, next);
        }
    }

    RecipeTreeNode buildDiagnosticTree(ItemKey target, int neededCount, int orderCount) {
        return buildDiagnosticTree(target, neededCount, orderCount, DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_TIME_MS);
    }

    RecipeTreeNode retryDiagnosticTree(ItemKey target, int neededCount, int orderCount) {
        // 只有已发出预览的后台订单才复查。首次完整展开可以多用一轮时间，后续分叉仍共用原限额。
        long limit = materialReachability == null ? DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_TIME_MS : 2 * SHORT_SEARCH_TIME_MS;
        return buildDiagnosticTree(target, neededCount, orderCount, limit);
    }

    RecipeTreeNode buildDiagnosticTree(ItemKey target, int neededCount, int orderCount, long timeLimitMs) {
        diagTimeLimitMs = timeLimitMs;
        ensureLocalIntrinsicWaves(target);
        materialReachability = recipeSource.computeMaterialReachability(initialStock, stations);
        diagNodes = 0;
        diagCycleOps = 0;
        // 短路线预算同时是预览的实际等待上限，复算不能再次延长这个上限。
        diagnosticClock = new ShortageClock(Math.max(SHORT_SEARCH_TIME_MS, timeLimitMs));
        // 根节点每轮都面对同一份库存。只排一次序，子节点仍按本轮剩余库存选择路线。
        String pinned = lookupPinned(target);
        List<RecipeStep> matching = diagnosticRecipes(target, false, pinned);
        if (matching.isEmpty()) {
            if (pinned != null) return unavailablePin(target, neededCount, false);
            if (!RawMaterials.isSupplyEndpoint(target) && recipeSource.hasOnlyRecoveryRecipes(target)) {
                return RecipeTreeNode.unverifiedLeaf(target, neededCount, 0, false);
            }
            // 补到指定数量时，neededCount 已扣过成品库存，不能再扣第二次。
            return shortage(target, orderCount, countMatching(target), false);
        }
        List<CandidateOption> options = diagnosticOptions(target, neededCount, Collections.emptySet(), stock, matching, pinned);
        if (options.isEmpty()) {
            if (pinned == null && RawMaterials.isSupplyEndpoint(target)) {
                return shortage(target, orderCount, countMatching(target), false);
            }
            return RecipeTreeNode.unverifiedLeaf(target, neededCount, 0, false);
        }
        ShortageRoutes routes = new ShortageRoutes(materialReachability);
        while (routes.next()) {
            checkCancelled();
            ShortageInventory inventory = new ShortageInventory(stock, mirroredContainers,
                    strictPerSmelteryFluidStock ? initialSmelteryFluidStocks : null);
            diagMirroredContainers = inventory.mirrored;
            diagNodes++;
            RecipeTreeNode tree = routes.chooseRecipe(options, selected -> expandDiagnostic(target, neededCount,
                    new HashSet<>(), false, inventory, routes, selected, pinned != null, null));
            boolean preferred = routes.consider(tree, inventory);
            diagTimeLimitMs = Math.min(diagTimeLimitMs, SHORT_SEARCH_TIME_MS);
            // 已有可行预览时，仅再给一次重放的时间比较其它可行链。缺料树仍保留原复核时间。
            if (!tree.missing) {
                diagTimeLimitMs = Math.min(diagTimeLimitMs, diagnosticClock.replayDeadline(REPLAY_TIME_MS));
            }
            long remaining = remainingDiagnosticMillis();
            long reserve = routes.hasCompleteRoute() || routes.hasPreferredAlternative() ? 0L : REPLAY_TIME_MS;
            if (preferred || diagNodes >= DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_NODES
                    || remaining <= reserve) break;
        }
        // 一个复杂分叉可能超出预计用时。给已完整展开的候选共用一次有界复算，避免误报待核实。
        long replayDeadline = diagnosticClock.replayDeadline(Math.min(100L,
                Math.max(REPLAY_TIME_MS, remainingDiagnosticMillis())));
        return routes.best(tree -> verifyShortages(tree, target, neededCount, replayDeadline));
    }

    private boolean verifyShortages(RecipeTreeNode tree, ItemKey target, int needed, long replayDeadline) {
        checkCancelled();
        if (diagnosticClock.elapsedMillis() >= replayDeadline) return false;
        Map<ItemKey, Integer> supplied = new LinkedHashMap<>(stock);
        for (ProductionPlan.MissingRequirement gap : PlanDiagnostics.collectLeafMissingRequirements(tree)) {
            if (gap.stationMissing || PlanDiagnostics.unavailablePinReason().equals(gap.reason)) return false;
            long total = (long) supplied.getOrDefault(gap.item, 0) + gap.missingCount;
            if (total > Integer.MAX_VALUE) return false;
            supplied.put(gap.item, (int) total);
        }
        Map<String, String> pins = new LinkedHashMap<>(pinnedRecipes);
        PlanDiagnostics.collectDiagnosticGuidedPins(tree, pins);
        // 补料会改变可达性，不能复用原库存的不可达结论。只重放所选配方，结果不会进入执行队列。
        PlanDiagnostics.Replay selected = PlanDiagnostics.replaySource(tree);
        RecipeSearch replay = new RecipeSearch(supplied, stations, selected, pinnedRecipes, null, origin, cancelled);
        replay.replayClock = diagnosticClock;
        replay.deadlineMs = replayDeadline;
        if (replay.replaySelected(target, needed, pins) == null) return false;
        RefillRoutes refills = recipeSource.refillRoutes();
        if (refills != null) {
            // 复算用的是补齐后的快照。下次沿用该路线前，必须先确认这些缺口确实补齐。
            Map<ItemKey, Integer> required = new LinkedHashMap<>();
            supplied.forEach((key, count) -> {
                if (count > stock.getOrDefault(key, 0)) required.put(key, count);
            });
            if (!required.isEmpty()) refills.remember(target, needed, pinnedRecipes, pins, required, stations, selected);
        }
        return true;
    }

    private long remainingDiagnosticMillis() {
        return diagTimeLimitMs - diagnosticClock.elapsedMillis();
    }

    private List<RecipeStep> diagnosticRecipes(ItemKey target, boolean forbidChisel, String pinned) {
        List<RecipeStep> candidates = recipesFor(target);
        if (candidates == null || candidates.isEmpty()) return Collections.emptyList();
        List<RecipeStep> matching = new ArrayList<>();
        for (RecipeStep recipe : candidates) {
            if (recipe == null || (forbidChisel && recipe.kind == RecipeStep.Kind.CHISEL)) continue;
            if (ProductionPlanner.matchesTargetOrToolFamily(recipe.primaryOutput, target)) matching.add(recipe);
        }
        return applyStrictPinFilter(matching, pinned);
    }

    /** 追踪祖先多批次合成在 1..(B-1) 批中返还、可供子分支循环复用的容器预算，严守总返还守恒与材质一致。 */
    private static final class RecyclePool {
        private final RecyclePool parent;
        private final Map<ItemKey, Integer> available = new LinkedHashMap<>();
        private final Map<ItemKey, Integer> consumed = new LinkedHashMap<>();
        /** 尚未绑定铁/陶材质的多候选满桶返还额度；待满桶槽位选定具体材质后再转为对应空桶。 */
        private int flexibleBucketBudget;

        RecyclePool(RecyclePool parent) {
            this.parent = parent;
        }

        void add(ItemKey item, int count) {
            if (item == null || count <= 0 || item.isFluid() || item.isSmelteryFluid()) return;
            available.merge(item, count, RecipeSearch::addStock);
        }

        void addFlexibleBucketBudget(int count) {
            if (count > 0) flexibleBucketBudget = addStock(flexibleBucketBudget, count);
        }

        int flexibleBucketBudget() {
            return flexibleBucketBudget;
        }

        int drawOwnFlexible(ItemKey concreteBucket, int maxTake) {
            if (concreteBucket == null || maxTake <= 0 || flexibleBucketBudget <= 0) return 0;
            int take = Math.min(flexibleBucketBudget, maxTake);
            flexibleBucketBudget -= take;
            consumed.merge(concreteBucket, take, RecipeSearch::addStock);
            return take;
        }

        void materializeOwnFlexible(ItemKey concreteBucket, int maxAmount) {
            if (concreteBucket == null || maxAmount <= 0 || flexibleBucketBudget <= 0) return;
            int move = Math.min(flexibleBucketBudget, maxAmount);
            flexibleBucketBudget -= move;
            add(concreteBucket, move);
        }

        /** 优先消费外层祖先返还的容器，再消费本层返还的容器，防止跨层误占本层自有返还额度。 */
        int draw(ItemKey item, int maxTake) {
            if (item == null || maxTake <= 0 || item.isFluid() || item.isSmelteryFluid()) return 0;
            int taken = parent == null ? 0 : parent.draw(item, maxTake);
            if (taken < maxTake) taken += drawOwn(item, maxTake - taken);
            return taken;
        }

        int drawOwn(ItemKey item, int maxTake) {
            if (item == null || maxTake <= 0 || item.isFluid() || item.isSmelteryFluid()) return 0;
            int taken = 0;
            for (Map.Entry<ItemKey, Integer> e : available.entrySet()) {
                if (taken >= maxTake) break;
                int have = e.getValue() != null ? e.getValue() : 0;
                if (have <= 0 || !e.getKey().matches(item)) continue;
                int take = Math.min(have, maxTake - taken);
                e.setValue(have - take);
                consumed.merge(e.getKey(), take, RecipeSearch::addStock);
                taken += take;
            }
            return taken;
        }

        private final Map<ItemKey, Integer> preCredited = new LinkedHashMap<>();

        void recordPreCredited(ItemKey item, int count) {
            if (item == null || count <= 0) return;
            preCredited.merge(item, count, RecipeSearch::addStock);
        }

        boolean wasPreCreditedByOwnStage(ItemKey item) {
            if (item == null || preCredited.isEmpty()) return false;
            for (Map.Entry<ItemKey, Integer> e : preCredited.entrySet()) {
                if (e.getValue() != null && e.getValue() > 0
                        && (e.getKey().matches(item) || item.matches(e.getKey()))) {
                    return true;
                }
            }
            return false;
        }

        int consumedOf(ItemKey item) {
            if (item == null) return 0;
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> e : consumed.entrySet()) {
                if (e.getValue() != null && e.getValue() > 0 && e.getKey().matches(item)) {
                    sum = addStock(sum, e.getValue());
                }
            }
            return sum;
        }
    }

    private static boolean hasMultiFamilyBucketInput(RecipeStep recipe) {
        if (recipe == null || !recipe.isCraftingRecipe()) return false;
        for (IngredientSpec sp : recipe.inputs) {
            if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.size() < 2) continue;
            boolean hasIron = false;
            boolean hasClay = false;
            for (ItemKey alt : sp.alternatives) {
                ItemKey empty = filledBucketEmptyContainer(alt);
                if (IRON_EMPTY_BUCKET.equals(empty)) hasIron = true;
                else if (CLAY_EMPTY_BUCKET.equals(empty)) hasClay = true;
            }
            if (hasIron && hasClay) return true;
        }
        return false;
    }

    private static ItemKey singleKnownBucketReturnForRecipe(RecipeStep recipe, ItemKey declared) {
        if (recipe == null || !recipe.isCraftingRecipe() || !isEmptyBucketKey(declared)) return declared;
        ItemKey found = null;
        for (IngredientSpec sp : recipe.inputs) {
            if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed) continue;
            for (ItemKey alt : sp.alternatives) {
                ItemKey empty = filledBucketEmptyContainer(alt);
                if (empty == null) continue;
                if (found == null) found = empty;
                else if (!found.equals(empty)) return declared;
            }
        }
        return found != null ? found : declared;
    }

    private RecipeTreeNode diagnose(ItemKey target, int needed, Set<ItemKey> visiting, boolean catalyst,
                                    boolean forbidChisel, ShortageInventory inventory, ShortageRoutes routes,
                                    RecyclePool recyclePool, boolean replacement) {
        checkCancelled();
        diagNodes++;
        if (visiting.size() >= ProductionPlanner.MAX_DIAGNOSTIC_DEPTH
                || RecipeSelection.matchesAnyVisiting(target, visiting)) {
            return RecipeTreeNode.unverifiedLeaf(target, needed, 0, catalyst);
        }
        String pinned = lookupPinned(target);
        List<RecipeStep> matching = diagnosticRecipes(target, forbidChisel, pinned);
        if (!visiting.isEmpty() && pinned == null && CircuitIngredient.generic(target))
            matching = matching.stream().filter(RecipeStep::isProductionLineRecipe).toList();
        if (replacement && pinned == null && GtCraftTools.role(target) != null)
            matching = matching.stream().filter(step -> craftTools.permits(target, step)).toList();
        if (pinned == null && RecipeDirection.repeatsMaterial(target, visiting)) {
            // 已经分配过现货，再向上索要同一矿辞的另一种锭或粉是在兜圈。
            return RecipeTreeNode.unverifiedLeaf(target, needed, 0, catalyst);
        }
        if (matching.isEmpty()) {
            if (pinned != null) return unavailablePin(target, needed, catalyst);
            List<RecipeStep> raw = forbidChisel ? recipesFor(target) : null;
            if ((raw != null && !raw.isEmpty()) || (!RawMaterials.isSupplyEndpoint(target)
                    && recipeSource.hasOnlyRecoveryRecipes(target))) {
                return RecipeTreeNode.unverifiedLeaf(target, needed, 0, catalyst);
            }
            return shortage(target, needed, 0, catalyst);
        }
        if (diagNodes > DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_NODES) {
            return RecipeTreeNode.unverifiedLeaf(target, needed, 0, catalyst);
        }
        if (remainingDiagnosticMillis() <= 0) {
            // 前面的复杂工具分支可能耗尽预览时间。只核对现有矿石的一步熔炼，
            // 不继续搜索加工链；照常分配库存并检查熔炉，不能把预览当成可执行计划。
            RecipeStep smelt = catalyst ? null : stockedOreSmelt(target, needed, matching, visiting, inventory.available);
            if (smelt == null) return RecipeTreeNode.unverifiedLeaf(target, needed, 0, catalyst);
            matching = List.of(smelt);
        }
        List<CandidateOption> options = diagnosticOptions(target, needed, visiting, inventory.available, matching, pinned);
        if (options.isEmpty()) {
            // 只有金属块、金属粒等逆向配方时保留缺锭提示，不虚构矿石到锭的产率。
            boolean onlyReverse = ProductionPlanner.isCanonicalBaseMaterial(target)
                    && matching.stream().allMatch(RecipeSearch::isReversePacking);
            if (!catalyst && pinned == null && (RawMaterials.isSupplyEndpoint(target) || onlyReverse)) {
                return shortage(target, needed, 0, false);
            }
            // 不能把循环中未展开的中间件算作一件便宜的原料。
            return RecipeTreeNode.unverifiedLeaf(target, needed, 0, catalyst);
        }

        return routes.chooseRecipe(options, selected -> expandDiagnostic(target, needed, visiting, catalyst,
                inventory, routes, selected, pinned != null, recyclePool));
    }

    private RecipeStep stockedOreSmelt(ItemKey target, int needed, List<RecipeStep> matching,
                                       Set<ItemKey> visiting, Map<ItemKey, Integer> available) {
        if (!RecipeDirection.isIngot(target) || available.isEmpty()) return null;
        RecipeStep best = null;
        int covered = 0;
        for (RecipeStep step : matching) {
            if (!directOreSmelt(step)) continue;
            checkCancelled();
            var input = step.inputs.get(0);
            int have = countAvailableSpecInMap(available, input, visiting, Integer.MAX_VALUE);
            int amount = (int) Math.min(needed, (long) (have / input.count) * step.primaryOutputCount);
            if (amount > covered) {
                best = step;
                covered = amount;
                if (covered == needed) break;
            }
        }
        return best;
    }

    private static boolean directOreSmelt(RecipeStep step) {
        return step.kind == RecipeStep.Kind.SMELTING && step.inputs.size() == 1
                && step.outputChance == 10000 && RawMaterials.onlyOreInputs(step);
    }

    private RecipeTreeNode expandDiagnostic(ItemKey target, int needed, Set<ItemKey> visiting, boolean catalyst,
                                            ShortageInventory inventory, ShortageRoutes routes,
                                            CandidateOption selected, boolean pinned, RecyclePool parentRecycle) {
        RecipeStep recipe = selected.recipe;
        int batches = batchesFor(recipe, needed);
        BlockPos3 previous = activeSmelteryLock;
        if (selected.station != null) {
            if ((recipe.kind == RecipeStep.Kind.TIC_CASTING_TABLE || recipe.kind == RecipeStep.Kind.TIC_CASTING_BASIN)
                    && selected.station.getLinkedSmelteryPos() != null) {
                activeSmelteryLock = selected.station.getLinkedSmelteryPos();
            } else if (recipe.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY || recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT) {
                activeSmelteryLock = selected.station.pos;
            }
        }

        visiting.add(target);
        Set<ItemKey> siblings = new HashSet<>();
        List<ItemKey> occupied = new ArrayList<>();
        Map<ItemKey, Integer> used = new LinkedHashMap<>();
        List<RecipeTreeNode> children = new ArrayList<>();
        RecyclePool ownRecycle = new RecyclePool(parentRecycle);
        if (batches > 1 && recipe.isCraftingRecipe() && recipe.outputChance == 10000 && !recipe.extraOutputs.isEmpty()) {
            boolean flexibleBucket = hasMultiFamilyBucketInput(recipe);
            for (RecipeStep.ItemAmount extra : recipe.extraOutputs) {
                if (extra != null && extra.count > 0 && !extra.item.isFluid() && !extra.item.isSmelteryFluid()) {
                    int budget = (int) Math.min(Integer.MAX_VALUE, (long) (batches - 1) * extra.count);
                    if (isEmptyBucketKey(extra.item)) {
                        if (flexibleBucket) {
                            ownRecycle.addFlexibleBucketBudget(budget);
                        } else {
                            ownRecycle.add(singleKnownBucketReturnForRecipe(recipe, extra.item), budget);
                        }
                    } else {
                        ownRecycle.add(extra.item, budget);
                    }
                }
            }
        }
        try {
            for (IngredientSpec input : IngredientSpec.allocationOrder(recipe.inputs)) {
                IngredientSpec spec = chosenInput(input);
                if (spec.isProgrammedCircuit || spec.count <= 0 && !spec.nonConsumed) continue;
                RecipeTreeNode child;
                if (spec.nonConsumed) {
                    int uses = recipe.isCraftingRecipe() || recipe.isTreeFarm() ? batches : 0;
                    child = diagnosticTool(spec, visiting, siblings, inventory, routes, uses, recipe.isCraftingRecipe(), occupied);
                    occupied.add(child.item);
                } else {
                    if (splitDiagnosticInput(recipe, batches, spec, visiting, siblings, used, inventory, routes, ownRecycle, children)) {
                        continue;
                    }
                    child = diagnosticIngredient(recipe, batches, spec, visiting, siblings, used, inventory, routes, ownRecycle, children);
                }
                children.add(child);
                if (!spec.nonConsumed) siblings.add(child.item);
            }
            // 槽位顺序可能早于产出副产物的工序。只核销有确定来源且还没有被后续槽位取走的部分。
            // 不能让同一配方的前序槽位反吃本层由后续槽位提前归还的返还空容器（否则会掩盖首批启动所缺的空桶）。
            for (int index = 0; index + 1 < children.size(); index++) {
                var leaf = children.get(index);
                if (!leaf.missing || leaf.recipe != null || leaf.catalyst || leaf.hasUnverifiedBranch
                        || PlanDiagnostics.unavailablePinReason().equals(leaf.statusNote)
                        || ownRecycle.wasPreCreditedByOwnStage(leaf.item)) continue;
                int have = leaf.fromStockCount + leaf.fromEarlierStages;
                int extra = inventory.takeSurplus(leaf.item, leaf.requiredCount - have, visiting);
                if (extra == 0) continue;
                int earlier = leaf.fromEarlierStages + extra;
                children.set(index, have + extra == leaf.requiredCount
                        ? RecipeTreeNode.allocated(leaf.item, leaf.requiredCount, earlier, false)
                        : leaf.withAllocatedInputs(leaf.requiredCount, have + extra, earlier));
            }
        } finally {
            visiting.remove(target);
            activeSmelteryLock = previous;
        }
        // 没有现成材料时，避免为早期原料反向追到更晚才能做出的成品。
        int targetWave = materialDepth(target);
        if (!pinned && targetWave > 0 && recipe.kind != RecipeStep.Kind.CHISEL) {
            for (RecipeTreeNode child : children) {
                if (child.missing && !child.catalyst && materialDepth(child.item) > targetWave) {
                    routes.recordBackwardStep();
                    break;
                }
            }
        }
        boolean stationMissing = !hasStation(selected);
        int minimum = 1 + (needed - 1) / recipe.primaryOutputCount;
        int produced = (int) Math.min(Integer.MAX_VALUE, (long) recipe.primaryOutputCount * minimum);
        if (!stationMissing && children.stream().noneMatch(child -> child.hasUnverifiedBranch)) {
            // 即使缺原料，补齐后这批的余量和确定副产物仍能供后续工序使用。
            if (recipe.outputChance == 10000) {
                inventory.credit(recipe.primaryOutput, produced - needed, selected.station);
                for (RecipeStep.ItemAmount actualExtra : resolveActualExtraOutputs(recipe, batches, used)) {
                    // 循环使用过的返还桶（含提前兑现的现成满桶返还）不能再作为额外库存分给后续分支。
                    if (!collectableExtra(recipe, selected.station, actualExtra.item)) continue;
                    int reused = ownRecycle.consumedOf(actualExtra.item);
                    long remaining = (long) actualExtra.count - reused;
                    if (remaining > 0) {
                        inventory.credit(actualExtra.item, (int) Math.min(Integer.MAX_VALUE, remaining), selected.station);
                    }
                }
            }
        }
        return new RecipeTreeNode(recipe.primaryOutput, needed, 0, produced, recipe, selected.station, batches,
                catalyst, stationMissing || children.stream().anyMatch(child -> child.missing),
                diagnosticNote(selected, batches), children);
    }

    private int materialDepth(ItemKey item) {
        if (materialReachability == null) return getIntrinsicWave(item);
        int depth = materialReachability.getDepth(item);
        return depth < 0 ? 999 : depth;
    }

    private static RecipeTreeNode unavailablePin(ItemKey target, int needed, boolean catalyst) {
        return RecipeTreeNode.missingLeaf(target, needed, 0, catalyst, PlanDiagnostics.unavailablePinReason());
    }

    private RecipeTreeNode shortage(ItemKey target, int needed, int have, boolean catalyst) {
        if (ProductionQueue.stockOnly(pinnedRecipes, target)) {
            return RecipeTreeNode.materialShortage(target, needed, have, catalyst, RecipeTreeNode.Shortage.STOCK_ONLY);
        }
        if (catalyst && GtCraftTools.role(target) != null) {
            return RecipeTreeNode.missingLeaf(target, needed, have, true,
                    RtsI18n.tr("gtnhrts.plan.missing_tool_short", "Missing tool/catalyst"));
        }
        if (pinnedRecipes.containsKey(ProductionQueue.MANUAL_TREE_KEY) && lookupPinned(target) == null) {
            return RecipeTreeNode.missingLeaf(target, needed, have, catalyst, PlanDiagnostics.missingPatternReason());
        }
        if (catalyst) return RecipeTreeNode.missingLeaf(target, needed, have, true,
                RtsI18n.tr("gtnhrts.plan.missing_tool_short", "Missing tool/catalyst"));
        return RecipeTreeNode.materialShortage(target, needed, have, false, RecipeTreeNode.Shortage.MATERIAL);
    }

    private RecipeTreeNode diagnosticTool(IngredientSpec spec, Set<ItemKey> visiting, Set<ItemKey> siblings,
                                          ShortageInventory inventory, ShortageRoutes routes, int uses, boolean crafting,
                                          List<ItemKey> occupied) {
        RecipeTreeNode supplied = inventory.takeTool(spec, uses, crafting && GtCraftTools.roleOf(spec) != null, occupied);
        if (supplied != null) return supplied;
        var replacements = crafting ? GtCraftTools.replacements(spec, visiting, this::hasDirectPin) : spec.alternatives;
        if (replacements.isEmpty()) {
            var role = GtCraftTools.roleOf(spec);
            return shortage(role == null ? firstOrPlaceholder(spec) : role.key(), 1, 0, true);
        }
        if (replacements != spec.alternatives) spec = IngredientSpec.tool(replacements, spec.label);
        ItemKey tool = selectDiagnosticAlternative(spec, 1, visiting, inventory.available, siblings, true, routes);
        if (tool == null) return shortage(firstOrPlaceholder(spec), 1, 0, true);
        RecipeTreeNode child = diagnose(tool, 1, visiting, true, false, inventory, routes, null, crafting);
        if (!child.hasUnverifiedBranch && !child.isLeaf()) inventory.reserveProducedTool(child.item);
        return child;
    }

    private boolean splitDiagnosticInput(RecipeStep parent, int batches, IngredientSpec spec,
                                         Set<ItemKey> visiting, Set<ItemKey> siblings, Map<ItemKey, Integer> used,
                                         ShortageInventory inventory, ShortageRoutes routes,
                                         RecyclePool recyclePool, List<RecipeTreeNode> children) {
        long total = (long) batches * spec.count;
        if (!parent.isCraftingRecipe() || total < 2 || total > Integer.MAX_VALUE || spec.consumptionChance < 10000
                || spec.alternatives.size() < 2 || spec.alternatives.size() > ShortageRoutes.MAX_CHOICES
                || inventory.available.isEmpty()) return false;
        for (ItemKey alt : spec.alternatives) {
            if (alt == null || alt.isFluid() || alt.isSmelteryFluid() || alt.isFilledWaterBucket()
                    || alt.meta == ItemKey.WILDCARD_META || hasDirectPin(alt)
                    || countAvailableInMap(inventory.available, alt, visiting) > 0) return false;
        }
        Map<ItemKey, Integer> capacity = new LinkedHashMap<>();
        for (ItemKey alt : spec.alternatives) {
            if (RecipeSelection.matchesAnyVisiting(alt, visiting)) continue;
            int checked = 0;
            for (RecipeStep producer : diagnosticRecipes(alt, false, null)) {
                if (++checked > DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_SUBRECIPES_CHECKED) break;
                if (producer.outputChance < 10000 || producer.inputs.isEmpty()) continue;
                int runs = batchesFor(producer, (int) total);
                for (IngredientSpec input : producer.inputs) {
                    if (input.isProgrammedCircuit || input.nonConsumed || input.count <= 0) continue;
                    int available = countAvailableSpecInMap(inventory.available, input, visiting, Integer.MAX_VALUE);
                    runs = Math.min(runs, available / input.count);
                    if (runs == 0) break;
                }
                if (runs > 0) capacity.merge(alt, (int) Math.min(total, (long) runs * producer.primaryOutputCount), Math::max);
            }
        }
        if (capacity.size() < 2 || capacity.values().stream().anyMatch(n -> n >= total)) return false;
        int choice = routes.choose(1 + capacity.size());
        if (choice == 0) return false;
        ItemKey first = new ArrayList<>(capacity.keySet()).get(choice - 1);
        int amount = capacity.get(first);
        List<ItemKey> others = new ArrayList<>(capacity.keySet());
        others.remove(first);
        for (var part : List.of(IngredientSpec.consumed(first, amount),
                IngredientSpec.consumedAny(others, (int) total - amount, spec.label))) {
            var child = diagnosticIngredient(parent, 1, part, visiting, siblings, used, inventory, routes, recyclePool, children);
            children.add(child);
            siblings.add(child.item);
        }
        return true;
    }

    private RecipeTreeNode diagnosticIngredient(RecipeStep parent, int batches, IngredientSpec spec,
                                                Set<ItemKey> visiting, Set<ItemKey> siblings, Map<ItemKey, Integer> used,
                                                ShortageInventory inventory, ShortageRoutes routes,
                                                RecyclePool recyclePool, List<RecipeTreeNode> children) {
        ItemKey first = firstOrPlaceholder(spec);
        if ((long) spec.count * batches > Integer.MAX_VALUE) {
            return RecipeTreeNode.unverifiedLeaf(first, Integer.MAX_VALUE, 0, false);
        }
        int required = spec.plannedAmount(batches, 0, spec.consumptionChance < 10000 && parent.hasFixedConsumption());
        // 多批循环复用的容器：第 2..B 批可直接复用前一批返还的容器，首批仍需实有或上游补足。
        if (batches > 1 && recyclePool != null && spec.alternatives.size() == 1
                && !first.isFluid() && !first.isSmelteryFluid()) {
            int maxReusable = (int) Math.min(required - spec.count, (long) (batches - 1) * spec.count);
            if (maxReusable > 0) {
                int reused = recyclePool.draw(first, maxReusable);
                required -= reused;
            }
        }
        int quantum = OreDictVariantQuantizationPolicy.computeBatchQuantumUnit(
                parent.isMachineRecipe() || parent.isTinkersRecipe() || parent.isTinkersSmelteryRecipe(),
                first.isFluid() || first.isSmelteryFluid(), spec.count);
        if (first.isFluid() && spec.alternatives.size() > 1) {
            // 同一个槽的候选流体分开试。整单复算也不能把两种蒸汽的余量加在一起。
            ItemKey fluid = selectDiagnosticAlternative(spec, required, visiting, inventory.available, siblings, false, routes);
            if (fluid == null) return RecipeTreeNode.unverifiedLeaf(first, required, 0, false);
            spec = IngredientSpec.consumed(fluid, spec.count);
        }
        List<ItemKey> ordered = orderDiagnosticStockAlternatives(
                spec.stockAlternatives(inventory.available.keySet()), required, visiting,
                inventory.available, routes);
        // 有现货也要试一次改用可加工的替代品，给后面只能用这一种材料的工序留料。
        if (!ordered.isEmpty() && ordered.size() < spec.alternatives.size()
                && !hasDirectPin(ordered.get(0)) && routes.choose(2) == 1) {
            List<ItemKey> alternatives = new ArrayList<>(spec.alternatives);
            alternatives.removeAll(ordered);
            alternatives.removeIf(key -> key == null || RecipeSelection.matchesAnyVisiting(key, visiting)
                    || (!ProductionPlanner.isCanonicalBaseMaterial(key) && !hasForwardProducer(key, visiting)));
            if (!alternatives.isEmpty()) {
                spec = IngredientSpec.consumedAny(alternatives, spec.count, spec.label);
                ordered = Collections.emptyList();
            }
        }
        Map<ItemKey, Integer> usedBeforeTake = recyclePool != null && parent.isCraftingRecipe()
                && !parent.extraOutputs.isEmpty() ? new LinkedHashMap<>(used) : null;
        ShortageInventory.Portion portion = inventory.take(ordered, required, quantum, visiting, activeSmelteryLock, used);
        if (portion.lastKey != null) siblings.add(portion.lastKey);
        if (portion.taken == required) {
            return portion.display(required, null, children);
        }

        int remainder = required - portion.taken;
        // 库存已有部分满桶（如 1 桶混凝土或 1 桶水）且本工序会返还空桶时，先用现有满桶完成对应批次，
        // 把从本层返还额度中扣出的对应材质空桶提前归还库存，再选择余下批次的路线与缺口。
        if (portion.taken > 0 && remainder > 0 && recyclePool != null && parent.isCraftingRecipe()
                && parent.outputChance == 10000 && !parent.extraOutputs.isEmpty() && usedBeforeTake != null) {
            boolean preCreditedBucket = false;
            for (Map.Entry<ItemKey, Integer> e : used.entrySet()) {
                int delta = e.getValue() - usedBeforeTake.getOrDefault(e.getKey(), 0);
                if (delta <= 0) continue;
                ItemKey emptyBucket = filledBucketEmptyContainer(e.getKey());
                if (emptyBucket != null) {
                    int preCredit = recyclePool.drawOwnFlexible(emptyBucket, delta);
                    if (preCredit < delta) {
                        preCredit += recyclePool.drawOwn(emptyBucket, delta - preCredit);
                    }
                    if (preCredit > 0) {
                        inventory.credit(emptyBucket, preCredit, null);
                        recyclePool.recordPreCredited(emptyBucket, preCredit);
                        preCreditedBucket = true;
                    }
                }
            }
            if (!preCreditedBucket && !first.isFluid() && !first.isSmelteryFluid()
                    && ProductionPlanner.estimateMaxStackSize(first) == 1) {
                int stockedBatches = portion.taken / Math.max(1, spec.count);
                if (stockedBatches > 0) {
                    for (RecipeStep.ItemAmount extra : parent.extraOutputs) {
                        if (extra == null || extra.count <= 0 || extra.item.isFluid() || extra.item.isSmelteryFluid()
                                || isEmptyBucketKey(extra.item)) continue;
                        int preCredit = recyclePool.drawOwn(extra.item, stockedBatches * extra.count);
                        if (preCredit > 0) {
                            inventory.credit(extra.item, preCredit, null);
                            recyclePool.recordPreCredited(extra.item, preCredit);
                        }
                    }
                }
            }
        }

        ItemKey chosen = selectDiagnosticAlternative(spec, remainder, visiting, inventory.available, siblings, false, routes);
        if (chosen == null) return portion.display(required,
                RecipeTreeNode.unverifiedLeaf(first, remainder, 0, false), children);
        // 机器的不同变体不能拼成一批。选定最后一种后，可把它的零头和同种补料合并。
        if (quantum > 1 && chosen.meta != ItemKey.WILDCARD_META) {
            ShortageInventory.Portion partial = inventory.take(Collections.singletonList(chosen), remainder, 1,
                    visiting, activeSmelteryLock, used);
            portion.include(partial);
            remainder -= partial.taken;
            if (remainder == 0) return portion.display(required, null, children);
        }
        // 多候选满桶槽位选定具体铁/陶材质后，将该层剩余返还额度绑定到对应空桶材质再下钻子配方。
        if (recyclePool != null && parent.isCraftingRecipe() && parent.outputChance == 10000
                && recyclePool.flexibleBucketBudget() > 0) {
            ItemKey chosenEmpty = filledBucketEmptyContainer(chosen);
            if (chosenEmpty != null) {
                int maxRem = Math.max(0, remainder - spec.count);
                recyclePool.materializeOwnFlexible(chosenEmpty, maxRem);
            }
        }
        RecipeTreeNode child = diagnose(chosen, remainder, visiting, false, parent.kind == RecipeStep.Kind.CHISEL,
                inventory, routes, recyclePool, false);
        used.merge(child.item, remainder, Integer::sum);
        return portion.display(required, child, children);
    }

    private static boolean hasStation(CandidateOption option) {
        return option.station != null || option.recipe.kind == RecipeStep.Kind.CRAFTING_2X2
                || option.recipe.kind == RecipeStep.Kind.CHISEL;
    }

    /** 快速排序只决定先试哪条路线，最终结果由整单缺口决定。 */
    private List<CandidateOption> diagnosticOptions(ItemKey target, int needed, Set<ItemKey> visiting,
                                                     Map<ItemKey, Integer> pool, List<RecipeStep> candidates,
                                                     String pinned) {
        Set<ItemKey> ancestors = new HashSet<>(visiting);
        ancestors.add(target);
        List<CandidateOption> options = new ArrayList<>();
        int wave = materialDepth(target);
        // 零散粉末可能让筛选图误判整批锭都能做出。能直接熔炼粗矿时也要把该路线放在前面比较。
        boolean directOre = wave == 1 && RecipeDirection.isIngot(target) && candidates.stream().anyMatch(recipe ->
                recipe.kind == RecipeStep.Kind.SMELTING && RawMaterials.onlyOreInputs(recipe));
        boolean gatherable = pinned == null && RawMaterials.canGather(target);
        for (RecipeStep raw : candidates) for (var choice : stationChoices(raw)) {
            checkCancelled();
            var recipe = choice.recipe();
            if (RecipeSelection.hasImmediateCycleInput(recipe, ancestors)) continue;
            boolean explicit = pinned != null && PinnedRecipeSpec.matchesExactRecipe(recipe, pinned);
            int batches = orderBatches(recipe, needed);
            if (pinned == null && GtCraftTools.requiresDisposableProduction(recipe, batches, pool)) continue;
            int depth = reachability != null ? reachability.getRecipeDepth(recipe) : 0;
            CandidateOption option = new CandidateOption(recipe, stationFor(choice, batches, pool, ancestors),
                    batches, depth >= 0 ? depth : 999);
            option.stockReadiness = scoreDiagnosticStockReadiness(recipe, batches, pool);
            option.readyFromStock = canStartFromStock(option, batches, pool, ancestors);
            // 缺蒸汽只展开现有锅炉、烧水加热器、登记产线和可直接取用的容器。
            if (pinned == null && FluidSupply.isSteam(target) && (!hasStation(option)
                    || (FluidSupply.needsStockedContainer(recipe) && !option.readyFromStock))) continue;
            // 采集物可用现货转换或由已有产线供给，不能为了补水或粗矿再去索要污水或成品块。
            if (gatherable && (!hasStation(option) || (!option.readyFromStock && !recipe.inputs.isEmpty()
                    && !RawMaterials.processesMinedDrop(target, recipe) && !FluidSupply.compressesAir(recipe)))) continue;
            if (!explicit && !option.readyFromStock) {
                if (recipe.kind == RecipeStep.Kind.CHISEL && !hasAnyNonChiselProducerForDiagnostic(recipe, target)) continue;
                if (RecipeDirection.unpacksStorage(recipe)) continue;
                if (isReversePacking(recipe) && !hasIndependentPackingSource(recipe, ancestors)) continue;
                option.source = RecipeDirection.source(recipe);
                option.directFluidFeed = FluidSupply.hasDirectFeed(recipe);
            }
            if (pinned == null && candidates.size() > 1) option.questScore = questHints.score(recipe);
            if (candidates.size() > ShortageRoutes.MAX_CHOICES) {
                estimateDiagnosticInputs(option, batches, pool, ancestors);
            }
            if (materialReachability != null) {
                int materialDepth = materialReachability.getRecipeDepth(recipe);
                option.materialDepth = materialDepth >= 0 ? materialDepth : 999;
                option.untracedInput = materialDepth < 0 && !option.readyFromStock
                        && (reachability == null || option.reachDepth >= 999);
            } else {
                option.materialDepth = computeCandidateBackwardWaveRank(recipe, batches, wave, ancestors, pool);
            }
            // 缺空单元时，正向图也会断开。保留有基础原料的制气和炼油路线与现有机器比较。
            if (option.directFluidFeed && hasStation(option)) option.untracedInput = false;
            options.add(option);
        }

        // 不让没有原料支持的形态转换占据首选，即使缺少生产该材料的机器也要给出真实前置条件。
        if (pinned == null && options.stream().anyMatch(o -> o.source != RecipeDirection.Source.CONVERSION)) {
            boolean primaryAvailable = options.stream().anyMatch(o ->
                    o.source != RecipeDirection.Source.CONVERSION && hasStation(o));
            // 少量成粉会把图上的深度压到零，不能借此假定有足够的小堆粉可供合并。
            boolean partialPowder = materialReachability != null && wave == 0 && primaryAvailable
                    && target.oreTags.stream().anyMatch(tag -> tag != null && tag.startsWith("dust"));
            options.removeIf(o -> o.source == RecipeDirection.Source.CONVERSION && (o.untracedInput || !hasStation(o)
                    || (materialReachability != null && wave > 0 && o.materialDepth > wave)
                    || partialPowder
                    || (!primaryAvailable && materialReachability == null)));
        }
        // 同时缺多种机器时，优先在当前电压和最低可生产电压之间选型。不能因为高阶工序
        // 少一台前置机器，就让早期玩家为本可在 LV 反应釜里做的材料建 T7 产线。
        if (pinned == null && options.size() > 1 && options.stream().noneMatch(RecipeSearch::hasStation)) {
            int minimum = options.stream().mapToInt(o -> o.recipe.minTier).min().orElse(0);
            int current = stations.stream().filter(station -> station != null).mapToInt(station -> station.tier).max().orElse(0);
            options.removeIf(o -> o.recipe.minTier > Math.max(minimum, current));
        }
        // 已有机器的全部输入都找不到来源时，先展示前置材料可取得、只差机器的工序。
        if (pinned == null) RecipeSelection.preferIndustrialFurnace(options);
        boolean hasLocalSource = options.stream().anyMatch(o -> hasStation(o) && !o.untracedInput);
        boolean useFluidFeed = options.stream().anyMatch(o -> o.directFluidFeed && hasStation(o))
                && (reachability == null || options.stream().noneMatch(o -> o.reachDepth < 999 && hasStation(o)));
        boolean preferSynthesis = pinned == null && ProductionPlanner.isMoltenPolyethylene(target)
                && options.stream().anyMatch(option -> ProductionPlanner.usesEthylene(option.recipe));
        if (preferSynthesis) {
            for (CandidateOption option : options) {
                option.unstockedRemelt = "gt.recipe.fluidextractor".equals(option.recipe.machineId)
                        && !option.readyFromStock;
            }
        }
        if (!PinnedRecipeSpec.hasExplicitRecipeConstraint(pinned))
            preferStockedProcessFluid(options, needed, pool, ancestors);
        boolean stockedOre = pinned == null && RecipeDirection.isIngot(target)
                && options.stream().anyMatch(o -> o.stockReadiness > 0 && directOreSmelt(o.recipe));
        Comparator<CandidateOption> availability = Comparator
                .comparingInt((CandidateOption option) -> PinnedRecipeSpec.matchRank(option.recipe, pinned))
                // 背包里有可直接熔炼的粗矿时，缺熔炉也先说明缺哪台机器，别先倒推铁粒和矿莓。
                .thenComparing(option -> stockedOre && !option.readyFromStock && isReversePacking(option.recipe))
                .thenComparing(option -> option.usesSingleUse)
                .thenComparing(option -> option.unstockedRemelt)
                .thenComparingInt(option -> !hasLocalSource && materialReachability != null && option.untracedInput ? 1 : 0)
                .thenComparingInt(option -> hasStation(option) ? 0 : 1)
                .thenComparingInt(option -> hasStation(option) ? 0 : option.recipe.minTier)
                .thenComparing(option -> option.untracedInput)
                .thenComparing(option -> option.recipe.isTinkersSmelteryRecipe())
                .thenComparing(option -> option.primitiveFallback)
                .thenComparing(option -> option.needsFluidPreparation)
                .thenComparingInt(option -> option.readyFromStock ? 0 : 1)
                .thenComparingInt(option -> useFluidFeed && !option.directFluidFeed ? 1 : 0)
                // 概率副产物可能只需两步，却要消耗大量别的矿。先找确定产出的主配方。
                .thenComparingInt(option -> option.recipe.outputChance < 10000 ? 1 : 0)
                .thenComparingInt(option -> option.recipe.primaryOutputSlotIndex > 0 ? 1 : 0)
                // 例如聚合物先有熔融液，再制成条和粉，不能因浇铸只是转形就优先倒查粉末。
                .thenComparingInt(option -> materialReachability != null && wave > 0 && option.materialDepth > wave
                        && (reachability == null || option.reachDepth >= 999) ? 1 : 0)
                .thenComparing(option -> option.source)
                .thenComparingInt(option -> materialReachability == null || directOre ? 0 : option.reachDepth)
                .thenComparingInt(option -> option.materialDepth)
                .thenComparingInt(option -> option.recipe.kind == RecipeStep.Kind.CHISEL ? 1 : 0)
                .thenComparingInt(option -> option.reachDepth < 999 ? 0 : 1);
        options.sort(availability
                .thenComparingDouble(option -> option.materialForOrder)
                .thenComparing(option -> !option.readyFromStock && RawMaterials.requiresHostRock(option.recipe))
                .thenComparingInt(option -> -option.questScore)
                .thenComparingInt(option -> RecipeSelection.effectiveDepth(option) * 100 - option.stockReadiness)
                .thenComparingInt(option -> hasStrippedWoodInput(option.recipe) ? 1 : 0)
                .thenComparingDouble(option -> option.recipe.consumedInputsPerOutput())
                .thenComparingInt(option -> RecipeSelection.kindPriority(option.recipe.kind))
                .thenComparingInt(option -> option.recipe.minTier)
                .thenComparingDouble(option -> option.recipe.materialCostPerBatch() * option.batches)
                .thenComparing(RecipeSelection::compareStable));

        int checkLimit = Math.min(options.size(), DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_CYCLE_CHECKS_PER_NODE);
        if (target.isFluid() && pinned == null && checkLimit > 1 && options.get(0).reachDepth >= 999) {
            preferStockedFluidFeed(options, checkLimit, availability, ancestors, pool);
        }
        if (pinned == null && options.size() > 1) RecipeSelection.preferCost(options, costs, pool);
        if (materialReachability != null && !options.isEmpty() && options.get(0).materialDepth < 999) return options;
        for (int index = 0; index < checkLimit; index++) {
            CandidateOption option = options.get(index);
            if (option.unstockedRemelt && !options.get(0).unstockedRemelt) continue;
            if (canSatisfyStepWithoutAncestorCycle(option.recipe, orderBatches(option.recipe, needed),
                    target, visiting, pool, true)) {
                if (index > 0) Collections.swap(options, 0, index);
                break;
            }
        }
        return options;
    }

    private void estimateDiagnosticInputs(CandidateOption option, int batches, Map<ItemKey, Integer> pool,
                                          Set<ItemKey> ancestors) {
        List<ItemKey> occupied = new ArrayList<>();
        for (IngredientSpec spec : option.recipe.inputs) {
            if (spec.isProgrammedCircuit) continue;
            int needed = spec.nonConsumed ? 1 : (int) Math.min(Integer.MAX_VALUE, (long) batches * spec.count);
            int available = spec.nonConsumed ? (allocateTool(spec, pool, occupied) ? 1 : 0)
                    : countAvailableSpecInMap(pool, spec, ancestors, needed);
            if (available >= needed) continue;
            option.materialForOrder += RecipeStep.materialUnits(firstOrPlaceholder(spec), needed - available);
            // 宽配方表只试前几项。缺少上游的加工品不能凭少量用料挤掉能从矿石起步的候选。
            if (!spec.nonConsumed && !spec.alternatives.isEmpty() && spec.alternatives.stream()
                    .allMatch(key -> getIntrinsicWave(key) == 0 && RawMaterials.isUntracedIntermediate(key))) {
                option.untracedInput = true;
            }
        }
    }

    private static boolean isReversePacking(RecipeStep recipe) {
        // 四块普通砖合成砖块也是单槽数量为四的配方，不能按拆包处理。
        if (!RecipeSelection.isTrivialStorageUnpackOrNuggetRecipe(recipe)) return false;
        // 锭拆粒、粉拆成小撮是正常的正向配方。只拦截从存储块倒推普通材料的情况。
        if (ProductionPlanner.isCanonicalBaseMaterial(recipe.primaryOutput)) {
            if (recipe.primaryOutputCount == 9) return true;
            // 旧存档中的粒可能没有矿辞，仍能根据九个相同输入合成一个锭识别压粒配方。
            if (recipe.primaryOutputCount == 1 && recipe.materialCostPerBatch() == 9) return true;
        }
        for (IngredientSpec spec : recipe.inputs) {
            if (spec.nonConsumed || spec.isProgrammedCircuit) continue;
            for (ItemKey key : spec.alternatives) {
                String item = key.registryId.toLowerCase(Locale.ROOT);
                if (recipe.primaryOutputCount == 9 && item.contains("block")) return true;
                if (item.contains("slab") || item.contains("nugget") || item.contains("dustsmall")
                        || item.contains("dusttiny")) return true;
                for (String tag : key.oreTags) {
                    if (recipe.primaryOutputCount == 9 && tag.startsWith("block")) return true;
                    if (tag.startsWith("nugget") || tag.startsWith("dustSmall") || tag.startsWith("dustTiny")) return true;
                }
            }
        }
        return false;
    }

    private static String diagnosticNote(CandidateOption option, int batches) {
        RecipeStep recipe = option.recipe;
        if (hasStation(option)) {
            String name = option.station != null ? option.station.displayName
                    : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2");
            return name + " x" + batches;
        }
        boolean multiFluid = StageMetrics.countDistinctFluidInputs(recipe) > 1
                || StageMetrics.countDistinctFluidOutputs(recipe) > 1;
        return RtsI18n.trf("gtnhrts.plan.missing_station_short", "Missing: %s", RtsI18n.machineName(recipe.machineId))
                + (recipe.minTier > 0 ? " (T" + recipe.minTier + "+)" : "")
                + (multiFluid ? RtsI18n.zhEn(" [多流体/需多方块]", " [2+ fluids / Multiblock]") : "")
                + (recipe.requiredHeat > 0 ? " (" + recipe.requiredHeat + "K)" : "")
                + (recipe.requiresCleanroom ? " [" + RtsI18n.tr("gtnhrts.cleanroom_short", "CR") + "]" : "");
    }

    /**
     * 为配料替代项按实时库存充足度排序：用户显式钉选优先 -> 单一子类型库存足以覆盖全额需求优先 -> 有部分库存次之。
     */
    /** 只在配方已允许替换时比较加工成本，不扩大可用矿辞。 */
    static int refinementCost(ItemKey item) {
        if (item == null) return 0;
        for (String tag : item.oreTags) {
            // GTNH registers WroughtIron under its internal name CastIron.
            if (tag != null && (tag.endsWith("WroughtIron") || tag.endsWith("CastIron"))) return 1;
        }
        return 0;
    }

    /** 不让同一槽位的另一种现货绕过本单选中的做法。实际规划和缺料树共用此限制。 */
    private IngredientSpec chosenInput(IngredientSpec spec) {
        if (freshInputs.isEmpty() || spec.isProgrammedCircuit || spec.alternatives.isEmpty()) return spec;
        for (ItemKey item : freshInputs) {
            if (!spec.accepts(item)) continue;
            for (ItemKey alt : spec.alternatives) {
                if (alt == null || !item.matches(alt)) continue;
                if (spec.alternatives.size() == 1 && alt.equals(item)) return spec;
                return new IngredientSpec(List.of(alt.meta == ItemKey.WILDCARD_META ? item : alt),
                        spec.count, spec.nonConsumed, false, spec.circuitNumber, spec.label)
                        .withConsumptionChance(spec.consumptionChance);
            }
        }
        return spec;
    }

    private List<ItemKey> orderStockAlternatives(List<ItemKey> alternatives, Set<ItemKey> visiting) {
        if (alternatives == null || alternatives.size() <= 1) return alternatives;
        List<ItemKey> ordered = new ArrayList<>(alternatives);
        Map<ItemKey, Integer> amounts = new HashMap<>();
        for (ItemKey alt : ordered) amounts.put(alt, countAvailableInMap(stock, alt, visiting));
        ordered.sort(Comparator
                .comparingInt((ItemKey alt) -> hasDirectPin(alt) ? 0 : 1)
                .thenComparingInt(alt -> -amounts.get(alt))
                .thenComparing(CircuitIngredient::generic)
                .thenComparingInt(RecipeSearch::refinementCost));
        if (choices != null && !hasDirectPin(ordered.get(0))) {
            int stocked = 0;
            while (stocked < ordered.size() && amounts.get(ordered.get(stocked)) > 0) stocked++;
            int position = choices.position(stocked);
            int index = choices.first(position);
            if (index > 0 && index < stocked) Collections.swap(ordered, 0, index);
            choices.remember(position, index, stocked);
        }
        return ordered;
    }

    private List<ItemKey> orderDiagnosticStockAlternatives(List<ItemKey> alternatives, int needed,
                                                           Set<ItemKey> visiting, Map<ItemKey, Integer> pool,
                                                           ShortageRoutes routes) {
        if (alternatives.size() <= 1) return alternatives;
        Map<ItemKey, Integer> amounts = new LinkedHashMap<>();
        for (ItemKey alt : alternatives) {
            int amount = countAvailableInMap(pool, alt, visiting);
            if (amount > 0) amounts.put(alt, amount);
        }
        List<ItemKey> ordered = new ArrayList<>(amounts.keySet());
        ordered.sort(Comparator.comparingInt((ItemKey alt) -> hasDirectPin(alt) ? 0 : 1)
                .thenComparingInt(alt -> amounts.get(alt) >= needed ? 0 : 1)
                .thenComparingInt(alt -> -amounts.get(alt))
                .thenComparingInt(RecipeSearch::refinementCost));
        if (ordered.size() > 1 && !hasDirectPin(ordered.get(0))) {
            Collections.swap(ordered, 0, routes.choose(ordered.size()));
        }
        return ordered;
    }

    /** 统计指定库存表中匹配 {@code alt}、不在当前访问栈 {@code visiting} 中且扣除受保护工具与祖先镜像锁后的可用数量。 */
    private int countAvailableInMap(Map<ItemKey, Integer> map, ItemKey alt, Set<ItemKey> visiting) {
        if (map == null || alt == null) return 0;
        Map<ItemKey, Integer> mirrorMap = (map == this.stock) ? this.mirroredContainers : this.diagMirroredContainers;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            ItemKey ek = e.getKey();
            int v = e.getValue() != null ? e.getValue() : 0;
            if (v <= 0 || !ek.matches(alt) || RecipeSelection.matchesAnyVisiting(ek, visiting)) continue;
            if (ek.isFluid() && visiting != null && !visiting.isEmpty() && mirrorMap != null && !mirrorMap.isEmpty()) {
                v = Math.max(0, v - FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                        ek.getFluidName(), mirrorMap, visiting));
                if (v <= 0) continue;
            }
            int avail = v - reservedCount(ek);
            if (avail > 0) sum = addStock(sum, avail);
        }
        return sum;
    }

    /**
     * 为 OreDict 多替代项槽位（如床的 {@code ore:fenceWood}）对可合成候选子类型排序：
     * 1) 用户显式钉选优先；
     * 2) 与当前阶段/已消耗库存同类型材质（如已用樱花木板，则优先樱花木栅栏）且现有原料数量充足的成品优先；
     * 3) 上游一步原料在现有库存中数量充足的成品优先；
     * 4) 最小可达合成深度兜底。
     */
    private List<ItemKey> orderCraftableAlternatives(List<ItemKey> alternatives,
                                                     int needed,
                                                     Map<ItemKey, Integer> siblingConsumed,
                                                     Set<ItemKey> visiting) {
        List<ItemKey> orderedAlts = new ArrayList<>(alternatives);
        if (orderedAlts.stream().anyMatch(key -> !CircuitIngredient.generic(key)))
            orderedAlts.removeIf(CircuitIngredient::generic);
        if (reachability != null) {
            orderedAlts.removeIf(alt -> !reachability.isReachable(alt) && !hasLiveCraftableRecipe(alt, visiting));
        }
        if (orderedAlts.size() <= 1) {
            return orderedAlts;
        }
        final Map<ItemKey, AlternativePriority> priorityByAlt = new HashMap<>(orderedAlts.size() * 2);
        for (ItemKey alt : orderedAlts) {
            priorityByAlt.put(alt, scoreAlternativeCraftPriority(alt, needed, siblingConsumed, visiting));
        }
        orderedAlts.sort(Comparator
                .comparingInt((ItemKey alt) -> hasDirectPin(alt) ? 0 : 1)
                .thenComparingDouble(alt -> costs == null ? 0 : costs.minCost(alt))
                .thenComparing(alt -> priorityByAlt.get(alt).fallback())
                .thenComparingInt(RecipeSearch::refinementCost)
                .thenComparingInt(alt -> priorityByAlt.get(alt).readyFromStock() ? 0 : 1)
                .thenComparingInt(alt -> reachability != null && reachability.isReachable(alt) ? reachability.getDepth(alt) : 1)
                .thenComparingInt(alt -> -priorityByAlt.get(alt).score()));
        return orderedAlts;
    }

    private boolean hasLiveCraftableRecipe(ItemKey alt, Set<ItemKey> visiting) {
        if (alt == null || RecipeSelection.matchesAnyVisiting(alt, visiting)) return false;
        List<RecipeStep> recs = recipesFor(alt);
        if (recs == null || recs.isEmpty()) return false;
        List<RecipeStep> filtered = applyStrictPinFilter(recs, lookupPinned(alt));
        for (RecipeStep r : filtered) {
            if (r == null || r.isRecycle || !ProductionPlanner.matchesTargetOrToolFamily(r.primaryOutput, alt)) continue;
            if (findBestStationFor(r) == null
                    && r.kind != RecipeStep.Kind.CRAFTING_2X2
                    && r.kind != RecipeStep.Kind.CHISEL) continue;
            if (canUseNewOutputs(r, visiting)) return true;
        }
        return false;
    }

    private record AlternativePriority(boolean fallback, boolean readyFromStock, int score) {
        static final AlternativePriority UNAVAILABLE = new AlternativePriority(true, false, -10000);
    }

    /** 同一矿辞下先选能用普通机器制作的材料，再比较实时现货直出、同材质偏好和加工深度。 */
    private AlternativePriority scoreAlternativeCraftPriority(ItemKey alt, int needed,
                                                              Map<ItemKey, Integer> siblingConsumed,
                                                              Set<ItemKey> visiting) {
        if (alt == null || RecipeSelection.matchesAnyVisiting(alt, visiting)) return AlternativePriority.UNAVAILABLE;
        List<RecipeStep> recs = recipesFor(alt);
        if (recs == null || recs.isEmpty()) return AlternativePriority.UNAVAILABLE;
        String altPin = lookupPinned(alt);
        List<RecipeStep> filtered = applyStrictPinFilter(recs, altPin);
        AlternativePriority best = AlternativePriority.UNAVAILABLE;
        int inspected = 0;
        for (RecipeStep r : filtered) {
            if (r.isRecycle || !ProductionPlanner.matchesTargetOrToolFamily(r.primaryOutput, alt)) continue;
            if (reachability != null && reachability.getRecipeDepth(r) < 0 && !canUseNewOutputs(r, visiting)) continue;
            WorldStation station = findBestStationFor(r);
            if (station == null
                    && r.kind != RecipeStep.Kind.CRAFTING_2X2
                    && r.kind != RecipeStep.Kind.CHISEL) {
                continue;
            }
            int estBatches = orderBatches(r, needed);
            if (RecipeSelection.hasImmediateCycleInput(r, visiting)) continue;
            if (inspected++ >= 16) break;
            boolean fallback = r.isTinkersSmelteryRecipe();
            if (fallback && !best.fallback()) continue;

            int readiness = scoreStockReadiness(r, estBatches, visiting);
            CandidateOption probe = new CandidateOption(r, station, estBatches, 0);
            probe.stockReadiness = readiness;
            boolean readyNow = canStartFromStock(probe, estBatches, stock, visiting);
            int specificStockBonus = 0;
            int affinityBonus = 0;
            for (IngredientSpec sp : r.inputs) {
                if (sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                int req = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, (long) sp.count * estBatches));
                int haveNow = countMatchingAny(sp, req, visiting);
                boolean isSpecificSubtype = sp.alternatives.size() <= 6;
                if (isSpecificSubtype) {
                    if (haveNow >= req) {
                        specificStockBonus += 2000;
                    } else if (haveNow > 0) {
                        specificStockBonus += 300 + (int) (900L * haveNow / req);
                    } else if (canSatisfyInOneStepFromStock(sp, req, visiting)) {
                        specificStockBonus += 900;
                    }
                    if (matchesAnyUsedKey(sp, siblingConsumed) || matchesAnyUsedKey(sp, baseUsed)) {
                        if (haveNow >= req) {
                            affinityBonus += 4000;
                        } else if (haveNow > 0 || canSatisfyInOneStepFromStock(sp, req - haveNow, visiting)) {
                            affinityBonus += 1800;
                        } else {
                            affinityBonus += 600;
                        }
                    }
                }
            }
            int depthPenalty = reachability != null && reachability.getRecipeDepth(r) >= 0
                    ? Math.max(0, reachability.getRecipeDepth(r)) * 50 : 0;
            int chancePenalty = ChancedRecipePriorityPolicy.computeAlternativeChancePenalty(r.outputChance);
            int recScore = affinityBonus + specificStockBonus + readiness * 4 - depthPenalty - chancePenalty;
            if (fallback != best.fallback()
                    || (fallback == best.fallback() && readyNow != best.readyFromStock() && readyNow)
                    || (fallback == best.fallback() && readyNow == best.readyFromStock() && recScore > best.score())) {
                best = new AlternativePriority(fallback, readyNow, recScore);
            }
        }
        return best;
    }

    /** 统计 Chisel 雕琢配方所需的消耗源方块在指定库存映射中的非祖先可用数量。 */
    private int countChiselSourceInStock(RecipeStep step, Set<ItemKey> visiting, Map<ItemKey, Integer> stockMap) {
        if (step == null || stockMap == null || stockMap.isEmpty()) return 0;
        for (IngredientSpec sp : step.inputs) {
            if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
            return countAvailableSpecInMap(stockMap, sp, visiting, Integer.MAX_VALUE);
        }
        return 0;
    }

    /** 计算执行 {@code estBatches} 批 Chisel 雕琢所需的源方块总件数。 */
    private static int requiredChiselSourceCount(RecipeStep step, int estBatches) {
        if (step == null) return 1;
        int safeB = Math.max(1, estBatches);
        for (IngredientSpec sp : step.inputs) {
            if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed) continue;
            return (int) Math.min(Integer.MAX_VALUE, Math.max(1L, (long) sp.count * safeB));
        }
        return safeB;
    }

    /**
     * 检查 Chisel 雕琢配方的每项消耗源方块是否至少拥有一条当前机器可用且可达的非 Chisel 生产路线。
     */
    private boolean hasReachableNonChiselProducer(RecipeStep chiselStep, Set<ItemKey> visiting) {
        if (chiselStep == null) return false;
        for (IngredientSpec sp : chiselStep.inputs) {
            if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
            boolean anyOk = false;
            for (ItemKey alt : sp.alternatives) {
                if (alt == null || RecipeSelection.matchesAnyVisiting(alt, visiting)) continue;
                List<RecipeStep> recs = recipesFor(alt);
                if (recs == null || recs.isEmpty()) continue;
                for (RecipeStep r : recs) {
                    if (r == null || r.isRecycle || r.kind == RecipeStep.Kind.CHISEL) continue;
                    if (!ProductionPlanner.matchesTargetOrToolFamily(r.primaryOutput, alt)) continue;
                    if (reachability != null && reachability.getRecipeDepth(r) < 0) continue;
                    if (findBestStationFor(r) == null && r.kind != RecipeStep.Kind.CRAFTING_2X2) continue;
                    anyOk = true;
                    break;
                }
                if (anyOk) break;
            }
            if (!anyOk) return false;
        }
        return true;
    }

    /** 诊断树专用：检查 Chisel 源方块是否存在非回收、非 Chisel 且非平凡拆包/压粒的正向生产配方。 */
    private boolean hasAnyNonChiselProducerForDiagnostic(RecipeStep chiselStep, ItemKey currentTarget) {
        if (chiselStep == null) return false;
        for (IngredientSpec sp : chiselStep.inputs) {
            if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
            boolean anyOk = false;
            for (ItemKey alt : sp.alternatives) {
                if (alt == null || (currentTarget != null && alt.matches(currentTarget))) continue;
                List<RecipeStep> recs = recipesFor(alt);
                if (recs == null) continue;
                for (RecipeStep r : recs) {
                    if (r != null && !r.isRecycle && r.kind != RecipeStep.Kind.CHISEL
                            && !RecipeSelection.isTrivialStorageUnpackOrNuggetRecipe(r)) {
                        anyOk = true;
                        break;
                    }
                }
                if (anyOk) break;
            }
            if (!anyOk) return false;
        }
        return true;
    }

    /** 现货不能覆盖整单时，不能假设还可以拿要生产的锭去压出更多存储块。 */
    private boolean hasIndependentPackingSource(RecipeStep step, Set<ItemKey> ancestors) {
        for (IngredientSpec input : step.inputs) {
            if (input.nonConsumed || input.isProgrammedCircuit) continue;
            for (ItemKey source : input.alternatives) {
                if (source == null || RecipeSelection.matchesAnyVisiting(source, ancestors)) continue;
                if (hasForwardProducer(source, ancestors)) return true;
            }
        }
        return false;
    }

    private boolean hasForwardProducer(ItemKey item, Set<ItemKey> ancestors) {
        List<RecipeStep> producers = recipesFor(item);
        if (producers == null) return false;
        for (RecipeStep producer : producers) {
            if (producer.kind == RecipeStep.Kind.CHISEL) continue;
            if (!RecipeSelection.hasImmediateCycleInput(producer, ancestors)
                    && ProductionPlanner.matchesTargetOrToolFamily(producer.primaryOutput, item)) return true;
        }
        return false;
    }

    /** 检查配料规格的任一替代项是否匹配给定数量映射中数值大于 0 的物品键。 */
    private static boolean matchesAnyUsedKey(IngredientSpec sp, Map<ItemKey, Integer> usedMap) {
        if (sp == null || usedMap == null || usedMap.isEmpty()) return false;
        for (ItemKey alt : sp.alternatives) {
            for (Map.Entry<ItemKey, Integer> e : usedMap.entrySet()) {
                if (e.getValue() != null && e.getValue() > 0 && e.getKey().matches(alt)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 检查配料规格的任一替代项是否匹配给定物品键集合中的任意元素。 */
    private static boolean matchesAnyKeyInSet(IngredientSpec sp, Set<ItemKey> keySet) {
        if (sp == null || keySet == null || keySet.isEmpty()) return false;
        for (ItemKey alt : sp.alternatives) {
            for (ItemKey k : keySet) {
                if (k != null && k.matches(alt)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 按玩家固定的配方或机器筛选候选。精确匹配时还要保留玩家选定的具体输入。 */
    private static List<RecipeStep> applyStrictPinFilter(List<RecipeStep> candidates, String pinned) {
        if (candidates == null || candidates.isEmpty() || pinned == null || pinned.isEmpty()) {
            return candidates;
        }
        List<RecipeStep> exactMatches = new ArrayList<>();
        List<RecipeStep> machineMatches = new ArrayList<>();
        for (RecipeStep step : candidates) {
            if (PinnedRecipeSpec.matchesExactRecipe(step, pinned)) {
                exactMatches.add(PinnedRecipeSpec.narrowStepToPinnedInputs(step, pinned));
            } else if (PinnedRecipeSpec.matchesMachine(step, pinned)) {
                machineMatches.add(step);
            }
        }
        if (!exactMatches.isEmpty()) {
            return exactMatches;
        }
        if (PinnedRecipeSpec.hasExplicitRecipeConstraint(pinned)) {
            return Collections.emptyList();
        }
        return machineMatches;
    }

    /** 检查配方消耗输入中是否包含去皮原木/去皮木材（在零库存不可达诊断时将其排在常规原木配方之后）。 */
    private static boolean hasStrippedWoodInput(RecipeStep step) {
        if (step == null || step.inputs.isEmpty()) return false;
        for (IngredientSpec sp : step.inputs) {
            if (sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
            ItemKey first = sp.alternatives.get(0);
            if (first != null && first.registryId != null
                    && first.registryId.toLowerCase(Locale.ROOT).contains("stripped")) {
                return true;
            }
        }
        return false;
    }

    private static boolean allocateTool(IngredientSpec spec, Map<ItemKey, Integer> pool, List<ItemKey> occupied) {
        for (var alt : spec.alternatives) {
            for (var entry : pool.entrySet()) {
                if (entry.getKey().matches(alt) && entry.getValue() > Collections.frequency(occupied, entry.getKey())) {
                    occupied.add(entry.getKey());
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 为诊断树多替代项配料槽挑选最具代表性的下钻目标子类型：
     * 综合考量显式钉选、可达性、可用机器、诊断库存就绪度以及同配方兄弟槽位/初始库存的具体子材质亲和度。
     */
    private ItemKey selectDiagnosticAlternative(IngredientSpec spec, int needed, Set<ItemKey> visiting,
                                                Map<ItemKey, Integer> diagStock,
                                                Set<ItemKey> siblingUsedKeys,
                                                boolean forTool, ShortageRoutes routes) {
        if (spec == null || spec.alternatives.isEmpty()) return null;
        if (spec.alternatives.size() == 1) return spec.alternatives.get(0);
        Map<ItemKey, Integer> scores = new LinkedHashMap<>();
        Set<ItemKey> craftable = new HashSet<>();
        Set<ItemKey> hasRecipe = new HashSet<>();
        boolean hasPinnedChoice = false;
        for (ItemKey alt : spec.alternatives) {
            if (alt == null || RecipeSelection.matchesAnyVisiting(alt, visiting)) continue;
            boolean pinned = hasDirectPin(alt);
            if (pinned && !hasPinnedChoice) {
                scores.clear();
                hasPinnedChoice = true;
            }
            if (hasPinnedChoice && !pinned) continue;
            int score = 0;
            if (reachability != null && reachability.isReachable(alt)) {
                score += 10000 - Math.min(500, reachability.getDepth(alt) * 10);
            }
            List<RecipeStep> recs = recipesFor(alt);
            if (recs != null && !recs.isEmpty()) {
                score += 500;
                boolean hasAvailableStation = false;
                int maxReadiness = 0;
                // 记录该替代子类型在所有可用正向配方中的最高同材质亲和得分
                int maxAffinity = 0;
                for (RecipeStep r : recs) {
                    if (!ProductionPlanner.matchesTargetOrToolFamily(r.primaryOutput, alt)) continue;
                    int estB = orderBatches(r, needed);
                    if (RecipeSelection.hasImmediateCycleInput(r, visiting)) continue;
                    hasRecipe.add(alt);
                    if (findBestStationFor(r) != null
                            || r.kind == RecipeStep.Kind.CRAFTING_2X2
                            || r.kind == RecipeStep.Kind.CHISEL) {
                        hasAvailableStation = true;
                    }
                    int sr = scoreDiagnosticStockReadiness(r, estB, diagStock);
                    if (sr > maxReadiness) maxReadiness = sr;

                    // 同材质亲和加分：若候选子配方的专有输入与同级槽位已选材质或现有库存同源（如已用樱花木板则选樱花木栅栏），大幅提高优先级
                    int aff = 0;
                    for (IngredientSpec sp : r.inputs) {
                        if (sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                        if (sp.alternatives.size() <= 6) {
                            if (matchesAnyKeyInSet(sp, siblingUsedKeys)) {
                                aff += 3500;
                            } else if (matchesAnyUsedKey(sp, diagStock) || matchesAnyUsedKey(sp, initialStock)) {
                                aff += 2200;
                            }
                        }
                    }
                    if (aff > maxAffinity) maxAffinity = aff;
                }
                if (hasAvailableStation) {
                    score += 2000;
                    craftable.add(alt);
                }
                score += maxReadiness * 6 + maxAffinity;
            }
            String reg = alt.registryId != null ? alt.registryId.toLowerCase(Locale.ROOT) : "";
            if (forTool && reg.contains("metatool")) score += 400;
            else if (reg.startsWith("gregtech:") || reg.startsWith("minecraft:")) score += 150;
            scores.put(alt, score);
        }
        if (scores.isEmpty()) return null;
        if (scores.keySet().stream().anyMatch(key -> !CircuitIngredient.generic(key))) {
            scores.keySet().removeIf(CircuitIngredient::generic);
            craftable.removeIf(CircuitIngredient::generic);
            hasRecipe.removeIf(CircuitIngredient::generic);
        }
        // 缺卷板机仍要显示真正的制板路线。无配方的同材质板只使用现货或玩家指定的选择。
        if (!hasPinnedChoice && !hasRecipe.isEmpty() && hasRecipe.size() < scores.size()) {
            Set<String> plates = new HashSet<>();
            for (ItemKey key : hasRecipe)
                for (String tag : key.oreTags) if (IngredientSpec.specificPlate(tag)) plates.add(tag);
            if (!plates.isEmpty()) scores.keySet().removeIf(key -> !hasRecipe.contains(key)
                    && !java.util.Collections.disjoint(key.oreTags, plates)
                    && countAvailableInMap(diagStock, key, visiting) == 0);
        }
        // 同一矿辞下有本机能加工的零件时，不能把无生产配方的跨模组别名当成更便宜的原料。
        if (!hasPinnedChoice && !craftable.isEmpty()) {
            scores.keySet().removeIf(key -> !craftable.contains(key)
                    && !RawMaterials.canGather(key) && (!ProductionPlanner.isCanonicalBaseMaterial(key)
                        || (materialReachability != null && !materialReachability.isReachable(key)))
                    && countAvailableInMap(diagStock, key, visiting) == 0);
        }
        List<ItemKey> ordered = new ArrayList<>(scores.keySet());
        ordered.sort(Comparator.comparingDouble((ItemKey item) -> costs == null ? 0 : costs.minCost(item))
                .thenComparingInt(RecipeSearch::refinementCost)
                .thenComparingInt(key -> materialReachability == null ? 0 : materialDepth(key))
                .thenComparing(Comparator.comparingInt((ItemKey key) -> scores.get(key)).reversed())
                .thenComparing((ItemKey key) -> RawMaterials.requiresHostRock(key)));
        return ordered.get(routes.choose(ordered.size()));
    }

    /**
     * 蒸馏室缺裂化油时，再看一步就能区分家里有轻燃油还是石脑油。
     * 只比较同等可用、均未打通的单流体路线，不递归规划，也不改变库存和收藏。
     */
    private void preferStockedFluidFeed(List<CandidateOption> options, int limit,
                                        Comparator<CandidateOption> availability, Set<ItemKey> ancestors,
                                        Map<ItemKey, Integer> pool) {
        CandidateOption first = options.get(0);
        int end = 1;
        while (end < limit && availability.compare(first, options.get(end)) == 0) end++;
        if (end < 2) return;

        Map<ItemKey, List<CandidateOption>> byFluid = new LinkedHashMap<>();
        for (int i = 0; i < end; i++) {
            CandidateOption option = options.get(i);
            if (StageMetrics.countDistinctFluidInputs(option.recipe) != 1) continue;
            for (IngredientSpec input : option.recipe.inputs) {
                if (input.nonConsumed || input.isProgrammedCircuit || input.alternatives.size() != 1) continue;
                ItemKey fluid = input.alternatives.get(0);
                if (fluid.isFluid()) byFluid.computeIfAbsent(fluid, k -> new ArrayList<>()).add(option);
            }
        }
        if (byFluid.size() < 2) return;

        for (Map.Entry<ItemKey, List<CandidateOption>> entry : byFluid.entrySet()) {
            ItemKey fluid = entry.getKey();
            if (remainingDiagnosticMillis() <= 0) return;
            int readiness = 0;
            int checked = 0;
            Set<ItemKey> blocked = new HashSet<>(ancestors);
            blocked.add(fluid);
            List<RecipeStep> sources = recipesFor(fluid);
            if (sources == null || sources.isEmpty()) continue;
            for (RecipeStep source : applyStrictPinFilter(sources, lookupPinned(fluid))) {
                if (++checked > DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_SUBRECIPES_CHECKED) break;
                long elapsed = diagnosticClock.elapsedMillis();
                if (DiagnosticBudgetPolicy.isDiagnosticCycleBudgetExceeded(++diagCycleOps, diagNodes, elapsed)) return;
                if (source == null || source.isRecycle || !fluid.equals(source.primaryOutput)
                        || RecipeSelection.hasImmediateCycleInput(source, blocked)) continue;
                int score = scoreDiagnosticStockReadiness(source, 1, pool);
                if (score <= 0) continue;
                // 缺机器时也能给出有用的提示，例如有水但缺流体加热器。
                if (findBestStationFor(source) == null) score /= 2;
                readiness = Math.max(readiness, score);
            }
            for (CandidateOption option : entry.getValue()) option.feedReadiness = readiness;
        }
        // 稳定排序保留原有的任务提示和成本顺序。直接原料优先于上游原料。
        options.subList(0, end).sort(Comparator.comparingInt((CandidateOption o) -> -o.stockReadiness)
                .thenComparingInt(o -> -o.feedReadiness));
    }

    private int scoreDiagnosticStockReadiness(RecipeStep recipe, int batches, Map<ItemKey, Integer> diagStock) {
        int safeBatches = Math.max(1, batches);
        int totalSpecs = 0;
        int scoreSum = 0;
        int missingTools = 0;
        List<ItemKey> occupied = new ArrayList<>();
        for (IngredientSpec spec : recipe.inputs) {
            if (spec.isProgrammedCircuit) continue;
            totalSpecs++;
            if (spec.nonConsumed) {
                if (allocateTool(spec, diagStock, occupied)) {
                    scoreSum += 140;
                } else {
                    missingTools++;
                }
            } else {
                int reqTotal = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, (long) spec.count * safeBatches));
                int have = countAvailableSpecInMap(diagStock, spec, Collections.emptySet(), reqTotal);
                if (have >= reqTotal) scoreSum += 220;
                else if (have > 0) scoreSum += 60 + (int) (100L * Math.min(have, reqTotal) / reqTotal);
            }
        }
        if (recipe.kind == RecipeStep.Kind.PASSIVE_LINE) return 400;
        if (totalSpecs == 0) return 0;
        return (scoreSum / totalSpecs) - missingTools * 35;
    }

    private ItemKey findExistingAlternative(IngredientSpec spec) {
        return findExistingAlternative(spec, 0, List.of());
    }

    private ItemKey observedTool(IngredientSpec spec, List<ItemKey> occupied) {
        for (var e : stock.entrySet()) {
            if (e.getValue() > Collections.frequency(occupied, e.getKey()) && e.getKey().remainingCraftUses > 0 && spec.accepts(e.getKey())) return e.getKey();
        }
        return null;
    }

    private ItemKey findExistingAlternative(IngredientSpec spec, int uses, List<ItemKey> occupied) {
        for (ItemKey alt : spec.alternatives) {
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if (e.getValue() > Collections.frequency(occupied, e.getKey()) && e.getKey().matches(alt)
                        && (uses == 0 || remainingToolUses.getOrDefault(e.getKey(), Integer.MAX_VALUE) >= uses)) {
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
    private ProducedAlt tryProduceToolOrCatalyst(IngredientSpec spec, int depth, Set<ItemKey> visiting, boolean crafting) {
        var alternatives = crafting ? GtCraftTools.replacements(spec, visiting, this::hasDirectPin) : spec.alternatives;
        List<ItemKey> ordered = new ArrayList<>(new LinkedHashSet<>(alternatives));
        if (reachability != null) {
            ordered.removeIf(alt -> !reachability.isReachable(alt));
        }
        ordered.sort(Comparator
                .comparingInt((ItemKey k) -> hasDirectPin(k) ? 0 : 1)
                .thenComparingInt(k -> k.registryId.contains("metatool") ? 0 : 1)
                .thenComparingInt(k -> reachability != null ? reachability.getDepth(k) : 0));
        int position = choices == null ? -1 : choices.position(ordered.size());
        int first = choices == null ? 0 : choices.first(position);
        for (int i = first; i < ordered.size(); i++) {
            if (i >= MAX_CRAFT_ALTS_PER_INGREDIENT) { candidateLimitReached = true; break; }
            ItemKey alt = ordered.get(i);
            Snapshot snap = new Snapshot(this);
            if (choices != null) choices.remember(position, i, ordered.size());
            RecipeTreeNode node = produce(alt, 1, depth, visiting, false, crafting);
            if (node != null) {
                return new ProducedAlt(node.item, node);
            }
            snap.restore(this);
            if (searchNodes > MAX_SEARCH_NODES) break;
        }
        return null;
    }

    /**
     * 当外部 {@link ReachabilityMap} 未携带全局预计算的固有正向波次表时（例如自定义单元测试配方源），
     * 从根目标出发有界收集局部可用配方子图，并通过有界松弛迭代构建局部固有正向合成波次表。
     */
    private void ensureLocalIntrinsicWaves(ItemKey rootTarget) {
        if (localIntrinsicInitialized || rootTarget == null) return;
        localIntrinsicInitialized = true;
        if (costs != null && costs.bestRecipe(rootTarget) != null) return;
        if (reachability != null && reachability.hasIntrinsicDepth()) {
            return;
        }
        List<RecipeStep> collectedSteps = new ArrayList<>();
        Map<String, ItemKey> seenItems = new LinkedHashMap<>();
        ArrayDeque<ItemKey> q = new ArrayDeque<>();
        Set<String> expandedTargets = new HashSet<>();
        seenItems.put(rootTarget.canonicalKey(), rootTarget);
        q.add(rootTarget);

        while (!q.isEmpty() && expandedTargets.size() < 512 && collectedSteps.size() < 2048) {
            checkCancelled();
            ItemKey cur = q.poll();
            if (cur == null || !expandedTargets.add(cur.canonicalKey())) continue;
            List<RecipeStep> recs = recipesFor(cur);
            if (recs == null || recs.isEmpty()) continue;
            for (RecipeStep step : recs) {
                if (findBestStationFor(step) == null
                        && step.kind != RecipeStep.Kind.CRAFTING_2X2
                        && step.kind != RecipeStep.Kind.CHISEL) {
                    continue;
                }
                collectedSteps.add(step);
                if (step.primaryOutput != null) {
                    seenItems.putIfAbsent(step.primaryOutput.canonicalKey(), step.primaryOutput);
                }
                for (IngredientSpec sp : step.inputs) {
                    if (sp == null || sp.isProgrammedCircuit) continue;
                    var alternatives = step.isCraftingRecipe() && sp.nonConsumed
                            ? GtCraftTools.replacements(sp, Set.of(cur), this::hasDirectPin)
                            : sp.alternatives;
                    for (ItemKey alt : alternatives) {
                        if (alt == null) continue;
                        seenItems.putIfAbsent(alt.canonicalKey(), alt);
                        if (!expandedTargets.contains(alt.canonicalKey()) && expandedTargets.size() + q.size() < 512) {
                            q.add(alt);
                        }
                    }
                }
                if (collectedSteps.size() >= 2048) break;
            }
        }
        if (collectedSteps.isEmpty()) return;

        Set<String> hasProducer = new HashSet<>();
        for (RecipeStep st : collectedSteps) {
            if (st.primaryOutput != null) {
                hasProducer.add(st.primaryOutput.canonicalKey());
            }
        }
        Map<String, Integer> exact = new HashMap<>(seenItems.size() * 2);
        Map<String, Integer> wild = new HashMap<>();
        for (Map.Entry<String, ItemKey> e : seenItems.entrySet()) {
            String ck = e.getKey();
            ItemKey ik = e.getValue();
            if (ik == null || ik.meta == ItemKey.WILDCARD_META) continue;
            if (!hasProducer.contains(ck) || RawMaterials.canGather(ik)) {
                exact.put(ck, 0);
                if (!ik.isFluid() && !ik.isSmelteryFluid() && ik.registryId != null) {
                    wild.put(ik.registryId, 0);
                }
            }
        }
        for (int iter = 0; iter < 32; iter++) {
            boolean changed = false;
            checkCancelled();
            for (RecipeStep st : collectedSteps) {
                if (st.primaryOutput == null) continue;
                int maxIn = 0;
                boolean allOk = true;
                for (IngredientSpec sp : st.inputs) {
                    if (sp == null || sp.isProgrammedCircuit) continue;
                    int bestAlt = Integer.MAX_VALUE;
                    for (ItemKey alt : sp.alternatives) {
                        if (alt == null) continue;
                        Integer w = alt.meta == ItemKey.WILDCARD_META
                                ? wild.get(alt.registryId)
                                : exact.get(alt.canonicalKey());
                        if (w != null && w >= 0 && w < bestAlt) {
                            bestAlt = w;
                        }
                    }
                    if (bestAlt == Integer.MAX_VALUE) {
                        allOk = false;
                        break;
                    }
                    if (bestAlt > maxIn) maxIn = bestAlt;
                }
                if (!allOk) continue;
                int outWave = maxIn + 1;
                String outCk = st.primaryOutput.canonicalKey();
                Integer prev = exact.get(outCk);
                if (prev == null || outWave < prev) {
                    exact.put(outCk, outWave);
                    changed = true;
                    if (!st.primaryOutput.isFluid() && !st.primaryOutput.isSmelteryFluid()
                            && st.primaryOutput.registryId != null) {
                        Integer prevW = wild.get(st.primaryOutput.registryId);
                        if (prevW == null || outWave < prevW) {
                            wild.put(st.primaryOutput.registryId, outWave);
                        }
                    }
                }
            }
            if (!changed) break;
        }
        this.localIntrinsicExact = exact;
        this.localIntrinsicWild = wild;
    }

    /** 查询指定物品的固有正向合成波次（优先读取全局 {@link ReachabilityMap}，缺失时回退局部波次缓存；未收录返回 -1）。 */
    private int getIntrinsicWave(ItemKey key) {
        if (key == null) return -1;
        if (reachability != null && reachability.hasIntrinsicDepth()) {
            return reachability.getIntrinsicDepth(key);
        }
        if (localIntrinsicExact.isEmpty()) return -1;
        if (key.meta == ItemKey.WILDCARD_META) {
            Integer w = localIntrinsicWild.get(key.registryId);
            if (w != null) return w;
            Integer ew = localIntrinsicExact.get(key.registryId + "@" + ItemKey.WILDCARD_META);
            return ew != null ? ew : -1;
        }
        Integer d = localIntrinsicExact.get(key.canonicalKey());
        return d != null ? d : -1;
    }

    /**
     * 计算候选配方中所有现成库存尚不足的待合成输入的最大固有波次，并由 {@link ForwardWavePolicy} 给出逆向回磨/拆解惩罚等级。
     */
    private int computeCandidateBackwardWaveRank(RecipeStep step,
                                                 int estBatches,
                                                 int targetIntrinsicWave,
                                                 Set<ItemKey> visiting,
                                                 Map<ItemKey, Integer> stockMap) {
        if (step == null || targetIntrinsicWave <= 0 || step.kind == RecipeStep.Kind.CHISEL) {
            return 0;
        }
        int safeB = Math.max(1, estBatches);
        int maxUnsatisfiedInWave = -1;
        for (IngredientSpec spec : step.inputs) {
            if (spec == null || spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) {
                continue;
            }
            int req = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, (long) spec.count * safeB));
            int have = countAvailableSpecInMap(stockMap, spec, visiting, req);
            if (have >= req) {
                continue;
            }
            int bestAltWave = Integer.MAX_VALUE;
            for (ItemKey alt : spec.alternatives) {
                if (alt == null || RecipeSelection.matchesAnyVisiting(alt, visiting)) continue;
                if (stockMap == stock && reachability != null && !reachability.isReachable(alt)) continue;
                int w = getIntrinsicWave(alt);
                if (w >= 0 && w < bestAltWave) {
                    bestAltWave = w;
                }
            }
            if (bestAltWave != Integer.MAX_VALUE && bestAltWave > maxUnsatisfiedInWave) {
                maxUnsatisfiedInWave = bestAltWave;
            }
        }
        return ForwardWavePolicy.computeBackwardWaveRank(targetIntrinsicWave, maxUnsatisfiedInWave);
    }

    /**
     * 模拟验证未钉选的 GT 元工具候选配方能否完全依靠当前现成库存零件或现成金属成材经至多 3 层纯机械冷加工（如锭->杆->螺栓->螺丝）直接制成。
     */
    private boolean canMachineToolFromStockedMaterial(RecipeStep toolStep,
                                                      int estBatches,
                                                      Set<ItemKey> visiting) {
        if (toolStep == null || toolStep.isRecycle) return false;
        Map<ItemKey, Integer> simStock = new HashMap<>(this.stock);
        int safeB = Math.max(1, estBatches);
        Set<ItemKey> localVisiting = new HashSet<>();
        if (visiting != null) localVisiting.addAll(visiting);
        if (toolStep.primaryOutput != null) localVisiting.add(toolStep.primaryOutput);
        for (IngredientSpec spec : toolStep.inputs) {
            if (spec == null || spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) {
                continue;
            }
            int req = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, (long) spec.count * safeB));
            if (!consumeFromSimStockOrMechanicalShaping(spec, req, 3, localVisiting, simStock)) {
                return false;
            }
        }
        return true;
    }

    /** 在模拟库存副本上尝试直接扣减配料，或递归展开至多 {@code maxShapingDepth} 层单一材质纯机械冷加工工序（失败时无损回滚）。 */
    private boolean consumeFromSimStockOrMechanicalShaping(IngredientSpec spec,
                                                           int needed,
                                                           int maxShapingDepth,
                                                           Set<ItemKey> visiting,
                                                           Map<ItemKey, Integer> simStock) {
        if (needed <= 0) return true;
        int rem = needed;
        for (ItemKey alt : spec.alternatives) {
            if (alt == null || RecipeSelection.matchesAnyVisiting(alt, visiting)) continue;
            if (alt.meta != ItemKey.WILDCARD_META) {
                int have = simStock.getOrDefault(alt, 0);
                if (have > 0) {
                    int take = Math.min(have, rem);
                    if (have == take) simStock.remove(alt);
                    else simStock.put(alt, have - take);
                    rem -= take;
                    if (rem <= 0) return true;
                }
            } else {
                List<ItemKey> matchKeys = null;
                for (Map.Entry<ItemKey, Integer> e : simStock.entrySet()) {
                    if (e.getValue() > 0 && e.getKey().matches(alt) && !RecipeSelection.matchesAnyVisiting(e.getKey(), visiting)) {
                        if (matchKeys == null) matchKeys = new ArrayList<>(2);
                        matchKeys.add(e.getKey());
                    }
                }
                if (matchKeys != null) {
                    for (ItemKey mk : matchKeys) {
                        int have = simStock.getOrDefault(mk, 0);
                        int take = Math.min(have, rem);
                        if (have == take) simStock.remove(mk);
                        else simStock.put(mk, have - take);
                        rem -= take;
                        if (rem <= 0) return true;
                    }
                }
            }
        }
        if (maxShapingDepth <= 0) return false;

        for (ItemKey alt : spec.alternatives) {
            if (alt == null || RecipeSelection.matchesAnyVisiting(alt, visiting)
                    || ToolMaterialSelectionPolicy.isRawOreOrDustKey(alt)) {
                continue;
            }
            if (reachability != null && !reachability.isReachable(alt)) continue;
            List<RecipeStep> subs = recipesFor(alt);
            if (subs == null || subs.isEmpty()) continue;
            for (RecipeStep sub : subs) {
                if (!ToolMaterialSelectionPolicy.isSingleMaterialMechanicalShapingStep(sub)) continue;
                if (!ProductionPlanner.matchesTargetOrToolFamily(sub.primaryOutput, alt)) continue;
                if (reachability != null && reachability.getRecipeDepth(sub) < 0) continue;
                if (sub.kind != RecipeStep.Kind.CRAFTING_2X2 && findBestStationFor(sub) == null) continue;

                int subBatches = batchesFor(sub, rem);
                Map<ItemKey, Integer> backup = new HashMap<>(simStock);
                Set<ItemKey> nextVisiting = new HashSet<>(visiting);
                nextVisiting.add(alt);
                boolean allOk = true;
                for (IngredientSpec subSpec : sub.inputs) {
                    if (subSpec == null || subSpec.isProgrammedCircuit || subSpec.nonConsumed
                            || subSpec.alternatives.isEmpty()) {
                        continue;
                    }
                    int subReq = Math.max(1, subSpec.count * subBatches);
                    if (!consumeFromSimStockOrMechanicalShaping(
                            subSpec, subReq, maxShapingDepth - 1, nextVisiting, simStock)) {
                        allOk = false;
                        break;
                    }
                }
                if (allOk) {
                    int surplus = subBatches * sub.primaryOutputCount - rem;
                    if (surplus > 0 && sub.primaryOutput != null) {
                        simStock.merge(sub.primaryOutput, surplus, Integer::sum);
                    }
                    return true;
                }
                simStock.clear();
                simStock.putAll(backup);
            }
        }
        return false;
    }

    /** 检查指定世界坐标处是否存在当前在线注册的匠魂冶炼炉控制器站点。 */
    private boolean hasActiveSmelteryAt(BlockPos3 pos) {
        if (pos == null) return false;
        for (WorldStation s : stations) {
            if (s != null && s.type == StationType.TIC_SMELTERY && pos.equals(s.pos)) {
                return true;
            }
        }
        return false;
    }

    /** 统计指定物理冶炼炉当前炉缸内已存有的、匹配步骤消耗配料的熔融金属毫桶总数。 */
    private int countStepSmelteryFluidInTank(RecipeStep step, BlockPos3 smelteryPos) {
        if (step == null || smelteryPos == null) return 0;
        Map<ItemKey, Integer> tank = smelteryFluidStocks.get(smelteryPos);
        if (tank == null || tank.isEmpty()) return 0;
        int sum = 0;
        for (IngredientSpec sp : step.inputs) {
            if (sp.isProgrammedCircuit) continue;
            for (ItemKey alt : sp.alternatives) {
                if (alt != null && alt.isSmelteryFluid()) {
                    sum = addStock(sum, Math.max(0, tank.getOrDefault(alt, 0)));
                }
            }
        }
        return sum;
    }

    /**
     * 预判在指定冶炼炉控制器上执行熔化、炉内合金或浇铸补液时，新入炉金属液是否会与炉缸现有残留流体发生非预期的意外合金反应。
     */
    private boolean wouldSmelteryStepReactWithTank(RecipeStep step, BlockPos3 smelteryPos, int estBatches) {
        if (step == null || smelteryPos == null) return false;
        Map<ItemKey, Integer> tank = smelteryFluidStocks.get(smelteryPos);
        if (tank == null || tank.isEmpty()) return false;
        Map<String, Integer> tankFluids = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : tank.entrySet()) {
            if (e.getKey() != null && e.getKey().isSmelteryFluid() && e.getValue() != null && e.getValue() > 0) {
                tankFluids.put(e.getKey().getSmelteryFluidName(), e.getValue());
            }
        }
        if (tankFluids.isEmpty()) return false;
        int safeBatches = Math.max(1, estBatches);
        if (step.kind == RecipeStep.Kind.TIC_SMELTERY_MELT) {
            String outFl = step.primaryOutput != null ? step.primaryOutput.getSmelteryFluidName() : null;
            return TinkersRecipeBridge.reactionWithTank(
                    tankFluids, outFl, (long) safeBatches * step.primaryOutputCount, activeAllowedSmelteryAlloy) != null;
        }
        if (step.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
            String alloyOut = step.primaryOutput != null ? step.primaryOutput.getSmelteryFluidName() : null;
            for (IngredientSpec sp : step.inputs) {
                if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                ItemKey first = sp.alternatives.get(0);
                if (!first.isSmelteryFluid()) continue;
                int req = Math.max(1, sp.count * safeBatches);
                int have = tank.getOrDefault(first, 0);
                if (have < req && TinkersRecipeBridge.reactionWithTank(
                        tankFluids, first.getSmelteryFluidName(), req - have, alloyOut) != null) {
                    return true;
                }
            }
            return false;
        }
        if (step.kind == RecipeStep.Kind.TIC_CASTING_TABLE || step.kind == RecipeStep.Kind.TIC_CASTING_BASIN) {
            for (IngredientSpec sp : step.inputs) {
                if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                ItemKey first = sp.alternatives.get(0);
                if (!first.isSmelteryFluid()) continue;
                int req = Math.max(1, sp.count * safeBatches);
                int have = tank.getOrDefault(first, 0);
                if (have >= req) continue;
                String targetFl = TinkersRecipeBridge.normalizeSmelteryFluidName(
                        first.getSmelteryFluidName());
                if (TinkersRecipeBridge.reactionWithTank(
                        tankFluids, targetFl, req - have, targetFl) != null) {
                    return true;
                }
                for (TinkersRecipeBridge.AlloyReactionRule rule
                        : TinkersRecipeBridge.getActiveOrFallbackAlloyRules()) {
                    if (rule != null && targetFl.equals(rule.outputFluid)) {
                        for (String comp : rule.inputFluids) {
                            ItemKey compKey = ItemKey.smelteryFluid(comp, comp);
                            if (tank.getOrDefault(compKey, 0) <= 0
                                    && TinkersRecipeBridge.reactionWithTank(
                                            tankFluids, comp, Integer.MAX_VALUE, targetFl) != null) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    /** 对会与绑定冶炼炉现有炉缸残液触发非预期合金反应的匠魂候选路线施加 +450 排序惩罚（优先走干净炉缸或非冲突机器）。 */
    private int smelteryReactionPenalty(CandidateOption opt, int neededCount) {
        if (opt == null || opt.recipe == null || opt.station == null || !opt.recipe.isTinkersSmelteryRecipe()) {
            return 0;
        }
        BlockPos3 smPos = (opt.recipe.kind == RecipeStep.Kind.TIC_CASTING_TABLE
                || opt.recipe.kind == RecipeStep.Kind.TIC_CASTING_BASIN)
                ? opt.station.getLinkedSmelteryPos()
                : opt.station.pos;
        int estBatches = (Math.max(1, neededCount) + Math.max(1, opt.recipe.primaryOutputCount) - 1)
                / Math.max(1, opt.recipe.primaryOutputCount);
        return wouldSmelteryStepReactWithTank(opt.recipe, smPos, estBatches) ? 450 : 0;
    }

    /**
     * 2-ply 祖先环路与布尔 Horn-SAT 数量膨胀预过滤：
     * 当库存中已有 {@code >= 1} 个目标物品（例如 {@code 1x 书}）时，布尔 Horn-SAT 会忽略数量约束（{@code 1 < 3}）与自依赖环路，
     * 将依赖该物品的下游产物（如 {@code 书架 = 6 木板 + 3 书}）标记为可达，进而诱导规划器优先选中拆解/提取配方
     * （如 {@code 提取机: 1 书架 -> 3 书}）陷入 {@code 书 -> 书架 -> 书} 死胡同。
     *
     * <p>本检查对每项非祖先现成库存不足（{@code have < req}）的消耗性输入验证：必须存在至少一种非祖先替代项 {@code alt}，
     * 其至少拥有一条无需回退消耗 {@code visiting ∪ {target, alt}}（且在求解模式下具备非空可达上游来源、非零库存死胡同凿子团）的合法生产配方。</p>
     */
    private boolean canSatisfyStepWithoutAncestorCycle(RecipeStep step,
                                                       int estBatches,
                                                       ItemKey currentTarget,
                                                       Set<ItemKey> visiting,
                                                       Map<ItemKey, Integer> stockMap,
                                                       boolean diagnosticMode) {
        if (step == null) return false;
        if (diagnosticMode) {
            this.diagCycleOps++;
            long elapsedMs = diagnosticClock.elapsedMillis();
            if (DiagnosticBudgetPolicy.isDiagnosticCycleBudgetExceeded(this.diagCycleOps, this.diagNodes, elapsedMs)) {
                return true;
            }
        }
        int safeB = Math.max(1, estBatches);
        Set<ItemKey> ancestors = new HashSet<>();
        if (visiting != null) ancestors.addAll(visiting);
        if (currentTarget != null) ancestors.add(currentTarget);

        for (IngredientSpec spec : step.inputs) {
            if (spec == null || spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) {
                continue;
            }
            int req = (int) Math.min(Integer.MAX_VALUE, Math.max(1L, (long) spec.count * safeB));
            int have = countAvailableSpecInMap(stockMap, spec, ancestors, req);
            // 首轮仍按保守上限备料。环路预检只排除不可能启动的路线，不能挡住概率耗材的有限量重试。
            if (!diagnosticMode && spec.consumptionChance < 10000 && step.hasFixedConsumption()
                    && (long) spec.count * safeB <= Integer.MAX_VALUE) {
                req = spec.plannedAmount(safeB, have, true);
            }
            if (have >= req) {
                continue;
            }
            boolean anyAltSynthesizable = false;
            int checkedAlts = 0;
            for (ItemKey alt : spec.alternatives) {
                if (alt == null || RecipeSelection.matchesAnyVisiting(alt, ancestors)) continue;
                if (!diagnosticMode && reachability != null && !reachability.isReachable(alt)) continue;
                if (diagnosticMode) {
                    if (checkedAlts++ >= DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_ALTS_CHECKED) {
                        anyAltSynthesizable = true;
                        break;
                    }
                    this.diagCycleOps++;
                    long elapsedMs = diagnosticClock.elapsedMillis();
                    if (DiagnosticBudgetPolicy.isDiagnosticCycleBudgetExceeded(this.diagCycleOps, this.diagNodes, elapsedMs)) {
                        return true;
                    }
                }
                List<RecipeStep> altRecs = recipesFor(alt);
                if (altRecs == null || altRecs.isEmpty()) {
                    if (diagnosticMode) {
                        // 诊断模式下：非祖先的纯底层基础原料（无合成配方，如皮革/粘土）不是环路，允许正常展开报缺料。
                        anyAltSynthesizable = true;
                        break;
                    }
                    continue;
                }
                String altPin = lookupPinned(alt);
                List<RecipeStep> filtered = applyStrictPinFilter(altRecs, altPin);
                Set<ItemKey> ancestorsWithAlt = new HashSet<>(ancestors);
                ancestorsWithAlt.add(alt);
                int checkedSubs = 0;
                for (RecipeStep sub : filtered) {
                    if (sub == null || !ProductionPlanner.matchesTargetOrToolFamily(sub.primaryOutput, alt)) continue;
                    if (step.kind == RecipeStep.Kind.CHISEL && sub.kind == RecipeStep.Kind.CHISEL) {
                        continue;
                    }
                    if (diagnosticMode && checkedSubs++ >= DiagnosticBudgetPolicy.MAX_DIAGNOSTIC_SUBRECIPES_CHECKED) {
                        break;
                    }
                    if (!diagnosticMode) {
                        if (reachability != null && reachability.getRecipeDepth(sub) < 0) continue;
                        if (findBestStationFor(sub) == null
                                && sub.kind != RecipeStep.Kind.CRAFTING_2X2
                                && sub.kind != RecipeStep.Kind.CHISEL) {
                            continue;
                        }
                    }
                    if (sub.kind == RecipeStep.Kind.CHISEL) {
                        int subSrcStock = countChiselSourceInStock(sub, ancestorsWithAlt, stockMap);
                        boolean subChiselOk = subSrcStock >= requiredChiselSourceCount(sub, 1)
                                || (diagnosticMode
                                        ? hasAnyNonChiselProducerForDiagnostic(sub, alt)
                                        : hasReachableNonChiselProducer(sub, ancestorsWithAlt));
                        if (!subChiselOk) continue;
                    }
                    if (isSubRecipeInputsFreeOfAncestorTrap(sub, ancestorsWithAlt, stockMap, diagnosticMode)) {
                        anyAltSynthesizable = true;
                        break;
                    }
                }
                if (anyAltSynthesizable) break;
            }
            if (!anyAltSynthesizable && (diagnosticMode || !possibleSiblingProduct(step, spec))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 校验二阶子配方 {@code sub} 的所有缺库存消耗输入均存在至少一种不回退依赖祖先集合 {@code ancestorsWithAlt} 的合法可达来源。
     */
    private boolean isSubRecipeInputsFreeOfAncestorTrap(RecipeStep sub,
                                                        Set<ItemKey> ancestorsWithAlt,
                                                        Map<ItemKey, Integer> stockMap,
                                                        boolean diagnosticMode) {
        for (IngredientSpec subSpec : sub.inputs) {
            if (subSpec == null || subSpec.isProgrammedCircuit || subSpec.nonConsumed || subSpec.alternatives.isEmpty()) {
                continue;
            }
            int minBatchReq = Math.max(1, subSpec.count);
            int subHave = countAvailableSpecInMap(stockMap, subSpec, ancestorsWithAlt, minBatchReq);
            if (subHave >= minBatchReq) {
                continue;
            }
            boolean anySubAltOk = false;
            for (ItemKey subAlt : subSpec.alternatives) {
                if (subAlt == null || RecipeSelection.matchesAnyVisiting(subAlt, ancestorsWithAlt)) continue;
                if (diagnosticMode) {
                    anySubAltOk = true;
                    break;
                }
                if (reachability != null && !reachability.isReachable(subAlt)) continue;
                List<RecipeStep> leafProducers = recipesFor(subAlt);
                if (leafProducers != null) {
                    for (RecipeStep lp : leafProducers) {
                        if (lp == null || !ProductionPlanner.matchesTargetOrToolFamily(lp.primaryOutput, subAlt)) continue;
                        if (reachability != null && reachability.getRecipeDepth(lp) < 0) continue;
                        if (findBestStationFor(lp) == null
                                && lp.kind != RecipeStep.Kind.CRAFTING_2X2
                                && lp.kind != RecipeStep.Kind.CHISEL) {
                            continue;
                        }
                        if (!RecipeSelection.hasImmediateCycleInput(lp, ancestorsWithAlt)) {
                            anySubAltOk = true;
                            break;
                        }
                    }
                }
                if (anySubAltOk) break;
            }
            if (!anySubAltOk && (diagnosticMode || !possibleSiblingProduct(sub, subSpec))) {
                return false;
            }
        }
        return true;
    }

    /** 只改变扣料顺序，保留树节点与工作台格子的原有对应关系。精确钉选、补料重放也走同一检查。 */
    private int[] siblingOrder(RecipeStep step, List<IngredientSpec> inputs, int batches, Set<ItemKey> visiting) {
        if (inputs.size() <= 1 || !siblingProducts.containsKey(step)
                && !(recipeSource instanceof PlanDiagnostics.Replay) && lookupPinned(step.primaryOutput) == null) return null;
        boolean[] later = new boolean[inputs.size()];
        int deferred = 0;
        for (int i = 0; i < inputs.size(); i++) {
            IngredientSpec input = inputs.get(i);
            if (input.nonConsumed || input.isProgrammedCircuit) continue;
            int need = (int) Math.min(Integer.MAX_VALUE, (long) input.count * batches);
            if (countMatchingAny(input, need, visiting) >= need || !possibleSiblingProduct(step, input)) continue;
            later[i] = true;
            deferred++;
        }
        if (deferred == 0) return null;
        int[] order = new int[inputs.size()];
        int early = 0, late = order.length - deferred;
        for (int i = 0; i < order.length; i++) order[later[i] ? late++ : early++] = i;
        return order;
    }

    private boolean canUseNewOutputs(RecipeStep step, Set<ItemKey> visiting) {
        for (IngredientSpec input : step.inputs) {
            if (reachability.getIngredientDepth(input) >= 0 || countMatchingAny(input, 1, visiting) > 0) continue;
            if (!possibleSiblingProduct(step, input)) return false;
        }
        return true;
    }

    // 此处只决定是否值得继续搜，实际可用量必须来自已成功执行的上游配方。
    private boolean possibleSiblingProduct(RecipeStep step, IngredientSpec missing) {
        if (step.inputs.size() <= 1 || missing.nonConsumed) return false;
        if (siblingProducts.getOrDefault(step, Set.of()).contains(missing)) return true;
        for (IngredientSpec sibling : step.inputs) {
            if (sibling == missing || sibling.isProgrammedCircuit) continue;
            int inspected = 0;
            for (ItemKey alt : sibling.alternatives) {
                if (++inspected > MAX_CRAFT_ALTS_PER_INGREDIENT) break;
                if (alt == null || reachability != null && !reachability.isReachable(alt)) continue;
                for (RecipeStep candidate : applyStrictPinFilter(recipesFor(alt), lookupPinned(alt))) {
                    if (candidate.outputChance < 10000
                            || !ProductionPlanner.matchesTargetOrToolFamily(candidate.primaryOutput, alt)) continue;
                    for (var extra : candidate.extraOutputs) {
                        if (extra.count <= 0 || !missing.accepts(extra.item)) continue;
                        siblingProducts.computeIfAbsent(step, ignored -> new HashSet<>()).add(missing);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 统计给定库存表中匹配配料规格 {@code spec}、不在排除祖先集合 {@code excluded} 中且扣除受保护工具保留额后的总可用数量。
     */
    private int countAvailableSpecInMap(Map<ItemKey, Integer> stockMap, IngredientSpec spec, Set<ItemKey> excluded, int needed) {
        if (stockMap == null || stockMap.isEmpty() || spec == null || spec.alternatives.isEmpty()) return 0;
        if (spec.alternatives.size() > 1 && spec.alternatives.get(0).isFluid()) {
            int best = 0;
            for (ItemKey fluid : spec.alternatives) {
                best = Math.max(best, countAvailableInMap(stockMap, fluid, excluded));
                if (best >= needed) return needed;
            }
            return best;
        }
        Map<ItemKey, Integer> mirrorMap = (stockMap == this.stock) ? this.mirroredContainers : this.diagMirroredContainers;
        // O(1) 快速路径：当替代项全部为精确具体 meta（不含 WILDCARD_META，也不含裸 meta=0 无 '#' 的匠魂工具通配）
        // 时，直接通过 HashMap.get(alt) 查找而无需在每步环路检测中线性扫描整张 200+ 格仓储库存表。
        boolean canDirectLookup = !spec.acceptsCircuitStock() && stockMap.size() > 8 && spec.alternatives.size() <= stockMap.size();
        if (canDirectLookup) {
            for (ItemKey alt : spec.alternatives) {
                if (alt == null) continue;
                if (alt.meta == ItemKey.WILDCARD_META
                        || (alt.meta == 0 && alt.registryId.indexOf('#') < 0 && alt.registryId.startsWith("TConstruct:"))) {
                    canDirectLookup = false;
                    break;
                }
            }
        }
        if (canDirectLookup) {
            int total = 0;
            Set<ItemKey> counted = spec.alternatives.size() > 1 ? new HashSet<>(spec.alternatives.size()) : null;
            for (ItemKey alt : spec.alternatives) {
                if (alt == null || (counted != null && !counted.add(alt))) continue;
                Integer raw = stockMap.get(alt);
                int v = raw != null ? raw : 0;
                if (v <= 0 || RecipeSelection.matchesAnyVisiting(alt, excluded)) continue;
                if (alt.isFluid() && excluded != null && !excluded.isEmpty() && mirrorMap != null && !mirrorMap.isEmpty()) {
                    v = Math.max(0, v - FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                            alt.getFluidName(), mirrorMap, excluded));
                    if (v <= 0) continue;
                }
                int avail = v - reservedCount(alt);
                if (avail >= needed - total) return needed;
                if (avail > 0) total += avail;
            }
            return total;
        }
        int total = 0;
        for (Map.Entry<ItemKey, Integer> e : stockMap.entrySet()) {
            ItemKey ek = e.getKey();
            int v = e.getValue() != null ? e.getValue() : 0;
            if (v <= 0 || !spec.accepts(ek) || RecipeSelection.matchesAnyVisiting(ek, excluded)) continue;
            if (ek.isFluid() && excluded != null && !excluded.isEmpty() && mirrorMap != null && !mirrorMap.isEmpty()) {
                v = Math.max(0, v - FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                        ek.getFluidName(), mirrorMap, excluded));
                if (v <= 0) continue;
            }
            int avail = v - reservedCount(ek);
            if (avail >= needed - total) return needed;
            if (avail > 0) total += avail;
        }
        return total;
    }

    private WorldStation findBestStationFor(RecipeStep step) {
        return stationChoices(step).get(0).station();
    }

    private List<StationChoice> stationChoices(RecipeStep step) {
        // 普通机器只依赖本轮扫描。匠魂炉的余液和控制器锁会在搜索分支中变化。
        return step.isTinkersSmelteryRecipe() ? selectStations(step)
                : staticStationChoices.computeIfAbsent(step, this::selectStations);
    }

    // 站点能力可以缓存，每个分支是否还有一只足够的单元则要按当前库存判断。
    private WorldStation stationFor(StationChoice choice, int batches, Map<ItemKey, Integer> pool, Set<ItemKey> visiting) {
        if (choice.metered() == null || choice.metered() == choice.station()) return choice.station();
        for (var input : choice.recipe().inputs) {
            if (input.nonConsumed) continue;
            long need = (long) input.count * batches;
            if (need > 0 && need <= SolidifierCycle.MAX_CELL_MB
                    && carriedFluid(input, (int) need, pool, visiting, choice.metered()) != null) return choice.metered();
        }
        return choice.station();
    }

    /** 同配方的常驻物料组合各保留一个候选，避免最近的机器缺料就放弃另一台能做的机器。 */
    private List<StationChoice> selectStations(RecipeStep step) {
        if (step.kind == RecipeStep.Kind.CRAFTING_2X2) {
            return List.of(new StationChoice(step, StationSelectionPolicy.selectCrafting2x2Station(stations, origin)));
        }

        StageMetrics.MachineSlots slots = StageMetrics.machineSlots(step);
        // 区分冶炼炉本体工序（熔化/合金）与外接浇铸工序（浇铸台/浇铸盆），供下方 activeSmelteryLock 精确匹配对应坐标
        boolean isSmelteryCore = (step.kind == RecipeStep.Kind.TIC_SMELTERY_MELT
                || step.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY);
        boolean isSmelteryCast = (step.kind == RecipeStep.Kind.TIC_CASTING_TABLE
                || step.kind == RecipeStep.Kind.TIC_CASTING_BASIN);

        WorldStation best = null, metered = null;
        Map<StationInputs, StationChoice> supplied = null;
        for (WorldStation s : stations) {
            // 当下游浇铸台/浇铸盆或合金工序已锁定物理冶炼炉坐标时，严格将熔化/合金路由到该指定冶炼炉。
            if (isSmelteryCore && activeSmelteryLock != null && !activeSmelteryLock.equals(s.pos)) {
                continue;
            }
            if (isSmelteryCast && activeSmelteryLock != null && s.getLinkedSmelteryPos() != null
                    && !activeSmelteryLock.equals(s.getLinkedSmelteryPos())) {
                continue;
            }
            var local = slots.matchStation(s, step);
            if (local == null) continue;
            if (local.physical() == local) {
                if (best == null || isBetterStation(s, best, step)) best = s;
                if (SolidifierCycle.canMeter(s, step) && (metered == null || isBetterStation(s, metered, step))) {
                    metered = s;
                }
            } else {
                if (supplied == null) supplied = new LinkedHashMap<>();
                var key = new StationInputs(local.supplied(), s.setup.filters());
                var previous = supplied.get(key);
                if (previous == null || isBetterStation(s, previous.station(), step))
                    supplied.put(key, new StationChoice(local, s));
            }
        }
        if (supplied == null) return List.of(new StationChoice(step, best, metered));
        var result = new ArrayList<>(supplied.values());
        result.sort(Comparator.comparingInt(choice -> -choice.recipe().supplied().size()));
        if (best != null) result.add(new StationChoice(step, best, metered));
        return result;
    }

    private boolean isBetterStation(WorldStation cand, WorldStation best, RecipeStep step) {
        // 0. 对于工作台站点，仅当距离差 <= 10 格以内时，才允许匠魂工作站优先于更近的原版工作台
        //    避免为了省一点操作而跑远路。
        if (cand.type == StationType.CRAFTING_STATION && best.type == StationType.CRAFTING_STATION) {
            return StationSelectionPolicy.isBetterCrafting3x3Station(cand, best, origin);
        }
        // 0a. 多座匠魂冶炼炉并存时，优先选用当前炉缸残液不会与本步熔化/合金流体发生非预期副反应的冶炼炉
        if (cand.type == StationType.TIC_SMELTERY && best.type == StationType.TIC_SMELTERY) {
            boolean candReacts = wouldSmelteryStepReactWithTank(step, cand.pos, 1);
            boolean bestReacts = wouldSmelteryStepReactWithTank(step, best.pos, 1);
            if (candReacts != bestReacts) {
                return !candReacts;
            }
        }
        // 0b. 对于匠魂浇铸台/浇铸盆，优先选用其关联冶炼炉控制器（linkedSmelteryPos）当前在线且无冲突反应残液的浇铸站点，
        //     并在多个合法浇铸站点间进一步优先选用关联炉缸内已有现成所需熔融流体的站点。
        if ((cand.type == StationType.TIC_CASTING_TABLE || cand.type == StationType.TIC_CASTING_BASIN)
                && cand.type == best.type) {
            boolean candSmelteryOk = cand.getLinkedSmelteryPos() == null || hasActiveSmelteryAt(cand.getLinkedSmelteryPos());
            boolean bestSmelteryOk = best.getLinkedSmelteryPos() == null || hasActiveSmelteryAt(best.getLinkedSmelteryPos());
            if (candSmelteryOk != bestSmelteryOk) {
                return candSmelteryOk;
            }
            boolean candReacts = wouldSmelteryStepReactWithTank(step, cand.getLinkedSmelteryPos(), 1);
            boolean bestReacts = wouldSmelteryStepReactWithTank(step, best.getLinkedSmelteryPos(), 1);
            if (candReacts != bestReacts) {
                return !candReacts;
            }
            int candFluid = countStepSmelteryFluidInTank(step, cand.getLinkedSmelteryPos());
            int bestFluid = countStepSmelteryFluidInTank(step, best.getLinkedSmelteryPos());
            if (candFluid != bestFluid) {
                return candFluid > bestFluid;
            }
        }
        // 1. 始终优先选用更新、更快的机器等级/类别（多方块冶炼炉/蒸汽烤箱 > IV > EV > HV > MV > LV
        //    > 高压钢蒸汽 > 青铜蒸汽 > 原版熔炉），让老旧慢速机器立即退居二线。
        int candRank = cand.getMachineSpeedRank();
        int bestRank = best.getMachineSpeedRank();
        if (candRank != bestRank) {
            return candRank > bestRank;
        }
        // 2. 在速度等级相同时，简单配方优先选单方块而非多方块（减少走向各个仓室的跑路开销）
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
        // 4. 优先选用更高电压等级的机器（超频速度更快）
        if (cand.tier != best.tier) {
            return cand.tier > best.tier;
        }
        if (cand.heatCapacity != best.heatCapacity) {
            return cand.heatCapacity > best.heatCapacity;
        }
        return origin != null && cand.pos.distSq(origin) < best.pos.distSq(origin) - 1e-6D;
    }

    private String lookupPinned(ItemKey target) {
        return ProductionQueue.lookupPinnedValue(replayPins != null ? replayPins : pinnedRecipes, target);
    }

    private boolean hasDirectPin(ItemKey alt) {
        return ProductionQueue.hasDirectPinForAlternative(replayPins != null ? replayPins : pinnedRecipes, alt);
    }

    private static boolean matchesPinned(RecipeStep step, String pinned) {
        return PinnedRecipeSpec.matchesPinned(step, pinned);
    }

    private static ItemKey firstOrPlaceholder(IngredientSpec spec) {
        if (spec.acceptsCircuitStock()) return spec.displayAlternative();
        return spec.alternatives.isEmpty() ? ItemKey.of("unknown:" + spec.label) : spec.alternatives.get(0);
    }

    static final class RawStage {
        final RecipeStep recipe;
        final WorldStation station;
        final int batches;
        final int expectedOutputCount;
        final Map<ItemKey, Integer> consumedInputs;
        final Map<ItemKey, Integer> plannerReservedInputs;
        final List<ItemKey> requiredTools;
        final Set<Integer> explicitDeps;
        boolean keepUnmerged;
        boolean fallback;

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
            this.explicitDeps = explicitDeps == null ? new LinkedHashSet<>() : new LinkedHashSet<>(explicitDeps);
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
}
