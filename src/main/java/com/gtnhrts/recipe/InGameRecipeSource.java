package com.gtnhrts.recipe;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.ai.AiToolSchema;
import com.gtnhrts.core.ClientWarmupManager;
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
 * High-performance live 1.7.10 / GTNH 2.9.0 recipe source supporting items, fluids, multiblocks,
 * EBF heat/Cleanroom metadata, GT crafting tools, and IC2 AdvRecipe/AdvShapelessRecipe.
 *
 * <p>Builds a one-time O(1) output-keyed index across all GregTech 5u RecipeMap entries (items &amp; fluids),
 * Vanilla FurnaceRecipes, and Forge/Vanilla/GT/IC2 CraftingManager recipes.
 */
public final class InGameRecipeSource implements IRecipeSource {
    private static final InGameRecipeSource INSTANCE = new InGameRecipeSource();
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
        /** >= 0 means index in recipe.mOutputs; < 0 means fluid index (-1 - outputIdx) in recipe.mFluidOutputs. */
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

        IndexedFurnace(ItemStack input, ItemStack output) {
            this.input = input;
            this.output = output;
        }
    }

    /**
     * Pre-normalized craftable item entry used by UI search so typing in the crafting screen never
     * re-normalizes 50,000+ localized names or registry IDs per keystroke.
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
     * Immutable-after-publish recipe index snapshot safe for lock-free concurrent reads from the
     * client render thread and background warmup/planning workers.
     */
    private static final class RecipeIndexSnapshot {
        final Map<Long, List<IndexedGtRecipe>> gtByExact;
        final Map<Long, List<IndexedFurnace>> furnaceByExact;
        final Map<Long, List<IRecipe>> craftByExact;
        final Map<String, List<IndexedGtRecipe>> gtByFluidName;
        final Map<Item, List<IndexedGtRecipe>> gtByItem;
        final Map<Item, List<IndexedFurnace>> furnaceByItem;
        final Map<Item, List<IRecipe>> craftByItem;
        final List<RecipeStep> cokeOvenRecipes;
        volatile List<ItemKey> craftableOutputs;
        volatile List<SearchEntry> searchEntries;

        RecipeIndexSnapshot(Map<Long, List<IndexedGtRecipe>> gtByExact,
                            Map<Long, List<IndexedFurnace>> furnaceByExact,
                            Map<Long, List<IRecipe>> craftByExact,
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
     * Primitive packed-long array avoiding 500k+ single-element {@code long[1]} heap allocations
     * during Horn-SAT reachability closure.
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
     * Pure-Java headless-testable builder &amp; immutable compiled Horn-SAT rule graph.
     * Separates the expensive 45,000-recipe graph compilation (Steps 1–3e) from the &lt;1.5ms
     * flat {@code int[]} queue BFS executed whenever player/chest stock changes!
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
        }

        public int tokenCount() {
            return idToKey.length;
        }

        public int ruleCount() {
            return ruleOutputs.length;
        }

        /** Prebakes or registers explicit {@code oreTag -> canonical member keys} (headless-test friendly). */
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
         * Executes the pure O(E) flat {@code int[]} Horn-SAT BFS propagation for {@code initialStock}
         * in &lt;1.5ms without rebuilding any station/recipe rules.
         */
        public ReachabilityMap propagate(Map<ItemKey, Integer> initialStock) {
            int numTokens = idToKey.length;
            if (numTokens == 0) {
                return new ReachabilityMap(Collections.emptyMap(), Collections.emptyMap());
            }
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

            // Seed 0-input rules (e.g. enabled PASSIVE production lines) at depth 1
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
            return new ReachabilityMap(exactOut, wildOut);
        }
    }

    private static boolean isEquivalenceSeedOreTag(String oreTag) {
        return oreTag != null && !oreTag.isEmpty()
                && !oreTag.contains("Any") && !oreTag.contains("any")
                && !oreTag.startsWith("circuit") && !oreTag.startsWith("crafting");
    }

    private final ConcurrentHashMap<String, List<RecipeStep>> resolvedCache = new ConcurrentHashMap<>();
    private final Object indexLock = new Object();
    private final Object reachGraphLock = new Object();
    private volatile RecipeIndexSnapshot indexSnapshot;
    private volatile CompiledReachabilityGraph compiledGraph;
    private final ConcurrentHashMap<String, ReachabilityMap> reachResultCache = new ConcurrentHashMap<>(8);
    private final java.util.Deque<String> reachResultOrder = new java.util.ArrayDeque<>(MAX_REACH_CACHE_ENTRIES + 1);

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
     * Builds the full recipe index, pre-normalized UI search catalog, and Chisel carving cache
     * off the client render thread. Safe to invoke multiple times (subsequent calls are O(1)).
     */
    public int warmIndexAndSearchSync() {
        RecipeIndexSnapshot snap = ensureIndexedSnapshot();
        List<SearchEntry> entries = ensureSearchEntries(snap);
        try {
            if (com.gtnhrts.compat.ChiselRecipeBridge.isAvailable()) {
                com.gtnhrts.compat.ChiselRecipeBridge.getAllCarvingGroups();
            }
        } catch (Throwable ignored) {}
        return entries.size();
    }

    /**
     * Non-blocking UI search catalog accessor. Returns pre-normalized entries immediately when warm,
     * or schedules background warmup and returns an empty list without stalling the render thread.
     */
    public List<SearchEntry> getSearchEntriesNonBlocking() {
        RecipeIndexSnapshot snap = indexSnapshot;
        if (snap != null && snap.searchEntries != null) {
            return snap.searchEntries;
        }
        triggerAsyncWarmup();
        return Collections.emptyList();
    }

    /** Invalidates compiled Horn-SAT reachability rules &amp; cached reachability results when Production Lines change. */
    public void invalidateLineCache() {
        synchronized (reachGraphLock) {
            compiledGraph = null;
        }
        synchronized (reachResultOrder) {
            reachResultCache.clear();
            reachResultOrder.clear();
        }
    }

    public void clearCache() {
        synchronized (indexLock) {
            resolvedCache.clear();
            indexSnapshot = null;
        }
        invalidateLineCache();
        try {
            com.gtnhrts.tinkers.TinkersRecipeBridge.clearCache();
        } catch (Throwable ignored) {}
        try {
            com.gtnhrts.compat.ChiselRecipeBridge.clearCache();
        } catch (Throwable ignored) {}
    }

    /**
     * Returns all distinct craftable item output keys (including GT5u sub-meta machines, multiblock controllers,
     * plates, wires, circuits, and vanilla/mod crafting recipes) with live localized display names for AI search!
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
            // 1. Crafting Table outputs first (includes GT machines, multiblock controllers like Bricked Blast Furnace, casings!)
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
            // 2. Furnace outputs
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
            // 3. GT5u RecipeMap outputs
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
            // 4. Chisel 2 carving outputs (Bug #2: so Chisel variants appear in search instead of only vanilla cobblestone)
            if (com.gtnhrts.compat.ChiselRecipeBridge.isAvailable()) {
                for (List<ItemKey> grp : com.gtnhrts.compat.ChiselRecipeBridge.getAllCarvingGroups()) {
                    for (ItemKey k : grp) {
                        if (k != null) unique.putIfAbsent(k.canonicalKey(), k);
                    }
                }
            }
            // 5. Craftable GT / Coke-Oven / Water Fluids so fluid products can be searched directly in Commander UI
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

    private static long exactKey(Item item, int meta) {
        return (((long) Item.getIdFromItem(item)) << 32) | (meta & 0xFFFFFFFFL);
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
            Map<Long, List<IndexedGtRecipe>> gtByExact = new HashMap<>(16384);
            Map<Long, List<IndexedFurnace>> furnaceByExact = new HashMap<>(2048);
            Map<Long, List<IRecipe>> craftByExact = new HashMap<>(16384);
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
            long elapsed = System.currentTimeMillis() - t0;
            GtnhRtsMod.LOG.info("Indexed GTNH recipe graph in {}ms ({} GT item/fluid, {} Furnace, {} Crafting entries, {} distinct fluids).",
                    elapsed, gtCount, furCount, craftCount, gtByFluidName.size());
            ClientWarmupManager.logPerf("recipe_graph_index", elapsed,
                    "gt=" + gtCount + ", furnace=" + furCount + ", craft=" + craftCount + ", fluids=" + gtByFluidName.size());
            return snap;
        }
    }

    private int indexGtRecipes(Map<Long, List<IndexedGtRecipe>> gtByExact,
                               Map<String, List<IndexedGtRecipe>> gtByFluidName,
                               Map<Item, List<IndexedGtRecipe>> gtByItem) {
        if (!GtMachineInspector.isGregTechLoaded()) return 0;
        int total = 0;
        try {
            for (RecipeMap<?> map : RecipeMap.ALL_RECIPE_MAPS.values()) {
                if (map == null || map.unlocalizedName == null || map.unlocalizedName.isEmpty()) continue;
                String mapName = map.unlocalizedName;
                if (SKIPPED_RECIPE_MAPS.contains(mapName)) continue;

                boolean isFluidCannerMap = mapName.contains("fluidcanner");
                boolean isArcFurnaceMap = mapName.contains("arcfurnace");
                boolean isCauldronMap = "gt.recipe.cauldron".equals(mapName);

                for (GTRecipe r : map.getAllRecipes()) {
                    if (r == null || r.mHidden || (!isCauldronMap && r.mFakeRecipe)) continue;
                    // Skip space-only low-gravity recipes
                    if (Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.LOW_GRAVITY, Boolean.FALSE))) {
                        continue;
                    }
                    // User Directive / Bug #97a: Classify recycling precisely in 3 tiers:
                    //   Tier 1 (Explicit Whitelist): Brick/NetherBrick/Glass/Clay/Wood/Stone/Sandstone/Quartz/Obsidian
                    //          -> ALWAYS ALLOWED even if GT5u tagged RECYCLE (e.g. Brick -> Brick Dust)!
                    //   Tier 2 (Explicit Blacklist): Machines/Casings/Frames/Tools/Armor/GT fabricated parts (meta>=17000)
                    //          -> ALWAYS BLOCKED in crushing/remelting/smelting maps!
                    //   Tier 3 (Default): Skip other recipes tagged GTRecipeConstants.RECYCLE.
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

                    // 1. Index item outputs (Bug #104: allow >= 10% chance across all slots so Ore Washer / Chemical Bath /
                    //    Thermal Centrifuge / Sifter / HV+ Macerator ore byproducts like Gallium, Platinum, Indium, Gems work
                    //    automatically; Bug #97b ensures 1-slot machines never accept slot 1+, and ProductionPlanner always
                    //    ranks 100% deterministic recipes strictly ahead of chanced recipes!)
                    if (r.mOutputs != null) {
                        for (int i = 0; i < r.mOutputs.length; i++) {
                            ItemStack outStack = r.mOutputs[i];
                            if (outStack == null || outStack.getItem() == null || outStack.stackSize <= 0) continue;
                            int chance = (r.mOutputChances != null && i < r.mOutputChances.length) ? r.mOutputChances[i] : 10000;
                            if (chance < 1000) continue;
                            // Skip fluid-canner empty-cell/filled-cell packaging loops (we fill/drain cells directly in machine GUIs)
                            if (isFluidCannerMap && isFluidCellOnlyCanning(r)) continue;

                            Item item = outStack.getItem();
                            long key = exactKey(item, outStack.getItemDamage());
                            IndexedGtRecipe entry = new IndexedGtRecipe(mapName, r, i);
                            gtByExact.computeIfAbsent(key, k -> new ArrayList<>(4)).add(entry);
                            List<IndexedGtRecipe> byItem = gtByItem.computeIfAbsent(item, k -> new ArrayList<>(4));
                            if (byItem.size() < 256) {
                                byItem.add(entry);
                            }
                            // If a machine outputs a filled fluid cell (e.g., singleblock Electrolyzer -> Oxygen/Hydrogen Cell),
                            // also index it under that fluid name so downstream fluid stages can pour it directly!
                            if (!isFluidCannerMap) {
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

                    // 2. Index fluid outputs
                    if (r.mFluidOutputs != null && !isFluidCannerMap) {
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

    private static boolean isFluidCellOnlyCanning(GTRecipe r) {
        if (r.mOutputs != null && r.mOutputs.length == 1 && r.mOutputs[0] != null) {
            ItemStack out = r.mOutputs[0];
            if (ItemKeyAdapter.isEmptyFluidContainer(out) || ItemKeyAdapter.getContainedFluid(out) != null) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private int indexFurnaceRecipes(Map<Long, List<IndexedFurnace>> furnaceByExact,
                                    Map<Item, List<IndexedFurnace>> furnaceByItem) {
        int total = 0;
        Map<ItemStack, ItemStack> smelting = FurnaceRecipes.smelting().getSmeltingList();
        if (smelting == null) return 0;
        for (Map.Entry<ItemStack, ItemStack> e : smelting.entrySet()) {
            ItemStack in = e.getKey();
            ItemStack out = e.getValue();
            if (in == null || in.getItem() == null || out == null || out.getItem() == null || out.stackSize <= 0) continue;
            // Completely drop all smelting recycling/disassembly recipes (plates/gears/tools/armor/machines -> ingots)
            if (isFurnaceRecycleInput(in)) continue;
            Item item = out.getItem();
            IndexedFurnace entry = new IndexedFurnace(in, out);
            furnaceByExact.computeIfAbsent(exactKey(item, out.getItemDamage()), k -> new ArrayList<>(2)).add(entry);
            furnaceByItem.computeIfAbsent(item, k -> new ArrayList<>(2)).add(entry);
            total++;
        }
        return total;
    }

    private int indexCraftingRecipes(Map<Long, List<IRecipe>> craftByExact,
                                     Map<Item, List<IRecipe>> craftByItem) {
        int total = 0;
        @SuppressWarnings("unchecked")
        List<IRecipe> recipes = CraftingManager.getInstance().getRecipeList();
        if (recipes == null) return 0;
        Map<Long, Integer> primaryEndIdx = new HashMap<>();
        Map<Long, Integer> preferredEndIdx = new HashMap<>();
        for (IRecipe recipe : recipes) {
            if (recipe == null) continue;
            ItemStack out = recipe.getRecipeOutput();
            if (out == null || out.getItem() == null || out.stackSize <= 0) continue;
            Item item = out.getItem();
            long key = exactKey(item, out.getItemDamage());
            List<IRecipe> bucket = craftByExact.computeIfAbsent(key, k -> new ArrayList<>(2));
            // For GT MetaGeneratedTools (400+ material variants sharing one meta), rank common primary materials
            // (Iron/Bronze/Steel/WroughtIron/Flint/Wood) strictly ahead of secondary metals (Silver/Gold/Aluminium/Lead).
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
        if (!toolStack.hasTagCompound()) return true; // Keep dynamic NBT tool recipes (don't drop all GT tools!)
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
        List<RecipeStep> lineRecipes = com.gtnhrts.lines.ProductionLineRecipeBridge.findRecipesProducing(target);
        String cacheKey = target.canonicalKey();
        List<RecipeStep> cached = resolvedCache.get(cacheKey);
        if (cached != null) {
            if (lineRecipes.isEmpty()) return cached;
            List<RecipeStep> merged = new ArrayList<>(lineRecipes.size() + cached.size());
            merged.addAll(lineRecipes);
            merged.addAll(cached);
            return Collections.unmodifiableList(merged);
        }

        RecipeIndexSnapshot snap = ensureIndexedSnapshot();

        List<RecipeStep> found = new ArrayList<>();
        if (target.isFluid()) {
            collectGtFromIndex(snap.gtByFluidName.get(target.getFluidName()), found);
            collectRailcraftCokeOvenRecipes(snap, target, found);
            collectWaterFillRecipes(target, found);
            List<RecipeStep> unmod = Collections.unmodifiableList(found);
            resolvedCache.put(cacheKey, unmod);
            return mergeLineRecipes(lineRecipes, unmod);
        }
        if (target.isSmelteryFluid()) {
            found.addAll(com.gtnhrts.tinkers.TinkersRecipeBridge.findRecipesProducing(target));
            List<RecipeStep> unmod = Collections.unmodifiableList(found);
            resolvedCache.put(cacheKey, unmod);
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
            resolvedCache.put(cacheKey, Collections.emptyList());
            return lineRecipes.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(lineRecipes);
        }

        boolean hasFluidDiscriminator = hashIdx > 0 && target.registryId.indexOf("#fluid=", hashIdx) >= 0;
        boolean wildcard = target.meta == ItemKey.WILDCARD_META;
        long exact = exactKey(targetItem, target.meta);

        collectGtFromIndex(wildcard ? snap.gtByItem.get(targetItem) : snap.gtByExact.get(exact), found);
        collectFurnaceFromIndex(wildcard ? snap.furnaceByItem.get(targetItem) : snap.furnaceByExact.get(exact), found);
        collectCraftingFromIndex(wildcard ? snap.craftByItem.get(targetItem) : snap.craftByExact.get(exact), found);
        if (hasFluidDiscriminator && !found.isEmpty()) {
            // Drop recipes that produce the empty container instead of the requested #fluid=<name> filled cell!
            found.removeIf(step -> step == null || !ItemKeyAdapter.MatchLogic.matchesKey(step.primaryOutput, target));
        }
        // Bug #9: Cross-mod Crowbar unification — whether user clicked GT Crowbar or any Railcraft Crowbar,
        // gather ALL Crowbar recipes so ProductionPlanner automatically crafts the best available material!
        if (ProductionPlanner.isCrowbarKey(target)) {
            collectCrossModCrowbarRecipes(snap, target, found);
        }
        collectRailcraftCokeOvenRecipes(snap, target, found);
        found.addAll(com.gtnhrts.tinkers.TinkersRecipeBridge.findRecipesProducing(target));
        if (!wildcard) {
            if (!hasFluidDiscriminator) {
                found.addAll(com.gtnhrts.compat.ChiselRecipeBridge.findRecipesProducing(target));
            }
            collectWaterFillRecipes(target, found);
            collectFilledFluidContainerCanningRecipes(target, found);
        }

        List<RecipeStep> unmod = Collections.unmodifiableList(found);
        resolvedCache.put(cacheKey, unmod);
        return mergeLineRecipes(lineRecipes, unmod);
    }

    private static List<RecipeStep> mergeLineRecipes(List<RecipeStep> lineRecipes, List<RecipeStep> base) {
        if (lineRecipes == null || lineRecipes.isEmpty()) return base;
        List<RecipeStep> merged = new ArrayList<>(lineRecipes.size() + base.size());
        merged.addAll(lineRecipes);
        merged.addAll(base);
        return Collections.unmodifiableList(merged);
    }

    private void collectWaterFillRecipes(ItemKey target, List<RecipeStep> out) {
        if (target == null) return;
        if (target.isFluid()) {
            if ("water".equalsIgnoreCase(target.getFluidName())) {
                Item cellItem = GameData.getItemRegistry().getObject("IC2:itemFluidCell");
                if (cellItem != null) {
                    ItemKey emptyCell = ItemKeyAdapter.fromStack(new ItemStack(cellItem, 1, 0));
                    if (emptyCell != null) {
                        out.add(new RecipeStep(
                                "water_fill:fluid_cell",
                                RecipeStep.Kind.WATER_FILL,
                                "gtnhrts:water_source",
                                0, -1, 10,
                                Collections.singletonList(IngredientSpec.consumed(emptyCell, 1)),
                                null, false,
                                target, 1000, null));
                    }
                }
                Item vanillaBucket = GameData.getItemRegistry().getObject("minecraft:bucket");
                if (vanillaBucket != null) {
                    ItemKey emptyBucket = ItemKeyAdapter.fromStack(new ItemStack(vanillaBucket, 1, 0));
                    if (emptyBucket != null) {
                        out.add(new RecipeStep(
                                "water_fill:vanilla_bucket_fluid",
                                RecipeStep.Kind.WATER_FILL,
                                "gtnhrts:water_source",
                                0, -1, 10,
                                Collections.singletonList(IngredientSpec.consumed(emptyBucket, 1)),
                                null, false,
                                target, 1000, null));
                    }
                }
                Item clayBucket = GameData.getItemRegistry().getObject("IguanaTweaksTConstruct:clayBucketFired");
                if (clayBucket != null) {
                    ItemKey emptyClay = ItemKeyAdapter.fromStack(new ItemStack(clayBucket, 1, 0));
                    if (emptyClay != null) {
                        out.add(new RecipeStep(
                                "water_fill:clay_bucket_fluid",
                                RecipeStep.Kind.WATER_FILL,
                                "gtnhrts:water_source",
                                0, -1, 10,
                                Collections.singletonList(IngredientSpec.consumed(emptyClay, 1)),
                                null, false,
                                target, 1000, null));
                    }
                }
            }
            return;
        }
        String reg = target.registryId;
        if ("minecraft:water_bucket".equals(reg) && target.meta == 0) {
            Item empty = GameData.getItemRegistry().getObject("minecraft:bucket");
            if (empty != null) {
                ItemKey emptyKey = ItemKeyAdapter.fromStack(new ItemStack(empty, 1, 0));
                if (emptyKey != null) {
                    out.add(new RecipeStep(
                            "water_fill:vanilla_bucket",
                            RecipeStep.Kind.WATER_FILL,
                            "gtnhrts:water_source",
                            0, -1, 10,
                            Collections.singletonList(IngredientSpec.consumed(emptyKey, 1)),
                            null, false,
                            target, 1, null));
                }
            }
        } else if ("IguanaTweaksTConstruct:clayBucketWater".equals(reg) && target.meta == 0) {
            Item empty = GameData.getItemRegistry().getObject("IguanaTweaksTConstruct:clayBucketFired");
            if (empty != null) {
                ItemKey emptyKey = ItemKeyAdapter.fromStack(new ItemStack(empty, 1, 0));
                if (emptyKey != null) {
                    out.add(new RecipeStep(
                            "water_fill:clay_bucket",
                            RecipeStep.Kind.WATER_FILL,
                            "gtnhrts:water_source",
                            0, -1, 10,
                            Collections.singletonList(IngredientSpec.consumed(emptyKey, 1)),
                            null, false,
                            target, 1, null));
                }
            }
        } else if ("IC2:itemFluidCell#fluid=water".equals(reg) && target.meta == 0) {
            Item empty = GameData.getItemRegistry().getObject("IC2:itemFluidCell");
            if (empty != null) {
                ItemKey emptyKey = ItemKeyAdapter.fromStack(new ItemStack(empty, 1, 0));
                if (emptyKey != null) {
                    out.add(new RecipeStep(
                            "water_fill:ic2_water_cell",
                            RecipeStep.Kind.WATER_FILL,
                            "gtnhrts:water_source",
                            0, -1, 10,
                            Collections.singletonList(IngredientSpec.consumed(emptyKey, 1)),
                            null, false,
                            target, 1, null));
                }
            }
        }
    }

    /**
     * One-way Fluid Canner filling synthesis for filled fluid containers (e.g. {@code minecraft:lava_bucket},
     * {@code IC2:itemFluidCell#fluid=...}, GT/Forestry filled cells) so requesting a filled container directly
     * can fill an empty bucket/cell from {@code fluid:<name>} without creating empty&harr;full cycles.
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

            ItemKey emptyKey = null;
            if (filledStack.getItem() instanceof IFluidContainerItem) {
                int hashIdx = target.registryId.indexOf('#');
                String baseReg = hashIdx > 0 ? target.registryId.substring(0, hashIdx) : target.registryId;
                Item baseItem = GameData.getItemRegistry().getObject(baseReg);
                if (baseItem != null) {
                    ItemStack emptyStack = new ItemStack(baseItem, 1, target.meta == ItemKey.WILDCARD_META ? 0 : target.meta);
                    if (ItemKeyAdapter.isEmptyFluidContainer(emptyStack)) {
                        emptyKey = ItemKeyAdapter.fromStack(emptyStack);
                    }
                }
            } else {
                ItemStack drained = FluidContainerRegistry.drainFluidContainer(filledStack);
                if (drained != null && drained.getItem() != null) {
                    emptyKey = ItemKeyAdapter.fromStack(drained);
                }
            }
            if (emptyKey == null || emptyKey.matches(target)) return;

            List<IngredientSpec> inputs = Arrays.asList(
                    IngredientSpec.consumed(emptyKey, 1),
                    IngredientSpec.consumed(fluidKey, contained.amount));
            out.add(new RecipeStep(
                    "fluid_can:" + target.canonicalKey(),
                    RecipeStep.Kind.GT_MACHINE,
                    "gt.recipe.fluidcanner",
                    1, -1, 16,
                    inputs,
                    null, false,
                    target, 1, null));
        } catch (Throwable ignored) {}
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
                    int cookTime = Math.max(20, ((Number) rec.getClass().getMethod("getCookTime").invoke(rec)).intValue());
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
     * Pure-Java helper expanding different-amount fluid alternatives ({@code :flalt}) AFTER the full
     * {@code completeInputs} list (all item inputs + special items + ALL fluid inputs) has been assembled,
     * so 2nd/3rd fluid inputs are never dropped!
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
        int maxTotalVariants = 13; // primary + up to 12 :flalt variants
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

    private void collectGtFromIndex(List<IndexedGtRecipe> indexedList, List<RecipeStep> out) {
        if (indexedList == null || indexedList.isEmpty()) return;
        // Sort by voltage (mEUt) ascending first so LV/MV/HV recipes are NEVER crowded out by late-game UV/MAX recipes!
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
                // Cell-contained fluid output (e.g. Electrolyzer producing Oxygen Cell -> satisfies fluid:oxygen!)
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

            // Item inputs (Bug #95 / #103: Universal GT5u wildcard expansion via GTRecipe_WithAlt.mOreDictAlt/mOreDictIds,
            // GTOreDictUnificator.getAssociation, and Forge OreDictionary wildcard families)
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
                        if (oreAlts != null && oreAlts.size() > 1) {
                            inputs.add(IngredientSpec.tool(oreAlts, inKey.displayName));
                        } else {
                            inputs.add(IngredientSpec.nonConsumedCatalyst(inKey));
                        }
                    } else {
                        List<ItemKey> oreAlts = expandGtRecipeInputKeys(r, inIdx, inStack, inKey);
                        if (oreAlts != null && oreAlts.size() > 1) {
                            inputs.add(IngredientSpec.consumedAny(oreAlts, inStack.stackSize, inKey.displayName));
                        } else {
                            inputs.add(IngredientSpec.consumed(inKey, inStack.stackSize));
                        }
                    }
                }
            }

            // Special slot catalyst/tool inputs (r.mSpecialItems: ItemStack or ItemStack[])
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

            // Fluid inputs (Bug #103: also expand GTRecipe.mAltFluidInputs wildcard fluid alternatives AFTER all fluid slots!)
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

            // Extra item & fluid outputs (guaranteed 100% outputs only)
            // Note: do NOT append BOTH a filled fluid-cell ItemKey (#fluid=...) AND a separate fluid:... mB entry —
            // the filled cell ItemKey already satisfies both item-cell and fluid:... consumers without 2x matter creation!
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
            if (entry.outputIdx >= 0 && entry.outputIdx < 10000
                    && r.mOutputChances != null && entry.outputIdx < r.mOutputChances.length) {
                outChance = r.mOutputChances[entry.outputIdx];
            }
            boolean isDtMap = entry.recipeMapName.contains("distillationtower");
            int actualFlOutSlots = isCauldronMap ? 0
                    : (isDtMap ? countValidFluids(r.mFluidOutputs) : countGuaranteedFluids(r.mFluidOutputs, r.mFluidOutputChances));
            int primaryOutSlotIdx = entry.outputIdx >= 10000
                    ? (entry.outputIdx - 10000)
                    : Math.max(0, entry.outputIdx);
            int minTier = isCauldronMap ? 0 : RecipeStep.euToTier(r.mEUt);
            RecipeStep.Kind stepKind = isCauldronMap ? RecipeStep.Kind.CAULDRON_WASH : RecipeStep.Kind.GT_MACHINE;
            String rid = "gt:" + entry.recipeMapName + ":" + added + ":" + matchedOutKey.canonicalKey();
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
        // Recycle furnace inputs are already filtered out during indexFurnaceRecipes!
        int limit = Math.min(256, list.size());
        emitFurnaceSteps(list.subList(0, limit), false, out);
    }

    private static void emitFurnaceSteps(List<IndexedFurnace> list, boolean isRecycle, List<RecipeStep> out) {
        for (IndexedFurnace f : list) {
            ItemKey inKey = ItemKeyAdapter.fromStack(f.input);
            ItemKey outKey = ItemKeyAdapter.fromStack(f.output);
            if (inKey == null || outKey == null) continue;

            out.add(new RecipeStep(
                    "furnace:" + inKey.canonicalKey() + "->" + outKey.canonicalKey(),
                    RecipeStep.Kind.SMELTING,
                    "vanilla:furnace",
                    0,
                    -1,
                    0,
                    false,
                    isRecycle,
                    200,
                    Collections.singletonList(IngredientSpec.consumed(inKey, 1)),
                    Collections.emptyList(),
                    false,
                    outKey,
                    f.output.stackSize,
                    Collections.emptyList()
            ));
        }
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
     * Pure token classifier (unit-testable without Minecraft runtime) distinguishing fabricated metal-recycling
     * furnace inputs (iron armor/tools/doors/bars/plates/gears) from clean primary smelting feedstocks
     * (ores, crushed/purified/centrifuged ores, dusts, unfired clay/bricks, logs, sand, cobblestone, food).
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
        // Include gregtech:gt.metatool.01@20 (all GT material crowbars) if target was a Railcraft crowbar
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
        // Include Railcraft crowbars (Iron/Steel/Thaumium/Void) too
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
        // Bug #9: Keep all preferred GT MetaGeneratedTool materials (Wood/Flint/Bronze/Iron/WroughtIron/Steel/
        // DamascusSteel/StainlessSteel/CobaltBrass/VanadiumSteel/Titanium/TungstenSteel/etc.) so the planner
        // can automatically select the BEST tool material from the player's available stock (saws, files, crowbars, etc.)!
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

    /** Computes a durability/tier quality score for GT MetaGeneratedTools and Railcraft Crowbars (Bug #9). */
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
     * Bug #95 / #113 / #123: Pure classifier identifying plain-GTRecipe inputs that belong to strictly-equivalent
     * functional families ({@code dreamcraft:CircuitLV..UV} placeholder items and {@code craftingLens*}) whose
     * members are always interchangeable in GT5u machine recipes.
     *
     * <p>Concrete GT circuit items (e.g. {@code Good Integrated Circuit} {@code gt.metaitem.03@32079} inside
     * Circuit Assembler recipes) are intentionally NOT expanded across the whole {@code circuit*} voltage tier
     * on plain {@link GTRecipe} slots — GT5u only accepts arbitrary same-tier circuits when the recipe uses
     * {@code dreamcraft:Circuit*} or {@link GTRecipe.GTRecipe_WithAlt} ({@code mOreDictAlt}/{@code mOreDictIds})!</p>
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
     * Bug #95 / #103 / #113 / #114: Universal GT5u wildcard input expansion.
     * Queries GT5u's own {@link GTRecipe.GTRecipe_WithAlt#mOreDictAlt} / {@code mOreDictIds},
     * {@link GTOreDictUnificator#getAssociation(ItemStack)}, Forge {@link OreDictionary#WILDCARD_VALUE} (32767)
     * concrete sub-items, and strictly-equivalent circuit/lens OreDict families — without falsely cross-expanding
     * material-specific plain {@link GTRecipe} slots (e.g. Silicone Rubber Ingot vs Rubber Ingot).
     */
    private static List<ItemKey> expandGtRecipeInputKeys(GTRecipe recipe, int inputIdx, ItemStack inStack, ItemKey primaryKey) {
        if (inStack == null || inStack.getItem() == null || primaryKey == null) return null;
        List<ItemKey> alts = new ArrayList<>();

        // 1. GT5u GTRecipe_WithAlt explicit per-slot alternative stacks & OreDict IDs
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

        // 2. Bug #114: Forge OreDictionary.WILDCARD_VALUE (32767) -> expand to concrete meta 0 & sub-items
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

        // 3. GT5u GTOreDictUnificator authoritative prefix+material unification (matches GT5u isInputStackEqual)
        // Bug #123: Never unify concrete circuit items (e.g. Good Integrated Circuit in Circuit Assembler) across
        // the entire OrePrefixes.circuit tier unless the input is a dreamcraft:Circuit* tier placeholder!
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
                            addAltItemKey(ore, alts);
                            if (alts.size() >= MAX_ORE_ALTERNATIVES) break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 4. Strictly-equivalent Forge OreDictionary families (dreamcraft:Circuit* placeholders, crafting lenses)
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
     * Pure-Java helper stripping mod namespace up to and including {@code ':'}
     * (e.g. {@code "Railcraft:brick.abyssal"} -&gt; {@code "brick.abyssal"}).
     */
    public static String stripModNamespace(String reg) {
        if (reg == null || reg.isEmpty()) return "";
        int colon = reg.indexOf(':');
        return colon >= 0 ? reg.substring(colon + 1) : reg;
    }

    /**
     * Pure-Java sanitizer for recycle substring checks:
     * strips leading {@code <modid>:} namespaces on tokens (so {@code "railcraft:*"} is never banned by {@code "rail"}),
     * and masks safe raw/natural stems that contain fabricated substrings ({@code "chestnut"} vs {@code "chest"},
     * {@code "pumpkin"} vs {@code "pump"}, {@code "cellulose"} vs {@code "cell"}, and
     * {@code "oredense"}/{@code "denseore"} vs {@code "dense"}).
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
     * Bug #103: Pure general classifier for GT5u {@link OrePrefixes} that represent fabricated parts/machines/tools
     * (never valid as raw crushing/remelting recycling feedstock).
     */
    public static boolean isFabricatedGtPrefix(String prefixName) {
        if (prefixName == null || prefixName.isEmpty()) return false;
        String p = prefixName.toLowerCase(Locale.ROOT);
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
                || p.startsWith("machine") || p.startsWith("hull");
    }

    /**
     * Bug #103: Pure general classifier for GT5u {@link OrePrefixes} &amp; Forge OreDict prefixes that represent
     * raw/natural/mineral/building feedstocks (legitimate forward crushing even when GT5u tags RECYCLE=true).
     */
    public static boolean isRawOrNaturalPrefix(String prefixOrTag) {
        if (prefixOrTag == null || prefixOrTag.isEmpty()) return false;
        String p = prefixOrTag.toLowerCase(Locale.ROOT);
        if (isFabricatedGtPrefix(p)) return false;
        return p.startsWith("ore") || p.equals("rawore") || p.startsWith("crushed")
                || p.startsWith("dust") || p.startsWith("gem") || p.startsWith("ingot")
                || p.equals("nugget") || p.equals("shard") || p.equals("clump")
                || p.equals("reduced") || p.equals("crystalline") || p.equals("cleangravel")
                || p.equals("dirtygravel") || p.equals("milled") || p.equals("crystal")
                || p.equals("pearl") || p.equals("powder")
                || p.startsWith("brick") || p.startsWith("clay")
                || p.startsWith("stone") || p.startsWith("cobble") || p.startsWith("compressed")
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
                || p.equals("bone") || p.equals("rodblaze") || p.equals("reeds")
                || p.equals("sugarcane") || p.equals("wheat");
    }

    /**
     * Tier-1 General Forward-Processing Classifier: Legitimate raw/natural/building/mineral crushing feedstocks
     * across ALL mods (Bricks, Clay, Glass, Stone, Wood, Coal, Crops, Ores, Gems, Ingots, Dusts) determined via
     * GT5u {@link OrePrefixes}, Forge {@link OreDictionary}, and general material stems — NEVER blocked even if
     * GT5u tagged RECYCLE=true, while NEVER whitelisting any fabricated machine/part/tool/armor!
     */
    private static boolean isLegitForwardCrushingRecipe(String mapName, GTRecipe r) {
        if (mapName == null || r == null || r.mInputs == null || r.mInputs.length == 0) return false;
        // Bug #110: Also include fluidextractor so clean raw feedstocks like minecraft:glass -> 144L molten.glass (24t)
        // and clean ingots/dusts -> molten metal are NOT dropped by GT5u's RECYCLE tag (fabricated parts & polymer remelts
        // remain strictly blocked by isLegitForwardCrushStack & isUndesirableDecompressionRecipe!).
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

        // 1. Check GT5u authoritative OrePrefixes first
        try {
            ItemData assoc = GTOreDictUnificator.getAssociation(in);
            if (assoc != null && assoc.mPrefix != null) {
                String pname = assoc.mPrefix.name();
                if (isFabricatedGtPrefix(pname)) return false;
                if (isRawOrNaturalPrefix(pname)) return true;
            }
        } catch (Throwable ignored) {}

        // 2. Reject any fabricated GT machine/casing/frame/part (meta >= 17000) or blacklisted component token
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

        // 3. General OreDictionary raw/natural/building tag check (works across ALL mods!)
        for (String tag : tagList) {
            if (isRawOrNaturalPrefix(tag)) return true;
        }
        return isLegitForwardCrushInput(reg, in.getItemDamage());
    }

    /** Pure testable fallback classifier for raw/natural/building stems without OreDict metadata. */
    public static boolean isLegitForwardCrushInput(String reg, int meta) {
        if (reg == null || reg.isEmpty()) return false;
        if ("gregtech:gt.blockmachines".equals(reg) || "gregtech:gt.metatool.01".equals(reg)
                || reg.startsWith("gregtech:gt.blockcasings") || reg.startsWith("gregtech:gt.blockframes")) {
            return false;
        }
        if (("gregtech:gt.metaitem.01".equals(reg) || "gregtech:gt.metaitem.02".equals(reg)
                || "gregtech:gt.metaitem.03".equals(reg))) {
            return meta < 17000;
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
        // For Alloy Smelter, filter any remelt-recycling recipe using Mold (Ingot/Nugget/Block/Plate) on fabricated parts!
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
        for (ItemStack in : r.mInputs) {
            if (in == null || in.getItem() == null || in.stackSize <= 0) continue;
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

            // Also check GT5u authoritative OrePrefixes for fabricated parts across ALL mods (plate/gear/wire/pipe/circuit/toolHead/etc.)
            if (!(isAlloySmelter && in.stackSize == 0)) {
                try {
                    ItemData assoc = GTOreDictUnificator.getAssociation(in);
                    if (assoc != null && assoc.mPrefix != null && isFabricatedGtPrefix(assoc.mPrefix.name())) {
                        return true;
                    }
                } catch (Throwable ignored) {}
            }
            // Skip remelting non-raw inputs when Alloy Smelter has an ingot/nugget/block mold (keep legit ingot+mold / dust+mold / sand+mold!)
            if (isAlloySmelter && in.stackSize == 0) continue;
            String combined = (stripModNamespace(reg) + " " + unloc + " " + disp + oreTags).toLowerCase(Locale.ROOT);
            if (isUndesirableGtRecycleInput(reg, in.getItemDamage(), combined, isArc || isAlloySmelter)) {
                return true;
            }
            // Also skip melting fabricated plastic/polymer blocks/sheets/plates back into liquid while keeping
            // clean polymer/rubber ingots (bars) and pulps (dusts) available for Fluid Extractor -> Fluid Solidifier!
            if (mapName.contains("fluidextractor") && r.mFluidOutputs != null && r.mFluidOutputs.length > 0
                    && r.mFluidOutputs[0] != null && r.mFluidOutputs[0].getFluid() != null) {
                String outFl = r.mFluidOutputs[0].getFluid().getName();
                if (isPolymerOrRubberFluidName(outFl)) {
                    String prefixName = null;
                    try {
                        ItemData assoc = GTOreDictUnificator.getAssociation(in);
                        if (assoc != null && assoc.mPrefix != null) {
                            prefixName = assoc.mPrefix.name();
                        }
                    } catch (Throwable ignored) {}
                    if (!isCleanPolymerMeltFeedstock(prefixName, oreTags.toString())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Pure testable helper identifying molten rubber/polymer fluid names in GT5u. */
    public static boolean isPolymerOrRubberFluidName(String fluidName) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        String low = fluidName.toLowerCase(Locale.ROOT);
        return low.contains("plastic") || low.contains("polyethylene") || low.contains("ptfe")
                || low.contains("polytetrafluoroethylene") || low.contains("epoxy")
                || low.contains("polybenzimidazole") || low.contains("silicone") || low.contains("rubber");
    }

    /**
     * Pure testable helper allowing clean polymer/rubber pulps ({@code dust*}) and bars ({@code ingot*}) to melt
     * in {@code gt.recipe.fluidextractor} (e.g. LV Rubber Bar -> Molten Rubber -> Fluid Solidifier Rubber Ring/Sheet),
     * while blocking polymer blocks, plates/sheets, rings, pipes, and cables.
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
     * Bug #97a / User Directive: Completely eliminate ALL disassembly/recycling recipes across Macerator, Forge Hammer,
     * Fluid Extractor, Extractor, Arc Furnace, Alloy Smelter remelts, and Furnaces!
     * Any GT machine, casing, frame, tool, or fabricated meta-item (meta >= 17000: plates, casings, fine wires, gears,
     * rotors, rods, springs, bolts, screws, rings, foils, cells, motors, pistons, pumps, circuits, molds, etc.) is
     * strictly forbidden as raw recycling feedstock — only clean ores/dusts/ingots/nuggets/gems/blocks pass!
     */
    public static boolean isUndesirableGtRecycleInput(String reg, int meta, String combinedLower, boolean isArcOrRemelt) {
        if (reg != null) {
            if ("gregtech:gt.blockmachines".equals(reg)
                    || "gregtech:gt.metatool.01".equals(reg)
                    || reg.startsWith("gregtech:gt.blockcasings")
                    || reg.startsWith("gregtech:gt.blockframes")) {
                return true;
            }
            // GT5u MetaItem 01/02/03 meta 17000..31999 = ALL fabricated OrePrefix parts (plates, casings, wires, gears,
            // rotors, rods, springs, blades, bolts, screws, rings, foils, cells).
            // Bug #109: Do NOT blanket-block meta >= 32000 (custom items) — meta >= 32000 includes raw forward-processing
            // crystals/boules like Gallium Arsenide Crystal (gt.metaitem.03@32190), while fabricated meta >= 32000 parts
            // (motors, pistons, pumps, conveyors, circuits, molds, batteries) are caught by keywords/tokens/RECYCLE below!
            if (("gregtech:gt.metaitem.01".equals(reg) || "gregtech:gt.metaitem.02".equals(reg)
                    || "gregtech:gt.metaitem.03".equals(reg)) && meta >= 17000 && meta < 32000) {
                return true;
            }
        }
        if (combinedLower != null) {
            if (combinedLower.contains("活塞") || combinedLower.contains("马达")
                    || combinedLower.contains("机械臂") || combinedLower.contains("传送带")
                    || combinedLower.contains("电动泵") || combinedLower.contains("电路")
                    || combinedLower.contains("模具") || combinedLower.contains("车床")
                    || combinedLower.contains("研磨机") || combinedLower.contains("压缩机")
                    || combinedLower.contains("锻造锤") || combinedLower.contains("组装机")
                    || combinedLower.contains("合金炉") || combinedLower.contains("蒸馏")
                    || combinedLower.contains("锅炉") || combinedLower.contains("线圈")
                    || combinedLower.contains("框架") || combinedLower.contains("总线")
                    || combinedLower.contains("能源仓") || combinedLower.contains("维护仓")) {
                return true;
            }
        }
        String merged = stripModNamespace(reg) + " " + (combinedLower != null ? combinedLower : "");
        return isUndesirableRecycleInputToken(merged, isArcOrRemelt);
    }

    /**
     * Pure token classifier (unit-testable without Minecraft runtime) distinguishing fabricated/recyclable parts
     * from clean raw feedstock (ingots, dusts, blocks, sand, glass, wood, coal) for Fluid Extractor / Macerator / Arc Furnace.
     */
    public static boolean isUndesirableRecycleInputToken(String combinedLower, boolean isArcFurnace) {
        if (combinedLower == null || combinedLower.isEmpty()) return false;
        combinedLower = sanitizeForRecycleCheck(combinedLower);
        if (combinedLower.isEmpty()) return false;
        if (combinedLower.contains("superdense") || combinedLower.contains("dense")
                || combinedLower.contains("diode") || combinedLower.contains("hull")
                || combinedLower.contains("casing") || combinedLower.contains(" pipe")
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
            // Arc Furnace & Plasma Arc Furnace also never recycle fabricated plates/rods/sticks/pipes.
            // Clean feedstock (ingotIron, ingotCopper, blockIron, blockCopper, sand, glass, coal, logWood, plankWood, dust*) passes!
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
            // Optional reflection support for IC2 AdvRecipe & AdvShapelessRecipe (e.g., Universal Fluid Cell!)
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
                // CraftTweaker/MineTweaker advanced shaped recipe (used heavily in GTNH 2.9.0!)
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
                // Applied Energistics 2 ShapedRecipe (ME Drive, Terminals, Controllers, Interfaces, Cables!)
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

        // Never shift shaped recipes up/left: MC ShapedRecipes, ShapedOreRecipe, GTNH ShapedUniversalRecipe, and
        // CraftTweaker ShapedRecipe all evaluate only non-negative (dx, dy) offsets from the recipe's own coordinates!
        // A recipe with an empty top row (e.g., clayBucketUnfired at rows 1..2) MUST keep its original row/col slots.
        int maxR = -1, maxC = -1;
        int nonEmptyCount = 0;
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                if (grid.get(r * 3 + c) != null) {
                    nonEmptyCount++;
                    if (r > maxR) maxR = r;
                    if (c > maxC) maxC = c;
                }
            }
        }
        if (nonEmptyCount == 0) return null;

        List<IngredientSpec> aggregated = aggregateGridIngredients(grid);
        if (aggregated.isEmpty()) return null;

        // Filter self-identity / re-skin crafting recipes (e.g., Oak Stencil Table -> Spruce Stencil Table, same ItemKey!)
        for (IngredientSpec sp : aggregated) {
            if (!sp.nonConsumed && !sp.isProgrammedCircuit && sp.count >= outCount && sp.accepts(outKey)) {
                return null;
            }
        }

        // Only allow 2x2 inventory crafting if ALL ingredients actually sit within the top-left 2x2 AND the recipe's
        // declared width/height fits 2x2 (or it's a ShapedUniversalRecipe whose items all sit in top-left 2x2).
        boolean isUniversal = "com.dreammaster.recipes.ShapedUniversalRecipe".equals(recipe.getClass().getName());
        boolean fits2x2 = shaped
                ? (maxR <= 1 && maxC <= 1 && (isUniversal || (width <= 2 && height <= 2)))
                : (nonEmptyCount <= 4);
        RecipeStep.Kind kind = fits2x2 ? RecipeStep.Kind.CRAFTING_2X2 : RecipeStep.Kind.CRAFTING_3X3;

        // Bug #7: Record container-return items (e.g. clayBucketWater -> clayBucketFired, water_bucket -> bucket)
        // in extraOutputs so ProductionPlanner can recycle and refill buckets across multi-wave crafts!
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

    /** Expands a CraftTweaker/MineTweaker {@code minetweaker.api.item.IIngredient} into MC 1.7.10 ItemStacks. */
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

    /** Expands an AE2 {@code appeng.api.recipes.IIngredient} (or raw ItemStack) into MC 1.7.10 ItemStacks. */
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
            ItemKey m0 = ItemKeyAdapter.fromStack(new ItemStack(item, 1, 0));
            if (m0 != null && !alts.contains(m0)) {
                alts.add(m0);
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
        // Filled fluid containers (Water Bucket, Water Clay Bucket, Milk Bucket, Fluid Cells) drain on craft!
        if (ItemKeyAdapter.getContainedFluid(stack) != null) {
            return false;
        }
        if (item.hasContainerItem(stack)) {
            try {
                // Recipe ingredients often carry OreDictionary.WILDCARD_VALUE (32767) damage;
                // damageable crafting forms like WoodenBrickForm return null for damage >= maxDamage (32767 >= 300),
                // so always probe with damage=0 when the recipe stack has wildcard damage!
                ItemStack probe = stack;
                if (stack.getItemDamage() == OreDictionary.WILDCARD_VALUE) {
                    probe = stack.copy();
                    probe.setItemDamage(0);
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
     * Pure-Java collision-free signature across ALL alternatives in {@code spec} (not truncated to the first 4!).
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
     * Pure-Java check whether a shaped grid's non-null entries all fit inside the top-left 2x2 inventory grid
     * ({@code row <= 1 && col <= 1}), allowing early-game {@code ShapedUniversalRecipe} 2x2 crafts without a 3x3 table!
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
        return reachResultCache.containsKey(buildReachabilityCacheKey(initialStock, availableStations));
    }

    /**
     * Triggers background pre-computation of the Horn-SAT reachability closure for the supplied immutable
     * stock &amp; station snapshots so subsequent planning calls (Crafting / Tinkers / AI) hit warm cache in 0ms.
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
        ReachabilityMap cachedMap = reachResultCache.get(reachCacheKey);
        if (cachedMap != null) {
            return cachedMap;
        }

        CompiledReachabilityGraph graph = getOrCompileReachabilityGraph(snap, availableStations, graphSig);
        long tProp0 = System.nanoTime();
        ReachabilityMap result = graph.propagate(initialStock);
        long propUs = (System.nanoTime() - tProp0) / 1000L;
        GtnhRtsMod.LOG.debug("Horn-SAT stock reachability propagated in {}us ({} reachable across {} rules).",
                propUs, result.size(), graph.ruleCount());
        putReachabilityCache(reachCacheKey, result);
        return result;
    }

    private void putReachabilityCache(String key, ReachabilityMap map) {
        synchronized (reachResultOrder) {
            if (reachResultCache.containsKey(key)) {
                reachResultOrder.remove(key);
            } else if (reachResultOrder.size() >= MAX_REACH_CACHE_ENTRIES) {
                String oldest = reachResultOrder.pollFirst();
                if (oldest != null) {
                    reachResultCache.remove(oldest);
                }
            }
            reachResultCache.put(key, map);
            reachResultOrder.addLast(key);
        }
    }

    private CompiledReachabilityGraph getOrCompileReachabilityGraph(RecipeIndexSnapshot snap,
                                                                    List<WorldStation> availableStations,
                                                                    String graphSig) {
        CompiledReachabilityGraph cur = compiledGraph;
        if (cur != null && graphSig.equals(cur.signature)) {
            return cur;
        }
        synchronized (reachGraphLock) {
            cur = compiledGraph;
            if (cur != null && graphSig.equals(cur.signature)) {
                return cur;
            }
            long t0 = System.currentTimeMillis();
            CompiledReachabilityGraph built = compileReachabilityGraph(snap, availableStations, graphSig);
            compiledGraph = built;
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
        boolean hasTicStencil = false;
        boolean hasTicPartBuilder = false;
        boolean hasTicSmeltery = false;
        boolean hasTicCastingTable = false;
        boolean hasTicCastingBasin = false;
        if (availableStations != null) {
            for (WorldStation s : availableStations) {
                if (s == null) continue;
                if (s.supportsMachine("vanilla:furnace", 0, 0, false)) hasFurnace = true;
                if (s.type == StationType.CRAFTING_STATION) hasCraftingTable = true;
                if (s.type == StationType.TIC_STENCIL_TABLE) hasTicStencil = true;
                if (s.type == StationType.TIC_PART_BUILDER) hasTicPartBuilder = true;
                if (s.type == StationType.TIC_SMELTERY) hasTicSmeltery = true;
                if (s.type == StationType.TIC_CASTING_TABLE) hasTicCastingTable = true;
                if (s.type == StationType.TIC_CASTING_BASIN) hasTicCastingBasin = true;
            }
        }

        // 1. Add GT5u recipes matching at least one installed station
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
                    boolean isFluidCannerMap = mapName.contains("fluidcanner");
                    boolean isCauldronMap = "gt.recipe.cauldron".equals(mapName);

                    for (GTRecipe r : map.getAllRecipes()) {
                        try {
                            if (r == null || r.mHidden || (!isCauldronMap && r.mFakeRecipe)) continue;
                            if (Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.LOW_GRAVITY, Boolean.FALSE))) continue;
                            boolean gtTaggedRec = Boolean.TRUE.equals(r.getMetadataOrDefault(GTRecipeConstants.RECYCLE, Boolean.FALSE));
                            if (gtTaggedRec && !isLegitForwardCrushingRecipe(mapName, r)) continue;
                            if (isFluidCannerMap && isFluidCellOnlyCanning(r)) continue;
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
                            List<Integer> outs = new ArrayList<>();
                            if (r.mOutputs != null) {
                                for (int i = 0; i < r.mOutputs.length; i++) {
                                    if (i >= maxOutSlots) break;
                                    ItemStack os = r.mOutputs[i];
                                    if (os == null || os.getItem() == null || os.stackSize <= 0) continue;
                                    int ch = (r.mOutputChances != null && i < r.mOutputChances.length) ? r.mOutputChances[i] : 10000;
                                    if (ch < 1000) continue;
                                    String ck = fastCanonicalKey(os, itemRegCache);
                                    if (ck != null) outs.add(builder.intern(ck));
                                    if (!isFluidCannerMap) {
                                        FluidStack cfs = ItemKeyAdapter.getContainedFluid(os);
                                        if (cfs != null && cfs.getFluid() != null && cfs.amount > 0) {
                                            String fk = ItemKey.FLUID_PREFIX + cfs.getFluid().getName().toLowerCase(Locale.ROOT) + "@0";
                                            outs.add(builder.intern(fk));
                                        }
                                    }
                                }
                            }
                            if (r.mFluidOutputs != null && !isFluidCannerMap) {
                                for (int i = 0; i < r.mFluidOutputs.length; i++) {
                                    FluidStack fs = r.mFluidOutputs[i];
                                    if (fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
                                    int ch = (r.mFluidOutputChances != null && i < r.mFluidOutputChances.length) ? r.mFluidOutputChances[i] : 10000;
                                    if (ch < 10000) continue;
                                    String fk = ItemKey.FLUID_PREFIX + fs.getFluid().getName().toLowerCase(Locale.ROOT) + "@0";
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

        // 2. Add Vanilla Furnace rules (recycle inputs already filtered during indexFurnaceRecipes!)
        if (hasFurnace) {
            for (List<IndexedFurnace> list : snap.furnaceByExact.values()) {
                for (IndexedFurnace f : list) {
                    String inK = fastCanonicalKey(f.input, itemRegCache);
                    String outK = fastCanonicalKey(f.output, itemRegCache);
                    if (inK != null && outK != null) {
                        builder.addRule(Collections.singletonList(new int[]{builder.intern(inK)}),
                                Collections.singletonList(builder.intern(outK)));
                    }
                }
            }
        }

        // 3. Add CraftingManager rules (2x2 always available, 3x3 if Crafting Station available)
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

        // 3b. Add Tinkers' Construct Stencil, Part Builder, Smeltery Melt/Alloy, and Casting Table/Basin reachability rules
        if (com.gtnhrts.tinkers.TinkersRecipeBridge.isAvailable()) {
            if (hasTicStencil) {
                for (RecipeStep rs : com.gtnhrts.tinkers.TinkersRecipeBridge.getAllStencilRecipes()) {
                    addRecipeStepReachRule(rs, builder);
                }
            }
            if (hasTicPartBuilder) {
                for (RecipeStep rs : com.gtnhrts.tinkers.TinkersRecipeBridge.getAllPartBuilderRecipes()) {
                    addRecipeStepReachRule(rs, builder);
                }
            }
            if (com.gtnhrts.tinkers.TinkersRecipeBridge.isSmelteryAvailable()) {
                if (hasTicSmeltery) {
                    for (RecipeStep rs : com.gtnhrts.tinkers.TinkersRecipeBridge.getAllSmelteryMeltRecipes()) {
                        addRecipeStepReachRule(rs, builder);
                    }
                    for (RecipeStep rs : com.gtnhrts.tinkers.TinkersRecipeBridge.getAllSmelteryAlloyRecipes()) {
                        addRecipeStepReachRule(rs, builder);
                    }
                }
                if (hasTicCastingTable) {
                    for (RecipeStep rs : com.gtnhrts.tinkers.TinkersRecipeBridge.getAllCastingTableRecipes()) {
                        addRecipeStepReachRule(rs, builder);
                    }
                }
                if (hasTicCastingBasin) {
                    for (RecipeStep rs : com.gtnhrts.tinkers.TinkersRecipeBridge.getAllCastingBasinRecipes()) {
                        addRecipeStepReachRule(rs, builder);
                    }
                }
            }
        }

        // 3c. Add Chisel 2 carving equivalence groups via O(N) synthetic hub tokens (requires any Chisel tool)
        if (com.gtnhrts.compat.ChiselRecipeBridge.isAvailable()) {
            List<ItemKey> chiselTools = com.gtnhrts.compat.ChiselRecipeBridge.getChiselToolKeys();
            if (!chiselTools.isEmpty()) {
                int[] toolToks = new int[chiselTools.size()];
                for (int ti = 0; ti < chiselTools.size(); ti++) {
                    toolToks[ti] = builder.intern(chiselTools.get(ti).canonicalKey());
                }
                List<List<ItemKey>> groups = com.gtnhrts.compat.ChiselRecipeBridge.getAllCarvingGroups();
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

        // 3d. Add Water Source refill rules (empty bucket / fired clay bucket / fluid cell -> water-filled)
        boolean hasWaterSource = false;
        if (availableStations != null) {
            for (WorldStation s : availableStations) {
                if (s != null && s.type == StationType.WATER_SOURCE) {
                    hasWaterSource = true;
                    break;
                }
            }
        }
        if (hasWaterSource) {
            int waterFluidTok = builder.intern(ItemKey.FLUID_PREFIX + "water@0");
            builder.addRule(Collections.singletonList(new int[]{builder.intern("minecraft:bucket@0")}),
                    Arrays.asList(builder.intern("minecraft:water_bucket@0"), waterFluidTok));
            builder.addRule(Collections.singletonList(new int[]{builder.intern("IguanaTweaksTConstruct:clayBucketFired@0")}),
                    Arrays.asList(builder.intern("IguanaTweaksTConstruct:clayBucketWater@0"), waterFluidTok));
            builder.addRule(Collections.singletonList(new int[]{builder.intern("IC2:itemFluidCell@0")}),
                    Arrays.asList(builder.intern("IC2:itemFluidCell#fluid=water@0"), waterFluidTok));
        }

        // 3d-rc. Add Railcraft Coke Oven rules when present
        boolean hasRailcraftCokeOven = false;
        if (availableStations != null) {
            for (WorldStation s : availableStations) {
                if (s != null && s.type == StationType.RAILCRAFT_COKE_OVEN) {
                    hasRailcraftCokeOven = true;
                    break;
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

        // 3e. Add enabled BLACK_BOX and PASSIVE Production Lines to reachability closure
        for (com.gtnhrts.lines.ProductionLine pl : com.gtnhrts.lines.ProductionLineStore.get().getAllLines()) {
            if (pl == null || !pl.enabled || pl.outputPorts.isEmpty()) continue;
            if (pl.mode == com.gtnhrts.lines.ProductionLine.Mode.BLACK_BOX && !pl.inputPorts.isEmpty()) {
                for (com.gtnhrts.lines.ProductionLine.LineRecipe lr : pl.blackBoxRecipes) {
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
            } else if (pl.mode == com.gtnhrts.lines.ProductionLine.Mode.PASSIVE) {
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

    /** Pure-Java station capability signature used as the cache key for {@link CompiledReachabilityGraph}. */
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
                + "|lines=" + com.gtnhrts.lines.ProductionLineStore.get().getRevision();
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
                    return 99;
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
            if (!s.supportsMachine(mapName, tier, heat, cr)) continue;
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
