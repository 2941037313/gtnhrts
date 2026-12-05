package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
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
 * Soft-reflection bridge for Storage Drawers (GTNH 2.9.0 / StorageDrawers 2.2.x).
 *
 * <p>Provides pure-client, 100% legit drawer inspection and item withdrawal using
 * Storage Drawers' official {@code BlockClickMessage} protocol (which enforces server-side
 * vanilla reach, facing, security, and {@code PlayerInteractEvent} checks on both
 * Singleplayer and unmodded GTNH multiplayer servers).</p>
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

    private static final float[][] UV_CANDIDATES = {
            {0.5F, 0.5F},
            {0.25F, 0.75F},
            {0.75F, 0.75F},
            {0.25F, 0.25F},
            {0.75F, 0.25F},
            {0.5F, 0.75F},
            {0.5F, 0.25F}
    };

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
    private static SimpleNetworkWrapper sdNetwork;
    private static Constructor<?> ctorBlockClickMessage;

    private StorageDrawerBridge() {}

    static boolean isControllerOrSlaveClass(Class<?> cls) {
        if (cls == null) return false;
        Boolean cached = CTRL_OR_SLAVE_CLASS_CACHE.get(cls);
        if (cached != null) return cached;
        String n = cls.getName();
        boolean match = n.contains("storagedrawers") && (n.contains("Controller") || n.contains("Slave"));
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

    /** Returns true if {@code te} is a Storage Drawers block (clickable drawer tile, not a generic chest). */
    public static boolean isDrawerTile(TileEntity te) {
        if (te == null) return false;
        init();
        if (!available) return false;
        return clsTileDrawers.isInstance(te);
    }

    /** Alias for {@link #isDrawerTile(TileEntity)}. */
    public static boolean isStorageDrawer(TileEntity te) {
        return isDrawerTile(te);
    }

    /**
     * Pure-client check: true if {@code te} natively syncs exact stored item/fluid counts to the client
     * (Storage Drawers, JABBA Better Barrels, or GT Super/Quantum Chests &amp; Tanks -> Tier 1 zero-open harvest!).
     */
    public static boolean isClientSyncedStorage(TileEntity te) {
        if (te == null) return false;
        return isDrawerGroup(te)
                || UnifiedStorageBridge.isJabbaBarrel(te)
                || UnifiedStorageBridge.isGtDigitalChest(te)
                || UnifiedStorageBridge.isGtDigitalTank(te);
    }

    /**
     * Pure-client read of exact stored item/fluid counts from any client-synced storage TileEntity
     * (Storage Drawers, JABBA Barrels, GT Super/Quantum Chests &amp; Tanks). Zero packets, zero GUI opens!
     */
    public static java.util.Map<ItemKey, Integer> readContents(TileEntity te) {
        java.util.Map<ItemKey, Integer> out = new java.util.LinkedHashMap<>();
        if (te == null) return out;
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
        return out;
    }

    /** Returns true if {@code te} implements {@code IDrawerGroup} (drawers, compacting drawers, controller/slave). */
    public static boolean isDrawerGroup(TileEntity te) {
        if (te == null) return false;
        init();
        if (!available) return false;
        return clsIDrawerGroup.isInstance(te);
    }

    /** Returns the front face side index (2=NORTH, 3=SOUTH, 4=WEST, 5=EAST) of a drawer tile. */
    public static int getFrontSide(TileEntity te) {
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

    /** Returns the display name of the first populated item in this drawer (or empty string if empty). */
    public static String getPrimaryItemDisplayName(TileEntity te) {
        if (!isDrawerGroup(te)) return "";
        try {
            int count = (Integer) mGetDrawerCount.invoke(te);
            for (int i = 0; i < count; i++) {
                if (mIsDrawerEnabled != null && !(Boolean) mIsDrawerEnabled.invoke(te, i)) continue;
                Object drawer = mGetDrawer.invoke(te, i);
                if (drawer == null) continue;
                ItemStack proto = (ItemStack) mGetStoredItemPrototype.invoke(drawer);
                int stored = readSafeCount(drawer);
                if (proto != null && proto.getItem() != null && stored > 0) {
                    return proto.getDisplayName();
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /** Finds the first populated drawer slot inside {@code te} matching {@code wanted}. */
    public static SlotMatch findMatchingSlot(TileEntity te, ItemKey wanted) {
        if (wanted == null || !isDrawerTile(te)) return null;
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

    /**
     * Computes exact local {@code (hitX, hitY, hitZ)} coordinates on the drawer's front face that resolve
     * to {@code targetSlot} via {@code BlockDrawers.getDrawerSlot(...)}.
     */
    public static float[] computeHitCoordsForSlot(World world, BlockPos3 pos, TileEntity te, int targetSlot) {
        int side = getFrontSide(te);
        int rot = getRotation(te);
        Block block = world != null ? world.getBlock(pos.x, pos.y, pos.z) : null;

        float[] fallback = facePoint(side, 0.5F, 0.5F);
        if (block == null || !clsBlockDrawers.isInstance(block) || mGetDrawerSlot == null) {
            return fallback;
        }

        for (float[] uv : UV_CANDIDATES) {
            float[] hit = facePoint(side, uv[0], uv[1]);
            try {
                int resolved = (drawerSlotParamCount == 5)
                        ? (Integer) mGetDrawerSlot.invoke(block, side, rot, hit[0], hit[1], hit[2])
                        : (Integer) mGetDrawerSlot.invoke(block, side, hit[0], hit[1], hit[2]);
                if (resolved == targetSlot) {
                    return hit;
                }
            } catch (Throwable ignored) {}
        }
        return fallback;
    }

    private static float[] facePoint(int side, float u, float v) {
        switch (side) {
            case 0: return new float[] {u, 0.01F, v};          // DOWN
            case 1: return new float[] {u, 0.99F, v};          // UP
            case 2: return new float[] {1.0F - u, v, 0.01F};   // NORTH (-Z)
            case 3: return new float[] {u, v, 0.99F};          // SOUTH (+Z)
            case 4: return new float[] {0.01F, v, u};          // WEST (-X)
            case 5: return new float[] {0.99F, v, 1.0F - u};   // EAST (+X)
            default: return new float[] {0.5F, 0.5F, 0.99F};
        }
    }

    /**
     * Aims the player legitimately at the drawer front face, swings arm, and sends Storage Drawers'
     * official {@code BlockClickMessage} to withdraw either 1 item or 1 full stack.
     */
    public static boolean sendTakeClick(Minecraft mc, BlockPos3 pos, int side,
                                        float hx, float hy, float hz, boolean takeFullStack) {
        init();
        if (!available || sdNetwork == null || ctorBlockClickMessage == null
                || mc == null || mc.thePlayer == null) {
            return false;
        }
        try {
            // Aim player look vector directly at the clicked drawer quadrant
            double dx = (pos.x + hx) - mc.thePlayer.posX;
            double dy = (pos.y + hy) - (mc.thePlayer.posY + mc.thePlayer.getEyeHeight());
            double dz = (pos.z + hz) - mc.thePlayer.posZ;
            double horiz = Math.sqrt(dx * dx + dz * dz);
            mc.thePlayer.rotationYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0D);
            mc.thePlayer.rotationPitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.max(1e-4D, horiz))));
            mc.thePlayer.swingItem();

            // StorageDrawers server computes: takeStack = (player.isSneaking() != invertShift)
            boolean invertShift = (takeFullStack != mc.thePlayer.isSneaking());
            Object msg = ctorBlockClickMessage.newInstance(
                    pos.x, pos.y, pos.z, side, hx, hy, hz, invertShift, false);
            sdNetwork.sendToServer((IMessage) msg);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[StorageDrawerBridge] Failed to send drawer take click @{}: {}", pos, t.toString());
            return false;
        }
    }
}
