package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;

/** Ask the pack's sorter to sort the same group as a middle click on the main inventory. */
public final class BogoSorterBridge {
    private BogoSorterBridge() {}

    public static void sortMainInventory(EntityPlayer player) {
        Container inventory = player.inventoryContainer;
        if (inventory == null || player.openContainer != inventory || player.inventory.getItemStack() != null) return;
        var first = inventory.getSlotFromInventory(player.inventory, 9);
        if (first == null) return;
        try {
            Class<?> handler = Class.forName("com.cleanroommc.bogosorter.ClientEventHandler");
            Class<?> accessor = Class.forName("com.cleanroommc.bogosorter.mixins.early.minecraft.SlotAccessor");
            handler.getMethod("sort", Container.class, accessor, int.class)
                    .invoke(null, inventory, null, first.slotNumber);
        } catch (ClassNotFoundException absent) {
            // Optional. Leave the player's inventory alone if the pack has no sorter.
        } catch (ReflectiveOperationException | LinkageError incompatible) {
            GtnhRtsMod.LOG.debug("BogoSorter main inventory sort unavailable", incompatible);
        }
    }
}
