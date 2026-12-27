package com.gtnhrts.production.execution.gui;

import com.gtnhrts.production.execution.actions.CompartmentProxyHelper.BinnieSyncPolicy;

import java.lang.ref.WeakReference;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;

/** Fresh chests, paged compartments and linked workbenches may have placeholder slots until the last S30.
 * This only qualifies a cache observation. It never grants click or window ownership. */
public final class ChestWindowSync {
    private static volatile ChestWindowSync last;
    private final WeakReference<Container> window;
    private final int number, size;

    private ChestWindowSync(Container open, int slots) {
        window = new WeakReference<>(open);
        number = open.windowId;
        size = slots;
    }

    private static boolean requiresFullSync(Container open) {
        if (open == null) return false;
        if (open.getClass() == ContainerChest.class) return true;
        String name = open.getClass().getName();
        return name.equals("ganymedes01.etfuturum.inventory.ContainerChestGeneric")
                || BinnieSyncPolicy.isBinnieContainerClass(name)
                || BinnieSyncPolicy.isCraftingStationContainerClass(name);
    }

    public static void applied(Container open, int number, int slots) {
        if (open != null && number > 0 && slots > 0 && open.windowId == number && slots == open.inventorySlots.size())
            last = new ChestWindowSync(open, slots);
    }

    public static boolean waiting(Container open) {
        return requiresFullSync(open) && !received(open);
    }

    /** Explicit inspections also require a full inventory for modded slot windows. */
    public static boolean received(Container open) {
        ChestWindowSync current = last;
        return open != null && current != null && current.window.get() == open && current.number == open.windowId
                && current.size == open.inventorySlots.size();
    }
}
