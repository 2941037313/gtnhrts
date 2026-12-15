package com.gtnhrts.production.recipe;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.ai.AiToolSchema;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.compat.ChiselRecipeBridge;
import com.gtnhrts.compat.CutCornersFurnaceTiming;
import com.gtnhrts.compat.NasaTier1RecipeBridge;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKeyAdapter.ItemMetaKey;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.registry.GameData;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.objects.ItemData;
import gregtech.api.recipe.RecipeMap;
import gregtech.api.util.GTOreDictUnificator;
import gregtech.api.util.GTRecipe;
import gregtech.api.util.GTRecipeConstants;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.ShapedRecipes;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.ShapedOreRecipe;
import net.minecraftforge.oredict.ShapelessOreRecipe;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 高性能 1.7.10 / GTNH 2.9.0 实时游戏内配方源，全面支持物品、流体、多方块机器、
 * EBF 炉温/超净间元数据、GT 合成工具以及 IC2 AdvRecipe/AdvShapelessRecipe。
 *
 * <p>在全部 GT5U RecipeMap 配方条目（物品 &amp; 流体）、原版熔炉 FurnaceRecipes
 * 以及 Forge/原版/GT/IC2 CraftingManager 合成配方之上构建一次性 O(1) 产物键索引。
 */
public final class InGameRecipeSource implements IRecipeSource {
    private static final InGameRecipeSource INSTANCE = new InGameRecipeSource();
    // GTNH 2.9.0 的物品装罐和流体灌装共用 RecipeMaps.cannerRecipes。
    private static final String CANNER_MAP = "gt.recipe.canner";
    private static final int MAX_GT_RECIPES_PER_MAP = 2000;
    private static final int MAX_GT_FLUID_RECIPES_PER_MAP = 2000;
    private static final int MAX_CRAFT_RECIPES_PER_ITEM = 600;
    private static final int MAX_ORE_ALTERNATIVES = 512;

    private static final Set<String> SKIPPED_RECIPE_MAPS = new HashSet<>(Arrays.asList(
            "gt.recipe.scanner",
            "gt.recipe.replicator",
            "gt.recipe.massfab",
            "gt.recipe.uuamplifier",
            "gt.recipe.disassembler",
            "gt.recipe.researchstation",
            "gt.recipe.fakeassemblyline",
            "gt.recipe.recycler"
    ));

    private static final Set<String> PRIMARY_TOOL_MATERIALS = new HashSet<>(Arrays.asList(
            "Iron", "Bronze", "Steel", "WroughtIron", "Flint", "Wood", "Rubber"
    ));

    private static final Set<String> PREFERRED_TOOL_MATERIALS = new HashSet<>(Arrays.asList(
            "Iron", "Steel", "Bronze", "WroughtIron", "Copper", "Aluminium",
            "Wood", "Rubber", "Flint", "Gold", "Silver", "Invar", "Tin", "Lead", "Brass",
            "DamascusSteel", "StainlessSteel", "Titanium", "TungstenSteel", "TungstenCarbide",
            "VanadiumSteel", "CobaltBrass", "BlackSteel", "RedSteel", "BlueSteel", "DarkSteel",
            "Thaumium", "Void", "Chrome", "Nickel", "Electrum", "RoseGold", "SterlingSilver",
            "HSSE", "HSSG", "HSSS", "VibrantAlloy", "EnergeticAlloy", "Manyullyn", "Alumite",
            "Osmium", "Iridium", "Osmiridium", "Naquadah", "NaquadahAlloy", "Neutronium",
            "Duranium", "Tritanium", "Cobalt", "Tungsten", "Chrome", "Ultimet", "MeteoriticIron",
            "MeteoriticSteel", "Knightmetal", "FierySteel", "ShadowIron", "ShadowSteel"
    ));

    private static final String[] CROWBAR_FAMILY_REG_IDS = {
            "Railcraft:tool.crowbar",
            "Railcraft:tool.crowbar.reinforced",
            "Railcraft:tool.crowbar.magic",
            "Railcraft:tool.crowbar.void"
    };

    private static final class IndexedGtRecipe {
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

    private static final class IndexedFurnace {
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
        // 后台任务只写自己读到的那版缓存，换服或重载后不会覆盖新结果。
        final ConcurrentHashMap<String, List<RecipeStep>> resolvedCache = new ConcurrentHashMap<>();
        // 同一基地走动会在几套工作站签名之间切换，按索引版本保留最近三套。
        final LinkedHashMap<String, CompiledReachabilityGraph> graphs = new LinkedHashMap<>(4, 0.75f, true);
        final ConcurrentHashMap<String, ReachabilityMap> reachResultCache = new ConcurrentHashMap<>(8);
        final java.util.Deque<String> reachResultOrder = new java.util.ArrayDeque<>(MAX_REACH_CACHE_ENTRIES + 1);
        volatile List<ItemKey> craftableOutputs;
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

    /**
     * 纯 Java、支持无头测试的构建器与不可变编译态 Horn-SAT 规则图。
     * 将开销较大的 45,000 条配方规则图编译阶段（步骤 1–3e）与每次玩家/箱子库存变动时执行的
     * &lt;1.5ms 扁平 {@code int[]} 队列 BFS 阶段彻底解耦！
     */
    public static final class GraphBuilder {
        private final Map<String, Integer> keyToId = new HashMap<>(8192);
        private final List<String> idToKey = new ArrayList<>(8192);
        private final List<LongWaiterList> waiters = new ArrayList<>(8192);
        private final List<int[]> ruleOutputs = new ArrayList<>(16384);
        private final List<Integer> ruleGroupCounts = new ArrayList<>(16384);
        private final List<Integer> zeroInputOutputTokens = new ArrayList<>();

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
                int gc = ruleGroupCounts.get(r);
                countsArr[r] = gc;
                offsetsArr[r] = totalGroups;
                totalGroups += gc;
            }

            int[] zeroOuts;
            if (zeroInputOutputTokens.isEmpty()) {
                zeroOuts = EMPTY_INTS;
            } else {
                Set<Integer> uniq = new java.util.LinkedHashSet<>(zeroInputOutputTokens);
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
                    zeroOuts);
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
        /** 不依赖箱内现有库存、仅从原生采集资源出发预计算的精确规范键固有正向 Horn-SAT 波次表（FIX-023）。 */
        final Map<String, Integer> intrinsicExactOut;
        /** 不依赖箱内现有库存预计算的物品注册名（通配损伤值）最小固有正向 Horn-SAT 波次表（FIX-023）。 */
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
                                  int[] zeroInputOutputTokens) {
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
            // 在编译可达性图时一次性预计算与库存无关的固有正向合成波次，供规划器 O(1) 识别逆向回磨/拆解绕路
            Map<String, Integer>[] intrinsicMaps = computeIntrinsicWaves();
            this.intrinsicExactOut = intrinsicMaps[0];
            this.intrinsicWildOut = intrinsicMaps[1];
        }

        /**
         * 预计算与玩家实时箱内库存完全无关的固有正向合成波次（FIX-023）：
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
        public void registerOreTagMembers(String oreTag, java.util.Collection<String> memberCanonicalKeys) {
            if (oreTag == null || oreTag.isEmpty() || memberCanonicalKeys == null || memberCanonicalKeys.isEmpty()) {
                return;
            }
            Set<Integer> ids = new java.util.LinkedHashSet<>();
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
                                if (ids == null) ids = new java.util.LinkedHashSet<>();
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
                        // FIX-012：当库存已持有带 #tic= 签名的成品匠魂工具时，同步激活其裸工具 @0 与通配 @32767 词元为深度 0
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
                            // FIX-012：同步将库存中带 #tic= 签名的成品匠魂工具映射至裸工具精确键与通配键深度 0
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

    /** 多树种、多染色或宽泛多态类别后缀黑名单：严禁将其作为单一材质等价种子把异种子物品全部标为深度 0。 */
    private static final String[] POLYMORPHIC_CATEGORY_SUFFIXES = {
            "Wood", "Stone", "Cobble", "Cobblestone", "Glass", "Wool", "Cloth",
            "Sand", "Dirt", "Clay", "Dye", "Color", "Colorless", "Colored",
            "Any", "All", "Empty", "Fluid", "Fuel", "Meat", "Fish", "Fruit",
            "Veggie", "Crop", "Seed", "Plant", "Flower", "Leaf", "Leaves",
            "Sapling", "Log", "Plank", "Slab", "Stair", "Fence"
    };

