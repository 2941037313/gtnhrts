package com.gtnhrts.compat.bloodmagic;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 血魔法（Blood Magic / AlchemicalWizardry 1.7.10）纯客户端可选反射桥接。
 *
 * <p>严格遵循零硬依赖：未安装血魔法时所有入口静默返回空集或 {@code false}，不影响模组启动。</p>
 */
public final class BloodMagicBridge {
    public static final String SACRIFICIAL_KNIFE_ID = "AWWayofTime:sacrificialKnife";

    private static final Object LOCK = new Object();
    private static volatile boolean init;
    private static volatile boolean available;

    private static Class<?> clsIBloodAltar;
    private static Class<?> clsTEAltar;
    private static Class<?> clsSacrificialDagger;
    private static Field fAltarRecipes;
    private static Field fRecMinTier;
    private static Field fRecLiquidRequired;
    private static Field fRecCanBeFilled;
    private static Field fRecConsumptionRate;
    private static Field fRecDrainRate;
    private static Field fRecRequiredItem;
    private static Field fRecResult;
    private static Method mAltarGetCurrentBlood;
    private static Method mAltarGetCapacity;
    private static Method mAltarGetTier;
    private static Method mAltarGetProgress;
    private static Method mAltarIsActive;
    private static Method mUpgradedAltarsIsValid;
    private static Field fSoulFrayPotion;
    private static Field fLpPerSelfSacrifice;

    public static final class AltarRecipeInfo {
        public final String id;
        public final ItemKey input;
        public final ItemKey output;
        public final int outputCount;
        public final int minTier;
        public final int liquidRequired;
        public final int consumptionRate;
        public final int drainRate;
        public final boolean canBeFilled;

        public AltarRecipeInfo(String id, ItemKey input, ItemKey output, int outputCount,
                               int minTier, int liquidRequired, int consumptionRate,
                               int drainRate, boolean canBeFilled) {
            this.id = id != null ? id : "";
            this.input = input;
            this.output = output;
            this.outputCount = Math.max(1, outputCount);
            this.minTier = Math.max(1, minTier);
            this.liquidRequired = Math.max(0, liquidRequired);
            this.consumptionRate = Math.max(1, consumptionRate);
            this.drainRate = Math.max(0, drainRate);
            this.canBeFilled = canBeFilled;
        }

        public String displaySummary() {
            return (input != null ? input.displayName : "?")
                    + " -> " + (output != null ? output.displayName : "?")
                    + " (T" + minTier + ", " + liquidRequired + " LP)";
        }
    }

    public static final class AltarSnapshot {
        public final BlockPos3 pos;
        public final int currentBlood;
        public final int capacity;
        /** 注意：实机未交互前客户端同步的 tier 可能为 0，不能仅靠 tier==0 否定祭坛存在。 */
        public final int reportedTier;
        /** 通过血魔法 UpgradedAltars.isAltarValid 在客户端已加载世界只读检测的真实祭坛结构等级（-1 表示不可用）。 */
        public final int structureTier;
        public final int progress;
        public final boolean active;
        public final ItemKey slotItem;
        public final int slotStackSize;

        public AltarSnapshot(BlockPos3 pos, int currentBlood, int capacity, int reportedTier,
                             int progress, boolean active, ItemKey slotItem, int slotStackSize) {
            this(pos, currentBlood, capacity, reportedTier, -1, progress, active, slotItem, slotStackSize);
        }

        public AltarSnapshot(BlockPos3 pos, int currentBlood, int capacity, int reportedTier,
                             int structureTier, int progress, boolean active, ItemKey slotItem, int slotStackSize) {
            this.pos = pos;
            this.currentBlood = Math.max(0, currentBlood);
            this.capacity = Math.max(1, capacity);
            this.reportedTier = reportedTier;
            this.structureTier = structureTier;
            this.progress = Math.max(0, progress);
            this.active = active;
            this.slotItem = slotItem;
            this.slotStackSize = Math.max(0, slotStackSize);
        }

        public int displayTier() {
            if (structureTier >= 1) return structureTier;
            return reportedTier >= 1 ? reportedTier : 1;
        }
    }

    private BloodMagicBridge() {}

