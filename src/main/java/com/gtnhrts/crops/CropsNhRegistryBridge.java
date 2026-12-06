package com.gtnhrts.crops;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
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
 * Pure-client soft-reflection bridge for GTNH 2.9.0's {@code CropsNH} ({@code cropsnh-2.0.140.jar}).
 *
 * <p>Provides live read-only access to:
 * <ul>
 *   <li>All world-breedable deterministic mutations (2-, 3-, and 4-parent) with their required sub-soils;</li>
 *   <li>All {@code IMutationPool} pool mutations (cross any 2 distinct members of a pool);</li>
 *   <li>{@code CropRegistry} seed identification for BOTH CropsNH Seed Bags and ALL vanilla/mod alternate seeds;</li>
 *   <li>Required soils ({@code getSoilsForNEI}) and under-soil blocks ({@code getSubSoilsForNEI});</li>
 *   <li>Seed Bag stats ({@code Growth/Gain/Resistance}) and CropsNH Spade detection.</li>
 * </ul>
 * Uses strictly client-side registries and TileEntity snapshots (zero server world peeks).</p>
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
    private static Method mCropGetSoilsForNei;
    private static Method mCropGetSubSoilsForNei;

    private static Method mSoilIsRegistered;
    private static Method mSoilGetNeiList;
    private static Method mSubSoilCanGrowBlock;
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
    private static Method mTileCanCross;
    private static Method mTileGetSeed;
    private static Method mTileGetFertilizerStorage;
    private static Method mTileIsSick;

    private static Method mSeedGetCrop;
    private static Method mSeedGetStats;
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
                    mTileCanCross = clsICropStickTile.getMethod("canCross");
                } catch (Throwable ignored) {}
                try {
                    mTileGetFertilizerStorage = clsICropStickTile.getMethod("getFertilizerStorage");
                    mTileIsSick = clsICropStickTile.getMethod("isSick");
                } catch (Throwable ignored) {}

                Class<?> clsSeedData = Class.forName("com.gtnewhorizon.cropsnh.api.ISeedData");
                mSeedGetCrop = clsSeedData.getMethod("getCrop");
                mSeedGetStats = clsSeedData.getMethod("getStats");

                Class<?> clsSeedStats = Class.forName("com.gtnewhorizon.cropsnh.api.ISeedStats");
                mStatGrowth = clsSeedStats.getMethod("getGrowth");
                mStatGain = clsSeedStats.getMethod("getGain");
                mStatResistance = clsSeedStats.getMethod("getResistance");

                Class<?> clsCropCard = Class.forName("com.gtnewhorizon.cropsnh.api.ICropCard");
                mCropGetId = clsCropCard.getMethod("getId");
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

    /** Returns true if {@code stack} is a registered CropsNH fertilizer (e.g. CropsNH Fertilizer, Forestry Compost, Bone Meal). */
    public static boolean isFertilizer(ItemStack stack) {
        return getFertilizerPotency(stack) > 0;
    }

    /** Returns CropsNH fertilizer potency per right-click (e.g. cropsnh:fertilizer=100, Forestry=50/25, BoneMeal=5), or 0. */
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

    /** Returns CropsNH fertilizer max storage cap (e.g. BoneMeal=30, cropsnh:fertilizer=100). */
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
     * Returns true if {@code cropId} can actually be planted and grown using {@code availableStock}:
     * both its {@code y - 1} soil AND any required {@code y - 2} sub-soil exist in stock (prevents picking
     * ungrowable parents like Shimmerleaf when the player owns 0 Quicksilver Blocks!).
     */
    public static boolean canGrowCropWithStock(String cropId, Map<ItemKey, Integer> availableStock) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty()) return true;
        List<CropsFarmBuilderPlanner.SoilSpec> soils = getAllCandidateSoilsForCrop(cropId);
        boolean hasSoil = false;
        for (CropsFarmBuilderPlanner.SoilSpec s : soils) {
            if (s.needsHoe || s.isDirtBased()
                    || (availableStock != null && countStockForKey(availableStock, s.soilBlock) >= 2)) {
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
                    if (countStockForKey(availableStock, sk) >= 2) {
                        hasSub = true;
                        break;
                    }
                }
            }
            if (!hasSub) return false;
        }
        return true;
    }

    /** Returns true if {@code stack} is CropsNH's Plant Cure item ({@code cropsnh:plantCure}). */
    public static boolean isPlantCure(ItemStack stack) {
        init();
        if (stack == null || stack.getItem() == null) return false;
        if (clsItemPlantCure != null && clsItemPlantCure.isInstance(stack.getItem())) return true;
        String unloc = String.valueOf(stack.getItem().getUnlocalizedName(stack)).toLowerCase(Locale.ROOT);
        return unloc.contains("cropsnh") && unloc.contains("plantcure");
    }

    /** Returns the CropsNH tier of {@code cropId} (1..16, or 1 if unknown). */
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
     * Picks the best available {@code y - 1} {@link CropsFarmBuilderPlanner.SoilSpec} for {@code cropId},
     * preferring custom soils the player actually owns {@code >= 4} of (e.g. Cobblestone/Stone over Mossy Cobble).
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
            int score = (cnt >= 4 ? 1000 : 0) + Math.min(cnt, 256);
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

    /** Reads full plot state including live {@code canBreed} / {@code canCross} thresholds. */
    public static CropsNhPlanner.CropPlotState readPlotState(com.gtnhrts.baritone.api.BlockPos3 pos, TileEntity te) {
        if (!isCropStickTile(te)) return null;
        try {
            boolean weed = Boolean.TRUE.equals(mTileHasWeed.invoke(te));
            boolean cross = Boolean.TRUE.equals(mTileIsCrossCrop.invoke(te));
            boolean hasCrop = Boolean.TRUE.equals(mTileHasCrop.invoke(te));
            boolean mature = Boolean.TRUE.equals(mTileIsMature.invoke(te));
            boolean canBreed = mature;
            if (hasCrop && !weed && mTileCanBreed != null) {
                try {
                    canBreed = mature || Boolean.TRUE.equals(mTileCanBreed.invoke(te));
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
                    fertStorage, sick);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Resolves a user-entered crop ID (e.g. "wheat", "bonsaioak", "cropsnh:ferru") to its exact canonical
     * CropsNH {@code ICropCard.getId()}, or returns the original string if not found.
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

    /** Lists all registered CropsNH crop IDs (useful for UI crop selectors). */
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

    /** Lightweight catalog descriptor of any live registered CropsNH crop card. */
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

                        // Cache alternate seeds -> cropId in the same pass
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
            com.gtnhrts.core.ClientWarmupManager.logPerf("crops_registry_cache", elapsed,
                    "crops=" + records.size() + ", mutations=" + detMuts.size() + ", pools=" + pools.size());
            return snap;
        }
    }

    /** Returns EVERY live registered CropsNH crop card (localized name, tier, category, soil &amp; subsoil hints). */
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
     * Resolves the exact soil block / tilling requirement for any CropsNH crop (all 19 CropsNH soil types:
     * {@code farmland}, {@code dirtGrass} for vanilla flowers &amp; bonsai, {@code sand}, {@code soulsand},
     * {@code mycelium}, {@code netherrack}, {@code stone}, {@code gravel}, {@code end}, etc.).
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

    /** Returns true if {@code (block, meta)} is registered as a valid soil for {@code cropId} in CropsNH. */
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
     * Identifies the exact CropsNH crop ID represented by ANY {@link ItemStack} — works for BOTH
     * CropsNH Seed Bags ({@code cropsnh:genericSeed}) AND ALL Vanilla/Mod alternate seeds!
     */
    public static String identifySeedCropId(ItemStack stack) {
        if (!isAvailable() || stack == null || stack.getItem() == null || stack.stackSize <= 0) return null;
        try {
            Object card = mCropRegGetByStack.invoke(cropRegistryInst, stack);
            if (card != null) {
                return String.valueOf(mCropGetId.invoke(card));
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * Reads (growth, gain, resistance) from a CropsNH Seed Bag NBT; returns {@code {1, 1, 1}} for alternate/plain seeds.
     */
    public static int[] readSeedStatsFromStack(ItemStack stack) {
        if (stack != null && stack.hasTagCompound()) {
            net.minecraft.nbt.NBTTagCompound tag = stack.getTagCompound();
            // CropsNH SeedStats NBT keys: "gr", "ga", "re" (or nested under "stats")
            net.minecraft.nbt.NBTTagCompound st = tag.hasKey("stats") ? tag.getCompoundTag("stats") : tag;
            if (st.hasKey("gr") || st.hasKey("ga") || st.hasKey("re")) {
                int gr = st.hasKey("gr") ? st.getByte("gr") : 1;
                int ga = st.hasKey("ga") ? st.getByte("ga") : 1;
                int re = st.hasKey("re") ? st.getByte("re") : 1;
                return new int[]{Math.max(1, gr), Math.max(1, ga), Math.max(0, re)};
            }
            if (st.hasKey("growth") || st.hasKey("gain") || st.hasKey("resistance")) {
                int gr = st.hasKey("growth") ? st.getInteger("growth") : 1;
                int ga = st.hasKey("gain") ? st.getInteger("gain") : 1;
                int re = st.hasKey("resistance") ? st.getInteger("resistance") : 1;
                return new int[]{Math.max(1, gr), Math.max(1, ga), Math.max(0, re)};
            }
        }
        return new int[]{1, 1, 1};
    }

    /** Returns all alternate/vanilla seed {@link ItemKey}s that can plant {@code cropId} directly on Crop Sticks. */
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
     * Scans a stock map (e.g. {@code StationRegistry.collectAvailableStock}) and returns all canonical CropsNH crop IDs
     * whose alternate seed or Seed Bag is currently available in inventory/storage.
     */
    public static Set<String> findObtainableCropIdsFromStock(Map<ItemKey, Integer> stock) {
        if (!isAvailable() || stock == null || stock.isEmpty()) return Collections.emptySet();
        Set<String> out = new LinkedHashSet<>();
        Map<String, String> altKeyToCrop = getOrBuildCacheSnapshot().altSeedKeyToCropId;

        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            String cid = altKeyToCrop.get(e.getKey().canonicalKey());
            if (cid != null) {
                out.add(cid);
                continue;
            }
            // Also check CropsNH generic seed stacks with NBT
            if (e.getKey().registryId.toLowerCase(Locale.ROOT).contains("cropsnh")) {
                ItemStack st = ItemKeyAdapter.toStack(e.getKey());
                String identified = identifySeedCropId(st);
                if (identified != null) out.add(identified);
            }
        }
        return out;
    }

    /**
     * Loads all world-breedable deterministic mutations (2-, 3-, and 4-parent) from GTNH 2.9.0's live
     * {@code MutationRegistry}, skipping machine-only mutations and attaching required sub-soil blocks.
     */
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
                // Skip machine-only mutations (cannot occur on world crop sticks!)
                if (isMachineOnlyMutation(mut)) continue;
                Object outCard = mMutGetOutput.invoke(mut);
                Collection<?> parents = (Collection<?>) mMutGetParents.invoke(mut);
                if (outCard == null || parents == null || parents.size() < 2) continue;
                String outId = String.valueOf(mCropGetId.invoke(outCard));
                List<String> pIds = new ArrayList<>(parents.size());
                for (Object pc : parents) {
                    if (pc != null) pIds.add(String.valueOf(mCropGetId.invoke(pc)));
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

    /** Loads all {@code IMutationPool}s from GTNH 2.9.0's live {@code MutationRegistry}. */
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
                if (members == null || members.size() < 3) continue;
                List<String> mIds = new ArrayList<>(members.size());
                for (Object mc : members) {
                    if (mc != null) mIds.add(String.valueOf(mCropGetId.invoke(mc)));
                }
                if (mIds.size() >= 3) {
                    out.add(new CropsNhPlanner.MutationPoolDef(name, mIds));
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[CropsNhBridge] Failed loading mutation pools: {}", t.toString());
        }
        return out;
    }

    /** Returns valid under-soil block {@link ItemKey}s required at {@code y - 2} for {@code cropId}, or empty if none. */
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
     * Returns valid {@code y - 2} under-soil block {@link ItemKey}s required by BOTH {@code outputCrop}'s
     * growth requirements AND any matching deterministic {@code ICropMutation}'s breeding requirements.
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

    /** Returns true if {@code cropId} has at least one {@code SubSoilRequirement} at {@code y - 2}. */
    public static boolean cropRequiresSubSoil(String cropId) {
        return !getCachedGrowthSubSoilReqs(cropId).isEmpty();
    }

    /**
     * Live GTNH 2.9.0 check: returns true if the block/TE at {@code (x, y - 2, z)} satisfies EVERY
     * {@code SubSoilRequirement} in {@code cropId}'s growth requirements (returns true if none required).
     */
    public static boolean isSubSoilValidForCrop(String cropId, Block block, int meta, TileEntity te) {
        if (!isAvailable() || cropId == null || cropId.trim().isEmpty()) return true;
        List<Object> reqs = getCachedGrowthSubSoilReqs(cropId);
        if (reqs.isEmpty()) return true;
        return checkAllSubSoilReqs(reqs, block, meta, te);
    }

    /**
     * Live GTNH 2.9.0 check: returns true if the block/TE at {@code (x, y - 2, z)} satisfies EVERY
     * {@code SubSoilRequirement} on BOTH the matching deterministic mutation AND {@code outputCrop}'s growth requirements.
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

    /** Returns {@code {minLight, maxLight}} growth light constraints for {@code cropId} (defaults to {@code {0, 15}}). */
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

    /** Returns ALL candidate {@code y - 1} {@link CropsFarmBuilderPlanner.SoilSpec}s accepted by {@code cropId}. */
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
     * Two-layer ({@code y - 1} soil + {@code y - 2} sub-soil) cross-slot environment sniping plan!
     *
     * <p>In GTNH 2.9.0 CropsNH ({@code TileEntityCropSticks.attemptBreeding}), any mutation roll whose
     * rolled crop fails {@code isValidSoilForCrop} ({@code y - 1}) OR {@code wouldCropBeAbleToGrow}
     * ({@code y - 2} {@code SubSoilRequirement} + light) cleanly fails WITHOUT consuming double cross-sticks!
     * By selecting the exact {@code (y - 1, y - 2)} combination that accepts {@code targetCrop} while
     * rejecting competing Mutation Pool members AND parent clones, we lock random pool mutations onto
     * the desired target crop!</p>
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
     * Computes the optimal {@code (y - 1 soil, y - 2 sub-soil)} cross-slot configuration for breeding
     * {@code targetCrop} from {@code parents}, maximizing exclusion of competing Mutation Pool crops
     * AND parent clones while strictly respecting {@code targetCrop}'s own soil &amp; sub-soil needs.
     */
    public static CrossSlotSnipePlan computeOptimalCrossSlotPlan(String targetCrop,
                                                                 List<String> parents,
                                                                 boolean isPoolMutation,
                                                                 String poolName,
                                                                 Map<ItemKey, Integer> availableStock) {
        List<CropsFarmBuilderPlanner.SoilSpec> soilCandidates = getAllCandidateSoilsForCrop(targetCrop);
        List<ItemKey> reqSubSoils = getRequiredSubSoilsForCropAndMutation(targetCrop, parents);
        boolean requiresSub = !reqSubSoils.isEmpty();
        ItemKey chosenSubSoil = null;
        if (requiresSub) {
            if (availableStock != null) {
                // Pass 1: prefer a sub-soil block with >= 4 in stock (enough for a full 3x3 farm's cross-slots!)
                for (ItemKey cand : reqSubSoils) {
                    if (countStockForKey(availableStock, cand) >= 4) {
                        chosenSubSoil = cand;
                        break;
                    }
                }
                // Pass 2: fallback to any sub-soil block with >= 1 in stock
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
        // Block representation for y - 2 simulation: either chosenSubSoil or plain Blocks.stone (which rejects ore crops!)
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

        // Collect ALL competing crops in any IMutationPool shared by parents (for pool mutations or accidental pool rolls)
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

            int availCount = (cand.needsHoe || cand.isDirtBased())
                    ? 64
                    : (availableStock != null ? countStockForKey(availableStock, cand.soilBlock) : 0);
            int stockPenalty = availCount >= 4 ? (4 - Math.min(availCount, 64) / 16) : (availCount > 0 ? 100 : 200);
            if (!cand.needsHoe && !cand.isDirtBased() && cand.soilBlock != null && availCount >= 4) {
                String reg = cand.soilBlock.registryId;
                if ("minecraft:cobblestone".equals(reg) || "minecraft:stone".equals(reg)) {
                    stockPenalty -= 3; // Prefer standard Cobblestone/Stone over Mossy Cobblestone when plentiful!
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

            // Minimize surviving competitors & parent clones; strongly prefer blocks player owns >= 4 of!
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
            if (bestSurviving.isEmpty()) sb.append(RtsI18n.zhEn(" 100%精准锁定!", " 100% Locked!"));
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
     * Smart Mutation Pool parent-pair selector: avoids pairs that trigger deterministic mutations AND prefers
     * parent pairs whose soils/sub-soils are incompatible with the target's cross-slot environment (so parent
     * clones fail cleanly and never pollute cross-sticks!).
     */
    public static List<String> chooseBestPoolParents(String targetCrop,
                                                     CropsNhPlanner.MutationPoolDef pool,
                                                     List<String> knownMembers,
                                                     List<CropsNhPlanner.CropMutationEdge> deterministicMutations,
                                                     Map<ItemKey, Integer> availableStock) {
        if (knownMembers == null || knownMembers.size() < 2) return Collections.emptyList();
        Set<String> detPairs = new HashSet<>();
        if (deterministicMutations != null) {
            for (CropsNhPlanner.CropMutationEdge de : deterministicMutations) {
                if (de != null && de.parents.size() == 2) {
                    String a = CropsNhPlanner.normalizeId(de.parents.get(0));
                    String b = CropsNhPlanner.normalizeId(de.parents.get(1));
                    detPairs.add(a.compareTo(b) <= 0 ? (a + "|" + b) : (b + "|" + a));
                }
            }
        }
        // Cap pairwise search to first 12 known members so planning stays < 1ms
        int lim = Math.min(knownMembers.size(), 12);
        List<String> bestPair = null;
        int bestPenalty = Integer.MAX_VALUE;
        for (int i = 0; i < lim; i++) {
            for (int j = i + 1; j < lim; j++) {
                String p1 = knownMembers.get(i);
                String p2 = knownMembers.get(j);
                // Strictly reject parents whose required y-1 soil or y-2 sub-soil is missing from stock!
                if (availableStock != null
                        && (!canGrowCropWithStock(p1, availableStock) || !canGrowCropWithStock(p2, availableStock))) {
                    continue;
                }
                String n1 = CropsNhPlanner.normalizeId(p1);
                String n2 = CropsNhPlanner.normalizeId(p2);
                String pk = n1.compareTo(n2) <= 0 ? (n1 + "|" + n2) : (n2 + "|" + n1);
                int penalty = detPairs.contains(pk) ? 500 : 0;
                // Prefer parents that do NOT themselves require rare y-2 sub-soils (easy to grow!)
                if (cropRequiresSubSoil(p1)) penalty += 20;
                if (cropRequiresSubSoil(p2)) penalty += 20;
                // Prefer parents with >= 2 available seeds (fills both checkerboard slots cleanly!)
                if (availableStock != null) {
                    if (countSeedStock(availableStock, p1) < 2) penalty += 15;
                    if (countSeedStock(availableStock, p2) < 2) penalty += 15;
                }
                List<String> pair = new ArrayList<>(2);
                pair.add(p1);
                pair.add(p2);
                CrossSlotSnipePlan snipe = computeOptimalCrossSlotPlan(
                        targetCrop, pair, true, pool != null ? pool.poolName : "", availableStock);
                // Fewer surviving competitors + more blocked parents = cleaner sniping!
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
        if (!isAvailable() || outputCrop == null || outputCrop.trim().isEmpty()) return null;
        try {
            List<Object> muts = getOrBuildCacheSnapshot().rawDeterministicByOutNorm.get(CropsNhPlanner.normalizeId(outputCrop));
            if (muts == null || muts.isEmpty()) return null;
            for (Object mut : muts) {
                if (mut == null) continue;
                if (parents == null || parents.isEmpty()) return mut;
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

    private static int countSeedStock(Map<ItemKey, Integer> stock, String cropId) {
        if (stock == null || cropId == null || cropId.isEmpty()) return 0;
        int sum = 0;
        for (ItemKey alt : getAlternateSeedKeys(cropId)) {
            sum += countStockForKey(stock, alt);
        }
        return sum;
    }

    private static int countStockForKey(Map<ItemKey, Integer> stock, ItemKey target) {
        if (stock == null || target == null) return 0;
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
            if (mut != null && mMutGetSubSoilsForNei != null) {
                List<ItemStack> stacks = (List<ItemStack>) mMutGetSubSoilsForNei.invoke(mut, false);
                addBlockKeys(stacks, out, seen);
            }
        } catch (Throwable ignored) {}
        try {
            if (card != null && mCropGetSubSoilsForNei != null) {
                List<ItemStack> stacks = (List<ItemStack>) mCropGetSubSoilsForNei.invoke(card, false);
                addBlockKeys(stacks, out, seen);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    @SuppressWarnings("unchecked")
    private static ItemKey extractPreferredNonFarmlandSoil(Object card) {
        if (card == null || mCropGetSoilsForNei == null) return null;
        try {
            List<ItemStack> soils = (List<ItemStack>) mCropGetSoilsForNei.invoke(card, false);
            if (soils == null || soils.isEmpty()) return null;
            // If standard farmland is accepted, return null (use standard hydrated farmland)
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
     * Converts a block {@link ItemStack} (such as NEI's wildcard {@code minecraft:stone@32767}) into a
     * concrete placeable/fetchable {@link ItemKey} by normalizing wildcard/negative damage values to {@code 0}.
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
