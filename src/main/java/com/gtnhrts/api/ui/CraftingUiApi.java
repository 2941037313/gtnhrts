package com.gtnhrts.api.ui;

import com.gtnhrts.ai.AiToolSchema;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.PlanStock;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.QuestRecipeHints;
import com.gtnhrts.production.recipe.QueuePlanCache;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Arrays;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 涵盖物品搜索、库存查询、多阶段合成规划与执行、生产队列管理、
 * 配方固定、工作站发现、机器清理及仓储读写的完整 UI API。
 */
public final class CraftingUiApi {
    private static final CraftingUiApi INSTANCE = new CraftingUiApi();

    public static final class ItemSearchResult {
        public final ItemKey key;
        public final String displayName;
        public final String registryId;
        public final int meta;
        public final boolean craftable;
        public final int stock;
        public final int score;
        public final ItemStack iconStack;

        public ItemSearchResult(ItemKey key, boolean craftable, int stock, int score, ItemStack iconStack) {
            this.key = key;
            this.displayName = key != null ? key.displayName : "";
            this.registryId = key != null ? key.registryId : "";
            this.meta = key != null ? key.meta : 0;
            this.craftable = craftable;
            this.stock = stock;
            this.score = score;
            this.iconStack = iconStack;
        }
    }

    public static final class StockEntry {
        public final ItemKey key;
        public final String displayName;
        public final String registryId;
        public final int meta;
        public final int count;
        public final ItemStack iconStack;

        public StockEntry(ItemKey key, int count, ItemStack iconStack) {
            this.key = key;
            this.displayName = key != null ? key.displayName : "";
            this.registryId = key != null ? key.registryId : "";
            this.meta = key != null ? key.meta : 0;
            this.count = count;
            this.iconStack = iconStack;
        }
    }

    public static final class QueueEntrySnapshot {
        public final String entryId;
        public final int index;
        public final ItemKey target;
        /** 本单实际指定的产物只用于绘制。操作仍按 entryId 定位，规划仍使用 target。 */
        public final ItemKey displayTarget;
        public final Map<ItemKey, Integer> kitTargets;
        public final ItemStack displayIconStack;
        public final String displayName;
        public final int count;
        public final ItemStack iconStack;
        public final ProductionPlan lastPlan;
        public final boolean selected;

        public QueueEntrySnapshot(int index, ItemKey target, int count, ItemStack iconStack,
                                  ProductionPlan lastPlan, boolean selected) {
            this(null, index, target, count, iconStack, lastPlan, selected, target, Map.of());
        }

        private QueueEntrySnapshot(String entryId, int index, ItemKey target, int count, ItemStack iconStack,
                                   ProductionPlan lastPlan, boolean selected, ItemKey displayTarget,
                                   Map<ItemKey, Integer> kitTargets) {
            this.kitTargets = kitTargets;
            this.entryId = entryId;
            this.index = index;
            this.target = target;
            this.displayTarget = displayTarget;
            this.displayIconStack = displayTarget == target ? iconStack : safeStack(displayTarget);
            this.displayName = displayTarget != null ? displayTarget.displayName : "";
            this.count = count;
            this.iconStack = iconStack;
            this.lastPlan = lastPlan;
            this.selected = selected;
        }
    }

    public static final class ActiveJobSnapshot {
        public final boolean active;
        public final ProductionJob.State state;
        public final String targetName;
        public final int targetCount;
        public final String currentStepText;
        public final int completedStages;
        public final int totalStages;
        public final int runningMachineCount;
        public final boolean pauseNewDispatches;
        public final boolean userPaused;
        public final boolean furnaceSuspended;
        public final boolean furnaceReadyForResume;
        public final String failureReason;
        public final ProductionPlan plan;

        public ActiveJobSnapshot(boolean active,
                                 ProductionJob.State state,
                                 String targetName,
                                 int targetCount,
                                 String currentStepText,
                                 int completedStages,
                                 int totalStages,
                                 int runningMachineCount,
                                 boolean pauseNewDispatches,
                                 String failureReason,
                                 ProductionPlan plan) {
            this(active, state, targetName, targetCount, currentStepText, completedStages,
                    totalStages, runningMachineCount, pauseNewDispatches, false, false, false,
                    failureReason, plan);
        }

        public ActiveJobSnapshot(boolean active,
                                 ProductionJob.State state,
                                 String targetName,
                                 int targetCount,
                                 String currentStepText,
                                 int completedStages,
                                 int totalStages,
                                 int runningMachineCount,
                                 boolean pauseNewDispatches,
                                 boolean userPaused,
                                 boolean furnaceSuspended,
                                 boolean furnaceReadyForResume,
                                 String failureReason,
                                 ProductionPlan plan) {
            this.active = active;
            this.state = state;
            this.targetName = targetName != null ? targetName : "";
            this.targetCount = targetCount;
            this.currentStepText = currentStepText != null ? currentStepText : "";
            this.completedStages = completedStages;
            this.totalStages = totalStages;
            this.runningMachineCount = runningMachineCount;
            this.pauseNewDispatches = pauseNewDispatches;
            this.userPaused = userPaused;
            this.furnaceSuspended = furnaceSuspended;
            this.furnaceReadyForResume = furnaceReadyForResume;
            this.failureReason = failureReason != null ? failureReason : "";
            this.plan = plan;
        }

        public boolean isPausedOrSuspended() {
            return active && (userPaused || furnaceSuspended);
        }

        public static ActiveJobSnapshot idle() {
            return new ActiveJobSnapshot(false, null, "", 0, "", 0, 0, 0, false, false, false, false, "", null);
        }
    }

    public static final class StationSnapshot {
        public final WorldStation station;
        public final BlockPos3 pos;
        public final StationType type;
        public final String displayName;
        public final String machineId;
        public final int tier;
        public final double distanceBlocks;
        public final boolean passiveBlacklisted;
        public final boolean storageWhitelisted;
        public final boolean storageBlacklisted;
        public final boolean storageReadable;
        public final boolean storageCached;

        public StationSnapshot(WorldStation station,
                               double distanceBlocks,
                               boolean passiveBlacklisted,
                               boolean storageWhitelisted,
                               boolean storageBlacklisted,
                               boolean storageReadable,
                               boolean storageCached) {
            this.station = station;
            this.pos = station.pos;
            this.type = station.type;
            this.displayName = station.displayName;
            this.machineId = station.machineId;
            this.tier = station.tier;
            this.distanceBlocks = distanceBlocks;
            this.passiveBlacklisted = passiveBlacklisted;
            this.storageWhitelisted = storageWhitelisted;
            this.storageBlacklisted = storageBlacklisted;
            this.storageReadable = storageReadable;
            this.storageCached = storageCached;
        }
    }

    private CraftingUiApi() {}

    public static CraftingUiApi get() {
        return INSTANCE;
    }

    // =========================================================================
    // 1. 中英文模糊物品搜索与库存查询
    // =========================================================================

    private static final class SearchCandidate {
        final ItemKey key;
        final boolean craftable;
        final int stock;
        final int score;
        final int nameLen;

