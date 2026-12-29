package com.gtnhrts.features.bloodmagic;

import com.gtnhrts.interaction.window.AutomationHotbar;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.item.EnumAction;
import net.minecraft.item.ItemFood;
import net.minecraft.item.ItemStack;

import java.util.Locale;
import java.util.Set;

/** 只发一次右键。以玩家同步的饱食度为准，避免把动画结束当作已经进食。 */
final class AltarMeal {
    enum Result { WAIT, ATE, BLOCKED }

    private static final Set<String> VANILLA = Set.of("bread", "apple", "melon", "carrot", "potato",
            "baked_potato", "cookie", "pumpkin_pie", "mushroom_stew", "cooked_beef", "cooked_chicken",
            "cooked_porkchop", "cooked_fish");
    private static final Set<String> MEALS = Set.of("bread", "toast", "sandwich", "burger", "pizza", "pie",
            "cake", "cookie", "soup", "stew", "salad", "pasta", "wrap", "taco", "burrito", "roll", "jam",
            "yogurt", "icecream", "muffin", "waffles", "pancakes", "cooked", "fries", "omelet", "dinner");
    private static final Set<String> FOODS = Set.of("foodBread", "foodToast", "foodSandwich", "foodBakedPotato",
            "foodApplePie", "foodCheeseburger", "foodHamburger", "foodPizza", "foodCookedBeef", "foodCookedPork");

    static boolean ordinary(ItemKey key) {
        if (key == null) return false;
        String id = key.registryId.toLowerCase(Locale.ROOT);
        if (id.startsWith("minecraft:")) {
            if (id.equals("minecraft:cooked_fish") && key.meta != 0 && key.meta != 1) return false;
            return VANILLA.contains(id.substring(10));
        }
        int split = id.indexOf(':');
        if (split < 0) return false;
        String name = id.substring(split + 1).replace("_", "");
        if (name.startsWith("raw") || name.contains("meatraw") || name.contains("rotten")
                || name.contains("poison") || name.contains("spidereye") || name.contains("gold")
                || name.contains("puffer") || name.contains("zombie") || name.contains("toxic")
                || name.contains("netherstar") || name.contains("ambrosia") || name.contains("epicbacon")
                || name.contains("enchanted") || name.contains("fishraw") || name.contains("beefraw")
                || name.contains("chickenraw") || name.contains("porkraw")) return false;
        if (id.startsWith("harvestcraft:") && name.endsWith("item")) {
            String dish = name.substring(0, name.length() - 4);
            return !dish.contains("rawmeat") && !dish.contains("jellyfish") && !dish.contains("royaljelly")
                    && (MEALS.stream().anyMatch(dish::endsWith) || key.oreTags.stream().anyMatch(FOODS::contains));
        }
        return (id.startsWith("gregtech:") || id.startsWith("dreamcraft:") || id.startsWith("etfuturum:"))
                && key.oreTags.stream().anyMatch(FOODS::contains);
    }

    static Result progress(int before, int food, int ticks, boolean using) {
        if (food > before || food >= 18) return Result.ATE;
        if (ticks >= 120 || !using && ticks >= 60) return Result.BLOCKED;
        return Result.WAIT;
    }

    private int slot = -1, main = -1, selected, before, ticks;
    private ItemStack food, displaced, using;
    private ItemKey lastFood;
    private net.minecraft.entity.player.EntityPlayer owner;

    boolean active() { return slot >= 0; }

    boolean holding(Minecraft mc) {
        return using != null && mc != null && mc.thePlayer == owner && mc.thePlayer.inventory.currentItem == slot
                && mc.thePlayer.getItemInUse() == using && mc.thePlayer.getHeldItem() == using;
    }