    /**
     * 判断某个 OreDict 标签是否属于跨模组严格单一材质等价标签（如 {@code ingotCopper}、{@code plateBronze}、{@code dustWood}）。
     *
     * <p>注意：像 {@code plankWood}、{@code logWood}、{@code fenceWood}、{@code stickWood}、{@code blockWool}、
     * {@code stone}、{@code treeSapling} 等多树种/多颜色/宽泛类别标签绝不可作为等价种子把所有成员全部标为深度 0；
     * 否则玩家仅持有樱花木板（{@code plankWood}）时，会把柳木木板、熔融木板、橡木木板等 100+ 种异种木板及栅栏全部误判为可达！</p>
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
    private final java.util.concurrent.atomic.AtomicLong indexRevision = new java.util.concurrent.atomic.AtomicLong();

    // 预览、右键候选及执行计划共享版本号，切换禁用状态时不能复用旧计划。
    public long getIndexRevision() { return indexRevision.get() + ProductionQueue.get().disabledRevision(); }

    @Override
    public DisabledRecipes disabledRecipes() { return ProductionQueue.get().disabledRecipes(); }

    private static volatile boolean shapedOreReflectInit;
    private static Method shapedOreWidthMethod;
    private static Method shapedOreHeightMethod;
    private static volatile boolean ic2AdvReflectInit;
    private static Method ic2AdvExpandMethod;
    private static volatile boolean mtMcReflectInit;
    private static Method mtMcGetItemStackMethod;
    private static Method mtIngGetItemsMethod;
    private static final ConcurrentHashMap<Class<?>, Method[]> MT_RECIPE_METHODS_CACHE = new ConcurrentHashMap<>(4);
    private static volatile boolean ae2RecipeReflectInit;
    private static Method ae2ShapedIsEnabled;
    private static Method ae2ShapedGetWidth;
    private static Method ae2ShapedGetHeight;
    private static Method ae2ShapedGetIngredients;
    private static Method ae2ShapelessIsEnabled;
    private static Method ae2ShapelessGetInput;
    private static Method ae2IngIsAir;
    private static Method ae2IngGetItemStackSet;
    private static final ConcurrentHashMap<String, Object> REFLECT_FIELD_CACHE = new ConcurrentHashMap<>(32);
    private static final Object MISSING_REFLECT_FIELD = new Object();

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

    /**
     * 非阻塞式 UI 搜索目录访问方法：预热完成后立即返回预归一化条目；
     * 若尚未预热则调度后台构建并立即返回空列表，绝不卡顿渲染线程。
     */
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
            indexRevision.incrementAndGet();
        }
    }

    /**
     * 返回所有不重复的可合成物品输出键（涵盖 GT5U 子元数据机器、多方块控制器、
     * 板材、导线、电路以及原版/模组合成配方），并附带实时本地化显示名称以供 AI 搜索！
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
            // 1. 优先索引工作台合成产物（包含 GT 机器、砖高炉等多方块控制器以及各类机械方块外壳！）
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
            // 4. Chisel 2 凿子雕琢产物（Bug #2：使凿子装饰变体也能出现在搜索结果中，而非只有原版圆石）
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

            int gtCount = indexGtRecipes(gtByExact, gtByFluidName, gtByItem);
            int furCount = indexFurnaceRecipes(furnaceByExact, furnaceByItem);
            int craftCount = indexCraftingRecipes(craftByExact, craftByItem);
            List<RecipeStep> cokeOvenRecipes = indexRailcraftCokeOvenRecipes();

            snap = new RecipeIndexSnapshot(
                    gtByExact, furnaceByExact, craftByExact, gtByFluidName, gtByItem, furnaceByItem, craftByItem, cokeOvenRecipes);
            indexSnapshot = snap;
            indexRevision.incrementAndGet();
            long elapsed = System.currentTimeMillis() - t0;
            GtnhRtsMod.LOG.info("Indexed GTNH recipe graph in {}ms ({} GT item/fluid, {} Furnace, {} Crafting entries, {} distinct fluids).",
                    elapsed, gtCount, furCount, craftCount, gtByFluidName.size());
            ClientWarmupManager.logPerf("recipe_graph_index", elapsed,
                    "gt=" + gtCount + ", furnace=" + furCount + ", craft=" + craftCount + ", fluids=" + gtByFluidName.size());
            return snap;
        }
    }

    private int indexGtRecipes(Map<ItemMetaKey, List<IndexedGtRecipe>> gtByExact,
                               Map<String, List<IndexedGtRecipe>> gtByFluidName,
                               Map<Item, List<IndexedGtRecipe>> gtByItem) {
        if (!GtMachineInspector.isGregTechLoaded()) return 0;
        int total = 0;
        try {
            for (RecipeMap<?> map : RecipeMap.ALL_RECIPE_MAPS.values()) {
                if (map == null || map.unlocalizedName == null || map.unlocalizedName.isEmpty()) continue;
                String mapName = map.unlocalizedName;
                if (SKIPPED_RECIPE_MAPS.contains(mapName)) continue;

                boolean isCanner = CANNER_MAP.equals(mapName);
                boolean isArcFurnaceMap = mapName.contains("arcfurnace");
                boolean isCauldronMap = "gt.recipe.cauldron".equals(mapName);

                for (GTRecipe r : map.getAllRecipes()) {
                    if (r == null || !r.mEnabled || r.mHidden || (!isCauldronMap && r.mFakeRecipe)) continue;
                    // 跳过仅限太空低重力环境运行的配方
                    if (Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.LOW_GRAVITY, Boolean.FALSE))) {
                        continue;
                    }
                    // 用户指令 / Bug #97a：按三级分类精确过滤回收配方：
                    //   第一级（显式白名单）：红砖/地狱砖/玻璃/粘土/木头/石头/砂岩/石英/黑曜石
                    //          -> 即使被 GT5U 标记为 RECYCLE 也始终放行（例如：红砖 -> 砖粉）！
                    //   第二级（显式黑名单）：机器/外壳/框架/工具/护甲/GT 加工零件（meta >= 17000）
                    //          -> 在粉碎/重熔/烧炼配方表中一律拦截屏蔽！
                    //   第三级（默认策略）：跳过其余带有 GTRecipeConstants.RECYCLE 标记的配方。
                    boolean gtTaggedRecycle = Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.RECYCLE, Boolean.FALSE));
                    if (gtTaggedRecycle && !isLegitForwardCrushingRecipe(mapName, r)) {
                        continue;
                    }
                    if (isArcFurnaceMap || mapName.contains("macerator") || mapName.contains("fluidextractor")
                            || mapName.contains("extractor") || mapName.contains("hammer") || mapName.contains("alloysmelter")) {
                        if (isUndesirableDecompressionRecipe(mapName, r)) {
                            continue;
                        }
                    }
                    boolean hasItemIn = r.mInputs != null && r.mInputs.length > 0;
                    boolean hasFluidIn = r.mFluidInputs != null && r.mFluidInputs.length > 0;
                    boolean hasSpecialIn = hasValidSpecialItem(r.mSpecialItems);
                    if (!hasItemIn && !hasFluidIn && !hasSpecialIn) continue;
                    // 预检测输入中是否包含满流体容器，供下方过滤「排空满单元换取空单元」的反向配方（FIX-028）
                    boolean hasFilledContainerInput = hasAnyFilledFluidContainerInput(r);

                    // 包括低概率副产物，例如闪锌矿电解的第三槽有 9.17% 概率出镓粉。
                    // 规划时仍要检查实际机器有没有对应的输出槽。
                    if (r.mOutputs != null) {
                        for (int i = 0; i < r.mOutputs.length; i++) {
                            ItemStack outStack = r.mOutputs[i];
                            if (outStack == null || outStack.getItem() == null || outStack.stackSize <= 0) continue;
                            int chance = (r.mOutputChances != null && i < r.mOutputChances.length) ? r.mOutputChances[i] : 10000;
                            if (chance <= 0) continue;
                            // 保留原生装罐配方，只拦截为了空容器去倒空满单元的反向路线。
                            if (ContainerCanningFilterPolicy.shouldSkipFilledToEmptyContainerOutput(
                                    ItemKeyAdapter.isEmptyFluidContainer(outStack), hasFilledContainerInput)) {
                                continue;
                            }

                            Item item = outStack.getItem();
                            ItemMetaKey key = exactKey(item, outStack.getItemDamage());
                            IndexedGtRecipe entry = new IndexedGtRecipe(mapName, r, i);
                            gtByExact.computeIfAbsent(key, k -> new ArrayList<>(4)).add(entry);
                            List<IndexedGtRecipe> byItem = gtByItem.computeIfAbsent(item, k -> new ArrayList<>(4));
                            if (byItem.size() < 256) {
                                byItem.add(entry);
                            }
                            // 若机器产出装满流体的单元（例如单方块电解机 -> 氧气单元/氢气单元），
                            // 同时将其索引到对应流体名称名下，以便下游流体工序可直接倾倒使用！
                            if (!isCanner) {
                                FluidStack cellFluid = ItemKeyAdapter.getContainedFluid(outStack);
                                if (cellFluid != null && cellFluid.getFluid() != null && cellFluid.amount > 0) {
                                    String fname = cellFluid.getFluid().getName().toLowerCase(Locale.ROOT);
                                    gtByFluidName.computeIfAbsent(fname, k -> new ArrayList<>(4))
                                            .add(new IndexedGtRecipe(mapName, r, 10000 + i));
                                }
                            }
                            total++;
                        }
                    }

                    // 装罐机也有真实的流体产出，例如炽热之泪瓶。只排除上面满单元映射回原液的自循环。
                    if (r.mFluidOutputs != null) {
                        for (int i = 0; i < r.mFluidOutputs.length; i++) {
                            FluidStack fs = r.mFluidOutputs[i];
                            if (fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
                            int chance = (r.mFluidOutputChances != null && i < r.mFluidOutputChances.length)
                                    ? r.mFluidOutputChances[i] : 10000;
                            if (chance < 10000) continue;

                            String fname = fs.getFluid().getName().toLowerCase(Locale.ROOT);
                            IndexedGtRecipe entry = new IndexedGtRecipe(mapName, r, -1 - i);
                            gtByFluidName.computeIfAbsent(fname, k -> new ArrayList<>(4)).add(entry);
                            total++;
                        }
                    }
                }
            }
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.warn("Error indexing GregTech RecipeMaps: {}", e.getMessage());
        }
        return total;
    }

    /**
     * 纯可测策略（[FIX-067 / 反馈-08]）：区分无意义的「单槽 1:1 换皮配方」与「含共享矿辞（如 {@code treeSapling}）的正向合成/杂交树苗配方」，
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
     * 纯可测策略（[FIX-028 / BUG-028]）：拦截装罐机（{@code gt.recipe.canner}）
     * 等机器中通过排空满流体单元（如 {@code 氯单元 -> 空单元}）来生产空流体容器的反向配方，
     * 防止在合成满流体单元或前置通用流体单元（UFC）时产生「靠排空目标氯单元来供应造氯单元所需的空单元」自依赖死锁！
     */
    public static final class ContainerCanningFilterPolicy {
        private ContainerCanningFilterPolicy() {}

        /** 当产物为空流体容器且输入端消耗了满流体容器时返回 {@code true}，予以跳过拦截。 */
        public static boolean shouldSkipFilledToEmptyContainerOutput(boolean outputIsEmptyFluidContainer,
                                                                     boolean anyInputIsFilledFluidContainer) {
            return outputIsEmptyFluidContainer && anyInputIsFilledFluidContainer;
        }
    }

    /** 检查 GT 配方固体输入槽中是否包含任何已盛装流体的满流体容器物品（FIX-028）。 */
    private static boolean hasAnyFilledFluidContainerInput(GTRecipe r) {
        if (r == null || r.mInputs == null) return false;
        for (ItemStack in : r.mInputs) {
            if (in != null && in.getItem() != null && in.stackSize > 0
                    && ItemKeyAdapter.getContainedFluid(in) != null) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private int indexFurnaceRecipes(Map<ItemMetaKey, List<IndexedFurnace>> furnaceByExact,
                                    Map<Item, List<IndexedFurnace>> furnaceByItem) {
        int total = 0;
        Map<ItemStack, ItemStack> smelting = FurnaceRecipes.smelting().getSmeltingList();
        if (smelting == null) return 0;
        Set<ItemMetaKey> inputKeys = new HashSet<>();
        Set<ItemMetaKey> duplicateKeys = new HashSet<>();
        for (ItemStack in : smelting.keySet()) {
            if (in == null || in.getItem() == null) continue;
            ItemMetaKey key = exactKey(in.getItem(), in.getItemDamage());
            if (!inputKeys.add(key)) duplicateKeys.add(key);
        }
        for (Map.Entry<ItemStack, ItemStack> e : smelting.entrySet()) {
            ItemStack in = e.getKey();
            ItemStack out = e.getValue();
            if (in == null || in.getItem() == null || out == null || out.getItem() == null || out.stackSize <= 0) continue;
            // 彻底剔除所有熔炉回收/拆解配方（如板/齿轮/工具/护甲/机器 -> 金属锭）
            if (isFurnaceRecycleInput(in)) continue;
            // 原版表可以同时包含通配和精确条目。只对有歧义的条目查询实际生效的产物，
            // 避免索引整个熔炼表时重复线性扫描每一条普通配方。
            List<ItemKey> wildcardInputs = Collections.emptyList();
            if (in.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
                wildcardInputs = new ArrayList<>();
                addFurnaceInputIfMatching(in, out, wildcardInputs);
                if (wildcardInputs.isEmpty()) continue;
            } else if (duplicateKeys.contains(exactKey(in.getItem(), in.getItemDamage()))
                    || inputKeys.contains(exactKey(in.getItem(), OreDictionary.WILDCARD_VALUE))) {
                if (!ItemStack.areItemStacksEqual(FurnaceRecipes.smelting().getSmeltingResult(in), out)) continue;
            }
            Item item = out.getItem();
            IndexedFurnace entry = new IndexedFurnace(in, out, wildcardInputs);
            furnaceByExact.computeIfAbsent(exactKey(item, out.getItemDamage()), k -> new ArrayList<>(2)).add(entry);
            furnaceByItem.computeIfAbsent(item, k -> new ArrayList<>(2)).add(entry);
            total++;
        }
        return total;
    }

    private int indexCraftingRecipes(Map<ItemMetaKey, List<IRecipe>> craftByExact,
                                     Map<Item, List<IRecipe>> craftByItem) {
        int total = 0;
        @SuppressWarnings("unchecked")
        List<IRecipe> recipes = CraftingManager.getInstance().getRecipeList();
        if (recipes == null) return 0;
        Map<ItemMetaKey, Integer> primaryEndIdx = new HashMap<>();
        Map<ItemMetaKey, Integer> preferredEndIdx = new HashMap<>();
        for (IRecipe recipe : recipes) {
            if (recipe == null) continue;
            ItemStack out = recipe.getRecipeOutput();
            if (out == null || out.getItem() == null || out.stackSize <= 0) continue;
            Item item = out.getItem();
            ItemMetaKey key = exactKey(item, out.getItemDamage());
            List<IRecipe> bucket = craftByExact.computeIfAbsent(key, k -> new ArrayList<>(2));
            // 对于 GT MetaGeneratedTools（400+ 种材质共用同一 meta），将常见主材质
            // （铁/青铜/钢/锻铁/燧石/木）严格排在次要金属（银/金/铝/铅）之前。
            if (isGtMetaTool(item) && hasPrimaryToolMaterial(out)) {
                int insertAt = primaryEndIdx.getOrDefault(key, 0);
                bucket.add(insertAt, recipe);
                primaryEndIdx.put(key, insertAt + 1);
                preferredEndIdx.put(key, Math.max(insertAt + 1, preferredEndIdx.getOrDefault(key, 0) + 1));
            } else if (isGtMetaTool(item) && hasExplicitPreferredToolMaterial(out)) {
                int insertAt = preferredEndIdx.getOrDefault(key, primaryEndIdx.getOrDefault(key, 0));
                bucket.add(insertAt, recipe);
                preferredEndIdx.put(key, insertAt + 1);
            } else {
                bucket.add(recipe);
            }
            List<IRecipe> byItem = craftByItem.computeIfAbsent(item, k -> new ArrayList<>(4));
            if (byItem.size() < MAX_CRAFT_RECIPES_PER_ITEM) {
                byItem.add(recipe);
            }
            total++;
        }
        return total;
    }

    private static boolean isGtMetaTool(Item item) {
        if (item == null) return false;
        String cls = item.getClass().getName();
        return cls.contains("MetaGeneratedTool") || cls.contains("GT_MetaGenerated_Tool");
    }

    private static boolean hasPrimaryToolMaterial(ItemStack toolStack) {
        if (toolStack == null || !toolStack.hasTagCompound()) return false;
        NBTTagCompound tag = toolStack.getTagCompound();
        if (tag.hasKey("GT.ToolStats")) {
            NBTTagCompound stats = tag.getCompoundTag("GT.ToolStats");
            String primary = stats.getString("PrimaryMaterial");
            return primary != null && PRIMARY_TOOL_MATERIALS.contains(primary);
        }
        return false;
    }

    private static boolean hasExplicitPreferredToolMaterial(ItemStack toolStack) {
        if (toolStack == null || !toolStack.hasTagCompound()) return false;
        NBTTagCompound tag = toolStack.getTagCompound();
        if (tag.hasKey("GT.ToolStats")) {
            NBTTagCompound stats = tag.getCompoundTag("GT.ToolStats");
            String primary = stats.getString("PrimaryMaterial");
            return primary != null && PREFERRED_TOOL_MATERIALS.contains(primary);
        }
        return false;
    }

    private static boolean isPreferredToolMaterial(ItemStack toolStack) {
        if (toolStack == null) return false;
        if (!toolStack.hasTagCompound()) return true; // 保留动态 NBT 工具合成配方（切勿误删全部 GT 工具！）
        NBTTagCompound tag = toolStack.getTagCompound();
        if (tag.hasKey("GT.ToolStats")) {
            NBTTagCompound stats = tag.getCompoundTag("GT.ToolStats");
            String primary = stats.getString("PrimaryMaterial");
            if (primary == null || primary.isEmpty()) return true;
            return PREFERRED_TOOL_MATERIALS.contains(primary);
        }
        return true;
    }

    @Override
    public List<RecipeStep> findRecipesProducing(ItemKey target) {
        if (target == null) return Collections.emptyList();
        List<RecipeStep> lineRecipes = ProductionLineRecipeBridge.findRecipesProducing(target);
        String cacheKey = target.canonicalKey();
        RecipeIndexSnapshot snap = ensureIndexedSnapshot();
        List<RecipeStep> cached = snap.resolvedCache.get(cacheKey);
        if (cached != null) {
            if (lineRecipes.isEmpty()) return cached;
            List<RecipeStep> merged = new ArrayList<>(lineRecipes.size() + cached.size());
            merged.addAll(lineRecipes);
            merged.addAll(cached);
            return Collections.unmodifiableList(merged);
        }

        List<RecipeStep> found = new ArrayList<>();
        if (target.isFluid()) {
            List<IndexedGtRecipe> indexed = snap.gtByFluidName.get(target.getFluidName());
            if (ProductionPlanner.isMoltenPolyethylene(target) && GtMachineInspector.isGregTechLoaded()) {
                indexed = withLivePolymerizationRecipes(indexed, target.getFluidName());
            }
            collectGtFromIndex(indexed, found);
            collectRailcraftCokeOvenRecipes(snap, target, found);
            collectWaterFillRecipes(target, found);
            List<RecipeStep> unmod = Collections.unmodifiableList(found);
            snap.resolvedCache.put(cacheKey, unmod);
            return mergeLineRecipes(lineRecipes, unmod);
        }
        if (target.isSmelteryFluid()) {
            found.addAll(TinkersRecipeBridge.findRecipesProducing(target));
            List<RecipeStep> unmod = Collections.unmodifiableList(found);
            snap.resolvedCache.put(cacheKey, unmod);
            return mergeLineRecipes(lineRecipes, unmod);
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
            snap.resolvedCache.put(cacheKey, Collections.emptyList());
            return lineRecipes.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(lineRecipes);
        }

        boolean hasFluidDiscriminator = hashIdx > 0 && target.registryId.indexOf("#fluid=", hashIdx) >= 0;
        boolean wildcard = target.meta == ItemKey.WILDCARD_META;
        ItemMetaKey exact = exactKey(targetItem, target.meta);

        NasaTier1RecipeBridge.collect(target, found);
        collectGtFromIndex(wildcard ? snap.gtByItem.get(targetItem) : snap.gtByExact.get(exact), found);
        collectFurnaceFromIndex(wildcard ? snap.furnaceByItem.get(targetItem) : snap.furnaceByExact.get(exact), found);
        collectCraftingFromIndex(wildcard ? snap.craftByItem.get(targetItem) : snap.craftByExact.get(exact), found);
        if (hasFluidDiscriminator && !found.isEmpty()) {
            // 剔除那些只产出空容器而非所请求的 #fluid=<name> 满流体单元的配方！
            found.removeIf(step -> step == null || !ItemKeyAdapter.MatchLogic.matchesKey(step.primaryOutput, target));
        }
        // Bug #9：跨模组撬棍统一 —— 无论用户点击的是 GT 撬棍还是任意铁路（Railcraft）撬棍，
        // 统一收集全部撬棍配方，以便 ProductionPlanner 根据现有库存自动选择最优材质合成！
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

        List<RecipeStep> unmod = Collections.unmodifiableList(found);
        snap.resolvedCache.put(cacheKey, unmod);
        return mergeLineRecipes(lineRecipes, unmod);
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
     * 零 Minecraft 依赖的 Tier-0 焦炉直取杂酚油满桶比例换算策略（[FIX-007]）。
     * 将单次产出 {@code fluidMbPerRecipe}（例如原木 {@code 250 mB}、煤炭 {@code 500 mB}）缩放至与容器容量
     * {@code containerCapacityMb}（{@code 1000 mB}）的最小整数公倍数，使无 LV 流体装罐机时即可在焦炉直接灌装粘土桶/铁桶。
     */
    public static final class CokeOvenBucketPolicy {
        /** Tier-0 焦炉输出槽直取满杂酚油桶合成配方的专用 ID 前缀。 */
        public static final String COKE_BUCKET_PREFIX = "coke_bucket:";
        /** 单流体输出 GT5u 机器输出槽直灌满流体容器合成配方的专用 ID 前缀（FIX-027）。 */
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
         * 电解机、蒸馏室、化学反应釜）的输出槽直灌容器批次换算策略（[FIX-027 / BUG-027]）。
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
            // [FIX-007]：Tier-0 / 蒸汽时代尚无 LV 流体装罐机时，支持直接在 GT5u 焦炉（gt.recipe.cokeoven）
            // 内烧制原木/煤炭并用空粘土桶/铁桶/单元从焦炉输出流体槽直取满杂酚油桶！
            if ("creosote".equalsIgnoreCase(contained.getFluid().getName())
                    && contained.amount == FluidContainerRegistry.BUCKET_VOLUME) {
                int cokeIdx = 0;
                for (RecipeStep base : fluidProducers) {
                    if (base == null || base.kind != RecipeStep.Kind.GT_MACHINE
                            || !"gt.recipe.cokeoven".equals(base.machineId)) {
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
                            "coke_bucket:" + target.canonicalKey() + ":" + (cokeIdx++),
                            RecipeStep.Kind.GT_MACHINE,
                            "gt.recipe.cokeoven",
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

            // [FIX-027 / BUG-027]：支持所有单流体槽输出（actualFluidOutputSlots == 1）的 GT5u 机器通过 ModularUI 2
            // FluidSlotSyncHandler（FluidInteractions.getFullFluidContainer）直接用空单元/空桶从机器输出流体槽灌取目标满容器
            // （例如 LV 基础离心机运行 5x 压缩空气单元 -> 3900L 氮气 -> 直接灌装氮单元 gregtech:gt.metaitem.01:30012，无需额外流体装罐机）！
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
                    net.minecraftforge.fluids.FluidStack fluidOut =
                            (net.minecraftforge.fluids.FluidStack) rec.getClass().getMethod("getFluidOutput").invoke(rec);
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
                                solidOutKey, solidAmt, extras));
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
                                fluidOutKey, fluidAmt, extras));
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

    /**
     * 纯 Java 辅助方法：在完整的 {@code completeInputs} 列表（全部物品输入 + 特殊槽物品 + 全部流体输入）组装完毕之后，
     * 再展开不同流体用量的替代方案（{@code :flalt}），确保第 2、第 3 个流体输入槽绝不会丢失！
     */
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

    private static boolean hasValidSpecialItem(Object specialItems) {
        if (specialItems == null) return false;
        if (specialItems instanceof ItemStack) {
            return ((ItemStack) specialItems).getItem() != null;
        }
        if (specialItems instanceof ItemStack[]) {
            for (ItemStack st : (ItemStack[]) specialItems) {
                if (st != null && st.getItem() != null) return true;
            }
            return false;
        }
        if (specialItems instanceof Iterable) {
            for (Object o : (Iterable<?>) specialItems) {
                if (o instanceof ItemStack && ((ItemStack) o).getItem() != null) return true;
            }
        }
        return false;
    }

    private static List<ItemStack> extractSpecialItemStacks(Object specialItems) {
        if (specialItems == null) return Collections.emptyList();
        if (specialItems instanceof ItemStack) {
            ItemStack st = (ItemStack) specialItems;
            return st.getItem() != null ? Collections.singletonList(st) : Collections.emptyList();
        }
        if (specialItems instanceof ItemStack[]) {
            ItemStack[] arr = (ItemStack[]) specialItems;
            List<ItemStack> out = new ArrayList<>(arr.length);
            for (ItemStack st : arr) {
                if (st != null && st.getItem() != null) out.add(st);
            }
            return out;
        }
        if (specialItems instanceof Iterable) {
            List<ItemStack> out = new ArrayList<>();
            for (Object o : (Iterable<?>) specialItems) {
                if (o instanceof ItemStack && ((ItemStack) o).getItem() != null) {
                    out.add((ItemStack) o);
                }
            }
            return out;
        }
        return Collections.emptyList();
    }

    // 首次解析 PE 时对照单方块化反的当前注册表。只补预热快照遗漏的流体槽，
    // 不把返还的空单元当成目标，也不在整合包移除配方时凭空补写配方。
    private static List<IndexedGtRecipe> withLivePolymerizationRecipes(List<IndexedGtRecipe> indexed, String fluid) {
        String machine = "gt.recipe.chemicalreactor";
        RecipeMap<?> map = RecipeMap.ALL_RECIPE_MAPS.get(machine);
        if (map == null) return indexed;
        List<IndexedGtRecipe> merged = indexed == null ? new ArrayList<>() : new ArrayList<>(indexed);
        Set<GTRecipe> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (IndexedGtRecipe entry : merged) {
            if (entry.outputIdx < 0 && machine.equals(entry.recipeMapName)) seen.add(entry.recipe);
        }
        int before = seen.size();
        for (GTRecipe recipe : map.getAllRecipes()) {
            if (recipe == null || seen.contains(recipe) || recipe.mFluidOutputs == null
                    || !recipe.mEnabled || recipe.mFakeRecipe || recipe.mHidden) continue;
            for (int i = 0; i < recipe.mFluidOutputs.length; i++) {
                FluidStack out = recipe.mFluidOutputs[i];
                if (out == null || out.getFluid() == null || out.amount <= 0
                        || !fluid.equalsIgnoreCase(out.getFluid().getName()) || recipe.getFluidOutputChance(i) < 10000) continue;
                if (Boolean.TRUE.equals(recipe.getMetadataOrDefault(GTRecipeConstants.LOW_GRAVITY, Boolean.FALSE))
                        || Boolean.TRUE.equals(recipe.getMetadataOrDefault(GTRecipeConstants.RECYCLE, Boolean.FALSE))) continue;
                merged.add(new IndexedGtRecipe(machine, recipe, -1 - i));
                seen.add(recipe);
                break;
            }
        }
        GtnhRtsMod.LOG.debug("PE single-block reactor recipes: {} indexed, {} added from GT", before, seen.size() - before);
        return merged;
    }

    private void collectGtFromIndex(List<IndexedGtRecipe> indexedList, List<RecipeStep> out) {
        if (indexedList == null || indexedList.isEmpty()) return;
        // 先按电压（mEUt）升序排列，防止 LV/MV/HV 早期配方被后期 UV/MAX 高压配方挤出候选列表！
        List<IndexedGtRecipe> sorted = new ArrayList<>(indexedList);
        sorted.sort((a, b) -> Integer.compare(a.recipe.mEUt, b.recipe.mEUt));

        Map<String, Integer> perMapCount = new HashMap<>();
        int added = 0;
        for (IndexedGtRecipe entry : sorted) {
            int cap = entry.outputIdx < 0 ? MAX_GT_FLUID_RECIPES_PER_MAP : MAX_GT_RECIPES_PER_MAP;
            int mapSoFar = perMapCount.getOrDefault(entry.recipeMapName, 0);
            if (mapSoFar >= cap) continue;
            GTRecipe r = entry.recipe;

            ItemKey matchedOutKey;
            int primaryOutCount;
            if (entry.outputIdx >= 10000) {
                // 流体单元形式的流体产出（例如电解机产出氧气单元 -> 可直接满足 fluid:oxygen 需求！）
                int itemIdx = entry.outputIdx - 10000;
                ItemStack cellStack = r.mOutputs[itemIdx];
                FluidStack cfs = ItemKeyAdapter.getContainedFluid(cellStack);
                matchedOutKey = ItemKeyAdapter.fromFluid(cfs);
                primaryOutCount = (cfs != null && cellStack != null) ? cfs.amount * cellStack.stackSize : 0;
            } else if (entry.outputIdx >= 0) {
                ItemStack outStack = r.mOutputs[entry.outputIdx];
                matchedOutKey = ItemKeyAdapter.fromStack(outStack);
                primaryOutCount = outStack != null ? outStack.stackSize : 0;
            } else {
                int flIdx = -1 - entry.outputIdx;
                FluidStack fs = r.mFluidOutputs[flIdx];
                matchedOutKey = ItemKeyAdapter.fromFluid(fs);
                primaryOutCount = fs != null ? fs.amount : 0;
            }
            if (matchedOutKey == null || primaryOutCount <= 0) continue;

            List<IngredientSpec> inputs = new ArrayList<>();
            int requiredCircuit = -1;
            boolean validInputs = true;

            // 物品输入（Bug #95 / #103：通过 GTRecipe_WithAlt.mOreDictAlt/mOreDictIds、
            // GTOreDictUnificator.getAssociation 以及 Forge OreDict 通配符家族进行通用 GT5U 通配符展开）
            if (r.mInputs != null) {
                for (int inIdx = 0; inIdx < r.mInputs.length; inIdx++) {
                    ItemStack inStack = r.mInputs[inIdx];
                    if (inStack == null || inStack.getItem() == null) continue;
                    ItemKey inKey = ItemKeyAdapter.fromStack(inStack);
                    if (inKey == null) {
                        validInputs = false;
                        break;
                    }
                    if (isGtProgrammedCircuit(inStack)) {
                        requiredCircuit = inStack.getItemDamage();
                        inputs.add(IngredientSpec.circuit(requiredCircuit));
                    } else if (inStack.stackSize == 0) {
                        List<ItemKey> oreAlts = expandGtRecipeInputKeys(r, inIdx, inStack, inKey);
                        if (oreAlts != null && !oreAlts.isEmpty()) {
                            inputs.add(IngredientSpec.tool(oreAlts, inKey.displayName));
                        } else {
                            inputs.add(IngredientSpec.nonConsumedCatalyst(inKey));
                        }
                    } else {
                        List<ItemKey> oreAlts = expandGtRecipeInputKeys(r, inIdx, inStack, inKey);
                        if (oreAlts != null && !oreAlts.isEmpty()) {
                            inputs.add(IngredientSpec.consumedAny(oreAlts, inStack.stackSize, inKey.displayName));
                        } else {
                            inputs.add(IngredientSpec.consumed(inKey, inStack.stackSize));
                        }
                    }
                }
            }

            // 特殊槽位催化剂/工具输入（r.mSpecialItems：支持单个 ItemStack 或 ItemStack[]）
            if (validInputs && r.mSpecialItems != null) {
                List<ItemStack> specialStacks = extractSpecialItemStacks(r.mSpecialItems);
                if (!specialStacks.isEmpty()) {
                    if (specialStacks.size() == 1 && isGtProgrammedCircuit(specialStacks.get(0))) {
                        if (requiredCircuit < 0) {
                            requiredCircuit = specialStacks.get(0).getItemDamage();
                            inputs.add(IngredientSpec.circuit(requiredCircuit));
                        }
                    } else {
                        List<ItemKey> spAlts = new ArrayList<>();
                        String spLabel = null;
                        for (ItemStack sp : specialStacks) {
                            if (isGtProgrammedCircuit(sp)) continue;
                            ItemKey spKey = ItemKeyAdapter.fromStack(sp);
                            if (spKey == null) continue;
                            if (spLabel == null) spLabel = spKey.displayName;
                            List<ItemKey> expanded = expandGtRecipeInputKeys(r, -1, sp, spKey);
                            if (expanded != null && !expanded.isEmpty()) {
                                for (ItemKey ek : expanded) {
                                    if (!spAlts.contains(ek) && spAlts.size() < MAX_ORE_ALTERNATIVES) {
                                        spAlts.add(ek);
                                    }
                                }
                            } else if (!spAlts.contains(spKey) && spAlts.size() < MAX_ORE_ALTERNATIVES) {
                                spAlts.add(spKey);
                            }
                        }
                        if (spAlts.isEmpty()) {
                            validInputs = false;
                        } else if (spAlts.size() == 1) {
                            inputs.add(IngredientSpec.nonConsumedCatalyst(spAlts.get(0)));
                        } else {
                            inputs.add(IngredientSpec.tool(spAlts, spLabel != null ? spLabel : spAlts.get(0).displayName));
                        }
                    }
                }
            }

            // 流体输入（Bug #103：在收集完全部流体槽位后，一并展开 GTRecipe.mAltFluidInputs 通配流体替代项！）
            boolean isCauldronMap = "gt.recipe.cauldron".equals(entry.recipeMapName);
            List<Integer> diffAltSpecIndices = null;
            List<List<IngredientSpec>> diffAltSpecLists = null;
            if (validInputs && !isCauldronMap && r.mFluidInputs != null) {
                for (int flIdx = 0; flIdx < r.mFluidInputs.length; flIdx++) {
                    FluidStack flIn = r.mFluidInputs[flIdx];
                    if (flIn == null || flIn.getFluid() == null || flIn.amount <= 0) continue;
                    ItemKey flKey = ItemKeyAdapter.fromFluid(flIn);
                    if (flKey == null) {
                        validInputs = false;
                        break;
                    }
                    List<ItemKey> sameAmtAlts = new ArrayList<>();
                    sameAmtAlts.add(flKey);
                    List<IngredientSpec> diffAmtSpecs = null;
                    if (r.mAltFluidInputs != null && flIdx < r.mAltFluidInputs.length && r.mAltFluidInputs[flIdx] != null) {
                        for (FluidStack altFl : r.mAltFluidInputs[flIdx]) {
                            if (altFl == null || altFl.getFluid() == null || altFl.amount <= 0) continue;
                            ItemKey altKey = ItemKeyAdapter.fromFluid(altFl);
                            if (altKey == null) continue;
                            if (altFl.amount == flIn.amount) {
                                if (!sameAmtAlts.contains(altKey)) sameAmtAlts.add(altKey);
                            } else {
                                if (diffAmtSpecs == null) diffAmtSpecs = new ArrayList<>(3);
                                if (diffAmtSpecs.size() < 3) {
                                    diffAmtSpecs.add(IngredientSpec.consumed(altKey, altFl.amount));
                                }
                            }
                        }
                    }
                    int specIndex = inputs.size();
                    if (sameAmtAlts.size() > 1) {
                        inputs.add(IngredientSpec.consumedAny(sameAmtAlts, flIn.amount, flKey.displayName));
                    } else {
                        inputs.add(IngredientSpec.consumed(flKey, flIn.amount));
                    }
                    if (diffAmtSpecs != null && !diffAmtSpecs.isEmpty()) {
                        if (diffAltSpecIndices == null) {
                            diffAltSpecIndices = new ArrayList<>(2);
                            diffAltSpecLists = new ArrayList<>(2);
                        }
                        diffAltSpecIndices.add(specIndex);
                        diffAltSpecLists.add(diffAmtSpecs);
                    }
                }
            }
            if (!validInputs || inputs.isEmpty()) continue;

            List<List<IngredientSpec>> extraAltFluidInputVariants = (diffAltSpecIndices != null)
                    ? expandDiffAmountFluidVariants(inputs, diffAltSpecIndices, diffAltSpecLists)
                    : Collections.emptyList();

            // 额外物品与流体副产物（仅记录 100% 必掉产出）
            // 注意：切勿同时追加满流体单元 ItemKey（#fluid=...）和独立的 fluid:... mB 条目 ——
            // 满流体单元 ItemKey 本身已能同时满足单元物品需求与 fluid:... 流体需求，重复添加会导致凭空双倍造物！
            List<RecipeStep.ItemAmount> extras = new ArrayList<>();
            int skipItemIdx = entry.outputIdx >= 10000 ? (entry.outputIdx - 10000) : entry.outputIdx;
            if (r.mOutputs != null) {
                for (int i = 0; i < r.mOutputs.length; i++) {
                    if (skipItemIdx >= 0 && i == skipItemIdx) continue;
                    ItemStack extra = r.mOutputs[i];
                    if (extra != null && extra.stackSize > 0) {
                        int chance = (r.mOutputChances != null && i < r.mOutputChances.length) ? r.mOutputChances[i] : 10000;
                        if (chance >= 10000) {
                            ItemKey ek = ItemKeyAdapter.fromStack(extra);
                            if (ek != null) {
                                extras.add(new RecipeStep.ItemAmount(ek, extra.stackSize));
                            }
                        }
                    }
                }
            }
            if (r.mFluidOutputs != null) {
                int skipFlIdx = entry.outputIdx < 0 ? (-1 - entry.outputIdx) : -1;
                for (int i = 0; i < r.mFluidOutputs.length; i++) {
                    if (i == skipFlIdx) continue;
                    FluidStack extraFl = r.mFluidOutputs[i];
                    if (extraFl != null && extraFl.getFluid() != null && extraFl.amount > 0) {
                        int chance = (r.mFluidOutputChances != null && i < r.mFluidOutputChances.length)
                                ? r.mFluidOutputChances[i] : 10000;
                        if (chance >= 10000) {
                            ItemKey ek = ItemKeyAdapter.fromFluid(extraFl);
                            if (ek != null) {
                                extras.add(new RecipeStep.ItemAmount(ek, extraFl.amount));
                            }
                        }
                    }
                }
            }

            int reqHeat = 0;
            try {
                Integer h = r.getMetadataOrDefault(GTRecipeConstants.COIL_HEAT, 0);
                if (h != null && h > 0) {
                    reqHeat = h;
                } else if (entry.recipeMapName.contains("blastfurnace") && r.mSpecialValue > 0) {
                    reqHeat = r.mSpecialValue;
                }
            } catch (Throwable ignored) {}

            boolean reqCleanroom = false;
            boolean isRecycle = false;
            try {
                reqCleanroom = Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.CLEANROOM, Boolean.FALSE));
                isRecycle = Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.RECYCLE, Boolean.FALSE));
            } catch (Throwable ignored) {}

            int outChance = 10000;
            if (skipItemIdx >= 0 && r.mOutputChances != null && skipItemIdx < r.mOutputChances.length) {
                // 满单元按所含流体查询时，仍继承原物品槽的概率。
                outChance = r.mOutputChances[skipItemIdx];
            }
            boolean isDtMap = entry.recipeMapName.contains("distillationtower");
            int actualFlOutSlots = isCauldronMap ? 0
                    : (isDtMap ? countValidFluids(r.mFluidOutputs) : countGuaranteedFluids(r.mFluidOutputs, r.mFluidOutputChances));
            int primaryOutSlotIdx = entry.outputIdx >= 10000
                    ? (entry.outputIdx - 10000)
                    : Math.max(0, entry.outputIdx);
            int minTier = isCauldronMap ? 0 : RecipeStep.euToTier(r.mEUt);
            RecipeStep.Kind stepKind = isCauldronMap ? RecipeStep.Kind.CAULDRON_WASH : RecipeStep.Kind.GT_MACHINE;
            // outputIdx >= 10000 表示由机器产出的满流体单元反向映射出的流体生产步骤，使用 gt_cellfl: 前缀防止被储罐直灌二次套娃包装
            String rid = (entry.outputIdx >= 10000 ? "gt_cellfl:" : "gt:")
                    + entry.recipeMapName + ":" + added + ":" + matchedOutKey.canonicalKey();
            out.add(new RecipeStep(
                    rid,
                    stepKind,
                    entry.recipeMapName,
                    minTier,
                    requiredCircuit,
                    reqHeat,
                    reqCleanroom,
                    isRecycle,
                    outChance,
                    actualFlOutSlots,
                    primaryOutSlotIdx,
                    isCauldronMap ? 10 : Math.max(1, r.mDuration),
                    inputs,
                    Collections.emptyList(),
                    false,
                    matchedOutKey,
                    primaryOutCount,
                    extras
            ));
            if (!extraAltFluidInputVariants.isEmpty()) {
                int vIdx = 0;
                for (List<IngredientSpec> altInputs : extraAltFluidInputVariants) {
                    out.add(new RecipeStep(
                            rid + ":flalt" + (vIdx++),
                            stepKind,
                            entry.recipeMapName,
                            minTier,
                            requiredCircuit,
                            reqHeat,
                            reqCleanroom,
                            isRecycle,
                            outChance,
                            actualFlOutSlots,
                            primaryOutSlotIdx,
                            isCauldronMap ? 10 : Math.max(1, r.mDuration),
                            altInputs,
                            Collections.emptyList(),
                            false,
                            matchedOutKey,
                            primaryOutCount,
                            extras
                    ));
                }
            }
            perMapCount.put(entry.recipeMapName, mapSoFar + 1);
            added++;
        }
    }

    private void collectFurnaceFromIndex(List<IndexedFurnace> list, List<RecipeStep> out) {
        if (list == null || list.isEmpty()) return;
        // 熔炉回收类输入已在 indexFurnaceRecipes 阶段提前过滤剔除！
        int limit = Math.min(256, list.size());
        emitFurnaceSteps(list.subList(0, limit), false, out);
    }

    private void emitFurnaceSteps(List<IndexedFurnace> list, boolean isRecycle, List<RecipeStep> out) {
        int cookTicks = CutCornersFurnaceTiming.currentTicks();
        for (IndexedFurnace f : list) {
            ItemKey inKey = ItemKeyAdapter.fromStack(f.input);
            ItemKey outKey = ItemKeyAdapter.fromStack(f.output);
            if (inKey == null || outKey == null) continue;
            List<ItemKey> oreAlts = expandFurnaceOreInputKeys(f.input, f.output);
            if (oreAlts.isEmpty()) continue;
            IngredientSpec inSpec = IngredientSpec.consumedAny(oreAlts, 1, inKey.displayName);

            out.add(new RecipeStep(
                    "furnace:" + inKey.canonicalKey() + "->" + outKey.canonicalKey(),
                    RecipeStep.Kind.SMELTING,
                    "vanilla:furnace",
                    0,
                    -1,
                    0,
                    false,
                    isRecycle,
                    cookTicks,
                    Collections.singletonList(inSpec),
                    Collections.emptyList(),
                    false,
                    outKey,
                    f.output.stackSize,
                    Collections.emptyList()
            ));
        }
    }

    /**
     * 为原版熔炉烧炼配方展开同材质矿辞等价原料（如 {@code dustIron} 同时兼容 GT 铁粉与 EIO 铁粉，FIX-068），
     * 并将原键与 {@code gregtech:} 官方统一变体排在前列。
     */
    private static List<ItemKey> expandFurnaceOreInputKeys(ItemStack inStack, ItemStack expectedOutput) {
        List<ItemKey> alts = new ArrayList<>();
        addFurnaceInputIfMatching(inStack, expectedOutput, alts);
        if (alts.isEmpty()) return alts;
        try {
            int[] ids = OreDictionary.getOreIDs(inStack);
            if (ids != null) {
                for (int id : ids) {
                    String tag = OreDictionary.getOreName(id);
                    if (!isSmeltingOreExpandableTag(tag) || !OreDictionary.doesOreNameExist(tag)) continue;
                    List<ItemStack> ores = OreDictionary.getOres(tag);
                    if (ores == null) continue;
                    // 优先加入 gregtech: 官方变体，再加入其余跨模组等价变体
                    for (ItemStack ore : ores) {
                        if (ore != null && ore.getItem() != null) {
                            String rn = ItemKeyAdapter.getCachedRegistryId(ore.getItem());
                            if (rn != null && rn.startsWith("gregtech:")) {
                                addFurnaceInputIfMatching(ore, expectedOutput, alts);
                            }
                        }
                        if (alts.size() >= MAX_ORE_ALTERNATIVES) break;
                    }
                    for (ItemStack ore : ores) {
                        addFurnaceInputIfMatching(ore, expectedOutput, alts);
                        if (alts.size() >= MAX_ORE_ALTERNATIVES) break;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return alts;
    }

    private static void addFurnaceInputIfMatching(ItemStack candidate, ItemStack expectedOutput, List<ItemKey> alts) {
        if (candidate == null || candidate.getItem() == null || alts.size() >= MAX_ORE_ALTERNATIVES) return;
        if (candidate.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
            // 某个具体 meta 可能覆盖通配烧炼配方，只加入查过产物的具体变体。
            Item item = candidate.getItem();
            addConcreteFurnaceInput(new ItemStack(item, 1, 0), expectedOutput, alts);
            if (item.getHasSubtypes()) {
                List<ItemStack> variants = new ArrayList<>();
                try {
                    item.getSubItems(item, null, variants);
                } catch (LinkageError | RuntimeException ignored) {
                    return;
                }
                for (ItemStack variant : variants) {
                    addConcreteFurnaceInput(variant, expectedOutput, alts);
                    if (alts.size() >= MAX_ORE_ALTERNATIVES) break;
                }
            }
        } else {
            addConcreteFurnaceInput(candidate, expectedOutput, alts);
        }
    }

    private static void addConcreteFurnaceInput(ItemStack candidate, ItemStack expectedOutput, List<ItemKey> alts) {
        if (candidate == null || candidate.getItem() == null || candidate.getItemDamage() == OreDictionary.WILDCARD_VALUE) return;
        // 共享矿辞的粉末可以烧出不同的锭。按当前熔炉实际产物（含数量、meta 和 NBT）确认。
        ItemStack result = FurnaceRecipes.smelting().getSmeltingResult(candidate);
        if (ItemStack.areItemStacksEqual(result, expectedOutput)) addAltItemKey(candidate, alts);
    }

    private static boolean isSmeltingOreExpandableTag(String tag) {
        if (tag == null || tag.length() < 4) return false;
        return (tag.startsWith("dust") && !tag.startsWith("dustTiny") && !tag.startsWith("dustSmall"))
                || (tag.startsWith("ore") && !"ore".equals(tag))
                || tag.startsWith("crushed")
                || (tag.startsWith("ingot") && !tag.startsWith("ingotHot"));
    }

    private static boolean isFurnaceRecycleInput(ItemStack in) {
        if (in == null || in.getItem() == null) return false;
        Item item = in.getItem();
        if (item instanceof net.minecraft.item.ItemArmor
                || item instanceof net.minecraft.item.ItemTool
                || item instanceof net.minecraft.item.ItemSword
                || item instanceof net.minecraft.item.ItemHoe
                || item instanceof net.minecraft.item.ItemBow
                || isGtMetaTool(item)) {
            return true;
        }
        String reg = "";
        String unloc = "";
        String disp = "";
        StringBuilder oreTags = new StringBuilder();
        try {
            String rn = GameData.getItemRegistry().getNameForObject(item);
            if (rn != null) reg = stripModNamespace(rn);
        } catch (Throwable ignored) {}
        try {
            String u = in.getUnlocalizedName();
            if (u != null) unloc = u;
        } catch (Throwable ignored) {}
        try {
            String d = in.getDisplayName();
            if (d != null) disp = d;
        } catch (Throwable ignored) {}
        try {
            int[] ids = OreDictionary.getOreIDs(in);
            if (ids != null) {
                for (int id : ids) {
                    String tag = OreDictionary.getOreName(id);
                    if (tag != null) oreTags.append(' ').append(tag);
                }
            }
        } catch (Throwable ignored) {}
        return isFurnaceRecycleInputToken((reg + " " + unloc + " " + disp + oreTags).toLowerCase(Locale.ROOT));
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
                collectCraftingFromIndex(snap.craftByExact.get(exactKey(gtTool, 20)), extra);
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
                collectCraftingFromIndex(snap.craftByItem.get(rcItem), extra);
                for (RecipeStep r : extra) {
                    if (seenIds.add(r.recipeId)) found.add(r);
                }
            }
        }
    }

    private void collectCraftingFromIndex(List<IRecipe> list, List<RecipeStep> out) {
        if (list == null || list.isEmpty()) return;
        // Bug #9：保留所有优选 GT MetaGeneratedTool 工具材质（木/燧石/青铜/铁/锻铁/钢/
        // 大马士革钢/不锈钢/钴黄铜/钒钢/钛/钨钢等），使规划器能够从玩家现有库存中
        // 自动挑选最优的工具材质来制作锯子、锉刀、撬棍等工具！
        boolean hasAnyPreferredGtTool = false;
        for (IRecipe r : list) {
            if (r == null) continue;
            ItemStack o = r.getRecipeOutput();
            if (o != null && isGtMetaTool(o.getItem()) && isPreferredToolMaterial(o)) {
                hasAnyPreferredGtTool = true;
                break;
            }
        }
        int added = 0;
        for (IRecipe recipe : list) {
            if (added >= MAX_CRAFT_RECIPES_PER_ITEM) break;
            if (recipe == null) continue;
            ItemStack output = recipe.getRecipeOutput();
            if (output == null || output.stackSize <= 0) continue;
            if (hasAnyPreferredGtTool && isGtMetaTool(output.getItem()) && !isPreferredToolMaterial(output)) {
                continue;
            }
            ItemKey outKey = ItemKeyAdapter.fromStack(output);
            if (outKey == null) continue;

            RecipeStep parsed = parseCraftingRecipe(recipe, outKey, output.stackSize, added);
            if (parsed != null) {
                out.add(parsed);
                added++;
            }
        }
    }

    /** 为 GT MetaGeneratedTools 与铁路撬棍计算耐久/等级品质评分（Bug #9）。 */
    private static int computeToolQualityScore(ItemStack output) {
        if (output == null || output.getItem() == null) return 0;
        if (isGtMetaTool(output.getItem()) && output.hasTagCompound() && output.getTagCompound().hasKey("GT.ToolStats")) {
            NBTTagCompound stats = output.getTagCompound().getCompoundTag("GT.ToolStats");
            long maxDmg = stats.getLong("MaxDamage");
            if (maxDmg <= 0) maxDmg = stats.getInteger("MaxDamage");
            int quality = stats.getInteger("HarvestLevel");
            if (quality <= 0) quality = stats.getInteger("ToolQuality");
            int base = (int) Math.min(500_000L, Math.max(1L, maxDmg / 100L));
            return base + quality * 80;
        }
        String reg = GameData.getItemRegistry().getNameForObject(output.getItem());
        if ("Railcraft:tool.crowbar".equals(reg)) return 250;
        if ("Railcraft:tool.crowbar.reinforced".equals(reg)) return 512;
        if ("Railcraft:tool.crowbar.magic".equals(reg)) return 600;
        if ("Railcraft:tool.crowbar.void".equals(reg)) return 700;
        return 0;
    }

    private static boolean isGtProgrammedCircuit(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String reg = GameData.getItemRegistry().getNameForObject(stack.getItem());
        if (reg != null && reg.contains("integrated_circuit")) return true;
        try {
            String unloc = stack.getUnlocalizedName();
            return unloc != null && unloc.contains("integrated_circuit");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Bug #95 / #113 / #123：纯分类器，用于识别普通 GTRecipe 输入中属于严格等价功能家族的物品
     * （{@code dreamcraft:CircuitLV..UV} 电路占位物品与 {@code craftingLens*} 透镜），其成员在 GT5U 机器配方中始终可互换。
     *
     * <p>对于具体的 GT 电路物品（例如电路组装机配方中的良品集成电路 {@code gt.metaitem.03@32079}），
     * 在普通 {@link GTRecipe} 槽位上有意不将其扩展到整个 {@code circuit*} 同等级矿辞 ——
     * 因为 GT5U 仅当配方使用 {@code dreamcraft:Circuit*} 占位符或 {@link GTRecipe.GTRecipe_WithAlt}
     * （{@code mOreDictAlt}/{@code mOreDictIds}）时才接受任意同级电路！</p>
     */
    public static boolean isGtOreExpandableInput(String regId, java.util.Collection<String> oreTags) {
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

    private static boolean isExpandableGtOreTag(String regId, String tag) {
        if (tag == null || tag.isEmpty()) return false;
        if (tag.startsWith("craftingLens")) return true;
        return tag.startsWith("circuit") && regId != null && regId.startsWith("dreamcraft:Circuit");
    }

    /**
     * Bug #95 / #103 / #113 / #114：通用 GT5U 通配符输入展开器。
     * 综合查询 GT5U 原生的 {@link GTRecipe.GTRecipe_WithAlt#mOreDictAlt} / {@code mOreDictIds}、
     * {@link GTOreDictUnificator#getAssociation(ItemStack)}、Forge {@link OreDictionary#WILDCARD_VALUE}（32767）
     * 具体子物品以及严格等价的电路/透镜 OreDict 家族 —— 同时绝不错误地跨材质展开普通 {@link GTRecipe} 的特定材料槽位
     * （例如严禁混淆硅橡胶锭与普通橡胶锭）。
     */
    private static List<ItemKey> expandGtRecipeInputKeys(GTRecipe recipe, int inputIdx, ItemStack inStack, ItemKey primaryKey) {
        if (inStack == null || inStack.getItem() == null || primaryKey == null) return null;
        List<ItemKey> alts = new ArrayList<>();

        // 1. GT5U GTRecipe_WithAlt 显式声明的单槽替代物品堆叠与 OreDict ID
        if (recipe instanceof GTRecipe.GTRecipe_WithAlt) {
            GTRecipe.GTRecipe_WithAlt altRec = (GTRecipe.GTRecipe_WithAlt) recipe;
            if (altRec.mOreDictAlt != null && inputIdx >= 0 && inputIdx < altRec.mOreDictAlt.length
                    && altRec.mOreDictAlt[inputIdx] != null) {
                for (ItemStack altStack : altRec.mOreDictAlt[inputIdx]) {
                    addAltItemKey(altStack, alts);
                    if (alts.size() >= MAX_ORE_ALTERNATIVES) break;
                }
            }
            if (alts.size() < MAX_ORE_ALTERNATIVES && altRec.mOreDictIds != null
                    && inputIdx >= 0 && inputIdx < altRec.mOreDictIds.length && altRec.mOreDictIds[inputIdx] >= 0) {
                try {
                    String oreName = OreDictionary.getOreName(altRec.mOreDictIds[inputIdx]);
                    if (oreName != null && !oreName.isEmpty() && !"Unknown".equals(oreName)
                            && OreDictionary.doesOreNameExist(oreName)) {
                        List<ItemStack> ores = OreDictionary.getOres(oreName);
                        if (ores != null) {
                            for (ItemStack ore : ores) {
                                addAltItemKey(ore, alts);
                                if (alts.size() >= MAX_ORE_ALTERNATIVES) break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }

        // 2. Bug #114：Forge OreDictionary.WILDCARD_VALUE (32767) -> 展开为具体的 meta 0 及各子物品
        if (alts.size() < MAX_ORE_ALTERNATIVES && inStack.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
            Item item = inStack.getItem();
            addAltItemKey(new ItemStack(item, 1, 0), alts);
            if (item.getHasSubtypes()) {
                try {
                    List<ItemStack> subs = new ArrayList<>();
                    item.getSubItems(item, null, subs);
                    for (ItemStack sub : subs) {
                        addAltItemKey(sub, alts);
                        if (alts.size() >= MAX_ORE_ALTERNATIVES) break;
                    }
                } catch (Throwable ignored) {}
            }
        }

        // 3. GT5U GTOreDictUnificator 权威的“前缀+材料”统一关联（对齐 GT5U isInputStackEqual 判定）
        // Bug #123：除非输入本身是 dreamcraft:Circuit* 等级占位符，否则绝不可将具体电路物品
        // （如电路组装机中的良品集成电路）跨整个 OrePrefixes.circuit 电压等级强行统一！
        if (alts.size() < MAX_ORE_ALTERNATIVES && inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) {
            try {
                ItemData assoc = GTOreDictUnificator.getAssociation(inStack);
                boolean isConcreteCircuit = assoc != null && assoc.mPrefix != null
                        && "circuit".equals(assoc.mPrefix.name())
                        && !primaryKey.registryId.startsWith("dreamcraft:Circuit");
                if (!isConcreteCircuit && assoc != null && assoc.hasValidPrefixMaterialData() && !GTOreDictUnificator.isBlacklisted(inStack)) {
                    List<ItemStack> unifiedOres = GTOreDictUnificator.getOres(assoc.mPrefix, assoc.mMaterial.mMaterial);
                    if (unifiedOres != null) {
                        for (ItemStack ore : unifiedOres) {
                            // FIX-024：剔除虽在 Forge 矿辞名下但被 GT5U 忽略注册、实机投入机器无法匹配配方的跨模组物品（如匠魂锌曜钢锭）
                            if (!isGtUnifiedOreAcceptedByRecipeMap(ore, inStack, assoc)) continue;
                            addAltItemKey(ore, alts);
                            if (alts.size() >= MAX_ORE_ALTERNATIVES) break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 4. 严格等价的 Forge OreDict 家族（dreamcraft:Circuit* 占位符、加工透镜）
        if (alts.size() < MAX_ORE_ALTERNATIVES && inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) {
            List<String> tags = new ArrayList<>();
            try {
                int[] ids = OreDictionary.getOreIDs(inStack);
                if (ids != null) {
                    for (int id : ids) {
                        String name = OreDictionary.getOreName(id);
                        if (name != null) tags.add(name);
                    }
                }
            } catch (Throwable ignored) {}
            if (isGtOreExpandableInput(primaryKey.registryId, tags)) {
                for (String tag : tags) {
                    if (!isExpandableGtOreTag(primaryKey.registryId, tag)) continue;
                    try {
                        if (!OreDictionary.doesOreNameExist(tag)) continue;
                        List<ItemStack> ores = OreDictionary.getOres(tag);
                        if (ores == null) continue;
                        for (ItemStack ore : ores) {
                            addAltItemKey(ore, alts);
                            if (alts.size() >= MAX_ORE_ALTERNATIVES) break;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }

        if (alts.isEmpty()) return null;
        if (!primaryKey.registryId.startsWith("dreamcraft:Circuit")
                && primaryKey.meta != ItemKey.WILDCARD_META
                && !alts.contains(primaryKey)) {
            alts.add(0, primaryKey);
        } else if (alts.isEmpty() || (alts.size() == 1 && alts.get(0).equals(primaryKey))) {
            return null;
        }
        return alts.size() > 1 ? alts : (alts.size() == 1 && !alts.get(0).equals(primaryKey) ? alts : null);
    }

    private static void addAltItemKey(ItemStack stack, List<ItemKey> out) {
        if (stack == null || stack.getItem() == null) return;
        ItemKey k = ItemKeyAdapter.fromStack(stack);
        if (k != null && !k.registryId.startsWith("dreamcraft:Circuit") && !out.contains(k)) {
            out.add(k);
        }
    }

    /**
     * 纯可测策略（FIX-024 / BUG-024）：对齐 GT5U {@code RecipeMapBackend} 与 {@code GTOreDictUnificator.isInputStackEqual}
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
     * 校验 {@code GTOreDictUnificator.getOres} 返回的候选物品栈在实时 GT5U {@code RecipeMap} 中是否真正被接受（FIX-024）。
     */
    private static boolean isGtUnifiedOreAcceptedByRecipeMap(ItemStack candidate, ItemStack recipeInput, ItemData recipeAssoc) {
        if (candidate == null || candidate.getItem() == null || recipeInput == null || recipeInput.getItem() == null) {
            return false;
        }
        ItemStack unifiedTarget = recipeInput;
        try {
            ItemStack u = GTOreDictUnificator.get(true, recipeInput);
            if (u != null && u.getItem() != null) {
                unifiedTarget = u;
            }
        } catch (Throwable ignored) {}
        boolean directMatch = false;
        try {
            directMatch = gregtech.api.util.GTUtility.areStacksEqual(candidate, recipeInput, true)
                    || gregtech.api.util.GTUtility.areStacksEqual(candidate, unifiedTarget, true);
        } catch (Throwable ignored) {
            directMatch = (candidate.getItem() == recipeInput.getItem()
                    && candidate.getItemDamage() == recipeInput.getItemDamage())
                    || (candidate.getItem() == unifiedTarget.getItem()
                    && candidate.getItemDamage() == unifiedTarget.getItemDamage());
        }
        boolean hasMatchingAssoc = false;
        if (recipeAssoc != null && recipeAssoc.hasValidPrefixMaterialData()) {
            try {
                ItemData candAssoc = GTOreDictUnificator.getAssociation(candidate);
                hasMatchingAssoc = candAssoc != null
                        && candAssoc.hasValidPrefixMaterialData()
                        && recipeAssoc.toString().equals(candAssoc.toString());
            } catch (Throwable ignored) {}
        }
        boolean inputEqual = false;
        try {
            inputEqual = GTOreDictUnificator.isInputStackEqual(candidate, unifiedTarget);
        } catch (Throwable ignored) {}
        return GtUnifiedInputPolicy.isUnifiedCandidateAccepted(directMatch, hasMatchingAssoc, inputEqual);
    }

    private static List<String> expandGtRecipeInputCanonicalKeys(GTRecipe recipe, int inputIdx, ItemStack inStack) {
        if (inStack == null || inStack.getItem() == null) return null;
        List<String> keys = new ArrayList<>();
        String primary = fastCanonicalKey(inStack);
        if (primary != null && !primary.startsWith("dreamcraft:Circuit")
                && inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) {
            keys.add(primary);
        }

        if (recipe instanceof GTRecipe.GTRecipe_WithAlt) {
            GTRecipe.GTRecipe_WithAlt altRec = (GTRecipe.GTRecipe_WithAlt) recipe;
            if (altRec.mOreDictAlt != null && inputIdx >= 0 && inputIdx < altRec.mOreDictAlt.length
                    && altRec.mOreDictAlt[inputIdx] != null) {
                for (ItemStack altStack : altRec.mOreDictAlt[inputIdx]) {
                    addAltCanonicalKey(altStack, keys);
                    if (keys.size() >= MAX_ORE_ALTERNATIVES) break;
                }
            }
            if (keys.size() < MAX_ORE_ALTERNATIVES && altRec.mOreDictIds != null
                    && inputIdx >= 0 && inputIdx < altRec.mOreDictIds.length && altRec.mOreDictIds[inputIdx] >= 0) {
                try {
                    String oreName = OreDictionary.getOreName(altRec.mOreDictIds[inputIdx]);
                    if (oreName != null && !oreName.isEmpty() && !"Unknown".equals(oreName)
                            && OreDictionary.doesOreNameExist(oreName)) {
                        List<ItemStack> ores = OreDictionary.getOres(oreName);
                        if (ores != null) {
                            for (ItemStack ore : ores) {
                                addAltCanonicalKey(ore, keys);
                                if (keys.size() >= MAX_ORE_ALTERNATIVES) break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (keys.size() < MAX_ORE_ALTERNATIVES && inStack.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
            Item item = inStack.getItem();
            addAltCanonicalKey(new ItemStack(item, 1, 0), keys);
            if (item.getHasSubtypes()) {
                try {
                    List<ItemStack> subs = new ArrayList<>();
                    item.getSubItems(item, null, subs);
                    for (ItemStack sub : subs) {
                        addAltCanonicalKey(sub, keys);
                        if (keys.size() >= MAX_ORE_ALTERNATIVES) break;
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (keys.size() < MAX_ORE_ALTERNATIVES && inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) {
            try {
                String regForAssoc = GameData.getItemRegistry().getNameForObject(inStack.getItem());
                ItemData assoc = GTOreDictUnificator.getAssociation(inStack);
                boolean isConcreteCircuit = assoc != null && assoc.mPrefix != null
                        && "circuit".equals(assoc.mPrefix.name())
                        && (regForAssoc == null || !regForAssoc.startsWith("dreamcraft:Circuit"));
                if (!isConcreteCircuit && assoc != null && assoc.hasValidPrefixMaterialData() && !GTOreDictUnificator.isBlacklisted(inStack)) {
                    List<ItemStack> unifiedOres = GTOreDictUnificator.getOres(assoc.mPrefix, assoc.mMaterial.mMaterial);
                    if (unifiedOres != null) {
                        for (ItemStack ore : unifiedOres) {
                            // FIX-024：可达性图展开同步过滤不被 GT5U 机器实际接受的跨模组矿辞成员
                            if (!isGtUnifiedOreAcceptedByRecipeMap(ore, inStack, assoc)) continue;
                            addAltCanonicalKey(ore, keys);
                            if (keys.size() >= MAX_ORE_ALTERNATIVES) break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        if (keys.size() < MAX_ORE_ALTERNATIVES && inStack.getItemDamage() != OreDictionary.WILDCARD_VALUE) {
            String reg = GameData.getItemRegistry().getNameForObject(inStack.getItem());
            List<String> tags = new ArrayList<>();
            try {
                int[] ids = OreDictionary.getOreIDs(inStack);
                if (ids != null) {
                    for (int id : ids) {
                        String name = OreDictionary.getOreName(id);
                        if (name != null) tags.add(name);
                    }
                }
            } catch (Throwable ignored) {}
            if (isGtOreExpandableInput(reg, tags)) {
                for (String tag : tags) {
                    if (!isExpandableGtOreTag(reg, tag)) continue;
                    try {
                        if (!OreDictionary.doesOreNameExist(tag)) continue;
                        List<ItemStack> ores = OreDictionary.getOres(tag);
                        if (ores == null) continue;
                        for (ItemStack ore : ores) {
                            addAltCanonicalKey(ore, keys);
                            if (keys.size() >= MAX_ORE_ALTERNATIVES) break;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        if (keys.isEmpty() && primary != null) keys.add(primary);
        return keys.size() > 1 ? keys : (keys.size() == 1 && !keys.get(0).equals(primary) ? keys : null);
    }

    private static void addAltCanonicalKey(ItemStack stack, List<String> out) {
        if (stack == null || stack.getItem() == null) return;
        String ck = fastCanonicalKey(stack);
        if (ck != null && !ck.startsWith("dreamcraft:Circuit") && !out.contains(ck)) {
            out.add(ck);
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

    /**
     * Bug #103：针对代表加工零件/机器/工具的 GT5U {@link OrePrefixes} 的纯通用分类器
     * （此类物品绝不可作为粉碎/重熔回收的原生原料）。
     */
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
     * Bug #103 & FIX-056：针对代表原生/自然/矿物/建材原料的 GT5U {@link OrePrefixes} 与 Forge OreDict 前缀的纯通用分类器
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

    /**
     * 第一级通用正向加工分类器：结合 GT5U {@link OrePrefixes}、Forge {@link OreDictionary} 及通用材料词干，
     * 识别所有模组中合法的原生/自然/建材/矿物粉碎原料（砖块、粘土、玻璃、石头、木材、煤炭、农作物、矿石、宝石、金属锭、粉末）——
     * 即使被 GT5U 标记为 RECYCLE=true 也绝不拦截，同时绝不误放行任何加工机器/零件/工具/护甲！
     */
    private static boolean isLegitForwardCrushingRecipe(String mapName, GTRecipe r) {
        if (mapName == null || r == null || r.mInputs == null || r.mInputs.length == 0) return false;
        // Bug #110：同时纳入流体提取机（fluidextractor），使 minecraft:glass -> 144L molten.glass (24t) 等干净原生原料
        // 以及干净的金属锭/粉 -> 熔融金属不会被 GT5U 的 RECYCLE 标记误删（加工零件与聚合物重熔依然由
        // isLegitForwardCrushStack 和 isUndesirableDecompressionRecipe 严格拦截！）。
        if (!mapName.contains("macerator") && !mapName.contains("hammer") && !mapName.contains("fluidextractor")) {
            return false;
        }
        boolean hasAnyInput = false;
        for (ItemStack in : r.mInputs) {
            if (in == null || in.getItem() == null || in.stackSize <= 0 || isGtProgrammedCircuit(in)) continue;
            hasAnyInput = true;
            if (!isLegitForwardCrushStack(in)) {
                return false;
            }
        }
        return hasAnyInput;
    }

    private static boolean isLegitForwardCrushStack(ItemStack in) {
        Item item = in.getItem();
        if (item instanceof net.minecraft.item.ItemArmor
                || item instanceof net.minecraft.item.ItemTool
                || item instanceof net.minecraft.item.ItemSword
                || item instanceof net.minecraft.item.ItemHoe
                || item instanceof net.minecraft.item.ItemBow
                || isGtMetaTool(item)) {
            return false;
        }
        String reg = "";
        String unloc = "";
        try {
            String rn = GameData.getItemRegistry().getNameForObject(item);
            if (rn != null) reg = rn;
        } catch (Throwable ignored) {}
        try {
            String u = in.getUnlocalizedName();
            if (u != null) unloc = u;
        } catch (Throwable ignored) {}

        // 1. 优先检查 GT5U 权威的 OrePrefixes
        try {
            ItemData assoc = GTOreDictUnificator.getAssociation(in);
            if (assoc != null && assoc.mPrefix != null) {
                String pname = assoc.mPrefix.name();
                if (isFabricatedGtPrefix(pname)) return false;
                if (isRawOrNaturalPrefix(pname)) return true;
            }
        } catch (Throwable ignored) {}

        // 2. 拒绝任何 GT 加工机器/外壳/框架/零件（meta >= 17000）或黑名单组件词元
        StringBuilder oreTags = new StringBuilder();
        List<String> tagList = new ArrayList<>();
        try {
            int[] ids = OreDictionary.getOreIDs(in);
            if (ids != null) {
                for (int id : ids) {
                    String tag = OreDictionary.getOreName(id);
                    if (tag != null) {
                        tagList.add(tag);
                        oreTags.append(' ').append(tag);
                    }
                }
            }
        } catch (Throwable ignored) {}
        String combined = (stripModNamespace(reg) + " " + unloc + oreTags).toLowerCase(Locale.ROOT);
        if (isUndesirableGtRecycleInput(reg, in.getItemDamage(), combined, false)) {
            return false;
        }

        // 3. 通用 OreDict 原生/自然/建材标签检查（跨所有模组生效！）
        for (String tag : tagList) {
            if (isRawOrNaturalPrefix(tag)) return true;
        }
        return isLegitForwardCrushInput(reg, in.getItemDamage());
    }

    /** 无 OreDict 元数据时的原生/自然/建材词干纯可测回退分类器。 */
    public static boolean isLegitForwardCrushInput(String reg, int meta) {
        if (reg == null || reg.isEmpty()) return false;
        if ("gregtech:gt.blockmachines".equals(reg) || "gregtech:gt.metatool.01".equals(reg)
                || reg.startsWith("gregtech:gt.blockcasings") || reg.startsWith("gregtech:gt.blockframes")) {
            return false;
        }
        // [FIX-033a]：匠魂金属/粘土/空白模具及 GTNH/GT++ 模具与压模机模头属于可复用工装，严禁当作可正向粉碎的原生建材放行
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

    private static boolean isUndesirableDecompressionRecipe(String mapName, GTRecipe r) {
        boolean isArc = mapName.contains("arcfurnace");
        boolean isAlloySmelter = mapName.contains("alloysmelter");
        boolean isMeltOrCrush = mapName.contains("fluidextractor") || mapName.contains("extractor")
                || mapName.contains("macerator") || mapName.contains("hammer");
        if ((!isMeltOrCrush && !isArc && !isAlloySmelter) || r.mInputs == null || r.mInputs.length == 0) return false;
        // 对于合金炉，过滤掉所有使用模具（锭/粒/块/板）重熔加工零件的回收配方！
        if (isAlloySmelter) {
            boolean hasRemeltMold = false;
            for (ItemStack in : r.mInputs) {
                if (in != null && in.getItem() != null) {
                    String rn = GameData.getItemRegistry().getNameForObject(in.getItem());
                    int dm = in.getItemDamage();
                    if ("gregtech:gt.metaitem.01".equals(rn) && (dm == 32306 || dm == 32308 || dm == 32309)) {
                        hasRemeltMold = true;
                        break;
                    }
                }
            }
            if (!hasRemeltMold) return false;
        }
        boolean isFluidExtractor = mapName.contains("fluidextractor");
        boolean isMaceratorOrPulverizer = mapName.contains("macerator") || mapName.contains("pulverizer");
        String primaryFluidOut = (r.mFluidOutputs != null && r.mFluidOutputs.length > 0
                && r.mFluidOutputs[0] != null && r.mFluidOutputs[0].getFluid() != null)
                ? r.mFluidOutputs[0].getFluid().getName()
                : null;
        boolean requiresMoltenFeedstockAllowlist = isFluidExtractor
                && PrimaryFeedstockAllowlistPolicy.isMoltenOrPolymerExtractorOutput(primaryFluidOut);
        boolean requiresMetalRecoveryAllowlist = (isMaceratorOrPulverizer || isArc)
                && hasMetalOrAlloyRecoveryOutput(r);

        for (ItemStack in : r.mInputs) {
            if (in == null || in.getItem() == null || in.stackSize <= 0) continue;
            if (isGtProgrammedCircuit(in)) continue;
            Item item = in.getItem();
            if (item instanceof net.minecraft.item.ItemArmor
                    || item instanceof net.minecraft.item.ItemTool
                    || item instanceof net.minecraft.item.ItemSword
                    || item instanceof net.minecraft.item.ItemHoe
                    || item instanceof net.minecraft.item.ItemBow
                    || (item.isDamageable() && !item.getHasSubtypes())
                    || isGtMetaTool(item)) {
                return true;
            }
            String reg = "";
            String unloc = "";
            String disp = "";
            StringBuilder oreTags = new StringBuilder();
            try {
                String rn = GameData.getItemRegistry().getNameForObject(item);
                if (rn != null) reg = rn;
            } catch (Throwable ignored) {}
            try {
                String u = in.getUnlocalizedName();
                if (u != null) unloc = u;
            } catch (Throwable ignored) {}
            try {
                String d = in.getDisplayName();
                if (d != null) disp = d;
            } catch (Throwable ignored) {}
            try {
                int[] ids = OreDictionary.getOreIDs(in);
                if (ids != null) {
                    for (int id : ids) {
                        String tag = OreDictionary.getOreName(id);
                        if (tag != null) oreTags.append(' ').append(tag);
                    }
                }
            } catch (Throwable ignored) {}

            String prefixName = null;
            if (!(isAlloySmelter && in.stackSize == 0)) {
                try {
                    ItemData assoc = GTOreDictUnificator.getAssociation(in);
                    if (assoc != null && assoc.mPrefix != null) {
                        prefixName = assoc.mPrefix.name();
                        if (isFabricatedGtPrefix(prefixName)) {
                            return true;
                        }
                    }
                } catch (Throwable ignored) {}
            }
            // 当合金炉带有锭/粒/块模具时，跳过重熔非原生输入的配方（保留合法的 锭+模具 / 粉+模具 / 沙子+模具 配方！）
            if (isAlloySmelter && in.stackSize == 0) continue;
            String combined = (stripModNamespace(reg) + " " + unloc + " " + disp + oreTags).toLowerCase(Locale.ROOT);
            if (isUndesirableGtRecycleInput(reg, in.getItemDamage(), combined, isArc || isAlloySmelter)) {
                return true;
            }
            // [FIX-056 / BUG-056]：流体提取机熔化产出 molten.* 金属/玻璃/聚合物液体时，严格执行正向初级原材料白名单（默认拒绝一切未列名的成品零件）！
            if (requiresMoltenFeedstockAllowlist) {
                if (!PrimaryFeedstockAllowlistPolicy.isAllowedMoltenExtractorFeedstock(
                        reg, in.getItemDamage(), prefixName, oreTags.toString(), unloc, disp, primaryFluidOut)) {
                    return true;
                }
            }
            // [FIX-056 / BUG-056]：研磨机或电弧炉产出基础金属/合金粉、锭、粒时，同步执行正向初级原材料白名单，杜绝将火箭部件/燃料罐/大型流体单元/采矿管道磨粉回炉！
            if (requiresMetalRecoveryAllowlist) {
                if (!PrimaryFeedstockAllowlistPolicy.isAllowedMetalMaceratorOrArcFeedstock(
                        reg, in.getItemDamage(), prefixName, oreTags.toString(), unloc, disp)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 判断研磨机或电弧炉配方的固体产物中是否包含金属/合金粉、金属锭或金属粒（即存在对应 {@link OrePrefixes#ingot} 或标准熔融金属流体的材料，FIX-056）。
     * 对木末、面粉、生物糠、月岩粉、火星石粉、煤粉等无对应金属锭的非金属粉碎产物返回 {@code false}，保留全部合法自然/作物/星球岩石粉碎链。
     */
    private static boolean hasMetalOrAlloyRecoveryOutput(GTRecipe r) {
        if (r == null || r.mOutputs == null) return false;
        for (ItemStack out : r.mOutputs) {
            if (out == null || out.getItem() == null || out.stackSize <= 0) continue;
            String outReg = "";
            try {
                String rn = GameData.getItemRegistry().getNameForObject(out.getItem());
                if (rn != null) outReg = rn;
            } catch (Throwable ignored) {}
            if ("minecraft:iron_ingot".equals(outReg)
                    || "minecraft:gold_ingot".equals(outReg)
                    || "minecraft:gold_nugget".equals(outReg)) {
                return true;
            }
            try {
                ItemData assoc = GTOreDictUnificator.getAssociation(out);
                if (assoc != null && assoc.mPrefix != null) {
                    String p = assoc.mPrefix.name();
                    if ("ingot".equals(p) || "nugget".equals(p)) {
                        return true;
                    }
                    if ("dust".equals(p) || "dustSmall".equals(p) || "dustTiny".equals(p)) {
                        if (assoc.mMaterial != null && assoc.mMaterial.mMaterial != null) {
                            gregtech.api.enums.Materials mat = assoc.mMaterial.mMaterial;
                            if (mat != gregtech.api.enums.Materials.Glass
                                    && mat != gregtech.api.enums.Materials.Brick
                                    && (mat.mStandardMoltenFluid != null
                                            || GTOreDictUnificator.get(OrePrefixes.ingot, mat, 1L) != null)) {
                                return true;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    /**
     * [FIX-056 / BUG-056]：面向流体提取机（{@code gt.recipe.fluidextractor -> molten.*}）、匠魂冶炼炉（{@code TinkersRecipeBridge}）
     * 以及金属粉/金属锭粉碎与电弧炉配方的零 MC 依赖正向初级原材料白名单策略。
     * 核心铁律：默认拒绝（Default Deny）一切未列名的合成成品零件（如星系火箭尾鳍/鼻锥/燃料罐/重型装甲板/航天压缩板、
     * GT 大型流体单元、采矿管道、林业引擎、OpenComputers 组件等），仅放行矿辞或注册名明确的初级原材料！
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
                // meta 2=原生硅, 3=铜锭, 4=锡锭, 5=铝锭；其余 0..1 太阳能模块、6..11 航天压缩金属板及 12..19 晶圆/频段模块一律禁熔禁磨！
                return meta < 2 || meta > 5;
            }
            if ("galacticraftcore:item.meteoricironingot".equals(r) && meta != 0) {
                // meta 1 为压缩陨铁板（compressedMeteoricIron）
                return true;
            }
            if ("galacticraftmars:item.null".equals(r) && meta != 0 && meta != 2) {
                // meta 0=未加工戴斯(rawDesh), meta 2=戴斯锭(ingotDesh)；其余戴斯杆/T2重型装甲板/压缩戴斯板一律禁熔禁磨！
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

        /** 判断匠魂冶炼炉输入物品是否属于白名单允许的初级熔融原料（修复旧版末尾漏判放行，未列名一律返回 {@code false}）。 */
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

    /**
     * Bug #97a / 用户指令：在研磨机、锻造锤、流体提取机、提取机、电弧炉、合金炉重熔以及熔炉中，
     * 彻底剔除所有拆解/回收配方！
     * 任何 GT 机器、外壳、框架、工具或加工类元物品（meta >= 17000：板、外壳、细导线、齿轮、转子、杆、弹簧、
     * 螺栓、螺丝、环、箔、单元、马达、活塞、泵、电路、模具等）严禁作为回收原料 —— 仅放行干净的矿石/粉/锭/粒/宝石/材料块！
     */
    public static boolean isUndesirableGtRecycleInput(String reg, int meta, String combinedLower, boolean isArcOrRemelt) {
        if (reg != null) {
            if ("gregtech:gt.blockmachines".equals(reg)
                    || "gregtech:gt.metatool.01".equals(reg)
                    || reg.startsWith("gregtech:gt.blockcasings")
                    || reg.startsWith("gregtech:gt.blockframes")) {
                return true;
            }
            String regLower = reg.toLowerCase(Locale.ROOT);
            // [FIX-033a]：语言无关注册名硬拦截——严禁流体提取机/研磨机/电弧炉/冶炼炉回炉重熔或粉碎任何匠魂金属/粘土/空白铸模、
            // GTNH NewHorizonsCoreMod / GT++ 模具与挤压模头，或 AE2 压印模板（meta 13..21）！
            if ("tconstruct:metalpattern".equals(regLower)
                    || "tconstruct:claypattern".equals(regLower)
                    || "tconstruct:blankpattern".equals(regLower)
                    || "tconstruct:pattern".equals(regLower)
                    || ((regLower.startsWith("dreamcraft:") || regLower.contains("gtplusplus"))
                            && (regLower.contains("mold") || regLower.contains("shape")))
                    || ("appliedenergistics2:item.itemmultimaterial".equals(regLower) && meta >= 13 && meta <= 21)) {
                return true;
            }
            // [FIX-033a & FIX-056]：gregtech:gt.metaitem.01 元数据精确硬守卫（完全与中英文本地化无关！）：
            // - 12000..16999：高炉热锭与双重/三重/四重/五重锭
            // - 17000..31999：板、外壳、导线、齿轮、转子、杆、弹簧、扇叶、螺栓、螺丝、环、箔、单元
            // - 32300..32766：全部模具/模头（32300..32399）、电路板与大型金属流体单元（32400..32420）、重型合金锭（32462..32464）、覆盖板、马达、泵、活塞、机械臂、传感器、电路与电池
            if ("gregtech:gt.metaitem.01".equals(reg)
                    && ((meta >= 12000 && meta < 32000)
                            || (meta >= 32300 && meta <= 32766))) {
                return true;
            }
            // Bug #109：对 gt.metaitem.02 / 03 仅屏蔽 17000..31999（保留 gt.metaitem.03@32190 砷化镓晶体等正向晶圆原料！）
            if (("gregtech:gt.metaitem.02".equals(reg) || "gregtech:gt.metaitem.03".equals(reg))
                    && meta >= 17000 && meta < 32000) {
                return true;
            }
        }
        if (combinedLower != null) {
            // [FIX-033a]：补充模头、铸模、铸形、空模板、压印模板与高阶机器组件的中文名称拦截兜底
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
            // 电弧炉与等离子电弧炉同样绝不回收加工过的板材/长杆/木棍/管道。
            // 干净的原料（铁锭、铜锭、铁块、铜块、沙子、玻璃、煤炭、原木、木板、各类矿粉 dust*）正常放行！
            return combinedLower.contains("plate") || combinedLower.contains("stick")
                    || combinedLower.contains("rod") || combinedLower.contains("pipe");
        }
        return false;
    }

    private RecipeStep parseCraftingRecipe(IRecipe recipe, ItemKey outKey, int outCount, int idx) {
        List<IngredientSpec> grid = new ArrayList<>(Collections.nCopies(9, null));
        boolean shaped = false;
        int width = 3;
        int height = 3;

        if (recipe instanceof ShapedRecipes) {
            ShapedRecipes sr = (ShapedRecipes) recipe;
            shaped = true;
            width = sr.recipeWidth;
            height = sr.recipeHeight;
            if (width > 3 || height > 3 || sr.recipeItems == null) return null;
            for (int r = 0; r < height && r < 3; r++) {
                for (int c = 0; c < width && c < 3; c++) {
                    int pos = r * width + c;
                    ItemStack st = pos < sr.recipeItems.length ? sr.recipeItems[pos] : null;
                    if (st != null) {
                        IngredientSpec spec = toCraftingIngredient(st);
                        if (spec == null) return null;
                        grid.set(r * 3 + c, spec);
                    }
                }
            }
        } else if (recipe instanceof ShapelessRecipes) {
            ShapelessRecipes sl = (ShapelessRecipes) recipe;
            if (sl.recipeItems == null || sl.recipeItems.size() > 9) return null;
            shaped = false;
            int slot = 0;
            for (Object obj : sl.recipeItems) {
                if (slot >= 9) break;
                if (obj != null) {
                    if (!(obj instanceof ItemStack)) return null;
                    IngredientSpec spec = toCraftingIngredient((ItemStack) obj);
                    if (spec == null) return null;
                    grid.set(slot++, spec);
                }
            }
            width = slot <= 4 ? 2 : 3;
            height = slot <= 4 ? 2 : 3;
        } else if (recipe instanceof ShapedOreRecipe) {
            ShapedOreRecipe sor = (ShapedOreRecipe) recipe;
            shaped = true;
            width = readShapedOreWidth(sor);
            height = readShapedOreHeight(sor);
            Object[] items = sor.getInput();
            if (items == null) return null;
            for (int r = 0; r < height && r < 3; r++) {
                for (int c = 0; c < width && c < 3; c++) {
                    int pos = r * width + c;
                    if (pos < items.length && items[pos] != null) {
                        IngredientSpec spec = toOreCraftingIngredient(items[pos]);
                        if (spec == null) return null;
                        grid.set(r * 3 + c, spec);
                    }
                }
            }
        } else if (recipe instanceof ShapelessOreRecipe) {
            ShapelessOreRecipe slor = (ShapelessOreRecipe) recipe;
            shaped = false;
            int slot = 0;
            for (Object obj : slor.getInput()) {
                if (slot >= 9) break;
                if (obj != null) {
                    IngredientSpec spec = toOreCraftingIngredient(obj);
                    if (spec == null) return null;
                    grid.set(slot++, spec);
                }
            }
            width = slot <= 4 ? 2 : 3;
            height = slot <= 4 ? 2 : 3;
        } else {
            // 针对 IC2 AdvRecipe 与 AdvShapelessRecipe 的可选反射支持（例如：通用流体单元！）
            String clsName = recipe.getClass().getName();
            if ("ic2.core.AdvRecipe".equals(clsName)) {
                shaped = true;
                width = readIntField(recipe, "inputWidth", 3);
                height = readIntField(recipe, "inputHeight", 3);
                Object[] items = readObjectArrayField(recipe, "input");
                if (items == null) return null;
                for (int r = 0; r < height && r < 3; r++) {
                    for (int c = 0; c < width && c < 3; c++) {
                        int pos = r * width + c;
                        if (pos < items.length && items[pos] != null) {
                            IngredientSpec spec = expandIc2Input(recipe.getClass(), items[pos]);
                            if (spec == null) return null;
                            grid.set(r * 3 + c, spec);
                        }
                    }
                }
            } else if ("ic2.core.AdvShapelessRecipe".equals(clsName)) {
                shaped = false;
                Object[] items = readObjectArrayField(recipe, "input");
                if (items == null) return null;
                int slot = 0;
                for (Object obj : items) {
                    if (slot >= 9) break;
                    if (obj != null) {
                        IngredientSpec spec = expandIc2Input(recipe.getClass(), obj);
                        if (spec == null) return null;
                        grid.set(slot++, spec);
                    }
                }
                width = slot <= 4 ? 2 : 3;
                height = slot <= 4 ? 2 : 3;
            } else if ("minetweaker.mc1710.recipes.ShapedRecipeAdvanced".equals(clsName)) {
                // CraftTweaker/MineTweaker 高级有序合成配方（在 GTNH 2.9.0 中大量使用！）
                Object mtRec = readObjectField(recipe, "recipe");
                if (mtRec == null) return null;
                shaped = true;
                try {
                    Method[] mtMethods = getMineTweakerRecipeMethods(mtRec.getClass(), true);
                    if (mtMethods == null) return null;
                    width = ((Number) mtMethods[0].invoke(mtRec)).intValue();
                    height = ((Number) mtMethods[1].invoke(mtRec)).intValue();
                    Object[] ings = (Object[]) mtMethods[2].invoke(mtRec);
                    byte[] xs = (byte[]) mtMethods[3].invoke(mtRec);
                    byte[] ys = (byte[]) mtMethods[4].invoke(mtRec);
                    if (ings == null || xs == null || ys == null) return null;
                    for (int i = 0; i < ings.length && i < xs.length && i < ys.length; i++) {
                        if (ings[i] == null) continue;
                        int c = xs[i], r = ys[i];
                        if (r >= 0 && r < 3 && c >= 0 && c < 3) {
                            IngredientSpec spec = expandMineTweakerInput(ings[i]);
                            if (spec == null) return null;
                            grid.set(r * 3 + c, spec);
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("minetweaker.mc1710.recipes.ShapelessRecipeAdvanced".equals(clsName)) {
                Object mtRec = readObjectField(recipe, "recipe");
                if (mtRec == null) return null;
                shaped = false;
                try {
                    Method[] mtMethods = getMineTweakerRecipeMethods(mtRec.getClass(), false);
                    if (mtMethods == null) return null;
                    Object[] ings = (Object[]) mtMethods[0].invoke(mtRec);
                    if (ings == null) return null;
                    int slot = 0;
                    for (Object ing : ings) {
                        if (slot >= 9) break;
                        if (ing != null) {
                            IngredientSpec spec = expandMineTweakerInput(ing);
                            if (spec == null) return null;
                            grid.set(slot++, spec);
                        }
                    }
                    width = slot <= 4 ? 2 : 3;
                    height = slot <= 4 ? 2 : 3;
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("appeng.recipes.game.ShapedRecipe".equals(clsName)) {
                // AE2 ShapedRecipe 有序合成配方（ME 驱动器、终端、控制器、接口、线缆！）
                try {
                    ensureAe2RecipeReflectInit(recipe.getClass().getClassLoader());
                    if (ae2ShapedIsEnabled == null || Boolean.FALSE.equals(ae2ShapedIsEnabled.invoke(recipe))) return null;
                    shaped = true;
                    width = ((Number) ae2ShapedGetWidth.invoke(recipe)).intValue();
                    height = ((Number) ae2ShapedGetHeight.invoke(recipe)).intValue();
                    Object[] ings = (Object[]) ae2ShapedGetIngredients.invoke(recipe);
                    if (ings == null) return null;
                    for (int r = 0; r < height && r < 3; r++) {
                        for (int c = 0; c < width && c < 3; c++) {
                            int pos = r * width + c;
                            if (pos < ings.length && ings[pos] != null) {
                                IngredientSpec spec = expandAe2Input(ings[pos]);
                                if (spec == null) return null;
                                grid.set(r * 3 + c, spec);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("appeng.recipes.game.ShapelessRecipe".equals(clsName)) {
                try {
                    ensureAe2RecipeReflectInit(recipe.getClass().getClassLoader());
                    if (ae2ShapelessIsEnabled == null || Boolean.FALSE.equals(ae2ShapelessIsEnabled.invoke(recipe))) return null;
                    shaped = false;
                    List<?> ings = (List<?>) ae2ShapelessGetInput.invoke(recipe);
                    if (ings == null) return null;
                    int slot = 0;
                    for (Object ing : ings) {
                        if (slot >= 9) break;
                        if (ing != null) {
                            IngredientSpec spec = expandAe2Input(ing);
                            if (spec == null) return null;
                            grid.set(slot++, spec);
                        }
                    }
                    width = slot <= 4 ? 2 : 3;
                    height = slot <= 4 ? 2 : 3;
                } catch (Throwable ignored) {
                    return null;
                }
            } else {
                return null;
            }
        }

        // 绝不可将有序配方整体向上或向左平移：原版 ShapedRecipes、ShapedOreRecipe、GTNH ShapedUniversalRecipe
        // 以及 CraftTweaker ShapedRecipe 在匹配时仅允许相对于配方自身坐标的非负偏移（dx, dy >= 0）！
        // 顶部有空行的配方（例如位于第 1..2 行的未烧制粘土桶 clayBucketUnfired）必须保留其原始行列槽位。
        int nonEmptyCount = 0;
        for (int i = 0; i < 9; i++) {
            if (grid.get(i) != null) {
                nonEmptyCount++;
            }
        }
        if (nonEmptyCount == 0) return null;
        // 无序配方统一规范化排布至左上角 2x2 子网格或紧凑连续槽位，防止稀疏槽位在 2x2 背包合成时越界丢料
        if (!shaped) {
            grid = RecipeStep.GridLayoutPolicy.normalize3x3ShapelessGrid(grid);
        }

        List<IngredientSpec> aggregated = aggregateGridIngredients(grid);
        if (aggregated.isEmpty()) return null;

        // [FIX-067]：仅过滤单槽等量纯换皮配方（如 1x 任意木模具桌 -> 1x 橡木模具桌）；
        // 对多原料或多合一矿辞升级配方（如 GT++ 用 treeSapling 合成雨林橡树树苗 miscutils:blockRainforestOakSapling@0），
        // 从矿辞候选列表中剥离产物自身以避免自环，绝不误将整条合法合成配方丢弃！
        if (CraftingSelfLoopPolicy.isPureSingleIngredientReskin(aggregated, outKey, outCount)) {
            return null;
        }
        grid = CraftingSelfLoopPolicy.pruneSelfOutputFromGrid(grid, outKey);
        if (grid == null) {
            return null;
        }
        aggregated = aggregateGridIngredients(grid);
        if (aggregated.isEmpty()) return null;

        // 有序配方要求包围盒 <= 2x2 且配料全部位于左上角 0..1 行列（且声明宽高 <= 2x2，或为 ShapedUniversalRecipe）；
        // 无序配方仅要求非空配料总数 <= 4，并由 normalize3x3ShapelessGrid / GridLayoutPolicy 紧凑排入 2x2 槽位。
        boolean isUniversal = "com.dreammaster.recipes.ShapedUniversalRecipe".equals(recipe.getClass().getName());
        boolean fits2x2 = RecipeStep.GridLayoutPolicy.canLiveRecipeFit2x2(
                grid, shaped, width, height, isUniversal);
        RecipeStep.Kind kind = fits2x2 ? RecipeStep.Kind.CRAFTING_2X2 : RecipeStep.Kind.CRAFTING_3X3;

        // Bug #7：在 extraOutputs 中记录合成返还容器（如 clayBucketWater -> clayBucketFired、water_bucket -> bucket），
        // 使 ProductionPlanner 能够在多波次合成中循环回收并重新接水复用桶容器！
        Map<ItemKey, Integer> returnedContainers = new LinkedHashMap<>();
        for (IngredientSpec sp : aggregated) {
            if (sp.nonConsumed || sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
            ItemKey chosenContainer = null;
            int chosenScale = 1;
            for (ItemKey alt : sp.alternatives) {
                ItemStack repStack = ItemKeyAdapter.toStack(alt);
                if (repStack == null || repStack.getItem() == null || !repStack.getItem().hasContainerItem(repStack)) {
                    continue;
                }
                try {
                    ItemStack cont = repStack.getItem().getContainerItem(repStack);
                    if (cont != null && cont.getItem() != null && cont.stackSize > 0) {
                        ItemKey contKey = ItemKeyAdapter.fromStack(cont);
                        if (contKey != null && !contKey.matches(alt)) {
                            if (chosenContainer == null || "minecraft:bucket".equals(contKey.registryId)) {
                                chosenContainer = contKey;
                                chosenScale = cont.stackSize;
                                if ("minecraft:bucket".equals(contKey.registryId)) {
                                    break;
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (chosenContainer != null) {
                returnedContainers.merge(chosenContainer, chosenScale * Math.max(1, sp.count), Integer::sum);
            }
        }
        List<RecipeStep.ItemAmount> extraOutputs = Collections.emptyList();
        if (!returnedContainers.isEmpty()) {
            extraOutputs = new ArrayList<>(returnedContainers.size());
            for (Map.Entry<ItemKey, Integer> ce : returnedContainers.entrySet()) {
                extraOutputs.add(new RecipeStep.ItemAmount(ce.getKey(), ce.getValue()));
            }
        }

        int toolScore = computeToolQualityScore(recipe.getRecipeOutput());

        return new RecipeStep(
                "craft:" + idx + ":" + outKey.canonicalKey(),
                kind,
                "vanilla:crafting_table",
                0,
                -1,
                0,
                false,
                false,
                10000,
                -1,
                0,
                1,
                aggregated,
                grid,
                shaped,
                outKey,
                outCount,
                extraOutputs,
                toolScore
        );
    }

    private static IngredientSpec expandIc2Input(Class<?> recipeClass, Object rawInput) {
        try {
            Method expand = getIc2AdvExpandMethod(recipeClass.getClassLoader());
            if (expand != null) {
                Object res = expand.invoke(null, rawInput);
                if (res instanceof List) {
                    return toOreCraftingIngredient(res);
                }
            }
        } catch (Throwable ignored) {}
        return toOreCraftingIngredient(rawInput);
    }

    private static void ensureMineTweakerReflectInit(ClassLoader loader) {
        if (mtMcReflectInit) return;
        synchronized (InGameRecipeSource.class) {
            if (mtMcReflectInit) return;
            try {
                Class<?> clsMtMc = Class.forName("minetweaker.api.minecraft.MineTweakerMC", false, loader);
                Class<?> clsIItemStack = Class.forName("minetweaker.api.item.IItemStack", false, loader);
                Class<?> clsIIngredient = Class.forName("minetweaker.api.item.IIngredient", false, loader);
                mtMcGetItemStackMethod = clsMtMc.getMethod("getItemStack", clsIItemStack);
                mtIngGetItemsMethod = clsIIngredient.getMethod("getItems");
            } catch (Throwable ignored) {
                mtMcGetItemStackMethod = null;
                mtIngGetItemsMethod = null;
            }
            mtMcReflectInit = true;
        }
    }

    private static Method[] getMineTweakerRecipeMethods(Class<?> mtRecClass, boolean shaped) {
        if (mtRecClass == null) return null;
        Method[] cached = MT_RECIPE_METHODS_CACHE.get(mtRecClass);
        if (cached != null) return cached.length == 0 ? null : cached;
        try {
            Method[] resolved = shaped
                    ? new Method[]{
                            mtRecClass.getMethod("getWidth"),
                            mtRecClass.getMethod("getHeight"),
                            mtRecClass.getMethod("getIngredients"),
                            mtRecClass.getMethod("getIngredientsX"),
                            mtRecClass.getMethod("getIngredientsY")
                    }
                    : new Method[]{
                            mtRecClass.getMethod("getIngredients")
                    };
            MT_RECIPE_METHODS_CACHE.putIfAbsent(mtRecClass, resolved);
            return resolved;
        } catch (Throwable ignored) {
            MT_RECIPE_METHODS_CACHE.putIfAbsent(mtRecClass, new Method[0]);
            return null;
        }
    }

    private static void ensureAe2RecipeReflectInit(ClassLoader loader) {
        if (ae2RecipeReflectInit) return;
        synchronized (InGameRecipeSource.class) {
            if (ae2RecipeReflectInit) return;
            try {
                Class<?> clsShaped = Class.forName("appeng.recipes.game.ShapedRecipe", false, loader);
                ae2ShapedIsEnabled = clsShaped.getMethod("isEnabled");
                ae2ShapedGetWidth = clsShaped.getMethod("getWidth");
                ae2ShapedGetHeight = clsShaped.getMethod("getHeight");
                ae2ShapedGetIngredients = clsShaped.getMethod("getIngredients");

                Class<?> clsShapeless = Class.forName("appeng.recipes.game.ShapelessRecipe", false, loader);
                ae2ShapelessIsEnabled = clsShapeless.getMethod("isEnabled");
                ae2ShapelessGetInput = clsShapeless.getMethod("getInput");

                Class<?> clsIng = Class.forName("appeng.api.recipes.IIngredient", false, loader);
                ae2IngIsAir = clsIng.getMethod("isAir");
                ae2IngGetItemStackSet = clsIng.getMethod("getItemStackSet");
            } catch (Throwable ignored) {
                ae2ShapedIsEnabled = null;
                ae2ShapelessIsEnabled = null;
                ae2IngIsAir = null;
                ae2IngGetItemStackSet = null;
            }
            ae2RecipeReflectInit = true;
        }
    }

    /** 将 CraftTweaker/MineTweaker 的 {@code minetweaker.api.item.IIngredient} 展开为 MC 1.7.10 的 ItemStack 列表。 */
    private static List<ItemStack> expandMineTweakerStacks(Object mtIng) {
        if (mtIng == null) return Collections.emptyList();
        try {
            ensureMineTweakerReflectInit(mtIng.getClass().getClassLoader());
            Method mGetItems = mtIngGetItemsMethod != null ? mtIngGetItemsMethod : mtIng.getClass().getMethod("getItems");
            Method mGetStack = mtMcGetItemStackMethod;
            if (mGetStack == null) return Collections.emptyList();
            Object itemsObj = mGetItems.invoke(mtIng);
            if (!(itemsObj instanceof List)) return Collections.emptyList();
            List<?> mtItems = (List<?>) itemsObj;
            if (mtItems.isEmpty()) return Collections.emptyList();
            List<ItemStack> out = new ArrayList<>();
            for (Object it : mtItems) {
                if (it == null) continue;
                Object mcSt = mGetStack.invoke(null, it);
                if (mcSt instanceof ItemStack && ((ItemStack) mcSt).getItem() != null) {
                    out.add(((ItemStack) mcSt).copy());
                    if (out.size() >= MAX_ORE_ALTERNATIVES) break;
                }
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static IngredientSpec expandMineTweakerInput(Object mtIng) {
        List<ItemStack> stacks = expandMineTweakerStacks(mtIng);
        if (stacks.isEmpty()) return null;
        return toOreCraftingIngredient(stacks);
    }

    /** 将 AE2 的 {@code appeng.api.recipes.IIngredient}（或原始 ItemStack）展开为 MC 1.7.10 的 ItemStack 列表。 */
    private static List<ItemStack> expandAe2Stacks(Object aeIng) {
        if (aeIng == null) return Collections.emptyList();
        if (aeIng instanceof ItemStack) {
            return Collections.singletonList(((ItemStack) aeIng).copy());
        }
        try {
            ensureAe2RecipeReflectInit(aeIng.getClass().getClassLoader());
            Method mIsAir = ae2IngIsAir != null ? ae2IngIsAir : aeIng.getClass().getMethod("isAir");
            Method mGetSet = ae2IngGetItemStackSet != null ? ae2IngGetItemStackSet : aeIng.getClass().getMethod("getItemStackSet");
            Object isAir = mIsAir.invoke(aeIng);
            if (Boolean.TRUE.equals(isAir)) return Collections.emptyList();
            Object setObj = mGetSet.invoke(aeIng);
            if (setObj instanceof ItemStack[]) {
                List<ItemStack> out = new ArrayList<>();
                for (ItemStack st : (ItemStack[]) setObj) {
                    if (st != null && st.getItem() != null) {
                        out.add(st.copy());
                        if (out.size() >= MAX_ORE_ALTERNATIVES) break;
                    }
                }
                return out;
            }
        } catch (Throwable ignored) {}
        return Collections.emptyList();
    }

    private static IngredientSpec expandAe2Input(Object aeIng) {
        List<ItemStack> stacks = expandAe2Stacks(aeIng);
        if (stacks.isEmpty()) return null;
        return toOreCraftingIngredient(stacks);
    }

    private static void addExpandedCraftingAlternatives(ItemStack st, List<ItemKey> alts) {
        if (st == null || st.getItem() == null) return;
        ItemKey k = ItemKeyAdapter.fromStack(st);
        if (k != null && !alts.contains(k)) {
            alts.add(k);
        }
        if (st.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
            Item item = st.getItem();
            // FIX-049：仅在具备子类型（hasSubtypes）或不可损耗物品上才将 meta=0 作为子类型展开；
            // 对 ItemCanisterGeneric 等以损伤值编码液量的可损耗流体容器，damage=0 代表满液状态（#fluid=oil），绝不可混入空罐通配替代项！
            if (!item.isDamageable() || item.getHasSubtypes()) {
                ItemKey m0 = ItemKeyAdapter.fromStack(new ItemStack(item, 1, 0));
                if (m0 != null && !alts.contains(m0)) {
                    alts.add(m0);
                }
            }
            if (item.getHasSubtypes()) {
                try {
                    List<ItemStack> subs = new ArrayList<>();
                    item.getSubItems(item, null, subs);
                    for (ItemStack sub : subs) {
                        ItemKey sk = ItemKeyAdapter.fromStack(sub);
                        if (sk != null && !alts.contains(sk)) {
                            alts.add(sk);
                            if (alts.size() >= MAX_ORE_ALTERNATIVES) break;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
    }

    private static IngredientSpec toCraftingIngredient(ItemStack stack) {
        ItemKey key = ItemKeyAdapter.fromStack(stack);
        if (key == null) return null;
        boolean tool = isNonConsumedCraftingTool(stack);
        if (stack.getItemDamage() == OreDictionary.WILDCARD_VALUE && !tool) {
            List<ItemKey> alts = new ArrayList<>();
            addExpandedCraftingAlternatives(stack, alts);
            if (!alts.isEmpty()) {
                return IngredientSpec.consumedAny(alts, 1, key.displayName);
            }
        }
        if (tool) {
            return IngredientSpec.tool(Collections.singletonList(key), key.displayName);
        }
        return IngredientSpec.consumed(key, 1);
    }

    private static IngredientSpec toOreCraftingIngredient(Object entry) {
        if (entry instanceof ItemStack) {
            return toCraftingIngredient((ItemStack) entry);
        }
        if (entry instanceof List) {
            List<?> list = (List<?>) entry;
            if (list.isEmpty()) return null;
            List<ItemKey> alts = new ArrayList<>();
            boolean anyTool = false;
            String label = null;
            for (Object o : list) {
                if (o instanceof ItemStack) {
                    ItemStack st = (ItemStack) o;
                    boolean tool = isNonConsumedCraftingTool(st);
                    if (tool) anyTool = true;
                    int before = alts.size();
                    addExpandedCraftingAlternatives(st, alts);
                    if (label == null && alts.size() > before) {
                        label = alts.get(before).displayName;
                    }
                    if (!anyTool && alts.size() >= MAX_ORE_ALTERNATIVES) {
                        break;
                    }
                }
            }
            if (alts.isEmpty()) return null;
            if (anyTool) {
                alts.sort((a, b) -> {
                    int pa = a.registryId.contains("metatool") ? 0 : (a.displayName.toLowerCase(Locale.ROOT).contains("single use") ? 2 : 1);
                    int pb = b.registryId.contains("metatool") ? 0 : (b.displayName.toLowerCase(Locale.ROOT).contains("single use") ? 2 : 1);
                    return Integer.compare(pa, pb);
                });
                return IngredientSpec.tool(alts, alts.get(0).displayName);
            }
            return IngredientSpec.consumedAny(alts, 1, label);
        }
        return null;
    }

    private static boolean isNonConsumedCraftingTool(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        Item item = stack.getItem();
        if (isGtMetaTool(item)) {
            return true;
        }
        try {
            int[] oreIds = OreDictionary.getOreIDs(stack);
            if (oreIds != null) {
                for (int id : oreIds) {
                    String name = OreDictionary.getOreName(id);
                    if (name != null && name.startsWith("craftingTool")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 装满流体的容器（水桶、粘土水桶、牛奶桶、流体单元）以及采用损伤值计量液位/气压/电量的星系空罐、氧气罐与电池（FIX-049）
        // 在工作台合成中属于消耗性组件（如 oilCanisterPartial@32767 若置 damage=0 探测会假装成满油罐返还空罐），绝非免消耗合成工具！
        if (item instanceof IFluidContainerItem
                || ItemKeyAdapter.getContainedFluid(stack) != null
                || ToolSet1710.isNonShatteringGaugeItem(stack)) {
            return false;
        }
        if (item.hasContainerItem(stack)) {
            try {
                // 配方原料常带有 OreDictionary.WILDCARD_VALUE (32767) 通配损伤值；
                // 像木砖模（WoodenBrickForm）这类可损耗合成模具在 damage >= maxDamage（32767 >= 300）时会返回 null，
                // 因此当配方物品带有通配损伤值时，必须统一使用 damage=0 进行容器返还探测！
                ItemStack probe = stack;
                if (stack.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
                    probe = stack.copy();
                    probe.setItemDamage(0);
                    if (ItemKeyAdapter.getContainedFluid(probe) != null) {
                        return false;
                    }
                }
                ItemStack container = item.getContainerItem(probe);
                if (container != null && container.getItem() == item) {
                    if (item.isDamageable() || container.getItemDamage() == probe.getItemDamage()) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static List<IngredientSpec> aggregateGridIngredients(List<IngredientSpec> grid) {
        List<IngredientSpec> result = new ArrayList<>();
        Map<String, IngredientSpec> consumedByKey = new LinkedHashMap<>();
        Map<String, Integer> countsByKey = new LinkedHashMap<>();

        for (IngredientSpec spec : grid) {
            if (spec == null) continue;
            if (spec.nonConsumed) {
                result.add(spec);
            } else {
                String sig = ingredientSignature(spec);
                consumedByKey.putIfAbsent(sig, spec);
                countsByKey.merge(sig, Math.max(1, spec.count), Integer::sum);
            }
        }
        for (Map.Entry<String, IngredientSpec> e : consumedByKey.entrySet()) {
            IngredientSpec orig = e.getValue();
            int total = countsByKey.get(e.getKey());
            result.add(new IngredientSpec(orig.alternatives, total, false, false, -1, orig.label));
        }
        return result;
    }

    /**
     * 覆盖 {@code spec} 中全部替代项的纯 Java 无碰撞签名（绝不只截断取前 4 项！）。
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
     * 使前期 {@code ShapedUniversalRecipe} 2x2 配方无需 3x3 工作台即可徒手合成！
     */
    public static boolean fitsTopLeft2x2Grid(int width, int height, Object[] rawInputs) {
        if (width <= 0 || height <= 0) return false;
        if (width <= 2 && height <= 2) return true;
        if (rawInputs == null || rawInputs.length == 0) return false;
        boolean anyNonEmpty = false;
        for (int pos = 0; pos < rawInputs.length; pos++) {
            Object o = rawInputs[pos];
            if (o == null || (o instanceof java.util.Collection && ((java.util.Collection<?>) o).isEmpty())) {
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
    public ReachabilityMap computeReachability(Map<ItemKey, Integer> initialStock, List<WorldStation> availableStations) {
        RecipeIndexSnapshot snap = ensureIndexedSnapshot();
        if (initialStock == null || initialStock.isEmpty()) {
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
        // 记录是否存在匠魂工具站与工具锻造台站点，以启用裸匠魂工具（ToolCore）组装可达性规则（FIX-012）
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
                    // 工具锻造台向下兼容全部工具站 2..3 部件组装配方，同时解锁 4 部件重型工具（FIX-012）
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
        boolean hasFluidCanner = anyStationCanRun(availableStations, CANNER_MAP, 1, 0, false, -1, 1, 0, 1, 1);
        Set<String> tankProducedFluids = new HashSet<>();
        if (GtMachineInspector.isGregTechLoaded() && availableStations != null && !availableStations.isEmpty()) {
            try {
                for (RecipeMap<?> map : RecipeMap.ALL_RECIPE_MAPS.values()) {
                    if (map == null || map.unlocalizedName == null || SKIPPED_RECIPE_MAPS.contains(map.unlocalizedName)) continue;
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
                            if (r == null || !r.mEnabled || r.mHidden || (!isCauldronMap && r.mFakeRecipe)) continue;
                            if (Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.LOW_GRAVITY, Boolean.FALSE))) continue;
                            boolean gtTaggedRec = Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.RECYCLE, Boolean.FALSE));
                            if (gtTaggedRec && !isLegitForwardCrushingRecipe(mapName, r)) continue;
                            if (isUndesirableDecompressionRecipe(mapName, r)) continue;

                            int tier = isCauldronMap ? 0 : RecipeStep.euToTier(r.mEUt);
                            int reqHeat = 0;
                            Integer h = r.getMetadataOrDefault(GTRecipeConstants.COIL_HEAT, 0);
                            if (h != null && h > 0) reqHeat = h;
                            else if (mapName.contains("blastfurnace") && r.mSpecialValue > 0) reqHeat = r.mSpecialValue;
                            boolean reqCr = Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.CLEANROOM, Boolean.FALSE));

                            int flIn = isCauldronMap ? 0 : countValidFluids(r.mFluidInputs);
                            int flOut = isCauldronMap ? 0
                                    : (mapName.contains("distillationtower")
                                            ? countValidFluids(r.mFluidOutputs)
                                            : countGuaranteedFluids(r.mFluidOutputs, r.mFluidOutputChances));
                            int itIn = countValidNonCircuitItems(r.mInputs);
                            int itOut = countGuaranteedItems(r.mOutputs, r.mOutputChances);
                            int reqCircuit = extractProgrammedCircuit(r.mInputs);

                            if (!anyStationCanRun(availableStations, mapName, tier, reqHeat, reqCr, reqCircuit, flIn, flOut, itIn, itOut)) {
                                continue;
                            }

                            List<int[]> inputGroups = new ArrayList<>();
                            if (r.mInputs != null) {
                                for (int inIdx = 0; inIdx < r.mInputs.length; inIdx++) {
                                    ItemStack in = r.mInputs[inIdx];
                                    if (in == null || in.getItem() == null || isGtProgrammedCircuit(in)) continue;
                                    List<String> oreKeys = expandGtRecipeInputCanonicalKeys(r, inIdx, in);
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
                            if (r.mSpecialItems != null) {
                                List<ItemStack> spList = extractSpecialItemStacks(r.mSpecialItems);
                                if (!spList.isEmpty()) {
                                    Set<Integer> spToks = new java.util.LinkedHashSet<>();
                                    boolean hasNonCircuitSpecial = false;
                                    for (ItemStack sp : spList) {
                                        if (isGtProgrammedCircuit(sp)) continue;
                                        hasNonCircuitSpecial = true;
                                        List<String> spKeys = expandGtRecipeInputCanonicalKeys(r, -1, sp);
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
                                        toks[fi] = builder.intern(flKeys.get(fi));
                                    }
                                    inputGroups.add(toks);
                                }
                            }
                            if (inputGroups.isEmpty()) continue;

                            int maxOutSlots = maxOutputSlotsForStations(availableStations, mapName, tier, reqHeat, reqCr, reqCircuit, flIn, flOut, itIn, itOut);
                            // 预判该配方是否消耗满流体容器，供下方拦截反向排空换取空容器规则（FIX-028）
                            boolean hasFilledIn = hasAnyFilledFluidContainerInput(r);
                            List<Integer> outs = new ArrayList<>();
                            if (r.mOutputs != null) {
                                for (int i = 0; i < r.mOutputs.length; i++) {
                                    if (i >= maxOutSlots) break;
                                    ItemStack os = r.mOutputs[i];
                                    if (os == null || os.getItem() == null || os.stackSize <= 0) continue;
                                    int ch = (r.mOutputChances != null && i < r.mOutputChances.length) ? r.mOutputChances[i] : 10000;
                                    if (ch <= 0) continue;
                                    // FIX-028：可达性图同步跳过排空满流体容器换取空容器的反向规则，防止空流体单元产生自依赖虚假可达
                                    if (ContainerCanningFilterPolicy.shouldSkipFilledToEmptyContainerOutput(
                                            ItemKeyAdapter.isEmptyFluidContainer(os), hasFilledIn)) {
                                        continue;
                                    }
                                    String ck = fastCanonicalKey(os, itemRegCache);
                                    if (ck != null) outs.add(builder.intern(ck));
                                    if (!isCanner) {
                                        FluidStack cfs = ItemKeyAdapter.getContainedFluid(os);
                                        if (cfs != null && cfs.getFluid() != null && cfs.amount > 0) {
                                            String fk = ItemKey.FLUID_PREFIX + cfs.getFluid().getName().toLowerCase(Locale.ROOT) + "@0";
                                            outs.add(builder.intern(fk));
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
                                    // FIX-027：单流体输出槽（flOut == 1）机器支持在 GUI 内直接用空容器从输出流体槽取液
                                    if (flOut == 1 && !isCanner) {
                                        tankProducedFluids.add(flLower);
                                    }
                                    String fk = ItemKey.FLUID_PREFIX + flLower + "@0";
                                    outs.add(builder.intern(fk));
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

        // 2. 加入原版熔炉规则（回收类输入已在 indexFurnaceRecipes 阶段提前剔除！）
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
                if (isGtMetaTool(out.getItem()) && !isPreferredToolMaterial(out)) continue;

                List<int[]> groups = extractCraftingReachGroups(rec, hasCraftingTable, builder, itemRegCache);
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
            // FIX-012：当基地存在匠魂工具站或工具锻造台时，将所有合法可造的裸匠魂工具组装路线加入可达性闭包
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
        // 3d-储罐直灌（[FIX-007] + [FIX-027 / BUG-027]）：
        // 1) 当存在流体装罐机（gt.recipe.canner）时，所有已注册流体容器均可由「空容器 + 流体 -> 满容器」单向合成；
        // 2) 即使未建造流体装罐机，凡由在线单流体槽 GT5u 机器（如 LV 基础离心机产氮气、焦炉产杂酚油、电解机产氢气）直接产出的流体，
        //    亦可通过机器输出流体槽（FluidSlotSyncHandler）直接用空单元/空桶灌装成对应满容器！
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
        for (ProductionLine pl : ProductionLineStore.get().getAllLines()) {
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
                        if (oa != null && oa.item != null && oa.count > 0) {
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
                    if (pout != null) {
                        outToks.add(builder.intern(pout.canonicalKey()));
                    }
                }
                if (!outToks.isEmpty()) {
                    builder.addRule(Collections.emptyList(), outToks);
                }
            }
        }

        return builder.build(graphSig);
    }

    /** 用作 {@link CompiledReachabilityGraph} 缓存键的纯 Java 工作站能力特征签名。 */
    public static String stationCapabilitySignature(List<WorldStation> availableStations) {
        List<String> stKeys = new ArrayList<>();
        if (availableStations != null) {
            Set<String> uniq = new HashSet<>();
            for (WorldStation s : availableStations) {
                if (s == null) continue;
                uniq.add(s.type + "|" + s.machineId + "|" + s.tier + "|" + s.metaTileId
                        + "|" + s.heatCapacity + "|" + s.insideCleanroom + "|" + s.configuredCircuit
                        + "|" + (s.extraMachineIds.isEmpty() ? "0" : s.extraMachineIds.toString())
                        + "|" + s.inputBuses.size() + ":" + s.outputBuses.size()
                        + ":" + s.inputHatches.size() + ":" + s.outputHatches.size());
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
                + "|lines=" + com.gtnhrts.production.lines.ProductionLineStore.get().getRevision();
    }

    private static String buildStockSignature(Map<ItemKey, Integer> initialStock) {
        List<String> stockKeys = new ArrayList<>(initialStock.size());
        for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                stockKeys.add(e.getKey().canonicalKey());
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

    private static String fastCanonicalKey(ItemStack stack) {
        return fastCanonicalKey(stack, null);
    }

    private static String fastCanonicalKey(ItemStack stack, Map<Item, String> itemRegCache) {
        if (stack == null || stack.getItem() == null) return null;
        Item item = stack.getItem();
        String reg = itemRegCache != null ? itemRegCache.get(item) : null;
        if (reg == null) {
            reg = GameData.getItemRegistry().getNameForObject(item);
            if (reg == null || reg.isEmpty()) reg = "item:" + Item.getIdFromItem(item);
            if (itemRegCache != null) itemRegCache.put(item, reg);
        }
        int meta = stack.getItemDamage();
        if (item.isDamageable() && !item.getHasSubtypes()) meta = ItemKey.WILDCARD_META;
        if (item instanceof net.minecraftforge.fluids.IFluidContainerItem) {
            try {
                FluidStack fs = ((net.minecraftforge.fluids.IFluidContainerItem) item).getFluid(stack);
                if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                    reg = reg + "#fluid=" + fs.getFluid().getName().toLowerCase(Locale.ROOT);
                }
            } catch (Throwable ignored) {}
        }
        return reg + "@" + meta;
    }

    private List<int[]> extractCraftingReachGroups(IRecipe rec, boolean has3x3,
                                                   GraphBuilder builder, Map<Item, String> itemRegCache) {
        List<Object> rawSlots = new ArrayList<>();
        int w = 3, h = 3;
        if (rec instanceof ShapedRecipes) {
            ShapedRecipes sr = (ShapedRecipes) rec;
            w = sr.recipeWidth; h = sr.recipeHeight;
            if (w > 3 || h > 3) return null;
            if (!has3x3 && (w > 2 || h > 2)) return null;
            if (sr.recipeItems != null) Collections.addAll(rawSlots, (Object[]) sr.recipeItems);
        } else if (rec instanceof ShapelessRecipes) {
            ShapelessRecipes sl = (ShapelessRecipes) rec;
            if (sl.recipeItems == null || sl.recipeItems.size() > 9) return null;
            if (!has3x3 && sl.recipeItems.size() > 4) return null;
            rawSlots.addAll(sl.recipeItems);
        } else if (rec instanceof ShapedOreRecipe) {
            ShapedOreRecipe sor = (ShapedOreRecipe) rec;
            w = readShapedOreWidth(sor); h = readShapedOreHeight(sor);
            Object[] arr = sor.getInput();
            if (arr == null) return null;
            if (!has3x3 && (w > 2 || h > 2)) {
                boolean isUniversal = "com.dreammaster.recipes.ShapedUniversalRecipe".equals(rec.getClass().getName());
                if (!isUniversal || !fitsTopLeft2x2Grid(w, h, arr)) {
                    return null;
                }
            }
            Collections.addAll(rawSlots, arr);
        } else if (rec instanceof ShapelessOreRecipe) {
            ShapelessOreRecipe slor = (ShapelessOreRecipe) rec;
            if (!has3x3 && slor.getInput().size() > 4) return null;
            rawSlots.addAll(slor.getInput());
        } else {
            String cls = rec.getClass().getName();
            if ("ic2.core.AdvRecipe".equals(cls) || "ic2.core.AdvShapelessRecipe".equals(cls)) {
                if ("ic2.core.AdvRecipe".equals(cls)) {
                    w = readIntField(rec, "inputWidth", 3); h = readIntField(rec, "inputHeight", 3);
                    if (!has3x3 && (w > 2 || h > 2)) return null;
                }
                Object[] arr = readObjectArrayField(rec, "input");
                if (arr != null) {
                    Method expand = getIc2AdvExpandMethod(rec.getClass().getClassLoader());
                    if (expand != null) {
                        for (Object o : arr) {
                            if (o != null) {
                                try {
                                    rawSlots.add(expand.invoke(null, o));
                                } catch (Throwable ignored) {}
                            }
                        }
                    }
                }
            } else if ("minetweaker.mc1710.recipes.ShapedRecipeAdvanced".equals(cls)) {
                Object mtRec = readObjectField(rec, "recipe");
                if (mtRec == null) return null;
                try {
                    Method[] mtMethods = getMineTweakerRecipeMethods(mtRec.getClass(), true);
                    if (mtMethods == null) return null;
                    w = ((Number) mtMethods[0].invoke(mtRec)).intValue();
                    h = ((Number) mtMethods[1].invoke(mtRec)).intValue();
                    if (!has3x3 && (w > 2 || h > 2)) return null;
                    Object[] ings = (Object[]) mtMethods[2].invoke(mtRec);
                    if (ings != null) {
                        for (Object ing : ings) {
                            if (ing != null) {
                                List<ItemStack> stks = expandMineTweakerStacks(ing);
                                if (stks.isEmpty()) return null;
                                rawSlots.add(stks);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("minetweaker.mc1710.recipes.ShapelessRecipeAdvanced".equals(cls)) {
                Object mtRec = readObjectField(rec, "recipe");
                if (mtRec == null) return null;
                try {
                    Method[] mtMethods = getMineTweakerRecipeMethods(mtRec.getClass(), false);
                    if (mtMethods == null) return null;
                    Object[] ings = (Object[]) mtMethods[0].invoke(mtRec);
                    if (ings == null) return null;
                    if (!has3x3 && ings.length > 4) return null;
                    for (Object ing : ings) {
                        if (ing != null) {
                            List<ItemStack> stks = expandMineTweakerStacks(ing);
                            if (stks.isEmpty()) return null;
                            rawSlots.add(stks);
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("appeng.recipes.game.ShapedRecipe".equals(cls)) {
                try {
                    ensureAe2RecipeReflectInit(rec.getClass().getClassLoader());
                    if (ae2ShapedIsEnabled == null || Boolean.FALSE.equals(ae2ShapedIsEnabled.invoke(rec))) return null;
                    w = ((Number) ae2ShapedGetWidth.invoke(rec)).intValue();
                    h = ((Number) ae2ShapedGetHeight.invoke(rec)).intValue();
                    if (!has3x3 && (w > 2 || h > 2)) return null;
                    Object[] ings = (Object[]) ae2ShapedGetIngredients.invoke(rec);
                    if (ings != null) {
                        for (Object ing : ings) {
                            if (ing != null) {
                                List<ItemStack> stks = expandAe2Stacks(ing);
                                if (stks.isEmpty()) return null;
                                rawSlots.add(stks);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else if ("appeng.recipes.game.ShapelessRecipe".equals(cls)) {
                try {
                    ensureAe2RecipeReflectInit(rec.getClass().getClassLoader());
                    if (ae2ShapelessIsEnabled == null || Boolean.FALSE.equals(ae2ShapelessIsEnabled.invoke(rec))) return null;
                    List<?> ings = (List<?>) ae2ShapelessGetInput.invoke(rec);
                    if (ings == null) return null;
                    if (!has3x3 && ings.size() > 4) return null;
                    for (Object ing : ings) {
                        if (ing != null) {
                            List<ItemStack> stks = expandAe2Stacks(ing);
                            if (stks.isEmpty()) return null;
                            rawSlots.add(stks);
                        }
                    }
                } catch (Throwable ignored) {
                    return null;
                }
            } else {
                return null;
            }
        }

        List<int[]> groups = new ArrayList<>();
        Set<String> seenSlotSigs = new HashSet<>();
        for (Object slotObj : rawSlots) {
            if (slotObj == null) continue;
            if (slotObj instanceof ItemStack) {
                String ck = fastCanonicalKey((ItemStack) slotObj, itemRegCache);
                if (ck != null && seenSlotSigs.add(ck)) {
                    groups.add(new int[]{builder.intern(ck)});
                }
            } else if (slotObj instanceof List) {
                List<?> list = (List<?>) slotObj;
                if (list.isEmpty()) return null;
                Set<Integer> altToks = new java.util.LinkedHashSet<>();
                int cap = 0;
                for (Object o : list) {
                    if (o instanceof ItemStack) {
                        ItemStack st = (ItemStack) o;
                        String ck = fastCanonicalKey(st, itemRegCache);
                        if (ck != null && altToks.add(builder.intern(ck))) {
                            cap++;
                        }
                        if (st.getItemDamage() == OreDictionary.WILDCARD_VALUE && st.getItem() != null) {
                            String m0Ck = fastCanonicalKey(new ItemStack(st.getItem(), 1, 0), itemRegCache);
                            if (m0Ck != null) altToks.add(builder.intern(m0Ck));
                            if (st.getItem().getHasSubtypes() && cap < MAX_ORE_ALTERNATIVES) {
                                try {
                                    List<ItemStack> subs = new ArrayList<>();
                                    st.getItem().getSubItems(st.getItem(), null, subs);
                                    for (ItemStack sub : subs) {
                                        String sck = fastCanonicalKey(sub, itemRegCache);
                                        if (sck != null && altToks.add(builder.intern(sck))) {
                                            if (++cap >= MAX_ORE_ALTERNATIVES) break;
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }
                        }
                        if (cap >= MAX_ORE_ALTERNATIVES) break;
                    }
                }
                if (altToks.isEmpty()) return null;
                int[] arr = new int[altToks.size()];
                long sigHash1 = 0xcbf29ce484222325L;
                long sigHash2 = 17L;
                int k = 0;
                for (int t : altToks) {
                    arr[k++] = t;
                    sigHash1 = (sigHash1 ^ t) * 0x100000001b3L;
                    sigHash2 = sigHash2 * 1315423911L + t;
                }
                String slotSig = arr.length + ":" + arr[0] + ":" + Long.toHexString(sigHash1) + ":" + Long.toHexString(sigHash2);
                if (seenSlotSigs.add(slotSig)) {
                    groups.add(arr);
                }
            }
        }
        return groups;
    }

    private static int maxOutputSlotsForStations(List<WorldStation> stations, String mapName, int tier,
                                                 int heat, boolean cr, int requiredCircuit,
                                                 int flIn, int flOut, int itIn, int itOut) {
        if (stations == null) return 0;
        int best = 0;
        for (WorldStation s : stations) {
            if (!s.supportsMachine(mapName, tier, heat, cr)) continue;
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
                    // FIX-042：尊重蒸汽研磨机多方块（MTESteamMacerator, gt:out_slots=1）的真实产物槽上限，常规电力多方块仍返回 99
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

    private static int extractProgrammedCircuit(ItemStack[] arr) {
        if (arr == null) return -1;
        for (ItemStack s : arr) {
            if (s != null && isGtProgrammedCircuit(s)) {
                return s.getItemDamage();
            }
        }
        return -1;
    }

    private static int countValidFluids(FluidStack[] arr) {
        if (arr == null) return 0;
        int c = 0;
        for (FluidStack f : arr) if (f != null && f.getFluid() != null && f.amount > 0) c++;
        return c;
    }

    private static int countGuaranteedFluids(FluidStack[] arr, int[] chances) {
        if (arr == null) return 0;
        int c = 0;
        for (int i = 0; i < arr.length; i++) {
            FluidStack f = arr[i];
            if (f != null && f.getFluid() != null && f.amount > 0) {
                int ch = (chances != null && i < chances.length) ? chances[i] : 10000;
                if (ch >= 10000) c++;
            }
        }
        return c;
    }

    private static int countValidNonCircuitItems(ItemStack[] arr) {
        if (arr == null) return 0;
        int c = 0;
        for (ItemStack s : arr) if (s != null && s.getItem() != null && !isGtProgrammedCircuit(s)) c++;
        return c;
    }

    private static int countGuaranteedItems(ItemStack[] arr, int[] chances) {
        if (arr == null) return 0;
        int c = 0;
        for (int i = 0; i < arr.length; i++) {
            ItemStack s = arr[i];
            if (s != null && s.getItem() != null && s.stackSize > 0) {
                int ch = (chances != null && i < chances.length) ? chances[i] : 10000;
                if (ch >= 10000) c++;
            }
        }
        return c;
    }

    private static Method getIc2AdvExpandMethod(ClassLoader loader) {
        if (!ic2AdvReflectInit) {
            try {
                Class<?> advCls = Class.forName("ic2.core.AdvRecipe", false, loader);
                ic2AdvExpandMethod = advCls.getMethod("expand", Object.class);
            } catch (Throwable ignored) {
                ic2AdvExpandMethod = null;
            }
            ic2AdvReflectInit = true;
        }
        return ic2AdvExpandMethod;
    }

    private static void ensureShapedOreReflectInit(Class<?> cls) {
        if (shapedOreReflectInit) return;
        try {
            shapedOreWidthMethod = cls.getMethod("gt5u$getWidth");
            shapedOreHeightMethod = cls.getMethod("gt5u$getHeight");
        } catch (Throwable ignored) {
            shapedOreWidthMethod = null;
            shapedOreHeightMethod = null;
        }
        shapedOreReflectInit = true;
    }

    private static int readShapedOreWidth(ShapedOreRecipe sor) {
        if (GtMachineInspector.isGregTechLoaded()) {
            ensureShapedOreReflectInit(sor.getClass());
            Method m = shapedOreWidthMethod;
            if (m != null) {
                try {
                    Object v = m.invoke(sor);
                    if (v instanceof Integer && (Integer) v > 0) return (Integer) v;
                } catch (Throwable ignored) {}
            }
        }
        return readIntField(sor, "width", 3);
    }

    private static int readShapedOreHeight(ShapedOreRecipe sor) {
        if (GtMachineInspector.isGregTechLoaded()) {
            ensureShapedOreReflectInit(sor.getClass());
            Method m = shapedOreHeightMethod;
            if (m != null) {
                try {
                    Object v = m.invoke(sor);
                    if (v instanceof Integer && (Integer) v > 0) return (Integer) v;
                } catch (Throwable ignored) {}
            }
        }
        return readIntField(sor, "height", 3);
    }

    private static Field resolveCachedField(Class<?> rootClass, String fieldName) {
        if (rootClass == null || fieldName == null) return null;
        String cacheKey = rootClass.getName() + "#" + fieldName;
        Object cached = REFLECT_FIELD_CACHE.get(cacheKey);
        if (cached != null) {
            return cached == MISSING_REFLECT_FIELD ? null : (Field) cached;
        }
        Class<?> c = rootClass;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                REFLECT_FIELD_CACHE.putIfAbsent(cacheKey, f);
                return f;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                REFLECT_FIELD_CACHE.putIfAbsent(cacheKey, MISSING_REFLECT_FIELD);
                return null;
            }
        }
        REFLECT_FIELD_CACHE.putIfAbsent(cacheKey, MISSING_REFLECT_FIELD);
        return null;
    }

    private static int readIntField(Object target, String fieldName, int fallback) {
        if (target == null) return fallback;
        try {
            Field f = resolveCachedField(target.getClass(), fieldName);
            return f != null ? f.getInt(target) : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static Object readObjectField(Object target, String fieldName) {
        if (target == null) return null;
        try {
            Field f = resolveCachedField(target.getClass(), fieldName);
            return f != null ? f.get(target) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object[] readObjectArrayField(Object target, String fieldName) {
        Object v = readObjectField(target, fieldName);
        return v instanceof Object[] ? (Object[]) v : null;
    }
}
