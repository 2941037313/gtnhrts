package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 面向 GTNH 2.9.0 {@code CropsNH}（{@code cropsnh-2.0.140.jar}）的纯客户端软反射桥接层。
 *
 * <p>提供对以下实时数据的只读访问：
 * <ul>
 *   <li>所有可在世界中杂交的确定性突变（2、3、4 亲本）及其所需底块；</li>
 *   <li>所有 {@code IMutationPool} 突变池（池内两株亲本可同种）；</li>
 *   <li>同时支持 CropsNH 种子袋与所有原版/模组替代种子的 {@code CropRegistry} 作物识别；</li>
 *   <li>作物所需的土壤（{@code getSoilsForNEI}）与底块（{@code getSubSoilsForNEI}）；</li>
 *   <li>种子袋三维属性（{@code Growth/Gain/Resistance}）读取与 CropsNH 园艺铲识别。</li>
 * </ul>
 * 严格仅读取客户端注册表与 TileEntity 同步快照（零服务端世界窥探）。</p>
 */
public final class CropsNhRegistryBridge {
    private static final Object INIT_LOCK = new Object();
    private static volatile boolean initialized;
    private static volatile boolean available;

    private static final Object CACHE_LOCK = new Object();
    private static volatile CropsCacheSnapshot cacheSnapshot;

    private static final class CropsCacheSnapshot {
        final String languageCode;
        final List<CropCatalogRecord> catalogRecords;
        final List<CropsNhPlanner.CropMutationEdge> deterministicMutations;
        final List<CropsNhPlanner.MutationPoolDef> mutationPools;
        final Map<String, String> altSeedKeyToCropId;
        final Map<String, Object> cardByIdLower;
        final Map<String, Object> cardByBareLower;
        final Map<String, List<Object>> rawDeterministicByOutNorm;
        final ConcurrentHashMap<String, List<CropsFarmBuilderPlanner.SoilSpec>> candidateSoilsCache = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, Object> soilListCache = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, List<Object>> growthSubSoilReqsCache = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, List<ItemKey>> reqSubSoilsCache = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, int[]> lightRangeCache = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, List<ItemKey>> altSeedKeysCache = new ConcurrentHashMap<>();

        CropsCacheSnapshot(String languageCode,
                           List<CropCatalogRecord> catalogRecords,
                           List<CropsNhPlanner.CropMutationEdge> deterministicMutations,
                           List<CropsNhPlanner.MutationPoolDef> mutationPools,
                           Map<String, String> altSeedKeyToCropId,
                           Map<String, Object> cardByIdLower,
                           Map<String, Object> cardByBareLower,
                           Map<String, List<Object>> rawDeterministicByOutNorm) {
            this.languageCode = languageCode != null ? languageCode : "";
            this.catalogRecords = catalogRecords;
            this.deterministicMutations = deterministicMutations;
            this.mutationPools = mutationPools;
            this.altSeedKeyToCropId = altSeedKeyToCropId;
            this.cardByIdLower = cardByIdLower;
            this.cardByBareLower = cardByBareLower;
            this.rawDeterministicByOutNorm = rawDeterministicByOutNorm;
        }
    }

    private static Class<?> clsICropStickTile;
    private static Class<?> clsItemSpadeNH;
    private static Class<?> clsItemReinforcedSpade;
    private static Class<?> clsItemPlantCure;
    private static Class<?> clsMachineOnlyBreeding;
    private static Class<?> clsMachineOnlyGrowth;
    private static Method mBreedingThreshold;
    private static Class<?> clsSubSoilRequirement;
    private static Class<?> clsMinLightReq;
    private static Class<?> clsMaxLightReq;

    private static Object cropRegistryInst;
    private static Method mCropRegGetById;
    private static Method mCropRegGetByStack;
    private static Method mCropRegGetAll;

    private static Object mutationRegistryInst;
    private static Method mMutRegGetDeterministic;
    private static Method mMutRegGetPools;

    private static Object fertilizerRegistryInst;
    private static Method mFertGetPotency;
    private static Method mPotencyGetPotency;
    private static Method mPotencyGetMaxStorage;

    private static Method mCropGetId;
    private static Method mCropGetDisplayName;
    private static Method mCropGetTier;
    private static Method mCropGetAlternateSeeds;
    private static Method mCropGetSoilTypes;
    private static Method mCropGetGrowthReqs;
    private static Method mCropGetEntityDamage;
    private static Method mCropGetSoilsForNei;
    private static Method mCropGetSubSoilsForNei;

    private static Method mSoilIsRegistered;
    private static Method mSoilGetNeiList;
    private static Method mSubSoilCanGrowBlock;
    private static Method mValidSubSoilStack;
    private static java.lang.reflect.Field fMinLightLevel;
    private static java.lang.reflect.Field fMaxLightLevel;

    private static Method mMutGetOutput;
    private static Method mMutGetParents;
    private static Method mMutGetRequirements;
    private static Method mMutGetSubSoilsForNei;

    private static Method mPoolGetName;
    private static Method mPoolGetMembers;

    private static Method mTileHasCrop;
    private static Method mTileHasWeed;
    private static Method mTileIsCrossCrop;
    private static Method mTileIsMature;
    private static Method mTileCanBreed;
    private static Method mTileGetSeed;
    private static Method mTileGetFertilizerStorage;
    private static Method mTileGetWaterStorage;
    private static Method mTileIsSick;

    private static Method mSeedGetCrop;
    private static Method mSeedGetStats;
    private static Method mStatAnalyzed;
    private static Method mStatGrowth;
    private static Method mStatGain;
    private static Method mStatResistance;

    private CropsNhRegistryBridge() {}

    public static boolean isAvailable() {
        init();
        return available;
    }

    private static void init() {
        if (initialized) return;
        synchronized (INIT_LOCK) {
            if (initialized) return;
            try {
                clsICropStickTile = Class.forName("com.gtnewhorizon.cropsnh.api.ICropStickTile");
                mTileHasCrop = clsICropStickTile.getMethod("hasCrop");
                mTileHasWeed = clsICropStickTile.getMethod("hasWeed");
                mTileIsCrossCrop = clsICropStickTile.getMethod("isCrossCrop");
                mTileIsMature = clsICropStickTile.getMethod("isMature");
                mTileGetSeed = clsICropStickTile.getMethod("getSeed");
                try {
                    mTileCanBreed = clsICropStickTile.getMethod("canBreed");
                } catch (Throwable ignored) {}
                try {
                    mTileGetFertilizerStorage = clsICropStickTile.getMethod("getFertilizerStorage");
                    mTileIsSick = clsICropStickTile.getMethod("isSick");
                    mTileGetWaterStorage = clsICropStickTile.getMethod("getWaterStorage");
                } catch (Throwable ignored) {}

                Class<?> clsSeedData = Class.forName("com.gtnewhorizon.cropsnh.api.ISeedData");
                mSeedGetCrop = clsSeedData.getMethod("getCrop");
                mSeedGetStats = clsSeedData.getMethod("getStats");

                Class<?> clsSeedStats = Class.forName("com.gtnewhorizon.cropsnh.api.ISeedStats");
                try {
                    mStatAnalyzed = clsSeedStats.getMethod("isAnalyzed");
                } catch (NoSuchMethodException ignored) {
                    // 旧版没有鉴定标志，仍允许读取其他属性。
                }
                mStatGrowth = clsSeedStats.getMethod("getGrowth");
                mStatGain = clsSeedStats.getMethod("getGain");
                mStatResistance = clsSeedStats.getMethod("getResistance");

                Class<?> clsCropCard = Class.forName("com.gtnewhorizon.cropsnh.api.ICropCard");
                mCropGetId = clsCropCard.getMethod("getId");
                try {
                    mCropGetEntityDamage = clsCropCard.getMethod("getEntityDamage");
                } catch (NoSuchMethodException ignored) {}
                try {
                    mCropGetDisplayName = clsCropCard.getMethod("getDisplayName");
                } catch (Throwable ignored) {}
                try {
                    mCropGetTier = clsCropCard.getMethod("getTier");
                } catch (Throwable ignored) {}
                mCropGetAlternateSeeds = clsCropCard.getMethod("getAlternateSeeds");
                try {
                    mCropGetSoilTypes = clsCropCard.getMethod("getSoilTypes");
                    Class<?> clsSoilList = Class.forName("com.gtnewhorizon.cropsnh.api.ISoilList");
                    mSoilIsRegistered = clsSoilList.getMethod("isRegistered", Block.class, int.class);
                    mSoilGetNeiList = clsSoilList.getMethod("getNEIItemList");
                } catch (Throwable ignored) {}
                try {
                    mCropGetGrowthReqs = clsCropCard.getMethod("getGrowthRequirements");
                    mBreedingThreshold = clsCropCard.getMethod("getBreedingThreshold");
                    clsMachineOnlyGrowth = Class.forName(
                            "com.gtnewhorizon.cropsnh.farming.requirements.growth.MachineOnlyGrowthRequirement");
                } catch (Throwable ignored) {}
                try {
                    mCropGetSoilsForNei = clsCropCard.getMethod("getSoilsForNEI", boolean.class);
                    mCropGetSubSoilsForNei = clsCropCard.getMethod("getSubSoilsForNEI", boolean.class);
                } catch (Throwable ignored) {}

                Class<?> clsCropReg = Class.forName("com.gtnewhorizon.cropsnh.farming.registries.CropRegistry");
                cropRegistryInst = clsCropReg.getField("instance").get(null);
                mCropRegGetById = clsCropReg.getMethod("get", String.class);
                mCropRegGetByStack = clsCropReg.getMethod("get", ItemStack.class);
                mCropRegGetAll = clsCropReg.getMethod("getAllInRegistrationOrder");

                Class<?> clsMutReg = Class.forName("com.gtnewhorizon.cropsnh.farming.registries.MutationRegistry");
                mutationRegistryInst = clsMutReg.getField("instance").get(null);
                mMutRegGetDeterministic = clsMutReg.getMethod("getDeterministicMutations");
                mMutRegGetPools = clsMutReg.getMethod("getMutationPools");

                Class<?> clsMut = Class.forName("com.gtnewhorizon.cropsnh.api.ICropMutation");
                mMutGetOutput = clsMut.getMethod("getOutput");
                mMutGetParents = clsMut.getMethod("getParents");
                mMutGetRequirements = clsMut.getMethod("getRequirements");
                try {
                    mMutGetSubSoilsForNei = clsMut.getMethod("getSubSoilsForNEI", boolean.class);
                } catch (Throwable ignored) {}

                Class<?> clsPool = Class.forName("com.gtnewhorizon.cropsnh.api.IMutationPool");
                mPoolGetName = clsPool.getMethod("getUnlocalisedName");
                mPoolGetMembers = clsPool.getMethod("getMembers");

                try {
                    clsItemSpadeNH = Class.forName("com.gtnewhorizon.cropsnh.items.tools.ItemSpadeNH");
                } catch (Throwable ignored) {}
                try {
                    clsItemReinforcedSpade = Class.forName("com.gtnewhorizon.cropsnh.items.tools.ItemReinforcedSpade");
                } catch (Throwable ignored) {}
                try {
                    clsItemPlantCure = Class.forName("com.gtnewhorizon.cropsnh.items.tools.ItemPlantCure");
                } catch (Throwable ignored) {}
                try {
                    Class<?> clsFertReg = Class.forName("com.gtnewhorizon.cropsnh.farming.registries.FertilizerRegistry");
                    fertilizerRegistryInst = clsFertReg.getField("instance").get(null);
                    mFertGetPotency = clsFertReg.getMethod("getPotency", ItemStack.class);
                    Class<?> clsPot = Class.forName("com.gtnewhorizon.cropsnh.api.IPotencyData");
                    mPotencyGetPotency = clsPot.getMethod("getPotency");
                    mPotencyGetMaxStorage = clsPot.getMethod("getMaxStorage", int.class);
                } catch (Throwable ignored) {}
                try {
                    clsMachineOnlyBreeding = Class.forName(
                            "com.gtnewhorizon.cropsnh.farming.requirements.breeding.MachineOnlyBreedingRequirement");
                } catch (Throwable ignored) {}
                try {
                    clsSubSoilRequirement = Class.forName(
                            "com.gtnewhorizon.cropsnh.farming.requirements.SubSoilRequirement");
                    mSubSoilCanGrowBlock = clsSubSoilRequirement.getMethod("canGrow", Block.class, int.class, TileEntity.class);
                mValidSubSoilStack = clsSubSoilRequirement.getMethod("isValidSubSoil", ItemStack.class);
                } catch (Throwable ignored) {}
                try {
                    clsMinLightReq = Class.forName(
                            "com.gtnewhorizon.cropsnh.farming.requirements.growth.MinLightLevelGrowthRequirement");
                    fMinLightLevel = clsMinLightReq.getDeclaredField("minLightLevel");
                    fMinLightLevel.setAccessible(true);
                } catch (Throwable ignored) {}
                try {
                    clsMaxLightReq = Class.forName(
                            "com.gtnewhorizon.cropsnh.farming.requirements.growth.MaxLightLevelGrowthRequirement");
                    fMaxLightLevel = clsMaxLightReq.getDeclaredField("maxLightLevel");
                    fMaxLightLevel.setAccessible(true);
                } catch (Throwable ignored) {}

                available = true;
            } catch (Throwable t) {
                available = false;
                GtnhRtsMod.LOG.debug("[CropsNhBridge] CropsNH unavailable: {}", t.toString());
            } finally {
                initialized = true;
            }
        }
    }

