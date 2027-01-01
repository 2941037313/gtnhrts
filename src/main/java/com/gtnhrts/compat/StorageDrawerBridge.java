package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

/**
 * StorageDrawers（储物抽屉，GTNH 2.9.0 / StorageDrawers 2.2.x）软反射桥接层。
 *
 * <p>使用 StorageDrawers 官方的 {@code BlockClickMessage} 协议提供纯客户端、100% 合规的抽屉内容读取与物品取出能力
 * （无论在单人游戏还是未改动的 GTNH 多人服务器中，服务端都会完整执行原版触及距离、朝向、权限及
 * {@code PlayerInteractEvent} 校验）。</p>
 */
public final class StorageDrawerBridge {
    public static final class SlotMatch {
        public final int slotIndex;
        public final ItemStack prototype;
        public final int storedCount;

        public SlotMatch(int slotIndex, ItemStack prototype, int storedCount) {
            this.slotIndex = slotIndex;
            this.prototype = prototype;
            this.storedCount = storedCount;
        }
    }

    /**
     * 针对所有 StorageDrawers 变体（{@code 1x1}、{@code 1x2}、{@code 2x2}、半深 {@code 小型抽屉} 以及 3 槽 {@code 压缩抽屉}）
     * 的纯 Java、支持无头测试的 UV 与半深点击坐标计算工具。
     */
    public static final class HitCoordMath {
        private static final float[][] UV_4SLOT = {
                {0.25F, 0.75F},
                {0.75F, 0.75F},
                {0.25F, 0.25F},
                {0.75F, 0.25F},
                {0.5F, 0.75F},
                {0.5F, 0.25F},
                {0.5F, 0.5F},
                {0.18F, 0.82F}, {0.82F, 0.82F}, {0.18F, 0.18F}, {0.82F, 0.18F},
                {0.38F, 0.62F}, {0.62F, 0.62F}, {0.38F, 0.38F}, {0.62F, 0.38F}
        };

        private static final float[][] UV_2SLOT = {
                {0.5F, 0.75F},
                {0.5F, 0.25F},
                {0.25F, 0.75F},
                {0.75F, 0.75F},
                {0.25F, 0.25F},
                {0.75F, 0.25F},
                {0.5F, 0.5F}
        };

        private static final float[][] UV_3SLOT_COMP = {
                {0.5F, 0.75F},
                {0.25F, 0.25F},
                {0.75F, 0.25F},
                {0.25F, 0.75F},
                {0.75F, 0.75F},
                {0.5F, 0.25F},
                {0.5F, 0.5F}
        };

        private static final float[][] UV_1SLOT = {
                {0.5F, 0.5F},
                {0.5F, 0.75F},
                {0.5F, 0.25F},
                {0.25F, 0.75F},
                {0.75F, 0.75F},
                {0.25F, 0.25F},
                {0.75F, 0.25F}
        };

        private HitCoordMath() {}

        public static float[][] candidateUvsForDrawerCount(int drawerCount) {
            if (drawerCount == 4) return UV_4SLOT;
            if (drawerCount == 2) return UV_2SLOT;
            if (drawerCount == 3) return UV_3SLOT_COMP;
            if (drawerCount == 1) return UV_1SLOT;
            return UV_4SLOT;
        }

        public static float[] facePoint(int side, float u, float v, boolean halfDepth) {
            float near = halfDepth ? 0.5F : 0.02F;
            float far = halfDepth ? 0.5F : 0.98F;
            switch (side) {
                case 0: return new float[] {u, near, v};          // DOWN (-Y)
                case 1: return new float[] {u, far, v};           // UP (+Y)
                case 2: return new float[] {1.0F - u, v, near};   // NORTH (-Z)
                case 3: return new float[] {u, v, far};           // SOUTH (+Z)
                case 4: return new float[] {near, v, u};          // WEST (-X)
                case 5: return new float[] {far, v, 1.0F - u};    // EAST (+X)
                default: return new float[] {0.5F, 0.5F, far};
            }
        }
    }

