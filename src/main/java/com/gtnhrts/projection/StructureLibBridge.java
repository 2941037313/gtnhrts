package com.gtnhrts.projection;

import com.gtnhrts.recipe.ItemKey;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.lang.reflect.Method;

/**
 * Pure-client soft-reflection bridge to GTNH 2.9.0's built-in {@code structurelib} + {@code structurecompat}.
 *
 * <p>Detects whether a placed multiblock controller implements {@code ISurvivalConstructable} /
 * {@code IConstructableProvider} / {@code IMultiblockInfoContainer}, finds the StructureLib Hologram Projector
 * ({@code structurelib:item.structurelib.constructableTrigger}), and reads the server's configured auto-place
 * click interval so {@link com.gtnhrts.execution.actions.StructureLibAutoBuildAction} can drive GTNH's native
 * AE2-backed multiblock auto-builder seamlessly.</p>
 */
public final class StructureLibBridge {
    public static final String PROJECTOR_REGISTRY_ID = "structurelib:item.structurelib.constructableTrigger";

    private static boolean initDone;
    private static boolean available;
    private static Class<?> clsIConstructable;
    private static Class<?> clsISurvivalConstructable;
    private static Class<?> clsIConstructableProvider;
    private static Class<?> clsIMultiblockInfoContainer;
    private static Class<?> clsItemTrigger;
    private static Method mGetConstructable;
    private static Method mInfoContains;
    private static Object configInstance;
    private static Method mGetAutoPlaceInterval;
    private static Method mGetAutoPlaceBudget;

    private StructureLibBridge() {}

    private static void ensureInit() {
        if (initDone) return;
        initDone = true;
        try {
            clsIConstructable = Class.forName("com.gtnewhorizon.structurelib.alignment.constructable.IConstructable");
            clsISurvivalConstructable = Class.forName("com.gtnewhorizon.structurelib.alignment.constructable.ISurvivalConstructable");
            clsIConstructableProvider = Class.forName("com.gtnewhorizon.structurelib.alignment.constructable.IConstructableProvider");
            clsIMultiblockInfoContainer = Class.forName("com.gtnewhorizon.structurelib.alignment.constructable.IMultiblockInfoContainer");
            clsItemTrigger = Class.forName("com.gtnewhorizon.structurelib.item.ItemConstructableTrigger");
            mGetConstructable = clsIConstructableProvider.getMethod("getConstructable");
            mInfoContains = clsIMultiblockInfoContainer.getMethod("contains", Class.class);
            try {
                Class<?> cfgCls = Class.forName("com.gtnewhorizon.structurelib.ConfigurationHandler");
                configInstance = cfgCls.getField("INSTANCE").get(null);
                mGetAutoPlaceInterval = cfgCls.getMethod("getAutoPlaceInterval");
                mGetAutoPlaceBudget = cfgCls.getMethod("getAutoPlaceBudget");
            } catch (Throwable ignored) {}
            available = true;
        } catch (Throwable ignored) {
            available = false;
        }
    }

    public static boolean isAvailable() {
        ensureInit();
        return available;
    }

    /** Returns true if {@code te} is a StructureLib-buildable multiblock controller in Survival mode. */
    public static boolean isSurvivalConstructableController(TileEntity te) {
        if (te == null || te.isInvalid()) return false;
        ensureInit();
        if (!available) return false;
        try {
            if (clsIConstructableProvider.isInstance(te)) {
                Object c = mGetConstructable.invoke(te);
                if (c != null && clsISurvivalConstructable.isInstance(c)) {
                    return true;
                }
            }
            if (clsISurvivalConstructable.isInstance(te)) {
                return true;
            }
            // GT5u BaseMetaTileEntity / CommonBaseMetaTileEntity exposes its controller via getMetaTileEntity()
            try {
                Method mGetMte = te.getClass().getMethod("getMetaTileEntity");
                Object mte = mGetMte.invoke(te);
                if (mte != null && clsISurvivalConstructable.isInstance(mte)) {
                    return true;
                }
            } catch (NoSuchMethodException ignored) {}
            if (mInfoContains != null) {
                Object has = mInfoContains.invoke(null, te.getClass());
                if (has instanceof Boolean && (Boolean) has) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static boolean isHologramProjector(ItemStack stack) {
        if (stack == null || stack.getItem() == null || stack.stackSize <= 0) return false;
        ensureInit();
        if (available && clsItemTrigger != null && clsItemTrigger.isInstance(stack.getItem())) {
            return true;
        }
        String reg = String.valueOf(Item.itemRegistry.getNameForObject(stack.getItem()));
        return PROJECTOR_REGISTRY_ID.equalsIgnoreCase(reg)
                || reg.toLowerCase().contains("constructabletrigger");
    }

    /** Finds a StructureLib Hologram Projector in player's main inventory ({@code 0..35}), or {@code -1}. */
    public static int findHologramProjectorSlot(EntityPlayer player) {
        if (player == null || player.inventory == null || player.inventory.mainInventory == null) return -1;
        for (int i = 0; i < player.inventory.mainInventory.length; i++) {
            if (isHologramProjector(player.inventory.mainInventory[i])) return i;
        }
        return -1;
    }

    /** Creates an {@link ItemStack} prototype for StructureLib Hologram Projector (for AE2 PacketPickBlock lookup). */
    public static ItemStack createHologramProjectorPrototype() {
        try {
            Item item = GameData.getItemRegistry().getObject(PROJECTOR_REGISTRY_ID);
            if (item != null) return new ItemStack(item, 1, 0);
        } catch (Throwable ignored) {}
        return null;
    }

    public static ItemKey getHologramProjectorKey() {
        ItemStack proto = createHologramProjectorPrototype();
        if (proto != null) {
            ItemKey k = com.gtnhrts.recipe.ItemKeyAdapter.fromStack(proto);
            if (k != null) return k;
        }
        return ItemKey.of(PROJECTOR_REGISTRY_ID, 0, "Multiblock Structure Hologram Projector");
    }

    /** Returns safe click interval in ms respecting StructureLib's configured {@code autoPlaceInterval}. */
    public static long getSafeAutoPlaceIntervalMs() {
        ensureInit();
        if (available && configInstance != null && mGetAutoPlaceInterval != null) {
            try {
                int cfg = ((Number) mGetAutoPlaceInterval.invoke(configInstance)).intValue();
                return Math.max(350L, cfg + 120L);
            } catch (Throwable ignored) {}
        }
        return 550L;
    }

    public static int getAutoPlaceBudget() {
        ensureInit();
        if (available && configInstance != null && mGetAutoPlaceBudget != null) {
            try {
                return Math.max(1, ((Number) mGetAutoPlaceBudget.invoke(configInstance)).intValue());
            } catch (Throwable ignored) {}
        }
        return 25;
    }
}
