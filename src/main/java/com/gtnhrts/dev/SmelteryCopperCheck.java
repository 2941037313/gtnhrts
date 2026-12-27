package com.gtnhrts.dev;

import com.gtnhrts.production.recipe.ItemKeyAdapter;
import cpw.mods.fml.common.registry.GameRegistry;
import gregtech.api.util.GTOreDictUnificator;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.DimensionManager;

import java.util.Queue;
import java.util.function.BiConsumer;

/** Exercise the normal GT in-place ingot conversion between a confirmed pickup and smeltery loading. */
final class SmelteryCopperCheck {
    private final ItemStack copper = new ItemStack(GameRegistry.findItem("IC2", "itemIngot"), 1, 0);
    private final ItemStack unified = GTOreDictUnificator.get(true, copper.copy());
    private int seenTicks;
    private boolean converted;

    ItemStack input() { return copper.copy(); }

    void tick(Minecraft mc, Queue<Runnable> tasks) {
        if (converted || unified == null || unified.isItemEqual(copper)) return;
        var slots = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < slots.length; i++) {
            var stack = slots[i];
            if (stack == null || stack.stackSize != 1) continue;
            if (stack.isItemEqual(unified)) {
                converted = true;
                return;
            }
            if (!stack.isItemEqual(copper) || ++seenTicks != 7) continue;
            int index = i;
            tasks.add(() -> {
                var world = DimensionManager.getWorld(0);
                var player = (EntityPlayerMP) world.playerEntities.get(0);
                var original = player.inventory.mainInventory[index];
                if (original != null && original.stackSize == 1 && original.isItemEqual(copper)) {
                    GTOreDictUnificator.setStack(true, original);
                    player.openContainer.detectAndSendChanges();
                }
            });
        }
    }

    void verify(int remaining, BiConsumer<Boolean, String> check) {
        check.accept(converted, "One copper ingot converted on the way to the smeltery: "
                + ItemKeyAdapter.fromStack(copper) + " -> " + ItemKeyAdapter.fromStack(unified));
        check.accept(remaining == 15, "No duplicate copper withdrawal after conversion, remaining=" + remaining + "/16");
    }
}