    private static final ConcurrentHashMap<Class<?>, Boolean> CTRL_OR_SLAVE_CLASS_CACHE = new ConcurrentHashMap<>();

    private static volatile boolean initialized;
    private static volatile boolean available;

    private static Class<?> clsTileDrawers;
    private static Class<?> clsBlockDrawers;
    private static Class<?> clsIDrawerGroup;
    private static Method mGetDrawerCount;
    private static Method mGetDrawer;
    private static Method mIsDrawerEnabled;
    private static Method mGetDirection;
    private static Method mGetRotation;
    private static Method mGetStoredItemPrototype;
    private static Method mGetStoredItemCount;
    private static Method mIsVendingUnlimited;
    private static Method mGetDrawerSlot;
    private static int drawerSlotParamCount;
    private static Field fHalfDepth;
    private static Field fBlockDrawerCount;
    private static SimpleNetworkWrapper sdNetwork;
    private static Constructor<?> ctorBlockClickMessage;

    private StorageDrawerBridge() {}

    static boolean isControllerOrSlaveClass(Class<?> cls) {
        if (cls == null) return false;
        Boolean cached = CTRL_OR_SLAVE_CLASS_CACHE.get(cls);
        if (cached != null) return cached;
        String n = cls.getName();
        boolean match = FunctionalDrawer.networkView(n)
                || n.contains("storagedrawers") && (n.contains("Controller") || n.contains("Slave"));
        CTRL_OR_SLAVE_CLASS_CACHE.putIfAbsent(cls, match);
        return match;
    }

    private static void init() {
        if (initialized) return;
        synchronized (StorageDrawerBridge.class) {
            if (initialized) return;
            try {
                clsIDrawerGroup = Class.forName("com.jaquadro.minecraft.storagedrawers.api.storage.IDrawerGroup");
                clsTileDrawers = Class.forName("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawers");
                clsBlockDrawers = Class.forName("com.jaquadro.minecraft.storagedrawers.block.BlockDrawers");
                Class<?> clsIDrawer = Class.forName("com.jaquadro.minecraft.storagedrawers.api.storage.IDrawer");

                mGetDrawerCount = clsIDrawerGroup.getMethod("getDrawerCount");
                mGetDrawer = clsIDrawerGroup.getMethod("getDrawer", int.class);
                try {
                    mIsDrawerEnabled = clsIDrawerGroup.getMethod("isDrawerEnabled", int.class);
                } catch (NoSuchMethodException ignored) {}
                mGetDirection = clsTileDrawers.getMethod("getDirection");
                try {
                    mGetRotation = clsTileDrawers.getMethod("getRotation");
                } catch (NoSuchMethodException ignored) {}
                mGetStoredItemPrototype = clsIDrawer.getMethod("getStoredItemPrototype");
                mGetStoredItemCount = clsIDrawer.getMethod("getStoredItemCount");
                try {
                    mIsVendingUnlimited = clsIDrawer.getMethod("isVendingUnlimited");
                } catch (NoSuchMethodException ignored) {}
                try {
                    mGetDrawerSlot = clsBlockDrawers.getMethod("getDrawerSlot", int.class, int.class, float.class, float.class, float.class);
                    drawerSlotParamCount = 5;
                } catch (NoSuchMethodException e) {
                    mGetDrawerSlot = clsBlockDrawers.getMethod("getDrawerSlot", int.class, float.class, float.class, float.class);
                    drawerSlotParamCount = 4;
                }
                try {
                    fHalfDepth = clsBlockDrawers.getField("halfDepth");
                } catch (NoSuchFieldException ignored) {}
                try {
                    fBlockDrawerCount = clsBlockDrawers.getField("drawerCount");
                } catch (NoSuchFieldException ignored) {}

                Class<?> clsSD = Class.forName("com.jaquadro.minecraft.storagedrawers.StorageDrawers");
                Field fNet = clsSD.getField("network");
                Object netObj = fNet.get(null);
                if (netObj instanceof SimpleNetworkWrapper) {
                    sdNetwork = (SimpleNetworkWrapper) netObj;
                }
                Class<?> clsMsg = Class.forName("com.jaquadro.minecraft.storagedrawers.network.BlockClickMessage");
                ctorBlockClickMessage = clsMsg.getConstructor(
                        int.class, int.class, int.class, int.class,
                        float.class, float.class, float.class,
                        boolean.class, boolean.class);
                available = true;
            } catch (Throwable t) {
                available = false;
            } finally {
                initialized = true;
            }
        }
    }

