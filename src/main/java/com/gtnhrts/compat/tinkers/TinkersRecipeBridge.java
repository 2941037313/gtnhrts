package com.gtnhrts.compat.tinkers;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.RecipeStep;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.item.Item;
import net.minecraft.item.ItemArmor;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.FluidStack;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 面向 1.7.10 匠魂（Tinkers' Construct，{@code TConstruct-1.14.123-GTNH.jar}）的反射桥接层。
 *
 * <p>提供零编译期依赖的配方索引与自动化合成支持，涵盖：
 * <ul>
 *   <li><b>模具加工台（Stencil Table）</b>（{@code tconstruct:stencil_table}）：空白模具 -&gt; 木制模具</li>
 *   <li><b>部件加工台（Part Builder）</b>（{@code tconstruct:part_builder}）：可复用木制模具 + 材料 -&gt; 工具部件
 *       （通过 {@code PatternBuilder.getToolPart} 自动遵循 GTNH IguanaTweaks 材料禁用规则）</li>
 *   <li><b>工具站与工具组装台（Tool Station &amp; Tool Forge）</b>（{@code tconstruct:tool_station} / {@code tconstruct:tool_forge}）：
 *       头部 + 手柄 [+ 附件] [+ 额外大部件] -&gt; 组装成型的匠魂工具</li>
 * </ul>
 */
public final class TinkersRecipeBridge {
    private TinkersRecipeBridge() {}

    /** 已注册匠魂工具类型（镐、大锤、手斧等）的描述符。 */
    public static final class ToolSpec {
        public final String registryId;
        public final String displayName;
        public final Item toolItem;
        public final Item headItem;
        public final Item handleItem;
        public final Item accessoryItem; // 双部件工具（铲、手斧等）为 null
        public final Item extraItem;     // 四部件工具组装台重型工具（大锤、开掘铲等）非 null

        public ToolSpec(String registryId, String displayName, Item toolItem,
                        Item headItem, Item handleItem, Item accessoryItem, Item extraItem) {
            this.registryId = registryId;
            this.displayName = displayName;
            this.toolItem = toolItem;
            this.headItem = headItem;
            this.handleItem = handleItem;
            this.accessoryItem = accessoryItem;
            this.extraItem = extraItem;
        }

        public boolean requiresToolForge() {
            return extraItem != null;
        }

        public int partCount() {
            int c = 2;
            if (accessoryItem != null) c++;
            if (extraItem != null) c++;
            return c;
        }
    }

    /** 已注册匠魂工具材料（木头、燧石、铁、钢、钴等）的描述符。 */
    public static final class MaterialSpec {
        public final int id;
        public final String name;
        public final String displayName;
        public final int harvestLevel;
        public final int durability;
        public final int miningSpeed;
        public final int attack;
        public final float handleModifier;
        public final int primaryColor;

        public MaterialSpec(int id, String name, String displayName, int harvestLevel,
                            int durability, int miningSpeed, int attack, float handleModifier, int primaryColor) {
            this.id = id;
            this.name = name;
            this.displayName = displayName;
            this.harvestLevel = harvestLevel;
            this.durability = durability;
            this.miningSpeed = miningSpeed;
            this.attack = attack;
            this.handleModifier = handleModifier;
            this.primaryColor = primaryColor;
        }
    }

    private static volatile boolean reflectChecked;
    private static volatile boolean available;
    private static volatile boolean smelteryAvailable;

    private static Class<?> clsTConstruct;
    private static Class<?> clsTinkerTools;
    private static Class<?> clsStencilBuilder;
    private static Class<?> clsPatternBuilder;
    private static Class<?> clsToolBuilder;
    private static Class<?> clsTConstructRegistry;
    private static Class<?> clsToolCore;
    private static Class<?> clsIPattern;
    private static Class<?> clsIToolPart;
    private static Class<?> clsPatternTablePacket;

    // 冶炼炉与浇铸台反射句柄
    private static Class<?> clsSmeltery;
    private static Class<?> clsSmelteryLogic;
    private static Class<?> clsCastingBlockLogic;
    private static Class<?> clsFaucetLogic;
    private static Class<?> clsMultiServantLogic;
    private static Method mGetSmeltingList;
    private static Method mGetAlloyList;
    private static Method mGetTableCasting;
    private static Method mGetBasinCasting;
    private static Method mGetCastingRecipes;
    private static Method mGetMasterPosition;
    private static Method mGetBlockCapacity;
    private static Method mFaucetGetActive;
    private static Field fAlloyResult;
    private static Field fAlloyMixers;
    private static Field fCastOutput;
    private static Field fCastMetal;
    private static Field fCastItem;
    private static Field fCastConsume;
    private static Field fCastCoolTime;
    private static Field fWrapperItem;
    private static Field fWrapperMeta;
    private static Field fValidStructure;
    private static Field fMoltenMetal;
    private static Field fFuelAmount;
    private static Field fUseTime;
    private static Field fCurrentLiquid;
    private static Field fMaxLiquid;
    private static Field fClientRenderRuns;
    private static Method mSmelteryGetActive;
    private static Field fCastingLiquid;
    private static Field fFaucetLiquid;
    private static Field fCoordX;
    private static Field fCoordY;
    private static Field fCoordZ;
    private static Constructor<?> ctorSmelteryPacket;

    private static Method mGetStencils;
    private static Method mGetToolPart;
    private static Method mGetPatternCost;
    private static Method mBuildTool4;
    private static Method mGetHeadItem;
    private static Method mGetHandleItem;
    private static Method mGetAccessoryItem;
    private static Method mGetExtraItem;
    private static Method mGetLocalizedToolName;
    private static Method mSendToServer;
    private static Constructor<?> ctorPatternTablePacket;

    /** 匠魂冶炼炉合金化反应配方的纯 Java 描述符（流体名统一小写）。 */
    public static final class AlloyReactionRule {
        public final String outputFluid;
        public final java.util.Set<String> inputFluids;

        public AlloyReactionRule(String outputFluid, Collection<String> inputFluids) {
            this.outputFluid = normalizeSmelteryFluidName(outputFluid);
            java.util.Set<String> norm = new java.util.LinkedHashSet<>();
            if (inputFluids != null) {
                for (String f : inputFluids) {
                    String nf = normalizeSmelteryFluidName(f);
                    if (!nf.isEmpty()) {
                        norm.add(nf);
                    }
                }
            }
            this.inputFluids = Collections.unmodifiableSet(norm);
        }
    }

    /** 非标准 ToolMaterial 的匠魂自定义武器/弓箭部件材料类别。 */
    public enum SpecialPartKind {
        NONE,
        BOWSTRING,
        FLETCHING,
        ARROW_SHAFT
    }

    /** 浇铸制作金属模具/粘土模具时可安全消耗的廉价非金属部件模板材料 ID（石头、木头、燧石、仙人掌、骨头、地狱岩、纸）。 */
    public static final int[] SAFE_CAST_TEMPLATE_MATERIAL_IDS = new int[]{1, 0, 3, 4, 5, 6, 9};

    private static final List<AlloyReactionRule> FALLBACK_ALLOY_RULES = Collections.unmodifiableList(java.util.Arrays.asList(
            new AlloyReactionRule("molten.bronze", java.util.Arrays.asList("molten.copper", "molten.tin")),
            new AlloyReactionRule("bronze.molten", java.util.Arrays.asList("copper.molten", "tin.molten")),
            new AlloyReactionRule("molten.brass", java.util.Arrays.asList("molten.copper", "molten.zinc")),
            new AlloyReactionRule("brass.molten", java.util.Arrays.asList("copper.molten", "zinc.molten")),
            new AlloyReactionRule("molten.aluminumbrass", java.util.Arrays.asList("molten.copper", "molten.aluminium")),
            new AlloyReactionRule("molten.aluminumbrass", java.util.Arrays.asList("molten.copper", "molten.aluminum")),
            new AlloyReactionRule("aluminumbrass.molten", java.util.Arrays.asList("copper.molten", "aluminum.molten")),
            new AlloyReactionRule("molten.manyullyn", java.util.Arrays.asList("molten.cobalt", "molten.ardite")),
            new AlloyReactionRule("manyullyn.molten", java.util.Arrays.asList("cobalt.molten", "ardite.molten")),
            new AlloyReactionRule("molten.invar", java.util.Arrays.asList("molten.iron", "molten.nickel")),
            new AlloyReactionRule("invar.molten", java.util.Arrays.asList("iron.molten", "nickel.molten")),
            new AlloyReactionRule("molten.electrum", java.util.Arrays.asList("molten.gold", "molten.silver")),
            new AlloyReactionRule("electrum.molten", java.util.Arrays.asList("gold.molten", "silver.molten")),
            new AlloyReactionRule("molten.solderingalloy", java.util.Arrays.asList("molten.lead", "molten.tin")),
            new AlloyReactionRule("molten.alumite", java.util.Arrays.asList("molten.aluminium", "molten.iron", "molten.obsidian")),
            new AlloyReactionRule("molten.alumite", java.util.Arrays.asList("molten.aluminum", "molten.iron", "molten.obsidian")),
            new AlloyReactionRule("alumite.molten", java.util.Arrays.asList("aluminum.molten", "iron.molten", "obsidian.molten")),
            new AlloyReactionRule("molten.pigiron", java.util.Arrays.asList("molten.iron", "emerald.liquid", "blood")),
            new AlloyReactionRule("pigiron.molten", java.util.Arrays.asList("iron.molten", "emerald.liquid", "blood"))
    ));

