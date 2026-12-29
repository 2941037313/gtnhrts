package com.gtnhrts.production.recipe;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.ai.AiToolSchema;
import com.gtnhrts.compat.ChiselRecipeBridge;
import com.gtnhrts.compat.NasaTier1RecipeBridge;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.production.recipe.ItemKeyAdapter.ItemMetaKey;
import static com.gtnhrts.production.recipe.GtRecipeReader.CANNER_MAP;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.registry.GameData;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.common.WorldgenGTOreLayer;
import gregtech.api.recipe.RecipeMap;
import gregtech.api.util.GTOreDictUnificator;
import gregtech.api.util.GTRecipe;
import gregtech.api.util.GTRecipeConstants;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.IRecipe;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 高性能 1.7.10 / GTNH 2.9.0 实时游戏内配方源，全面支持物品、流体、多方块机器、
 * EBF 炉温/超净间元数据、GT 合成工具以及 IC2 AdvRecipe/AdvShapelessRecipe。
 *
 * <p>在全部 GT5U RecipeMap 配方条目（物品 &amp; 流体）、原版熔炉 FurnaceRecipes
 * 以及 Forge/原版/GT/IC2 CraftingManager 合成配方之上构建一次性 O(1) 产物键索引。
 */
public final class InGameRecipeSource implements IRecipeSource {
    private static final InGameRecipeSource INSTANCE = new InGameRecipeSource();
    static final int MAX_ORE_ALTERNATIVES = 512;
    private static final Set<String> reportedLimits = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static void reportLimit(String source, int limit, Object target) {
        if (reportedLimits.add(source)) {
            GtnhRtsMod.LOG.warn("[RecipeIndex] {} capped at {}. First affected target: {}", source, limit, target);
        }
    }

    private static final String[] CROWBAR_FAMILY_REG_IDS = {
            "Railcraft:tool.crowbar",
            "Railcraft:tool.crowbar.reinforced",
            "Railcraft:tool.crowbar.magic",
            "Railcraft:tool.crowbar.void"
    };

    static final class IndexedGtRecipe {
        final String recipeMapName;
        final GTRecipe recipe;
        /** >= 0 表示在 recipe.mOutputs 中的下标；< 0 表示在 recipe.mFluidOutputs 中的流体下标（-1 - outputIdx）。 */
        final int outputIdx;

        IndexedGtRecipe(String recipeMapName, GTRecipe recipe, int outputIdx) {
            this.recipeMapName = recipeMapName;
            this.recipe = recipe;
            this.outputIdx = outputIdx;
        }
    }

    static final class IndexedFurnace {
        final ItemStack input;
        final ItemStack output;
        final List<ItemKey> wildcardInputs;

        IndexedFurnace(ItemStack input, ItemStack output, List<ItemKey> wildcardInputs) {
            this.input = input;
            this.output = output;
            this.wildcardInputs = wildcardInputs;
        }
    }

    /**
     * 供 UI 搜索使用的预归一化可合成物品条目，避免在合成界面每次按键时重复对 50,000+ 条本地化名称或注册名做归一化。
     */
    public static final class SearchEntry {
        public final ItemKey key;
        public final String canonicalKey;
        public final String normDisplay;
        public final String normReg;
        public final String normRegMeta;

        SearchEntry(ItemKey key) {
            this.key = key;
            this.canonicalKey = key.canonicalKey();
            this.normDisplay = AiToolSchema.normalizeSearchText(key.displayName);
            this.normReg = AiToolSchema.normalizeSearchText(key.registryId);
            this.normRegMeta = this.normReg + "@" + key.meta;
        }
    }

    /**
     * 发布后不可变的配方索引快照，支持客户端渲染线程与后台预热/规划工作线程无锁并发读取。
     */
    private static final class RecipeIndexSnapshot {
        final Map<ItemMetaKey, List<IndexedGtRecipe>> gtByExact;
        final Map<ItemMetaKey, List<IndexedFurnace>> furnaceByExact;
        final Map<ItemMetaKey, List<IRecipe>> craftByExact;
        final Map<String, List<IndexedGtRecipe>> gtByFluidName;
        final Map<Item, List<IndexedGtRecipe>> gtByItem;
        final Map<Item, List<IndexedFurnace>> furnaceByItem;
        final Map<Item, List<IRecipe>> craftByItem;
        final List<RecipeStep> cokeOvenRecipes;
        final List<RecipeStep> environmental = environmentRecipes();
        final Map<String, List<RecipeStep>> enderIo = EnderIoRecipe.index();

        private static List<RecipeStep> environmentRecipes() {
            if (!GtMachineInspector.isGregTechLoaded()) return List.of();
            List<RecipeStep> steps = new ArrayList<>(RockBreakerRecipes.index());
            steps.addAll(TreeFarmRecipes.index());
            return List.copyOf(steps);
        }
        // 后台任务只写自己读到的那版缓存，换服或重载后不会覆盖新结果。
        final Set<String> recoveryOnly = ConcurrentHashMap.newKeySet();
        final ConcurrentHashMap<String, List<RecipeStep>> resolvedCache = new ConcurrentHashMap<>();
        // 同一基地走动会在几套工作站签名之间切换，按索引版本保留最近三套。
        final LinkedHashMap<String, CompiledReachabilityGraph> graphs = new LinkedHashMap<>(4, 0.75f, true);
        final ConcurrentHashMap<String, ReachabilityMap> reachResultCache = new ConcurrentHashMap<>(8);
        final Deque<String> reachResultOrder = new ArrayDeque<>(MAX_REACH_CACHE_ENTRIES + 1);
        volatile List<ItemKey> craftableOutputs;
        volatile Map<ItemKey, Integer> gatherableInputs;
        final RefillRoutes refills = new RefillRoutes();
        volatile List<SearchEntry> searchEntries;

        RecipeIndexSnapshot(Map<ItemMetaKey, List<IndexedGtRecipe>> gtByExact,
                            Map<ItemMetaKey, List<IndexedFurnace>> furnaceByExact,
                            Map<ItemMetaKey, List<IRecipe>> craftByExact,
                            Map<String, List<IndexedGtRecipe>> gtByFluidName,
                            Map<Item, List<IndexedGtRecipe>> gtByItem,
                            Map<Item, List<IndexedFurnace>> furnaceByItem,
                            Map<Item, List<IRecipe>> craftByItem,
                            List<RecipeStep> cokeOvenRecipes) {
            this.gtByExact = gtByExact;
            this.furnaceByExact = furnaceByExact;
            this.craftByExact = craftByExact;
            this.gtByFluidName = gtByFluidName;
            this.gtByItem = gtByItem;
            this.furnaceByItem = furnaceByItem;
            this.craftByItem = craftByItem;
            this.cokeOvenRecipes = cokeOvenRecipes;
        }
    }

    private static final int[] EMPTY_INTS = new int[0];
    private static final int MAX_REACH_CACHE_ENTRIES = 4;

    /** 允许在跨模组同材质物品间广播深度 0 等价性的严格单一材质矿辞形态前缀白名单。 */
    private static final String[] UNIFIED_EQUIVALENCE_ORE_PREFIXES = {
            "ingot", "nugget",
            "dustTiny", "dustSmall", "dustImpure", "dustPure", "dust",
            "plateDouble", "plateTriple", "plateQuadruple", "plateQuintuple", "plateDense", "plate",
            "stickLong", "stick", "rod",
            "bolt", "screw", "ring", "round", "foil", "wireFine", "rotor",
            "springSmall", "spring",
            "gearGtSmall", "gearGt", "gear",
            "gemChipped", "gemFlawed", "gemFlawless", "gemExquisite", "gem",
            "crushedPurified", "crushedCentrifuged", "crushed",
            "cellMolten", "cell"
    };

    /** 这些矿辞可能包含多种木材或颜色，不能把同标签的物品全部视为已有库存。 */
    private static final String[] POLYMORPHIC_CATEGORY_SUFFIXES = {
            "Wood", "Stone", "Cobble", "Cobblestone", "Glass", "Wool", "Cloth",
            "Sand", "Dirt", "Clay", "Dye", "Color", "Colorless", "Colored",
            "Any", "All", "Empty", "Fluid", "Fuel", "Meat", "Fish", "Fruit",
            "Veggie", "Crop", "Seed", "Plant", "Flower", "Leaf", "Leaves",
            "Sapling", "Log", "Plank", "Slab", "Stair", "Fence"
    };

    /**
     * 只有同种材料的等价形式才能共享初始库存深度。
     * 石头和树苗等宽泛矿辞可能代表不同物品，搜索时需要分别检查。
     */
    public static boolean isEquivalenceSeedOreTag(String oreTag) {
        if (oreTag == null || oreTag.length() < 5) return false;
        if (oreTag.contains("Any") || oreTag.contains("any")
                || oreTag.startsWith("circuit") || oreTag.startsWith("crafting")) {
            return false;
        }
        // 木粉/小堆木粉/小撮木粉虽以 Wood 结尾，但无树种分化，属于严格等价的单一物料
        if ("dustWood".equals(oreTag) || "dustTinyWood".equals(oreTag) || "dustSmallWood".equals(oreTag)) {
            return true;
        }
        for (String prefix : UNIFIED_EQUIVALENCE_ORE_PREFIXES) {
            if (oreTag.length() > prefix.length() && oreTag.startsWith(prefix)) {
                char next = oreTag.charAt(prefix.length());
                if (next < 'A' || next > 'Z') continue;
                String material = oreTag.substring(prefix.length());
                for (String banned : POLYMORPHIC_CATEGORY_SUFFIXES) {
                    if (material.equals(banned) || material.endsWith(banned)) {
                        return false;
                    }
                }
                return true;
            }
        }
        return false;
    }

    private final Object indexLock = new Object();
    private volatile RecipeIndexSnapshot indexSnapshot;
    private final AtomicLong indexRevision = new AtomicLong();

    // 预览、右键候选及执行计划共享版本号，切换禁用状态时不能复用旧计划。
    public long getIndexRevision() { return indexRevision.get() + ProductionQueue.get().disabledRevision(); }

    @Override
    public DisabledRecipes disabledRecipes() { return ProductionQueue.get().disabledRecipes(); }

    private final RecipeCostCache costs = new RecipeCostCache();
    private List<WorldStation> costStations;

    public synchronized void clearCostGraph() {
        costStations = null;
        costs.clear();
    }

    @Override
    public synchronized RecipeCostGraph costGraph(List<WorldStation> stations) {
        // No stock in the key. Ignore ordinary storage, distance and duplicate identical machines.
        var unique = new java.util.TreeMap<String, WorldStation>();
        if (stations != null) for (var station : stations) {
            if (station == null || station.inspectionFailed() || station.isUnderpowered()
                    || station.type == StationType.STORAGE && station.extraMachineIds.isEmpty()) continue;
            unique.putIfAbsent(capabilityKey(station), station);
        }
        costStations = List.copyOf(unique.values());
        return requestCosts();
    }

    private synchronized RecipeCostGraph requestCosts() {
        var snap = indexSnapshot;
        var stations = costStations;
        if (snap == null || stations == null) return null;
        var key = new RecipeCostCache.Key(getIndexRevision(), stationCapabilitySignature(stations));
        var disabled = disabledRecipes();
        return costs.request(key, () -> compileCosts(snap, stations, disabled));
    }