    public static boolean isAvailable() {
        init();
        return available;
    }

    /** 若 {@code te} 是 StorageDrawers 抽屉方块（可点击取物的抽屉 TileEntity，而非普通箱子），则返回 true。 */
    public static boolean isDrawerTile(TileEntity te) {
        if (te == null) return false;
        if (FunctionalDrawer.isDrawer(te)) return true;
        init();
        if (!available) return false;
        return clsTileDrawers.isInstance(te);
    }

    /** {@link #isDrawerTile(TileEntity)} 的别名方法。 */
    public static boolean isStorageDrawer(TileEntity te) {
        return isDrawerTile(te);
    }

    /**
     * 纯客户端检查：若 {@code te} 原生向客户端同步精确的物品/流体存储数量
     * （包括 StorageDrawers、JABBA 更好的木桶、GT 超级箱/量子箱以及独立流体储罐 -> 支持 Tier 1 零开箱收割！），则返回 true。
     * 注意：GT 超级缸/量子缸与 GT++ 分级储罐（{@code MTEDigitalTankBase} / {@code MTETieredTank}）在 GT5U 客户端
     * 默认不主动同步 {@code mFluid}，必须通过开窗同步读取，故不纳入零开箱客户端同步容器。
     */
    public static boolean isClientSyncedStorage(TileEntity te) {
        if (te == null) return false;
        return isDrawerGroup(te) || FunctionalDrawer.isFluidDrawer(te)
                || UnifiedStorageBridge.isJabbaBarrel(te)
                || UnifiedStorageBridge.isGtDigitalChest(te)
                || UnifiedStorageBridge.isStandaloneFluidTank(te);
    }