    public static String normalizeSmelteryFluidName(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith(ItemKey.SMELTERY_FLUID_PREFIX)) {
            s = s.substring(ItemKey.SMELTERY_FLUID_PREFIX.length()).trim();
        } else if (s.startsWith(ItemKey.FLUID_PREFIX)) {
            s = s.substring(ItemKey.FLUID_PREFIX.length()).trim();
        }
        return s;
    }

    /**
     * 纯 Java 意外合金反应检测器：返回当候选流体 {@code candidateFluid} 进入已含有 {@code existingFluids}
     * 的冶炼炉储罐时会意外合成的不期望合金流体名；若完全安全（包括生成的合金恰好等于预期目标
     * {@code allowedAlloyOutput} 且不会引发其他意外合金反应）则返回 {@code null}。
     */
    public static String findReactingAlloyOutput(Collection<AlloyReactionRule> rules,
                                                 Collection<String> existingFluids,
                                                 String candidateFluid,
                                                 String allowedAlloyOutput) {
        if (rules == null || rules.isEmpty() || existingFluids == null || existingFluids.isEmpty()) {
            return null;
        }
        String cand = normalizeSmelteryFluidName(candidateFluid);
        if (cand.isEmpty()) return null;
        String allowed = normalizeSmelteryFluidName(allowedAlloyOutput);

        java.util.Set<String> tankSet = new java.util.HashSet<>();
        for (String ef : existingFluids) {
            String nf = normalizeSmelteryFluidName(ef);
            if (!nf.isEmpty()) {
                tankSet.add(nf);
            }
        }
        if (tankSet.isEmpty()) return null;
        tankSet.add(cand);
        if (tankSet.size() < 2) return null;

        for (AlloyReactionRule rule : rules) {
            if (rule == null || rule.inputFluids.size() < 2) continue;
            if (!rule.inputFluids.contains(cand)) continue;
            if (!tankSet.containsAll(rule.inputFluids)) continue;
            if (!allowed.isEmpty() && rule.outputFluid.equals(allowed)) {
                // 同时进一步校验新生成的目标合金本身不会与 tankSet 中的其他残留流体发生二次连锁合金反应！
                java.util.Set<String> afterAlloy = new java.util.HashSet<>(tankSet);
                afterAlloy.add(rule.outputFluid);
                for (AlloyReactionRule chain : rules) {
                    if (chain == null || chain.inputFluids.size() < 2) continue;
                    if (!chain.inputFluids.contains(rule.outputFluid)) continue;
                    if (afterAlloy.containsAll(chain.inputFluids) && !chain.outputFluid.equals(allowed)) {
                        return chain.outputFluid;
                    }
                }
                continue;
            }
            return rule.outputFluid;
        }
        return null;
    }

    public static boolean wouldFluidsReactInSmeltery(Collection<AlloyReactionRule> rules,
                                                     Collection<String> existingFluids,
                                                     String candidateFluid,
                                                     String allowedAlloyOutput) {
        return findReactingAlloyOutput(rules, existingFluids, candidateFluid, allowedAlloyOutput) != null;
    }

    public static String findReactingAlloyInSmeltery(Collection<String> existingFluids,
                                                     String candidateFluid,
                                                     String allowedAlloyOutput) {
        TinkersIndexSnapshot snap = isSmelteryAvailable() ? requireSnapshot() : indexSnapshot;
        Collection<AlloyReactionRule> rules = (snap != null && !snap.unmodAlloyReactions.isEmpty())
                ? snap.unmodAlloyReactions
                : FALLBACK_ALLOY_RULES;
        return findReactingAlloyOutput(rules, existingFluids, candidateFluid, allowedAlloyOutput);
    }

    public static boolean wouldFluidsReactInSmeltery(Collection<String> existingFluids,
                                                     String candidateFluid,
                                                     String allowedAlloyOutput) {
        return findReactingAlloyInSmeltery(existingFluids, candidateFluid, allowedAlloyOutput) != null;
    }

    /**
     * 在后台线程构建并通过 {@code volatile} 原子发布的发布后不可变索引快照，
     * 保证 UI 渲染帧绝不会读到半成品 Map，且全程零锁竞争。
     */
    private static final class TinkersIndexSnapshot {
        final String languageCode;
        final Map<String, List<RecipeStep>> stencilByOutput = new HashMap<>();
        final Map<String, List<RecipeStep>> partBuilderByOutput = new HashMap<>();
        final Map<String, List<RecipeStep>> partBuilderByItem = new HashMap<>();
        final Map<String, List<RecipeStep>> smelteryMeltByFluid = new HashMap<>();
        final Map<String, List<RecipeStep>> smelteryAlloyByFluid = new HashMap<>();
        final Map<String, List<RecipeStep>> castingTableByOutput = new HashMap<>();
        final Map<String, List<RecipeStep>> castingTableByItem = new HashMap<>();
        final Map<String, List<RecipeStep>> castingBasinByOutput = new HashMap<>();
        final List<RecipeStep> allStencilRecipes = new ArrayList<>();
        final List<RecipeStep> allPartBuilderRecipes = new ArrayList<>();
        final List<RecipeStep> allSmelteryMeltRecipes = new ArrayList<>();
        final List<RecipeStep> allSmelteryAlloyRecipes = new ArrayList<>();
        final List<RecipeStep> allCastingTableRecipes = new ArrayList<>();
        final List<RecipeStep> allCastingBasinRecipes = new ArrayList<>();
        final List<AlloyReactionRule> alloyReactions = new ArrayList<>();
        final List<ToolSpec> cachedTools = new ArrayList<>();
        final Map<String, ToolSpec> toolsByRegistryId = new HashMap<>();
        final List<MaterialSpec> cachedMaterials = new ArrayList<>();
        final Map<Integer, MaterialSpec> materialsById = new HashMap<>();

        List<RecipeStep> unmodStencil = Collections.emptyList();
        List<RecipeStep> unmodPartBuilder = Collections.emptyList();
        List<RecipeStep> unmodSmelteryMelt = Collections.emptyList();
        List<RecipeStep> unmodSmelteryAlloy = Collections.emptyList();
        List<RecipeStep> unmodCastingTable = Collections.emptyList();
        List<RecipeStep> unmodCastingBasin = Collections.emptyList();
        List<AlloyReactionRule> unmodAlloyReactions = Collections.emptyList();
        List<ToolSpec> unmodTools = Collections.emptyList();
        List<MaterialSpec> unmodMaterials = Collections.emptyList();

        final ConcurrentHashMap<String, List<MaterialSpec>> compatibleSlotCache = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, String> slotLabelCache = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, ItemStack> toolPreviewCache = new ConcurrentHashMap<>();

        TinkersIndexSnapshot(String languageCode) {
            this.languageCode = languageCode != null ? languageCode : "";
        }

        void freeze() {
            unmodStencil = Collections.unmodifiableList(allStencilRecipes);
            unmodPartBuilder = Collections.unmodifiableList(allPartBuilderRecipes);
            unmodSmelteryMelt = Collections.unmodifiableList(allSmelteryMeltRecipes);
            unmodSmelteryAlloy = Collections.unmodifiableList(allSmelteryAlloyRecipes);
            unmodCastingTable = Collections.unmodifiableList(allCastingTableRecipes);
            unmodCastingBasin = Collections.unmodifiableList(allCastingBasinRecipes);
            unmodAlloyReactions = Collections.unmodifiableList(alloyReactions);
            unmodTools = Collections.unmodifiableList(cachedTools);
            unmodMaterials = Collections.unmodifiableList(cachedMaterials);
        }
    }

    private static final Object INDEX_LOCK = new Object();
    private static volatile TinkersIndexSnapshot indexSnapshot;
    private static volatile long lastIndexFailMs;

    public static boolean isAvailable() {
        if (reflectChecked) return available;
        synchronized (TinkersRecipeBridge.class) {
            if (reflectChecked) return available;
            try {
                clsTConstruct = Class.forName("tconstruct.TConstruct");
                clsTinkerTools = Class.forName("tconstruct.tools.TinkerTools");
                clsStencilBuilder = Class.forName("tconstruct.library.crafting.StencilBuilder");
                clsPatternBuilder = Class.forName("tconstruct.library.crafting.PatternBuilder");
                clsToolBuilder = Class.forName("tconstruct.library.crafting.ToolBuilder");
                clsTConstructRegistry = Class.forName("tconstruct.library.TConstructRegistry");
                clsToolCore = Class.forName("tconstruct.library.tools.ToolCore");
                clsIPattern = Class.forName("tconstruct.library.util.IPattern");
                try {
                    clsIToolPart = Class.forName("tconstruct.library.util.IToolPart");
                } catch (Throwable ignored) {
                    clsIToolPart = null;
                }
                clsPatternTablePacket = Class.forName("tconstruct.util.network.PatternTablePacket");

                mGetStencils = clsStencilBuilder.getMethod("getStencils");
                mGetToolPart = clsPatternBuilder.getMethod("getToolPart", ItemStack.class, ItemStack.class, ItemStack.class);
                mGetPatternCost = clsIPattern.getMethod("getPatternCost", ItemStack.class);
                mBuildTool4 = clsToolBuilder.getMethod("buildTool",
                        ItemStack.class, ItemStack.class, ItemStack.class, ItemStack.class, String.class);
                mGetHeadItem = clsToolCore.getMethod("getHeadItem");
                mGetHandleItem = clsToolCore.getMethod("getHandleItem");
                mGetAccessoryItem = clsToolCore.getMethod("getAccessoryItem");
                mGetExtraItem = clsToolCore.getMethod("getExtraItem");
                mGetLocalizedToolName = clsToolCore.getMethod("getLocalizedToolName");

                Class<?> clsPipeline = Class.forName("tconstruct.util.network.PacketPipeline");
                Class<?> clsAbsPacket = Class.forName("mantle.common.network.AbstractPacket");
                mSendToServer = clsPipeline.getMethod("sendToServer", clsAbsPacket);
                ctorPatternTablePacket = clsPatternTablePacket.getConstructor(int.class, int.class, int.class, ItemStack.class);

                available = true;
                initSmelteryReflection();
            } catch (Throwable t) {
                available = false;
            } finally {
                reflectChecked = true;
            }
            return available;
        }
    }

    private static void initSmelteryReflection() {
        try {
            clsSmeltery = Class.forName("tconstruct.library.crafting.Smeltery");
            mGetSmeltingList = clsSmeltery.getMethod("getSmeltingList");
            mGetAlloyList = clsSmeltery.getMethod("getAlloyList");

            Class<?> clsAlloyMix = Class.forName("tconstruct.library.crafting.AlloyMix");
            fAlloyResult = clsAlloyMix.getField("result");
            fAlloyMixers = clsAlloyMix.getField("mixers");

            mGetTableCasting = clsTConstructRegistry.getMethod("getTableCasting");
            mGetBasinCasting = clsTConstructRegistry.getMethod("getBasinCasting");
            Class<?> clsLiquidCasting = Class.forName("tconstruct.library.crafting.LiquidCasting");
            mGetCastingRecipes = clsLiquidCasting.getMethod("getCastingRecipes");

            Class<?> clsCastingRecipe = Class.forName("tconstruct.library.crafting.CastingRecipe");
            fCastOutput = clsCastingRecipe.getField("output");
            fCastMetal = clsCastingRecipe.getField("castingMetal");
            fCastItem = clsCastingRecipe.getField("cast");
            fCastConsume = clsCastingRecipe.getField("consumeCast");
            fCastCoolTime = clsCastingRecipe.getField("coolTime");

            Class<?> clsItemMetaWrapper = Class.forName("mantle.utils.ItemMetaWrapper");
            fWrapperItem = clsItemMetaWrapper.getField("item");
            fWrapperMeta = clsItemMetaWrapper.getField("meta");

            Class<?> clsSmelteryPacket = Class.forName("tconstruct.util.network.SmelteryPacket");
            ctorSmelteryPacket = clsSmelteryPacket.getConstructor(
                    int.class, int.class, int.class, int.class, boolean.class, int.class);

            clsSmelteryLogic = Class.forName("tconstruct.smeltery.logic.SmelteryLogic");
            fValidStructure = clsSmelteryLogic.getField("validStructure");
            fMoltenMetal = clsSmelteryLogic.getField("moltenMetal");
            fFuelAmount = clsSmelteryLogic.getField("fuelAmount");
            fUseTime = clsSmelteryLogic.getField("useTime");
            fCurrentLiquid = clsSmelteryLogic.getField("currentLiquid");
            fMaxLiquid = clsSmelteryLogic.getField("maxLiquid");
            mGetBlockCapacity = clsSmelteryLogic.getMethod("getBlockCapacity");
            mSmelteryGetActive = clsSmelteryLogic.getMethod("getActive");
            try {
                fClientRenderRuns = clsSmelteryLogic.getDeclaredField("clientRenderRuns");
                fClientRenderRuns.setAccessible(true);
            } catch (Throwable ignored) {
                fClientRenderRuns = null;
            }

            clsCastingBlockLogic = Class.forName("tconstruct.smeltery.logic.CastingBlockLogic");
            fCastingLiquid = clsCastingBlockLogic.getField("liquid");

            clsFaucetLogic = Class.forName("tconstruct.smeltery.logic.FaucetLogic");
            mFaucetGetActive = clsFaucetLogic.getMethod("getActive");
            fFaucetLiquid = clsFaucetLogic.getField("liquid");

            clsMultiServantLogic = Class.forName("mantle.blocks.abstracts.MultiServantLogic");
            mGetMasterPosition = clsMultiServantLogic.getMethod("getMasterPosition");
            Class<?> clsCoordTuple = Class.forName("mantle.world.CoordTuple");
            fCoordX = clsCoordTuple.getField("x");
            fCoordY = clsCoordTuple.getField("y");
            fCoordZ = clsCoordTuple.getField("z");

            smelteryAvailable = true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[TinkersBridge] Smeltery/Casting reflection unavailable: {}", t.toString());
            smelteryAvailable = false;
        }
    }

    public static boolean isSmelteryAvailable() {
        return isAvailable() && smelteryAvailable;
    }

    public static boolean isIndexReady() {
        return indexSnapshot != null;
    }

    public static int getCachedToolCount() {
        TinkersIndexSnapshot snap = indexSnapshot;
        return snap != null ? snap.unmodTools.size() : 0;
    }

    public static int getCachedMaterialCount() {
        TinkersIndexSnapshot snap = indexSnapshot;
        return snap != null ? snap.unmodMaterials.size() : 0;
    }

    private static TinkersIndexSnapshot currentValidSnapshot() {
        TinkersIndexSnapshot snap = indexSnapshot;
        if (snap != null && !snap.languageCode.equals(RtsI18n.activeLanguageCode())) {
            clearCache();
            return null;
        }
        return snap;
    }

    public static void triggerAsyncWarmup() {
        if (currentValidSnapshot() != null) return;
        com.gtnhrts.core.ClientWarmupManager.runAsync("warmup:tinkers", new Runnable() {
            @Override
            public void run() {
                ensureIndexed();
            }
        });
    }

    public static void clearCache() {
        synchronized (INDEX_LOCK) {
            indexSnapshot = null;
            lastIndexFailMs = 0L;
        }
    }

    /**
     * 纯 Java 安全索引构建包装器：只要 {@code builder} 抛出任何异常即返回 {@code null}，
     * 绝对保证残缺的半成品快照永远不会被冻结或发布到 {@code indexSnapshot}。
     */
    public static <T> T buildSnapshotOrNullOnError(java.util.concurrent.Callable<T> builder) {
        if (builder == null) return null;
        try {
            return builder.call();
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("Error indexing Tinkers' Construct recipes (will retry cleanly): {}", t.toString());
            return null;
        }
    }

    public static void ensureIndexed() {
        if (currentValidSnapshot() != null || !isAvailable()) return;
        long now = System.currentTimeMillis();
        if (lastIndexFailMs > 0L && (now - lastIndexFailMs) < 5000L) return;
        synchronized (INDEX_LOCK) {
            if (currentValidSnapshot() != null || !isAvailable()) return;
            long nowLocked = System.currentTimeMillis();
            if (lastIndexFailMs > 0L && (nowLocked - lastIndexFailMs) < 5000L) return;
            long t0 = nowLocked;
            final String lang = RtsI18n.activeLanguageCode();
            TinkersIndexSnapshot built = buildSnapshotOrNullOnError(() -> {
                TinkersIndexSnapshot snap = new TinkersIndexSnapshot(lang);
                indexToolsAndMaterials(snap);
                indexStencilAndPartBuilderRecipes(snap);
                if (smelteryAvailable) {
                    indexSmelteryAndCastingRecipes(snap);
                }
                snap.freeze();
                return snap;
            });
            if (built != null) {
                lastIndexFailMs = 0L;
                indexSnapshot = built;
                long elapsed = System.currentTimeMillis() - t0;
                GtnhRtsMod.LOG.info("Indexed Tinkers' Construct in {}ms on {} ({} tools, {} materials, {} stencil, {} part-builder, {} melt, {} alloy, {} table-cast, {} basin-cast).",
                        elapsed, Thread.currentThread().getName(),
                        built.cachedTools.size(), built.cachedMaterials.size(),
                        built.allStencilRecipes.size(), built.allPartBuilderRecipes.size(),
                        built.allSmelteryMeltRecipes.size(), built.allSmelteryAlloyRecipes.size(),
                        built.allCastingTableRecipes.size(), built.allCastingBasinRecipes.size());
                com.gtnhrts.core.ClientWarmupManager.logPerf("tinkers_catalog", elapsed,
                        "tools=" + built.cachedTools.size() + " materials=" + built.cachedMaterials.size());
            } else {
                lastIndexFailMs = System.currentTimeMillis();
            }
        }
    }

    private static TinkersIndexSnapshot requireSnapshot() {
        TinkersIndexSnapshot snap = currentValidSnapshot();
        if (snap != null) return snap;
        ensureIndexed();
        return indexSnapshot;
    }

    private static void indexToolsAndMaterials(TinkersIndexSnapshot snap) throws Exception {
        // 1. 已注册的 ToolCore 工具实例
        @SuppressWarnings("unchecked")
        List<Object> tools = (List<Object>) clsTConstructRegistry.getField("tools").get(null);
        if (tools != null) {
            for (Object obj : tools) {
                if (!(obj instanceof Item)) continue;
                Item toolItem = (Item) obj;
                String regId = GameData.getItemRegistry().getNameForObject(toolItem);
                if (regId == null || regId.isEmpty()) continue;
                Item head = (Item) mGetHeadItem.invoke(obj);
                Item handle = (Item) mGetHandleItem.invoke(obj);
                if (head == null || handle == null) continue;
                Item acc = (Item) mGetAccessoryItem.invoke(obj);
                Item extra = (Item) mGetExtraItem.invoke(obj);
                String name;
                try {
                    name = (String) mGetLocalizedToolName.invoke(obj);
                } catch (Throwable ignored) {
                    name = regId;
                }
                if (name == null || name.isEmpty()) name = regId;
                ToolSpec spec = new ToolSpec(regId, name, toolItem, head, handle, acc, extra);
                snap.cachedTools.add(spec);
                snap.toolsByRegistryId.put(regId, spec);
            }
        }

        // 2. 已注册的 ToolMaterial 工具材料实例
        @SuppressWarnings("unchecked")
        Map<Integer, Object> mats = (Map<Integer, Object>) clsTConstructRegistry.getField("toolMaterials").get(null);
        if (mats != null) {
            for (Map.Entry<Integer, Object> e : mats.entrySet()) {
                int id = e.getKey();
                Object tm = e.getValue();
                if (tm == null) continue;
                try {
                    Class<?> tmCls = tm.getClass();
                    String rawName = (String) tmCls.getField("materialName").get(tm);
                    String locName;
                    try {
                        locName = (String) tmCls.getMethod("localizedName").invoke(tm);
                    } catch (Throwable ignored) {
                        locName = rawName;
                    }
                    if (locName == null || locName.isEmpty()) locName = rawName;
                    int hl = tmCls.getField("harvestLevel").getInt(tm);
                    int dur = tmCls.getField("durability").getInt(tm);
                    int spd = tmCls.getField("miningspeed").getInt(tm);
                    int atk = tmCls.getField("attack").getInt(tm);
                    float mod = tmCls.getField("handleModifier").getFloat(tm);
                    int col = tmCls.getField("primaryColor").getInt(tm) & 0xFFFFFF;
                    MaterialSpec ms = new MaterialSpec(id, rawName != null ? rawName : ("Mat#" + id),
                            locName, hl, dur, spd, atk, mod, col);
                    snap.cachedMaterials.add(ms);
                    snap.materialsById.put(id, ms);
                } catch (Throwable ignored) {}
            }
            snap.cachedMaterials.sort(Comparator.comparingInt(m -> m.id));
        }
    }

    private static void indexStencilAndPartBuilderRecipes(TinkersIndexSnapshot snap) throws Exception {
        Item blankPatternItem = (Item) clsTinkerTools.getField("blankPattern").get(null);
        if (blankPatternItem == null) return;
        ItemKey blankKey = ItemKeyAdapter.fromStack(new ItemStack(blankPatternItem, 1, 0));
        if (blankKey == null) return;

        @SuppressWarnings("unchecked")
        Collection<ItemStack> stencils = (Collection<ItemStack>) mGetStencils.invoke(null);
        if (stencils == null || stencils.isEmpty()) return;

        List<ItemStack> validStencils = new ArrayList<>();
        for (ItemStack st : stencils) {
            if (st == null || st.getItem() == null) continue;
            ItemKey patKey = ItemKeyAdapter.fromStack(st);
            if (patKey == null) continue;
            validStencils.add(st);

            RecipeStep step = new RecipeStep(
                    "tic_stencil:" + patKey.canonicalKey(),
                    RecipeStep.Kind.TIC_STENCIL,
                    "tconstruct:stencil_table",
                    0, -1, 0, false, false, 10000, 0, 5,
                    Collections.singletonList(IngredientSpec.consumed(blankKey, 1)),
                    Collections.emptyList(),
                    false,
                    patKey, 1,
                    Collections.emptyList()
            );
            snap.allStencilRecipes.add(step);
            snap.stencilByOutput.computeIfAbsent(patKey.canonicalKey(), k -> new ArrayList<>(1)).add(step);
        }

        // 索引部件加工台配方（由于 PatternBuilder.getToolPart 对部件加工台中被禁用的材料直接返回 null，
        // 因此天然自动遵守 GTNH IguanaTweaks 的材料限制规则！）
        Object pbInstance = clsPatternBuilder.getField("instance").get(null);
        if (pbInstance == null) return;
        @SuppressWarnings("unchecked")
        List<Object> pbMaterials = (List<Object>) clsPatternBuilder.getField("materials").get(pbInstance);
        if (pbMaterials == null || pbMaterials.isEmpty()) return;

        Field fItem = null, fDamage = null, fValue = null;
        for (Object matKeyObj : pbMaterials) {
            if (matKeyObj == null) continue;
            if (fItem == null) {
                Class<?> ikCls = matKeyObj.getClass();
                fItem = ikCls.getField("item");
                fDamage = ikCls.getField("damage");
                fValue = ikCls.getField("value");
            }
            Item matItem = (Item) fItem.get(matKeyObj);
            int matDmg = fDamage.getInt(matKeyObj);
            int matVal = fValue.getInt(matKeyObj);
            if (matItem == null || matVal <= 0) continue;

            int probeMeta = (matDmg == Short.MAX_VALUE || matDmg < 0) ? 0 : matDmg;
            ItemStack sampleMat = new ItemStack(matItem, 64, probeMeta);
            ItemKey matItemKey = ItemKeyAdapter.fromStack(new ItemStack(matItem, 1, probeMeta));
            if (matItemKey == null) continue;
            List<ItemKey> matAlts = new ArrayList<>();
            if (matDmg == Short.MAX_VALUE) {
                matItemKey = new ItemKey(matItemKey.registryId, ItemKey.WILDCARD_META, matItemKey.displayName, matItemKey.oreTags);
                matAlts.add(matItemKey);
                if (matItem.getHasSubtypes()) {
                    try {
                        List<ItemStack> subs = new ArrayList<>();
                        matItem.getSubItems(matItem, null, subs);
                        for (ItemStack sub : subs) {
                            ItemKey sk = ItemKeyAdapter.fromStack(sub);
                            if (sk != null && !matAlts.contains(sk)) matAlts.add(sk);
                        }
                    } catch (Throwable ignored) {}
                }
                if ("minecraft:planks".equals(matItemKey.registryId)) {
                    try {
                        List<ItemStack> planks = net.minecraftforge.oredict.OreDictionary.getOres("plankWood");
                        if (planks != null) {
                            for (ItemStack p : planks) {
                                ItemKey pk = ItemKeyAdapter.fromStack(p);
                                if (pk != null && !matAlts.contains(pk) && matAlts.size() < 256) {
                                    matAlts.add(pk);
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }

            for (ItemStack patStack : validStencils) {
                if (!clsIPattern.isInstance(patStack.getItem())) continue;
                int patCost;
                try {
                    patCost = (Integer) mGetPatternCost.invoke(patStack.getItem(), patStack);
                } catch (Throwable ignored) {
                    continue;
                }
                if (patCost <= 0) continue;

                int neededCount = Math.max(1, (patCost + matVal - 1) / matVal);
                if (neededCount > 64) continue;
                ItemStack probeInput = new ItemStack(matItem, neededCount, probeMeta);
                ItemStack[] result;
                try {
                    result = (ItemStack[]) mGetToolPart.invoke(pbInstance, probeInput, patStack, null);
                } catch (Throwable ignored) {
                    continue;
                }
                if (result == null || result.length == 0 || result[0] == null || result[0].getItem() == null) {
                    continue;
                }

                ItemKey outKey = ItemKeyAdapter.fromStack(result[0]);
                ItemKey patKey = ItemKeyAdapter.fromStack(patStack);
                if (outKey == null || patKey == null) continue;

                List<IngredientSpec> inputs = new ArrayList<>(2);
                // 木制模具在部件加工台中【绝不会被消耗】！
                inputs.add(IngredientSpec.nonConsumedCatalyst(patKey));
                if (!matAlts.isEmpty()) {
                    inputs.add(IngredientSpec.consumedAny(matAlts, neededCount, matItemKey.displayName));
                } else {
                    inputs.add(IngredientSpec.consumed(matItemKey, neededCount));
                }

                RecipeStep step = new RecipeStep(
                        "tic_part:" + patKey.meta + ":" + matItemKey.canonicalKey() + "->" + outKey.canonicalKey(),
                        RecipeStep.Kind.TIC_PART_BUILDER,
                        "tconstruct:part_builder",
                        0, -1, 0, false, false, 10000, 0, 5,
                        inputs,
                        Collections.emptyList(),
                        false,
                        outKey, Math.max(1, result[0].stackSize),
                        Collections.emptyList()
                );
                snap.allPartBuilderRecipes.add(step);
                snap.partBuilderByOutput.computeIfAbsent(outKey.canonicalKey(), k -> new ArrayList<>(2)).add(step);
                snap.partBuilderByItem.computeIfAbsent(outKey.registryId, k -> new ArrayList<>(8)).add(step);
            }
        }

        // 同时索引 TConstructRegistry.customMaterials（弓弦材料 BowstringMaterial、箭羽材料 FletchingMaterial、箭杆材料 ArrowShaftMaterial），
        // 确保十字弩 / 短弓 / 长弓 / 箭矢 / 弩箭的全部部件都能在配方树中完整展开！
        indexCustomPartBuilderRecipes(snap, pbInstance, validStencils);

        // 对通配部件加工列表排序，使廉价的石头/木头/燧石制模模板始终排在最前面
        for (List<RecipeStep> list : snap.partBuilderByItem.values()) {
            list.sort(Comparator.comparingInt(r -> partTemplateMaterialRank(r.primaryOutput.meta)));
        }
    }

    @SuppressWarnings("unchecked")
    private static void indexCustomPartBuilderRecipes(TinkersIndexSnapshot snap, Object pbInstance, List<ItemStack> validStencils) {
        if (pbInstance == null || validStencils == null || validStencils.isEmpty()) return;
        List<Object> customs;
        try {
            customs = (List<Object>) clsTConstructRegistry.getField("customMaterials").get(null);
        } catch (Throwable ignored) {
            return;
        }
        if (customs == null || customs.isEmpty()) return;

        java.util.Set<String> seenIds = new java.util.HashSet<>();
        for (Object cm : customs) {
            if (cm == null) continue;
            Integer valObj = readIntFieldHierarchy(cm, "value");
            int matVal = (valObj != null && valObj.intValue() > 0) ? valObj.intValue() : 2;
            ItemStack inStack = readFieldHierarchy(cm, "input", ItemStack.class);
            String oredict = readFieldHierarchy(cm, "oredict", String.class);

            ItemStack probeStack = null;
            List<ItemKey> altKeys = new ArrayList<>();
            String altLabel = "";
            if (inStack != null && inStack.getItem() != null) {
                int rawDmg = inStack.getItemDamage();
                int probeMeta = (rawDmg == Short.MAX_VALUE || rawDmg < 0) ? 0 : rawDmg;
                probeStack = new ItemStack(inStack.getItem(), 1, probeMeta);
                ItemKey k = ItemKeyAdapter.fromStack(probeStack);
                if (k != null) {
                    if (rawDmg == Short.MAX_VALUE) {
                        k = new ItemKey(k.registryId, ItemKey.WILDCARD_META, k.displayName, k.oreTags);
                    }
                    altKeys.add(k);
                    altLabel = k.displayName;
                }
            } else if (oredict != null && !oredict.trim().isEmpty()) {
                altLabel = oredict.trim();
                List<ItemStack> ores = net.minecraftforge.oredict.OreDictionary.getOres(altLabel);
                if (ores != null) {
                    for (ItemStack ore : ores) {
                        if (ore == null || ore.getItem() == null) continue;
                        int rawDmg = ore.getItemDamage();
                        int probeMeta = (rawDmg == Short.MAX_VALUE || rawDmg < 0) ? 0 : rawDmg;
                        ItemStack concrete = new ItemStack(ore.getItem(), 1, probeMeta);
                        if (probeStack == null) probeStack = concrete;
                        ItemKey k = ItemKeyAdapter.fromStack(concrete);
                        if (k != null) {
                            if (rawDmg == Short.MAX_VALUE) {
                                k = new ItemKey(k.registryId, ItemKey.WILDCARD_META, k.displayName, k.oreTags);
                            }
                            if (!altKeys.contains(k)) altKeys.add(k);
                        }
                    }
                }
            }
            if (probeStack == null || altKeys.isEmpty()) continue;
            int probeMeta = probeStack.getItemDamage();

            for (ItemStack patStack : validStencils) {
                if (!clsIPattern.isInstance(patStack.getItem())) continue;
                int patCost;
                try {
                    patCost = (Integer) mGetPatternCost.invoke(patStack.getItem(), patStack);
                } catch (Throwable ignored) {
                    continue;
                }
                if (patCost <= 0) continue;

                int neededCount = Math.max(1, (patCost + matVal - 1) / matVal);
                if (neededCount > 64) continue;
                ItemStack[] result = null;
                try {
                    result = (ItemStack[]) mGetToolPart.invoke(pbInstance, new ItemStack(probeStack.getItem(), neededCount, probeMeta), patStack, null);
                    // TinkerToolEvents.craftBowString 硬编码要求输入堆叠数 stack.stackSize >= 3（哪怕 patCost/matVal < 3）
                    if ((result == null || result.length == 0 || result[0] == null) && neededCount < 3) {
                        result = (ItemStack[]) mGetToolPart.invoke(pbInstance, new ItemStack(probeStack.getItem(), 3, probeMeta), patStack, null);
                        if (result != null && result.length > 0 && result[0] != null) {
                            neededCount = 3;
                        }
                    }
                } catch (Throwable ignored) {
                    continue;
                }
                if (result == null || result.length == 0 || result[0] == null || result[0].getItem() == null) {
                    continue;
                }
                ItemKey outKey = ItemKeyAdapter.fromStack(result[0]);
                ItemKey patKey = ItemKeyAdapter.fromStack(patStack);
                if (outKey == null || patKey == null) continue;

                String recId = "tic_custom_part:" + patKey.meta + ":" + altKeys.get(0).canonicalKey() + "->" + outKey.canonicalKey();
                if (!seenIds.add(recId)) continue;

                List<IngredientSpec> inputs = new ArrayList<>(2);
                inputs.add(IngredientSpec.nonConsumedCatalyst(patKey));
                inputs.add(altKeys.size() == 1
                        ? IngredientSpec.consumed(altKeys.get(0), neededCount)
                        : IngredientSpec.consumedAny(altKeys, neededCount, altLabel));

                RecipeStep step = new RecipeStep(
                        recId,
                        RecipeStep.Kind.TIC_PART_BUILDER,
                        "tconstruct:part_builder",
                        0, -1, 0, false, false, 10000, 0, 5,
                        inputs,
                        Collections.emptyList(),
                        false,
                        outKey, Math.max(1, result[0].stackSize),
                        Collections.emptyList()
                );
                snap.allPartBuilderRecipes.add(step);
                snap.partBuilderByOutput.computeIfAbsent(outKey.canonicalKey(), k -> new ArrayList<>(2)).add(step);
                snap.partBuilderByItem.computeIfAbsent(outKey.registryId, k -> new ArrayList<>(8)).add(step);
            }
        }
    }

    public static int partTemplateMaterialRank(int meta) {
        if (meta == 1) return 0; // 石头（圆石）—— 最佳制模消耗模板！
        if (meta == 0) return 1; // 木头
        if (meta == 3) return 2; // 燧石
        if (meta == 4) return 3; // 仙人掌
        if (meta == 5) return 4; // 骨头
        if (meta == 6) return 5; // 地狱岩
        if (meta == 9) return 6; // 纸
        return 10 + Math.max(0, meta);
    }

    public static boolean isSafeCastTemplateMaterialId(int meta) {
        for (int id : SAFE_CAST_TEMPLATE_MATERIAL_IDS) {
            if (id == meta) return true;
        }
        return false;
    }

    /**
     * 仅保留廉价非金属模板材料 ID（{@code 石头=1, 木头=0, 燧石=3, 仙人掌=4, 骨头=5, 地狱岩=6, 纸=9}）
     * 并按 {@link #partTemplateMaterialRank(int)} 排序；在已知时优先排入可在部件加工台直接制作的材料 meta。
     */
    public static List<Integer> orderSafeCastTemplateMaterialIds(Collection<Integer> craftablePartBuilderMetas) {
        List<Integer> primary = new ArrayList<>(SAFE_CAST_TEMPLATE_MATERIAL_IDS.length);
        List<Integer> secondary = new ArrayList<>(SAFE_CAST_TEMPLATE_MATERIAL_IDS.length);
        boolean hasCraftableFilter = craftablePartBuilderMetas != null && !craftablePartBuilderMetas.isEmpty();
        for (int id : SAFE_CAST_TEMPLATE_MATERIAL_IDS) {
            if (!hasCraftableFilter || craftablePartBuilderMetas.contains(id)) {
                primary.add(id);
            } else {
                secondary.add(id);
            }
        }
        primary.sort(Comparator.comparingInt(TinkersRecipeBridge::partTemplateMaterialRank));
        secondary.sort(Comparator.comparingInt(TinkersRecipeBridge::partTemplateMaterialRank));
        List<Integer> ordered = new ArrayList<>(SAFE_CAST_TEMPLATE_MATERIAL_IDS.length);
        ordered.addAll(primary);
        ordered.addAll(secondary);
        return ordered;
    }

    /**
     * 纯 Java 辅助方法：为会被消耗掉的制模工具部件模板构造安全的 {@link IngredientSpec}，
     * 严禁使用 {@link ItemKey#WILDCARD_META} 通配符，从而绝不会把背包/仓储里的钴、玛玉灵或金属部件烧毁！
     */
    public static IngredientSpec buildSafeConsumedPartCastSpec(String partRegistryId,
                                                               String baseDisplayName,
                                                               int count,
                                                               Collection<Integer> craftablePartBuilderMetas) {
        List<Integer> orderedIds = orderSafeCastTemplateMaterialIds(craftablePartBuilderMetas);
        List<ItemKey> safeAlts = new ArrayList<>(orderedIds.size());
        String label = (baseDisplayName != null && !baseDisplayName.isEmpty()) ? baseDisplayName : partRegistryId;
        for (int matId : orderedIds) {
            safeAlts.add(ItemKey.of(partRegistryId, matId, label));
        }
        return IngredientSpec.consumedAny(safeAlts, Math.max(1, count), label);
    }

    private static boolean isToolPartItem(TinkersIndexSnapshot snap, Item item, String regId) {
        if (item == null) return false;
        if (clsIToolPart != null && clsIToolPart.isInstance(item)) return true;
        if (snap != null) {
            if (regId != null && snap.partBuilderByItem.containsKey(regId)) return true;
            for (ToolSpec ts : snap.cachedTools) {
                if (ts.headItem == item || ts.handleItem == item
                        || ts.accessoryItem == item || ts.extraItem == item) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void indexSmelteryAndCastingRecipes(TinkersIndexSnapshot snap) throws Exception {
        // 1. 冶炼炉熔融配方（Smeltery.getSmeltingList(): Map<ItemMetaWrapper, FluidStack>）
        @SuppressWarnings("unchecked")
        Map<Object, FluidStack> smeltingMap = (Map<Object, FluidStack>) mGetSmeltingList.invoke(null);
        if (smeltingMap != null && !smeltingMap.isEmpty()) {
            Map<String, List<Object[]>> perFluidRaw = new HashMap<>();
            for (Map.Entry<Object, FluidStack> e : smeltingMap.entrySet()) {
                Object wrapper = e.getKey();
                FluidStack fs = e.getValue();
                if (wrapper == null || fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
                Item item = (Item) fWrapperItem.get(wrapper);
                Integer metaObj = (Integer) fWrapperMeta.get(wrapper);
                if (item == null || metaObj == null) continue;
                int meta = metaObj;
                if (meta < 0 || meta == Short.MAX_VALUE) meta = 0;
                ItemStack sample = new ItemStack(item, 1, meta);
                if (isUndesirableSmelteryMeltInput(item, sample)) continue;

                ItemKey inKey = ItemKeyAdapter.fromStack(sample);
                ItemKey outFluidKey = ItemKeyAdapter.fromSmelteryFluid(fs);
                if (inKey == null || outFluidKey == null) continue;

                int rank = smelteryMeltInputRank(sample, inKey);
                String fname = outFluidKey.getSmelteryFluidName();
                perFluidRaw.computeIfAbsent(fname, k -> new ArrayList<>())
                        .add(new Object[]{rank, fs.amount, inKey, outFluidKey});
            }

            for (Map.Entry<String, List<Object[]>> fe : perFluidRaw.entrySet()) {
                String fname = fe.getKey();
                List<Object[]> entries = fe.getValue();
                entries.sort(Comparator
                        .comparingInt((Object[] a) -> (Integer) a[0])
                        .thenComparingInt(a -> -((Integer) a[1])));
                int cap = Math.min(64, entries.size());
                List<RecipeStep> bucket = snap.smelteryMeltByFluid.computeIfAbsent(fname, k -> new ArrayList<>(cap));
                for (int i = 0; i < cap; i++) {
                    Object[] row = entries.get(i);
                    int amountMb = (Integer) row[1];
                    ItemKey inKey = (ItemKey) row[2];
                    ItemKey outFluidKey = (ItemKey) row[3];
                    RecipeStep step = new RecipeStep(
                            "tic_melt:" + inKey.canonicalKey() + "->" + fname,
                            RecipeStep.Kind.TIC_SMELTERY_MELT,
                            "tconstruct:smeltery",
                            0, -1, 0, false, false, 10000, 0, 80,
                            Collections.singletonList(IngredientSpec.consumed(inKey, 1)),
                            Collections.emptyList(),
                            false,
                            outFluidKey, amountMb,
                            Collections.emptyList()
                    );
                    bucket.add(step);
                    snap.allSmelteryMeltRecipes.add(step);
                }
            }
        }

        // 2. 冶炼炉合金配方（Smeltery.getAlloyList(): List<AlloyMix>）
        @SuppressWarnings("unchecked")
        List<Object> alloys = (List<Object>) mGetAlloyList.invoke(null);
        if (alloys != null) {
            int alloyIdx = 0;
            for (Object mixObj : alloys) {
                if (mixObj == null) continue;
                FluidStack result = (FluidStack) fAlloyResult.get(mixObj);
                @SuppressWarnings("unchecked")
                List<FluidStack> mixers = (List<FluidStack>) fAlloyMixers.get(mixObj);
                if (result == null || result.getFluid() == null || result.amount <= 0
                        || mixers == null || mixers.isEmpty()) {
                    continue;
                }
                ItemKey outKey = ItemKeyAdapter.fromSmelteryFluid(result);
                if (outKey == null) continue;
                List<IngredientSpec> inputs = new ArrayList<>(mixers.size());
                List<String> mixerFluidNames = new ArrayList<>(mixers.size());
                boolean ok = true;
                for (FluidStack m : mixers) {
                    if (m == null || m.getFluid() == null || m.amount <= 0) {
                        ok = false;
                        break;
                    }
                    ItemKey mk = ItemKeyAdapter.fromSmelteryFluid(m);
                    if (mk == null) {
                        ok = false;
                        break;
                    }
                    inputs.add(IngredientSpec.consumed(mk, m.amount));
                    String mf = mk.getSmelteryFluidName();
                    if (mf != null && !mf.isEmpty()) {
                        mixerFluidNames.add(mf);
                    }
                }
                if (!ok || inputs.isEmpty()) continue;

                if (mixerFluidNames.size() >= 2) {
                    snap.alloyReactions.add(new AlloyReactionRule(outKey.getSmelteryFluidName(), mixerFluidNames));
                }

                RecipeStep step = new RecipeStep(
                        "tic_alloy:" + (alloyIdx++) + ":" + outKey.getSmelteryFluidName(),
                        RecipeStep.Kind.TIC_SMELTERY_ALLOY,
                        "tconstruct:smeltery",
                        0, -1, 0, false, false, 10000, 0, 10,
                        inputs,
                        Collections.emptyList(),
                        false,
                        outKey, result.amount,
                        Collections.emptyList()
                );
                snap.smelteryAlloyByFluid.computeIfAbsent(outKey.getSmelteryFluidName(), k -> new ArrayList<>(2)).add(step);
                snap.allSmelteryAlloyRecipes.add(step);
            }
        }

        // 3. 浇铸台（Casting Table）与浇铸盆（Casting Basin）配方
        indexCastingRegistry(snap, mGetTableCasting.invoke(null), true);
        indexCastingRegistry(snap, mGetBasinCasting.invoke(null), false);
    }

    private static void indexCastingRegistry(TinkersIndexSnapshot snap, Object liquidCastingObj, boolean isTable) throws Exception {
        if (liquidCastingObj == null) return;
        @SuppressWarnings("unchecked")
        List<Object> recipes = (List<Object>) mGetCastingRecipes.invoke(liquidCastingObj);
        if (recipes == null) return;

        RecipeStep.Kind kind = isTable ? RecipeStep.Kind.TIC_CASTING_TABLE : RecipeStep.Kind.TIC_CASTING_BASIN;
        String machineId = isTable ? "tconstruct:casting_table" : "tconstruct:casting_basin";
        String idPrefix = isTable ? "tic_cast_tbl:" : "tic_cast_bsn:";
        Map<String, List<RecipeStep>> byOutput = isTable ? snap.castingTableByOutput : snap.castingBasinByOutput;
        List<RecipeStep> allList = isTable ? snap.allCastingTableRecipes : snap.allCastingBasinRecipes;

        boolean iguanaLoaded = cpw.mods.fml.common.Loader.isModLoaded("IguanaTweaksTConstruct");
        int idx = 0;
        for (Object recObj : recipes) {
            if (recObj == null) continue;
            ItemStack outStack = (ItemStack) fCastOutput.get(recObj);
            FluidStack metal = (FluidStack) fCastMetal.get(recObj);
            ItemStack castStack = (ItemStack) fCastItem.get(recObj);
            boolean consumeCast = fCastConsume.getBoolean(recObj);
            // GTNH 2.9.0 的 IguanaTweaksTConstruct（B:castingBurnsMaterial=true）在运行时只要浇铸制作 IPattern
            // （黄铜/铝黄铜金属模具或粘土模具），就会强制令 consumeCast=true 并烧毁所垫的石制/木制部件模板！
            if (!consumeCast && iguanaLoaded && clsIPattern != null && clsIPattern.isInstance(outStack != null ? outStack.getItem() : null)) {
                consumeCast = true;
            }
            int coolTime = fCastCoolTime.getInt(recObj);

            if (outStack == null || outStack.getItem() == null || outStack.stackSize <= 0) continue;
            if (metal == null || metal.getFluid() == null || metal.amount <= 0) continue;

            ItemKey outKey = ItemKeyAdapter.fromStack(outStack);
            ItemKey fluidKey = ItemKeyAdapter.fromSmelteryFluid(metal);
            if (outKey == null || fluidKey == null) continue;

            List<IngredientSpec> inputs = new ArrayList<>(2);
            inputs.add(IngredientSpec.consumed(fluidKey, metal.amount));
            if (castStack != null && castStack.getItem() != null) {
                ItemKey castKey = ItemKeyAdapter.fromStack(castStack);
                if (castKey == null) continue;
                int reqCount = Math.max(1, castStack.stackSize);
                if (consumeCast
                        && castStack.getItemDamage() == Short.MAX_VALUE
                        && isToolPartItem(snap, castStack.getItem(), castKey.registryId)) {
                    // 严禁对会被烧毁消耗的工具部件模板使用 WILDCARD_META 通配符 —— 必须严格限定为廉价非金属
                    // 部件加工台模板 ID（石头/木头/燧石/仙人掌/骨头/地狱岩/纸），
                    // 确保玩家背包与仓储中的钴/玛玉灵/金属工具部件绝不会被当成垫模烧毁！
                    java.util.Set<Integer> pbMetas = new java.util.HashSet<>();
                    List<RecipeStep> pbList = snap.partBuilderByItem.get(castKey.registryId);
                    if (pbList != null) {
                        for (RecipeStep pbStep : pbList) {
                            if (pbStep.primaryOutput != null && isSafeCastTemplateMaterialId(pbStep.primaryOutput.meta)) {
                                pbMetas.add(pbStep.primaryOutput.meta);
                            }
                        }
                    }
                    List<Integer> orderedSafeIds = orderSafeCastTemplateMaterialIds(pbMetas);
                    List<ItemKey> safeAlts = new ArrayList<>(orderedSafeIds.size());
                    for (int matId : orderedSafeIds) {
                        ItemKey concreteKey = ItemKeyAdapter.fromStack(new ItemStack(castStack.getItem(), 1, matId));
                        if (concreteKey == null || concreteKey.meta == ItemKey.WILDCARD_META) {
                            concreteKey = new ItemKey(castKey.registryId, matId, castKey.displayName, castKey.oreTags);
                        }
                        if (!safeAlts.contains(concreteKey)) {
                            safeAlts.add(concreteKey);
                        }
                    }
                    inputs.add(IngredientSpec.consumedAny(safeAlts, reqCount, castKey.displayName));
                } else {
                    if (castStack.getItemDamage() == Short.MAX_VALUE && castKey.meta != ItemKey.WILDCARD_META) {
                        castKey = new ItemKey(castKey.registryId, ItemKey.WILDCARD_META, castKey.displayName, castKey.oreTags);
                    }
                    if (consumeCast) {
                        inputs.add(IngredientSpec.consumed(castKey, reqCount));
                    } else {
                        inputs.add(IngredientSpec.nonConsumedCatalyst(castKey));
                    }
                }
            }

            RecipeStep step = new RecipeStep(
                    idPrefix + (idx++) + ":" + outKey.canonicalKey(),
                    kind,
                    machineId,
                    0, -1, 0, false, false, 10000, 0, Math.max(20, coolTime),
                    inputs,
                    Collections.emptyList(),
                    false,
                    outKey, Math.max(1, outStack.stackSize),
                    Collections.emptyList()
            );
            allList.add(step);
            byOutput.computeIfAbsent(outKey.canonicalKey(), k -> new ArrayList<>(2)).add(step);
            if (isTable) {
                snap.castingTableByItem.computeIfAbsent(outKey.registryId, k -> new ArrayList<>(4)).add(step);
            }
        }

        // 优先选用可重复使用的金属模具（!consumeCast -> 非消耗催化剂），其次才选用一次性消耗的粘土模具
        Comparator<RecipeStep> castPref = Comparator
                .comparingInt((RecipeStep r) -> hasNonConsumedInput(r) ? 0 : 1)
                .thenComparingDouble(RecipeStep::consumedInputsPerOutput)
                .thenComparingInt(r -> partTemplateMaterialRank(r.primaryOutput != null ? r.primaryOutput.meta : 0));
        for (List<RecipeStep> list : byOutput.values()) {
            list.sort(castPref);
        }
        if (isTable) {
            for (List<RecipeStep> list : snap.castingTableByItem.values()) {
                list.sort(castPref);
            }
        }
    }

    private static boolean hasNonConsumedInput(RecipeStep r) {
        for (IngredientSpec sp : r.inputs) {
            if (sp.nonConsumed) return true;
        }
        return false;
    }

    private static boolean isUndesirableSmelteryMeltInput(Item item, ItemStack sample) {
        if (item == null) return true;
        if (item instanceof ItemArmor) return true;
        if (clsToolCore != null && clsToolCore.isInstance(item)) return true;
        if (clsIPattern != null && clsIPattern.isInstance(item)) return true;
        if (clsIToolPart != null && clsIToolPart.isInstance(item)) return true;

        String reg = GameData.getItemRegistry().getNameForObject(item);
        int meta = sample != null ? sample.getItemDamage() : 0;
        String unloc = "";
        String disp = "";
        StringBuilder oreTags = new StringBuilder();
        try {
            String u = sample.getUnlocalizedName();
            if (u != null) unloc = u;
        } catch (Throwable ignored) {}
        try {
            String d = sample.getDisplayName();
            if (d != null) disp = d;
        } catch (Throwable ignored) {}
        try {
            int[] ids = net.minecraftforge.oredict.OreDictionary.getOreIDs(sample);
            if (ids != null) {
                for (int id : ids) {
                    String tag = net.minecraftforge.oredict.OreDictionary.getOreName(id);
                    if (tag != null) oreTags.append(' ').append(tag);
                }
            }
        } catch (Throwable ignored) {}
        return isUndesirableSmelteryMeltDescriptor(reg, meta, unloc, disp, oreTags.toString());
    }

    /**
     * 纯可测试安全过滤器（修复 Bug #88）：严禁匠魂冶炼炉将 GT 模具（32300..32399）、GT 挤压机模具、
     * 精密机加工零件（板/杆/齿轮/螺丝/环/弹簧/箔/马达/电路）或成品工具回炉熔化成金属液——
     * 哪怕在中文语言环境下显示名称不含英文关键词也同样 100% 生效！
     */
    public static boolean isUndesirableSmelteryMeltDescriptor(String reg, int meta, String unloc, String disp, String oreTags) {
        String r = reg != null ? reg.toLowerCase(Locale.ROOT) : "";
        // GT5U 元数据硬性守卫（完全与语言无关！）：
        // 严禁熔化 GT MetaTools 工具或 GT MetaMachines/线缆/管道方块
        if (r.contains("gt.metatool") || r.contains("gt.blockmachines")) {
            return true;
        }
        // GT5U gt.metaitem.01 / 02 / 03 元数据区间说明：
        //   0..2999：小撮粉/小堆粉/普通矿粉（允许熔化）
        //   5000..7999：粉碎矿/纯净粉碎矿/离心矿/粗矿（允许熔化）
        //   8000..8999：宝石（允许熔化）
        //   9000..9999：粒（允许熔化）
        //   11000..11999：锭（允许熔化）
        //   12000..12999：热锭（严禁回炉重熔！）
        //   17000..32766：板、杆、螺栓、螺丝、环、齿轮、箔、转子、弹簧、模具（32300..32399）、
        //                 挤压机模具（32350..32399）、马达、电路、电池、透镜等 -> 严禁回炉熔化！
        if (r.equals("gregtech:gt.metaitem.01") || r.equals("gregtech:gt.metaitem.02") || r.equals("gregtech:gt.metaitem.03")) {
            if (meta >= 17000 || (meta >= 12000 && meta < 17000)) {
                return true;
            }
        }

        String combined = com.gtnhrts.recipe.InGameRecipeSource.sanitizeForRecycleCheck(
                com.gtnhrts.recipe.InGameRecipeSource.stripModNamespace(r)
                        + " " + (unloc != null ? unloc : "")
                        + " " + (disp != null ? disp : "")
                        + " " + (oreTags != null ? oreTags : ""));

        // 在进入原材料白名单判定前，先硬性拦截包含中英文深加工件/模具/工具关键词的物品
        boolean isMoldOrFabricated = combined.contains("cast") || combined.contains("pattern")
                || combined.contains("mold") || combined.contains("shape")
                || combined.contains("模具") || combined.contains("铸模") || combined.contains("铸件") || combined.contains("形状")
                || combined.contains("sword") || combined.contains("pickaxe") || combined.contains("shovel")
                || combined.contains("hatchet") || combined.contains("hammer") || combined.contains("scythe")
                || combined.contains("helmet") || combined.contains("chestplate") || combined.contains("leggings")
                || combined.contains("boots") || combined.contains("armor") || combined.contains("盔甲") || combined.contains("工具")
                || combined.contains("gear") || combined.contains("齿轮")
                || combined.contains("bolt") || combined.contains("螺栓")
                || combined.contains("screw") || combined.contains("螺丝")
                || combined.contains(" ring") || combined.contains("wire") || combined.contains("导线")
                || combined.contains("cable") || combined.contains("线缆")
                || combined.contains("pipe") || combined.contains("管道")
                || combined.contains("hull") || combined.contains("casing") || combined.contains("外壳") || combined.contains("机械方块")
                || combined.contains("frame") || combined.contains("框架")
                || combined.contains("rotor") || combined.contains("转子") || combined.contains("turbine")
                || combined.contains("spring") || combined.contains("弹簧")
                || combined.contains("foil") || combined.contains("箔")
                || combined.contains("circuit") || combined.contains("电路")
                || combined.contains("motor") || combined.contains("马达")
                || combined.contains("machine") || combined.contains("机器")
                || combined.contains("bucket") || combined.contains("桶")
                || combined.contains("cell") || combined.contains("单元")
                || combined.contains("dense") || combined.contains("plate")
                || combined.contains("minecart") || combined.contains("cauldron") || combined.contains("anvil")
                || combined.contains("hopper") || combined.contains("rail") || combined.contains("door")
                || combined.contains("bars") || combined.contains("栏杆");
        if (isMoldOrFabricated) {
            return true;
        }

        // 放行干净的初级可熔融原料（锭、粉、宝石、珍珠、粒、块、矿石、沙子、玻璃、圆石、黑曜石、粘土、砖、史莱姆、胶水）
        boolean obviouslyRaw = combined.contains("ingot") || combined.contains("锭")
                || combined.contains("dust") || combined.contains("粉")
                || combined.contains("nugget") || combined.contains("粒")
                || combined.contains("ender_pearl") || combined.contains("ender pearl") || combined.contains("末影珍珠")
                || combined.contains("emerald") || combined.contains("sand") || combined.contains("glass") || combined.contains("玻璃")
                || combined.contains("cobblestone") || combined.contains("obsidian") || combined.contains("grout")
                || combined.contains("seared") || combined.contains("ore") || combined.contains("矿")
                || combined.contains("slime") || combined.contains("史莱姆") || combined.contains("glue") || combined.contains("胶");
        if (obviouslyRaw) {
            return false;
        }
        return false;
    }

    private static int smelteryMeltInputRank(ItemStack sample, ItemKey key) {
        StringBuilder sb = new StringBuilder();
        sb.append(key.registryId).append(' ').append(key.displayName);
        for (String tag : key.oreTags) {
            sb.append(' ').append(tag);
        }
        String s = sb.toString().toLowerCase(Locale.ROOT);
        if (s.contains("ingot") || s.contains("ender_pearl") || s.contains("ender pearl") || s.contains("emerald")) return 0;
        if ((s.contains("dust") && !s.contains("small") && !s.contains("tiny")) || s.contains("gem")) return 1;
        if (s.contains("block") || s.contains("sand") || s.contains("cobblestone") || s.contains("obsidian") || s.contains("glass")) return 2;
        if (s.contains("ore") || s.contains("nugget")) return 3;
        return 4;
    }

    /** 返回可产出 {@code target} 的模具加工台、部件加工台、冶炼炉熔融/合金、浇铸台/浇铸盆以及工具站/工具组装台配方列表。 */
    public static List<RecipeStep> findRecipesProducing(ItemKey target) {
        if (target == null || target.isFluid() || !isAvailable()) return Collections.emptyList();
        TinkersIndexSnapshot snap = requireSnapshot();
        if (snap == null) return Collections.emptyList();

        List<RecipeStep> out = new ArrayList<>();
        if (target.isSmelteryFluid()) {
            String fname = target.getSmelteryFluidName();
            List<RecipeStep> melts = snap.smelteryMeltByFluid.get(fname);
            if (melts != null) out.addAll(melts);
            List<RecipeStep> alloys = snap.smelteryAlloyByFluid.get(fname);
            if (alloys != null) out.addAll(alloys);
            return out;
        }

        String ck = target.canonicalKey();
        boolean wildcard = target.meta == ItemKey.WILDCARD_META;

        List<RecipeStep> st = snap.stencilByOutput.get(ck);
        if (st != null) out.addAll(st);

        if (wildcard) {
            List<RecipeStep> pbi = snap.partBuilderByItem.get(target.registryId);
            if (pbi != null) out.addAll(pbi);
            List<RecipeStep> cti = snap.castingTableByItem.get(target.registryId);
            if (cti != null) out.addAll(cti);
        } else {
            List<RecipeStep> pb = snap.partBuilderByOutput.get(ck);
            if (pb != null) out.addAll(pb);
            List<RecipeStep> ct = snap.castingTableByOutput.get(ck);
            if (ct != null) out.addAll(ct);
            List<RecipeStep> cb = snap.castingBasinByOutput.get(ck);
            if (cb != null) out.addAll(cb);
        }

        // 检查 target 是否为匠魂 ToolCore 成品工具（无论是带 #tic=h,r,a,e 材料编码还是裸 ToolCore）
        RecipeStep toolStep = buildToolAssemblyRecipeForKey(snap, target);
        if (toolStep != null) {
            out.add(toolStep);
        }
        return out;
    }

    public static List<RecipeStep> getAllStencilRecipes() {
        TinkersIndexSnapshot snap = requireSnapshot();
        return snap != null ? snap.unmodStencil : Collections.emptyList();
    }

    public static List<RecipeStep> getAllPartBuilderRecipes() {
        TinkersIndexSnapshot snap = requireSnapshot();
        return snap != null ? snap.unmodPartBuilder : Collections.emptyList();
    }

    public static List<RecipeStep> getAllSmelteryMeltRecipes() {
        TinkersIndexSnapshot snap = requireSnapshot();
        return snap != null ? snap.unmodSmelteryMelt : Collections.emptyList();
    }

    public static List<RecipeStep> getAllSmelteryAlloyRecipes() {
        TinkersIndexSnapshot snap = requireSnapshot();
        return snap != null ? snap.unmodSmelteryAlloy : Collections.emptyList();
    }

    public static List<RecipeStep> getAllCastingTableRecipes() {
        TinkersIndexSnapshot snap = requireSnapshot();
        return snap != null ? snap.unmodCastingTable : Collections.emptyList();
    }

    public static List<RecipeStep> getAllCastingBasinRecipes() {
        TinkersIndexSnapshot snap = requireSnapshot();
        return snap != null ? snap.unmodCastingBasin : Collections.emptyList();
    }

    public static List<ToolSpec> getAvailableTools() {
        TinkersIndexSnapshot snap = requireSnapshot();
        return snap != null ? snap.unmodTools : Collections.emptyList();
    }

    /** 非阻塞式 UI 访问器：若缓存已预热则直接返回工具列表，否则触发后台预热并先返回空列表。 */
    public static List<ToolSpec> getAvailableToolsNonBlocking() {
        TinkersIndexSnapshot snap = currentValidSnapshot();
        if (snap != null) return snap.unmodTools;
        triggerAsyncWarmup();
        return Collections.emptyList();
    }

    public static List<MaterialSpec> getAvailableMaterials() {
        TinkersIndexSnapshot snap = requireSnapshot();
        return snap != null ? snap.unmodMaterials : Collections.emptyList();
    }

    /** 非阻塞式 UI 访问器：若缓存已预热则直接返回材料列表，否则触发后台预热并先返回空列表。 */
    public static List<MaterialSpec> getAvailableMaterialsNonBlocking() {
        TinkersIndexSnapshot snap = currentValidSnapshot();
        if (snap != null) return snap.unmodMaterials;
        triggerAsyncWarmup();
        return Collections.emptyList();
    }

    public static MaterialSpec getMaterialSpec(int id) {
        TinkersIndexSnapshot snap = requireSnapshot();
        return snap != null ? snap.materialsById.get(id) : null;
    }

    public static MaterialSpec getMaterialSpecNonBlocking(int id) {
        TinkersIndexSnapshot snap = currentValidSnapshot();
        if (snap != null) return snap.materialsById.get(id);
        triggerAsyncWarmup();
        return null;
    }

    /** 返回部件槽位索引 {@code 0..3} 对应的匠魂部件 {@link Item}（该槽位未使用时返回 null）。 */
    public static Item getSlotPartItem(ToolSpec tool, int slotIdx) {
        if (tool == null) return null;
        switch (slotIdx) {
            case 0: return tool.headItem;
            case 1: return tool.handleItem;
            case 2: return tool.accessoryItem;
            case 3: return tool.extraItem;
            default: return null;
        }
    }

    /** 返回工具 {@code tool} 第 {@code 0..3} 号部件槽位的可读本地化名称标签（按工具与槽位缓存）。 */
    public static String getSlotLabel(ToolSpec tool, int slotIdx) {
        Item partItem = getSlotPartItem(tool, slotIdx);
        String fallback = slotIdx == 0
                ? RtsI18n.zhEn("主刃/头部", "Head / Blade")
                : (slotIdx == 1
                        ? RtsI18n.zhEn("手柄/主体", "Handle / Rod")
                        : (slotIdx == 2
                                ? RtsI18n.zhEn("配件/绑定结", "Accessory / Binding")
                                : RtsI18n.zhEn("额外组件", "Extra Part")));
        if (partItem == null) return fallback;
        TinkersIndexSnapshot snap = currentValidSnapshot();
        String cacheKey = (tool != null ? tool.registryId : "") + "#" + slotIdx;
        if (snap != null) {
            String cached = snap.slotLabelCache.get(cacheKey);
            if (cached != null) return cached;
        }
        String resolved = fallback;
        try {
            String unloc = partItem.getUnlocalizedName();
            if (unloc != null) {
                String tr = net.minecraft.util.StatCollector.translateToLocal(unloc + ".name");
                if (tr != null && !tr.isEmpty() && !tr.equals(unloc + ".name")) {
                    tr = tr.replace("%%material", "").trim();
                    if (!tr.isEmpty()) resolved = tr;
                }
            }
            if (resolved == fallback) {
                ItemStack sample = new ItemStack(partItem, 1, 0);
                String disp = sample.getDisplayName();
                if (disp != null && !disp.trim().isEmpty()) {
                    resolved = disp.trim();
                }
            }
        } catch (Throwable ignored) {}
        if (snap != null) {
            snap.slotLabelCache.put(cacheKey, resolved);
        }
        return resolved;
    }

    /** 返回简短部件类型键名（如 {@code pickaxe}、{@code rod}、{@code bowstring}、{@code fletching}）。 */
    public static String getSlotPartKey(ToolSpec tool, int slotIdx) {
        Item partItem = getSlotPartItem(tool, slotIdx);
        if (partItem == null) return "unused";
        String reg = GameData.getItemRegistry().getNameForObject(partItem);
        if (reg == null) return partItem.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        int colon = reg.indexOf(':');
        return (colon >= 0 ? reg.substring(colon + 1) : reg).toLowerCase(Locale.ROOT);
    }

    /** 将任意匠魂工具归类为本地化的「采矿 / 近战 / 远程 / 部件与杂项」类别。 */
    public static String getToolCategory(ToolSpec tool) {
        if (tool == null) return RtsI18n.zhEn("挖掘采集", "Mining & Harvesting");
        String s = (tool.registryId + " " + tool.displayName).toLowerCase(Locale.ROOT);
        if (s.contains("shield") || s.contains("盾") || s.contains("chisel") || s.contains("凿")) {
            return RtsI18n.zhEn("部件与通用", "Parts & Misc");
        }
        if (s.contains("bow") || s.contains("arrow") || s.contains("bolt") || s.contains("shuriken")
                || s.contains("javelin") || s.contains("throwing") || s.contains("弓") || s.contains("弩")
                || s.contains("箭") || s.contains("手里剑") || s.contains("标枪") || s.contains("飞刀")) {
            return RtsI18n.zhEn("远程弹药", "Ranged & Ammo");
        }
        if (s.contains("sword") || s.contains("rapier") || s.contains("cutlass") || s.contains("cleaver")
                || s.contains("dagger") || s.contains("frypan") || s.contains("battlesign") || s.contains("battleaxe")
                || s.contains("剑") || s.contains("劈刀") || s.contains("战斧") || s.contains("匕首")
                || s.contains("煎锅") || s.contains("牌")) {
            return RtsI18n.zhEn("近战武器", "Melee Weapons");
        }
        return RtsI18n.zhEn("挖掘采集", "Mining & Harvesting");
    }

    public static SpecialPartKind classifySpecialPartName(String regId, String classSimpleName) {
        String name = ((regId != null ? regId : "") + " " + (classSimpleName != null ? classSimpleName : ""))
                .toLowerCase(Locale.ROOT);
        if (name.contains("bowstring")) return SpecialPartKind.BOWSTRING;
        if (name.contains("fletch")) return SpecialPartKind.FLETCHING;
        if (name.contains("arrowshaft") || name.contains("arrow_shaft")) return SpecialPartKind.ARROW_SHAFT;
        return SpecialPartKind.NONE;
    }

    public static String customMaterialClassToken(SpecialPartKind kind) {
        if (kind == SpecialPartKind.BOWSTRING) return "BowstringMaterial";
        if (kind == SpecialPartKind.FLETCHING) return "FletchingMaterial";
        if (kind == SpecialPartKind.ARROW_SHAFT) return "ArrowShaftMaterial";
        return "";
    }

    public static List<MaterialSpec> getFallbackSpecialPartMaterials(SpecialPartKind kind) {
        List<MaterialSpec> out = new ArrayList<>();
        if (kind == SpecialPartKind.BOWSTRING) {
            out.add(new MaterialSpec(0, "String", RtsI18n.zhEn("线 (普通弓弦)", "String (Bowstring)"), 0, 100, 100, 0, 1.0f, 0xE2E8F0));
            out.add(new MaterialSpec(1, "Enchanted Fabric", RtsI18n.zhEn("附魔布弓弦", "Enchanted Fabric Bowstring"), 0, 130, 100, 0, 1.1f, 0xA855F7));
            out.add(new MaterialSpec(2, "Flamestring", RtsI18n.zhEn("火焰弓弦", "Flamestring Bowstring"), 0, 160, 120, 1, 1.2f, 0xF97316));
        } else if (kind == SpecialPartKind.FLETCHING) {
            out.add(new MaterialSpec(0, "Feather", RtsI18n.zhEn("羽毛箭羽", "Feather Fletching"), 0, 100, 100, 0, 1.0f, 0xF8FAFC));
            out.add(new MaterialSpec(1, "Leaf", RtsI18n.zhEn("树叶箭羽", "Leaf Fletching"), 0, 85, 90, 0, 0.9f, 0x22C55E));
            out.add(new MaterialSpec(2, "Slime", RtsI18n.zhEn("绿史莱姆箭羽", "Green Slime Fletching"), 0, 135, 100, 0, 1.2f, 0x84CC16));
            out.add(new MaterialSpec(3, "BlueSlime", RtsI18n.zhEn("蓝史莱姆箭羽", "Blue Slime Fletching"), 0, 145, 100, 0, 1.25f, 0x38BDF8));
            out.add(new MaterialSpec(4, "SlimeLeaf", RtsI18n.zhEn("史莱姆树叶箭羽", "Slimeleaf Fletching"), 0, 160, 110, 0, 1.3f, 0x14B8A6));
        } else if (kind == SpecialPartKind.ARROW_SHAFT) {
            out.add(new MaterialSpec(0, "Wood", RtsI18n.zhEn("木箭杆", "Wood Arrow Shaft"), 0, 100, 100, 0, 1.0f, 0xA16207));
            out.add(new MaterialSpec(1, "Bone", RtsI18n.zhEn("骨质箭杆", "Bone Arrow Shaft"), 0, 110, 100, 0, 0.95f, 0xF1F5F9));
            out.add(new MaterialSpec(2, "Reed", RtsI18n.zhEn("甘蔗箭杆", "Reed Arrow Shaft"), 0, 80, 100, 0, 1.5f, 0x84CC16));
            out.add(new MaterialSpec(3, "Blaze", RtsI18n.zhEn("烈焰箭杆", "Blaze Rod Arrow Shaft"), 0, 120, 100, 0, 0.8f, 0xF59E0B));
        }
        return out;
    }

    public static boolean isBowstringPart(Item partItem) {
        if (partItem == null) return false;
        String reg = GameData.getItemRegistry().getNameForObject(partItem);
        return classifySpecialPartName(reg, partItem.getClass().getSimpleName()) == SpecialPartKind.BOWSTRING;
    }

    public static boolean isFletchingPart(Item partItem) {
        if (partItem == null) return false;
        String reg = GameData.getItemRegistry().getNameForObject(partItem);
        return classifySpecialPartName(reg, partItem.getClass().getSimpleName()) == SpecialPartKind.FLETCHING;
    }

    public static boolean isArrowShaftPart(Item partItem) {
        if (partItem == null) return false;
        String reg = GameData.getItemRegistry().getNameForObject(partItem);
        return classifySpecialPartName(reg, partItem.getClass().getSimpleName()) == SpecialPartKind.ARROW_SHAFT;
    }

    /**
     * 仅返回在实时 GTNH 2.9.0 环境下对 {@code tool} 的第 {@code slotIdx} 槽位真正合法可用的材料列表：
     * <ul>
     *   <li>弓弦槽位 -&gt; 已注册的 {@code BowstringMaterial} 自定义弓弦材料；</li>
     *   <li>箭羽槽位 -&gt; 已注册的 {@code FletchingMaterial} 自定义箭羽材料；</li>
     *   <li>箭杆槽位 -&gt; 已注册的 {@code ArrowShaftMaterial} 自定义箭杆材料；</li>
     *   <li>标准工具部件槽位 -&gt; 与实时部件加工台（严格遵循 IguanaTinkerTweaks {@code restrictions.cfg}）
     *       及冶炼炉浇铸台针对该 {@code partItem} 的可制作材料取精确并集交验！</li>
     * </ul>
     */
    public static List<MaterialSpec> getCompatibleMaterialsForSlot(ToolSpec tool, int slotIdx) {
        TinkersIndexSnapshot snap = requireSnapshot();
        return getCompatibleMaterialsForSlotInternal(snap, tool, slotIdx);
    }

    /** 带按部件维度缓存的非阻塞式 UI 访问器（避免每帧重复执行 IguanaTweaks / 弓弦反射查询）。 */
    public static List<MaterialSpec> getCompatibleMaterialsForSlotNonBlocking(ToolSpec tool, int slotIdx) {
        TinkersIndexSnapshot snap = currentValidSnapshot();
        if (snap == null) {
            triggerAsyncWarmup();
            return Collections.emptyList();
        }
        return getCompatibleMaterialsForSlotInternal(snap, tool, slotIdx);
    }

    private static List<MaterialSpec> getCompatibleMaterialsForSlotInternal(TinkersIndexSnapshot snap, ToolSpec tool, int slotIdx) {
        if (snap == null) return Collections.emptyList();
        Item partItem = getSlotPartItem(tool, slotIdx);
        if (partItem == null) return Collections.emptyList();

        String regId = GameData.getItemRegistry().getNameForObject(partItem);
        String cacheKey = regId != null ? regId : partItem.getClass().getName();
        List<MaterialSpec> cached = snap.compatibleSlotCache.get(cacheKey);
        if (cached != null) return cached;

        List<MaterialSpec> resolved;
        if (isBowstringPart(partItem)) {
            resolved = Collections.unmodifiableList(loadSpecialPartMaterials(partItem, SpecialPartKind.BOWSTRING));
        } else if (isFletchingPart(partItem)) {
            resolved = Collections.unmodifiableList(loadSpecialPartMaterials(partItem, SpecialPartKind.FLETCHING));
        } else if (isArrowShaftPart(partItem)) {
            resolved = Collections.unmodifiableList(loadSpecialPartMaterials(partItem, SpecialPartKind.ARROW_SHAFT));
        } else {
            java.util.Set<Integer> validIds = new java.util.HashSet<>();
            if (regId != null) {
                List<RecipeStep> pb = snap.partBuilderByItem.get(regId);
                if (pb != null) {
                    for (RecipeStep r : pb) {
                        if (r.primaryOutput != null && r.primaryOutput.meta >= 0) validIds.add(r.primaryOutput.meta);
                    }
                }
                List<RecipeStep> ct = snap.castingTableByItem.get(regId);
                if (ct != null) {
                    for (RecipeStep r : ct) {
                        if (r.primaryOutput != null && r.primaryOutput.meta >= 0) validIds.add(r.primaryOutput.meta);
                    }
                }
            }
            if (validIds.isEmpty()) {
                resolved = snap.unmodMaterials;
            } else {
                List<MaterialSpec> filtered = new ArrayList<>(validIds.size());
                for (MaterialSpec ms : snap.unmodMaterials) {
                    if (validIds.contains(ms.id)) {
                        filtered.add(ms);
                    }
                }
                resolved = filtered.isEmpty() ? snap.unmodMaterials : Collections.unmodifiableList(filtered);
            }
        }
        snap.compatibleSlotCache.put(cacheKey, resolved);
        return resolved;
    }

    private static List<MaterialSpec> loadSpecialPartMaterials(Item partItem, SpecialPartKind kind) {
        List<MaterialSpec> out = new ArrayList<>();
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        try {
            @SuppressWarnings("unchecked")
            List<Object> customs = (List<Object>) clsTConstructRegistry.getField("customMaterials").get(null);
            if (customs != null) {
                String wantCls = customMaterialClassToken(kind);
                if (!wantCls.isEmpty()) {
                    for (Object cm : customs) {
                        if (cm == null) continue;
                        boolean match = false;
                        for (Class<?> c = cm.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                            if (c.getSimpleName().contains(wantCls)) { match = true; break; }
                        }
                        if (!match) continue;
                        Integer matIdObj = readIntFieldHierarchy(cm, "materialID");
                        if (matIdObj == null) continue;
                        int val = matIdObj.intValue();
                        if (!seen.add(val)) continue;
                        out.add(buildSpecialPartMaterialSpec(partItem, kind, val, cm));
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 同时调用 Item#getSubItems 枚举子物品，确保 GTNH / TiC / ExtraTiC 的全部弓弦、箭羽与箭杆材料无遗漏显示！
        if (partItem != null) {
            try {
                List<ItemStack> subs = new ArrayList<>();
                partItem.getSubItems(partItem, partItem.getCreativeTab(), subs);
                for (ItemStack st : subs) {
                    if (st == null || st.getItem() == null) continue;
                    int val = st.getItemDamage();
                    if (!seen.add(val)) continue;
                    out.add(buildSpecialPartMaterialSpec(partItem, kind, val, null));
                }
            } catch (Throwable ignored) {}
        }

        if (out.isEmpty()) {
            out.addAll(getFallbackSpecialPartMaterials(kind));
        }
        out.sort(java.util.Comparator.comparingInt(m -> m.id));
        return out;
    }

    private static Integer readIntFieldHierarchy(Object obj, String fieldName) {
        if (obj == null) return null;
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.getInt(obj);
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static <T> T readFieldHierarchy(Object obj, String fieldName, Class<T> type) {
        if (obj == null || type == null) return null;
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                Object v = f.get(obj);
                if (type.isInstance(v)) return type.cast(v);
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static MaterialSpec buildSpecialPartMaterialSpec(Item partItem, SpecialPartKind kind, int val, Object customMat) {
        String disp = "";
        if (partItem != null) {
            try {
                ItemStack sample = new ItemStack(partItem, 1, val);
                disp = sample.getDisplayName();
            } catch (Throwable ignored) {}
        }
        if ((disp == null || disp.trim().isEmpty() || disp.endsWith(".name")) && customMat != null) {
            ItemStack inSt = readFieldHierarchy(customMat, "input", ItemStack.class);
            if (inSt != null) {
                try {
                    String inDisp = inSt.getDisplayName();
                    if (inDisp != null && !inDisp.trim().isEmpty()) {
                        disp = inDisp.trim();
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (disp == null || disp.trim().isEmpty()) {
            String prefix = kind == SpecialPartKind.BOWSTRING
                    ? RtsI18n.zhEn("弓弦 #", "Bowstring #")
                    : (kind == SpecialPartKind.FLETCHING
                            ? RtsI18n.zhEn("箭羽 #", "Fletching #")
                            : RtsI18n.zhEn("箭杆 #", "Arrow Shaft #"));
            disp = prefix + val;
        }
        int col;
        if (kind == SpecialPartKind.BOWSTRING) {
            col = val == 2 ? 0xF97316 : (val == 1 ? 0xA855F7 : (val == 0 ? 0xE2E8F0 : 0x38BDF8));
        } else if (kind == SpecialPartKind.FLETCHING) {
            col = val == 4 ? 0x14B8A6 : (val == 3 ? 0x38BDF8 : (val == 2 ? 0x84CC16 : (val == 1 ? 0x22C55E : 0xF8FAFC)));
        } else {
            col = val == 3 ? 0xF59E0B : (val == 2 ? 0x84CC16 : (val == 1 ? 0xF1F5F9 : (val == 0 ? 0xA16207 : 0x94A3B8)));
        }
        return new MaterialSpec(val, disp, disp, 0, 100, 100, 0, 1.0f, col);
    }

    /** 为 {@code tool} 的第 {@code slotIdx} 槽位挑选一个保证合法的默认材料 ID。 */
    public static int getDefaultMaterialIdForSlot(ToolSpec tool, int slotIdx) {
        List<MaterialSpec> compat = getCompatibleMaterialsForSlot(tool, slotIdx);
        if (compat.isEmpty()) return 0;
        // 在兼容前提下优先选择实用且玩家熟悉的默认材料（燧石=3, 木头=0, 纸=9, 钴=10, 钢=16, 玛玉灵=12）
        int[] prefs = slotIdx == 0 ? new int[] { 10, 16, 12, 3, 2 }
                : (slotIdx == 1 ? new int[] { 9, 0, 5, 16, 10 } : new int[] { 9, 16, 0, 3, 10 });
        for (int p : prefs) {
            for (MaterialSpec m : compat) {
                if (m.id == p) return m.id;
            }
        }
        return compat.get(0).id;
    }

    /** 为指定的自定义匠魂工具部件材料配置构建具体的 {@link ItemKey}。 */
    public static ItemKey createCustomToolKey(ToolSpec tool, int headMat, int handleMat, int accMat, int extraMat) {
        if (tool == null || !isAvailable()) return null;
        ItemStack built = buildToolStack(tool, headMat, handleMat, accMat, extraMat);
        if (built != null) {
            return ItemKeyAdapter.fromStack(built);
        }
        StringBuilder sig = new StringBuilder(tool.registryId)
                .append("#tic=").append(headMat).append(',').append(handleMat);
        if (tool.accessoryItem != null) sig.append(',').append(accMat);
        if (tool.extraItem != null) sig.append(',').append(extraMat);
        MaterialSpec hm = getMaterialSpec(headMat);
        String disp = (hm != null ? hm.displayName + " " : "") + tool.displayName;
        return ItemKey.of(sig.toString(), 0, disp);
    }

    /** 重建带有完整 {@code InfiTool} NBT 标签的真实匠魂工具 {@link ItemStack}，供 GUI 图标渲染与 NEI 查询使用。 */
    public static ItemStack buildToolStackFromKey(ItemKey key) {
        if (key == null || key.registryId == null || !isAvailable()) return null;
        int hashIdx = key.registryId.indexOf("#tic=");
        if (hashIdx <= 0) return null;
        TinkersIndexSnapshot snap = requireSnapshot();
        if (snap == null) return null;
        String baseReg = key.registryId.substring(0, hashIdx);
        ToolSpec tool = snap.toolsByRegistryId.get(baseReg);
        if (tool == null) return null;
        int[] mats = parseTicMats(key.registryId.substring(hashIdx + 5));
        if (mats == null || mats.length < 2) return null;
        int headMat = mats[0];
        int handleMat = mats[1];
        int accMat = mats.length >= 3 ? mats[2] : handleMat;
        int extraMat = mats.length >= 4 ? mats[3] : headMat;
        return buildToolStack(tool, headMat, handleMat, accMat, extraMat);
    }

    /** 带缓存的 UI 工具预览辅助方法，避免以 60Hz 每帧反射调用 {@code ToolBuilder.buildTool}。 */
    public static ItemStack buildToolStackCached(ToolSpec tool, int headMat, int handleMat, int accMat, int extraMat) {
        if (tool == null || !isAvailable()) return null;
        TinkersIndexSnapshot snap = indexSnapshot;
        if (snap == null) return buildToolStack(tool, headMat, handleMat, accMat, extraMat);
        String key = tool.registryId + "|" + headMat + "," + handleMat + "," + accMat + "," + extraMat;
        ItemStack cached = snap.toolPreviewCache.get(key);
        if (cached != null) return cached.copy();
        ItemStack built = buildToolStack(tool, headMat, handleMat, accMat, extraMat);
        if (built != null) {
            if (snap.toolPreviewCache.size() >= 256) {
                snap.toolPreviewCache.clear();
            }
            snap.toolPreviewCache.put(key, built.copy());
        }
        return built;
    }

    public static ItemStack buildToolStack(ToolSpec tool, int headMat, int handleMat, int accMat, int extraMat) {
        if (tool == null || !isAvailable()) return null;
        try {
            Object builder = clsToolBuilder.getField("instance").get(null);
            if (builder == null) return null;
            ItemStack head = new ItemStack(tool.headItem, 1, headMat);
            ItemStack handle = new ItemStack(tool.handleItem, 1, handleMat);
            ItemStack acc = tool.accessoryItem != null ? new ItemStack(tool.accessoryItem, 1, accMat) : null;
            ItemStack extra = tool.extraItem != null ? new ItemStack(tool.extraItem, 1, extraMat) : null;
            return (ItemStack) mBuildTool4.invoke(builder, head, handle, acc, extra, "");
        } catch (Throwable t) {
            return null;
        }
    }

    private static RecipeStep buildToolAssemblyRecipeForKey(TinkersIndexSnapshot snap, ItemKey target) {
        if (snap == null) return null;
        String reg = target.registryId;
        int hashIdx = reg.indexOf("#tic=");
        String baseReg = hashIdx > 0 ? reg.substring(0, hashIdx) : reg;
        ToolSpec tool = snap.toolsByRegistryId.get(baseReg);
        if (tool == null) return null;

        int headMat = 3;   // 若为不带 #tic=... 编码的裸工具，头部默认使用燧石
        int handleMat = 0; // 默认使用木头
        int accMat = 0;
        int extraMat = 3;
        if (hashIdx > 0) {
            int[] mats = parseTicMats(reg.substring(hashIdx + 5));
            if (mats == null || mats.length < 2) return null;
            headMat = mats[0];
            handleMat = mats[1];
            accMat = mats.length >= 3 ? mats[2] : handleMat;
            extraMat = mats.length >= 4 ? mats[3] : headMat;
        }

        List<IngredientSpec> partInputs = new ArrayList<>(4);
        ItemKey headKey = ItemKeyAdapter.fromStack(new ItemStack(tool.headItem, 1, headMat));
        ItemKey handleKey = ItemKeyAdapter.fromStack(new ItemStack(tool.handleItem, 1, handleMat));
        if (headKey == null || handleKey == null) return null;
        partInputs.add(IngredientSpec.consumed(headKey, 1));
        partInputs.add(IngredientSpec.consumed(handleKey, 1));

        if (tool.accessoryItem != null) {
            ItemKey accKey = ItemKeyAdapter.fromStack(new ItemStack(tool.accessoryItem, 1, accMat));
            if (accKey == null) return null;
            partInputs.add(IngredientSpec.consumed(accKey, 1));
        }
        if (tool.extraItem != null) {
            ItemKey extraKey = ItemKeyAdapter.fromStack(new ItemStack(tool.extraItem, 1, extraMat));
            if (extraKey == null) return null;
            partInputs.add(IngredientSpec.consumed(extraKey, 1));
        }

        String machineId = tool.requiresToolForge() ? "tconstruct:tool_forge" : "tconstruct:tool_station";
        return new RecipeStep(
                "tic_tool:" + target.canonicalKey(),
                RecipeStep.Kind.TIC_TOOL_ASSEMBLY,
                machineId,
                0, -1, 0, false, false, 10000, 0, 5,
                partInputs,
                Collections.emptyList(),
                false,
                target, 1,
                Collections.emptyList()
        );
    }

    /** 发送匠魂原生 {@code PatternTablePacket} 数据包，在已打开的模具加工台 GUI 中选中指定木制模具样式。 */
    public static boolean sendStencilSelectionPacket(int x, int y, int z, ItemStack desiredPattern) {
        if (!isAvailable() || desiredPattern == null) return false;
        try {
            Object pipeline = clsTConstruct.getField("packetPipeline").get(null);
            Object pkt = ctorPatternTablePacket.newInstance(x, y, z, desiredPattern.copy());
            mSendToServer.invoke(pipeline, pkt);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[TinkersBridge] Failed to send PatternTablePacket: {}", t.toString());
            return false;
        }
    }

    /**
     * 发送匠魂原生 {@code SmelteryPacket} 数据包，在已打开的冶炼炉 GUI 中将指定 {@code fluidId}
     * 切换至第 0 层（最底层当前可浇铸流体）。
     */
    public static boolean sendSmelterySelectFluidPacket(int dimId, int x, int y, int z, int fluidId) {
        if (!isSmelteryAvailable() || ctorSmelteryPacket == null) return false;
        try {
            Object pipeline = clsTConstruct.getField("packetPipeline").get(null);
            Object pkt = ctorSmelteryPacket.newInstance(dimId, x, y, z, false, fluidId);
            mSendToServer.invoke(pipeline, pkt);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[TinkersBridge] Failed to send SmelteryPacket: {}", t.toString());
            return false;
        }
    }

    public static boolean isValidSmeltery(TileEntity te) {
        if (te == null || !isSmelteryAvailable() || !clsSmelteryLogic.isInstance(te)) return false;
        try {
            return fValidStructure.getBoolean(te);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static BlockPos3 getDrainMasterPos(TileEntity drainTe) {
        if (drainTe == null || !isSmelteryAvailable() || !clsMultiServantLogic.isInstance(drainTe)) return null;
        try {
            Object coord = mGetMasterPosition.invoke(drainTe);
            if (coord == null) return null;
            return new BlockPos3(fCoordX.getInt(coord), fCoordY.getInt(coord), fCoordZ.getInt(coord));
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static List<FluidStack> getSmelteryFluids(TileEntity smelteryTe) {
        if (smelteryTe == null || !isSmelteryAvailable() || !clsSmelteryLogic.isInstance(smelteryTe)) {
            return Collections.emptyList();
        }
        try {
            List<FluidStack> list = (List<FluidStack>) fMoltenMetal.get(smelteryTe);
            return list == null ? Collections.emptyList() : new ArrayList<>(list);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    public static int getSmelteryFluidAmount(TileEntity smelteryTe, String fluidName) {
        if (fluidName == null) return 0;
        int sum = 0;
        for (FluidStack fs : getSmelteryFluids(smelteryTe)) {
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fluidName.equalsIgnoreCase(fs.getFluid().getName())) {
                sum += fs.amount;
            }
        }
        return sum;
    }

    public static int getSmelteryTotalLiquid(TileEntity smelteryTe) {
        if (smelteryTe == null || !isSmelteryAvailable() || !clsSmelteryLogic.isInstance(smelteryTe)) return 0;
        try {
            return fCurrentLiquid.getInt(smelteryTe);
        } catch (Throwable ignored) {
            int sum = 0;
            for (FluidStack fs : getSmelteryFluids(smelteryTe)) {
                if (fs != null && fs.amount > 0) sum += fs.amount;
            }
            return sum;
        }
    }

    public static int getSmelteryFuelAmount(TileEntity smelteryTe) {
        if (smelteryTe == null || !isSmelteryAvailable() || !clsSmelteryLogic.isInstance(smelteryTe)) return 0;
        try {
            return Math.max(fFuelAmount.getInt(smelteryTe), fUseTime.getInt(smelteryTe));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static String getSmelteryBottomFluidName(TileEntity smelteryTe) {
        List<FluidStack> list = getSmelteryFluids(smelteryTe);
        if (list.isEmpty()) return null;
        FluidStack bottom = list.get(0);
        return (bottom != null && bottom.getFluid() != null && bottom.amount > 0)
                ? bottom.getFluid().getName() : null;
    }

    public static int getSmelteryBlockCapacity(TileEntity smelteryTe) {
        if (smelteryTe == null || !isSmelteryAvailable() || !clsSmelteryLogic.isInstance(smelteryTe)) return 9;
        try {
            return Math.max(1, (Integer) mGetBlockCapacity.invoke(smelteryTe));
        } catch (Throwable ignored) {
            return 9;
        }
    }

    /**
     * 若已同步至客户端的 {@code SmelteryLogic} 中当前仍装有未完全熔化的固体物品，则返回 true。
     * 注意：TConstruct 通过 {@code clientRenderRuns} 中的游程编码（RLE）四元整型组
     * {@code (endIdx, blockId, meta, heightBits)} 同步待熔物品；空槽位的 {@code blockId == 0}。
     */
    public static boolean hasSmelteryUnmeltedItems(TileEntity smelteryTe) {
        if (smelteryTe == null || !isSmelteryAvailable() || !clsSmelteryLogic.isInstance(smelteryTe)) return false;
        try {
            if (fClientRenderRuns != null) {
                int[] runs = (int[]) fClientRenderRuns.get(smelteryTe);
                if (runs != null) {
                    for (int i = 1; i < runs.length; i += 4) {
                        if (runs[i] != 0) return true;
                    }
                    return false;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static boolean isSmelteryActive(TileEntity smelteryTe) {
        if (smelteryTe == null || !isSmelteryAvailable() || !clsSmelteryLogic.isInstance(smelteryTe)) return false;
        try {
            return (Boolean) mSmelteryGetActive.invoke(smelteryTe);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static FluidStack getCastingLiquid(TileEntity castingTe) {
        if (castingTe == null || !isSmelteryAvailable() || !clsCastingBlockLogic.isInstance(castingTe)) return null;
        try {
            return (FluidStack) fCastingLiquid.get(castingTe);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean isFaucetActive(TileEntity faucetTe) {
        if (faucetTe == null || !isSmelteryAvailable() || !clsFaucetLogic.isInstance(faucetTe)) return false;
        try {
            if ((Boolean) mFaucetGetActive.invoke(faucetTe)) return true;
            FluidStack fl = (FluidStack) fFaucetLiquid.get(faucetTe);
            return fl != null && fl.amount > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isTinkersPatternItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null || !isAvailable() || clsIPattern == null) return false;
        return clsIPattern.isInstance(stack.getItem());
    }

    private static int[] parseTicMats(String csv) {
        if (csv == null || csv.isEmpty()) return null;
        String[] parts = csv.split(",");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return out;
    }
}