    private static RecipeCostGraph compileCosts(RecipeIndexSnapshot snap, List<WorldStation> stations,
                                                DisabledRecipes disabled) {
        long start = System.nanoTime();
        var builder = new RecipeCostGraph.Builder(stations);
        java.util.function.Consumer<RecipeStep> add = step -> {
            if (!disabled.contains(step)) builder.add(step);
        };
        // Stream one output group at a time. Avoid populating the on-demand menu cache for every item.
        var batch = new ArrayList<RecipeStep>();
        var supported = new HashMap<String, Boolean>();
        var usable = new ArrayList<IndexedGtRecipe>();
        for (var index : List.of(snap.gtByExact.values(), snap.gtByFluidName.values())) {
            for (var group : index) {
                if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
                usable.clear();
                for (var entry : group) {
                    if (supported.computeIfAbsent(entry.recipeMapName,
                            id -> stations.stream().anyMatch(s -> s.supportsMachine(id, 0)))) usable.add(entry);
                }
                if (usable.isEmpty()) continue;
                GtRecipeReader.collect(usable, batch);
                batch.forEach(add);
                batch.clear();
            }
        }
        if (stations.stream().anyMatch(s -> s.supportsMachine("vanilla:furnace", 0))) {
            for (var group : snap.furnaceByExact.values()) {
                FurnaceRecipeReader.collect(group, batch);
                batch.forEach(add);
                batch.clear();
            }
        }
        for (var group : snap.craftByExact.values()) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            CraftingRecipeReader.collect(group, batch);
            batch.forEach(add);
            batch.clear();
        }
        snap.environmental.forEach(add);
        snap.cokeOvenRecipes.forEach(add);
        snap.enderIo.values().forEach(group -> group.forEach(add));
        if (stations.stream().anyMatch(s -> s.type == StationType.NASA_T1_WORKBENCH))
            NasaTier1RecipeBridge.all().forEach(add);
        if (stations.stream().anyMatch(s -> s.type == StationType.TIC_SMELTERY)
                && TinkersRecipeBridge.isSmelteryAvailable()) {
            TinkersRecipeBridge.getAllSmelteryMeltRecipes().forEach(add);
            TinkersRecipeBridge.getAllSmelteryAlloyRecipes().forEach(add);
            TinkersRecipeBridge.getAllCastingTableRecipes().forEach(add);
            TinkersRecipeBridge.getAllCastingBasinRecipes().forEach(add);
        }
        var outputs = new LinkedHashSet<ItemKey>();
        for (var line : ProductionLineRecipeBridge.activeLines()) {
            if (!line.enabled) continue;
            outputs.addAll(line.passiveOutputs);
            for (var recipe : line.blackBoxRecipes) for (var output : recipe.outputs) outputs.add(output.item);
        }
        for (var output : outputs) ProductionLineRecipeBridge.findRecipesProducing(output).forEach(add);
        var result = builder.finish();
        ClientWarmupManager.logPerf("recipe-costs", (System.nanoTime() - start) / 1_000_000L,
                "capabilities=" + stations.size());
        return result;
    }

    private InGameRecipeSource() {}

    public static InGameRecipeSource get() {
        return INSTANCE;
    }

    public boolean isIndexed() {
        return indexSnapshot != null;
    }

    public boolean isSearchCatalogReady() {
        RecipeIndexSnapshot snap = indexSnapshot;
        return snap != null && snap.searchEntries != null;
    }

    public void triggerAsyncWarmup() {
        if (isSearchCatalogReady()) return;
        ClientWarmupManager.runAsync("warmup:recipes", this::warmIndexAndSearchSync);
    }

    /**
     * 在客户端渲染线程之外构建完整配方索引、预归一化 UI 搜索目录以及凿子雕琢缓存。
     * 支持幂等多次调用（后续重复调用均为 O(1)）。
     */
    public int warmIndexAndSearchSync() {
        RecipeIndexSnapshot snap = ensureIndexedSnapshot();
        List<SearchEntry> entries = ensureSearchEntries(snap);
        try {
            if (ChiselRecipeBridge.isAvailable()) {
                ChiselRecipeBridge.getAllCarvingGroups();
            }
        } catch (Throwable ignored) {}
        return entries.size();
    }

    public boolean hasSearchCatalog() {
        RecipeIndexSnapshot snap = indexSnapshot;
        return snap != null && snap.searchEntries != null;
    }

    /** 索引未就绪时从后台加载，当前帧先返回空列表。 */
    public List<SearchEntry> getSearchEntriesNonBlocking() {
        RecipeIndexSnapshot snap = indexSnapshot;
        if (snap != null && snap.searchEntries != null) {
            return snap.searchEntries;
        }
        triggerAsyncWarmup();
        return Collections.emptyList();
    }

    /** 当产线配置发生变更时，使已编译的 Horn-SAT 可达性规则与缓存的可达性结果失效。 */
    public void invalidateLineCache() {
        indexRevision.incrementAndGet();
        RecipeIndexSnapshot snap = indexSnapshot;
        if (snap == null) return;
        synchronized (snap.graphs) {
            snap.graphs.clear();
        }
        synchronized (snap.reachResultOrder) {
            snap.reachResultCache.clear();
            snap.reachResultOrder.clear();
        }
    }

    public void clearCache() {
        NasaTier1RecipeBridge.clearCache();
        try {
            TinkersRecipeBridge.clearCache();
        } catch (Throwable ignored) {}
        try {
            ChiselRecipeBridge.clearCache();
        } catch (Throwable ignored) {}
        synchronized (indexLock) {
            indexSnapshot = null;
            costs.clear();
            indexRevision.incrementAndGet();
        }
    }

    /**
     * 返回所有不重复的可合成物品输出键（涵盖 GT5U 子元数据机器、多方块控制器、
     * 板材、导线、电路以及原版/模组合成配方），并附带实时本地化显示名称以供 AI 搜索。
     */
    public List<ItemKey> getAllCraftableOutputKeys() {
        RecipeIndexSnapshot snap = ensureIndexedSnapshot();
        List<ItemKey> cached = snap.craftableOutputs;
        if (cached != null) {
            return cached;
        }
        ensureSearchEntries(snap);
        return snap.craftableOutputs != null ? snap.craftableOutputs : Collections.emptyList();
    }

    private List<SearchEntry> ensureSearchEntries(RecipeIndexSnapshot snap) {
        List<SearchEntry> existing = snap.searchEntries;
        if (existing != null) {
            return existing;
        }
        synchronized (indexLock) {
            if (snap.searchEntries != null) {
                return snap.searchEntries;
            }
            long t0 = System.currentTimeMillis();
            Map<String, ItemKey> unique = new LinkedHashMap<>(16384);
            // 1. 优先索引工作台合成产物（包含 GT 机器、砖高炉等多方块控制器以及各类机械方块外壳）
            for (RecipeStep step : NasaTier1RecipeBridge.all()) {
                unique.putIfAbsent(step.primaryOutput.canonicalKey(), step.primaryOutput);
            }
            for (List<IRecipe> list : snap.craftByExact.values()) {
                if (list == null || list.isEmpty()) continue;
                for (IRecipe rec : list) {
                    if (rec == null) continue;
                    try {
                        ItemStack out = rec.getRecipeOutput();
                        if (out != null && out.getItem() != null) {
                            ItemKey k = ItemKeyAdapter.fromStack(out);
                            if (k != null) unique.putIfAbsent(k.canonicalKey(), k);
                            break;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            // 2. 熔炉烧炼产物
            for (List<IndexedFurnace> list : snap.furnaceByExact.values()) {
                if (list == null || list.isEmpty()) continue;
                try {
                    ItemStack out = list.get(0).output;
                    if (out != null && out.getItem() != null) {
                        ItemKey k = ItemKeyAdapter.fromStack(out);
                        if (k != null) unique.putIfAbsent(k.canonicalKey(), k);
                    }
                } catch (Throwable ignored) {}
            }
            // 3. GT5U RecipeMap 机器配方产物
            for (List<IndexedGtRecipe> list : snap.gtByExact.values()) {
                if (list == null || list.isEmpty()) continue;
                IndexedGtRecipe ig = list.get(0);
                try {
                    if (ig != null && ig.recipe != null && ig.recipe.mOutputs != null
                            && ig.outputIdx >= 0 && ig.outputIdx < ig.recipe.mOutputs.length) {
                        ItemStack out = ig.recipe.mOutputs[ig.outputIdx];
                        if (out != null && out.getItem() != null) {
                            ItemKey k = ItemKeyAdapter.fromStack(out);
                            if (k != null) unique.putIfAbsent(k.canonicalKey(), k);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            // 4. Chisel 2 凿子雕琢产物（使凿子装饰变体也能出现在搜索结果中，而非只有原版圆石）
            if (ChiselRecipeBridge.isAvailable()) {
                for (List<ItemKey> grp : ChiselRecipeBridge.getAllCarvingGroups()) {
                    for (ItemKey k : grp) {
                        if (k != null) unique.putIfAbsent(k.canonicalKey(), k);
                    }
                }
            }
            // 5. 可生产的 GT / 焦炉 / 水源流体，以便在指挥官界面中直接搜索流体产物
            for (String fname : snap.gtByFluidName.keySet()) {
                try {
                    Fluid fl = FluidRegistry.getFluid(fname);
                    if (fl != null) {
                        ItemKey fk = ItemKeyAdapter.fromFluid(new FluidStack(fl, 1000));
                        if (fk != null) unique.putIfAbsent(fk.canonicalKey(), fk);
                    }
                } catch (Throwable ignored) {}
            }
            if (FluidRegistry.WATER != null) {
                ItemKey wk = ItemKeyAdapter.fromFluid(new FluidStack(FluidRegistry.WATER, 1000));
                if (wk != null) unique.putIfAbsent(wk.canonicalKey(), wk);
            }
            for (RecipeStep step : snap.environmental) unique.putIfAbsent(step.primaryOutput.canonicalKey(), step.primaryOutput);
            for (var recipes : snap.enderIo.values()) for (var step : recipes)
                unique.putIfAbsent(step.primaryOutput.canonicalKey(), step.primaryOutput);
            List<ItemKey> keys = new ArrayList<>(unique.size());
            List<SearchEntry> entries = new ArrayList<>(unique.size());
            for (ItemKey k : unique.values()) {
                keys.add(k);
                entries.add(new SearchEntry(k));
            }
            snap.craftableOutputs = Collections.unmodifiableList(keys);
            snap.searchEntries = Collections.unmodifiableList(entries);
            long elapsed = System.currentTimeMillis() - t0;
            ClientWarmupManager.logPerf("recipe_search_catalog", elapsed, "entries=" + entries.size());
            return snap.searchEntries;
        }
    }

    private static ItemMetaKey exactKey(Item item, int meta) {
        // Forge 进入存档时会重映射数字 ID，注册的 Item 实例与子类型保持稳定。
        return new ItemMetaKey(item, meta);
    }

    public void ensureIndexed() {
        ensureIndexedSnapshot();
    }

    private RecipeIndexSnapshot ensureIndexedSnapshot() {
        RecipeIndexSnapshot snap = indexSnapshot;
        if (snap != null) return snap;
        synchronized (indexLock) {
            snap = indexSnapshot;
            if (snap != null) return snap;
            long t0 = System.currentTimeMillis();
            Map<ItemMetaKey, List<IndexedGtRecipe>> gtByExact = new HashMap<>(16384);
            Map<ItemMetaKey, List<IndexedFurnace>> furnaceByExact = new HashMap<>(2048);
            Map<ItemMetaKey, List<IRecipe>> craftByExact = new HashMap<>(16384);
            Map<String, List<IndexedGtRecipe>> gtByFluidName = new HashMap<>(1024);
            Map<Item, List<IndexedGtRecipe>> gtByItem = new IdentityHashMap<>(2048);
            Map<Item, List<IndexedFurnace>> furnaceByItem = new IdentityHashMap<>(1024);
            Map<Item, List<IRecipe>> craftByItem = new IdentityHashMap<>(2048);

            int gtCount = GtRecipeReader.index(gtByExact, gtByFluidName, gtByItem);
            int furCount = FurnaceRecipeReader.index(furnaceByExact, furnaceByItem);
            int craftCount = CraftingRecipeReader.index(craftByExact, craftByItem);
            List<RecipeStep> cokeOvenRecipes = indexRailcraftCokeOvenRecipes();

            snap = new RecipeIndexSnapshot(
                    gtByExact, furnaceByExact, craftByExact, gtByFluidName, gtByItem, furnaceByItem, craftByItem, cokeOvenRecipes);
            indexSnapshot = snap;
            indexRevision.incrementAndGet();
            requestCosts();
            long elapsed = System.currentTimeMillis() - t0;
            GtnhRtsMod.LOG.info("Indexed GTNH recipe graph in {}ms ({} GT item/fluid, {} Furnace, {} Crafting entries, {} distinct fluids).",
                    elapsed, gtCount, furCount, craftCount, gtByFluidName.size());
            ClientWarmupManager.logPerf("recipe_graph_index", elapsed,
                    "gt=" + gtCount + ", furnace=" + furCount + ", craft=" + craftCount + ", fluids=" + gtByFluidName.size());
            return snap;
        }
    }

    /**
     * 区分无意义的「单槽 1:1 换皮配方」与「含共享矿辞（如 {@code treeSapling}）的正向合成/杂交树苗配方」，
     * 在保留多原料或多合一配方的同时从输入候选集中精确剔除产物自身以避免自依赖死循环。
     */
    public static final class CraftingSelfLoopPolicy {
        private CraftingSelfLoopPolicy() {}

        /** 判断是否为仅消耗单种配料且总消耗数等于产出数的纯换皮/自恒等配方（如 1x 木模具桌 -> 1x 橡木模具桌）。 */
        public static boolean isPureSingleIngredientReskin(List<IngredientSpec> aggregated,
                                                           ItemKey outKey,
                                                           int outCount) {
            if (aggregated == null || aggregated.isEmpty() || outKey == null) return false;
            int consumedSpecs = 0;
            IngredientSpec onlyConsumed = null;
            for (IngredientSpec sp : aggregated) {
                if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed) continue;
                consumedSpecs++;
                onlyConsumed = sp;
            }
            return consumedSpecs == 1
                    && onlyConsumed != null
                    && onlyConsumed.count == Math.max(1, outCount)
                    && onlyConsumed.accepts(outKey);
        }

        /** 从单个配料槽的矿辞替代项列表中剔除与产物 {@code outKey} 相同的项；若剔除后无任何合法替代物则返回 {@code null}。 */
        public static IngredientSpec pruneSelfOutputFromSpec(IngredientSpec spec, ItemKey outKey) {
            if (spec == null || outKey == null || spec.isProgrammedCircuit || spec.nonConsumed || !spec.accepts(outKey)) {
                return spec;
            }
            List<ItemKey> kept = new ArrayList<>(spec.alternatives.size());
            for (ItemKey alt : spec.alternatives) {
                if (alt != null && !alt.matches(outKey) && !outKey.matches(alt)) {
                    kept.add(alt);
                }
            }
            if (kept.isEmpty()) {
                return null;
            }
            String lbl = kept.get(0).displayName != null && !kept.get(0).displayName.isEmpty()
                    ? kept.get(0).displayName : spec.label;
            return new IngredientSpec(kept, spec.count, false, false, spec.circuitNumber, lbl);
        }

        /** 对 3x3 合成格逐格剥离产物自身候选；若某必填槽仅能由产物自身满足（真自环），返回 {@code null}。 */
        public static List<IngredientSpec> pruneSelfOutputFromGrid(List<IngredientSpec> grid, ItemKey outKey) {
            if (grid == null || outKey == null) return grid;
            List<IngredientSpec> cleaned = new ArrayList<>(grid.size());
            for (IngredientSpec cell : grid) {
                if (cell == null) {
                    cleaned.add(null);
                    continue;
                }
                IngredientSpec pruned = pruneSelfOutputFromSpec(cell, outKey);
                if (pruned == null) {
                    return null;
                }
                cleaned.add(pruned);
            }
            return cleaned;
        }
    }

    /**
     * 拦截装罐机（{@code gt.recipe.canner}）
     * 等机器中通过排空满流体单元（如 {@code 氯单元 -> 空单元}）来生产空流体容器的反向配方，
     * 防止在合成满流体单元或前置通用流体单元（UFC）时产生「靠排空目标氯单元来供应造氯单元所需的空单元」自依赖死锁。
     */
    public static final class ContainerCanningFilterPolicy {
        private ContainerCanningFilterPolicy() {}

        /** 当产物为空流体容器且输入端消耗了满流体容器时返回 {@code true}，予以跳过拦截。 */
        public static boolean shouldSkipFilledToEmptyContainerOutput(boolean outputIsEmptyFluidContainer,
                                                                     boolean anyInputIsFilledFluidContainer) {
            return outputIsEmptyFluidContainer && anyInputIsFilledFluidContainer;
        }
    }

    static boolean isGtMetaTool(Item item) {
        if (item == null) return false;
        String cls = item.getClass().getName();
        return cls.contains("MetaGeneratedTool") || cls.contains("GT_MetaGenerated_Tool");
    }

    @Override
    public List<RecipeStep> findRecipesProducing(ItemKey target) {
        if (target == null) return Collections.emptyList();
        List<RecipeStep> lineRecipes = RecipeDirection.productionRecipes(ProductionLineRecipeBridge.findRecipesProducing(target));
        String cacheKey = target.canonicalKey();
        RecipeIndexSnapshot snap = ensureIndexedSnapshot();
        List<RecipeStep> cached = snap.resolvedCache.get(cacheKey);
        if (cached != null) return mergeLineRecipes(lineRecipes, cached);

        List<RecipeStep> found = new ArrayList<>();
        if (target.isFluid()) {
            List<IndexedGtRecipe> indexed = snap.gtByFluidName.get(target.getFluidName());
            if (ProductionPlanner.isMoltenPolyethylene(target) && GtMachineInspector.isGregTechLoaded()) {
                indexed = GtRecipeReader.withLivePolymerizationRecipes(indexed, target.getFluidName());
            }
            GtRecipeReader.collect(indexed, found);
            collectRailcraftCokeOvenRecipes(snap, target, found);
            collectWaterFillRecipes(target, found);
            return cacheProductionRecipes(snap, cacheKey, found, lineRecipes);
        }
        if (target.isSmelteryFluid()) {
            found.addAll(TinkersRecipeBridge.findRecipesProducing(target));
            return cacheProductionRecipes(snap, cacheKey, found, lineRecipes);
        }

        String reg = target.registryId;
        int hashIdx = reg.indexOf('#');
        if (hashIdx > 0) reg = reg.substring(0, hashIdx);

        Item targetItem = GameData.getItemRegistry().getObject(reg);
        if (targetItem == null && reg.startsWith("item:")) {
            try {
                targetItem = Item.getItemById(Integer.parseInt(reg.substring(5)));
            } catch (NumberFormatException ignored) {}
        }
        if (targetItem == null) {
            return lineRecipes.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(lineRecipes);
        }

        boolean hasFluidDiscriminator = hashIdx > 0 && target.registryId.indexOf("#fluid=", hashIdx) >= 0;
        boolean wildcard = target.meta == ItemKey.WILDCARD_META;
        ItemMetaKey exact = exactKey(targetItem, target.meta);

        NasaTier1RecipeBridge.collect(target, found);
        for (var step : snap.enderIo.getOrDefault(target.registryId, List.of())) {
            if (step.primaryOutput.matches(target)) found.add(step);
        }
        for (RecipeStep step : snap.environmental) {
            if (step.primaryOutput.matches(target)) found.add(step);
        }
        GtRecipeReader.collect(wildcard ? snap.gtByItem.get(targetItem) : snap.gtByExact.get(exact), found);
        FurnaceRecipeReader.collect(wildcard ? snap.furnaceByItem.get(targetItem) : snap.furnaceByExact.get(exact), found);
        CraftingRecipeReader.collect(wildcard ? snap.craftByItem.get(targetItem) : snap.craftByExact.get(exact), found);
        if ((hasFluidDiscriminator || target.registryId.contains(ExactRecipeTags.PREFIX)) && !found.isEmpty()) {
            // 剔除那些只产出空容器而非所请求的 #fluid=<name> 满流体单元的配方。
            found.removeIf(step -> step == null || !ItemKeyAdapter.MatchLogic.matchesKey(step.primaryOutput, target));
        }
        // 跨模组撬棍统一 —— 无论用户点击的是 GT 撬棍还是任意铁路（Railcraft）撬棍，
        // 统一收集全部撬棍配方，以便 ProductionPlanner 根据现有库存自动选择最优材质合成。
        if (ProductionPlanner.isCrowbarKey(target)) {
            collectCrossModCrowbarRecipes(snap, target, found);
        }
        collectRailcraftCokeOvenRecipes(snap, target, found);
        found.addAll(TinkersRecipeBridge.findRecipesProducing(target));
        if (!wildcard) {
            if (!hasFluidDiscriminator) {
                found.addAll(ChiselRecipeBridge.findRecipesProducing(target));
            }
            collectWaterFillRecipes(target, found);
            collectFilledFluidContainerCanningRecipes(target, found);
        }

        return cacheProductionRecipes(snap, cacheKey, found, lineRecipes);
    }

    private static List<RecipeStep> cacheProductionRecipes(RecipeIndexSnapshot snap, String key,
                                                            List<RecipeStep> found, List<RecipeStep> lines) {
        List<RecipeStep> filtered = Collections.unmodifiableList(ProductionPlanner.uniqueRecipes(RecipeDirection.productionRecipes(found)));
        if (!found.isEmpty() && filtered.isEmpty()) snap.recoveryOnly.add(key);
        if (!filtered.isEmpty()) snap.resolvedCache.put(key, filtered);
        return mergeLineRecipes(lines, filtered);
    }

    @Override
    public boolean hasOnlyRecoveryRecipes(ItemKey target) {
        return findRecipesProducing(target).isEmpty() && ensureIndexedSnapshot().recoveryOnly.contains(target.canonicalKey());
    }

    private static List<RecipeStep> mergeLineRecipes(List<RecipeStep> lineRecipes, List<RecipeStep> base) {
        if (lineRecipes == null || lineRecipes.isEmpty()) return base;
        List<RecipeStep> merged = new ArrayList<>(lineRecipes.size() + base.size());
        merged.addAll(lineRecipes);
        merged.addAll(base);
        return Collections.unmodifiableList(merged);
    }

    /** 接水动作支持的空容器、满容器以及历史配方 ID。扫描、配方和可达性共用这张表。 */
    public enum WaterContainer {
        CELL("IC2:itemFluidCell", "IC2:itemFluidCell#fluid=water", "fluid_cell", "ic2_water_cell"),
        BUCKET("minecraft:bucket", "minecraft:water_bucket", "vanilla_bucket_fluid", "vanilla_bucket"),
        CLAY_BUCKET("IguanaTweaksTConstruct:clayBucketFired", "IguanaTweaksTConstruct:clayBucketWater",
                "clay_bucket_fluid", "clay_bucket");

        public final ItemKey empty;
        public final ItemKey filled;
        private final String fluidRecipeId;
        private final String itemRecipeId;
        public final String tankCapability;

        WaterContainer(String empty, String filled, String fluidRecipeId, String itemRecipeId) {
            this.empty = ItemKey.of(empty);
            this.filled = ItemKey.of(filled);
            this.fluidRecipeId = "water_fill:" + fluidRecipeId;
            this.itemRecipeId = "water_fill:" + itemRecipeId;
            this.tankCapability = "gtnhrts:fill_water_with/" + empty;
        }

        public static boolean canFillAtTank(RecipeStep step, WorldStation tank) {
            if (step.inputs.size() != 1 || step.primaryOutput == null) return false;
            boolean bulkWater = step.primaryOutput.isFluid() && "water".equals(step.primaryOutput.getFluidName());
            for (WaterContainer container : values()) {
                if ((bulkWater || container.filled.matches(step.primaryOutput))
                        && step.inputs.get(0).alternatives.contains(container.empty) && container.supportedAt(tank)) return true;
            }
            return false;
        }

        public boolean supportedAt(WorldStation station) {
            return station != null && station.supportsMachine("gtnhrts:water_source", 0)
                    && (station.type != StationType.STORAGE || station.extraMachineIds.contains(tankCapability));
        }
    }

    private void collectWaterFillRecipes(ItemKey target, List<RecipeStep> out) {
        boolean bulkWater = target.isFluid() && "water".equals(target.getFluidName());
        for (WaterContainer container : WaterContainer.values()) {
            if (!bulkWater && !container.filled.equals(target)) continue;
            ItemKey input = ItemKeyAdapter.fromStack(ItemKeyAdapter.toStack(container.empty));
            if (input == null) continue;
            out.add(new RecipeStep(bulkWater ? container.fluidRecipeId : container.itemRecipeId,
                    RecipeStep.Kind.WATER_FILL, "gtnhrts:water_source", 0, -1, 10,
                    Collections.singletonList(IngredientSpec.consumed(input, 1)), null, false,
                    target, bulkWater ? FluidContainerRegistry.BUCKET_VOLUME : 1, null));
        }
    }

    /**
     * 零 Minecraft 依赖的 Tier-0 焦炉直取杂酚油满桶比例换算策略。
     * 将单次产出 {@code fluidMbPerRecipe}（例如原木 {@code 250 mB}、煤炭 {@code 500 mB}）缩放至与容器容量
     * {@code containerCapacityMb}（{@code 1000 mB}）的最小整数公倍数，使无 LV 流体装罐机时即可在焦炉直接灌装粘土桶/铁桶。
     */
    public static final class CokeOvenBucketPolicy {
        /** Tier-0 焦炉输出槽直取满杂酚油桶合成配方的专用 ID 前缀。 */
        public static final String COKE_BUCKET_PREFIX = "coke_bucket:";
        /** 单流体输出 GT5u 机器输出槽直灌满流体容器合成配方的专用 ID 前缀。 */
        public static final String GT_TANK_FILL_PREFIX = "gt_tank_fill:";

        private CokeOvenBucketPolicy() {}

        /** 计算两个整数的正最大公约数（最小保底返回 1），用于求解流体毫桶数与容器容量的最小公倍数批次。 */
        private static int gcd(int a, int b) {
            int x = Math.abs(a);
            int y = Math.abs(b);
            while (y != 0) {
                int t = x % y;
                x = y;
                y = t;
            }
            return Math.max(1, x);
        }

        /** 返回 {@code [scaledRecipeBatches, producedContainerCount]}；若参数非法或超出单槽组上限则返回 {@code null}。 */
        public static int[] computeBatchAndBucketScale(int fluidMbPerRecipe, int containerCapacityMb) {
            if (fluidMbPerRecipe <= 0 || containerCapacityMb <= 0) {
                return null;
            }
            int g = gcd(fluidMbPerRecipe, containerCapacityMb);
            int batches = containerCapacityMb / g;
            int bucketsOut = fluidMbPerRecipe / g;
            if (batches <= 0 || batches > 64 || bucketsOut <= 0) {
                return null;
            }
            return new int[]{batches, bucketsOut};
        }

        /**
         * 面向全部单流体输出 GT5u 机器（如 LV 基础离心机 {@code 5x 压缩空气单元 -> 3900L 氮气 -> 3x 氮单元}、
         * 电解机、蒸馏室、化学反应釜）的输出槽直灌容器批次换算策略。
         * <ul>
         *   <li>当最小整数公倍数批次数 {@code <= 4} 且单轮流体总量 {@code <= 16,000 mB} 时采用零余液整数公倍数。</li>
         *   <li>当单批流体产出已 {@code >= containerCapacityMb}（例如 {@code 3900 mB >= 1000 mB}，公倍数需 10 批 {@code 39,000 mB} 过大）时，
         *       采用 {@code [1, fluidMbPerRecipe / containerCapacityMb]}（单批直灌 {@code 3} 个满氮单元，避免 10 倍过度离心）。</li>
         *   <li>当单批流体产出 {@code < containerCapacityMb} 时，采用 {@code ceil(containerCapacityMb / fluidMbPerRecipe)} 最小达标批次。</li>
         * </ul>
         */
        public static int[] computeGtTankContainerScale(int fluidMbPerRecipe,
                                                        int containerCapacityMb,
                                                        int maxSolidInputCount) {
            if (fluidMbPerRecipe <= 0 || containerCapacityMb <= 0 || maxSolidInputCount < 0) {
                return null;
            }
            int g = gcd(fluidMbPerRecipe, containerCapacityMb);
            int exactBatches = containerCapacityMb / g;
            int exactContainers = fluidMbPerRecipe / g;
            if (exactBatches >= 1 && exactBatches <= 4
                    && exactContainers >= 1 && exactContainers <= 64
                    && (long) fluidMbPerRecipe * exactBatches <= 16000L
                    && (long) Math.max(1, maxSolidInputCount) * exactBatches <= 64L) {
                return new int[]{exactBatches, exactContainers};
            }
            if (fluidMbPerRecipe >= containerCapacityMb) {
                int containersPerBatch = fluidMbPerRecipe / containerCapacityMb;
                if (containersPerBatch >= 1 && containersPerBatch <= 64 && maxSolidInputCount <= 64) {
                    return new int[]{1, containersPerBatch};
                }
                return null;
            }
            int minBatches = (containerCapacityMb + fluidMbPerRecipe - 1) / fluidMbPerRecipe;
            int containersOut = (int) (((long) minBatches * fluidMbPerRecipe) / containerCapacityMb);
            if (minBatches >= 1 && minBatches <= 16
                    && containersOut >= 1 && containersOut <= 64
                    && (long) Math.max(1, maxSolidInputCount) * minBatches <= 64L
                    && (long) fluidMbPerRecipe * minBatches <= 16000L) {
                return new int[]{minBatches, containersOut};
            }
            return null;
        }

        /**
         * 构造编码了每轮直灌容器数与「是否在末尾额外追加了仅留存背包取液用的空容器槽位」标志的 GT 储罐直灌配方 ID。
         */
        public static String buildGtTankFillRecipeId(int drainContainersPerBatch,
                                                     boolean appendedExtraEmptySlot,
                                                     String targetCanonicalKey,
                                                     int index) {
            return GT_TANK_FILL_PREFIX
                    + Math.max(1, drainContainersPerBatch) + ":"
                    + (appendedExtraEmptySlot ? "1" : "0") + ":"
                    + (targetCanonicalKey != null ? targetCanonicalKey : "") + ":"
                    + index;
        }

        /** 判断配方 ID 是否属于从机器输出流体槽直接用空容器点击取液的直灌配方（焦炉满桶或 GT 单流体槽直灌）。 */
        public static boolean isDirectTankContainerRecipeId(String recipeId) {
            return recipeId != null
                    && (recipeId.startsWith(COKE_BUCKET_PREFIX) || recipeId.startsWith(GT_TANK_FILL_PREFIX));
        }

        /** 兼容旧调用的机器储罐直灌满容器配方 ID 判定别名。 */
        public static boolean isCokeOvenBucketRecipeId(String recipeId) {
            return isDirectTankContainerRecipeId(recipeId);
        }

        /** 从直灌配方 ID 中解析每轮运行需从机器输出流体槽灌取的满容器数量。 */
        public static int extractDrainContainersPerBatch(String recipeId, int fallbackPrimaryOutputCount) {
            if (recipeId == null) return 0;
            if (recipeId.startsWith(COKE_BUCKET_PREFIX)) {
                return Math.max(1, fallbackPrimaryOutputCount);
            }
            if (recipeId.startsWith(GT_TANK_FILL_PREFIX)) {
                int start = GT_TANK_FILL_PREFIX.length();
                int colon = recipeId.indexOf(':', start);
                if (colon > start) {
                    try {
                        return Math.max(1, Integer.parseInt(recipeId.substring(start, colon)));
                    } catch (NumberFormatException ignored) {}
                }
                return Math.max(1, fallbackPrimaryOutputCount);
            }
            return 0;
        }

        /**
         * 判断直灌配方的最后一个输入槽是否为仅保留在玩家背包中用于点击输出流体槽取液（不投入机器固体输入槽）的追加空容器。
         */
        public static boolean hasAppendedInventoryOnlyEmptyContainer(String recipeId) {
            if (recipeId == null) return false;
            if (recipeId.startsWith(COKE_BUCKET_PREFIX)) return true;
            if (recipeId.startsWith(GT_TANK_FILL_PREFIX)) {
                int first = recipeId.indexOf(':', GT_TANK_FILL_PREFIX.length());
                if (first > 0 && first + 2 <= recipeId.length()) {
                    return recipeId.charAt(first + 1) == '1';
                }
            }
            return false;
        }
    }

    /**
     * 为满流体容器（例如 {@code minecraft:lava_bucket}、{@code IC2:itemFluidCell#fluid=...}、GT/林业满单元）
     * 生成单向流体装罐机灌装配方，并为 Tier-0 杂酚油容器（{@code IguanaTweaksTConstruct:clayBucketCreosote@0} 等）
     * 额外生成焦炉（{@code gt.recipe.cokeoven}）直取满桶配方，同时避免产生空&harr;满死循环。
     */
    private void collectFilledFluidContainerCanningRecipes(ItemKey target, List<RecipeStep> out) {
        if (target == null || target.isFluid() || target.isSmelteryFluid()) return;
        try {
            ItemStack filledStack = ItemKeyAdapter.toStack(target);
            if (filledStack == null || filledStack.getItem() == null) return;
            FluidStack contained = ItemKeyAdapter.getContainedFluid(filledStack);
            if (contained == null || contained.getFluid() == null || contained.amount <= 0) return;
            ItemKey fluidKey = ItemKeyAdapter.fromFluid(contained);
            if (fluidKey == null) return;

            ItemStack emptyStack = emptyContainerForFilling(filledStack,
                    FluidContainerRegistry.drainFluidContainer(filledStack));
            if (emptyStack == null) return;
            ItemKey emptyKey = ItemKeyAdapter.fromStack(emptyStack);
            if (emptyKey == null || emptyKey.matches(target)) return;
            // 成品倒空后可能得到通用的碗或单元。用实际机器的装液方法核对产物和容量。
            ItemStack probe = ItemKeyAdapter.toStack(emptyKey);
            if (probe == null) return;
            if (GtMachineInspector.isGregTechLoaded()) {
                ItemStack canned = gregtech.api.util.GTUtility.fillFluidContainer(contained.copy(), probe.copy(), false, true);
                if (isRequestedFilledContainer(canned, target, contained)
                        && !hasRegisteredFill(out, target, emptyKey, fluidKey, contained.amount)) {
                    out.add(canningStep(target, emptyKey, fluidKey, contained.amount));
                }
            }
            ItemStack refilled = com.cleanroommc.modularui.utils.fluid.FluidInteractions
                    .getFullFluidContainer(probe, contained.copy());
            if (!isRequestedFilledContainer(refilled, target, contained)) return;

            List<RecipeStep> fluidProducers = findRecipesProducing(fluidKey);
            // Tier-0 / 蒸汽时代尚无 LV 流体装罐机时，支持直接在 GT5u 和 Railcraft 焦炉
            // 内烧制原木/煤炭并用空粘土桶/铁桶/单元从焦炉输出流体槽直取满杂酚油桶。
            if ("creosote".equalsIgnoreCase(contained.getFluid().getName())
                    && contained.amount == FluidContainerRegistry.BUCKET_VOLUME) {
                int cokeIdx = 0;
                for (RecipeStep base : fluidProducers) {
                    if (base == null || base.kind != RecipeStep.Kind.GT_MACHINE
                            || !("gt.recipe.cokeoven".equals(base.machineId) || "railcraft:coke_oven".equals(base.machineId))) {
                        continue;
                    }
                    int[] scale = CokeOvenBucketPolicy.computeBatchAndBucketScale(base.primaryOutputCount, contained.amount);
                    if (scale == null) {
                        continue;
                    }
                    int batches = scale[0];
                    int bucketsOut = scale[1];
                    List<IngredientSpec> scaledIn = new ArrayList<>(base.inputs.size() + 1);
                    boolean validSolidOnly = true;
                    for (IngredientSpec sp : base.inputs) {
                        if (sp == null) continue;
                        if (sp.isProgrammedCircuit || sp.nonConsumed) {
                            scaledIn.add(sp);
                            continue;
                        }
                        if (!sp.alternatives.isEmpty() && sp.alternatives.get(0).isFluid()) {
                            validSolidOnly = false;
                            break;
                        }
                        scaledIn.add(new IngredientSpec(
                                sp.alternatives, sp.count * batches, false, false, sp.circuitNumber, sp.label));
                    }
                    if (!validSolidOnly || scaledIn.isEmpty()) {
                        continue;
                    }
                    // 追加用于从焦炉输出流体槽直取杂酚油的空桶/空粘土桶输入，并按批次同步放大木炭/焦煤等固体副产物
                    scaledIn.add(IngredientSpec.consumed(emptyKey, bucketsOut));
                    List<RecipeStep.ItemAmount> scaledExtras = new ArrayList<>(base.extraOutputs.size());
                    for (RecipeStep.ItemAmount ex : base.extraOutputs) {
                        if (ex != null && ex.item != null && ex.count > 0 && !ex.item.isFluid()) {
                            scaledExtras.add(new RecipeStep.ItemAmount(ex.item, ex.count * batches));
                        }
                    }
                    out.add(new RecipeStep(
                            "coke_bucket:" + target.canonicalKey() + ":" + ("railcraft:coke_oven".equals(base.machineId)
                                    ? base.recipeId : Integer.toString(cokeIdx++)),
                            RecipeStep.Kind.GT_MACHINE,
                            base.machineId,
                            0,
                            base.requiredCircuit,
                            Math.max(20, base.durationTicks * batches),
                            scaledIn,
                            null,
                            false,
                            target,
                            bucketsOut,
                            scaledExtras));
                }
            }

            // 支持所有单流体槽输出（actualFluidOutputSlots == 1）的 GT5u 机器通过 ModularUI 2
            // FluidSlotSyncHandler（FluidInteractions.getFullFluidContainer）直接用空单元/空桶从机器输出流体槽灌取目标满容器
            // （例如 LV 基础离心机运行 5x 压缩空气单元 -> 3900L 氮气 -> 直接灌装氮单元 gregtech:gt.metaitem.01:30012，无需额外流体装罐机）。
            if (fluidProducers != null && !fluidProducers.isEmpty()) {
                List<RecipeStep> sortedTankBases = new ArrayList<>();
                for (RecipeStep base : fluidProducers) {
                    // 仅保留 100% 确定产出、恰好单流体输出槽的正向 GT 机器配方，排除装罐机、焦炉及虚拟满单元拆液配方
                    if (base == null || base.kind != RecipeStep.Kind.GT_MACHINE || base.isRecycle) continue;
                    if (base.outputChance < 10000 || base.actualFluidOutputSlots != 1) continue;
                    if (CANNER_MAP.equals(base.machineId)
                            || "gt.recipe.cokeoven".equals(base.machineId)) {
                        continue;
                    }
                    if (base.recipeId != null && base.recipeId.startsWith("gt_cellfl:")) {
                        continue;
                    }
                    // 排除多流体输入（单方块机器无法独立运行）或输入与目标容器/流体构成自循环的配方
                    boolean selfLoopOrMultiFluidIn = false;
                    int flInCount = 0;
                    for (IngredientSpec sp : base.inputs) {
                        if (sp == null || sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                        if (sp.alternatives.get(0).isFluid()) {
                            flInCount++;
                            if (flInCount > 1) {
                                selfLoopOrMultiFluidIn = true;
                                break;
                            }
                        }
                        for (ItemKey alt : sp.alternatives) {
                            if (alt != null && (alt.matches(target) || target.matches(alt)
                                    || alt.matches(fluidKey) || fluidKey.matches(alt))) {
                                selfLoopOrMultiFluidIn = true;
                                break;
                            }
                        }
                        if (selfLoopOrMultiFluidIn) break;
                    }
                    if (!selfLoopOrMultiFluidIn) {
                        sortedTankBases.add(base);
                    }
                }
                // 按最低电压等级、线圈炉温与超净间门槛升序排列，优先生成早期单方块机器即可运行的直灌路线
                sortedTankBases.sort((a, b) -> {
                    int c = Integer.compare(a.minTier, b.minTier);
                    if (c != 0) return c;
                    c = Integer.compare(a.requiredHeat, b.requiredHeat);
                    if (c != 0) return c;
                    return Integer.compare(a.requiresCleanroom ? 1 : 0, b.requiresCleanroom ? 1 : 0);
                });
                int tankFillIdx = 0;
                for (RecipeStep base : sortedTankBases) {
                    if (tankFillIdx >= 12) break;
                    int maxSolidCount = 0;
                    for (IngredientSpec sp : base.inputs) {
                        if (sp == null || sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                        if (!sp.alternatives.get(0).isFluid() && sp.count > maxSolidCount) {
                            maxSolidCount = sp.count;
                        }
                    }
                    int[] scale = CokeOvenBucketPolicy.computeGtTankContainerScale(
                            base.primaryOutputCount, contained.amount, maxSolidCount);
                    if (scale == null) continue;
                    int batches = scale[0];
                    int containersOut = scale[1];

                    List<IngredientSpec> scaledIn = new ArrayList<>(base.inputs.size() + 1);
                    boolean mergedIntoExistingEmptySpec = false;
                    boolean validScaled = true;
                    for (IngredientSpec sp : base.inputs) {
                        if (sp == null) continue;
                        if (sp.isProgrammedCircuit || sp.nonConsumed) {
                            scaledIn.add(sp);
                            continue;
                        }
                        long scaledCount = (long) sp.count * batches;
                        // 若原配方固体输入槽本就消耗同款空容器，则将取液所需空容器数合并校验（不超过单槽 64 上限），否则在末尾单独追加背包取液空容器槽
                        if (!sp.alternatives.isEmpty() && !sp.alternatives.get(0).isFluid()
                                && !mergedIntoExistingEmptySpec
                                && sp.alternatives.size() == 1
                                && sp.alternatives.get(0).equals(emptyKey)) {
                            scaledCount += containersOut;
                            if (scaledCount > 64L) {
                                validScaled = false;
                                break;
                            }
                            mergedIntoExistingEmptySpec = true;
                            scaledIn.add(new IngredientSpec(
                                    sp.alternatives, (int) scaledCount, false, false, sp.circuitNumber, sp.label));
                            continue;
                        }
                        if (!sp.alternatives.isEmpty() && !sp.alternatives.get(0).isFluid() && scaledCount > 64L) {
                            validScaled = false;
                            break;
                        }
                        if (scaledCount > Integer.MAX_VALUE / 2) {
                            validScaled = false;
                            break;
                        }
                        scaledIn.add(new IngredientSpec(
                                sp.alternatives, (int) scaledCount, false, false, sp.circuitNumber, sp.label));
                    }
                    if (!validScaled || scaledIn.isEmpty()) continue;
                    boolean appendedExtraEmptySlot = !mergedIntoExistingEmptySpec;
                    if (appendedExtraEmptySlot) {
                        scaledIn.add(IngredientSpec.consumed(emptyKey, containersOut));
                    }

                    List<RecipeStep.ItemAmount> scaledExtras = new ArrayList<>(base.extraOutputs.size());
                    for (RecipeStep.ItemAmount ex : base.extraOutputs) {
                        if (ex != null && ex.item != null && ex.count > 0 && !ex.item.isFluid()) {
                            scaledExtras.add(new RecipeStep.ItemAmount(ex.item, ex.count * batches));
                        }
                    }
                    String rid = CokeOvenBucketPolicy.buildGtTankFillRecipeId(
                            containersOut, appendedExtraEmptySlot, target.canonicalKey(), tankFillIdx++);
                    out.add(new RecipeStep(
                            rid,
                            RecipeStep.Kind.GT_MACHINE,
                            base.machineId,
                            base.minTier,
                            base.requiredCircuit,
                            base.requiredHeat,
                            base.requiresCleanroom,
                            false,
                            10000,
                            1,
                            0,
                            Math.max(20, base.durationTicks * batches),
                            scaledIn,
                            Collections.emptyList(),
                            false,
                            target,
                            containersOut,
                            scaledExtras));
                }
            }
        } catch (Throwable ignored) {}
    }

    static ItemStack emptyContainerForFilling(ItemStack filled, ItemStack registeredEmpty) {
        // GT 专用单元也实现了 IFluidContainerItem，但清掉 NBT 后还是同一个满单元。
        // 先查 Forge 登记的空满配对（例如氧单元对应 IC2 空单元），与可达性索引保持一致。
        if (registeredEmpty != null && registeredEmpty.getItem() != null) return registeredEmpty;
        if (!(filled.getItem() instanceof IFluidContainerItem)) return null;
        // 通用单元用 NBT 存液体，通常没有固定的空满配对。
        ItemStack empty = new ItemStack(filled.getItem(), 1, filled.getItemDamage());
        return ItemKeyAdapter.isEmptyFluidContainer(empty) ? empty : null;
    }

    // 同一配方已由 GT 静态登记时保留其原始 ID，避免重复选项及禁用后又通过动态灌装出现。
    static boolean hasRegisteredFill(List<RecipeStep> recipes, ItemKey target, ItemKey empty, ItemKey fluid, int amount) {
        for (RecipeStep step : recipes) {
            if (!CANNER_MAP.equals(step.machineId) || !target.equals(step.primaryOutput)
                    || step.primaryOutputCount != 1 || step.requiredCircuit >= 0 || step.inputs.size() != 2
                    || step.outputChance < 10000 || !step.extraOutputs.isEmpty()) continue;
            boolean hasEmpty = false, hasFluid = false;
            for (IngredientSpec input : step.inputs) {
                if (input.nonConsumed || input.isProgrammedCircuit) continue;
                if (input.count == 1 && input.accepts(empty)) hasEmpty = true;
                if (input.count == amount && input.accepts(fluid)) hasFluid = true;
            }
            if (hasEmpty && hasFluid) return true;
        }
        return false;
    }

    /** 仅在回灌验证通过后调用。熔融单元可能只装 144 mB，不能按整桶计量。 */
    static RecipeStep canningStep(ItemKey target, ItemKey empty, ItemKey fluid, int amount) {
        List<IngredientSpec> inputs = Arrays.asList(
                IngredientSpec.consumed(empty, 1), IngredientSpec.consumed(fluid, amount));
        return new RecipeStep("fluid_can:" + target.canonicalKey(), RecipeStep.Kind.GT_MACHINE,
                CANNER_MAP, 1, -1, Math.max(16, amount / 64), inputs, null, false, target, 1, null);
    }

    private static boolean isRequestedFilledContainer(ItemStack filled, ItemKey target, FluidStack expected) {
        FluidStack actual = ItemKeyAdapter.getContainedFluid(filled);
        return actual != null && actual.amount == expected.amount && actual.isFluidEqual(expected)
                && ItemKeyAdapter.stackMatches(filled, target);
    }

    private static List<RecipeStep> indexRailcraftCokeOvenRecipes() {
        List<RecipeStep> list = new ArrayList<>();
        try {
            Class<?> mgrCls = Class.forName("mods.railcraft.api.crafting.RailcraftCraftingManager");
            Object cokeMgr = mgrCls.getField("cokeOven").get(null);
            if (cokeMgr == null) return Collections.emptyList();
            Object rawList = cokeMgr.getClass().getMethod("getRecipes").invoke(cokeMgr);
            if (!(rawList instanceof List<?>)) return Collections.emptyList();
            int idx = 0;
            for (Object rec : (List<?>) rawList) {
                if (rec == null) continue;
                try {
                    ItemStack inStack = (ItemStack) rec.getClass().getMethod("getInput").invoke(rec);
                    ItemStack outStack = (ItemStack) rec.getClass().getMethod("getOutput").invoke(rec);
                    FluidStack fluidOut =
                            (FluidStack) rec.getClass().getMethod("getFluidOutput").invoke(rec);
                    int cookTime = Math.max(1, ((Number) rec.getClass().getMethod("getCookTime").invoke(rec)).intValue());
                    if (inStack == null || inStack.getItem() == null) continue;
                    ItemKey inKey = ItemKeyAdapter.fromStack(inStack);
                    if (inKey == null) continue;
                    int inAmt = Math.max(1, inStack.stackSize);
                    IngredientSpec inSpec = IngredientSpec.consumed(inKey, inAmt);

                    ItemKey solidOutKey = (outStack != null && outStack.getItem() != null)
                            ? ItemKeyAdapter.fromStack(outStack) : null;
                    int solidAmt = outStack != null ? Math.max(1, outStack.stackSize) : 0;
                    ItemKey fluidOutKey = (fluidOut != null && fluidOut.getFluid() != null && fluidOut.amount > 0)
                            ? ItemKeyAdapter.fromFluid(fluidOut) : null;
                    int fluidAmt = fluidOut != null ? fluidOut.amount : 0;

                    if (solidOutKey != null) {
                        List<RecipeStep.ItemAmount> extras = fluidOutKey != null
                                ? Collections.singletonList(new RecipeStep.ItemAmount(fluidOutKey, fluidAmt))
                                : Collections.emptyList();
                        list.add(new RecipeStep(
                                "railcraft_coke_oven:solid_" + idx,
                                RecipeStep.Kind.GT_MACHINE,
                                "railcraft:coke_oven",
                                0, -1, cookTime,
                                Collections.singletonList(inSpec),
                                null, false,
                                solidOutKey, solidAmt, extras).withProductsOf(rec));
                    }
                    if (fluidOutKey != null) {
                        List<RecipeStep.ItemAmount> extras = solidOutKey != null
                                ? Collections.singletonList(new RecipeStep.ItemAmount(solidOutKey, solidAmt))
                                : Collections.emptyList();
                        list.add(new RecipeStep(
                                "railcraft_coke_oven:fluid_" + idx,
                                RecipeStep.Kind.GT_MACHINE,
                                "railcraft:coke_oven",
                                0, -1, cookTime,
                                Collections.singletonList(inSpec),
                                null, false,
                                fluidOutKey, fluidAmt, extras).withProductsOf(rec));
                    }
                    idx++;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
        return list.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(list);
    }

    private static void collectRailcraftCokeOvenRecipes(RecipeIndexSnapshot snap, ItemKey target, List<RecipeStep> out) {
        if (snap == null || snap.cokeOvenRecipes == null || snap.cokeOvenRecipes.isEmpty() || target == null) return;
        for (RecipeStep step : snap.cokeOvenRecipes) {
            if (step != null && step.primaryOutput != null && ItemKeyAdapter.MatchLogic.matchesRecipeOutput(step.primaryOutput, target)) {
                out.add(step);
            }
        }
    }

    /** 替换流体用量时保留其他输入槽，配方编号用 {@code :flalt} 区分各个变体。 */
    public static List<List<IngredientSpec>> expandDiffAmountFluidVariants(
            List<IngredientSpec> completeInputs,
            List<Integer> fluidSpecIndices,
            List<List<IngredientSpec>> perSlotAltSpecs) {
        if (completeInputs == null || fluidSpecIndices == null || perSlotAltSpecs == null
                || fluidSpecIndices.isEmpty() || fluidSpecIndices.size() != perSlotAltSpecs.size()) {
            return Collections.emptyList();
        }
        List<List<IngredientSpec>> current = new ArrayList<>(4);
        current.add(completeInputs);
        int maxTotalVariants = 13; // 主配方 + 最多 12 个 :flalt 流体替代变体
        for (int s = 0; s < fluidSpecIndices.size(); s++) {
            int specIndex = fluidSpecIndices.get(s);
            List<IngredientSpec> alts = perSlotAltSpecs.get(s);
            if (specIndex < 0 || specIndex >= completeInputs.size() || alts == null || alts.isEmpty()) continue;
            int baseCount = current.size();
            if ((long) baseCount * (1L + alts.size()) > maxTotalVariants)
                reportLimit("fluid input variants", maxTotalVariants, specIndex);
            for (int b = 0; b < baseCount && current.size() < maxTotalVariants; b++) {
                List<IngredientSpec> base = current.get(b);
                for (IngredientSpec altSpec : alts) {
                    if (altSpec == null) continue;
                    List<IngredientSpec> clone = new ArrayList<>(base);
                    clone.set(specIndex, altSpec);
                    current.add(clone);
                    if (current.size() >= maxTotalVariants) break;
                }
            }
        }
        return current.size() <= 1 ? Collections.emptyList() : new ArrayList<>(current.subList(1, current.size()));
    }

    /**
     * 纯词元分类器（无需 Minecraft 运行时即可进行单元测试）：区分加工金属回收类熔炉输入
     * （铁护甲/工具/铁门/铁栏杆/板/齿轮）与干净的原生烧炼原料
     * （原矿、粉碎/纯净/离心矿、矿粉、未烧制粘土/砖坯、原木、沙子、圆石、食物）。
     */
    public static boolean isFurnaceRecycleInputToken(String combinedLower) {
        if (combinedLower == null || combinedLower.isEmpty()) return false;
        String norm = sanitizeForRecycleCheck(combinedLower);
        if (norm.contains("unfired") || norm.contains("raw")
                || norm.contains("crushed") || norm.contains("purified")
                || norm.contains("centrifuged") || norm.contains("ore")
                || norm.contains("dust") || norm.contains("clay")
                || norm.contains("sand") || norm.contains("gravel")
                || norm.contains("cobble") || norm.contains("log")
                || norm.contains("wood") || norm.contains("plank")
                || norm.contains("resin") || norm.contains("rubber")
                || norm.contains("slime") || norm.contains("flour")
                || norm.contains("dough") || norm.contains("wet")
                || norm.contains("netherrack") || norm.contains("cactus")
                || norm.contains("kelp") || norm.contains("meat")
                || norm.contains("pork") || norm.contains("beef")
                || norm.contains("chicken") || norm.contains("fish")
                || norm.contains("potato") || norm.contains("mushroom")) {
            return false;
        }
        return isUndesirableRecycleInputToken(norm, true);
    }

    private void collectCrossModCrowbarRecipes(RecipeIndexSnapshot snap, ItemKey target, List<RecipeStep> found) {
        Set<String> seenIds = new HashSet<>();
        for (RecipeStep r : found) seenIds.add(r.recipeId);
        // 若目标为铁路（Railcraft）撬棍，同时纳入 gregtech:gt.metatool.01@20（全部 GT 材质撬棍）
        if (!"gregtech:gt.metatool.01".equals(target.registryId) || target.meta != 20) {
            Item gtTool = GameData.getItemRegistry().getObject("gregtech:gt.metatool.01");
            if (gtTool != null) {
                List<RecipeStep> extra = new ArrayList<>();
                CraftingRecipeReader.collect(snap.craftByExact.get(exactKey(gtTool, 20)), extra);
                for (RecipeStep r : extra) {
                    if (seenIds.add(r.recipeId)) found.add(r);
                }
            }
        }
        // 同时纳入铁路（Railcraft）撬棍（铁/钢/神秘金属/虚空金属）
        for (String rcId : CROWBAR_FAMILY_REG_IDS) {
            if (rcId.equals(target.registryId)) continue;
            Item rcItem = GameData.getItemRegistry().getObject(rcId);
            if (rcItem != null) {
                List<RecipeStep> extra = new ArrayList<>();
                CraftingRecipeReader.collect(snap.craftByItem.get(rcItem), extra);
                for (RecipeStep r : extra) {
                    if (seenIds.add(r.recipeId)) found.add(r);
                }
            }
        }
    }

    /** 电路占位符和透镜可以按功能替换。具体型号的 GT 电路只有在原配方列出替代物时才能替换。 */
    public static boolean isGtOreExpandableInput(String regId, Collection<String> oreTags) {
        if (regId != null && regId.startsWith("dreamcraft:Circuit")) {
            return true;
        }
        if (oreTags != null) {
            for (String tag : oreTags) {
                if (tag != null && tag.startsWith("craftingLens")) return true;
            }
        }
        return false;
    }

    /**
     * 对齐 GT5U {@code RecipeMapBackend} 与 {@code GTOreDictUnificator.isInputStackEqual}
     * 对普通 {@code GTRecipe}（非 {@code GTRecipe_WithAlt} 显式矿辞槽）的输入物品匹配契约。
     *
     * <p>在 GTNH 2.9.0（{@code B:ignoreTinkerConstruct=true}）中，匠魂浇铸台产出的 {@code TConstruct:materials:15}（锌曜钢锭/Alumite Ingot）
     * 等非方块物品虽注册在 Forge {@code OreDictionary} 的 {@code ingotAlumite} 名下（会出现在 {@code GTOreDictUnificator.getOres} 中），
     * 但被 GT5U {@code OreDictRegistrationHandler.registerOre} 显式忽略，导致 {@code getAssociation(ore) == null} 且
     * {@code isInputStackEqual(ore, unifiedTarget) == false}，投入卷板机/锻造锤等任何 GT5U 机器均无法匹配配方。</p>
     */
    public static final class GtUnifiedInputPolicy {
        private GtUnifiedInputPolicy() {}

        /**
         * 判断候选矿辞物品能否被普通 GT5U 配方槽位接受：
         * 直接物品栈相等时无条件接受；否则必须同时具备一致的 GT 前缀材质关联且通过 {@code isInputStackEqual} 校验。
         */
        public static boolean isUnifiedCandidateAccepted(boolean directStackMatch,
                                                         boolean candidateHasMatchingGtAssociation,
                                                         boolean gtIsInputStackEqual) {
            if (directStackMatch) return true;
            return candidateHasMatchingGtAssociation && gtIsInputStackEqual;
        }
    }

    /**
     * 纯 Java 辅助方法：剥离直至首个 {@code ':'}（含冒号）的模组命名空间前缀
     * （例如 {@code "Railcraft:brick.abyssal"} -&gt; {@code "brick.abyssal"}）。
     */
    public static String stripModNamespace(String reg) {
        if (reg == null || reg.isEmpty()) return "";
        int colon = reg.indexOf(':');
        return colon >= 0 ? reg.substring(colon + 1) : reg;
    }

    /**
     * 面向回收配方子串检查的纯 Java 清洗器：
     * 剥离词元开头的 {@code <modid>:} 命名空间（避免 {@code "railcraft:*"} 被 {@code "rail"} 误杀），
     * 并遮罩包含加工件子串的安全原生词干（如区分 {@code "chestnut"} 板栗与 {@code "chest"} 箱子、
     * {@code "pumpkin"} 南瓜与 {@code "pump"} 泵、{@code "cellulose"} 纤维素与 {@code "cell"} 单元、
     * 以及 {@code "oredense"}/{@code "denseore"} 致密矿与 {@code "dense"} 致密板）。
     */
    public static String sanitizeForRecycleCheck(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.toLowerCase(Locale.ROOT);
        if (s.indexOf(':') >= 0) {
            StringBuilder sb = new StringBuilder(s.length());
            int i = 0;
            int n = s.length();
            while (i < n) {
                if (s.charAt(i) <= ' ') {
                    sb.append(s.charAt(i++));
                    continue;
                }
                int tokStart = i;
                int colonPos = -1;
                while (i < n && s.charAt(i) > ' ') {
                    if (s.charAt(i) == ':' && colonPos < 0) colonPos = i;
                    i++;
                }
                int copyStart = colonPos >= tokStart ? (colonPos + 1) : tokStart;
                sb.append(s, copyStart, i);
            }
            s = sb.toString();
        }
        boolean isDenseOreToken = s.contains("oredense") || s.contains("denseore")
                || (s.contains(" ore") && !s.contains("plate"));
        if (s.contains("railcraft")) s = s.replace("railcraft", "");
        if (s.contains("chestnut")) s = s.replace("chestnut", "");
        if (s.contains("pumpkin")) s = s.replace("pumpkin", "");
        if (s.contains("cellulose")) s = s.replace("cellulose", "");
        if (s.contains("oredense")) s = s.replace("oredense", "ore");
        if (s.contains("denseore")) s = s.replace("denseore", "ore");
        if (isDenseOreToken && s.contains("dense ")) s = s.replace("dense ", "");
        return s;
    }

    /** 识别已经加工过的 GT 零件，避免把它们当作原生材料回收。 */
    public static boolean isFabricatedGtPrefix(String prefixName) {
        if (prefixName == null || prefixName.isEmpty()) return false;
        String p = prefixName.toLowerCase(Locale.ROOT);
        if (PrimaryFeedstockAllowlistPolicy.isTerrainCompressedTag(p)) return false;
        return p.startsWith("plate") || p.equals("itemcasing") || p.equals("foil")
                || p.startsWith("stick") || p.equals("round") || p.equals("bolt")
                || p.equals("screw") || p.equals("ring") || p.startsWith("spring")
                || p.startsWith("wire") || p.startsWith("cable") || p.startsWith("pipe")
                || p.equals("rotor") || p.startsWith("gear") || p.equals("lens")
                || p.startsWith("cell") || p.startsWith("bucket") || p.equals("bottle")
                || p.startsWith("capsule") || p.startsWith("bullet")
                || p.startsWith("toolhead") || p.equals("turbineblade") || p.equals("electrode")
                || p.startsWith("tool") || p.startsWith("crafting") || p.equals("craft")
                || p.startsWith("frame") || p.startsWith("circuit") || p.equals("wrapcircuit")
                || p.equals("componentcircuit") || p.startsWith("blockcasing") || p.equals("sheetmetal")
                || p.equals("bars") || p.equals("bar") || p.equals("handlemallet")
                || p.equals("apiaryupgrade") || p.equals("mask") || p.startsWith("battery")
                || p.startsWith("machine") || p.startsWith("hull")
                || p.equals("compressed") || p.startsWith("ingothot")
                || p.startsWith("ingotdouble") || p.startsWith("ingottriple")
                || p.startsWith("ingotquadruple") || p.startsWith("ingotquintuple")
                || p.startsWith("ingotheavy");
    }

    /**
     * 针对代表原生/自然/矿物/建材原料的 GT5U {@link OrePrefixes} 与 Forge OreDict 前缀的纯通用分类器
     * （即使被 GT5U 标记为 RECYCLE=true，仍属于合法的正向粉碎加工；严格排除星系 compressedSteel 等航天压缩金属板与热锭/多重锭）。
     */
    public static boolean isRawOrNaturalPrefix(String prefixOrTag) {
        if (prefixOrTag == null || prefixOrTag.isEmpty()) return false;
        String p = prefixOrTag.toLowerCase(Locale.ROOT);
        if (PrimaryFeedstockAllowlistPolicy.isTerrainCompressedTag(p)) return true;
        if (isFabricatedGtPrefix(p)) return false;
        if (p.startsWith("compressed") && !p.startsWith("compressedfireclay")) return false;
        return p.startsWith("ore") || p.equals("rawore") || p.startsWith("rawore") || p.startsWith("crushed")
                || p.startsWith("dust") || p.startsWith("gem")
                || (p.startsWith("ingot") && PrimaryFeedstockAllowlistPolicy.isCleanSingleIngotTag(p))
                || p.startsWith("nugget") || p.startsWith("shard") || p.startsWith("clump")
                || p.startsWith("reduced") || p.startsWith("crystalline") || p.startsWith("cleangravel")
                || p.startsWith("dirtygravel") || p.startsWith("milled") || p.startsWith("crystal")
                || p.equals("pearl") || p.equals("enderpearl") || p.equals("powder")
                || p.startsWith("brick") || p.startsWith("clay")
                || p.startsWith("stone") || p.startsWith("cobble")
                || p.startsWith("sand") || p.equals("gravel")
                || p.equals("glass") || p.startsWith("blockglass") || p.startsWith("paneglass")
                || p.startsWith("log") || p.startsWith("plank") || p.startsWith("wood")
                || p.startsWith("slab") || p.startsWith("tree")
                || p.equals("obsidian") || p.equals("netherrack") || p.equals("soulsand")
                || p.equals("endstone") || p.equals("glowstone") || p.startsWith("quartz")
                || p.startsWith("coal") || p.equals("charcoal")
                || p.startsWith("crop") || p.startsWith("seed") || p.startsWith("food")
                || p.startsWith("plant") || p.startsWith("flower") || p.startsWith("listall")
                || p.equals("beans") || p.equals("comb") || p.equals("beecomb")
                || p.equals("blockwool") || p.equals("wool") || p.equals("paper")
                || p.equals("bone") || p.equals("rodblaze") || p.equals("stickblaze") || p.equals("reeds")
                || p.equals("sugarcane") || p.equals("wheat");
    }

    /** 无 OreDict 元数据时的原生/自然/建材词干纯可测回退分类器。 */
    public static boolean isLegitForwardCrushInput(String reg, int meta) {
        if (reg == null || reg.isEmpty()) return false;
        if ("gregtech:gt.blockmachines".equals(reg) || "gregtech:gt.metatool.01".equals(reg)
                || reg.startsWith("gregtech:gt.blockcasings") || reg.startsWith("gregtech:gt.blockframes")) {
            return false;
        }
        // 匠魂铸模和 GT 模头可重复使用，不能按普通建材粉碎。
        String regLower = reg.toLowerCase(Locale.ROOT);
        if ("tconstruct:metalpattern".equals(regLower) || "tconstruct:claypattern".equals(regLower)
                || "tconstruct:blankpattern".equals(regLower) || "tconstruct:pattern".equals(regLower)
                || ((regLower.startsWith("dreamcraft:") || regLower.contains("gtplusplus"))
                        && (regLower.contains("mold") || regLower.contains("shape")))) {
            return false;
        }
        // GT 元物品仅放行 < 12000 的基础矿粉/矿石/宝石/粒/单锭区间（显式排除 12000..16999 热锭与多重锭及 >=17000 加工件）
        if (("gregtech:gt.metaitem.01".equals(reg) || "gregtech:gt.metaitem.02".equals(reg)
                || "gregtech:gt.metaitem.03".equals(reg))) {
            return meta < 12000;
        }
        String path = sanitizeForRecycleCheck(stripModNamespace(reg));
        if (path.contains("machine") || path.contains("casing") || path.contains("frame")
                || path.contains("pipe") || path.contains("cable") || path.contains("wire")
                || path.contains("hatch") || path.contains("coil") || path.contains("chest")
                || path.contains("tank") || path.contains("door") || path.contains("rail")
                || path.contains("armor") || path.contains("tool") || path.contains("circuit")) {
            return false;
        }
        return path.contains("brick") || path.contains("clay") || path.contains("glass")
                || path.contains("stone") || path.contains("cobble") || path.contains("sand")
                || path.contains("gravel") || path.contains("obsidian") || path.contains("netherrack")
                || path.contains("quartz") || path.contains("glowstone") || path.contains("coal")
                || path.contains("bone") || path.contains("blaze_rod") || path.contains("wheat")
                || path.contains("reed") || path.contains("wool") || path.contains("log")
                || path.contains("plank") || path.contains("wood") || path.contains("paper")
                || path.contains("marble") || path.contains("basalt") || path.contains("granite")
                || path.contains("slate") || path.contains("concrete") || path.contains("terracotta")
                || path.contains("ceramic") || path.contains("porcelain") || path.contains("coke");
    }

    /**
     * 限制提取、冶炼和粉碎配方使用的原料。只允许明确识别的初级原材料进入这些路线，
     * 避免为了少量金属拆掉玩家已经做好的机器、模具或航天零件。
     */
    public static final class PrimaryFeedstockAllowlistPolicy {
        private PrimaryFeedstockAllowlistPolicy() {}

        /** 判断词元是否属于压缩地形原石块（如压缩圆石/泥土/沙子/沙砾/下界岩），严格区分于星系 {@code compressedSteel} 等航天压缩金属板。 */
        public static boolean isTerrainCompressedTag(String lowerTag) {
            if (lowerTag == null || lowerTag.isEmpty()) return false;
            return lowerTag.startsWith("compressedcobblestone")
                    || lowerTag.startsWith("compressedstone")
                    || lowerTag.startsWith("compresseddirt")
                    || lowerTag.startsWith("compressedgravel")
                    || lowerTag.startsWith("compressedsand")
                    || lowerTag.startsWith("compressednetherrack")
                    || lowerTag.startsWith("compressedendstone");
        }

        /** 判断 {@code ingot*} 矿辞或前缀是否属于干净的单倍普通锭（排除热锭、双重/三重/四重/五重锭、重型合金锭及砖块伪锭）。 */
        public static boolean isCleanSingleIngotTag(String lowerTag) {
            if (lowerTag == null || !lowerTag.startsWith("ingot")) return false;
            return !lowerTag.startsWith("ingothot")
                    && !lowerTag.startsWith("ingotdouble")
                    && !lowerTag.startsWith("ingottriple")
                    && !lowerTag.startsWith("ingotquadruple")
                    && !lowerTag.startsWith("ingotquintuple")
                    && !lowerTag.startsWith("ingotheavy");
        }

        /** 判断流体提取机产出流体是否需要启用正向熔融初级原料白名单校验。 */
        public static boolean isMoltenOrPolymerExtractorOutput(String fluidName) {
            if (fluidName == null || fluidName.isEmpty()) return false;
            String low = fluidName.toLowerCase(Locale.ROOT);
            return low.startsWith("molten.")
                    || isPolymerOrRubberFluidName(low)
                    || "ender".equals(low)
                    || "redstone".equals(low)
                    || "glowstone".equals(low);
        }

        /** 判断物品是否属于硬性禁止回炉熔融或粉碎回收的已知合成制品、模具、大型流体单元、火箭零件或压缩板。 */
        public static boolean isHardBlockedCraftedFeedstock(String reg, int meta, String gtPrefixName,
                                                            String unloc, String disp, String oreTagsSpaceSeparated) {
            String r = reg != null ? reg.toLowerCase(Locale.ROOT) : "";
            if (ItemKeyAdapter.isDedicatedFluidComponentKey(reg, meta, 1000)) {
                return true;
            }
            if (gtPrefixName != null && !gtPrefixName.isEmpty() && isFabricatedGtPrefix(gtPrefixName)) {
                return true;
            }
            if ("gregtech:gt.metaitem.01".equals(r) && meta >= 12000) {
                return true;
            }
            if (("gregtech:gt.metaitem.02".equals(r) || "gregtech:gt.metaitem.03".equals(r))
                    && meta >= 12000 && meta < 32000) {
                return true;
            }
            if ("galacticraftcore:item.basicitem".equals(r)) {
                // meta 2=原生硅, 3=铜锭, 4=锡锭, 5=铝锭；其余 0..1 太阳能模块、6..11 航天压缩金属板及 12..19 晶圆/频段模块一律禁熔禁磨。
                return meta < 2 || meta > 5;
            }
            if ("galacticraftcore:item.meteoricironingot".equals(r) && meta != 0) {
                // meta 1 为压缩陨铁板（compressedMeteoricIron）
                return true;
            }
            if ("galacticraftmars:item.null".equals(r) && meta != 0 && meta != 2) {
                // meta 0=未加工戴斯(rawDesh), meta 2=戴斯锭(ingotDesh)；其余戴斯杆/T2重型装甲板/压缩戴斯板一律禁熔禁磨。
                return true;
            }
            if ((r.startsWith("galacticraft") || r.startsWith("galaxyspace:") || r.startsWith("extraplanets:"))
                    && !("galacticraftcore:item.meteoricironraw".equals(r)
                            || "galacticraftcore:item.meteoricironingot".equals(r)
                            || "galacticraftcore:item.basicitem".equals(r)
                            || "galacticraftmars:item.null".equals(r)
                            || r.contains(":tile.moonblock")
                            || r.contains(":tile.mars")
                            || r.contains("ore"))) {
                return true;
            }
            if (r.startsWith("opencomputers:") || "ic2:blockminingpipe".equals(r) || "forestry:engine".equals(r)) {
                return true;
            }
            String combined = (stripModNamespace(r)
                    + " " + (unloc != null ? unloc : "")
                    + " " + (disp != null ? disp : "")
                    + " " + (oreTagsSpaceSeparated != null ? oreTagsSpaceSeparated : "")).toLowerCase(Locale.ROOT);
            return isUndesirableGtRecycleInput(reg, meta, combined, true);
        }

        /** 判断流体提取机产出 {@code molten.*} 时输入物品是否属于白名单允许的初级原材料（未列名一律返回 {@code false}）。 */
        public static boolean isAllowedMoltenExtractorFeedstock(String reg, int meta, String gtPrefixName,
                                                                String oreTagsSpaceSeparated, String unloc,
                                                                String disp, String outFluidName) {
            String r = reg != null ? reg.toLowerCase(Locale.ROOT) : "";
            if ("minecraft:blaze_rod".equals(r) || "minecraft:blaze_powder".equals(r)) {
                return !isPolymerOrRubberFluidName(outFluidName);
            }
            if (isHardBlockedCraftedFeedstock(reg, meta, gtPrefixName, unloc, disp, oreTagsSpaceSeparated)) {
                return false;
            }
            if (isPolymerOrRubberFluidName(outFluidName)) {
                if (isCleanPolymerMeltFeedstock(gtPrefixName, oreTagsSpaceSeparated)) {
                    return true;
                }
                return "ic2:itemharz".equals(r)
                        || "forestry:beeswax".equals(r)
                        || "forestry:refractorywax".equals(r)
                        || r.contains("paraffin")
                        || r.contains("plasticball");
            }
            return matchesPrimarySolidFeedstockAllowlist(r, meta, gtPrefixName, oreTagsSpaceSeparated, unloc, disp, false);
        }

        /** 判断研磨机或电弧炉产出基础金属粉/锭/粒时输入物品是否属于白名单允许的初级原材料（未列名一律返回 {@code false}）。 */
        public static boolean isAllowedMetalMaceratorOrArcFeedstock(String reg, int meta, String gtPrefixName,
                                                                    String oreTagsSpaceSeparated, String unloc,
                                                                    String disp) {
            String r = reg != null ? reg.toLowerCase(Locale.ROOT) : "";
            if (isHardBlockedCraftedFeedstock(reg, meta, gtPrefixName, unloc, disp, oreTagsSpaceSeparated)) {
                return false;
            }
            if ("minecraft:brick".equals(r) || "minecraft:brick_block".equals(r)
                    || "minecraft:clay".equals(r) || "minecraft:clay_ball".equals(r)
                    || "minecraft:sand".equals(r) || "minecraft:cobblestone".equals(r)
                    || "minecraft:stone".equals(r) || r.startsWith("railcraft:brick.")) {
                return true;
            }
            return matchesPrimarySolidFeedstockAllowlist(r, meta, gtPrefixName, oreTagsSpaceSeparated, unloc, disp, true);
        }

        /** 判断匠魂冶炼炉能否把该物品作为初级熔融原料。 */
        public static boolean isAllowedSmelteryMeltFeedstock(String reg, int meta, String unloc,
                                                             String disp, String oreTagsSpaceSeparated) {
            String r = reg != null ? reg.toLowerCase(Locale.ROOT) : "";
            if (isHardBlockedCraftedFeedstock(reg, meta, null, unloc, disp, oreTagsSpaceSeparated)) {
                return false;
            }
            if ("minecraft:cobblestone".equals(r) || "minecraft:stone".equals(r)
                    || "minecraft:gravel".equals(r) || "minecraft:clay".equals(r)
                    || "minecraft:clay_ball".equals(r) || "minecraft:hardened_clay".equals(r)
                    || "minecraft:stained_hardened_clay".equals(r) || "minecraft:slime_ball".equals(r)
                    || "minecraft:rotten_flesh".equals(r) || "tconstruct:craftedsoil".equals(r)
                    || "tconstruct:smeltery".equals(r) || "tconstruct:searedblock".equals(r)
                    || "tconstruct:strangefood".equals(r)
                    || ("tconstruct:materials".equals(r) && (meta == 2 || meta == 36))) {
                return true;
            }
            if (oreTagsSpaceSeparated != null && !oreTagsSpaceSeparated.isEmpty()) {
                for (String tok : oreTagsSpaceSeparated.split("\\s+")) {
                    if (tok.isEmpty()) continue;
                    String low = tok.toLowerCase(Locale.ROOT);
                    if ("cobblestone".equals(low) || "stone".equals(low) || "gravel".equals(low)
                            || "itemclay".equals(low) || "blockclay".equals(low)
                            || "blockseared".equals(low) || "ingotbrickseared".equals(low)
                            || "slimeball".equals(low) || isTerrainCompressedTag(low)) {
                        return true;
                    }
                }
            }
            return matchesPrimarySolidFeedstockAllowlist(r, meta, null, oreTagsSpaceSeparated, unloc, disp, false);
        }

        private static boolean matchesPrimarySolidFeedstockAllowlist(String regLower, int meta, String gtPrefixName,
                                                                     String oreTagsSpaceSeparated, String unloc,
                                                                     String disp, boolean allowBrickIngot) {
            // 1. 权威 GT5U OrePrefixes 正向初级形态核验
            if (gtPrefixName != null && !gtPrefixName.isEmpty()) {
                String p = gtPrefixName.toLowerCase(Locale.ROOT);
                if ("ingot".equals(p)
                        || "dust".equals(p) || "dustsmall".equals(p) || "dusttiny".equals(p)
                        || "dustimpure".equals(p) || "dustpure".equals(p)
                        || "nugget".equals(p) || "block".equals(p) || "blockglass".equals(p)
                        || p.startsWith("ore") || "rawore".equals(p)
                        || "crushed".equals(p) || "crushedpurified".equals(p) || "crushedcentrifuged".equals(p)
                        || p.startsWith("gem") || "crystal".equals(p) || "shard".equals(p)
                        || "clump".equals(p) || "reduced".equals(p) || "crystalline".equals(p)
                        || "cleangravel".equals(p) || "dirtygravel".equals(p) || "milled".equals(p)) {
                    return true;
                }
            }
            // 2. Forge OreDictionary 精确前缀正向白名单核验
            if (oreTagsSpaceSeparated != null && !oreTagsSpaceSeparated.isEmpty()) {
                for (String tok : oreTagsSpaceSeparated.split("\\s+")) {
                    if (tok.isEmpty()) continue;
                    String low = tok.toLowerCase(Locale.ROOT);
                    if (isCleanSingleIngotTag(low) && (allowBrickIngot || !low.startsWith("ingotbrick"))) {
                        return true;
                    }
                    if (low.startsWith("dust") || low.startsWith("nugget")
                            || low.startsWith("ore") || low.startsWith("rawore")
                            || low.startsWith("crushed") || low.startsWith("gem")
                            || low.startsWith("crystal") || low.startsWith("shard")
                            || low.startsWith("clump") || low.startsWith("reduced")
                            || low.startsWith("crystalline") || low.startsWith("cleangravel")
                            || low.startsWith("dirtygravel")
                            || "sand".equals(low) || "glass".equals(low) || "obsidian".equals(low)
                            || "glowstone".equals(low) || "enderpearl".equals(low)
                            || "rodblaze".equals(low) || "stickblaze".equals(low)
                            || "slimeball".equals(low)) {
                        return true;
                    }
                    if (low.startsWith("block")
                            && !low.startsWith("blockmachine") && !low.startsWith("blockcasing")
                            && !low.startsWith("blockframe") && !low.startsWith("blockcable")
                            && !low.startsWith("blockpipe") && !low.startsWith("blockchest")
                            && !low.startsWith("blocktank") && !low.startsWith("blockmining")) {
                        return true;
                    }
                }
            }
            // 3. 原版与 GT/星系无矿辞环境下的确定性初级原料注册名白名单
            if (("gregtech:gt.metaitem.01".equals(regLower)
                    || "gregtech:gt.metaitem.02".equals(regLower)
                    || "gregtech:gt.metaitem.03".equals(regLower)) && meta < 12000) {
                return true;
            }
            if ("gregtech:gt.metaitem.03".equals(regLower) && meta >= 32000) {
                String d = ((unloc != null ? unloc : "") + " " + (disp != null ? disp : "")).toLowerCase(Locale.ROOT);
                if (d.contains("crystal") || d.contains("晶体") || d.contains("boule") || d.contains("单晶")) {
                    return true;
                }
            }
            if ("galacticraftcore:item.meteoricironraw".equals(regLower)
                    || ("galacticraftcore:item.meteoricironingot".equals(regLower) && meta == 0)
                    || ("galacticraftcore:item.basicitem".equals(regLower) && meta >= 2 && meta <= 5)
                    || ("galacticraftmars:item.null".equals(regLower) && (meta == 0 || meta == 2))) {
                return true;
            }
            return "minecraft:iron_ingot".equals(regLower)
                    || "minecraft:gold_ingot".equals(regLower)
                    || "minecraft:gold_nugget".equals(regLower)
                    || "minecraft:iron_block".equals(regLower)
                    || "minecraft:gold_block".equals(regLower)
                    || "minecraft:redstone".equals(regLower)
                    || "minecraft:redstone_block".equals(regLower)
                    || "minecraft:glowstone_dust".equals(regLower)
                    || "minecraft:glowstone".equals(regLower)
                    || "minecraft:glass".equals(regLower)
                    || "minecraft:stained_glass".equals(regLower)
                    || "minecraft:sand".equals(regLower)
                    || "minecraft:obsidian".equals(regLower)
                    || "minecraft:ender_pearl".equals(regLower)
                    || "minecraft:blaze_rod".equals(regLower)
                    || "minecraft:blaze_powder".equals(regLower)
                    || "minecraft:quartz".equals(regLower)
                    || "minecraft:quartz_block".equals(regLower)
                    || "minecraft:diamond".equals(regLower)
                    || "minecraft:diamond_block".equals(regLower)
                    || "minecraft:emerald".equals(regLower)
                    || "minecraft:emerald_block".equals(regLower)
                    || "minecraft:lapis_block".equals(regLower)
                    || "minecraft:coal".equals(regLower)
                    || "minecraft:coal_block".equals(regLower)
                    || "minecraft:ice".equals(regLower)
                    || "minecraft:packed_ice".equals(regLower)
                    || "minecraft:snow".equals(regLower)
                    || "minecraft:snowball".equals(regLower);
        }
    }

    /** 识别 GT5U 中熔融橡胶/聚合物流体名称的纯可测辅助方法。 */
    public static boolean isPolymerOrRubberFluidName(String fluidName) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        String low = fluidName.toLowerCase(Locale.ROOT);
        return low.contains("plastic") || low.contains("polyethylene") || low.contains("ptfe")
                || low.contains("polytetrafluoroethylene") || low.contains("epoxy")
                || low.contains("polybenzimidazole") || low.contains("silicone") || low.contains("rubber");
    }

    /**
     * 纯可测辅助方法：允许干净的聚合物/橡胶浆（{@code dust*}）与橡胶锭/棒（{@code ingot*}）
     * 在 {@code gt.recipe.fluidextractor} 中熔化（例如 LV 橡胶棒 -> 熔融橡胶 -> 流体固化机制作橡胶环/橡胶片），
     * 同时拦截聚合物方块、板材/薄片、环、管道和线缆的回熔。
     */
    public static boolean isCleanPolymerMeltFeedstock(String gtPrefixName, String oreTagsSpaceSeparated) {
        if (gtPrefixName != null && !gtPrefixName.isEmpty()) {
            return "dust".equals(gtPrefixName) || "dustSmall".equals(gtPrefixName)
                    || "dustTiny".equals(gtPrefixName) || "ingot".equals(gtPrefixName);
        }
        if (oreTagsSpaceSeparated == null || oreTagsSpaceSeparated.isEmpty()) return false;
        for (String tok : oreTagsSpaceSeparated.split("\\s+")) {
            if (tok.isEmpty()) continue;
            if (tok.startsWith("dust") || (tok.startsWith("ingot") && !tok.startsWith("ingotHot"))
                    || "itemRawRubber".equalsIgnoreCase(tok)) {
                return true;
            }
        }
        return false;
    }

    /** 区分可供加工的原料和需要保留的零件。粉碎、提取与重熔各自有不同的输入限制。 */
    public static boolean isUndesirableGtRecycleInput(String reg, int meta, String combinedLower, boolean isArcOrRemelt) {
        if (reg != null) {
            if ("gregtech:gt.blockmachines".equals(reg)
                    || "gregtech:gt.metatool.01".equals(reg)
                    || reg.startsWith("gregtech:gt.blockcasings")
                    || reg.startsWith("gregtech:gt.blockframes")) {
                return true;
            }
            String regLower = reg.toLowerCase(Locale.ROOT);
            // 先用注册名排除可重复使用的铸模和模头，避免受当前游戏语言影响。
            if ("tconstruct:metalpattern".equals(regLower)
                    || "tconstruct:claypattern".equals(regLower)
                    || "tconstruct:blankpattern".equals(regLower)
                    || "tconstruct:pattern".equals(regLower)
                    || ((regLower.startsWith("dreamcraft:") || regLower.contains("gtplusplus"))
                            && (regLower.contains("mold") || regLower.contains("shape")))
                    || ("appliedenergistics2:item.itemmultimaterial".equals(regLower) && meta >= 13 && meta <= 21)) {
                return true;
            }
            // gregtech:gt.metaitem.01 元数据精确硬守卫（完全与中英文本地化无关）：
            // - 12000..16999：高炉热锭与双重/三重/四重/五重锭
            // - 17000..31999：板、外壳、导线、齿轮、转子、杆、弹簧、扇叶、螺栓、螺丝、环、箔、单元
            // - 32300..32766：全部模具/模头（32300..32399）、电路板与大型金属流体单元（32400..32420）、重型合金锭（32462..32464）、覆盖板、马达、泵、活塞、机械臂、传感器、电路与电池
            if ("gregtech:gt.metaitem.01".equals(reg)
                    && ((meta >= 12000 && meta < 32000)
                            || (meta >= 32300 && meta <= 32766))) {
                return true;
            }
            // 对 gt.metaitem.02 / 03 仅屏蔽 17000..31999（保留 gt.metaitem.03@32190 砷化镓晶体等正向晶圆原料）
            if (("gregtech:gt.metaitem.02".equals(reg) || "gregtech:gt.metaitem.03".equals(reg))
                    && meta >= 17000 && meta < 32000) {
                return true;
            }
        }
        if (combinedLower != null) {
            // 补充模头、铸模、铸形、空模板、压印模板与高阶机器组件的中文名称拦截兜底
            if (combinedLower.contains("活塞") || combinedLower.contains("马达")
                    || combinedLower.contains("机械臂") || combinedLower.contains("传送带")
                    || combinedLower.contains("电动泵") || combinedLower.contains("电路")
                    || combinedLower.contains("模具") || combinedLower.contains("模头")
                    || combinedLower.contains("铸模") || combinedLower.contains("铸件")
                    || combinedLower.contains("铸形") || combinedLower.contains("空模板")
                    || combinedLower.contains("压印模板") || combinedLower.contains("透镜")
                    || combinedLower.contains("机械壳") || combinedLower.contains("传感器")
                    || combinedLower.contains("发射器") || combinedLower.contains("力场发生器")
                    || combinedLower.contains("电池") || combinedLower.contains("涡轮扇叶")
                    || combinedLower.contains("转子") || combinedLower.contains("车床")
                    || combinedLower.contains("研磨机") || combinedLower.contains("压缩机")
                    || combinedLower.contains("锻造锤") || combinedLower.contains("组装机")
                    || combinedLower.contains("合金炉") || combinedLower.contains("蒸馏")
                    || combinedLower.contains("锅炉") || combinedLower.contains("线圈")
                    || combinedLower.contains("框架") || combinedLower.contains("总线")
                    || combinedLower.contains("能源仓") || combinedLower.contains("维护仓")
                    || combinedLower.contains("火箭") || combinedLower.contains("尾鳍")
                    || combinedLower.contains("尾翼") || combinedLower.contains("鼻锥")
                    || combinedLower.contains("锥体") || combinedLower.contains("装甲板")
                    || combinedLower.contains("航天") || combinedLower.contains("燃料罐")
                    || combinedLower.contains("空油箱") || combinedLower.contains("气缸")
                    || combinedLower.contains("着陆器") || combinedLower.contains("登陆舱")
                    || combinedLower.contains("电动引擎") || combinedLower.contains("采矿管道")
                    || combinedLower.contains("流体单元") || combinedLower.contains("烧瓶")) {
                return true;
            }
        }
        String merged = stripModNamespace(reg) + " " + (combinedLower != null ? combinedLower : "");
        return isUndesirableRecycleInputToken(merged, isArcOrRemelt);
    }

    /**
     * 纯词元分类器（无需 Minecraft 运行时即可进行单元测试）：为流体提取机 / 研磨机 / 电弧炉
     * 区分加工/回收类零件与干净的原生原料（锭、粉、块、沙子、玻璃、木头、煤炭）。
     */
    public static boolean isUndesirableRecycleInputToken(String combinedLower, boolean isArcFurnace) {
        if (combinedLower == null || combinedLower.isEmpty()) return false;
        combinedLower = sanitizeForRecycleCheck(combinedLower);
        if (combinedLower.isEmpty()) return false;
        if (combinedLower.contains("superdense") || combinedLower.contains("dense")
                || combinedLower.contains("diode") || combinedLower.contains("hull")
                || combinedLower.contains("casing") || combinedLower.contains("pipe")
                || combinedLower.contains("rocket") || combinedLower.contains("nosecone")
                || combinedLower.contains("heavyplating") || combinedLower.contains("canister")
                || combinedLower.contains("modulelander") || combinedLower.contains("volumetric_flask")
                || combinedLower.contains("compressedsteel") || combinedLower.contains("compressediron")
                || combinedLower.contains("compressedaluminium") || combinedLower.contains("compressedaluminum")
                || combinedLower.contains("compressedbronze") || combinedLower.contains("compressedcopper")
                || combinedLower.contains("compressedtin") || combinedLower.contains("compressedtitanium")
                || combinedLower.contains("compressedmeteoriciron") || combinedLower.contains("compresseddesh")
                || combinedLower.contains("sdhc") || combinedLower.contains("forestry:engine")
                || combinedLower.contains("pipemedium") || combinedLower.contains("pipesmall")
                || combinedLower.contains("pipelarge") || combinedLower.contains("pipehuge")
                || combinedLower.contains("pipetiny")
                || combinedLower.contains("turbine") || combinedLower.contains("rotor")
                || combinedLower.contains("gear") || combinedLower.contains("bolt")
                || combinedLower.contains("screw") || combinedLower.contains(" ring")
                || combinedLower.contains("spring") || combinedLower.contains("foil")
                || combinedLower.contains(" wire") || combinedLower.contains("wiregt") || combinedLower.contains("wirefine")
                || combinedLower.contains("cable")
                || combinedLower.contains("framegt") || combinedLower.contains("frame")
                || combinedLower.contains("wrap")
                || combinedLower.contains("l.e.s.u") || combinedLower.contains("machine")
                || combinedLower.contains("blockmachines")
                || combinedLower.contains("mold") || combinedLower.contains("shape")
                || combinedLower.contains("lens") || combinedLower.contains("circuit")
                || combinedLower.contains("processor") || combinedLower.contains("workstation")
                || combinedLower.contains("mainframe") || combinedLower.contains("metatool")
                || combinedLower.contains("hammer") || combinedLower.contains("wrench")
                || combinedLower.contains("wirecutter") || combinedLower.contains("crowbar")
                || combinedLower.contains("chisel") || combinedLower.contains("凿子")
                || combinedLower.contains("shears") || combinedLower.contains("flint_and_steel")
                || combinedLower.contains("cell") || combinedLower.contains("bucket")
                || combinedLower.contains("craftingtool")
                || combinedLower.contains("armor") || combinedLower.contains("helmet")
                || combinedLower.contains("chestplate") || combinedLower.contains("leggings")
                || combinedLower.contains("boots") || combinedLower.contains("sword")
                || combinedLower.contains("pickaxe") || combinedLower.contains("shovel")
                || combinedLower.contains("hatchet") || combinedLower.contains("hoe")
                || combinedLower.contains("door") || combinedLower.contains("rail")
                || combinedLower.contains("minecart") || combinedLower.contains("cauldron")
                || combinedLower.contains("anvil") || combinedLower.contains("hopper")
                || combinedLower.contains("iron_bars") || combinedLower.contains("piston")
                || combinedLower.contains("hatch") || combinedLower.contains("coil")
                || combinedLower.contains("buzzsaw") || combinedLower.contains("chainsaw")
                || combinedLower.contains("drill") || combinedLower.contains("motor")
                || combinedLower.contains("pump") || combinedLower.contains("conveyor")
                || combinedLower.contains("sensor") || combinedLower.contains("emitter")
                || combinedLower.contains("robot") || combinedLower.contains("battery")
                || combinedLower.contains("chest") || combinedLower.contains("tank")) {
            return true;
        }
        if (isArcFurnace) {
            // 电弧炉和等离子电弧炉也会回收板材、杆和管道，这里要跳过这些路线。
            return combinedLower.contains("plate") || combinedLower.contains("stick")
                    || combinedLower.contains("rod") || combinedLower.contains("pipe");
        }
        return false;
    }

    /**
     * 为全部替代项计算签名，避免只比较前几个候选物品而合并不同的材料。
     */
    public static String ingredientSignature(IngredientSpec spec) {
        if (spec == null || spec.alternatives.isEmpty()) return "";
        int size = spec.alternatives.size();
        if (size <= 6) {
            StringBuilder sb = new StringBuilder(size * 24);
            for (int i = 0; i < size; i++) {
                sb.append(spec.alternatives.get(i).canonicalKey()).append('|');
            }
            return sb.toString();
        }
        long fnv = 0xcbf29ce484222325L;
        long poly = 17L;
        for (int i = 0; i < size; i++) {
            String ck = spec.alternatives.get(i).canonicalKey();
            for (int c = 0; c < ck.length(); c++) {
                char ch = ck.charAt(c);
                fnv = (fnv ^ ch) * 0x100000001b3L;
                poly = poly * 1315423911L + ch;
            }
            fnv = (fnv ^ '|') * 0x100000001b3L;
            poly = poly * 31L + i;
        }
        return size + ":" + spec.alternatives.get(0).canonicalKey()
                + ":" + Long.toHexString(fnv) + ":" + Long.toHexString(poly);
    }

    /**
     * 纯 Java 检查：判断有序合成格中的所有非空项是否均落在左上角 2x2 背包合成区（{@code row <= 1 && col <= 1}）内，
     * 使前期 {@code ShapedUniversalRecipe} 2x2 配方无需 3x3 工作台即可徒手合成。
     */
    public static boolean fitsTopLeft2x2Grid(int width, int height, Object[] rawInputs) {
        if (width <= 0 || height <= 0) return false;
        if (width <= 2 && height <= 2) return true;
        if (rawInputs == null || rawInputs.length == 0) return false;
        boolean anyNonEmpty = false;
        for (int pos = 0; pos < rawInputs.length; pos++) {
            Object o = rawInputs[pos];
            if (o == null || (o instanceof Collection && ((Collection<?>) o).isEmpty())) {
                continue;
            }
            anyNonEmpty = true;
            int r = pos / width;
            int c = pos % width;
            if (r > 1 || c > 1) return false;
        }
        return anyNonEmpty;
    }

    public boolean hasCachedReachabilityFor(Map<ItemKey, Integer> initialStock, List<WorldStation> availableStations) {
        if (initialStock == null || initialStock.isEmpty()) return true;
        RecipeIndexSnapshot snap = indexSnapshot;
        return snap != null && snap.reachResultCache.containsKey(buildReachabilityCacheKey(initialStock, availableStations));
    }

    /**
     * 针对给定的不可变库存与工作站快照触发 Horn-SAT 可达性闭包的后台预计算，
     * 使后续规划请求（合成 / 匠魂 / AI）能够以 0ms 直接命中热缓存。
     */
    public void warmReachabilityAsync(Map<ItemKey, Integer> stockSnapshot, List<WorldStation> stationsSnapshot) {
        if (stockSnapshot == null || stockSnapshot.isEmpty()) return;
        if (hasCachedReachabilityFor(stockSnapshot, stationsSnapshot)) return;
        final Map<ItemKey, Integer> stockCopy = new LinkedHashMap<>(stockSnapshot);
        final List<WorldStation> stationsCopy = stationsSnapshot != null
                ? new ArrayList<>(stationsSnapshot) : Collections.emptyList();
        ClientWarmupManager.runWorldAsync("warmup:reachability", () -> computeReachability(stockCopy, stationsCopy));
    }

    @Override
    public RefillRoutes refillRoutes() {
        return ensureIndexedSnapshot().refills;
    }

    /** 仅用于估计采集难度。其他维度的矿仍可用现货、指定配方或作为唯一来源。 */
    private static Set<String> overworldOres() {
        if (!GtMachineInspector.isGregTechLoaded()) return Collections.emptySet();
        Set<String> tags = new HashSet<>();
        for (WorldgenGTOreLayer layer : WorldgenGTOreLayer.sList) {
            if (layer == null || layer.getWeight() <= 0 || !layer.canGenerateIn("Overworld")) continue;
            for (IOreMaterial material : new IOreMaterial[]{layer.mPrimary, layer.mSecondary, layer.mBetween, layer.mSporadic}) {
                if (material != null) tags.add("rawOre" + material.getInternalName());
            }
        }
        return tags;
    }

    /** 只用常见采集物和现货正推，未登记生产配方的卡片和容器不会凭空变成原料。 */
    @Override
    public ReachabilityMap computeMaterialReachability(Map<ItemKey, Integer> stock, List<WorldStation> stations) {
        RecipeIndexSnapshot snap = ensureIndexedSnapshot();
        Map<ItemKey, Integer> inputs = snap.gatherableInputs;
        if (inputs == null) {
            inputs = new LinkedHashMap<>();
            ProductionPlanner.ForwardWavePolicy.addWorldMaterials(inputs);
            // 只在缺料比较中假设可以补充锅炉蒸汽。这里的种子不写入实际库存和执行可达图。
            inputs.put(ItemKey.fluid("steam"), Integer.MAX_VALUE);
            Set<String> commonOres = overworldOres();
            for (String tag : OreDictionary.getOreNames()) {
                if (!tag.startsWith("rawOre") || (!commonOres.isEmpty() && !commonOres.contains(tag))) continue;
                for (ItemStack stack : OreDictionary.getOres(tag)) {
                    ItemKey key = ItemKeyAdapter.fromStack(stack);
                    if (key != null) inputs.put(key, 1);
                }
            }
            snap.gatherableInputs = Collections.unmodifiableMap(inputs);
        }
        Map<ItemKey, Integer> seeds = new LinkedHashMap<>(inputs);
        stock.forEach((key, count) -> {
            if (key != null && count != null && count > 0) seeds.putIfAbsent(key, count);
        });
        return computeReachability(seeds, stations);
    }

    @Override
    public ReachabilityMap computeReachability(Map<ItemKey, Integer> initialStock, List<WorldStation> availableStations) {
        RecipeIndexSnapshot snap = ensureIndexedSnapshot();
        if (initialStock == null) initialStock = Collections.emptyMap();
        if (initialStock.isEmpty() && ProductionLineRecipeBridge.activeLines().isEmpty()) {
            return new ReachabilityMap(Collections.emptyMap(), Collections.emptyMap());
        }
        String graphSig = buildGraphSignature(availableStations);
        String reachCacheKey = buildStockSignature(initialStock) + "|" + graphSig;
        ReachabilityMap cachedMap = snap.reachResultCache.get(reachCacheKey);
        if (cachedMap != null) {
            return cachedMap;
        }

        CompiledReachabilityGraph graph = getOrCompileReachabilityGraph(snap, availableStations, graphSig);
        long tProp0 = System.nanoTime();
        ReachabilityMap result = graph.propagate(initialStock);
        long propUs = (System.nanoTime() - tProp0) / 1000L;
        GtnhRtsMod.LOG.debug("Horn-SAT stock reachability propagated in {}us ({} reachable across {} rules).",
                propUs, result.size(), graph.ruleCount());
        putReachabilityCache(snap, reachCacheKey, result);
        return result;
    }

    private void putReachabilityCache(RecipeIndexSnapshot snap, String key, ReachabilityMap map) {
        synchronized (snap.reachResultOrder) {
            if (snap.reachResultCache.containsKey(key)) {
                snap.reachResultOrder.remove(key);
            } else if (snap.reachResultOrder.size() >= MAX_REACH_CACHE_ENTRIES) {
                String oldest = snap.reachResultOrder.pollFirst();
                if (oldest != null) {
                    snap.reachResultCache.remove(oldest);
                }
            }
            snap.reachResultCache.put(key, map);
            snap.reachResultOrder.addLast(key);
        }
    }

    private CompiledReachabilityGraph getOrCompileReachabilityGraph(RecipeIndexSnapshot snap,
                                                                    List<WorldStation> availableStations,
                                                                    String graphSig) {
        synchronized (snap.graphs) {
            CompiledReachabilityGraph cached = snap.graphs.get(graphSig);
            if (cached != null) return cached;
        }
        // 编译不持有缓存锁，避免主线程清理缓存时被后台计算阻塞。
        long t0 = System.currentTimeMillis();
        CompiledReachabilityGraph built = compileReachabilityGraph(snap, availableStations, graphSig);
        synchronized (snap.graphs) {
            if (snap.graphs.size() >= 3 && !snap.graphs.containsKey(graphSig)) {
                snap.graphs.remove(snap.graphs.keySet().iterator().next());
            }
            snap.graphs.put(graphSig, built);
            long elapsed = System.currentTimeMillis() - t0;
            GtnhRtsMod.LOG.info("Compiled Horn-SAT reachability graph in {}ms ({} tokens, {} rules).",
                    elapsed, built.tokenCount(), built.ruleCount());
            ClientWarmupManager.logPerf("reachability-compile", elapsed,
                    "tokens=" + built.tokenCount() + ", rules=" + built.ruleCount());
            return built;
        }
    }

    private CompiledReachabilityGraph compileReachabilityGraph(RecipeIndexSnapshot snap,
                                                               List<WorldStation> availableStations,
                                                               String graphSig) {
        GraphBuilder builder = new GraphBuilder();
        Map<Item, String> itemRegCache = new IdentityHashMap<>(2048);

        boolean hasFurnace = false;
        boolean hasCraftingTable = false;
        boolean hasNasaT1 = false;
        boolean hasTicStencil = false;
        boolean hasTicPartBuilder = false;
        // 记录是否存在匠魂工具站与工具锻造台站点，以启用裸匠魂工具（ToolCore）组装可达性规则
        boolean hasTicToolStation = false;
        boolean hasTicToolForge = false;
        boolean hasTicSmeltery = false;
        boolean hasTicCastingTable = false;
        boolean hasTicCastingBasin = false;
        if (availableStations != null) {
            for (WorldStation s : availableStations) {
                if (s == null) continue;
                if (s.supportsMachine("vanilla:furnace", 0, 0, false)) hasFurnace = true;
                if (s.type == StationType.CRAFTING_STATION) hasCraftingTable = true;
                if (s.supportsMachine(NasaTier1Layout.MACHINE_ID, 0)) hasNasaT1 = true;
                if (s.type == StationType.TIC_STENCIL_TABLE) hasTicStencil = true;
                if (s.type == StationType.TIC_PART_BUILDER) hasTicPartBuilder = true;
                if (s.type == StationType.TIC_TOOL_STATION) hasTicToolStation = true;
                if (s.type == StationType.TIC_TOOL_FORGE) {
                    // 工具锻造台向下兼容全部工具站 2..3 部件组装配方，同时解锁 4 部件重型工具
                    hasTicToolForge = true;
                    hasTicToolStation = true;
                }
                if (s.type == StationType.TIC_SMELTERY) hasTicSmeltery = true;
                if (s.type == StationType.TIC_CASTING_TABLE) hasTicCastingTable = true;
                if (s.type == StationType.TIC_CASTING_BASIN) hasTicCastingBasin = true;
            }
        }

        // 1. 加入至少匹配一台已放置工作站的 GT5U 机器配方规则
        // 同时记录是否存在可用流体装罐机，以及所有单流体输出槽在线 GT5u 机器可直接产出的流体集合（供下方 3d-储罐直灌规则使用）
        for (RecipeStep step : snap.environmental) {
            if (anyStationCanRun(availableStations, step.machineId, step.minTier, 0, false,
                    step.requiredCircuit, 0, 0, 1, 1)) {
                int[] inputs = step.inputs.get(0).alternatives.stream().mapToInt(k -> builder.intern(k.canonicalKey())).toArray();
                builder.addRule(List.of(inputs), List.of(builder.intern(step.primaryOutput.canonicalKey())));
            }
        }
        if (availableStations != null && availableStations.stream().anyMatch(s -> s != null && s.type == StationType.ENDER_IO)) {
            for (var steps : snap.enderIo.values()) for (var step : steps) {
                if (!anyStationCanRun(availableStations, step.machineId, 0, 0, false, -1,
                        0, 0, step.inputs.size(), step.extraOutputs.size() + 1)) continue;
                List<int[]> ingredients = new ArrayList<>();
                for (var input : step.inputs) {
                    ingredients.add(input.alternatives.stream().mapToInt(k -> builder.intern(k.canonicalKey())).toArray());
                }
                builder.addRule(ingredients, List.of(builder.intern(step.primaryOutput.canonicalKey())));
            }
        }
        boolean hasFluidCanner = anyStationCanRun(availableStations, CANNER_MAP, 1, 0, false, -1, 1, 0, 1, 1);
        Set<String> tankProducedFluids = new HashSet<>();
        if (GtMachineInspector.isGregTechLoaded() && availableStations != null && !availableStations.isEmpty()) {
            try {
                for (RecipeMap<?> map : RecipeMap.ALL_RECIPE_MAPS.values()) {
                    if (map == null || map.unlocalizedName == null || GtRecipeReader.skipsMap(map.unlocalizedName)) continue;
                    String mapName = map.unlocalizedName;
                    boolean anyStationSupportsMap = false;
                    for (WorldStation s : availableStations) {
                        if (s != null && s.supportsMachine(mapName, 0, 0, false)) {
                            anyStationSupportsMap = true;
                            break;
                        }
                    }
                    if (!anyStationSupportsMap) continue;
                    boolean isCanner = CANNER_MAP.equals(mapName);
                    boolean isCauldronMap = "gt.recipe.cauldron".equals(mapName);

                    for (GTRecipe r : map.getAllRecipes()) {
                        try {
                            if (!GtRecipeReader.isAvailable(mapName, r, isCauldronMap)) continue;
                            if (GtRecipeReader.isUndesirableDecompressionRecipe(mapName, r)) continue;

                            int tier = isCauldronMap ? 0 : RecipeStep.euToTier(r.mEUt);
                            int reqHeat = GtRecipeReader.requiredHeat(mapName, r);
                            boolean reqCr = Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.CLEANROOM, Boolean.FALSE));

                            int flIn = isCauldronMap ? 0 : GtRecipeReader.countValidFluids(r.mFluidInputs);
                            int flOut = isCauldronMap ? 0
                                    : (mapName.contains("distillationtower")
                                            ? GtRecipeReader.countValidFluids(r.mFluidOutputs)
                                            : GtRecipeReader.countGuaranteedFluids(r.mFluidOutputs, r.mFluidOutputChances));
                            int itIn = GtRecipeReader.countValidNonCircuitItems(r.mInputs);
                            int itOut = GtRecipeReader.countGuaranteedItems(r.mOutputs, r.mOutputChances);
                            int reqCircuit = GtRecipeReader.extractProgrammedCircuit(r.mInputs);

                            if (!anyStationCanRun(availableStations, mapName, tier, reqHeat, reqCr, reqCircuit, flIn, flOut, itIn, itOut)) {
                                continue;
                            }

                            List<int[]> inputGroups = new ArrayList<>();
                            if (r.mInputs != null) {
                                for (int inIdx = 0; inIdx < r.mInputs.length; inIdx++) {
                                    ItemStack in = r.mInputs[inIdx];
                                    if (in == null || in.getItem() == null || GtRecipeReader.isGtProgrammedCircuit(in)) continue;
                                    List<String> oreKeys = r.isNBTSensitive ? null : GtIngredientAlternatives.expandGtRecipeInputCanonicalKeys(r, inIdx, in);
                                    if (oreKeys != null && !oreKeys.isEmpty()) {
                                        int[] toks = new int[oreKeys.size()];
                                        for (int oi = 0; oi < oreKeys.size(); oi++) {
                                            toks[oi] = builder.intern(oreKeys.get(oi));
                                        }
                                        inputGroups.add(toks);
                                    } else {
                                        String ck = fastCanonicalKey(in, itemRegCache);
                                        if (ck != null) inputGroups.add(new int[]{builder.intern(ck)});
                                    }
                                }
                            }
                            if (r.mSpecialItems != null && !RecipeStep.requiresControllerItem(mapName)) {
                                List<ItemStack> spList = GtRecipeReader.extractSpecialItemStacks(r.mSpecialItems);
                                if (!spList.isEmpty()) {
                                    Set<Integer> spToks = new LinkedHashSet<>();
                                    boolean hasNonCircuitSpecial = false;
                                    for (ItemStack sp : spList) {
                                        if (GtRecipeReader.isGtProgrammedCircuit(sp)) continue;
                                        hasNonCircuitSpecial = true;
                                        List<String> spKeys = GtIngredientAlternatives.expandGtRecipeInputCanonicalKeys(r, -1, sp);
                                        if (spKeys != null && !spKeys.isEmpty()) {
                                            for (String sk : spKeys) {
                                                spToks.add(builder.intern(sk));
                                                if (spToks.size() >= MAX_ORE_ALTERNATIVES) break;
                                            }
                                        } else {
                                            String sck = fastCanonicalKey(sp, itemRegCache);
                                            if (sck != null) spToks.add(builder.intern(sck));
                                        }
                                        if (spToks.size() >= MAX_ORE_ALTERNATIVES) break;
                                    }
                                    if (hasNonCircuitSpecial) {
                                        if (spToks.isEmpty()) continue;
                                if (spToks.size() >= MAX_ORE_ALTERNATIVES)
                                    reportLimit("GT special slots", MAX_ORE_ALTERNATIVES, mapName);
                                        int[] arr = new int[spToks.size()];
                                        int si = 0;
                                        for (int tok : spToks) arr[si++] = tok;
                                        inputGroups.add(arr);
                                    }
                                }
                            }
                            if (!isCauldronMap && r.mFluidInputs != null) {
                                for (int flIdx = 0; flIdx < r.mFluidInputs.length; flIdx++) {
                                    FluidStack fl = r.mFluidInputs[flIdx];
                                    if (fl == null || fl.getFluid() == null || fl.amount <= 0) continue;
                                    List<String> flKeys = new ArrayList<>();
                                    flKeys.add(ItemKey.FLUID_PREFIX + fl.getFluid().getName().toLowerCase(Locale.ROOT) + "@0");
                                    if (r.mAltFluidInputs != null && flIdx < r.mAltFluidInputs.length && r.mAltFluidInputs[flIdx] != null) {
                                        for (FluidStack altFl : r.mAltFluidInputs[flIdx]) {
                                            if (altFl != null && altFl.getFluid() != null && altFl.amount > 0) {
                                                String afk = ItemKey.FLUID_PREFIX + altFl.getFluid().getName().toLowerCase(Locale.ROOT) + "@0";
                                                if (!flKeys.contains(afk)) flKeys.add(afk);
                                            }
                                        }
                                    }
                                    int[] toks = new int[flKeys.size()];
                                    for (int fi = 0; fi < flKeys.size(); fi++) {
                                        toks[fi] = builder.fluidInput(flKeys.get(fi), fl.amount);
                                    }
                                    inputGroups.add(toks);
                                }
                            }
                            if (inputGroups.isEmpty()) continue;

                            int maxOutSlots = maxOutputSlotsForStations(availableStations, mapName, tier, reqHeat, reqCr, reqCircuit, flIn, flOut, itIn, itOut);
                            // 预判该配方是否消耗满流体容器，供下方拦截反向排空换取空容器规则
                            boolean hasFilledIn = GtRecipeReader.hasAnyFilledFluidContainerInput(r);
                            List<Integer> outs = new ArrayList<>();
                            if (r.mOutputs != null) {
                                for (int i = 0; i < r.mOutputs.length; i++) {
                                    if (i >= maxOutSlots) break;
                                    ItemStack os = r.mOutputs[i];
                                    if (os == null || os.getItem() == null || os.stackSize <= 0) continue;
                                    int ch = (r.mOutputChances != null && i < r.mOutputChances.length) ? r.mOutputChances[i] : 10000;
                                    if (ch <= 0) continue;
                                    // 可达性图同步跳过排空满流体容器换取空容器的反向规则，防止空流体单元产生自依赖虚假可达
                                    if (ContainerCanningFilterPolicy.shouldSkipFilledToEmptyContainerOutput(
                                            ItemKeyAdapter.isEmptyFluidContainer(os), hasFilledIn)) {
                                        continue;
                                    }
                                    String ck = fastCanonicalKey(os, itemRegCache);
                                    if (ck != null) outs.add(builder.intern(ck));
                                    if (!isCanner) {
                                        FluidStack cfs = ItemKeyAdapter.getContainedFluid(os);
                                        if (cfs != null && cfs.getFluid() != null && cfs.amount > 0) {
                                            String name = cfs.getFluid().getName().toLowerCase(Locale.ROOT);
                                            if (FluidSupply.canSupply(name, mapName)) {
                                                outs.add(builder.intern(ItemKey.FLUID_PREFIX + name + "@0"));
                                            }
                                        }
                                    }
                                }
                            }
                            if (r.mFluidOutputs != null) {
                                for (int i = 0; i < r.mFluidOutputs.length; i++) {
                                    FluidStack fs = r.mFluidOutputs[i];
                                    if (fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
                                    int ch = (r.mFluidOutputChances != null && i < r.mFluidOutputChances.length) ? r.mFluidOutputChances[i] : 10000;
                                    if (ch < 10000) continue;
                                    String flLower = fs.getFluid().getName().toLowerCase(Locale.ROOT);
                                    if (!FluidSupply.canSupply(flLower, mapName)) continue;
                                    outs.add(builder.intern(ItemKey.FLUID_PREFIX + flLower + "@0"));
                                    // 单流体输出槽（flOut == 1）机器支持在 GUI 内直接用空容器从输出流体槽取液
                                    if (flOut == 1 && !isCanner) {
                                        tankProducedFluids.add(flLower);
                                    }
                                }
                            }
                            if (!outs.isEmpty()) {
                                builder.addRule(inputGroups, outs);
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            } catch (LinkageError | RuntimeException e) {
                GtnhRtsMod.LOG.warn("Error building GT reachability rules: {}", e.getMessage());
            }
        }

        // 2. 加入原版熔炉规则（回收类输入已在 indexFurnaceRecipes 阶段提前剔除）
        if (hasFurnace) {
            for (List<IndexedFurnace> list : snap.furnaceByExact.values()) {
                for (IndexedFurnace f : list) {
                    String outK = fastCanonicalKey(f.output, itemRegCache);
                    if (outK == null) continue;
                    int[] inputTokens;
                    if (f.wildcardInputs.isEmpty()) {
                        String inK = fastCanonicalKey(f.input, itemRegCache);
                        if (inK == null) continue;
                        inputTokens = new int[]{builder.intern(inK)};
                    } else {
                        inputTokens = new int[f.wildcardInputs.size()];
                        for (int i = 0; i < inputTokens.length; i++) {
                            inputTokens[i] = builder.intern(f.wildcardInputs.get(i).canonicalKey());
                        }
                    }
                    builder.addRule(Collections.singletonList(inputTokens), Collections.singletonList(builder.intern(outK)));
                }
            }
        }

        // 3. 加入 CraftingManager 工作台规则（2x2 始终可用；存在工作台站点时启用 3x3）
        @SuppressWarnings("unchecked")
        List<IRecipe> craftList = CraftingManager.getInstance().getRecipeList();
        if (craftList != null) {
            for (IRecipe rec : craftList) {
                if (rec == null) continue;
                ItemStack out = rec.getRecipeOutput();
                if (out == null || out.getItem() == null || out.stackSize <= 0) continue;
                String outK = fastCanonicalKey(out, itemRegCache);
                if (outK == null) continue;
                if (isGtMetaTool(out.getItem()) && !(GtCraftTools.ordinaryMeta(out.getItemDamage())
                        && outK.startsWith(GtCraftTools.ID + "@"))
                        && !CraftingRecipeReader.isPreferredToolMaterial(out)) continue;

                List<int[]> groups = CraftingRecipeReader.reachabilityInputs(rec, hasCraftingTable, builder, itemRegCache);
                if (groups != null && !groups.isEmpty()) {
                    builder.addRule(groups, Collections.singletonList(builder.intern(outK)));
                }
            }
        }

        // 3b. 加入匠魂模具加工、部件加工、冶炼炉熔化/合金化以及浇筑台/浇筑盆的可达性规则
        if (hasNasaT1) {
            for (RecipeStep step : NasaTier1RecipeBridge.all()) addRecipeStepReachRule(step, builder);
        }
        if (TinkersRecipeBridge.isAvailable()) {
            if (hasTicStencil) {
                for (RecipeStep rs : TinkersRecipeBridge.getAllStencilRecipes()) {
                    addRecipeStepReachRule(rs, builder);
                }
            }
            if (hasTicPartBuilder) {
                for (RecipeStep rs : TinkersRecipeBridge.getAllPartBuilderRecipes()) {
                    addRecipeStepReachRule(rs, builder);
                }
            }
            // 当基地存在匠魂工具站或工具锻造台时，将所有合法可造的裸匠魂工具组装路线加入可达性闭包
            if (hasTicToolStation || hasTicToolForge) {
                for (RecipeStep rs : TinkersRecipeBridge.getAllBareToolReachabilityRecipes(
                        hasTicToolStation, hasTicToolForge)) {
                    addRecipeStepReachRule(rs, builder);
                }
            }
            if (TinkersRecipeBridge.isSmelteryAvailable()) {
                if (hasTicSmeltery) {
                    for (RecipeStep rs : TinkersRecipeBridge.getAllSmelteryMeltRecipes()) {
                        addRecipeStepReachRule(rs, builder);
                    }
                    for (RecipeStep rs : TinkersRecipeBridge.getAllSmelteryAlloyRecipes()) {
                        addRecipeStepReachRule(rs, builder);
                    }
                }
                if (hasTicCastingTable) {
                    for (RecipeStep rs : TinkersRecipeBridge.getAllCastingTableRecipes()) {
                        addRecipeStepReachRule(rs, builder);
                    }
                }
                if (hasTicCastingBasin) {
                    for (RecipeStep rs : TinkersRecipeBridge.getAllCastingBasinRecipes()) {
                        addRecipeStepReachRule(rs, builder);
                    }
                }
            }
        }

        // 3c. 通过 O(N) 虚拟枢纽节点加入 Chisel 2 凿子雕琢等价组规则（需持有任意凿子工具）
        if (ChiselRecipeBridge.isAvailable()) {
            List<ItemKey> chiselTools = ChiselRecipeBridge.getChiselToolKeys();
            if (!chiselTools.isEmpty()) {
                int[] toolToks = new int[chiselTools.size()];
                for (int ti = 0; ti < chiselTools.size(); ti++) {
                    toolToks[ti] = builder.intern(chiselTools.get(ti).canonicalKey());
                }
                List<List<ItemKey>> groups = ChiselRecipeBridge.getAllCarvingGroups();
                for (int gi = 0; gi < groups.size(); gi++) {
                    List<ItemKey> members = groups.get(gi);
                    int hubTok = builder.intern("chisel_hub:" + gi + "@0");
                    List<Integer> allMemberToks = new ArrayList<>(members.size());
                    for (ItemKey mk : members) {
                        int mTok = builder.intern(mk.canonicalKey());
                        allMemberToks.add(mTok);
                        builder.addRule(Arrays.asList(new int[]{mTok}, toolToks), Collections.singletonList(hubTok));
                    }
                    builder.addRule(Collections.singletonList(new int[]{hubTok}), allMemberToks);
                }
            }
        }

        // 3d. 加入水源接水补充规则（空桶 / 烧制粘土桶 / 空流体单元 -> 盛水容器）
        if (availableStations != null) {
            int waterFluidTok = builder.intern(ItemKey.FLUID_PREFIX + "water@0");
            for (WaterContainer container : WaterContainer.values()) {
                if (availableStations.stream().noneMatch(container::supportedAt)) continue;
                builder.addRule(Collections.singletonList(new int[]{builder.intern(container.empty.canonicalKey())}),
                        Arrays.asList(builder.intern(container.filled.canonicalKey()), waterFluidTok));
            }
        }

        // 3d-焦炉：当存在铁路（Railcraft）焦炉或 GT5u 焦炉（gt.recipe.cokeoven）时加入焦炉配方与杂酚油直灌满桶可达性规则
        boolean hasRailcraftCokeOven = false;
        boolean hasGtCokeOven = false;
        if (availableStations != null) {
            for (WorldStation s : availableStations) {
                if (s == null) continue;
                if (s.type == StationType.RAILCRAFT_COKE_OVEN) {
                    hasRailcraftCokeOven = true;
                }
                if (s.supportsMachine("gt.recipe.cokeoven", 0, 0, false)) {
                    hasGtCokeOven = true;
                }
            }
        }
        if (hasRailcraftCokeOven && snap.cokeOvenRecipes != null) {
            for (RecipeStep cokeRec : snap.cokeOvenRecipes) {
                if (cokeRec == null || cokeRec.inputs.isEmpty() || cokeRec.primaryOutput == null) continue;
                int inTok = builder.intern(cokeRec.inputs.get(0).alternatives.get(0).canonicalKey());
                int outTok = builder.intern(cokeRec.primaryOutput.canonicalKey());
                builder.addRule(Collections.singletonList(new int[]{inTok}), Collections.singletonList(outTok));
            }
        }
        // 在线焦炉产出杂酚油后可直接用粘土桶/铁桶/单元在焦炉输出流体槽灌满
        if (hasGtCokeOven || hasRailcraftCokeOven) {
            tankProducedFluids.add("creosote");
        }
        // 3d-储罐直灌：
        // 1) 当存在流体装罐机（gt.recipe.canner）时，所有已注册流体容器均可由「空容器 + 流体 -> 满容器」单向合成；
        // 2) 即使未建造流体装罐机，凡由在线单流体槽 GT5u 机器（如 LV 基础离心机产氮气、焦炉产杂酚油、电解机产氢气）直接产出的流体，
        //    亦可通过机器输出流体槽（FluidSlotSyncHandler）直接用空单元/空桶灌装成对应满容器。
        if (hasFluidCanner || !tankProducedFluids.isEmpty()) {
            // 为 Forge FluidContainerRegistry 中已注册的固定容量容器（桶、粘土桶、GT/IC2 专用流体单元等）添加「空容器 + 流体 -> 满容器」规则
            try {
                FluidContainerRegistry.FluidContainerData[] regData =
                        FluidContainerRegistry.getRegisteredFluidContainerData();
                if (regData != null) {
                    for (FluidContainerRegistry.FluidContainerData d : regData) {
                        if (d == null || d.fluid == null || d.fluid.getFluid() == null || d.fluid.amount <= 0) continue;
                        String flName = d.fluid.getFluid().getName();
                        if (flName == null || flName.isEmpty()) continue;
                        String flLower = flName.toLowerCase(Locale.ROOT);
                        if (!hasFluidCanner && !tankProducedFluids.contains(flLower)) continue;
                        if (d.emptyContainer == null || d.filledContainer == null) continue;
                        String emptyCk = fastCanonicalKey(d.emptyContainer, itemRegCache);
                        String filledCk = fastCanonicalKey(d.filledContainer, itemRegCache);
                        if (emptyCk != null && filledCk != null && !emptyCk.equals(filledCk)) {
                            int flTok = builder.intern(ItemKey.FLUID_PREFIX + flLower + "@0");
                            builder.addRule(
                                    Arrays.asList(new int[]{builder.intern(emptyCk)}, new int[]{flTok}),
                                    Collections.singletonList(builder.intern(filledCk)));
                        }
                    }
                }
            } catch (Throwable ignored) {}
            // 同步为动态 NBT 通用流体单元（IC2:itemFluidCell#fluid=<name>@0）添加「空通用流体单元 + 流体 -> 满通用流体单元」规则
            int ufcEmptyTok = builder.intern("IC2:itemFluidCell@0");
            Set<String> ufcFluids = hasFluidCanner ? snap.gtByFluidName.keySet() : tankProducedFluids;
            for (String flLower : ufcFluids) {
                if (flLower == null || flLower.isEmpty()) continue;
                int flTok = builder.intern(ItemKey.FLUID_PREFIX + flLower + "@0");
                builder.addRule(
                        Arrays.asList(new int[]{ufcEmptyTok}, new int[]{flTok}),
                        Collections.singletonList(builder.intern("IC2:itemFluidCell#fluid=" + flLower + "@0")));
            }
        }

        // 3e. 将已启用的 BLACK_BOX 黑盒产线与 PASSIVE 被动产线加入可达性闭包
        for (ProductionLine pl : ProductionLineRecipeBridge.activeLines()) {
            if (pl == null || !pl.enabled || pl.outputPorts.isEmpty()) continue;
            if (pl.mode == ProductionLine.Mode.BLACK_BOX && !pl.inputPorts.isEmpty()) {
                for (ProductionLine.LineRecipe lr : pl.blackBoxRecipes) {
                    if (lr == null || lr.outputs.isEmpty()) continue;
                    List<int[]> inGroups = new ArrayList<>();
                    for (RecipeStep.ItemAmount ia : lr.inputs) {
                        if (ia != null && ia.item != null && ia.count > 0) {
                            inGroups.add(new int[]{builder.intern(ia.item.canonicalKey())});
                        }
                    }
                    List<Integer> outToks = new ArrayList<>();
                    for (RecipeStep.ItemAmount oa : lr.outputs) {
                        if (oa != null && oa.item != null && oa.count > 0
                                && ProductionLineRecipeBridge.canDeliver(pl, oa.item)) {
                            outToks.add(builder.intern(oa.item.canonicalKey()));
                        }
                    }
                    if (!outToks.isEmpty()) {
                        builder.addRule(inGroups, outToks);
                    }
                }
            } else if (pl.mode == ProductionLine.Mode.PASSIVE) {
                List<Integer> outToks = new ArrayList<>();
                for (ItemKey pout : pl.passiveOutputs) {
                    if (pout != null && ProductionLineRecipeBridge.canDeliver(pl, pout)) {
                        outToks.add(builder.intern(pout.canonicalKey()));
                    }
                }
                if (!outToks.isEmpty()) {
                    builder.addRule(Collections.emptyList(), outToks);
                }
            }
        }

        // 可达图仅用于排除不可能的分支。实际扣料只在指定机器上减去其常驻投入。
        if (availableStations != null) for (var station : availableStations) {
            if (station == null) continue;
            for (var supply : station.setup.supplies())
                builder.addRule(Collections.emptyList(), List.of(builder.intern(supply.canonicalKey())));
        }
        return builder.build(graphSig);
    }

    private static String capabilityKey(WorldStation s) {
        return s.type + "|" + s.machineId + "|" + s.tier + "|" + s.metaTileId
                + "|" + s.heatCapacity + "|" + s.insideCleanroom + "|" + s.configuredCircuit
                + "|" + (s.extraMachineIds.isEmpty() ? "0" : s.extraMachineIds.toString())
                + "|" + s.inputBuses.size() + ":" + s.outputBuses.size()
                + ":" + s.inputHatches.size() + ":" + s.outputHatches.size() + "|" + s.setup;
    }

    /** 用作 {@link CompiledReachabilityGraph} 缓存键的纯 Java 工作站能力特征签名。 */
    public static String stationCapabilitySignature(List<WorldStation> availableStations) {
        List<String> stKeys = new ArrayList<>();
        if (availableStations != null) {
            Set<String> uniq = new HashSet<>();
            for (WorldStation s : availableStations) {
                if (s == null || s.inspectionFailed()) continue;
                uniq.add(capabilityKey(s));
            }
            stKeys.addAll(uniq);
            Collections.sort(stKeys);
        }
        StringBuilder sb = new StringBuilder(stKeys.size() * 28 + 16);
        sb.append("M:").append(stKeys.size()).append(':');
        for (String k : stKeys) sb.append(k).append(';');
        return sb.toString();
    }

    private static String buildGraphSignature(List<WorldStation> availableStations) {
        return stationCapabilitySignature(availableStations)
                + "|access=" + StorageAccessConfig.get().getRevision();
    }

    private static String buildStockSignature(Map<ItemKey, Integer> initialStock) {
        List<String> stockKeys = new ArrayList<>(initialStock.size());
        for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                String key = e.getKey().canonicalKey();
                // 装满之前和之后即使物品种类相同，能开工的蒸汽配方也可能不同。
                stockKeys.add(FluidSupply.isSteam(e.getKey()) ? key + "=" + e.getValue() : key);
            }
        }
        Collections.sort(stockKeys);
        StringBuilder sb = new StringBuilder(stockKeys.size() * 20 + 8);
        sb.append("S:").append(stockKeys.size()).append(':');
        for (String k : stockKeys) sb.append(k).append(';');
        return sb.toString();
    }

    private static String buildReachabilityCacheKey(Map<ItemKey, Integer> initialStock, List<WorldStation> availableStations) {
        return buildStockSignature(initialStock) + "|" + buildGraphSignature(availableStations);
    }

    private static void addRecipeStepReachRule(RecipeStep rs, GraphBuilder builder) {
        if (rs == null || rs.primaryOutput == null || rs.inputs.isEmpty()) return;
        List<int[]> groups = new ArrayList<>(rs.inputs.size());
        for (IngredientSpec sp : rs.inputs) {
            if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
            int[] alts = new int[sp.alternatives.size()];
            for (int i = 0; i < sp.alternatives.size(); i++) {
                alts[i] = builder.intern(sp.alternatives.get(i).canonicalKey());
            }
            groups.add(alts);
        }
        if (groups.isEmpty()) return;
        int outTok = builder.intern(rs.primaryOutput.canonicalKey());
        builder.addRule(groups, Collections.singletonList(outTok));
    }

    static String fastCanonicalKey(ItemStack stack) {
        return fastCanonicalKey(stack, null);
    }

    static String fastCanonicalKey(ItemStack stack, Map<Item, String> itemRegCache) {
        if (stack == null || stack.getItem() == null) return null;
        Item item = stack.getItem();
        if (!ExactRecipeTags.suffix(stack).isEmpty()) return ItemKeyAdapter.fromStack(stack).canonicalKey();
        String reg = itemRegCache != null ? itemRegCache.get(item) : null;
        if (reg == null) {
            reg = GameData.getItemRegistry().getNameForObject(item);
            if (reg == null || reg.isEmpty()) reg = "item:" + Item.getIdFromItem(item);
            if (itemRegCache != null) itemRegCache.put(item, reg);
        }
        int meta = stack.getItemDamage();
        if (item.isDamageable() && !item.getHasSubtypes()) meta = ItemKey.WILDCARD_META;
        if (item instanceof IFluidContainerItem) {
            try {
                FluidStack fs = ((IFluidContainerItem) item).getFluid(ItemKeyAdapter.fluidProbe(stack));
                if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                    reg = reg + "#fluid=" + fs.getFluid().getName().toLowerCase(Locale.ROOT);
                }
            } catch (Throwable ignored) {}
        }
        return reg + "@" + meta;
    }

    private static int maxOutputSlotsForStations(List<WorldStation> stations, String mapName, int tier,
                                                 int heat, boolean cr, int requiredCircuit,
                                                 int flIn, int flOut, int itIn, int itOut) {
        if (stations == null) return 0;
        int best = 0;
        for (WorldStation s : stations) {
            if (s == null || !s.supportsMachine(mapName, tier, heat, cr)) continue;
            if (!s.supportsCircuit(requiredCircuit)) continue;
            if (s.type == StationType.CAULDRON) {
                return 99;
            } else if (s.type == StationType.GT_SINGLEBLOCK) {
                if (flIn <= 1 && flOut <= 1 && itIn <= s.getItemInputSlots()) {
                    best = Math.max(best, s.getItemOutputSlots());
                }
            } else if (s.type == StationType.GT_MULTIBLOCK) {
                if (flIn <= s.getInputFluidTankCapacity() && flOut <= s.outputHatches.size()
                        && ((itIn == 0 && requiredCircuit < 0) || !s.inputBuses.isEmpty())
                        && (itOut == 0 || !s.outputBuses.isEmpty())) {
                    // 尊重蒸汽研磨机多方块（MTESteamMacerator, gt:out_slots=1）的真实产物槽上限，常规电力多方块仍返回 99
                    best = Math.max(best, s.getItemOutputSlots());
                    if (best >= 99) {
                        return 99;
                    }
                }
            }
        }
        return best;
    }

    public static boolean anyStationCanRun(List<WorldStation> stations, String mapName, int tier,
                                           int heat, boolean cr, int requiredCircuit,
                                           int flIn, int flOut, int itIn, int itOut) {
        if (stations == null) return false;
        for (WorldStation s : stations) {
            if (s == null || !s.supportsMachine(mapName, tier, heat, cr)) continue;
            if (!s.supportsCircuit(requiredCircuit)) continue;
            if (s.type == StationType.CAULDRON) {
                return true;
            } else if (s.type == StationType.ENDER_IO) {
                if (s.supportsPhysicalCapacity(flIn, flOut, itIn, itOut, requiredCircuit, false, 0)) return true;
            } else if (s.type == StationType.GT_SINGLEBLOCK) {
                if (flIn <= 1 && flOut <= 1 && itIn <= s.getItemInputSlots()) return true;
            } else if (s.type == StationType.GT_MULTIBLOCK) {
                if (flIn <= s.getInputFluidTankCapacity() && flOut <= s.outputHatches.size()
                        && ((itIn == 0 && requiredCircuit < 0) || !s.inputBuses.isEmpty())
                        && (itOut == 0 || !s.outputBuses.isEmpty())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 原生打包长整型数组，避免在 Horn-SAT 可达性闭包计算期间产生 500k+ 次单元素 {@code long[1]} 堆内存分配。
     */
    static final class LongWaiterList {
        long[] data = new long[4];
        int size;

        void add(long packed) {
            if (size == data.length) {
                data = Arrays.copyOf(data, data.length << 1);
            }
            data[size++] = packed;
        }

        int size() {
            return size;
        }

        long get(int idx) {
            return data[idx];
        }
    }

    /** 把配方编译成可达性规则图。玩家和箱子库存变化时可以复用这张图，只重新计算可达的产物。 */
    public static final class GraphBuilder {
        private final Map<String, Integer> keyToId = new HashMap<>(8192);
        private final List<String> idToKey = new ArrayList<>(8192);
        private final List<LongWaiterList> waiters = new ArrayList<>(8192);
        private final List<int[]> ruleOutputs = new ArrayList<>(16384);
        private final List<Integer> ruleGroupCounts = new ArrayList<>(16384);
        private final List<Integer> zeroInputOutputTokens = new ArrayList<>();
        private final Map<String, Map<Integer, Integer>> steamInputs = new HashMap<>();

        /** 仅蒸汽按单批需求量建索引。同一种蒸汽、同样的用量共用一个标记。 */
        int fluidInput(String key, int amount) {
            if (!FluidSupply.isSteamKey(key) || amount <= 0) return intern(key);
            return steamInputs.computeIfAbsent(key, ignored -> new HashMap<>())
                    .computeIfAbsent(amount, needed -> intern(key + "#min=" + needed));
        }

        // 锅炉、加热器或登记产线能重复开工。先放行各种用量，求解时仍要逐批核对库存。
        private int[] includeSteamSupply(int[] outputs) {
            int[] result = outputs;
            for (int token : outputs) {
                Map<Integer, Integer> levels = steamInputs.get(idToKey.get(token));
                if (levels == null) continue;
                int start = result.length;
                result = Arrays.copyOf(result, start + levels.size());
                for (int level : levels.values()) result[start++] = level;
            }
            return result;
        }

        public int intern(String key) {
            Integer existing = keyToId.get(key);
            if (existing != null) return existing;
            int id = idToKey.size();
            keyToId.put(key, id);
            idToKey.add(key);
            waiters.add(new LongWaiterList());
            return id;
        }

        public void addRule(List<int[]> inputGroups, List<Integer> outs) {
            if (outs == null || outs.isEmpty()) return;
            if (inputGroups == null || inputGroups.isEmpty()) {
                for (Integer outTok : outs) {
                    if (outTok != null) zeroInputOutputTokens.add(outTok);
                }
                return;
            }
            int rIdx = ruleOutputs.size();
            int[] outArr = new int[outs.size()];
            for (int i = 0; i < outs.size(); i++) outArr[i] = outs.get(i);
            ruleOutputs.add(outArr);
            ruleGroupCounts.add(inputGroups.size());
            for (int g = 0; g < inputGroups.size(); g++) {
                long packed = (((long) rIdx) << 32) | (g & 0xFFFFFFFFL);
                for (int tok : inputGroups.get(g)) {
                    waiters.get(tok).add(packed);
                }
            }
        }

        public CompiledReachabilityGraph build(String signature) {
            int numTokens = idToKey.size();
            String[] keysArr = idToKey.toArray(new String[numTokens]);
            LongWaiterList[] waitersArr = waiters.toArray(new LongWaiterList[numTokens]);
            int[] wildTokIds = new int[numTokens];
            String[] wildRegs = new String[numTokens];
            for (int t = 0; t < numTokens; t++) {
                String k = keysArr[t];
                int at = k.lastIndexOf('@');
                if (at > 0 && !k.startsWith(ItemKey.FLUID_PREFIX)
                        && !k.startsWith(ItemKey.SMELTERY_FLUID_PREFIX)) {
                    String reg = k.substring(0, at);
                    wildRegs[t] = reg;
                    Integer wid = keyToId.get(reg + "@" + ItemKey.WILDCARD_META);
                    wildTokIds[t] = (wid != null && wid != t) ? wid : -1;
                } else {
                    wildTokIds[t] = -1;
                }
            }

            int numRules = ruleOutputs.size();
            int[][] outsArr = ruleOutputs.toArray(new int[numRules][]);
            int[] countsArr = new int[numRules];
            int[] offsetsArr = new int[numRules];
            int totalGroups = 0;
            for (int r = 0; r < numRules; r++) {
                if (!steamInputs.isEmpty()) outsArr[r] = includeSteamSupply(outsArr[r]);
                int gc = ruleGroupCounts.get(r);
                countsArr[r] = gc;
                offsetsArr[r] = totalGroups;
                totalGroups += gc;
            }

            int[] zeroOuts;
            if (zeroInputOutputTokens.isEmpty()) {
                zeroOuts = EMPTY_INTS;
            } else {
                Set<Integer> uniq = new LinkedHashSet<>(zeroInputOutputTokens);
                zeroOuts = new int[uniq.size()];
                int zi = 0;
                for (int tok : uniq) zeroOuts[zi++] = tok;
            }

            return new CompiledReachabilityGraph(
                    signature,
                    Collections.unmodifiableMap(keyToId),
                    keysArr,
                    wildTokIds,
                    wildRegs,
                    waitersArr,
                    outsArr,
                    countsArr,
                    offsetsArr,
                    totalGroups,
                    includeSteamSupply(zeroOuts),
                    steamInputs);
        }
    }

    public static final class CompiledReachabilityGraph {
        public final String signature;
        final Map<String, Integer> keyToId;
        final String[] idToKey;
        final int[] wildcardTokenId;
        final String[] tokenWildReg;
        final LongWaiterList[] waiters;
        final int[][] ruleOutputs;
        final int[] ruleGroupCounts;
        final int[] ruleGroupOffsets;
        final int totalRuleGroups;
        final int[] zeroInputOutputTokens;
        private final Map<String, Map<Integer, Integer>> steamInputs;
        /** 不依赖箱内现有库存、仅从原生采集资源出发预计算的精确规范键固有正向 Horn-SAT 波次表。 */
        final Map<String, Integer> intrinsicExactOut;
        /** 不依赖箱内现有库存预计算的物品注册名（通配损伤值）最小固有正向 Horn-SAT 波次表。 */
        final Map<String, Integer> intrinsicWildOut;
        final ConcurrentHashMap<String, int[]> oreTagIds = new ConcurrentHashMap<>(256);
        final ConcurrentHashMap<Item, String> itemRegCache = new ConcurrentHashMap<>(2048);

        CompiledReachabilityGraph(String signature,
                                  Map<String, Integer> keyToId,
                                  String[] idToKey,
                                  int[] wildcardTokenId,
                                  String[] tokenWildReg,
                                  LongWaiterList[] waiters,
                                  int[][] ruleOutputs,
                                  int[] ruleGroupCounts,
                                  int[] ruleGroupOffsets,
                                  int totalRuleGroups,
                                  int[] zeroInputOutputTokens,
                                  Map<String, Map<Integer, Integer>> steamInputs) {
            this.signature = signature != null ? signature : "";
            this.keyToId = keyToId;
            this.idToKey = idToKey;
            this.wildcardTokenId = wildcardTokenId;
            this.tokenWildReg = tokenWildReg;
            this.waiters = waiters;
            this.ruleOutputs = ruleOutputs;
            this.ruleGroupCounts = ruleGroupCounts;
            this.ruleGroupOffsets = ruleGroupOffsets;
            this.totalRuleGroups = totalRuleGroups;
            this.zeroInputOutputTokens = zeroInputOutputTokens;
            this.steamInputs = steamInputs;
            // 在编译可达性图时一次性预计算与库存无关的固有正向合成波次，供规划器 O(1) 识别逆向回磨/拆解绕路
            Map<String, Integer>[] intrinsicMaps = computeIntrinsicWaves();
            this.intrinsicExactOut = intrinsicMaps[0];
            this.intrinsicWildOut = intrinsicMaps[1];
        }

        /**
         * 预计算与玩家实时箱内库存完全无关的固有正向合成波次：
         * 仅将「无任何前置生产规则的词元」与「世界原生采集基础物（矿石、原木、沙子、燧石、粘土、水等）」置为波次 0，
         * 零输入规则产物置为波次 1，执行单次正向 Horn-SAT BFS 传播，使逆向回磨/拆解配方始终满足输入波次不小于产物波次。
         */
        @SuppressWarnings("unchecked")
        private Map<String, Integer>[] computeIntrinsicWaves() {
            int numTokens = idToKey.length;
            int numRules = ruleOutputs.length;
            if (numTokens == 0) {
                return (Map<String, Integer>[]) new Map<?, ?>[]{Collections.emptyMap(), Collections.emptyMap()};
            }
            boolean[] producedByAnyRule = new boolean[numTokens];
            for (int[] outs : ruleOutputs) {
                for (int outTok : outs) {
                    if (outTok >= 0 && outTok < numTokens) {
                        producedByAnyRule[outTok] = true;
                    }
                }
            }
            for (int zTok : zeroInputOutputTokens) {
                if (zTok >= 0 && zTok < numTokens) {
                    producedByAnyRule[zTok] = true;
                }
            }

            int[] tokenDepth = new int[numTokens];
            Arrays.fill(tokenDepth, -1);
            int[] remaining = ruleGroupCounts.clone();
            int[] ruleMaxDepth = new int[numRules];
            boolean[] groupSat = new boolean[totalRuleGroups];
            int[] queue = new int[numTokens + 8];
            int qHead = 0, qTail = 0;

            // 1. 种子入队：无任何生产规则或属于世界原生基础采集物的词元记为波次 0，零输入被动产线产物记为波次 1
            String wildSuffix = "@" + ItemKey.WILDCARD_META;
            for (int t = 0; t < numTokens; t++) {
                String ck = idToKey[t];
                if (ck == null || ck.endsWith(wildSuffix)) continue;
                if (!producedByAnyRule[t] || ProductionPlanner.ForwardWavePolicy.isIntrinsicRawBaseCanonicalKey(ck)) {
                    if (tokenDepth[t] < 0) {
                        tokenDepth[t] = 0;
                        queue[qTail++] = t;
                    }
                    int wildId = wildcardTokenId[t];
                    if (wildId >= 0 && tokenDepth[wildId] < 0) {
                        tokenDepth[wildId] = 0;
                        queue[qTail++] = wildId;
                    }
                }
            }
            for (int zOutTok : zeroInputOutputTokens) {
                if (tokenDepth[zOutTok] < 0) {
                    tokenDepth[zOutTok] = 1;
                    queue[qTail++] = zOutTok;
                    int wildId = wildcardTokenId[zOutTok];
                    if (wildId >= 0 && tokenDepth[wildId] < 0) {
                        tokenDepth[wildId] = 1;
                        queue[qTail++] = wildId;
                    }
                }
            }

            // 2. 正向 Horn-SAT 队列传播：当某条规则的所有输入组均已满足时，其产物固有波次取最大输入波次 + 1
            while (qHead < qTail) {
                int tok = queue[qHead++];
                int depth = tokenDepth[tok];
                LongWaiterList wList = waiters[tok];
                long[] wData = wList.data;
                int wSize = wList.size;
                for (int i = 0; i < wSize; i++) {
                    long packed = wData[i];
                    int rIdx = (int) (packed >>> 32);
                    int gIdx = (int) (packed & 0xFFFFFFFFL);
                    int flatGroupIdx = ruleGroupOffsets[rIdx] + gIdx;
                    if (groupSat[flatGroupIdx]) continue;
                    groupSat[flatGroupIdx] = true;
                    if (depth > ruleMaxDepth[rIdx]) ruleMaxDepth[rIdx] = depth;
                    if (--remaining[rIdx] == 0) {
                        int outDepth = ruleMaxDepth[rIdx] + 1;
                        for (int outTok : ruleOutputs[rIdx]) {
                            if (tokenDepth[outTok] < 0) {
                                tokenDepth[outTok] = outDepth;
                                queue[qTail++] = outTok;
                                int wildId = wildcardTokenId[outTok];
                                if (wildId >= 0 && tokenDepth[wildId] < 0) {
                                    tokenDepth[wildId] = outDepth;
                                    queue[qTail++] = wildId;
                                }
                            }
                        }
                    }
                }
            }

            // 3. 汇总生成只读的精确键波次表与注册名最小通配波次表
            Map<String, Integer> exact = new HashMap<>(Math.max(16, qTail * 4 / 3 + 1));
            Map<String, Integer> wild = new HashMap<>(Math.max(16, qTail / 2 + 1));
            for (int t = 0; t < numTokens; t++) {
                int d = tokenDepth[t];
                if (d < 0) continue;
                exact.put(idToKey[t], d);
                String reg = tokenWildReg[t];
                if (reg != null) {
                    Integer prev = wild.get(reg);
                    if (prev == null || d < prev) wild.put(reg, d);
                }
            }
            return (Map<String, Integer>[]) new Map<?, ?>[]{
                    Collections.unmodifiableMap(exact),
                    Collections.unmodifiableMap(wild)
            };
        }

        public int tokenCount() {
            return idToKey.length;
        }

        public int ruleCount() {
            return ruleOutputs.length;
        }

        /** 预烘焙或注册显式的 {@code oreTag -> 规范化成员键} 映射（对无头单元测试友好）。 */
        public void registerOreTagMembers(String oreTag, Collection<String> memberCanonicalKeys) {
            if (oreTag == null || oreTag.isEmpty() || memberCanonicalKeys == null || memberCanonicalKeys.isEmpty()) {
                return;
            }
            Set<Integer> ids = new LinkedHashSet<>();
            for (String ck : memberCanonicalKeys) {
                Integer id = keyToId.get(ck);
                if (id != null) ids.add(id);
            }
            if (ids.isEmpty()) {
                oreTagIds.put(oreTag, EMPTY_INTS);
                return;
            }
            int[] arr = new int[ids.size()];
            int i = 0;
            for (int id : ids) arr[i++] = id;
            oreTagIds.put(oreTag, arr);
        }

        int[] resolveOreTagMemberIds(String oreTag) {
            int[] cached = oreTagIds.get(oreTag);
            if (cached != null) return cached;
            int[] resolved = EMPTY_INTS;
            try {
                if (OreDictionary.doesOreNameExist(oreTag)) {
                    List<ItemStack> ores = OreDictionary.getOres(oreTag);
                    if (ores != null && !ores.isEmpty()) {
                        Set<Integer> ids = null;
                        for (ItemStack oreStack : ores) {
                            String ok = fastCanonicalKey(oreStack, itemRegCache);
                            if (ok == null) continue;
                            Integer id = keyToId.get(ok);
                            if (id != null) {
                                if (ids == null) ids = new LinkedHashSet<>();
                                ids.add(id);
                            }
                        }
                        if (ids != null && !ids.isEmpty()) {
                            resolved = new int[ids.size()];
                            int idx = 0;
                            for (int id : ids) resolved[idx++] = id;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            int[] prev = oreTagIds.putIfAbsent(oreTag, resolved);
            return prev != null ? prev : resolved;
        }

        /**
         * 针对 {@code initialStock} 执行纯 O(E) 扁平 {@code int[]} Horn-SAT BFS 传播，
         * 无需重建任何工作站/配方规则即可在 &lt;1.5ms 内完成计算。
         */
        public ReachabilityMap propagate(Map<ItemKey, Integer> initialStock) {
            int numTokens = idToKey.length;
            int numRules = ruleOutputs.length;
            int[] tokenDepth = new int[numTokens];
            Arrays.fill(tokenDepth, -1);

            int[] remaining = ruleGroupCounts.clone();
            int[] ruleMaxDepth = new int[numRules];
            boolean[] groupSat = new boolean[totalRuleGroups];
            int[] queue = new int[numTokens + 8];
            int qHead = 0, qTail = 0;

            if (initialStock != null) {
                for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
                    if (e.getValue() == null || e.getValue() <= 0 || e.getKey() == null) continue;
                    ItemKey k = e.getKey();
                    Map<Integer, Integer> levels = steamInputs.get(k.canonicalKey());
                    if (levels != null) {
                        for (Map.Entry<Integer, Integer> level : levels.entrySet()) {
                            if (e.getValue() < level.getKey()) continue;
                            tokenDepth[level.getValue()] = 0;
                            queue[qTail++] = level.getValue();
                        }
                    }
                    Integer exactId = keyToId.get(k.canonicalKey());
                    if (exactId != null && tokenDepth[exactId] < 0) {
                        tokenDepth[exactId] = 0;
                        queue[qTail++] = exactId;
                    }
                    if (!k.isFluid() && !k.isSmelteryFluid()) {
                        Integer wildId = keyToId.get(k.registryId + "@" + ItemKey.WILDCARD_META);
                        if (wildId != null && tokenDepth[wildId] < 0) {
                            tokenDepth[wildId] = 0;
                            queue[qTail++] = wildId;
                        }
                        // 当库存已持有带 #tic= 签名的成品匠魂工具时，同步激活其裸工具 @0 与通配 @32767 词元为深度 0
                        int ticIdx = k.registryId.indexOf("#tic=");
                        if (ticIdx > 0) {
                            String baseTicReg = k.registryId.substring(0, ticIdx);
                            Integer baseZeroId = keyToId.get(baseTicReg + "@0");
                            if (baseZeroId != null && tokenDepth[baseZeroId] < 0) {
                                tokenDepth[baseZeroId] = 0;
                                queue[qTail++] = baseZeroId;
                            }
                            Integer baseWildId = keyToId.get(baseTicReg + "@" + ItemKey.WILDCARD_META);
                            if (baseWildId != null && tokenDepth[baseWildId] < 0) {
                                tokenDepth[baseWildId] = 0;
                                queue[qTail++] = baseWildId;
                            }
                        }
                        for (String oreTag : k.oreTags) {
                            if (!isEquivalenceSeedOreTag(oreTag)) continue;
                            for (int memberId : resolveOreTagMemberIds(oreTag)) {
                                if (tokenDepth[memberId] < 0) {
                                    tokenDepth[memberId] = 0;
                                    queue[qTail++] = memberId;
                                    int mWild = wildcardTokenId[memberId];
                                    if (mWild >= 0 && tokenDepth[mWild] < 0) {
                                        tokenDepth[mWild] = 0;
                                        queue[qTail++] = mWild;
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 将零输入规则（例如已启用的 PASSIVE 被动产线）作为深度 1 种子入队
            for (int zOutTok : zeroInputOutputTokens) {
                if (tokenDepth[zOutTok] < 0) {
                    tokenDepth[zOutTok] = 1;
                    queue[qTail++] = zOutTok;
                    int wildId = wildcardTokenId[zOutTok];
                    if (wildId >= 0 && tokenDepth[wildId] < 0) {
                        tokenDepth[wildId] = 1;
                        queue[qTail++] = wildId;
                    }
                }
            }

            // 2. 正向 Horn-SAT 队列传播：当某条规则的所有输入组均已满足时，其产物固有波次取最大输入波次 + 1
            while (qHead < qTail) {
                int tok = queue[qHead++];
                int depth = tokenDepth[tok];
                LongWaiterList wList = waiters[tok];
                long[] wData = wList.data;
                int wSize = wList.size;
                for (int i = 0; i < wSize; i++) {
                    long packed = wData[i];
                    int rIdx = (int) (packed >>> 32);
                    int gIdx = (int) (packed & 0xFFFFFFFFL);
                    int flatGroupIdx = ruleGroupOffsets[rIdx] + gIdx;
                    if (groupSat[flatGroupIdx]) continue;
                    groupSat[flatGroupIdx] = true;
                    if (depth > ruleMaxDepth[rIdx]) ruleMaxDepth[rIdx] = depth;
                    if (--remaining[rIdx] == 0) {
                        int outDepth = ruleMaxDepth[rIdx] + 1;
                        for (int outTok : ruleOutputs[rIdx]) {
                            if (tokenDepth[outTok] < 0) {
                                tokenDepth[outTok] = outDepth;
                                queue[qTail++] = outTok;
                                int wildId = wildcardTokenId[outTok];
                                if (wildId >= 0 && tokenDepth[wildId] < 0) {
                                    tokenDepth[wildId] = outDepth;
                                    queue[qTail++] = wildId;
                                }
                            }
                        }
                    }
                }
            }

            Map<String, Integer> exactOut = new HashMap<>(Math.max(16, qTail * 4 / 3 + 1));
            Map<String, Integer> wildOut = new HashMap<>(Math.max(16, qTail / 2 + 1));
            for (int t = 0; t < numTokens; t++) {
                int d = tokenDepth[t];
                if (d < 0) continue;
                exactOut.put(idToKey[t], d);
                String reg = tokenWildReg[t];
                if (reg != null) {
                    Integer prev = wildOut.get(reg);
                    if (prev == null || d < prev) wildOut.put(reg, d);
                }
            }
            // 动态配方可能使用静态图未收录的原料。库存本身总是深度 0。
            if (initialStock != null) {
                initialStock.forEach((key, amount) -> {
                    if (key != null && amount != null && amount > 0) {
                        exactOut.put(key.canonicalKey(), 0);
                        if (!key.isFluid() && !key.isSmelteryFluid()) {
                            wildOut.put(key.registryId, 0);
                            // 同步将库存中带 #tic= 签名的成品匠魂工具映射至裸工具精确键与通配键深度 0
                            int ticIdx = key.registryId.indexOf("#tic=");
                            if (ticIdx > 0) {
                                String baseTicReg = key.registryId.substring(0, ticIdx);
                                exactOut.put(baseTicReg + "@0", 0);
                                exactOut.put(baseTicReg + "@" + ItemKey.WILDCARD_META, 0);
                                wildOut.put(baseTicReg, 0);
                            }
                        }
                    }
                });
            }
            // 将实时库存可达深度与预计算的固有正向波次表一并封装返回
            return new ReachabilityMap(exactOut, wildOut, this.intrinsicExactOut, this.intrinsicWildOut);
        }
    }
}