    /**
     * 从任意支持客户端同步的存储 TileEntity（StorageDrawers、JABBA 木桶、GT 超级/量子箱与储罐）中
     * 纯客户端直接读取精确的物品/流体数量。零发包、零开 GUI！
     */
    public static java.util.Map<ItemKey, Integer> readContents(TileEntity te) {
        java.util.Map<ItemKey, Integer> out = new java.util.LinkedHashMap<>();
        if (te == null) return out;
        if (FunctionalDrawer.isFluidDrawer(te)) {
            var tanks = FunctionalDrawer.tanks(te);
            if (tanks != null) tanks.addStock(out);
            return out;
        }
        if (FunctionalDrawer.isDrawer(te)) {
            var view = FunctionalDrawer.read(te);
            if (view != null) for (var slot : view.slots()) {
                if (slot.count() > 0) com.gtnhrts.world.StationRegistry.addStackAndContainedFluid(out,
                        slot.template(), slot.count());
            }
            return out;
        }
        if (isDrawerGroup(te)) {
            try {
                int count = (Integer) mGetDrawerCount.invoke(te);
                for (int i = 0; i < count; i++) {
                    if (mIsDrawerEnabled != null && !(Boolean) mIsDrawerEnabled.invoke(te, i)) continue;
                    Object drawer = mGetDrawer.invoke(te, i);
                    if (drawer == null) continue;
                    ItemStack proto = (ItemStack) mGetStoredItemPrototype.invoke(drawer);
                    int stored = readSafeCount(drawer);
                    if (proto != null && proto.getItem() != null && stored > 0) {
                        ItemKey k = ItemKeyAdapter.fromStack(proto);
                        if (k != null) out.merge(k, stored, Integer::sum);
                    }
                }
            } catch (Throwable ignored) {}
            return out;
        }
        if (UnifiedStorageBridge.isJabbaBarrel(te)) {
            UnifiedStorageBridge.StoredEntry se = UnifiedStorageBridge.readJabbaBarrel(te);
            if (se != null && se.template != null && se.count > 0) {
                ItemKey k = ItemKeyAdapter.fromStack(se.template);
                if (k != null) out.merge(k, se.count, Integer::sum);
            }
            return out;
        }
        if (UnifiedStorageBridge.isGtDigitalChest(te)) {
            java.util.List<UnifiedStorageBridge.StoredEntry> entries = UnifiedStorageBridge.readGtDigitalChest(te);
            if (entries != null) {
                for (UnifiedStorageBridge.StoredEntry se : entries) {
                    if (se != null && se.template != null && se.count > 0) {
                        ItemKey k = ItemKeyAdapter.fromStack(se.template);
                        if (k != null) out.merge(k, se.count, Integer::sum);
                    }
                }
            }
            return out;
        }
        if (UnifiedStorageBridge.isGtDigitalTank(te)) {
            net.minecraftforge.fluids.FluidStack fs = UnifiedStorageBridge.readGtDigitalTank(te);
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                if (fk != null) out.merge(fk, fs.amount, Integer::sum);
            }
            return out;
        }
        if (UnifiedStorageBridge.isStandaloneFluidTank(te)) {
            net.minecraftforge.fluids.FluidStack fs = UnifiedStorageBridge.readStandaloneFluidTank(te);
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                if (fk != null) out.merge(fk, fs.amount, Integer::sum);
            }
            return out;
        }
        return out;
    }

    /** 若 {@code te} 实现了 {@code IDrawerGroup}（普通抽屉、压缩抽屉、抽屉控制器/从机），则返回 true。 */
    public static boolean isDrawerGroup(TileEntity te) {
        if (te == null) return false;
        if (FunctionalDrawer.isDrawer(te)) return true;
        init();
        if (!available) return false;
        return clsIDrawerGroup.isInstance(te);
    }

    /** 返回抽屉 TileEntity 正面的朝向索引（2=北 NORTH，3=南 SOUTH，4=西 WEST，5=东 EAST）。 */
    public static int getFrontSide(TileEntity te) {
        if (FunctionalDrawer.isDrawer(te) || FunctionalDrawer.isFluidDrawer(te)) return FunctionalDrawer.front(te);
        if (!isDrawerTile(te)) return 3;
        try {
            return (Integer) mGetDirection.invoke(te);
        } catch (Throwable ignored) {
            return 3;
        }
    }

    public static int getRotation(TileEntity te) {
        if (!isDrawerTile(te) || mGetRotation == null) return 0;
        try {
            return (Integer) mGetRotation.invoke(te);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 返回该抽屉内存储物品的摘要标签（例如单槽显示 {@code "橡木"}，多槽抽屉显示 {@code "橡木 +3"}）。 */
    public static String getPrimaryItemDisplayName(TileEntity te) {
        if (FunctionalDrawer.isDrawer(te)) {
            var view = FunctionalDrawer.read(te);
            if (view == null) return "";
            String label = "";
            int populated = 0;
            for (var slot : view.slots()) {
                if (slot.amount() <= 0) continue;
                if (populated++ == 0) label = slot.template().getDisplayName();
            }
            return populated > 1 ? label + " +" + (populated - 1) : label;
        }
        if (!isDrawerGroup(te)) return "";
        try {
            int count = (Integer) mGetDrawerCount.invoke(te);
            String first = null;
            int populated = 0;
            for (int i = 0; i < count; i++) {
                if (mIsDrawerEnabled != null && !(Boolean) mIsDrawerEnabled.invoke(te, i)) continue;
                Object drawer = mGetDrawer.invoke(te, i);
                if (drawer == null) continue;
                ItemStack proto = (ItemStack) mGetStoredItemPrototype.invoke(drawer);
                int stored = readSafeCount(drawer);
                if (proto != null && proto.getItem() != null && stored > 0) {
                    if (first == null) {
                        first = proto.getDisplayName();
                    }
                    populated++;
                }
            }
            if (first == null) return "";
            return populated > 1 ? (first + " +" + (populated - 1)) : first;
        } catch (Throwable ignored) {}
        return "";
    }

    /** 返回 {@code IDrawerGroup} TileEntity 中已启用且为空的子槽位数量。 */
    public static int countEmptyDrawerSlots(TileEntity te) {
        if (FunctionalDrawer.isDrawer(te)) {
            var view = FunctionalDrawer.read(te);
            return view == null ? 0 : view.freeSlots();
        }
        if (!isDrawerGroup(te)) return 0;
        int free = 0;
        try {
            int count = (Integer) mGetDrawerCount.invoke(te);
            for (int i = 0; i < count; i++) {
                if (mIsDrawerEnabled != null && !(Boolean) mIsDrawerEnabled.invoke(te, i)) continue;
                Object drawer = mGetDrawer.invoke(te, i);
                if (drawer == null) continue;
                ItemStack proto = (ItemStack) mGetStoredItemPrototype.invoke(drawer);
                int stored = readSafeCount(drawer);
                if (proto == null || proto.getItem() == null || stored <= 0) {
                    free++;
                }
            }
        } catch (Throwable ignored) {}
        return free;
    }

    /** Filled cells can share an item key while holding different volumes. Retain the physical template. */
    public static java.util.List<SlotMatch> exactCells(TileEntity tile, ItemStack cell) {
        if (cell == null || !isDrawerTile(tile)) return null;
        var matches = new java.util.ArrayList<SlotMatch>();
        if (FunctionalDrawer.isDrawer(tile)) {
            var view = FunctionalDrawer.read(tile);
            if (view == null || view.creative()) return null;
            for (var slot : view.slots()) {
                if (slot.count() > 0 && com.gtnhrts.interaction.click.ClickPrediction.sameKind(cell, slot.template()))
                    matches.add(new SlotMatch(slot.index(), slot.template(), slot.count()));
            }
            return matches;
        }
        try {
            int size = (Integer) mGetDrawerCount.invoke(tile);
            for (int i = 0; i < size; i++) {
                if (mIsDrawerEnabled != null && !(Boolean) mIsDrawerEnabled.invoke(tile, i)) continue;
                Object drawer = mGetDrawer.invoke(tile, i);
                if (drawer == null) continue;
                ItemStack stack = (ItemStack) mGetStoredItemPrototype.invoke(drawer);
                if (!com.gtnhrts.interaction.click.ClickPrediction.sameKind(cell, stack)) continue;
                if (mIsVendingUnlimited != null && Boolean.TRUE.equals(mIsVendingUnlimited.invoke(drawer))) return null;
                int count = (Integer) mGetStoredItemCount.invoke(drawer);
                if (count > 0) matches.add(new SlotMatch(i, stack.copy(), count));
            }
            return matches;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    /** 在 {@code te} 中查找第一个存有匹配 {@code wanted} 物品的抽屉槽位。 */
    public static SlotMatch findMatchingSlot(TileEntity te, ItemKey wanted) {
        if (wanted == null || !isDrawerTile(te)) return null;
        if (FunctionalDrawer.isDrawer(te)) {
            var view = FunctionalDrawer.read(te);
            return view == null ? null : view.find(wanted);
        }
        try {
            int count = (Integer) mGetDrawerCount.invoke(te);
            for (int i = 0; i < count; i++) {
                if (mIsDrawerEnabled != null && !(Boolean) mIsDrawerEnabled.invoke(te, i)) continue;
                Object drawer = mGetDrawer.invoke(te, i);
                if (drawer == null) continue;
                ItemStack proto = (ItemStack) mGetStoredItemPrototype.invoke(drawer);
                int stored = readSafeCount(drawer);
                if (proto == null || proto.getItem() == null || stored <= 0) continue;
                if (ItemKeyAdapter.stackMatches(proto, wanted)) {
                    return new SlotMatch(i, proto.copy(), stored);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static int readSafeCount(Object drawer) {
        if (drawer == null) return 0;
        try {
            if (mIsVendingUnlimited != null && Boolean.TRUE.equals(mIsVendingUnlimited.invoke(drawer))) {
                return 10_000_000;
            }
            int raw = (Integer) mGetStoredItemCount.invoke(drawer);
            return Math.min(10_000_000, Math.max(0, raw));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public static boolean isHalfDepthBlock(Block block) {
        if (block == null) return false;
        init();
        if (!available || fHalfDepth == null || !clsBlockDrawers.isInstance(block)) return false;
        try {
            return fHalfDepth.getBoolean(block);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int resolveDrawerSlotCount(Block block, TileEntity te) {
        if (block != null && fBlockDrawerCount != null && clsBlockDrawers.isInstance(block)) {
            try {
                int bc = fBlockDrawerCount.getInt(block);
                if (bc > 0) return bc;
            } catch (Throwable ignored) {}
        }
        if (isDrawerGroup(te)) {
            try {
                return (Integer) mGetDrawerCount.invoke(te);
            } catch (Throwable ignored) {}
        }
        return 1;
    }

    /**
     * 计算抽屉正面上能够通过 {@code BlockDrawers.getDrawerSlot(...)} 精确解析到 {@code targetSlot} 的局部
     * {@code (hitX, hitY, hitZ)} 点击坐标，同时兼顾半深抽屉（{@code 小型抽屉}）的正面边界与多槽抽屉
     * （{@code 1x2}、{@code 2x2}、{@code 压缩抽屉}）的象限中心。
     */
    public static float[] computeHitCoordsForSlot(World world, BlockPos3 pos, TileEntity te, int targetSlot) {
        if (FunctionalDrawer.isDrawer(te)) return FunctionalDrawer.point(te, targetSlot);
        int side = getFrontSide(te);
        int rot = getRotation(te);
        Block block = world != null ? world.getBlock(pos.x, pos.y, pos.z) : null;
        boolean halfDepth = isHalfDepthBlock(block);
        int slotCount = resolveDrawerSlotCount(block, te);

        float[] fallback = HitCoordMath.facePoint(side, 0.5F, 0.5F, halfDepth);
        if (block == null || clsBlockDrawers == null || !clsBlockDrawers.isInstance(block) || mGetDrawerSlot == null) {
            return fallback;
        }

        float[][] candidates = HitCoordMath.candidateUvsForDrawerCount(slotCount);
        for (float[] uv : candidates) {
            float[] hit = HitCoordMath.facePoint(side, uv[0], uv[1], halfDepth);
            try {
                if (resolves(block, side, rot, hit[0], hit[1], hit[2], targetSlot)) {
                    return hit;
                }
            } catch (Throwable ignored) {}
        }
        return fallback;
    }

    /** Validate the actual first intersection as well as the packet's sub-drawer coordinates. */
    public static boolean canAimTake(Minecraft mc, BlockPos3 pos, TileEntity tile, int slot) {
        if (FunctionalDrawer.isDrawer(tile)) return FunctionalDrawer.aim(mc, pos, tile, slot) != null;
        if (!isDrawerTile(tile) || tile.isInvalid() || mc.playerController == null
                || mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != tile) return false;
        try {
            int side = (Integer) mGetDirection.invoke(tile);
            if (side < 2 || side > 5) return false;
            var point = computeHitCoordsForSlot(mc.theWorld, pos, tile, slot);
            var eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
            var look = com.gtnhrts.navigation.api.Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                    pos.x + point[0], pos.y + point[1], pos.z + point[2]);
            var hit = InputOverrideHandler.rayTraceFromEye(mc.theWorld, eye, look,
                    mc.playerController.getBlockReachDistance());
            if (hit == null || hit.blockX != pos.x || hit.blockY != pos.y || hit.blockZ != pos.z
                    || hit.sideHit != side || hit.hitVec == null) return false;
            Block block = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
            if (mGetDrawerSlot == null) return slot == 0 && resolveDrawerSlotCount(block, tile) == 1;
            int rotation = getRotation(tile);
            return resolves(block, side, rotation, point[0], point[1], point[2], slot)
                    && resolves(block, side, rotation, (float) (hit.hitVec.xCoord - pos.x),
                    (float) (hit.hitVec.yCoord - pos.y), (float) (hit.hitVec.zCoord - pos.z), slot);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private static boolean resolves(Block block, int side, int rotation, float x, float y, float z, int slot)
            throws ReflectiveOperationException {
        return slot == (drawerSlotParamCount == 5
                ? (Integer) mGetDrawerSlot.invoke(block, side, rotation, x, y, z)
                : (Integer) mGetDrawerSlot.invoke(block, side, x, y, z));
    }

    public enum TakeResult {
        SENT("", ""),
        UNKNOWN("抽屉点击未确认", "Drawer click unconfirmed"),
        CHANGED("抽屉或槽位已变化", "Drawer or slot changed"),
        CREATIVE("创造模式无法安全左键取料", "Cannot safely left-click in creative mode"),
        DISCONNECTED("未连接服务器", "No server connection"),
        CURSOR("光标非空，请先放下物品", "Put down the item on the cursor"),
        WINDOW("容器界面尚未关闭", "Container window still open"),
        BUSY("正在使用物品或骑乘", "Using an item or riding"),
        MISS("视线未命中抽屉正面目标格或超出触及距离", "Drawer face slot obstructed or beyond reach"),
        NO_HAND("快捷栏无安全槽位，请空出一格或放入普通物品", "Free a hotbar slot or put a non-tool item there"),
        INSTANT_BREAK("左键有秒破抽屉的风险", "Left-click could break the drawer instantly");

        private final String zh, en;

        TakeResult(String zh, String en) {
            this.zh = zh;
            this.en = en;
        }

        public String reason() { return com.gtnhrts.client.RtsI18n.zhEn(zh, en); }
    }

    /** Storage Drawers 使用 BlockClickMessage，Functional Storage 使用原版左键。 */
    public static TakeResult sendTakeClick(Minecraft mc, BlockPos3 pos, TileEntity tile, int slot, boolean takeFullStack) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || !isDrawerTile(tile) || tile.isInvalid()
                || mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != tile) return TakeResult.CHANGED;
        if (FunctionalDrawer.isDrawer(tile)) return FunctionalDrawer.take(mc, pos, tile, slot, takeFullStack);
        init();
        if (!available || sdNetwork == null || ctorBlockClickMessage == null) return TakeResult.UNKNOWN;
        int side = getFrontSide(tile);
        float[] hit = computeHitCoordsForSlot(mc.theWorld, pos, tile, slot);
        float hx = hit[0], hy = hit[1], hz = hit[2];
        try {
            // 抽屉消息自带命中点，只有允许自动转向时才需要转动本地镜头。
            InputOverrideHandler input = NavigationEngine.get().input();
            if (!input.keepsPlayerView()) {
                net.minecraft.util.Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
                input.faceInteraction(mc.thePlayer, com.gtnhrts.navigation.api.Rotation.lookAt(
                        eye.xCoord, eye.yCoord, eye.zCoord, pos.x + hx, pos.y + hy, pos.z + hz));
            }
            mc.thePlayer.swingItem();

            // StorageDrawers 服务端判定逻辑：takeStack = (player.isSneaking() != invertShift)
            boolean invertShift = (takeFullStack != mc.thePlayer.isSneaking());
            Object msg = ctorBlockClickMessage.newInstance(
                    pos.x, pos.y, pos.z, side, hx, hy, hz, invertShift, false);
            sdNetwork.sendToServer((IMessage) msg);
            return TakeResult.SENT;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[StorageDrawerBridge] Failed to send drawer take click @{}: {}", pos, t.toString());
            return TakeResult.UNKNOWN;
        }
    }
}
