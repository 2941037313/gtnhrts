package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class HotDepositSlotTest {
    @Test
    void openingChestRechecksPlayerSlotAndCurrentHeatProtection() {
        InventoryPlayer player = new InventoryPlayer(null);
        var window = new ContainerChest(player, new InventoryBasic("box", false, 27));
        var slots = ContainerSlotAdapter.inspect(window, null, null).playerSlots;
        Item ingot = new Item();
        player.setInventorySlotContents(5, new ItemStack(ingot, 3, 12080));
        player.setInventorySlotContents(9, new ItemStack(ingot, 1, 12080));
        // 只替换需要 GT 和玩家装备的温度判定，槽位映射和物品栈使用真实容器。
        Function<ItemStack, ItemKey> unprotected = stack -> stack.getItemDamage() >= 12000
                ? ItemKey.of("gregtech:gt.metaitem.01", stack.getItemDamage()) : null;
        StorageDepositAction trip = new StorageDepositAction(new BlockPos3(0, 64, 1), Set.of(), 36)
                .onlyHotSlots(Map.of(9, unprotected.apply(player.mainInventory[9])));
        Slot main = slots.stream().filter(slot -> slot.getSlotIndex() == 9).findFirst().orElseThrow();
        assertNotEquals(9, main.slotNumber);
        assertEquals(1, slots.stream().filter(slot -> trip.matchesSelectedSlot(slot, unprotected)).count());
        assertTrue(trip.matchesSelectedSlot(main, unprotected));
        assertFalse(trip.matchesSelectedSlot(main, stack -> null));
        player.setInventorySlotContents(9, new ItemStack(ingot, 1, 12028));
        assertFalse(trip.matchesSelectedSlot(main, unprotected));
        player.setInventorySlotContents(9, new ItemStack(ingot, 1, 11080));
        assertFalse(trip.matchesSelectedSlot(main, unprotected));
    }
}