    public static boolean isCropStickTile(TileEntity te) {
        init();
        return available && te != null && clsICropStickTile != null && clsICropStickTile.isInstance(te);
    }

    static boolean isSeedBag(ItemStack stack) {
        return stack != null && stack.getItem() != null
                && stack.getItem().getClass().getName().equals("com.gtnewhorizon.cropsnh.items.ItemGenericSeed");
    }

    static boolean isUnanalyzedBag(ItemStack stack) {
        return isSeedBag(stack) && stack.hasTagCompound() && !stack.getTagCompound().getBoolean("scan");
    }

    public static boolean isPlantLens(ItemStack stack) {
        return stack != null && stack.stackSize > 0 && stack.getItem() != null
                && stack.getItem().getClass().getName().equals("com.gtnewhorizon.cropsnh.items.tools.ItemPlantLens");
    }

    /** 只有明确读到未鉴定的活株才使用透镜。 */
    static boolean needsLens(TileEntity tile) {
        if (!isCropStickTile(tile) || mStatAnalyzed == null) return false;
        try {
            Object seed = mTileGetSeed.invoke(tile);
            Object stats = seed == null ? null : mSeedGetStats.invoke(seed);
            return stats != null && Boolean.FALSE.equals(mStatAnalyzed.invoke(stats));
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    public static boolean isSpade(ItemStack stack) {
        init();
        if (stack == null || stack.getItem() == null) return false;
        if (clsItemSpadeNH != null && clsItemSpadeNH.isInstance(stack.getItem())) return true;
        String unloc = String.valueOf(stack.getItem().getUnlocalizedName(stack)).toLowerCase(Locale.ROOT);
        return unloc.contains("cropsnh") && unloc.contains("spade");
    }

    public static boolean isReinforcedSpade(ItemStack stack) {
        init();
        if (stack == null || stack.getItem() == null) return false;
        if (clsItemReinforcedSpade != null && clsItemReinforcedSpade.isInstance(stack.getItem())) return true;
        String unloc = String.valueOf(stack.getItem().getUnlocalizedName(stack)).toLowerCase(Locale.ROOT);
        return unloc.contains("cropsnh") && unloc.contains("reinforcedspade");
    }

    /** 若 {@code stack} 是已注册的 CropsNH 肥料（如 CropsNH 化肥、林业堆肥、骨粉），则返回 true。 */
    public static boolean isFertilizer(ItemStack stack) {
        return getFertilizerPotency(stack) > 0;
    }

    /** 返回单次右键施肥的 CropsNH 肥效值（如 cropsnh:fertilizer=100、林业堆肥=50/25、骨粉=5），非肥料返回 0。 */
    public static int getFertilizerPotency(ItemStack stack) {
        init();
        if (stack == null || stack.getItem() == null || stack.stackSize <= 0) return 0;
        if (fertilizerRegistryInst != null && mFertGetPotency != null && mPotencyGetPotency != null) {
            try {
                Object pot = mFertGetPotency.invoke(fertilizerRegistryInst, stack);
                if (pot != null) {
                    return Math.max(1, ((Number) mPotencyGetPotency.invoke(pot)).intValue());
                }
                return 0;
            } catch (Throwable ignored) {}
        }
        String reg = cpw.mods.fml.common.registry.GameData.getItemRegistry().getNameForObject(stack.getItem());
        if ("cropsnh:fertilizer".equals(reg)) return 100;
        if ("minecraft:dye".equals(reg) && stack.getItemDamage() == 15) return 5;
        if (reg != null && reg.toLowerCase(Locale.ROOT).contains("fertilizer")) return 25;
        return 0;
    }

    /** 返回该肥料在 CropsNH 中的肥力储存上限（如骨粉=30、cropsnh:fertilizer=100）。 */
    public static int getFertilizerMaxStorage(ItemStack stack) {
        init();
        if (stack == null || stack.getItem() == null || stack.stackSize <= 0) return 0;
        if (fertilizerRegistryInst != null && mFertGetPotency != null && mPotencyGetMaxStorage != null) {
            try {
                Object pot = mFertGetPotency.invoke(fertilizerRegistryInst, stack);
                if (pot != null) {
                    return Math.max(10, ((Number) mPotencyGetMaxStorage.invoke(pot, 100)).intValue());
                }
                return 0;
            } catch (Throwable ignored) {}
        }
        String reg = cpw.mods.fml.common.registry.GameData.getItemRegistry().getNameForObject(stack.getItem());
        if ("minecraft:dye".equals(reg) && stack.getItemDamage() == 15) return 30;
        return isFertilizer(stack) ? 100 : 0;
    }

    /**
     * 判断凭借当前库存 {@code availableStock} 是否足以实际种植并养活 {@code cropId}：
     * 要求其所需的 {@code y - 1} 土壤与任何必需的 {@code y - 2} 底块在库存中均有货
     * （防止在玩家拥有 0 个水银块时错误选中根本无法生长的银光叶 Shimmerleaf 作为亲本！）。
     */
    public static boolean canGrowCropWithStock(String cropId, Map<ItemKey, Integer> availableStock) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty()) return true;
        List<CropsFarmBuilderPlanner.SoilSpec> soils = getAllCandidateSoilsForCrop(cropId);
        boolean hasSoil = false;
        for (CropsFarmBuilderPlanner.SoilSpec s : soils) {
            if (s.needsHoe || s.isDirtBased()
                    || (availableStock != null && countStockForKey(availableStock, s.soilBlock) > 0)) {
                hasSoil = true;
                break;
            }
        }
        if (!hasSoil) return false;
        if (cropRequiresSubSoil(cropId)) {
            List<ItemKey> subs = getRequiredSubSoilsForCrop(cropId);
            boolean hasSub = false;
            if (availableStock != null) {
                for (ItemKey sk : subs) {
                    if (countStockForKey(availableStock, sk) > 0) {
                        hasSub = true;
                        break;
                    }
                }
            }
            if (!hasSub) return false;
        }
        return true;
    }

    /** 若 {@code stack} 为 CropsNH 植物治疗剂（{@code cropsnh:plantCure}），则返回 true。 */
    public static boolean isPlantCure(ItemStack stack) {
        init();
        if (stack == null || stack.getItem() == null) return false;
        if (clsItemPlantCure != null && clsItemPlantCure.isInstance(stack.getItem())) return true;
        String unloc = String.valueOf(stack.getItem().getUnlocalizedName(stack)).toLowerCase(Locale.ROOT);
        return unloc.contains("cropsnh") && unloc.contains("plantcure");
    }