    private static ItemKey safe(ItemStack stack, ItemKey input) {
        if (stack == null || stack.stackSize <= 0 || stack.hasDisplayName() || stack.isItemEnchanted()
                || stack.getItemUseAction() != EnumAction.eat || ItemKeyAdapter.stackMatches(stack, input)) return null;
        ItemKey key = ItemKeyAdapter.fromStack(stack);
        if (!ordinary(key)) return null;
        if (stack.getItem() instanceof ItemFood edible) return edible.func_150905_g(stack) > 0 ? key : null;
        // GT 元物品按食物矿辞和实际右键动作识别，并不一定继承 ItemFood。
        return key.registryId.startsWith("gregtech:") && stack.getMaxItemUseDuration() > 0 ? key : null;
    }

    boolean start(Minecraft mc, ItemKey input) {
        if (!AutomationHotbar.ready(mc)) return false;
        var inv = mc.thePlayer.inventory;
        int candidate = -1;
        for (int i = 0; i < 36; i++) {
            var key = safe(inv.mainInventory[i], input);
            if (key == null || AutomationHotbar.locked(mc, i)) continue;
            candidate = i;
            if (!key.equals(lastFood)) break;
        }
        if (candidate < 0 || mc.thePlayer.isDead) return false;
        displaced = null;
        selected = inv.currentItem;
        before = mc.thePlayer.getFoodStats().getFoodLevel();
        ticks = 0;
        food = inv.mainInventory[candidate].copy();
        if (candidate >= 9) {
            int destination = AutomationHotbar.destination(mc);
            if (destination < 0) return false;
            displaced = ItemStack.copyItemStack(inv.mainInventory[destination]);
            if (!AutomationHotbar.swap(mc, candidate, destination)) return false;
            main = candidate;
            slot = destination;
        } else slot = candidate;
        owner = mc.thePlayer;
        inv.currentItem = slot;
        mc.playerController.updateController();
        return true;
    }

    Result tick(Minecraft mc, ItemKey input) {
        var player = mc.thePlayer;
        if (player != owner || player.isDead || player.inventory.currentItem != slot || player.inventory.getItemStack() != null
                || !AutomationHotbar.inventoryWindow(mc)) return Result.BLOCKED;
        ticks++;
        if (using == null) {
            if (ticks > 40) return Result.BLOCKED;
            if (ticks < 3 || !AutomationHotbar.ready(mc)) return Result.WAIT;
            ItemStack held = player.getHeldItem();
            if (!ItemStack.areItemStacksEqual(food, held) || safe(held, input) == null) return Result.BLOCKED;
            if (player.getFoodStats().getFoodLevel() >= 18) return Result.ATE;
            using = held;
            lastFood = ItemKeyAdapter.fromStack(held);
            InputOverrideHandler.sendUseItemFacing(mc, held, new Rotation(player.rotationYaw, -45));
        }
        var result = progress(before, player.getFoodStats().getFoodLevel(), ticks, holding(mc));
        // 饱食度可能先于物品使用结束同步，等到可以安全换回快捷栏再结束本次进食。
        if (result == Result.ATE && player.isUsingItem()) return ticks < 120 ? Result.WAIT : Result.BLOCKED;
        return result;
    }

    void stop(Minecraft mc) {
        if (!active()) return;
        if (mc != null && mc.thePlayer == owner && !owner.isDead && mc.playerController != null) {
            if (holding(mc)) mc.playerController.onStoppedUsingItem(mc.thePlayer);
            var inv = mc.thePlayer.inventory;
            if (inv.currentItem == slot) {
                inv.currentItem = selected;
                mc.playerController.updateController();
            }
            var rest = inv.mainInventory[slot];
            boolean unchanged = rest == null || (rest.isItemEqual(food) && ItemStack.areItemStackTagsEqual(food, rest)
                    && (rest.stackSize == food.stackSize || rest.stackSize == food.stackSize - 1))
                    || food.stackSize == 1 && rest.stackSize == 1 && rest.getItem() == net.minecraft.init.Items.bowl;
            if (main >= 9 && unchanged && ItemStack.areItemStacksEqual(inv.mainInventory[main], displaced))
                AutomationHotbar.swap(mc, main, slot);
        }
        slot = main = -1;
        food = displaced = using = null;
        owner = null;
    }
}
