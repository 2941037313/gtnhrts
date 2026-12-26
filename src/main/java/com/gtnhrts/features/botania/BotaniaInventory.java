package com.gtnhrts.features.botania;

import com.gtnhrts.compat.botania.BotaniaBridge.Kind;
import com.gtnhrts.compat.botania.BotaniaBridge.RecipeInfo;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class BotaniaInventory {
    private BotaniaInventory() {}

    /** A custom name, enchantment, stored fluid, etc. must not be erased by an ore-equivalent recipe. */
    static boolean usable(ItemStack stack, ItemKey item, RecipeInfo recipe) {
        if (stack == null || item == null || stack.stackSize < 1 || !ItemKeyAdapter.stackMatches(stack, item)) return false;
        if (recipe.isWand(item)) return true; // tool, never consumed
        if (item.equals(recipe.waterBucket)) return stack.getItem() == Items.water_bucket && stack.stackSize == 1;
        if (stack.isItemDamaged()) return false;
        if (stack.hasTagCompound() && !stack.getTagCompound().hasNoTags()) {
            if (!item.registryId.contains("#nbt=")) return false;
            ItemStack required = ItemKeyAdapter.toStack(item, 1);
            return required != null && ItemStack.areItemStackTagsEqual(stack, required);
        }
        return true;
    }

    static Map<ItemKey, Integer> carried(Minecraft mc, RecipeInfo recipe) {
        var items = new LinkedHashMap<ItemKey, Integer>();
        for (ItemStack stack : mc.thePlayer.inventory.mainInventory) {
            if (stack == null || stack.getItem() == null) continue;
            ItemKey item = ItemKeyAdapter.fromStack(stack);
            if (usable(stack, item, recipe)) items.merge(item, stack.stackSize, Integer::sum);
        }
        return items;
    }

    static Map<ItemKey, Integer> withStorage(Map<ItemKey, Integer> carried) {
        Map<ItemKey, Integer> stock = new LinkedHashMap<>(carried);
        // Same permission, line-output and shared-network filtering as DirectFetchAction.
        for (var items : StationRegistry.get().getStorageContentsSnapshot().values()) {
            items.forEach((item, count) -> {
                if (item != null && !item.isFluid() && !item.isSmelteryFluid() && count > 0)
                    stock.merge(item, count, (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
            });
        }
        return stock;
    }

    static int find(Minecraft mc, RecipeInfo recipe, ItemKey item) {
        ItemStack[] slots = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < slots.length; i++) if (usable(slots[i], item, recipe)) return i;
        return -1;
    }

    static int count(Minecraft mc, ItemKey key) {
        int count = 0;
        for (ItemStack stack : mc.thePlayer.inventory.mainInventory) {
            if (stack != null && ItemKeyAdapter.stackMatches(stack, key)) count += stack.stackSize;
        }
        return count;
    }

    static int outputCount(Minecraft mc, RecipeInfo recipe) {
        int count = 0;
        for (ItemStack stack : mc.thePlayer.inventory.mainInventory)
            if (recipe.isOutput(stack)) count += stack.stackSize;
        return count;
    }

    /** A main-inventory swap is its own action. Re-read the actual hand on a later tick. */
    static boolean equip(Minecraft mc, int slot) {
        var inv = mc.thePlayer.inventory;
        if (slot < 0 || inv.getItemStack() != null || mc.thePlayer.openContainer != mc.thePlayer.inventoryContainer) return false;
        if (slot >= 9) {
            int destination = 8;
            for (int i = 8; i >= 0; i--) {
                if (inv.mainInventory[i] == null) {
                    destination = i;
                    break;
                }
            }
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, destination, false);
            return false;
        }
        inv.currentItem = slot;
        mc.playerController.updateController();
        return true;
    }

    /** Simulate the selected round, including consumed finalizers, the empty bucket and reusable runes. */
    static boolean roomForResult(Minecraft mc, RecipeInfo recipe, List<ItemKey> items) {
        ItemStack[] slots = mc.thePlayer.inventory.mainInventory.clone();
        for (int i = 0; i < slots.length; i++) if (slots[i] != null) slots[i] = slots[i].copy();
        for (ItemKey item : items) {
            if (recipe.isWand(item) || recipe.returnsRune(item)) continue;
            boolean consumed = false;
            for (int i = 0; i < slots.length; i++) {
                if (!usable(slots[i], item, recipe)) continue;
                if (item.equals(recipe.waterBucket)) slots[i] = new ItemStack(Items.bucket);
                else if (--slots[i].stackSize == 0) slots[i] = null;
                consumed = true;
                break;
            }
            if (!consumed) return false;
        }
        ItemStack result = recipe.outputStack();
        int remaining = recipe.outputCount * (recipe.kind == Kind.PURE_DAISY ? items.size() : 1);
        for (ItemStack slot : slots) {
            if (slot == null) remaining -= result.getMaxStackSize();
            else if (recipe.isOutput(slot)) remaining -= Math.max(0, result.getMaxStackSize() - slot.stackSize);
            if (remaining <= 0) return true;
        }
        return false;
    }
}