    /** 返回 {@code cropId} 的 CropsNH 作物阶级（1..16，未知时返回 1）。 */
    public static int getCropTier(String cropId) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty() || mCropGetTier == null) return 1;
        Object card = findCropCard(cropId);
        if (card == null) return 1;
        try {
            return Math.max(1, ((Number) mCropGetTier.invoke(card)).intValue());
        } catch (Throwable ignored) {
            return 1;
        }
    }

    /**
     * 为 {@code cropId} 挑选最佳可用 {@code y - 1} {@link CropsFarmBuilderPlanner.SoilSpec}，
     * 优先选择玩家实际库存 {@code >= 4} 个的自定义土壤方块（例如优先用充足的圆石/石头而非稀缺的苔石）。
     */
    public static CropsFarmBuilderPlanner.SoilSpec getBestAvailableSoilSpecForCrop(
            String cropId, Map<ItemKey, Integer> availableStock) {
        List<CropsFarmBuilderPlanner.SoilSpec> cands = getAllCandidateSoilsForCrop(cropId);
        if (cands.isEmpty()) return CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
        for (CropsFarmBuilderPlanner.SoilSpec s : cands) {
            if (s.needsHoe || s.isDirtBased()) return s;
        }
        if (availableStock == null || availableStock.isEmpty()) {
            return cands.get(0);
        }
        CropsFarmBuilderPlanner.SoilSpec best = cands.get(0);
        int bestScore = Integer.MIN_VALUE;
        for (CropsFarmBuilderPlanner.SoilSpec s : cands) {
            int cnt = countStockForKey(availableStock, s.soilBlock);
            int score = (cnt > 0 ? 1000 : 0) + Math.min(cnt, 256);
            if (s.soilBlock != null) {
                String reg = s.soilBlock.registryId;
                if ("minecraft:cobblestone".equals(reg) || "minecraft:stone".equals(reg)) score += 60;
            }
            if (score > bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    public static boolean tileHasCrop(TileEntity te) {
        if (!isCropStickTile(te)) return false;
        try {
            return Boolean.TRUE.equals(mTileHasCrop.invoke(te));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 以作物架的 canBreed 判断能否作为亲本，canCross 只表示可蔓延。 */
    public static CropsNhPlanner.CropPlotState readPlotState(BlockPos3 pos, TileEntity te) {
        if (!isCropStickTile(te)) return null;
        try {
            boolean weed = Boolean.TRUE.equals(mTileHasWeed.invoke(te));
            boolean cross = Boolean.TRUE.equals(mTileIsCrossCrop.invoke(te));
            boolean hasCrop = Boolean.TRUE.equals(mTileHasCrop.invoke(te));
            boolean mature = Boolean.TRUE.equals(mTileIsMature.invoke(te));
            boolean canBreed = mature;
            if (hasCrop && !weed && mTileCanBreed != null) {
                try {
                    canBreed = Boolean.TRUE.equals(mTileCanBreed.invoke(te));
                } catch (Throwable ignored) {}
            }
            String cropId = null;
            int gr = 1, ga = 1, re = 1;
            if (hasCrop) {
                Object seed = mTileGetSeed.invoke(te);
                if (seed != null) {
                    Object card = mSeedGetCrop.invoke(seed);
                    Object stats = mSeedGetStats.invoke(seed);
                    if (card != null) cropId = String.valueOf(mCropGetId.invoke(card));
                    if (stats != null) {
                        gr = ((Number) mStatGrowth.invoke(stats)).intValue();
                        ga = ((Number) mStatGain.invoke(stats)).intValue();
                        re = ((Number) mStatResistance.invoke(stats)).intValue();
                    }
                }
            }
            int water = 0;
            if (mTileGetWaterStorage != null) {
                try { water = ((Number)mTileGetWaterStorage.invoke(te)).intValue(); }
                catch (ReflectiveOperationException ignored) {}
            }
            int fertStorage = 0;
            boolean sick = false;
            if (mTileGetFertilizerStorage != null) {
                try {
                    fertStorage = ((Number) mTileGetFertilizerStorage.invoke(te)).intValue();
                } catch (Throwable ignored) {}
            }
            if (mTileIsSick != null) {
                try {
                    sick = Boolean.TRUE.equals(mTileIsSick.invoke(te));
                } catch (Throwable ignored) {}
            }
            return new CropsNhPlanner.CropPlotState(pos, cropId, gr, ga, re, mature, cross, weed, canBreed,
                    fertStorage, sick, water);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 将用户输入的作物 ID（如 "wheat"、"bonsaioak"、"cropsnh:ferru"）解析为规范的
     * CropsNH {@code ICropCard.getId()}；若未找到则原样返回输入字符串。
     */
    public static String resolveCanonicalCropId(String query) {
        if (query == null || query.trim().isEmpty()) return "";
        String q = query.trim();
        if (!isAvailable()) return q;
        Object card = findCropCard(q);
        if (card != null) {
            try {
                return String.valueOf(mCropGetId.invoke(card));
            } catch (Throwable ignored) {}
        }
        return q;
    }

    /** CropsNH 的碰撞伤害由品种定义，不能仅根据成熟度或名称猜测。 */
    static boolean hurtsOnContact(TileEntity tile) {
        if (!isCropStickTile(tile) || mCropGetEntityDamage == null) return false;
        try {
            if (!Boolean.TRUE.equals(mTileHasCrop.invoke(tile))) return false;
            Object seed = mTileGetSeed.invoke(tile);
            Object card = seed == null ? null : mSeedGetCrop.invoke(seed);
            return card != null && ((Number) mCropGetEntityDamage.invoke(card)).floatValue() > 0;
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private static Object findCropCard(String query) {
        if (!isAvailable() || query == null || query.trim().isEmpty()) return null;
        String q = query.trim();
        String qLower = q.toLowerCase(Locale.ROOT);
        String qBare = qLower.contains(":") ? qLower.substring(qLower.lastIndexOf(':') + 1) : qLower;
        CropsCacheSnapshot snap = getOrBuildCacheSnapshot();
        Object exact = snap.cardByIdLower.get(qLower);
        if (exact != null) return exact;
        exact = snap.cardByBareLower.get(qBare);
        if (exact != null) return exact;
        for (Map.Entry<String, Object> e : snap.cardByBareLower.entrySet()) {
            if (e.getKey().contains(qBare)) return e.getValue();
        }
        for (Map.Entry<String, Object> e : snap.cardByIdLower.entrySet()) {
            if (e.getKey().contains(qLower)) return e.getValue();
        }
        try {
            return mCropRegGetById.invoke(cropRegistryInst, q);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 列出所有已注册的 CropsNH 作物 ID（适用于 UI 作物选择器）。 */
    public static List<String> getAllCropIds() {
        if (!isAvailable()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        try {
            Object all = mCropRegGetAll.invoke(cropRegistryInst);
            if (all instanceof Iterable) {
                for (Object card : (Iterable<?>) all) {
                    if (card != null) out.add(String.valueOf(mCropGetId.invoke(card)));
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /** 任意已注册实时 CropsNH 作物卡的轻量级目录描述符。 */
    public static final class CropCatalogRecord {
        public final String id;
        public final String displayName;
        public final int tier;
        public final String category;
        public final String soilHint;
        public final String subSoilHint;

        public CropCatalogRecord(String id, String displayName, int tier,
                                 String category, String soilHint, String subSoilHint) {
            this.id = id;
            this.displayName = displayName;
            this.tier = tier;
            this.category = category;
            this.soilHint = soilHint;
            this.subSoilHint = subSoilHint;
        }
    }

    private static CropsCacheSnapshot getOrBuildCacheSnapshot() {
        String lang = RtsI18n.activeLanguageCode();
        CropsCacheSnapshot snap = cacheSnapshot;
        if (snap != null && lang.equals(snap.languageCode)) return snap;
        synchronized (CACHE_LOCK) {
            lang = RtsI18n.activeLanguageCode();
            snap = cacheSnapshot;
            if (snap != null && lang.equals(snap.languageCode)) return snap;
            if (!isAvailable()) {
                snap = new CropsCacheSnapshot(
                        lang,
                        Collections.emptyList(),
                        Collections.emptyList(),
                        Collections.emptyList(),
                        Collections.emptyMap(),
                        Collections.emptyMap(),
                        Collections.emptyMap(),
                        Collections.emptyMap());
                cacheSnapshot = snap;
                return snap;
            }
            long t0 = System.currentTimeMillis();
            List<CropCatalogRecord> records = new ArrayList<>();
            Map<String, String> altKeyToCrop = new LinkedHashMap<>();
            Map<String, Object> cardByIdLower = new LinkedHashMap<>();
            Map<String, Object> cardByBareLower = new LinkedHashMap<>();
            try {
                Object all = mCropRegGetAll.invoke(cropRegistryInst);
                if (all instanceof Iterable) {
                    for (Object card : (Iterable<?>) all) {
                        if (card == null) continue;
                        String id = String.valueOf(mCropGetId.invoke(card));
                        if (id == null || id.isEmpty()) continue;
                        String idLower = id.toLowerCase(Locale.ROOT);
                        String idBare = idLower.contains(":") ? idLower.substring(idLower.lastIndexOf(':') + 1) : idLower;
                        cardByIdLower.putIfAbsent(idLower, card);
                        cardByBareLower.putIfAbsent(idBare, card);

                        // 在同一遍扫描中顺带缓存「替代种子 -> cropId」映射
                        try {
                            @SuppressWarnings("unchecked")
                            Collection<ItemStack> alts = (Collection<ItemStack>) mCropGetAlternateSeeds.invoke(card);
                            if (alts != null) {
                                for (ItemStack st : alts) {
                                    ItemKey ak = ItemKeyAdapter.fromStack(st);
                                    if (ak != null) altKeyToCrop.putIfAbsent(ak.canonicalKey(), id);
                                }
                            }
                        } catch (Throwable ignored) {}

                        String tail = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
                        if ("weed".equalsIgnoreCase(tail) || "migrator".equalsIgnoreCase(tail)) continue;

                        String disp = "";
                        try {
                            Method mDisp = mCropGetDisplayName != null
                                    ? mCropGetDisplayName : card.getClass().getMethod("getDisplayName");
                            Object d = mDisp.invoke(card);
                            if (d != null) disp = d.toString();
                        } catch (Throwable ignored) {}
                        if (disp.isEmpty()) {
                            try {
                                String key = "cropsnh_crops." + tail;
                                String tr = net.minecraft.util.StatCollector.translateToLocal(key);
                                if (tr != null && !tr.isEmpty() && !tr.equals(key)) disp = tr;
                            } catch (Throwable ignored) {}
                        }
                        if (disp.isEmpty() || disp.equals(tail)) {
                            String pool = "cropsnh_mutationPool." + tail;
                            String label = net.minecraft.util.StatCollector.translateToLocal(pool);
                            if (!pool.equals(label) && !label.isEmpty()) disp = label;
                            else if (mCropGetAlternateSeeds != null) {
                                Object alt = mCropGetAlternateSeeds.invoke(card);
                                if (alt instanceof Collection<?> choices && !choices.isEmpty()
                                        && choices.iterator().next() instanceof ItemStack item) disp = item.getDisplayName();
                            }
                        }
                        if (disp.isEmpty()) disp = tail;

                        int tier = 1;
                        if (mCropGetTier != null) {
                            try {
                                Object tObj = mCropGetTier.invoke(card);
                                if (tObj instanceof Number) tier = ((Number) tObj).intValue();
                            } catch (Throwable ignored) {}
                        }

                        String soilHint = RtsI18n.zhEn("耕地", "Farmland");
                        try {
                            if (mCropGetSoilsForNei != null) {
                                Object sObj = mCropGetSoilsForNei.invoke(card, false);
                                if (sObj instanceof Collection && !((Collection<?>) sObj).isEmpty()) {
                                    Object first = ((Collection<?>) sObj).iterator().next();
                                    if (first instanceof ItemStack) soilHint = ((ItemStack) first).getDisplayName();
                                }
                            }
                        } catch (Throwable ignored) {}

                        String subSoilHint = RtsI18n.zhEn("无特殊要求", "None required");
                        try {
                            if (mCropGetSubSoilsForNei != null) {
                                Object ssObj = mCropGetSubSoilsForNei.invoke(card, false);
                                if (ssObj instanceof Collection && !((Collection<?>) ssObj).isEmpty()) {
                                    Object first = ((Collection<?>) ssObj).iterator().next();
                                    if (first instanceof ItemStack) subSoilHint = ((ItemStack) first).getDisplayName();
                                }
                            }
                        } catch (Throwable ignored) {}

                        String cat = classifyCropCategory(tail, disp, tier, subSoilHint);
                        records.add(new CropCatalogRecord(id, disp, tier, cat, soilHint, subSoilHint));
                    }
                }
            } catch (Throwable ignored) {}

            Map<String, List<Object>> rawDetByOutNorm = new LinkedHashMap<>();
            try {
                Collection<?> rawMuts = (Collection<?>) mMutRegGetDeterministic.invoke(mutationRegistryInst);
                if (rawMuts != null) {
                    for (Object mut : rawMuts) {
                        if (mut == null || isMachineOnlyMutation(mut)) continue;
                        Object outCard = mMutGetOutput.invoke(mut);
                        if (outCard == null) continue;
                        String outNorm = CropsNhPlanner.normalizeId(String.valueOf(mCropGetId.invoke(outCard)));
                        rawDetByOutNorm.computeIfAbsent(outNorm, k -> new ArrayList<>(2)).add(mut);
                    }
                }
            } catch (Throwable ignored) {}

            List<CropsNhPlanner.CropMutationEdge> detMuts = loadDeterministicMutationsUncached();
            List<CropsNhPlanner.MutationPoolDef> pools = loadMutationPoolsUncached();

            snap = new CropsCacheSnapshot(
                    lang,
                    Collections.unmodifiableList(records),
                    Collections.unmodifiableList(detMuts),
                    Collections.unmodifiableList(pools),
                    Collections.unmodifiableMap(altKeyToCrop),
                    Collections.unmodifiableMap(cardByIdLower),
                    Collections.unmodifiableMap(cardByBareLower),
                    Collections.unmodifiableMap(rawDetByOutNorm));
            cacheSnapshot = snap;
            long elapsed = System.currentTimeMillis() - t0;
            com.rtsforeman.legacy.client.lifecycle.ClientWarmupManager.logPerf("crops_registry_cache", elapsed,
                    "crops=" + records.size() + ", mutations=" + detMuts.size() + ", pools=" + pools.size());
            return snap;
        }
    }

    /** 返回所有已注册的实时 CropsNH 作物卡（含本地化名称、阶级、分类、土壤与底块提示）。 */
    /** 读取作物卡的生长限制，与配方本身是否仅限机器分别判断。 */
    public static boolean machineGrowthOnly(String id) {
        return machineGrowthOnly(findCropCard(id));
    }

    private static boolean machineGrowthOnly(Object card) {
        if (card == null || mCropGetGrowthReqs == null || clsMachineOnlyGrowth == null) return false;
        try {
            if (mCropGetGrowthReqs.invoke(card) instanceof Collection<?> reqs)
                return reqs.stream().anyMatch(clsMachineOnlyGrowth::isInstance);
        } catch (ReflectiveOperationException ignored) {}
        return false;
    }

    private static boolean allowsParent(Object card) throws ReflectiveOperationException {
        if (machineGrowthOnly(card)) return false;
        if (mBreedingThreshold == null) return true;
        float threshold = ((Number)mBreedingThreshold.invoke(card)).floatValue();
        return threshold >= 0 && threshold <= 1;
    }

    public static String cropName(String id) {
        if (id == null || id.isEmpty()) return "";
        for (var c : getAllRegisteredCropRecords()) {
            if (c.id.equalsIgnoreCase(id)) return c.displayName;
        }
        return id;
    }

    public static List<CropCatalogRecord> getAllRegisteredCropRecords() {
        return getOrBuildCacheSnapshot().catalogRecords;
    }

    private static String classifyCropCategory(String tail, String disp, int tier, String subSoil) {
        String low = (tail + " " + disp).toLowerCase(Locale.ROOT);
        if (low.contains("bonsai") || low.contains("盆栽")) return RtsI18n.zhEn("盆栽原木", "Bonsai & Logs");
        if (low.contains("stonelily") || low.contains("lily") || low.contains("百合")) return RtsI18n.zhEn("石材百合", "Stone Lilies");
        if (low.contains("berry") || low.contains("莓")) return RtsI18n.zhEn("浆果矿莓", "Berries & Oreberries");
        if (low.contains("nether") || low.contains("blaze") || low.contains("wither")
                || low.contains("ender") || low.contains("tear") || low.contains("下界") || low.contains("末地")) {
            return RtsI18n.zhEn("下界末地", "Nether & End");
        }
        if (low.contains("thaum") || low.contains("void") || low.contains("mana")
                || low.contains("shimmer") || low.contains("magic") || low.contains("神秘") || low.contains("虚空")) {
            return RtsI18n.zhEn("魔导特产", "Magic & Arcane");
        }
        if (tier >= 6 || (!"无特殊要求".equals(subSoil) && !"None required".equals(subSoil) && !subSoil.isEmpty())) {
            return RtsI18n.zhEn("矿产与高阶", "Ores & High-Tier");
        }
        if (low.contains("flower") || low.contains("tulip") || low.contains("orchid")
                || low.contains("poppy") || low.contains("rose") || low.contains("花")) {
            return RtsI18n.zhEn("花卉染料", "Flowers & Dyes");
        }
        if (low.contains("shroom") || low.contains("mushroom") || low.contains("菇")) return RtsI18n.zhEn("菌菇作物", "Mushrooms");
        return RtsI18n.zhEn("基础与食材", "Food & Basics");
    }

    /**
     * 解析任意 CropsNH 作物的精确土壤方块与锄地需求（覆盖全部 19 种 CropsNH 土壤类型：
     * {@code farmland} 耕地、原版花与盆景用的 {@code dirtGrass} 草土、{@code sand} 沙子、{@code soulsand} 灵魂沙、
     * {@code mycelium} 菌丝、{@code netherrack} 地狱岩、{@code stone} 石头、{@code gravel} 沙砾、{@code end} 末地石等）。
     */
    public static CropsFarmBuilderPlanner.SoilSpec getSoilSpecForCrop(String cropId) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty()
                || mCropGetSoilTypes == null || mSoilIsRegistered == null) {
            return CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
        }
        try {
            Object card = findCropCard(cropId);
            if (card == null) return CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
            Object soilList = mCropGetSoilTypes.invoke(card);
            if (soilList == null) return CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
            if (Boolean.TRUE.equals(mSoilIsRegistered.invoke(soilList, Blocks.farmland, 0))) {
                return CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
            }
            if (Boolean.TRUE.equals(mSoilIsRegistered.invoke(soilList, Blocks.dirt, 0))) {
                return CropsFarmBuilderPlanner.SoilSpec.DIRT;
            }
            if (mSoilGetNeiList != null) {
                Object streamObj = mSoilGetNeiList.invoke(soilList);
                if (streamObj instanceof java.util.stream.Stream) {
                    java.util.List<?> stacks = (java.util.List<?>) ((java.util.stream.Stream<?>) streamObj)
                            .collect(java.util.stream.Collectors.toList());
                    for (Object o : stacks) {
                        if (!(o instanceof ItemStack)) continue;
                        ItemStack st = (ItemStack) o;
                        if (st.getItem() instanceof net.minecraft.item.ItemBlock) {
                            ItemKey k = normalizeBlockItemKey(st);
                            if (k != null) return CropsFarmBuilderPlanner.SoilSpec.custom(k);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
    }

    /** 若 {@code (block, meta)} 在 CropsNH 中被注册为 {@code cropId} 的合法土壤，则返回 true。 */
    public static boolean isSoilBlockValidForCrop(String cropId, Block block, int meta) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty() || block == null
                || mCropGetSoilTypes == null || mSoilIsRegistered == null) {
            return block == Blocks.farmland;
        }
        try {
            String key = CropsNhPlanner.normalizeId(cropId);
            CropsCacheSnapshot snap = getOrBuildCacheSnapshot();
            Object soilList = snap.soilListCache.get(key);
            if (soilList == null) {
                Object card = findCropCard(cropId);
                if (card == null) return block == Blocks.farmland;
                soilList = mCropGetSoilTypes.invoke(card);
                if (soilList == null) return block == Blocks.farmland;
                snap.soilListCache.putIfAbsent(key, soilList);
            }
            return Boolean.TRUE.equals(mSoilIsRegistered.invoke(soilList, block, meta));
        } catch (Throwable ignored) {
            return block == Blocks.farmland;
        }
    }

    /**
     * 识别任意 {@link ItemStack} 所代表的精确 CropsNH 作物 ID —— 同时支持
     * CropsNH 种子袋（{@code cropsnh:genericSeed}）与所有原版/模组替代种子！
     */
    public static String identifySeedCropId(ItemStack stack) {
        if (stack == null || stack.getItem() == null || stack.stackSize <= 0) return null;
        if (isSeedBag(stack)) {
            if (!stack.hasTagCompound()) return null;
            String id = stack.getTagCompound().getString("crop");
            return id.isEmpty() ? null : id;
        }
        if (!isAvailable()) return null;
        try {
            Object card = mCropRegGetByStack.invoke(cropRegistryInst, stack);
            if (card != null) {
                return String.valueOf(mCropGetId.invoke(card));
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * 从 CropsNH 种子袋 NBT 中读取三维属性 {@code (growth, gain, resistance)}；普通/替代种子返回默认值 {@code {1, 1, 1}}。
     */
    public static int[] readSeedStatsFromStack(ItemStack stack) {
        return readSeedStats(isSeedBag(stack) ? stack.getTagCompound() : null);
    }

    static int[] readSeedStats(net.minecraft.nbt.NBTTagCompound tag) {
        if (tag != null) {
            // CropsNH 种子属性 NBT 键名："gr"、"ga"、"re"（顶层或嵌套在 "stats" 子标签下）
            net.minecraft.nbt.NBTTagCompound st = tag.hasKey("stats") ? tag.getCompoundTag("stats") : tag;
            if (st.hasKey("gr") || st.hasKey("ga") || st.hasKey("re")) {
                int gr = st.hasKey("gr") ? st.getByte("gr") : 1;
                int ga = st.hasKey("ga") ? st.getByte("ga") : 1;
                int re = st.hasKey("re") ? st.getByte("re") : 1;
                return new int[]{CropBreeding.clampGrowth(gr), Math.max(1,Math.min(31,ga)), Math.max(1,Math.min(31,re))};
            }
            if (st.hasKey("growth") || st.hasKey("gain") || st.hasKey("resistance")) {
                int gr = st.hasKey("growth") ? st.getInteger("growth") : 1;
                int ga = st.hasKey("gain") ? st.getInteger("gain") : 1;
                int re = st.hasKey("resistance") ? st.getInteger("resistance") : 1;
                return new int[]{CropBreeding.clampGrowth(gr), Math.max(1,Math.min(31,ga)), Math.max(1,Math.min(31,re))};
            }
        }
        return new int[]{1, 1, 1};
    }

    /** 返回可直接种植在作物架上以长出 {@code cropId} 的全部原版/替代种子 {@link ItemKey}。 */
    public static List<ItemKey> getAlternateSeedKeys(String cropId) {
        if (!isAvailable() || cropId == null || cropId.isEmpty()) return Collections.emptyList();
        String key = CropsNhPlanner.normalizeId(cropId);
        CropsCacheSnapshot snap = getOrBuildCacheSnapshot();
        List<ItemKey> cached = snap.altSeedKeysCache.get(key);
        if (cached != null) return cached;
        Object card = findCropCard(cropId);
        if (card == null) return Collections.emptyList();
        List<ItemKey> out = new ArrayList<>();
        try {
            @SuppressWarnings("unchecked")
            Collection<ItemStack> alts = (Collection<ItemStack>) mCropGetAlternateSeeds.invoke(card);
            if (alts != null) {
                for (ItemStack st : alts) {
                    ItemKey k = ItemKeyAdapter.fromStack(st);
                    if (k != null) out.add(k);
                }
            }
        } catch (Throwable ignored) {}
        List<ItemKey> unmod = Collections.unmodifiableList(out);
        snap.altSeedKeysCache.putIfAbsent(key, unmod);
        return unmod;
    }

    /**
     * 扫描库存映射表（如 {@code StationRegistry.collectAvailableStock}），返回当前玩家背包或仓储中
     * 拥有对应替代种子或种子袋的全部规范 CropsNH 作物 ID。
     */
    public static Set<String> findObtainableCropIdsFromStock(Map<ItemKey, Integer> stock) {
        return countAvailableSeeds(stock).keySet();
    }

    /** 同一件物品只归入一个品种。种子袋按 NBT 识别，普通替代种按注册表识别。 */
    public static Map<String, Integer> countAvailableSeeds(Map<ItemKey, Integer> stock) {
        if (stock == null || stock.isEmpty()) return Collections.emptyMap();
        Map<String, Integer> out = new LinkedHashMap<>();
        Map<String, String> alternatives = isAvailable() ? getOrBuildCacheSnapshot().altSeedKeyToCropId : Map.of();
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            ItemKey key = e.getKey();
            if (key == null || e.getValue() == null || e.getValue() <= 0) continue;
            String id = alternatives.get(key.canonicalKey());
            if (key.registryId.contains("#seed=")) {
                var bag = com.rtsforeman.legacy.production.recipe.CropSeedKey.fromKey(key);
                id = bag == null ? null : bag.getString("crop");
            } else if (id == null && key.registryId.startsWith("cropsnh:")) {
                id = identifySeedCropId(ItemKeyAdapter.toStack(key));
            }
            if (id != null && !id.isEmpty()) out.merge(id, e.getValue(), (a,b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
        }
        return out;
    }

    /** 仅返回可以在作物架上进行的固定配方。 */
    public static List<CropsNhPlanner.CropMutationEdge> loadDeterministicMutations() {
        return getOrBuildCacheSnapshot().deterministicMutations;
    }

    private static List<CropsNhPlanner.CropMutationEdge> loadDeterministicMutationsUncached() {
        if (!isAvailable()) return Collections.emptyList();
        List<CropsNhPlanner.CropMutationEdge> out = new ArrayList<>();
        try {
            Collection<?> muts = (Collection<?>) mMutRegGetDeterministic.invoke(mutationRegistryInst);
            if (muts == null) return out;
            for (Object mut : muts) {
                if (mut == null) continue;
                // 跳过仅限机器配方的突变（无法在世界内的作物架上自然杂交产生！）
                if (isMachineOnlyMutation(mut)) continue;
                Object outCard = mMutGetOutput.invoke(mut);
                Collection<?> parents = (Collection<?>) mMutGetParents.invoke(mut);
                if (outCard == null || machineGrowthOnly(outCard) || parents == null || parents.size() < 2) continue;
                String outId = String.valueOf(mCropGetId.invoke(outCard));
                List<String> pIds = new ArrayList<>(parents.size());
                for (Object pc : parents) {
                    if (pc == null || !allowsParent(pc)) {
                        pIds.clear();
                        break;
                    }
                    pIds.add(String.valueOf(mCropGetId.invoke(pc)));
                }
                if (pIds.size() < 2) continue;
                List<ItemKey> subSoils = extractSubSoilKeys(mut, outCard);
                ItemKey prefSoil = extractPreferredNonFarmlandSoil(outCard);
                out.add(new CropsNhPlanner.CropMutationEdge(outId, pIds, false, "", subSoils, prefSoil));
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[CropsNhBridge] Failed loading deterministic mutations: {}", t.toString());
        }
        return out;
    }

    /** 从 GTNH 2.9.0 实时 {@code MutationRegistry} 加载全部 {@code IMutationPool} 突变池。 */
    public static List<CropsNhPlanner.MutationPoolDef> loadMutationPools() {
        return getOrBuildCacheSnapshot().mutationPools;
    }

    private static List<CropsNhPlanner.MutationPoolDef> loadMutationPoolsUncached() {
        if (!isAvailable()) return Collections.emptyList();
        List<CropsNhPlanner.MutationPoolDef> out = new ArrayList<>();
        try {
            Collection<?> pools = (Collection<?>) mMutRegGetPools.invoke(mutationRegistryInst);
            if (pools == null) return out;
            for (Object pool : pools) {
                if (pool == null) continue;
                String name = String.valueOf(mPoolGetName.invoke(pool));
                Collection<?> members = (Collection<?>) mPoolGetMembers.invoke(pool);
                if (members == null || members.size() < 2) continue;
                List<String> mIds = new ArrayList<>(members.size());
                for (Object mc : members) {
                    if (mc != null && allowsParent(mc)) mIds.add(String.valueOf(mCropGetId.invoke(mc)));
                }
                if (mIds.size() >= 2) {
                    out.add(new CropsNhPlanner.MutationPoolDef(name, mIds));
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[CropsNhBridge] Failed loading mutation pools: {}", t.toString());
        }
        return out;
    }

    /** 返回 {@code cropId} 在 {@code y - 2} 层所需的合法底块 {@link ItemKey} 列表；若无要求则返回空列表。 */
    public static List<ItemKey> getRequiredSubSoilsForCrop(String cropId) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty()) return Collections.emptyList();
        String key = CropsNhPlanner.normalizeId(cropId);
        CropsCacheSnapshot snap = getOrBuildCacheSnapshot();
        List<ItemKey> cached = snap.reqSubSoilsCache.get(key);
        if (cached != null) return cached;
        Object card = findCropCard(cropId);
        if (card == null) return Collections.emptyList();
        List<ItemKey> unmod = Collections.unmodifiableList(extractSubSoilKeys(null, card));
        snap.reqSubSoilsCache.putIfAbsent(key, unmod);
        return unmod;
    }

    /**
     * 返回同时满足产物作物 {@code outputCrop} 自身生长需求与对应确定性突变 {@code ICropMutation}
     * 杂交需求的合法 {@code y - 2} 底块 {@link ItemKey} 列表。
     */
    public static List<ItemKey> getRequiredSubSoilsForCropAndMutation(String outputCrop, List<String> parents) {
        Object card = findCropCard(outputCrop);
        Object mut = findMatchingDeterministicMutation(outputCrop, parents);
        if (mut == null) {
            return getRequiredSubSoilsForCrop(outputCrop);
        }
        return extractSubSoilKeys(mut, card);
    }

    private static List<Object> getCachedGrowthSubSoilReqs(String cropId) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty()) return Collections.emptyList();
        String key = CropsNhPlanner.normalizeId(cropId);
        CropsCacheSnapshot snap = getOrBuildCacheSnapshot();
        List<Object> cached = snap.growthSubSoilReqsCache.get(key);
        if (cached != null) return cached;
        Object card = findCropCard(cropId);
        List<Object> reqs = card != null ? Collections.unmodifiableList(collectSubSoilReqs(null, card)) : Collections.emptyList();
        snap.growthSubSoilReqsCache.putIfAbsent(key, reqs);
        return reqs;
    }

    /** 若 {@code cropId} 在 {@code y - 2} 层至少有一项 {@code SubSoilRequirement} 底块要求，则返回 true。 */
    public static boolean cropRequiresSubSoil(String cropId) {
        return !getCachedGrowthSubSoilReqs(cropId).isEmpty();
    }

    /**
     * GTNH 2.9.0 实时校验：若 {@code (x, y - 2, z)} 处的方块/TE 满足 {@code cropId} 生长需求中的
     * 每一项 {@code SubSoilRequirement}，则返回 true（无底块要求时直接返回 true）。
     */
    public static boolean isSubSoilValidForCrop(String cropId, Block block, int meta, TileEntity te) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty()) return true;
        List<Object> reqs = getCachedGrowthSubSoilReqs(cropId);
        if (reqs.isEmpty()) return true;
        return checkAllSubSoilReqs(reqs, block, meta, te);
    }

    /**
     * GTNH 2.9.0 实时校验：若 {@code (x, y - 2, z)} 处的方块/TE 同时满足匹配确定性突变的杂交条件
     * 与产物作物 {@code outputCrop} 生长需求中的全部 {@code SubSoilRequirement}，则返回 true。
     */
    public static boolean isSubSoilValidForMutation(String outputCrop, List<String> parents,
                                                    Block block, int meta, TileEntity te) {
        if (!isAvailable() || outputCrop == null || outputCrop.trim().isEmpty()) return true;
        Object mut = findMatchingDeterministicMutation(outputCrop, parents);
        if (mut == null) {
            return isSubSoilValidForCrop(outputCrop, block, meta, te);
        }
        Object card = findCropCard(outputCrop);
        return checkAllSubSoilReqs(collectSubSoilReqs(mut, card), block, meta, te);
    }

    /** 返回 {@code cropId} 的生长光照范围约束 {@code {minLight, maxLight}}（默认为 {@code {0, 15}}）。 */
    public static int[] getLightRangeForCrop(String cropId) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty() || mCropGetGrowthReqs == null) {
            return new int[]{0, 15};
        }
        String key = CropsNhPlanner.normalizeId(cropId);
        CropsCacheSnapshot snap = getOrBuildCacheSnapshot();
        int[] cached = snap.lightRangeCache.get(key);
        if (cached != null) return cached;
        int minL = 0;
        int maxL = 15;
        Object card = findCropCard(cropId);
        if (card != null) {
            try {
                Collection<?> reqs = (Collection<?>) mCropGetGrowthReqs.invoke(card);
                if (reqs != null) {
                    for (Object r : reqs) {
                        if (r == null) continue;
                        if (clsMinLightReq != null && clsMinLightReq.isInstance(r) && fMinLightLevel != null) {
                            minL = Math.max(minL, fMinLightLevel.getInt(r));
                        }
                        if (clsMaxLightReq != null && clsMaxLightReq.isInstance(r) && fMaxLightLevel != null) {
                            maxL = Math.min(maxL, fMaxLightLevel.getInt(r));
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        int[] res = new int[]{minL, maxL};
        snap.lightRangeCache.putIfAbsent(key, res);
        return res;
    }

    /** 返回 {@code cropId} 所接受的全部候选 {@code y - 1} {@link CropsFarmBuilderPlanner.SoilSpec} 列表。 */
    public static List<CropsFarmBuilderPlanner.SoilSpec> getAllCandidateSoilsForCrop(String cropId) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty()
                || mCropGetSoilTypes == null || mSoilIsRegistered == null) {
            return Collections.singletonList(CropsFarmBuilderPlanner.SoilSpec.FARMLAND);
        }
        String key = CropsNhPlanner.normalizeId(cropId);
        CropsCacheSnapshot snap = getOrBuildCacheSnapshot();
        List<CropsFarmBuilderPlanner.SoilSpec> cached = snap.candidateSoilsCache.get(key);
        if (cached != null) return cached;
        List<CropsFarmBuilderPlanner.SoilSpec> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try {
            Object card = findCropCard(cropId);
            if (card == null) {
                return Collections.singletonList(CropsFarmBuilderPlanner.SoilSpec.FARMLAND);
            }
            Object soilList = snap.soilListCache.get(key);
            if (soilList == null) {
                soilList = mCropGetSoilTypes.invoke(card);
                if (soilList != null) snap.soilListCache.putIfAbsent(key, soilList);
            }
            if (soilList == null) {
                return Collections.singletonList(CropsFarmBuilderPlanner.SoilSpec.FARMLAND);
            }
            if (Boolean.TRUE.equals(mSoilIsRegistered.invoke(soilList, Blocks.farmland, 0))) {
                out.add(CropsFarmBuilderPlanner.SoilSpec.FARMLAND);
                seen.add("FARMLAND");
            }
            if (Boolean.TRUE.equals(mSoilIsRegistered.invoke(soilList, Blocks.dirt, 0))) {
                out.add(CropsFarmBuilderPlanner.SoilSpec.DIRT);
                seen.add("minecraft:dirt@0");
            }
            if (mSoilGetNeiList != null) {
                Object streamObj = mSoilGetNeiList.invoke(soilList);
                if (streamObj instanceof java.util.stream.Stream) {
                    java.util.List<?> stacks = (java.util.List<?>) ((java.util.stream.Stream<?>) streamObj)
                            .collect(java.util.stream.Collectors.toList());
                    for (Object o : stacks) {
                        if (!(o instanceof ItemStack)) continue;
                        ItemStack st = (ItemStack) o;
                        if (!(st.getItem() instanceof net.minecraft.item.ItemBlock)) continue;
                        Block blk = Block.getBlockFromItem(st.getItem());
                        if (blk == null || blk == Blocks.air || blk == Blocks.farmland || blk == Blocks.dirt || blk == Blocks.grass) {
                            continue;
                        }
                        ItemKey k = normalizeBlockItemKey(st);
                        if (k != null && seen.add(k.canonicalKey())) {
                            out.add(CropsFarmBuilderPlanner.SoilSpec.custom(k));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (out.isEmpty()) out.add(CropsFarmBuilderPlanner.SoilSpec.FARMLAND);
        List<CropsFarmBuilderPlanner.SoilSpec> unmod = Collections.unmodifiableList(out);
        snap.candidateSoilsCache.putIfAbsent(key, unmod);
        return unmod;
    }

    /**
     * 双层（{@code y - 1} 土壤 + {@code y - 2} 底块）杂交位环境精准狙击方案！
     *
     * <p>在 GTNH 2.9.0 CropsNH（{@code TileEntityCropSticks.attemptBreeding}）机制下，任何随机突变检定
     * 若抽中的作物不满足 {@code isValidSoilForCrop}（{@code y - 1} 土壤）或 {@code wouldCropBeAbleToGrow}
     * （{@code y - 2} {@code SubSoilRequirement} 底块 + 光照），本次检定会直接干净失败且【不会消耗双层杂交架】！
     * 因此通过挑选既能放行 {@code targetCrop}、又能最大限度拒斥竞争突变池成员及亲本克隆的精确 {@code (y - 1, y - 2)}
     * 组合，即可将随机突变池死死锁定在目标作物上！</p>
     */
    public static final class CrossSlotSnipePlan {
        public final CropsFarmBuilderPlanner.SoilSpec crossSoil;
        public final ItemKey crossSubSoil;
        public final boolean crossRequiresSubSoil;
        public final List<ItemKey> validCrossSubSoils;
        public final List<String> survivingPoolCompetitors;
        public final int totalPoolCompetitors;
        public final int blockedPoolCompetitors;
        public final int blockedParents;
        public final int totalParents;
        public final int minLight;
        public final int maxLight;
        public final String summary;

        public CrossSlotSnipePlan(CropsFarmBuilderPlanner.SoilSpec crossSoil,
                                  ItemKey crossSubSoil,
                                  boolean crossRequiresSubSoil,
                                  List<ItemKey> validCrossSubSoils,
                                  List<String> survivingPoolCompetitors,
                                  int totalPoolCompetitors,
                                  int blockedPoolCompetitors,
                                  int blockedParents,
                                  int totalParents,
                                  int minLight,
                                  int maxLight,
                                  String summary) {
            this.crossSoil = crossSoil != null ? crossSoil : CropsFarmBuilderPlanner.SoilSpec.FARMLAND;
            this.crossSubSoil = crossSubSoil;
            this.crossRequiresSubSoil = crossRequiresSubSoil;
            this.validCrossSubSoils = Collections.unmodifiableList(new ArrayList<>(validCrossSubSoils));
            this.survivingPoolCompetitors = Collections.unmodifiableList(new ArrayList<>(survivingPoolCompetitors));
            this.totalPoolCompetitors = totalPoolCompetitors;
            this.blockedPoolCompetitors = blockedPoolCompetitors;
            this.blockedParents = blockedParents;
            this.totalParents = totalParents;
            this.minLight = minLight;
            this.maxLight = maxLight;
            this.summary = summary != null ? summary : "";
        }
    }

    /**
     * 计算由 {@code parents} 杂交培育 {@code targetCrop} 时的最优杂交位 {@code (y - 1 土壤, y - 2 底块)} 配置：
     * 在严格满足 {@code targetCrop} 自身土壤与底块需求的前提下，最大化排除竞争突变池作物与亲本克隆。
     */
    public static CrossSlotSnipePlan computeOptimalCrossSlotPlan(String targetCrop,
                                                                 List<String> parents,
                                                                 boolean isPoolMutation,
                                                                 String poolName,
                                                                 Map<ItemKey, Integer> availableStock) {
        List<CropsFarmBuilderPlanner.SoilSpec> soilCandidates = getAllCandidateSoilsForCrop(targetCrop);
        List<ItemKey> reqSubSoils = isPoolMutation ? getRequiredSubSoilsForCrop(targetCrop)
                : getRequiredSubSoilsForCropAndMutation(targetCrop, parents);
        boolean requiresSub = needsSubSoil(targetCrop, isPoolMutation ? Collections.emptyList() : parents);
        ItemKey chosenSubSoil = null;
        if (!reqSubSoils.isEmpty()) {
            if (availableStock != null) {
                // 第 1 轮：优先挑选库存数量 >= 4 的底块（足够铺满整个 3x3 农田的全部杂交位！）
                for (ItemKey cand : reqSubSoils) {
                    if (countStockForKey(availableStock, cand) >= 4) {
                        chosenSubSoil = cand;
                        break;
                    }
                }
                // 第 2 轮：回退挑选库存数量 >= 1 的任意合法底块
                if (chosenSubSoil == null) {
                    for (ItemKey cand : reqSubSoils) {
                        if (countStockForKey(availableStock, cand) > 0) {
                            chosenSubSoil = cand;
                            break;
                        }
                    }
                }
            }
            if (chosenSubSoil == null) {
                chosenSubSoil = reqSubSoils.get(0);
            }
        }
        // 用于 y - 2 模拟判定的代表方块：若有选定底块则用 chosenSubSoil，否则用普通石头 Blocks.stone（可天然屏蔽需要矿石底块的竞争作物！）
        Block simSubBlock = Blocks.stone;
        int simSubMeta = 0;
        if (chosenSubSoil != null) {
            ItemStack subSt = ItemKeyAdapter.toStack(chosenSubSoil);
            if (subSt != null && subSt.getItem() != null) {
                Block b = Block.getBlockFromItem(subSt.getItem());
                if (b != null && b != Blocks.air) {
                    simSubBlock = b;
                    simSubMeta = Math.max(0, chosenSubSoil.meta);
                }
            }
        }

        // 收集双亲共同所属任意 IMutationPool 中的全部竞争作物（应对突变池育种或意外落入突变池检定）
        Set<String> competitors = new LinkedHashSet<>();
        if (parents != null && parents.size() >= 2) {
            List<CropsNhPlanner.MutationPoolDef> pools = loadMutationPools();
            for (CropsNhPlanner.MutationPoolDef pool : pools) {
                if (pool == null) continue;
                int matchedParents = 0;
                for (String p : parents) {
                    for (String m : pool.members) {
                        if (CropsNhPlanner.cropIdMatches(p, m)) {
                            matchedParents++;
                            break;
                        }
                    }
                }
                if (matchedParents >= 2 || (isPoolMutation && poolName != null && poolName.equals(pool.poolName))) {
                    for (String m : pool.members) {
                        if (!CropsNhPlanner.cropIdMatches(m, targetCrop)) {
                            competitors.add(m);
                        }
                    }
                }
            }
        }

        CropsFarmBuilderPlanner.SoilSpec bestSoil = soilCandidates.get(0);
        int bestScore = Integer.MAX_VALUE;
        int bestBlockedComp = 0;
        int bestBlockedParents = 0;
        List<String> bestSurviving = Collections.emptyList();

        for (CropsFarmBuilderPlanner.SoilSpec cand : soilCandidates) {
            Block simSoilBlk;
            int simSoilMeta = 0;
            if (cand.needsHoe) {
                simSoilBlk = Blocks.farmland;
            } else if (cand.isDirtBased()) {
                simSoilBlk = Blocks.dirt;
            } else {
                ItemStack st = ItemKeyAdapter.toStack(cand.soilBlock);
                Block b = (st != null && st.getItem() != null) ? Block.getBlockFromItem(st.getItem()) : null;
                if (b == null || b == Blocks.air) continue;
                simSoilBlk = b;
                simSoilMeta = Math.max(0, cand.soilBlock.meta);
            }

            if (!isSoilBlockValidForCrop(targetCrop, simSoilBlk, simSoilMeta)) continue;
            int availCount = (cand.needsHoe || cand.isDirtBased())
                    ? 64
                    : (availableStock != null ? countStockForKey(availableStock, cand.soilBlock) : 0);
            // 已有合法的普通土壤时，不能为减少随机副产物而强制消耗缺货的特殊土壤。
            if (availableStock != null && availCount <= 0) continue;
            int stockPenalty = availCount >= 4 ? 4 - Math.min(availCount, 64) / 16 : 5;
            if (!cand.needsHoe && !cand.isDirtBased() && cand.soilBlock != null && availCount >= 4) {
                String reg = cand.soilBlock.registryId;
                if ("minecraft:cobblestone".equals(reg) || "minecraft:stone".equals(reg)) {
                    stockPenalty -= 3; // 库存充足时优先选用普通圆石/石头，而非苔石！
                }
            }

            int blockedParents = 0;
            int totalParents = parents != null ? parents.size() : 0;
            if (parents != null) {
                for (String p : parents) {
                    boolean soilOk = isSoilBlockValidForCrop(p, simSoilBlk, simSoilMeta);
                    boolean subOk = isSubSoilValidForCrop(p, simSubBlock, simSubMeta, null);
                    if (!soilOk || !subOk) blockedParents++;
                }
            }

            List<String> surviving = new ArrayList<>();
            int blockedComp = 0;
            for (String comp : competitors) {
                boolean soilOk = isSoilBlockValidForCrop(comp, simSoilBlk, simSoilMeta);
                boolean subOk = isSubSoilValidForCrop(comp, simSubBlock, simSubMeta, null);
                if (soilOk && subOk) {
                    surviving.add(comp);
                } else {
                    blockedComp++;
                }
            }

            // 最小化存活的竞争作物数与亲本克隆数；强烈优先玩家库存 >= 4 个的方块！
            int contamination = surviving.size() * 40 + (totalParents - blockedParents) * 60 + stockPenalty;
            if (contamination < bestScore) {
                bestScore = contamination;
                bestSoil = cand;
                bestBlockedComp = blockedComp;
                bestBlockedParents = blockedParents;
                bestSurviving = surviving;
            }
        }

        int[] light = getLightRangeForCrop(targetCrop);
        int totalParents = parents != null ? parents.size() : 0;
        StringBuilder sb = new StringBuilder();
        sb.append("y-1=").append(bestSoil);
        if (requiresSub && chosenSubSoil != null) {
            sb.append(", y-2=").append(chosenSubSoil.displayName);
        } else {
            sb.append(RtsI18n.zhEn(", y-2=普通方块(排除矿石作物)", ", y-2=Plain block (blocks ore crops)"));
        }
        if (!competitors.isEmpty()) {
            sb.append(RtsI18n.zhEn(" [屏蔽杂交池干扰 ", " [Pool filter "))
                    .append(bestBlockedComp).append("/").append(competitors.size());
            sb.append("]");
        }
        if (totalParents > 0 && bestBlockedParents > 0) {
            sb.append(RtsI18n.zhEn(" [屏蔽亲本克隆 ", " [Parent clone block "))
                    .append(bestBlockedParents).append("/").append(totalParents).append("]");
        }
        if (light[0] > 0 || light[1] < 15) {
            sb.append(RtsI18n.zhEn(" [光照 ", " [Light ")).append(light[0]).append("..").append(light[1]).append("]");
        }
        return new CrossSlotSnipePlan(
                bestSoil, chosenSubSoil, requiresSub, reqSubSoils,
                bestSurviving, competitors.size(), bestBlockedComp,
                bestBlockedParents, totalParents, light[0], light[1], sb.toString());
    }

    /**
     * 智能突变池双亲选择器：避开会触发确定性突变的双亲组合，并优先挑选自身土壤/底块与目标杂交位环境
     * 不兼容的亲本对（使亲本克隆在杂交位上直接检定失败，绝不长出杂苗污染双层杂交架！）。
     */
    public static List<String> chooseBestPoolParents(String targetCrop,
                                                     CropsNhPlanner.MutationPoolDef pool,
                                                     List<String> knownMembers,
                                                     List<CropsNhPlanner.CropMutationEdge> deterministicMutations,
                                                     Map<ItemKey, Integer> availableStock) {
        if (knownMembers == null || knownMembers.isEmpty()) return Collections.emptyList();
        Set<String> detPairs = CropsNhPlanner.fixedPairs(deterministicMutations);
        Map<String,Integer> seedCounts = new LinkedHashMap<>();
        countAvailableSeeds(availableStock).forEach((id,n) -> seedCounts.merge(CropsNhPlanner.normalizeId(id),n,Math::max));
        int lim = Math.min(knownMembers.size(), 12);
        List<String> bestPair = null;
        int bestPenalty = Integer.MAX_VALUE;
        for (int i = 0; i < lim; i++) {
            for (int j = i; j < lim; j++) {
                String p1 = knownMembers.get(i);
                String p2 = knownMembers.get(j);
                // 严格排除库存中缺少所需 y-1 土壤或 y-2 底块的不可生长亲本！
                if (availableStock != null
                        && (!canGrowCropWithStock(p1, availableStock) || !canGrowCropWithStock(p2, availableStock))) {
                    continue;
                }
                if (detPairs.contains(CropsNhPlanner.pairKey(p1,p2))) continue;
                int penalty = 0;
                if (i == j) penalty += 5; // 条件相同优先两种不同亲本。
                // 优先选择自身不需要稀有 y-2 底块的亲本（易于大量种植！）
                if (cropRequiresSubSoil(p1)) penalty += 20;
                if (cropRequiresSubSoil(p2)) penalty += 20;
                // 优先选择可用种子数 >= 2 的亲本（可直接填满棋盘格双亲位！）
                if (availableStock != null) {
                    if (seedCounts.getOrDefault(CropsNhPlanner.normalizeId(p1),0) < 2) penalty += 15;
                    if (seedCounts.getOrDefault(CropsNhPlanner.normalizeId(p2),0) < 2) penalty += 15;
                }
                List<String> pair = new ArrayList<>(2);
                pair.add(p1);
                pair.add(p2);
                CrossSlotSnipePlan snipe = computeOptimalCrossSlotPlan(
                        targetCrop, pair, true, pool != null ? pool.poolName : "", availableStock);
                // 存活竞争者越少 + 被环境屏蔽的亲本越多 = 杂交位狙击越干净精准！
                penalty += snipe.survivingPoolCompetitors.size() * 5 + (2 - snipe.blockedParents) * 8;
                if (penalty < bestPenalty) {
                    bestPenalty = penalty;
                    bestPair = pair;
                }
            }
        }
        return bestPair != null ? bestPair : Collections.emptyList();
    }

    private static Object findMatchingDeterministicMutation(String outputCrop, List<String> parents) {
        if (!isAvailable() || outputCrop == null || outputCrop.trim().isEmpty()
                || parents == null || parents.size() < 2) return null;
        try {
            List<Object> muts = getOrBuildCacheSnapshot().rawDeterministicByOutNorm.get(CropsNhPlanner.normalizeId(outputCrop));
            if (muts == null || muts.isEmpty()) return null;
            for (Object mut : muts) {
                if (mut == null) continue;
                Collection<?> mp = (Collection<?>) mMutGetParents.invoke(mut);
                if (mp != null && mp.size() == parents.size()) {
                    List<String> actual = new ArrayList<>(mp.size());
                    for (Object pc : mp) {
                        if (pc != null) actual.add(CropsNhPlanner.normalizeId(String.valueOf(mCropGetId.invoke(pc))));
                    }
                    List<String> want = new ArrayList<>(parents.size());
                    for (String p : parents) want.add(CropsNhPlanner.normalizeId(p));
                    Collections.sort(actual);
                    Collections.sort(want);
                    if (actual.equals(want)) return mut;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    static boolean needsSubSoil(String id, List<String> parents) {
        if (cropRequiresSubSoil(id)) return true;
        if (parents == null || parents.size() < 2) return false;
        Object mut = findMatchingDeterministicMutation(id, parents);
        return mut != null && !collectSubSoilReqs(mut, null).isEmpty();
    }

    /** NEI 展示的是候选并集，真正放置前要同时通过生长条件和固定杂交条件。 */
    static boolean acceptsSubSoil(String id, List<String> parents, ItemKey candidate) {
        if (candidate == null) return false;
        Object mut = parents == null || parents.size() < 2 ? null : findMatchingDeterministicMutation(id, parents);
        List<Object> requirements = mut == null ? getCachedGrowthSubSoilReqs(id)
                : collectSubSoilReqs(mut, findCropCard(id));
        return acceptsAll(requirements, candidate);
    }

    private static boolean acceptsAll(List<Object> requirements, ItemKey key) {
        if (requirements.isEmpty()) return true;
        ItemStack st = ItemKeyAdapter.toStack(key);
        if (st == null || st.getItem() == null) return false;
        try {
            if (mValidSubSoilStack == null) {
                return checkAllSubSoilReqs(requirements, Block.getBlockFromItem(st.getItem()), key.meta, null);
            }
            for (Object r : requirements) {
                if (!Boolean.TRUE.equals(mValidSubSoilStack.invoke(r, st))) return false;
            }
            return true;
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private static List<Object> collectSubSoilReqs(Object mut, Object card) {
        if (clsSubSoilRequirement == null) return Collections.emptyList();
        List<Object> out = new ArrayList<>();
        try {
            if (mut != null && mMutGetRequirements != null) {
                Collection<?> reqs = (Collection<?>) mMutGetRequirements.invoke(mut);
                if (reqs != null) {
                    for (Object r : reqs) {
                        if (clsSubSoilRequirement.isInstance(r)) out.add(r);
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            if (card != null && mCropGetGrowthReqs != null) {
                Collection<?> reqs = (Collection<?>) mCropGetGrowthReqs.invoke(card);
                if (reqs != null) {
                    for (Object r : reqs) {
                        if (clsSubSoilRequirement.isInstance(r)) out.add(r);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static boolean checkAllSubSoilReqs(List<Object> reqs, Block block, int meta, TileEntity te) {
        if (reqs == null || reqs.isEmpty()) return true;
        if (block == null || block == Blocks.air || mSubSoilCanGrowBlock == null) return false;
        try {
            for (Object r : reqs) {
                if (!Boolean.TRUE.equals(mSubSoilCanGrowBlock.invoke(r, block, meta, te))) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int countStockForKey(Map<ItemKey, Integer> stock, ItemKey target) {
        if (stock == null || target == null) return 0;
        // 土壤和底块按注册名与元数据索引。通配查询才需要枚举所有损伤值。
        if (target.meta != ItemKey.WILDCARD_META) {
            int count = Math.max(0,stock.getOrDefault(target,0));
            return count + Math.max(0,stock.getOrDefault(ItemKey.of(target.registryId,ItemKey.WILDCARD_META),0));
        }
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getKey() != null && e.getKey().matches(target) && e.getValue() != null) {
                sum += Math.max(0, e.getValue());
            }
        }
        return sum;
    }

    private static boolean isMachineOnlyMutation(Object mut) {
        if (clsMachineOnlyBreeding == null || mMutGetRequirements == null) return false;
        try {
            Collection<?> reqs = (Collection<?>) mMutGetRequirements.invoke(mut);
            if (reqs != null) {
                for (Object r : reqs) {
                    if (clsMachineOnlyBreeding.isInstance(r)) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    @SuppressWarnings("unchecked")
    private static List<ItemKey> extractSubSoilKeys(Object mut, Object card) {
        List<ItemKey> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try {
            if (mut != null && mMutGetSubSoilsForNei != null)
                addBlockKeys((List<ItemStack>) mMutGetSubSoilsForNei.invoke(mut, false), out, seen);
            if (card != null && mCropGetSubSoilsForNei != null)
                addBlockKeys((List<ItemStack>) mCropGetSubSoilsForNei.invoke(card, false), out, seen);
        } catch (ReflectiveOperationException ignored) {}
        List<Object> reqs = collectSubSoilReqs(mut, card);
        if (!reqs.isEmpty()) out.removeIf(key -> !acceptsAll(reqs, key));
        return out;
    }

    private static ItemKey extractPreferredNonFarmlandSoil(Object card) {
        if (card == null || mCropGetSoilsForNei == null) return null;
        try {
            List<ItemStack> soils = (List<ItemStack>) mCropGetSoilsForNei.invoke(card, false);
            if (soils == null || soils.isEmpty()) return null;
            // 若支持标准耕地则返回 null（直接使用标准湿润耕地）
            for (ItemStack st : soils) {
                if (st == null || st.getItem() == null) continue;
                Block b = Block.getBlockFromItem(st.getItem());
                if (b == Blocks.farmland || b == Blocks.dirt || b == Blocks.grass) {
                    return null;
                }
            }
            for (ItemStack st : soils) {
                ItemKey k = normalizeBlockItemKey(st);
                if (k != null) return k;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void addBlockKeys(List<ItemStack> stacks, List<ItemKey> out, Set<String> seen) {
        if (stacks == null) return;
        for (ItemStack st : stacks) {
            if (st == null || st.getItem() == null) continue;
            Block b = Block.getBlockFromItem(st.getItem());
            if (b == null || b == Blocks.air) continue;
            ItemKey k = normalizeBlockItemKey(st);
            if (k != null && seen.add(k.canonicalKey())) {
                out.add(k);
            }
        }
    }

    /**
     * 通过将通配符/负数损伤值归一化为 {@code 0}，把方块 {@link ItemStack}（如 NEI 的通配符 {@code minecraft:stone@32767}）
     * 转换为具体可放置、可提取的 {@link ItemKey}。
     */
    private static ItemKey normalizeBlockItemKey(ItemStack st) {
        if (st == null || st.getItem() == null) return null;
        ItemStack norm = st;
        if (st.getItemDamage() == net.minecraftforge.oredict.OreDictionary.WILDCARD_VALUE
                || st.getItemDamage() < 0) {
            norm = new ItemStack(st.getItem(), 1, 0);
        }
        return ItemKeyAdapter.fromStack(norm);
    }
}