    private static void initReflection() {
        if (init) return;
        synchronized (LOCK) {
            if (init) return;
            try {
                Class<?> clsRegistry = Class.forName("WayofTime.alchemicalWizardry.api.altarRecipeRegistry.AltarRecipeRegistry");
                Class<?> clsRecipe = Class.forName("WayofTime.alchemicalWizardry.api.altarRecipeRegistry.AltarRecipe");
                clsIBloodAltar = Class.forName("WayofTime.alchemicalWizardry.api.tile.IBloodAltar");
                clsTEAltar = Class.forName("WayofTime.alchemicalWizardry.common.tileEntity.TEAltar");
                try {
                    clsSacrificialDagger = Class.forName("WayofTime.alchemicalWizardry.common.items.SacrificialDagger");
                } catch (Throwable ignored) {
                    clsSacrificialDagger = null;
                }
                fAltarRecipes = clsRegistry.getField("altarRecipes");
                fRecMinTier = clsRecipe.getField("minTier");
                fRecLiquidRequired = clsRecipe.getField("liquidRequired");
                fRecCanBeFilled = clsRecipe.getField("canBeFilled");
                fRecConsumptionRate = clsRecipe.getField("consumptionRate");
                fRecDrainRate = clsRecipe.getField("drainRate");
                fRecRequiredItem = clsRecipe.getField("requiredItem");
                fRecResult = clsRecipe.getField("result");

                mAltarGetCurrentBlood = clsTEAltar.getMethod("getCurrentBlood");
                mAltarGetCapacity = clsTEAltar.getMethod("getCapacity");
                mAltarGetTier = clsTEAltar.getMethod("getTier");
                mAltarGetProgress = clsTEAltar.getMethod("getProgress");
                try {
                    mAltarIsActive = clsTEAltar.getMethod("isActive");
                } catch (Throwable ignored) {
                    mAltarIsActive = null;
                }
                try {
                    Class<?> clsUpgraded = Class.forName(
                            "WayofTime.alchemicalWizardry.common.bloodAltarUpgrade.UpgradedAltars");
                    mUpgradedAltarsIsValid = clsUpgraded.getMethod(
                            "isAltarValid", World.class, int.class, int.class, int.class);
                } catch (Throwable ignored) {
                    mUpgradedAltarsIsValid = null;
                }
                try {
                    Class<?> clsMod = Class.forName("WayofTime.alchemicalWizardry.AlchemicalWizardry");
                    fSoulFrayPotion = clsMod.getField("customPotionSoulFray");
                    fLpPerSelfSacrifice = clsMod.getField("lpPerSelfSacrifice");
                } catch (Throwable ignored) {}
                available = true;
            } catch (Throwable ignored) {
                available = false;
            } finally {
                init = true;
            }
        }
    }

    public static boolean isAvailable() {
        initReflection();
        return available;
    }

    public static int defaultLpPerSelfSacrifice() {
        initReflection();
        if (available && fLpPerSelfSacrifice != null) {
            try {
                int v = fLpPerSelfSacrifice.getInt(null);
                if (v > 0) return v;
            } catch (Throwable ignored) {}
        }
        return 200;
    }

