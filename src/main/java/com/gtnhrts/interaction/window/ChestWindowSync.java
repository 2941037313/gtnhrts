package com.gtnhrts.interaction.window;


import java.lang.ref.WeakReference;
import java.util.WeakHashMap;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;

/** Fresh chests, paged compartments and linked workbenches may have placeholder slots until the last S30.
 * This only qualifies a cache observation. It never grants click or window ownership. */
public final class ChestWindowSync {
    // A full update for another window must not erase the proof for a still-open compartment.
    private static final WeakHashMap<Container, ChestWindowSync> synced = new WeakHashMap<>();
    private final WeakReference<Container> window;
    private final int number, size;

    private ChestWindowSync(Container open, int slots) {
        window = new WeakReference<>(open);
        number = open.windowId;
        size = slots;
    }

    private static boolean requiresFullSync(Container open) {
        if (open == null) return false;
        if (open.getClass() == ContainerChest.class || open.getClass() == net.minecraft.inventory.ContainerHopper.class)
            return true;
        String name = open.getClass().getName();
        return name.equals("ganymedes01.etfuturum.inventory.ContainerChestGeneric")
                || BinnieSyncPolicy.isBinnieContainerClass(name)
                || BinnieSyncPolicy.isCraftingStationContainerClass(name);
    }

    public static synchronized void applied(Container open, int number, int slots) {
        if (open != null && number > 0 && slots > 0 && open.windowId == number && slots == open.inventorySlots.size())
            synced.put(open, new ChestWindowSync(open, slots));
    }

    public static boolean waiting(Container open) {
        return requiresFullSync(open) && !received(open);
    }

    /** Explicit inspections also require a full inventory for modded slot windows. */
    public static synchronized boolean received(Container open) {
        ChestWindowSync current = synced.get(open);
        return open != null && current != null && current.window.get() == open && current.number == open.windowId
                && current.size == open.inventorySlots.size();
    }
}