        SearchCandidate(ItemKey key, boolean craftable, int stock, int score) {
            this.key = key;
            this.craftable = craftable;
            this.stock = stock;
            this.score = score;
            this.nameLen = key.displayName != null ? key.displayName.length() : 0;
        }
    }

    public List<ItemSearchResult> searchItems(String query, int limit) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || query == null || query.trim().isEmpty()) {
            return Collections.emptyList();
        }
        int cap = Math.max(1, Math.min(100, limit));
        InventoryQuery search = InventoryQuery.parse(query);
        if (search.empty()) return Collections.emptyList();
        Map<ItemKey, Integer> stock = StationRegistry.get().previewStock(mc.thePlayer);
        Map<String, Integer> stockByCanon = new LinkedHashMap<>(Math.max(16, stock.size() * 2));
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                stockByCanon.merge(e.getKey().canonicalKey(), e.getValue(), Integer::sum);
            }
        }
        Set<String> seen = new HashSet<>();
        List<SearchCandidate> candidates = new ArrayList<>(64);

        // 非阻塞：若后台预热仍在构建 50,000+ 配方的搜索目录，
        // 则先立即返回现有库存中的匹配项，待后台预热完成后让 UI 无缝刷新。
        for (InGameRecipeSource.SearchEntry entry : InGameRecipeSource.get().getSearchEntriesNonBlocking()) {
            if (entry == null || entry.key == null || !search.acceptsMod(entry.key) || !seen.add(entry.canonicalKey)) continue;
            int stk = stockByCanon.getOrDefault(entry.canonicalKey, 0);
            int sc = search.score(entry.normDisplay, entry.normReg, entry.normRegMeta, true, stk);
            if (sc > 0) {
                candidates.add(new SearchCandidate(entry.key, true, stk, sc));
            }
        }
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            ItemKey k = e.getKey();
            if (k == null || !search.acceptsMod(k) || !seen.add(k.canonicalKey())) continue;
            int stk = e.getValue() != null ? e.getValue() : 0;
            String nd = AiToolSchema.normalizeSearchText(k.displayName);
            String nr = AiToolSchema.normalizeSearchText(k.registryId);
            int sc = search.score(nd, nr, nr + "@" + k.meta, false, stk);
            if (sc > 0) {
                candidates.add(new SearchCandidate(k, false, stk, sc));
            }
        }
        candidates.sort(Comparator.comparingInt((SearchCandidate r) -> r.score).reversed()
                .thenComparingInt(r -> r.nameLen));
        int count = Math.min(cap, candidates.size());
        List<ItemSearchResult> results = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            SearchCandidate c = candidates.get(i);
            results.add(new ItemSearchResult(c.key, c.craftable, c.stock, c.score, safeStack(c.key)));
        }
        return Collections.unmodifiableList(results);
    }

    public ItemKey resolveExactItem(String registryId, int meta) {
        if (registryId == null || registryId.trim().isEmpty()) return null;
        String id = registryId.trim();
        if (id.startsWith("fluid:")) {
            return ItemKey.of(id, 0, id.substring("fluid:".length()));
        }
        Item item = GameData.getItemRegistry().getObject(id);
        if (item == null) return null;
        ItemStack st = new ItemStack(item, 1, Math.max(0, meta));
        ItemKey k = ItemKeyAdapter.fromRecipeOrNeiStack(st);
        return k != null ? k : ItemKey.of(id, meta, st.getDisplayName());
    }

    public List<StockEntry> queryStock(String filterQuery, int limit) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return Collections.emptyList();
        int cap = Math.max(1, Math.min(200, limit));
        String q = filterQuery != null ? filterQuery.trim() : "";
        Map<ItemKey, Integer> stock = StationRegistry.get().previewStock(mc.thePlayer);
        List<Map.Entry<ItemKey, Integer>> rows = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            if (!q.isEmpty()) {
                int sc = AiToolSchema.scoreItemSearchMatch(q, e.getKey().displayName,
                        e.getKey().registryId, e.getKey().meta, false, e.getValue());
                if (sc <= 0) continue;
            }
            rows.add(e);
        }
        rows.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        List<StockEntry> out = new ArrayList<>(Math.min(cap, rows.size()));
        for (int i = 0; i < Math.min(cap, rows.size()); i++) {
            Map.Entry<ItemKey, Integer> e = rows.get(i);
            out.add(new StockEntry(e.getKey(), e.getValue(), safeStack(e.getKey())));
        }
        return Collections.unmodifiableList(out);
    }

    public Map<ItemKey, Integer> getAvailableStockMap() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return Collections.emptyMap();
        return Collections.unmodifiableMap(StationRegistry.get().previewStock(mc.thePlayer));
    }

    // =========================================================================
    // 2. 合成规划与直接执行
    // =========================================================================

    public static final class RecipeChoices {
        public final List<ProductionPlan.PlannedStage> ready = new CopyOnWriteArrayList<>();
        public volatile boolean cancelled;
        public volatile boolean finished;
        public volatile boolean failed;
    }

    // 只在客户端线程访问；后台只向对应结果追加已验算的选项。
    private final Map<List<?>, RecipeChoices> choiceCache = new LinkedHashMap<>(16, 0.75f, true);
    private long recipeChoiceSerial;

    public void clearRecipeChoiceCache() {
        for (RecipeChoices old : choiceCache.values()) old.cancelled = true;
        choiceCache.clear();
        if (activeTreeWork != null) activeTreeWork.cancelled = true;
        treeCache.clear();
        QueuePlanCache.clear();
        activeTreeWork = null;
        pendingBatch = snapshotBatch = null;
        lastPreview = null;
        queueViewObserved = false;
        lastObservationNanos = nextCheckNanos = 0L;
        forcedScan = false;
        waitingForScan = false;
        previewState = QueuePreviewState.IDLE;
        previewSerial++;
    }

    static List<?> choiceCacheKey(int generation, long recipes, long lines, BlockPos3 feet, ItemKey item, int required,
                                  ItemKey target, int count, ItemKey fluidCell, Map<ItemKey, Integer> stock,
                                  Map<String, String> pins, List<WorldStation> stations) {
        List<List<?>> machines = new ArrayList<>(stations.size());
        for (WorldStation station : stations) machines.add(station.planningProperties());
        return Arrays.asList(generation, recipes, lines, feet, item, required, target, count, fluidCell, QueuePlanCache.stockKey(stock), pins, machines,
                QuestRecipeHints.current(), ProductionQueue.get().disabledRecipes());
    }

    /** 点击时取与预览相同的权限、工作范围和设备状态快照，不在绘图时重扫或试算整单。 */
    public ProductionPlanner.StationChoices treeRecipeChoices(ItemKey item) {
        Minecraft mc = Minecraft.getMinecraft();
        List<WorldStation> stations = mc.thePlayer == null || mc.theWorld == null ? List.of()
                : StationRegistry.get().previewStations(mc.theWorld, InputOverrideHandler.getPlayerFeet(mc.thePlayer));
        return ProductionPlanner.treeRecipeChoices(item, InGameRecipeSource.get(), stations);
    }

    public void refreshChoiceStations() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer != null && !StationRegistry.get().hasRecentStationScan(InputOverrideHandler.getPlayerFeet(mc.thePlayer))) {
            ClientWarmupManager.get().requestStationScan(mc);
        }
    }


    public RecipeChoices previewRecipeChoices(ProductionQueue.QueueEntry entry, RecipeTreeNode node, boolean cachedOnly) {
        ProductionPlan displayed = previewTree(entry);
        if (displayed == null && entry != null) displayed = entry.getLastPlan();
        return previewRecipeChoices(entry, displayed, node, cachedOnly);
    }

    public RecipeChoices previewRecipeChoices(ProductionQueue.QueueEntry entry, ProductionPlan displayed,
                                              RecipeTreeNode node, boolean cachedOnly) {
        RecipeChoices choices = new RecipeChoices();
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || entry == null || displayed == null || node == null || node.item == null
                || !entry.target.equals(displayed.target)
                || (entry.getLastPlan() != displayed && entry.getCount() != displayed.targetCount)) {
            choices.failed = choices.finished = true;
            return choices;
        }
        ProductionQueue queue = ProductionQueue.get();
        StationRegistry registry = StationRegistry.get();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        List<WorldStation> stations = new ArrayList<>(registry.previewStations(mc.theWorld, feet));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>(registry.previewStock(mc.thePlayer));
        // 右键时屏幕上的树可能是只读预览，前序订单必须按同一批次预留，不能重复使用材料。
        if (snapshotBatch != null && snapshotBatch.snapshotFor(entry) == displayed) {
            QueuePreviewBatch.reserveEarlier(queue, entry, stock, snapshotBatch::snapshotFor);
        } else if (pendingBatch != null && pendingTreeDiagnostic(entry) == displayed) {
            QueuePreviewBatch.reserveEarlier(queue, entry, stock, this::pendingTreeDiagnostic);
        } else {
            QueuePreviewBatch.reserveEarlier(queue, entry, stock, ProductionQueue.QueueEntry::getLastPlan);
        }
        boolean root = displayed.rootTree == node;
        ItemKey item = root ? entry.target : node.item;
        // 已经就绪的订单必须连同其它分支一起验算，避免同一份材料用两次。
        // 对缺料树的子节点可以单独选可制作的方案，即使另一条分支还缺材料。
        boolean wholeOrder = root || entry.isKit() || (displayed.success && node.recipe != null);
        ItemKey target = wholeOrder ? entry.target : item;
        int count = wholeOrder ? entry.getCount() : Math.max(1, node.requiredCount - (node.missing ? node.fromStockCount : 0));
        Map<String, String> pins = new LinkedHashMap<>(queue.getEffectivePinnedRecipes(entry));
        ItemKey fluidCell = ItemKeyAdapter.getUniversalFluidCellKey();
        int generation = ClientWarmupManager.currentSessionGeneration();
        List<?> key = choiceCacheKey(generation, InGameRecipeSource.get().getIndexRevision(),
                StorageAccessConfig.get().getRevision(), feet, item, node.requiredCount,
                target, count, fluidCell, stock, pins, stations);
        RecipeChoices cached = choiceCache.get(key);
        if (cached != null && !cached.failed && !cached.cancelled) return cached;
        if (cachedOnly) return null;
        choiceCache.put(key, choices);
        if (choiceCache.size() > 12) {
            List<?> oldest = choiceCache.keySet().iterator().next();
            choiceCache.remove(oldest).cancelled = true;
        }
        boolean submitted = ClientWarmupManager.runWorldAsync("ui-recipe-choices:" + (++recipeChoiceSerial), () -> {
            try {
                collectFeasibleStages(item, node.requiredCount, target, count, stock, stations,
                        InGameRecipeSource.get(), pins, fluidCell, feet,
                        () -> choices.cancelled || generation != ClientWarmupManager.currentSessionGeneration(),
                        choices.ready::add);
            } catch (java.util.concurrent.CancellationException e) {
                choices.cancelled = true;
            } catch (RuntimeException e) {
                com.gtnhrts.GtnhRtsMod.LOG.error("Recipe choice preview failed for " + item, e);
                choices.failed = true;
            } finally {
                choices.finished = true;
            }
        });
        if (!submitted) choices.failed = choices.finished = true;
        return choices;
    }

    /** 按当前库存、机器和既定样板规则（含强制使用样板）逐条验算当前可合成的候选配方。 */
    public static void collectFeasibleStages(ItemKey item, int nodeRequired, ItemKey target, int count,
                                      Map<ItemKey, Integer> stock, List<WorldStation> stations,
                                      com.gtnhrts.production.recipe.IRecipeSource source,
                                      Map<String, String> pins, ItemKey fluidCell, BlockPos3 feet,
                                      java.util.function.BooleanSupplier cancelled,
                                      java.util.function.Consumer<ProductionPlan.PlannedStage> onReady) {
        if (cancelled.getAsBoolean()) return;
        Set<String> checked = new HashSet<>();
        for (RecipeStep step : ProductionPlanner.recipeChoiceCandidates(item, nodeRequired, stock, stations, source, feet)) {
            if (cancelled.getAsBoolean()) break;
            String pin = PinnedRecipeSpec.encodeIndexedChoice(step);
            if (!checked.add(pin)) continue;
            Map<String, String> selected = new LinkedHashMap<>(pins);
            selected.put(item.canonicalKey(), pin);
            ProductionPlan preview = ProductionPlanner.planWithPreview(target, count, true, stock, stations, source,
                    selected, fluidCell, feet, null, cancelled);
            if (!preview.success) continue;
            for (ProductionPlan.PlannedStage stage : preview.stages) {
                if (PinnedRecipeSpec.matchesExactRecipe(stage.recipe, pin)) {
                    onReady.accept(stage);
                    break;
                }
            }
        }
    }

    /** 终端确认页只读试算，不提前写进生产队列。启动时仍由调度器重新核实。 */
    public java.util.concurrent.CompletableFuture<ProductionPlan> previewTerminalOrder(ItemKey target, int count) {
        return previewTerminalOrder(target, count, null);
    }

    public java.util.concurrent.CompletableFuture<ProductionPlan> previewTerminalOrder(ItemKey target, int count, String pinned) {
        return previewTerminalOrder(new ProductionQueue.QueueEntry(target, null, count, pinned));
    }

    /** Capture every branch of the draft on the client thread before submitting the read-only preview. */
    public java.util.concurrent.CompletableFuture<ProductionPlan> previewTerminalOrder(ProductionQueue.QueueEntry draft) {
        return previewTerminalOrder(draft, draft.getCount());
    }

    /** 变更数量不生成新订单 ID。续单的预览和实际开工要读取同一份分支选择。 */
    public java.util.concurrent.CompletableFuture<ProductionPlan> previewTerminalOrder(ProductionQueue.QueueEntry draft,
                                                                                   int requested) {
        ItemKey target = draft.target;
        int count = draft.isToolUpgrade() ? 1
                : Math.max(1, Math.min(ProductionQueue.QueueEntry.maxAllowedCount(target), requested));
        return previewOrder(target, count, new LinkedHashMap<>(ProductionQueue.get().getEffectivePinnedRecipes(draft)),
                StationRegistry.get().previewStock(Minecraft.getMinecraft().thePlayer));
    }

    private java.util.concurrent.CompletableFuture<ProductionPlan> previewOrder(
            ItemKey target, int count, Map<String, String> pins, Map<ItemKey, Integer> inventory) {
        var future = new java.util.concurrent.CompletableFuture<ProductionPlan>();
        Minecraft mc = Minecraft.getMinecraft();
        StationRegistry registry = StationRegistry.get();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        List<WorldStation> stations = new ArrayList<>(registry.previewStations(mc.theWorld, feet));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>(inventory);
        ItemKey cell = ItemKeyAdapter.getUniversalFluidCellKey();
        int generation = ClientWarmupManager.currentSessionGeneration();
        boolean submitted = ClientWarmupManager.runWorldAsync("terminal-order:" + (++recipeChoiceSerial), () -> {
            if (future.isCancelled()) return;
            try {
                ProductionPlan plan = ProductionPlanner.planWithPreview(target, count, true, stock, stations,
                        InGameRecipeSource.get(), pins, cell, feet, null, future::isCancelled);
                if (generation == ClientWarmupManager.currentSessionGeneration()) future.complete(plan);
                else future.cancel(false);
            } catch (RuntimeException | LinkageError failure) {
                future.completeExceptionally(failure);
            }
        });
        if (!submitted) future.cancel(false);
        return future;
    }

    public java.util.concurrent.CompletableFuture<ProductionPlan> findRecipes(
            ProductionQueue.QueueEntry row, ProductionPlan preview) {
        return previewOrder(row.target, row.getCount(), ProductionQueue.get().recipeSearchPins(row),
                preview.initialStockSnapshot);
    }

    /** 仅供合成树上当前选中的失败订单使用。后台试算不占库存，不写入订单或样板。 */
    public java.util.concurrent.CompletableFuture<Integer> previewSmallerOrder(ProductionQueue.QueueEntry row,
                                                                             ProductionPlan failed) {
        var future = new java.util.concurrent.CompletableFuture<Integer>();
        var mc = Minecraft.getMinecraft();
        if (row == null || failed == null || failed.success || failed.targetCount < 2 || row.isToolUpgrade()
                || failed.targetCount != row.getCount() || !failed.target.equals(row.target)
                || mc == null || mc.theWorld == null || mc.thePlayer == null)
            return java.util.concurrent.CompletableFuture.completedFuture(0);
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        var stations = new ArrayList<>(StationRegistry.get().previewStations(mc.theWorld, feet));
        var pins = new LinkedHashMap<>(ProductionQueue.get().getEffectivePinnedRecipes(row));
        var cell = ItemKeyAdapter.getUniversalFluidCellKey();
        int generation = ClientWarmupManager.currentSessionGeneration();
        java.util.function.BooleanSupplier cancelled = () -> future.isCancelled()
                || generation != ClientWarmupManager.currentSessionGeneration();
        boolean submitted = ClientWarmupManager.runWorldAsync("smaller-order:" + (++recipeChoiceSerial), () -> {
            try {
                int available = ProductionPlanner.smallerOrder(failed.targetCount, quantity ->
                        ProductionPlanner.planWithPreview(failed.target, quantity, true, failed.initialStockSnapshot,
                                stations, InGameRecipeSource.get(), pins, cell, feet, null, cancelled).success, cancelled);
                if (cancelled.getAsBoolean()) future.cancel(false);
                else future.complete(available);
            } catch (RuntimeException | LinkageError error) {
                future.completeExceptionally(error);
            }
        });
        if (!submitted) future.cancel(false);
        return future;
    }

    public ProductionPlan planCraft(ItemKey target, int count) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || target == null) return null;
        int qty = Math.max(1, Math.min(ProductionQueue.QueueEntry.maxAllowedCount(target), count));
        StationRegistry.get().scanAroundPlayer();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        List<WorldStation> stations = StationRegistry.get().getPlanningStations(mc.theWorld, feet);
        return ProductionPlanner.plan(
                target,
                qty,
                true,
                StationRegistry.get().collectAvailableStock(mc.thePlayer),
                stations,
                InGameRecipeSource.get(),
                ProductionQueue.get().getEffectivePinnedRecipes(target, qty),
                ItemKeyAdapter.getUniversalFluidCellKey());
    }

    public UiActionResult startCraft(ItemKey target, int count) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return UiActionResult.notInWorld();
        if (target == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("目标物品不能为空。", "Target item cannot be null."));
        int qty = Math.max(1, Math.min(ProductionQueue.QueueEntry.maxAllowedCount(target), count));
        boolean ok = TaskManager.get().startProduction(target, qty);
        String notice = TaskManager.get().getLastNotice();
        return ok
                ? UiActionResult.ok(notice.isEmpty()
                        ? (RtsI18n.zhEn("已启动合成: ", "Started crafting: ") + target.displayName + " x" + qty)
                        : notice)
                : UiActionResult.fail("CRAFT_FAILED", notice.isEmpty()
                        ? RtsI18n.zhEn("合成启动失败（缺少材料或机器）。", "Failed to start crafting (missing materials or machines).")
                        : notice);
    }

    public UiActionResult startCraftByRegistryId(String registryId, int meta, int count) {
        ItemKey key = resolveExactItem(registryId, meta);
        if (key == null) {
            return UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("未找到注册物品: ", "Registered item not found: ") + registryId + "@" + meta);
        }
        return startCraft(key, count);
    }

    public UiActionResult startCraftByQuery(String query, int count) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return UiActionResult.notInWorld();
        List<ItemSearchResult> hits = searchItems(query, 5);
        if (hits.isEmpty() && !InGameRecipeSource.get().isSearchCatalogReady()) {
            InGameRecipeSource.get().warmIndexAndSearchSync();
            hits = searchItems(query, 5);
        }
        if (hits.isEmpty()) {
            return UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("未找到匹配物品: ", "No matching item found: ") + query);
        }
        return startCraft(hits.get(0).key, count);
    }

    public ActiveJobSnapshot getActiveJob() {
        ProductionJob job = TaskManager.get().getActiveJob();
        if (job == null) return ActiveJobSnapshot.idle();
        ProductionPlan plan = job.getPlan();
        return new ActiveJobSnapshot(
                true,
                job.getState(),
                plan != null && plan.target != null ? plan.orderName() : "",
                plan != null ? plan.targetCount : 0,
                job.getCurrentStepText(),
                job.getCompletedStageCount(),
                plan != null ? plan.stages.size() : 0,
                job.getRunningMachineCount(),
                job.isPauseNewDispatches(),
                job.isUserPaused(),
                job.isFurnaceSuspended(),
                job.isFurnaceReadyForResume(),
                job.getFailureReason(),
                plan);
    }

    public boolean setPauseNewDispatches(boolean pause) {
        ProductionJob job = TaskManager.get().getActiveJob();
        if (job == null) return false;
        job.setPauseNewDispatches(pause);
        return true;
    }

    public boolean isRunningQueue() {
        return TaskManager.get().isRunningQueue();
    }

    // =========================================================================
    // 3. 生产队列与配方固定
    // =========================================================================

    public List<QueueEntrySnapshot> getQueueEntries() {
        ProductionQueue q = ProductionQueue.get();
        int sel = q.getSelectedIndex();
        List<ProductionQueue.QueueEntry> raw = q.getEntries();
        List<QueueEntrySnapshot> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            ProductionQueue.QueueEntry e = raw.get(i);
            out.add(new QueueEntrySnapshot(e.entryId, i, e.target, e.getCount(), e.getIconStack(), e.getLastPlan(),
                    i == sel, e.displayTarget(), e.kitTargets()));
        }
        return Collections.unmodifiableList(out);
    }

    public int getSelectedQueueIndex() {
        return ProductionQueue.get().getSelectedIndex();
    }

    public void setSelectedQueueIndex(int index) {
        ProductionQueue.get().setSelectedIndex(index);
    }

    public int addToQueue(ItemKey key, int delta) {
        return ProductionQueue.get().addOrIncrement(key, safeStack(key), delta);
    }

    public int setOrAddQueueEntry(ItemKey key, int count) {
        return ProductionQueue.get().setOrAdd(key, safeStack(key), count);
    }

    public void adjustQueueCount(int index, int delta) {
        var queue = ProductionQueue.get();
        if (index < 0 || index >= queue.size()) return;
        var entry = queue.getEntries().get(index);
        int previous = entry.getCount();
        queue.adjustCount(index, delta);
        if (previous != entry.getCount()) requestQueuePreview();
    }

    public boolean setQueueEntryCount(String entryId, int count) {
        boolean ok = TaskManager.get().reviseOrderTotal(entryId, count);
        if (ok) requestQueuePreview();
        return ok;
    }

    public boolean moveQueueEntry(String entryId, int delta) {
        ProductionQueue queue = ProductionQueue.get();
        int index = queue.indexOfEntryId(entryId);
        if (index < 0) return false;
        boolean ok = queue.moveEntry(index, index + delta);
        if (ok) requestQueuePreview();
        return ok;
    }

    public boolean moveQueueEntryToEdge(String entryId, boolean first) {
        ProductionQueue queue = ProductionQueue.get();
        int index = queue.indexOfEntryId(entryId);
        if (index < 0) return false;
        return moveQueueEntry(entryId, queue.pendingEdge(index, first) - index);
    }

    public void removeQueueEntry(int index) {
        ProductionQueue queue = ProductionQueue.get();
        if (index >= 0 && index < queue.size()) removeQueueEntry(queue.getEntries().get(index).entryId);
    }

    public void removeQueueEntry(String entryId) {
        TaskManager.get().discardProductionEntry(entryId);
        if (!ProductionQueue.get().isEmpty()) requestQueuePreview();
    }

    public void clearQueue() {
        TaskManager.get().clearProductionQueue();
    }

    public int scanAndReplanQueue() {
        return TaskManager.get().scanAndReplanQueue();
    }

    private volatile long previewSerial;
    private int previewGeneration;
    private boolean waitingForScan;
    private QueuePreviewState previewState = QueuePreviewState.IDLE;

    private static final class TreeWork {
        final java.util.concurrent.CompletableFuture<List<ProductionPlan>> result = new java.util.concurrent.CompletableFuture<>();
        final Map<Integer, ProductionPlan> diagnostics = new java.util.concurrent.ConcurrentHashMap<>();
        volatile boolean cancelled;
        volatile boolean computationFailed;
        volatile long rowStarted = System.nanoTime();
        volatile int completedRows;
        PlanStock demand;
    }

    // 只在客户端线程读写表；后台线程只发布本次求解的结果。
    private final Map<List<?>, TreeWork> treeCache = new LinkedHashMap<>(16, 0.75f, true);
    private TreeWork activeTreeWork;
    private QueuePreviewBatch pendingBatch;
    private QueuePreviewBatch snapshotBatch;
    private long batchStartedNanos;
    private boolean forcedScan;
    private QueuePreviewBatch lastPreview;
    private boolean queueViewObserved;
    private long lastObservationNanos;
    private long nextCheckNanos;

    /** 绘制时只做标记，库存检查和预览调度留到客户端 tick。 */
    public void observeQueuePreview() {
        queueViewObserved = true;
    }

    private static boolean productionBusy() {
        return TaskManager.get().isProductionControlActive() || TaskManager.get().hasPausedOrSuspendedJob();
    }

    private static List<?> previewContext(int generation, BlockPos3 feet, ItemKey cell, List<WorldStation> stations) {
        return QueuePlanCache.context(generation, InGameRecipeSource.get().getIndexRevision(),
                StorageAccessConfig.get().getRevision(), RtsI18n.activeLanguageCode(), feet, cell, stations);
    }

    public ProductionPlan pendingTreeDiagnostic(ProductionQueue.QueueEntry row) {
        if (row == null || waitingForScan || pendingBatch == null || activeTreeWork == null || !isPreviewPending()) return null;
        int index = pendingBatch.rows.indexOf(row);
        if (index < 0 || pendingBatch.counts.get(index) != row.getCount()) return null;
        return activeTreeWork.diagnostics.get(index);
    }

    /** 返回的树只用于浏览。实际生产只接受已验证的队列计划。 */
    public ProductionPlan previewTree(ProductionQueue.QueueEntry row) {
        if (row == null || previewGeneration != ClientWarmupManager.currentSessionGeneration()) return null;
        if (snapshotBatch != null) {
            ProductionPlan tree = snapshotBatch.snapshotFor(row);
            if (tree != null && row.getCount() == tree.targetCount) return tree;
        }
        if (!previewState.showLoading(row.getLastPlan() != null)
                || System.nanoTime() - batchStartedNanos < QueuePreviewState.CHECK_INTERVAL_NANOS) return null;
        return pendingTreeDiagnostic(row);
    }

    public boolean showingPreviousSnapshot() {
        return snapshotBatch != null && previewGeneration == ClientWarmupManager.currentSessionGeneration();
    }

    public boolean isPreviewPending() {
        return previewState != QueuePreviewState.IDLE && previewGeneration == ClientWarmupManager.currentSessionGeneration();
    }

    public boolean showPreviewLoading(ProductionPlan displayed) {
        return isPreviewPending() && previewState.showLoading(displayed != null && displayed.rootTree != null);
    }

    public void requestQueuePreview() {
        requestQueuePreview(false);
    }

    public void requestQueuePreview(boolean rescan) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return;
        previewSerial++;
        previewGeneration = ClientWarmupManager.currentSessionGeneration();
        // 改配方后立刻停止展示旧选择，避免在下一次客户端 tick 前又点到上一条路线。
        if (snapshotBatch != null && !snapshotBatch.sameOrders(ProductionQueue.get())) snapshotBatch = null;
        waitingForScan = true;
        previewState = QueuePreviewState.REQUESTED;
        forcedScan |= rescan;
        if (rescan || !StationRegistry.get().hasRecentStationScan(InputOverrideHandler.getPlayerFeet(mc.thePlayer))) {
            ClientWarmupManager.get().requestStationScan(mc);
        }
    }

    public void tickQueuePreview(Minecraft mc) {
        boolean observed = queueViewObserved;
        queueViewObserved = false;
        boolean automatic = !waitingForScan;
        if (automatic && !observed) return;
        if (!waitingForScan && activeTreeWork != null && pendingBatch != null
                && !activeTreeWork.result.isDone() && !activeTreeWork.cancelled
                && System.nanoTime() - activeTreeWork.rowStarted >= 20_000_000_000L) {
            TreeWork stalled = activeTreeWork;
            if (stalled.result.completeExceptionally(new java.util.concurrent.TimeoutException())) {
                stalled.cancelled = true;
                stalled.computationFailed = true;
            }
            return;
        }
        if (mc.theWorld == null || mc.thePlayer == null) return;
        ProductionQueue queue = ProductionQueue.get();
        if (queue.isEmpty() && queue.getLastDiagnosticEntry() == null) {
            pendingBatch = snapshotBatch = null;
            if (activeTreeWork != null && !activeTreeWork.result.isDone()) activeTreeWork.cancelled = true;
            if (isPreviewPending()) previewSerial++;
            forcedScan = waitingForScan = false;
            previewState = QueuePreviewState.IDLE;
            lastPreview = null;
            return;
        }
        if (pendingBatch != null && (!pendingBatch.sameOrders(queue) || pendingBatch.hasNewerPlan())) {
            pendingBatch = null;
            if (activeTreeWork != null && !activeTreeWork.result.isDone()) activeTreeWork.cancelled = true;
            if (previewState == QueuePreviewState.REQUESTED && !productionBusy()) waitingForScan = true;
            nextCheckNanos = 0;
        }
        if (snapshotBatch != null && (!snapshotBatch.sameOrders(queue) || snapshotBatch.hasNewerPlan())) {
            snapshotBatch = null;
            nextCheckNanos = 0;
        }
        ClientWarmupManager warmup = ClientWarmupManager.get();
        StationRegistry registry = StationRegistry.get();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (automatic) {
            long now = System.nanoTime();
            boolean opened = lastObservationNanos == 0 || now - lastObservationNanos > 1_000_000_000L;
            lastObservationNanos = now;
            if (isPreviewPending() || productionBusy() || (!opened && now - nextCheckNanos < 0)) return;
            // 重新打开界面时刷新附近的工作站，普通检查只读取已有快照。
            if (opened && !warmup.isStationScanPending() && !registry.hasRecentStationScan(feet)) {
                warmup.requestStationScan(mc);
            }
            nextCheckNanos = now + QueuePreviewState.CHECK_INTERVAL_NANOS;
        } else if (!isPreviewPending()) return;
        boolean estimate = ServerUtilitiesClaims.previewArea() != null;
        if (!estimate && (warmup.isStationScanPending() || ServerUtilitiesClaims.checkingStations())) return;
        waitingForScan = false;
        final int generation = ClientWarmupManager.currentSessionGeneration();
        // 迟到的机型同步可能替换同坐标旧箱子，先核对站点再取得本次订单库存。
        List<WorldStation> stations = new ArrayList<>(registry.previewStations(mc.theWorld, feet));
        Map<ItemKey, Integer> stock = registry.previewStock(mc.thePlayer);
        ItemKey cell = ItemKeyAdapter.getUniversalFluidCellKey();
        List<?> context = previewContext(generation, feet, cell, stations);
        if (automatic && lastPreview != null && lastPreview.skipAutomatic(queue, context, stock)) return;
        QueuePreviewBatch batch = new QueuePreviewBatch(queue);
        List<ProductionQueue.QueueEntry> rows = batch.rows;
        ProductionQueue.QueueEntry diagnostic = batch.diagnostic;
        List<Integer> counts = batch.counts;
        List<Map<String, String>> pins = batch.pins;
        List<ProductionPlan> original = batch.original;
        List<ItemKey> targets = batch.targets;
        List<?> key = Arrays.asList(context, targets, counts, pins, QueuePlanCache.stockKey(stock));
        if (automatic) {
            previewSerial++;
            previewGeneration = generation;
            previewState = QueuePreviewState.REFRESHING;
        }
        final long serial = previewSerial;
        // 手动重扫同时绕过树缓存和执行器共用的单笔订单缓存。
        final boolean bypassCache = forcedScan;
        forcedScan = false;
        TreeWork cached = bypassCache ? null : treeCache.get(key);
        if (activeTreeWork != null && activeTreeWork != cached && !activeTreeWork.result.isDone()) {
            activeTreeWork.cancelled = true;
        }
        boolean reuse = cached != null && !cached.cancelled && !cached.computationFailed;
        TreeWork work = reuse ? cached : new TreeWork();
        activeTreeWork = work;
        pendingBatch = batch;
        batchStartedNanos = System.nanoTime();
        if (!reuse) {
            treeCache.put(key, work);
            if (treeCache.size() > 8) treeCache.remove(treeCache.keySet().iterator().next());
            boolean submitted = ClientWarmupManager.runWorldAsync("queue-preview:" + serial, () -> {
                Map<ItemKey, Integer> remaining = new LinkedHashMap<>(stock);
                List<ProductionPlan> plans = new ArrayList<>();
                long start = System.nanoTime();
                try {
                    for (int i = 0; i < rows.size(); i++) {
                        if (work.cancelled || generation != ClientWarmupManager.currentSessionGeneration())
                            throw new java.util.concurrent.CancellationException();
                        work.rowStarted = System.nanoTime();
                        final int rowIndex = i;
                        ItemKey target = targets.get(i);
                        ProductionPlan plan;
                        try {
                            List<?> orderKey = QueuePlanCache.orderKey(context, target, counts.get(i), pins.get(i), remaining);
                            if (bypassCache) QueuePlanCache.forget(orderKey);
                            plan = bypassCache ? null : QueuePlanCache.get(orderKey);
                            if (plan == null) {
                                plan = ProductionPlanner.planWithPreview(target, counts.get(i), true,
                                        remaining, stations, InGameRecipeSource.get(), pins.get(i), cell, feet,
                                        p -> work.diagnostics.put(rowIndex, p),
                                        () -> work.cancelled || generation != ClientWarmupManager.currentSessionGeneration());
                                if (!work.cancelled && generation == ClientWarmupManager.currentSessionGeneration())
                                    QueuePlanCache.remember(orderKey, plan);
                            }
                        } catch (java.util.concurrent.CancellationException e) {
                            throw e;
                        } catch (RuntimeException e) {
                            work.computationFailed = true;
                            com.gtnhrts.GtnhRtsMod.LOG.error("Recipe queue preview failed for " + target, e);
                            String reason = RtsI18n.zhEn("计算中断，请刷新重试。", "Recipe check interrupted. Replan. Error: ")
                                    + e.getClass().getSimpleName();
                            plan = ProductionPlan.fail(target, counts.get(i), Collections.emptyMap(), Collections.emptyList(),
                                    RecipeTreeNode.missingLeaf(target, counts.get(i), 0, false, reason), reason);
                        }
                        // 当前行核实完就允许浏览，无须等待队尾的复杂配方。
                        work.diagnostics.put(i, plan);
                        work.completedRows = i + 1;
                        plans.add(plan);
                        ProductionQueue.reservePlan(remaining, plan);
                    }
                    work.demand = new PlanStock(plans, cell);
                    work.result.complete(plans);
                    com.gtnhrts.GtnhRtsMod.LOG.debug("Queue tree preview {} took {} ms", targets, (System.nanoTime() - start) / 1_000_000L);
                } finally {
                    if (!work.result.isDone()) {
                        work.diagnostics.clear();
                        work.computationFailed = true;
                        work.result.cancel(false);
                    }
                }
            });
            if (!submitted) {
                work.computationFailed = true;
                work.result.cancel(false);
            }
        }
        work.result.whenComplete((completedPlans, error) -> mc.func_152344_a((Runnable) () -> {
            if (serial != previewSerial || generation != ClientWarmupManager.currentSessionGeneration()) return;
            QueuePreviewState completed = previewState;
            previewState = QueuePreviewState.IDLE;
            pendingBatch = null;
            List<ProductionPlan> plans = completedPlans;
            PlanStock demand = work.demand;
            if (error instanceof java.util.concurrent.TimeoutException) {
                // 不将仅供浏览的中间树当成可执行计划，也不对同一份输入无限重试。
                plans = new ArrayList<>();
                String reason = RtsI18n.zhEn("检查配方超时，请刷新或换个配方", "Recipe check timed out. Change route or rescan.");
                for (int i = 0; i < rows.size(); i++) {
                    ItemKey target = targets.get(i);
                    ProductionPlan partial = work.diagnostics.get(i);
                    if (i < work.completedRows && partial != null) {
                        plans.add(partial);
                        continue;
                    }
                    RecipeTreeNode root = partial != null && partial.rootTree != null ? partial.rootTree
                            : RecipeTreeNode.missingLeaf(target, counts.get(i), 0, false, reason);
                    plans.add(ProductionPlan.fail(target, counts.get(i), Collections.emptyMap(), Collections.emptyList(), root, reason));
                }
                demand = new PlanStock(plans, cell);
            }
            work.diagnostics.clear();
            if (plans == null || mc.thePlayer == null || mc.theWorld == null) return;
            boolean busy = productionBusy();
            if (automatic && busy) return;
            BlockPos3 liveFeet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            List<?> liveContext = previewContext(generation, liveFeet, ItemKeyAdapter.getUniversalFluidCellKey(),
                    registry.previewStations(mc.theWorld, liveFeet));
            // 领地未到时即可查看整棵树。估算只供显示，不发布为可执行的队列计划。
            QueuePreviewBatch.Result result = estimate || ServerUtilitiesClaims.checkingStations()
                    ? batch.finish(queue, plans, false)
                    : batch.finish(queue, plans, context, liveContext, stock, registry.previewStock(mc.thePlayer), demand);
            if (result == QueuePreviewBatch.Result.SUPERSEDED) return;
            if (result == QueuePreviewBatch.Result.ORDER_CHANGED) {
                snapshotBatch = null;
                if (completed.retryImmediately(busy, !queue.isEmpty() || queue.getLastDiagnosticEntry() != null)) {
                    previewSerial++;
                    waitingForScan = true;
                    previewState = QueuePreviewState.REQUESTED;
                }
                return;
            }
            lastPreview = batch;
            // 生产中的基地可能每 tick 都有库存变化。保留这次计算的只读树，等下一次定时检查再核实。
            if (result == QueuePreviewBatch.Result.SNAPSHOT) {
                nextCheckNanos = System.nanoTime() + QueuePreviewState.refreshDelay(snapshotBatch != null);
                snapshotBatch = batch;
                return;
            }
            snapshotBatch = null;
            for (int i = 0; i < rows.size(); i++) {
                // 修改队尾也会触发整队预览，当前任务继续使用派工时确认的计划。
                if (TaskManager.get().isExecutingEntry(rows.get(i))) continue;
                ProductionPlan plan = plans.get(i);
                rows.get(i).setLastPlan(plan);
                // 仅记录已显示的新失败或手动重扫，避免每次库存刷新都刷屏。
                ProductionPlan previous = original.get(i);
                if (!plan.success && (bypassCache || previous == null || previous.success)) {
                    com.gtnhrts.GtnhRtsMod.LOG.info("[RecipeTree] {} x{} | {} | {} | {}",
                            plan.target.canonicalKey(), plan.targetCount, firstBlockedBranch(plan.rootTree),
                            plan.summary, plan.routeDiagnosticNote);
                }
            }
            if (diagnostic != null && diagnostic.getLastPlan().success) queue.restoreDiagnosticEntry(diagnostic);
        }));
    }

    /** 只写一条缺料分支，不输出玩家坐标或整份库存。 */
    private static String firstBlockedBranch(RecipeTreeNode node) {
        StringBuilder path = new StringBuilder();
        while (node != null && node.item != null && node.missing) {
            if (path.length() > 0) path.append(" -> ");
            path.append(node.item.canonicalKey()).append('(').append(node.fromStockCount)
                    .append('/').append(node.requiredCount).append(')');
            if (node.recipe != null) {
                path.append('@').append(node.recipe.machineId);
                if (node.recipe.requiredCircuit >= 0) path.append('#').append(node.recipe.requiredCircuit);
            }
            RecipeTreeNode next = null;
            for (RecipeTreeNode child : node.children) {
                if (child != null && child.missing) {
                    next = child;
                    break;
                }
            }
            node = next;
        }
        return path.toString();
    }

    public UiActionResult startQueueAll() {
        boolean ok = TaskManager.get().startQueueProduction();
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已开始按顺序合成", "Started production queue."))
                : UiActionResult.fail("QUEUE_START_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult startQueueEntry(int index) {
        boolean busy = TaskManager.get().willQueueEntryWait();
        boolean ok = TaskManager.get().startQueueEntry(index);
        return ok
                ? UiActionResult.ok(busy ? RtsI18n.zhEn("已排到下一项", "Will craft next")
                        : RtsI18n.zhEn("已开始合成", "Crafting started"))
                : UiActionResult.fail("QUEUE_ENTRY_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult enqueueOrStart(ItemKey target, net.minecraft.item.ItemStack iconStack, int count, String pinnedMachineId) {
        return orderResult(TaskManager.get().enqueueOrStart(target, iconStack, count, pinnedMachineId));
    }

    public UiActionResult enqueueDraftOrStart(ProductionQueue.QueueEntry draft) {
        return orderResult(TaskManager.get().enqueueDraftOrStart(draft));
    }

    public boolean enqueueOnly(ProductionQueue.QueueEntry draft, boolean manualTree) {
        return enqueueOnly(draft, manualTree, false);
    }

    /** 插入独立订单，不唤醒暂停的队列。 */
    public boolean enqueueOnly(ProductionQueue.QueueEntry draft, boolean manualTree, boolean pinToTop) {
        var queue = ProductionQueue.get();
        if (queue.enqueueDraft(draft, manualTree, pinToTop) < 0) return false;
        queue.clearLastDiagnosticPlan();
        queue.flushQueue();
        requestQueuePreview();
        return true;
    }

    private UiActionResult orderResult(boolean ok) {
        if (!ok) return UiActionResult.fail("QUEUE_ENQUEUE_FAILED", TaskManager.get().getLastNotice());
        requestQueuePreview();
        return UiActionResult.ok(TaskManager.get().getLastNotice());
    }

    public void pinRecipe(ItemKey item, String machineOrRecipeId) {
        ProductionQueue.get().pinRecipe(item, machineOrRecipeId);
    }

    public void forgetSuccessfulRoute(ItemKey target) {
        ProductionQueue queue = ProductionQueue.get();
        queue.forgetSuccessfulRoute(target);
        if (queue.size() > 0 || queue.getLastDiagnosticEntry() != null) {
            requestQueuePreview();
        }
    }

    public void clearPinnedRecipes() {
        ProductionQueue.get().clearPinnedRecipes();
    }

    public boolean unpinRecipe(String canonicalItemKey) {
        boolean removed = ProductionQueue.get().unpinRecipe(canonicalItemKey);
        if (removed) {
            requestQueuePreview();
        }
        return removed;
    }

    public Map<String, String> getPinnedRecipes() {
        return ProductionQueue.get().getPinnedRecipes();
    }

    // =========================================================================
    // 4. 工作站管理、机器清理与仓储操作
    // =========================================================================

    public int scanStationsAroundPlayer() {
        return StationRegistry.get().scanAroundPlayer();
    }

    public List<StationSnapshot> getStationsSortedByDistance() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return Collections.emptyList();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        StorageAccessConfig sac = StorageAccessConfig.get();
        PassiveBlacklistStore pbs = PassiveBlacklistStore.get();
        StationRegistry reg = StationRegistry.get();
        List<WorldStation> raw = reg.getAllDiscoveredSortedByDistance(feet);
        List<StationSnapshot> out = new ArrayList<>(raw.size());
        for (WorldStation ws : raw) {
            if (ws.naturalWater) continue;
            double dist = WorldStation.AE2_WIRELESS_POS.equals(ws.pos)
                    ? 0.0 : Math.sqrt(feet.distSq(ws.pos));
            boolean isStorage = ws.type == StationType.STORAGE;
            out.add(new StationSnapshot(
                    ws,
                    dist,
                    pbs.isStationBlacklisted(ws),
                    isStorage && sac.isInStorageWhitelist(ws.pos),
                    isStorage && sac.isInStorageBlacklist(ws.pos),
                    isStorage && sac.isStorageReadable(ws.pos, feet),
                    isStorage && reg.hasCachedStorage(ws.pos)));
        }
        return Collections.unmodifiableList(out);
    }

    public List<StationSnapshot> getStationsByType(StationType type) {
        if (type == null) return getStationsSortedByDistance();
        List<StationSnapshot> all = getStationsSortedByDistance();
        List<StationSnapshot> out = new ArrayList<>();
        for (StationSnapshot s : all) {
            if (s.type == type) out.add(s);
        }
        return Collections.unmodifiableList(out);
    }

    public UiActionResult walkToStation(BlockPos3 pos) {
        if (pos == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("坐标不能为空。", "Coordinates cannot be null."));
        WorldStation st = StationRegistry.get().getStationAt(pos);
        if (st == null) {
            return UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("坐标 " + pos + " 处未注册站点。", "No station registered at " + pos + "."));
        }
        TaskManager.get().walkToStation(st);
        return UiActionResult.ok(RtsI18n.zhEn("正在前往 ", "Pathing to: ") + st.displayName);
    }

    public UiActionResult cleanupMachine(BlockPos3 pos) {
        if (pos == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("坐标不能为空。", "Coordinates cannot be null."));
        WorldStation st = StationRegistry.get().getStationAt(pos);
        if (st == null) {
            StationRegistry.get().scanAroundPlayer();
            st = StationRegistry.get().getStationAt(pos);
        }
        if (st == null) {
            return UiActionResult.fail("NOT_FOUND", RtsI18n.zhEn("坐标 " + pos + " 处未发现可清理机器。", "No cleanable machine found at " + pos + "."));
        }
        boolean ok = TaskManager.get().cleanupStation(st);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("正在清理 ", "Started cleaning machine: ") + st.displayName)
                : UiActionResult.fail("CLEANUP_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult fetchFromStorage(ItemKey target, int count) {
        if (target == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("目标物品不能为空。", "Target item cannot be null."));
        boolean ok = TaskManager.get().startFetchFromStorage(target, count);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("正在取出 ", "Started fetching: ") + com.gtnhrts.production.execution.TaskReport.amount(target, count))
                : UiActionResult.fail("FETCH_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult putItemIntoContainer(BlockPos3 pos, ItemKey target, int count) {
        if (pos == null || target == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("坐标与物品不能为空。", "Coordinates and item cannot be null."));
        int qty = Math.max(1, Math.min(2304, count));
        boolean ok = TaskManager.get().startPutItemIntoContainer(pos, target, qty);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("正在存入 ", "Started putting into container: ") + target.displayName + " x" + qty)
                : UiActionResult.fail("PUT_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult depositSurplusToChest(int targetFreeSlots) {
        int slots = Math.max(4, Math.min(34, targetFreeSlots));
        boolean ok = TaskManager.get().startDepositSurplusToChest(slots);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("正在整理背包，准备腾出 " + slots + " 格",
                        "Started depositing surplus inventory (target free slots: " + slots + ")."))
                : UiActionResult.fail("DEPOSIT_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult startStorageIndex(BlockPos3 pos) {
        TaskManager tasks = TaskManager.get();
        return tasks.checkStorage(pos) == TaskManager.StockCheck.UNAVAILABLE
                ? UiActionResult.fail("INDEX_FAILED", tasks.getLastNotice())
                : UiActionResult.ok(tasks.getLastNotice());
    }

    public UiActionResult startStorageIndex(boolean forceRefreshWireless) {
        TaskManager tasks = TaskManager.get();
        return switch (tasks.checkStorage(forceRefreshWireless)) {
            case STARTED -> UiActionResult.ok(RtsI18n.zhEn("正在逐个开箱检查库存", "Checking stock in each nearby container"));
            case SYNCED -> UiActionResult.ok(tasks.getLastNotice());
            case UNAVAILABLE -> UiActionResult.fail("INDEX_FAILED", tasks.getLastNotice());
        };
    }

    public UiActionResult clearStorageCache(boolean deleteDiskFile) {
        StationRegistry.get().clearStorageCache(deleteDiskFile);
        return UiActionResult.ok(deleteDiskFile
                ? RtsI18n.zhEn("已清空内存与磁盘存储缓存。", "Cleared in-memory and disk storage cache.")
                : RtsI18n.zhEn("已清空内存存储缓存。", "Cleared in-memory storage cache."));
    }

    public int getCachedStorageCount() {
        return StationRegistry.get().getCachedStorageCount();
    }

    public boolean hasLinkedAe2WirelessTerminal() {
        Minecraft mc = Minecraft.getMinecraft();
        return mc != null && mc.thePlayer != null && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer);
    }

    private static ItemStack safeStack(ItemKey k) {
        try {
            return k != null ? ItemKeyAdapter.toStack(k) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