    public static boolean hasSoulFray(EntityPlayer player) {
        initReflection();
        if (!available || player == null || fSoulFrayPotion == null) return false;
        try {
            Object p = fSoulFrayPotion.get(null);
            if (p instanceof Potion) {
                return player.isPotionActive((Potion) p);
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static boolean isSacrificialKnife(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        initReflection();
        if (clsSacrificialDagger != null && clsSacrificialDagger.isInstance(stack.getItem())) {
            return true;
        }
        GameRegistry.UniqueIdentifier uid = GameRegistry.findUniqueIdentifierFor(stack.getItem());
        if (uid != null) {
            String full = uid.modId + ":" + uid.name;
            if (SACRIFICIAL_KNIFE_ID.equalsIgnoreCase(full) || "AWWayofTime:sacrificialDagger".equalsIgnoreCase(full)) {
                return true;
            }
        }
        return false;
    }

    public static ItemKey sacrificialKnifeKey() {
        return ItemKey.of(SACRIFICIAL_KNIFE_ID, 0, "Sacrificial Knife");
    }

    public static boolean isBloodAltarTile(TileEntity te) {
        if (te == null) return false;
        initReflection();
        if (!available) return false;
        return (clsTEAltar != null && clsTEAltar.isInstance(te))
                || (clsIBloodAltar != null && clsIBloodAltar.isInstance(te));
    }

    /** 读取血魔法公开注册的全部可合成血祭坛配方（排除纯充能血球占位条目）。 */
    @SuppressWarnings("unchecked")
    public static List<AltarRecipeInfo> getRegisteredCraftRecipes() {
        initReflection();
        if (!available || fAltarRecipes == null) return Collections.emptyList();
        List<AltarRecipeInfo> out = new ArrayList<>();
        try {
            List<?> raw = (List<?>) fAltarRecipes.get(null);
            if (raw == null) return Collections.emptyList();
            int idx = 0;
            for (Object obj : raw) {
                if (obj == null) continue;
                boolean canBeFilled = fRecCanBeFilled.getBoolean(obj);
                ItemStack req = (ItemStack) fRecRequiredItem.get(obj);
                ItemStack res = (ItemStack) fRecResult.get(obj);
                if (canBeFilled || req == null || res == null || req.getItem() == null || res.getItem() == null) {
                    continue;
                }
                ItemKey inKey = ItemKeyAdapter.fromStack(req);
                ItemKey outKey = ItemKeyAdapter.fromStack(res);
                if (inKey == null || outKey == null) continue;
                int minTier = fRecMinTier.getInt(obj);
                int lp = fRecLiquidRequired.getInt(obj);
                int rate = fRecConsumptionRate.getInt(obj);
                int drain = fRecDrainRate.getInt(obj);
                String id = "bm:" + (idx++) + ":" + inKey.canonicalKey() + "->" + outKey.canonicalKey();
                out.add(new AltarRecipeInfo(id, inKey, outKey, Math.max(1, res.stackSize),
                        minTier, lp, rate, drain, false));
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
        out.sort(Comparator.comparingInt((AltarRecipeInfo r) -> r.minTier)
                .thenComparingInt(r -> r.liquidRequired)
                .thenComparing(r -> r.output.displayName));
        return out;
    }

    public static AltarSnapshot readAltar(World world, BlockPos3 pos) {
        initReflection();
        if (!available || world == null || pos == null) return null;
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te == null || !clsTEAltar.isInstance(te)) return null;
        try {
            int blood = ((Number) mAltarGetCurrentBlood.invoke(te)).intValue();
            int cap = ((Number) mAltarGetCapacity.invoke(te)).intValue();
            int tier = ((Number) mAltarGetTier.invoke(te)).intValue();
            int prog = ((Number) mAltarGetProgress.invoke(te)).intValue();
            boolean active = mAltarIsActive != null && Boolean.TRUE.equals(mAltarIsActive.invoke(te));
            ItemKey slotKey = null;
            int slotSize = 0;
            if (te instanceof IInventory) {
                ItemStack st = ((IInventory) te).getStackInSlot(0);
                if (st != null && st.getItem() != null && st.stackSize > 0) {
                    slotKey = ItemKeyAdapter.fromStack(st);
                    slotSize = st.stackSize;
                }
            }
            int structTier = readStructureTier(world, pos);
            return new AltarSnapshot(pos, blood, cap, tier, structTier, prog, active, slotKey, slotSize);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 通过血魔法自身 {@code UpgradedAltars.isAltarValid(World, int, int, int)} 只读检查当前客户端已加载结构的真实祭坛等级。
     * 不依赖服务端、不试砍、不改世界；无模组或不可用时返回 {@code -1}。
     */
    public static int readStructureTier(World world, BlockPos3 pos) {
        initReflection();
        if (!available || world == null || pos == null || mUpgradedAltarsIsValid == null) return -1;
        if (world.getChunkProvider() == null || !world.getChunkProvider().chunkExists(pos.x >> 4, pos.z >> 4)) {
            return -1;
        }
        try {
            int raw = ((Number) mUpgradedAltarsIsValid.invoke(null, world, pos.x, pos.y, pos.z)).intValue();
            return Math.max(1, raw);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 返回血祭坛达到目标等级所需结构检查的水平半径（T1=0, T2=1, T3=3, T4=5, T5=7, T6=11）。 */
    public static int altarStructureRadiusForTier(int requiredTier) {
        if (requiredTier <= 1) return 0;
        if (requiredTier == 2) return 1;
        if (requiredTier == 3) return 3;
        if (requiredTier == 4) return 5;
        if (requiredTier == 5) return 7;
        return 11;
    }

    /** 检查判断指定等级祭坛结构所需的水平周围区块是否均已加载（仅只读检测，不强行加载区块）。 */
    public static boolean areAltarStructureChunksLoaded(World world, BlockPos3 pos, int requiredTier) {
        if (world == null || pos == null || world.getChunkProvider() == null) return false;
        int r = altarStructureRadiusForTier(requiredTier);
        int minCx = (pos.x - r) >> 4;
        int maxCx = (pos.x + r) >> 4;
        int minCz = (pos.z - r) >> 4;
        int maxCz = (pos.z + r) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!world.getChunkProvider().chunkExists(cx, cz)) return false;
            }
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static List<TileEntity> collectLoadedChunkTiles(World world, BlockPos3 center, int radius) {
        if (world == null || center == null || world.getChunkProvider() == null) return Collections.emptyList();
        int minCx = (center.x - radius) >> 4;
        int maxCx = (center.x + radius) >> 4;
        int minCz = (center.z - radius) >> 4;
        int maxCz = (center.z + radius) >> 4;
        List<TileEntity> out = new ArrayList<>();
        Set<BlockPos3> seen = new java.util.LinkedHashSet<>();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
                net.minecraft.world.chunk.Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || chunk.chunkTileEntityMap == null || chunk.chunkTileEntityMap.isEmpty()) continue;
                List<TileEntity> snap = new ArrayList<TileEntity>(chunk.chunkTileEntityMap.values());
                for (TileEntity te : snap) {
                    if (te == null || te.isInvalid() || te.getWorldObj() != world) continue;
                    BlockPos3 p = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                    if (seen.add(p)) out.add(te);
                }
            }
        }
        return out;
    }

    /** 扫描玩家工作区和权限范围内所有可用的血祭坛，按距离由近到远排列。 */
    public static List<AltarSnapshot> scanPermittedAltars(Minecraft mc, BlockPos3 playerFeet, int radius) {
        initReflection();
        if (!available || mc == null || mc.theWorld == null || playerFeet == null) return Collections.emptyList();
        List<AltarSnapshot> found = new ArrayList<>();
        int rSq = radius * radius;
        StorageAccessConfig access = StorageAccessConfig.get();
        for (TileEntity te : collectLoadedChunkTiles(mc.theWorld, playerFeet, radius)) {
            if (!isBloodAltarTile(te)) continue;
            BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            int dx = pos.x - playerFeet.x;
            int dy = pos.y - playerFeet.y;
            int dz = pos.z - playerFeet.z;
            if (dx * dx + dy * dy + dz * dz > rSq) continue;
            if (!access.isStationPermitted(pos, playerFeet)) continue;
            AltarSnapshot snap = readAltar(mc.theWorld, pos);
            if (snap != null) found.add(snap);
        }
        found.sort(Comparator.comparingInt(a -> distSq(a.pos, playerFeet)));
        return found;
    }

    /** 扫描给定坐标附近全部 IBloodAltar（包含非目标/未授权祭坛），用于精确校验献祭刀首命中顺序。 */
    public static List<BlockPos3> scanAllNearbyAltarPositions(World world, BlockPos3 center, int radius) {
        initReflection();
        if (!available || world == null || center == null) return Collections.emptyList();
        List<BlockPos3> result = new ArrayList<>();
        int rSq = radius * radius;
        for (TileEntity te : collectLoadedChunkTiles(world, center, radius)) {
            if (!isBloodAltarTile(te)) continue;
            BlockPos3 pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            if (distSq(pos, center) <= rSq) result.add(pos);
        }
        return result;
    }

    /**
     * 精确复现 {@code SacrificialDagger.findAndFillAltar -> getAltar(World, int, int, int)} 的搜索顺序：
     * {@code baseX = round(posX - 0.5), baseY = (int) posY, baseZ = round(posZ - 0.5)}，
     * 依次枚举 {@code dx in [-2..2], dz in [-2..2], dy in [-2..1]}，返回第一个命中的祭坛坐标（无则返回 {@code null}）。
     *
     * <p>纯 Java 可测：避免玩家周围存在多个祭坛时误向邻近祭坛献血，或范围外空挥扣血。</p>
     */
    public static BlockPos3 resolveFirstDaggerAltar(double playerPosX, double playerPosY, double playerPosZ,
                                                    Collection<BlockPos3> loadedAltars) {
        if (loadedAltars == null || loadedAltars.isEmpty()) return null;
        int baseX = (int) Math.round(playerPosX - 0.5D);
        int baseY = (int) playerPosY;
        int baseZ = (int) Math.round(playerPosZ - 0.5D);
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -2; dy <= 1; dy++) {
                    BlockPos3 candidate = new BlockPos3(baseX + dx, baseY + dy, baseZ + dz);
                    if (loadedAltars.contains(candidate)) {
                        return candidate;
                    }
                }
            }
        }
        return null;
    }

    /**
     * 判断站在方块 {@code standFeet}（脚底中心 {@code (x+0.5, y, z+0.5)}）使用献祭刀时，
     * 首个命中的血祭坛是否严格等于 {@code targetAltar}。
     */
    public static boolean standPosResolvesTargetAltar(BlockPos3 standFeet, BlockPos3 targetAltar,
                                                      Set<BlockPos3> allNearbyAltars) {
        if (standFeet == null || targetAltar == null || allNearbyAltars == null) return false;
        BlockPos3 first = resolveFirstDaggerAltar(
                standFeet.x + 0.5D, standFeet.y, standFeet.z + 0.5D, allNearbyAltars);
        return targetAltar.equals(first);
    }

    private static int distSq(BlockPos3 a, BlockPos3 b) {
        int dx = a.x - b.x;
        int dy = a.y - b.y;
        int dz = a.z - b.z;
        return dx * dx + dy * dy + dz * dz;
    }
}
