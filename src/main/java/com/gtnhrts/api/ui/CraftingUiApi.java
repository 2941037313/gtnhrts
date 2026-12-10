package com.gtnhrts.api.ui;

import com.gtnhrts.ai.AiToolSchema;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.execution.ProductionJob;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.recipe.InGameRecipeSource;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.recipe.ProductionQueue;
import com.gtnhrts.recipe.PinnedRecipeSpec;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.recipe.RecipeTreeNode;
import com.gtnhrts.core.ClientWarmupManager;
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
        public final String displayName;
        public final int count;
        public final ItemStack iconStack;
        public final ProductionPlan lastPlan;
        public final boolean selected;

        public QueueEntrySnapshot(int index, ItemKey target, int count, ItemStack iconStack,
                                  ProductionPlan lastPlan, boolean selected) {
            this(null, index, target, count, iconStack, lastPlan, selected);
        }

        private QueueEntrySnapshot(String entryId, int index, ItemKey target, int count, ItemStack iconStack,
                                   ProductionPlan lastPlan, boolean selected) {
            this.entryId = entryId;
            this.index = index;
            this.target = target;
            this.displayName = target != null ? target.displayName : "";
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
        String normQ = AiToolSchema.normalizeSearchText(query);
        if (normQ.isEmpty()) {
            return Collections.emptyList();
        }
        String[] tokens = normQ.indexOf(' ') >= 0 ? normQ.split("\\s+") : null;
        Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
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
            if (entry == null || entry.key == null || !seen.add(entry.canonicalKey)) continue;
            int stk = stockByCanon.getOrDefault(entry.canonicalKey, 0);
            int sc = AiToolSchema.scorePreNormalizedItemSearchMatch(
                    normQ, tokens, entry.normDisplay, entry.normReg, entry.normRegMeta, true, stk);
            if (sc > 0) {
                candidates.add(new SearchCandidate(entry.key, true, stk, sc));
            }
        }
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            ItemKey k = e.getKey();
            if (k == null || !seen.add(k.canonicalKey())) continue;
            int stk = e.getValue() != null ? e.getValue() : 0;
            String nd = AiToolSchema.normalizeSearchText(k.displayName);
            String nr = AiToolSchema.normalizeSearchText(k.registryId);
            int sc = AiToolSchema.scorePreNormalizedItemSearchMatch(
                    normQ, tokens, nd, nr, nr + "@" + k.meta, false, stk);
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
        ItemKey k = ItemKeyAdapter.fromStack(st);
        return k != null ? k : ItemKey.of(id, meta, st.getDisplayName());
    }

    public List<StockEntry> queryStock(String filterQuery, int limit) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null) return Collections.emptyList();
        int cap = Math.max(1, Math.min(200, limit));
        String q = filterQuery != null ? filterQuery.trim() : "";
        Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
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
        return Collections.unmodifiableMap(StationRegistry.get().collectAvailableStock(mc.thePlayer));
    }

    // =========================================================================
    // 2. 合成规划与直接执行
    // =========================================================================

    public static final class RecipeChoices {
        public final java.util.Queue<ProductionPlan.PlannedStage> ready = new java.util.concurrent.ConcurrentLinkedQueue<>();
        public volatile boolean cancelled;
        public volatile boolean finished;
        public volatile boolean failed;
    }

    private long recipeChoiceSerial;

    public RecipeChoices previewRecipeChoices(ProductionQueue.QueueEntry entry, RecipeTreeNode node) {
        RecipeChoices choices = new RecipeChoices();
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || entry == null || entry.getLastPlan() == null || node.item == null) {
            choices.failed = choices.finished = true;
            return choices;
        }
        ProductionQueue queue = ProductionQueue.get();
        StationRegistry registry = StationRegistry.get();
        registry.scanAroundPlayer();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        List<WorldStation> stations = new ArrayList<>(registry.getStationsSortedByDistance(feet));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>(registry.collectAvailableStock(mc.thePlayer));
        for (ProductionQueue.QueueEntry earlier : queue.getEntries()) {
            if (earlier == entry) break;
            ProductionPlan plan = earlier.getLastPlan();
            if (plan != null && plan.success) ProductionQueue.deductBaseResources(stock, plan.baseResourcesUsed);
        }
        boolean root = entry.getLastPlan().rootTree == node;
        ItemKey item = root ? entry.target : node.item;
        // 已经就绪的订单必须连同其它分支一起验算，避免同一份材料用两次。
        // 对缺料树的子节点可以单独选可制作的方案，即使另一条分支还缺材料。
        boolean wholeOrder = root || (entry.getLastPlan().success && node.recipe != null);
        ItemKey target = wholeOrder ? entry.target : item;
        int count = wholeOrder ? entry.getCount() : Math.max(1, node.requiredCount - (node.missing ? node.fromStockCount : 0));
        Map<String, String> pins = new LinkedHashMap<>(queue.getEffectivePinnedRecipes(entry));
        ItemKey fluidCell = ItemKeyAdapter.getUniversalFluidCellKey();
        int generation = ClientWarmupManager.currentSessionGeneration();
        boolean submitted = ClientWarmupManager.runWorldAsync("ui-recipe-choices:" + (++recipeChoiceSerial), () -> {
            try {
                InGameRecipeSource source = InGameRecipeSource.get();
                Set<String> checked = new HashSet<>();
                if (choices.cancelled) return;
                for (RecipeStep step : ProductionPlanner.recipeChoiceCandidates(
                        item, node.requiredCount, stock, stations, source, feet)) {
                    if (choices.cancelled || generation != ClientWarmupManager.currentSessionGeneration()) break;
                    String pin = PinnedRecipeSpec.encodeIndexedChoice(step);
                    if (!checked.add(pin)) continue;
                    pins.put(item.canonicalKey(), pin);
                    ProductionPlan preview = ProductionPlanner.plan(target, count, true, stock, stations, source,
                            pins, fluidCell, feet);
                    if (!preview.success) continue;
                    for (ProductionPlan.PlannedStage stage : preview.stages) {
                        if (PinnedRecipeSpec.matchesExactRecipe(stage.recipe, pin)) {
                            choices.ready.add(stage);
                            break;
                        }
                    }
                }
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

    public ProductionPlan planCraft(ItemKey target, int count) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || target == null) return null;
        int qty = Math.max(1, Math.min(ProductionQueue.QueueEntry.maxAllowedCount(target), count));
        StationRegistry.get().scanAroundPlayer();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        return ProductionPlanner.plan(
                target,
                qty,
                true,
                StationRegistry.get().collectAvailableStock(mc.thePlayer),
                StationRegistry.get().getStationsSortedByDistance(feet),
                InGameRecipeSource.get(),
                ProductionQueue.get().getPinnedRecipes(),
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
                plan != null && plan.target != null ? plan.target.displayName : "",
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
            out.add(new QueueEntrySnapshot(e.entryId, i, e.target, e.getCount(), e.getIconStack(), e.getLastPlan(), i == sel));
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
        ProductionQueue.get().adjustCount(index, delta);
    }

    public void removeQueueEntry(int index) {
        ProductionQueue queue = ProductionQueue.get();
        if (index >= 0 && index < queue.size()) removeQueueEntry(queue.getEntries().get(index).entryId);
    }

    public void removeQueueEntry(String entryId) {
        TaskManager.get().discardProductionEntry(entryId);
    }

    public void clearQueue() {
        TaskManager.get().clearProductionQueue();
    }

    public int scanAndReplanQueue() {
        return TaskManager.get().scanAndReplanQueue();
    }

    public UiActionResult startQueueAll() {
        boolean ok = TaskManager.get().startQueueProduction();
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已启动生产队列。", "Started production queue."))
                : UiActionResult.fail("QUEUE_START_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult startQueueEntry(int index) {
        boolean ok = TaskManager.get().startQueueEntry(index);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已启动/加入队列项 #", "Started/enqueued queue entry #") + index)
                : UiActionResult.fail("QUEUE_ENTRY_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult enqueueOrStart(ItemKey target, net.minecraft.item.ItemStack iconStack, int count, String pinnedMachineId) {
        boolean wasBusy = TaskManager.get().isAutoControlActive() || TaskManager.get().hasPausedOrSuspendedJob();
        boolean ok = TaskManager.get().enqueueOrStart(target, iconStack, count, pinnedMachineId);
        if (!ok) {
            return UiActionResult.fail("QUEUE_ENQUEUE_FAILED", TaskManager.get().getLastNotice());
        }
        return UiActionResult.ok(wasBusy
                ? RtsI18n.zhEn("已追加至排队队列，当前任务完成后自动继续。", "Appended to production queue; will continue automatically after current job.")
                : TaskManager.get().getLastNotice());
    }

    public void pinRecipe(ItemKey item, String machineOrRecipeId) {
        ProductionQueue.get().pinRecipe(item, machineOrRecipeId);
    }

    public void clearPinnedRecipes() {
        ProductionQueue.get().clearPinnedRecipes();
    }

    public boolean unpinRecipe(String canonicalItemKey) {
        boolean removed = ProductionQueue.get().unpinRecipe(canonicalItemKey);
        if (removed) {
            scanAndReplanQueue();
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
        return UiActionResult.ok(RtsI18n.zhEn("正在寻路前往: ", "Pathing to: ") + st.displayName);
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
                ? UiActionResult.ok(RtsI18n.zhEn("已启动清理机器: ", "Started cleaning machine: ") + st.displayName)
                : UiActionResult.fail("CLEANUP_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult fetchFromStorage(ItemKey target, int count) {
        if (target == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("目标物品不能为空。", "Target item cannot be null."));
        int qty = Math.max(1, Math.min(2304, count));
        boolean ok = TaskManager.get().startFetchFromStorage(target, qty);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已启动取料: ", "Started fetching: ") + target.displayName + " x" + qty)
                : UiActionResult.fail("FETCH_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult putItemIntoContainer(BlockPos3 pos, ItemKey target, int count) {
        if (pos == null || target == null) return UiActionResult.fail("INVALID_ARG", RtsI18n.zhEn("坐标与物品不能为空。", "Coordinates and item cannot be null."));
        int qty = Math.max(1, Math.min(2304, count));
        boolean ok = TaskManager.get().startPutItemIntoContainer(pos, target, qty);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已启动放入容器: ", "Started putting into container: ") + target.displayName + " x" + qty)
                : UiActionResult.fail("PUT_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult depositSurplusToChest(int targetFreeSlots) {
        int slots = Math.max(4, Math.min(34, targetFreeSlots));
        boolean ok = TaskManager.get().startDepositSurplusToChest(slots);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已启动整理背包存仓（目标空位 " + slots + "）。",
                        "Started depositing surplus inventory (target free slots: " + slots + ")."))
                : UiActionResult.fail("DEPOSIT_FAILED", TaskManager.get().getLastNotice());
    }

    public UiActionResult startStorageIndex(boolean forceRefreshWireless) {
        boolean ok = TaskManager.get().startStorageIndex(forceRefreshWireless);
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已启动附近存储索引。", "Started indexing nearby storage."))
                : UiActionResult.fail("INDEX_FAILED", TaskManager.get().getLastNotice());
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
