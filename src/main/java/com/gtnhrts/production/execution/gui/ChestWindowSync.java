package com.gtnhrts.production.execution.gui;

import java.lang.ref.WeakReference;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;

/** A newly constructed vanilla chest is full of empty placeholders until S30 is applied.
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

    private static boolean vanilla(Container open) {
        return open != null && open.getClass() == ContainerChest.class;
    }

    public static void applied(Container open, int number, int slots) {
        if (open != null && number > 0 && open.windowId == number && slots == open.inventorySlots.size())
            last = new ChestWindowSync(open, slots);
    }

    public static boolean waiting(Container open) {
        return vanilla(open) && !received(open);
    }

    /** Explicit inspections also require a full inventory for modded slot windows. */
    public static boolean received(Container open) {
        ChestWindowSync current = last;
        return open != null && current != null && current.window.get() == open && current.number == open.windowId
                && current.size == open.inventorySlots.size();
    }
}
