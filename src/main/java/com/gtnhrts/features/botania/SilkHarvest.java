package com.gtnhrts.features.botania;

import com.gtnhrts.building.projection.DemolitionManager;
import com.gtnhrts.compat.botania.BotaniaBridge.RecipeInfo;
import com.gtnhrts.mixin.early.MixinPlayerControllerMP;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.control.NavigationInputBridge;
import com.gtnhrts.production.execution.GtnhToolMatcher;
import net.minecraft.client.Minecraft;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.ForgeHooks;

/** The generic fast-tool selector could swap out Silk Touch when mining packed ice or a snow block. */
final class SilkHarvest {
    private final DemolitionManager.DemolitionTarget original;
    private final ItemStack tool;
    private boolean started;
    private int ticks;

    SilkHarvest(DemolitionManager.DemolitionTarget original, ItemStack held) {
        this.original = original;
        this.tool = held.copy();
    }

    static boolean suitable(int silkLevel, boolean usable, boolean aoe, boolean harvestable) {
        return silkLevel > 0 && usable && !aoe && harvestable;
    }

    static int findTool(Minecraft mc, RecipeInfo recipe) {
        var block = recipe.purifiedBlock();
        var slots = mc.thePlayer.inventory.mainInventory;
        int meta = recipe.output.meta;
        for (int i = 0; i < slots.length; i++) {
            var tool = slots[i];
            if (tool == null || !tool.hasTagCompound()) continue;
            int silk = EnchantmentHelper.getEnchantmentLevel(Enchantment.silkTouch.effectId, tool);
            if (silk > 0 && suitable(silk, GtnhToolMatcher.isToolStackUsable(tool), GtnhToolMatcher.isAreaOfEffectTool(tool),
                    block.getMaterial().isToolNotRequired() || ForgeHooks.canToolHarvestBlock(block, meta, tool)
                            || tool.func_150998_b(block))) return i;
        }
        return -1;
    }

    boolean tick(Minecraft mc) {
        var pos = original.pos;
        var held = mc.thePlayer.getCurrentEquippedItem();
        if (++ticks > 400 || !original.validIn(mc.theWorld) || !ItemStack.areItemStacksEqual(tool, held)
                || !EnchantmentHelper.getSilkTouchModifier(mc.thePlayer)
                || !GtnhToolMatcher.isToolStackUsable(held) || GtnhToolMatcher.isAreaOfEffectTool(held)) return false;
        var block = mc.theWorld.getBlock(pos.x, pos.y, pos.z);
        int meta = mc.theWorld.getBlockMetadata(pos.x, pos.y, pos.z);
        var aim = InputOverrideHandler.findReachableBlockHit(mc, pos);
        if (aim == null || !block.canSilkHarvest(mc.theWorld, mc.thePlayer, pos.x, pos.y, pos.z, meta)
                || !block.canHarvestBlock(mc.thePlayer, meta)
                || !mc.thePlayer.canPlayerEdit(pos.x, pos.y, pos.z, aim.hit.sideHit, held)) return false;
        var controller = (MixinPlayerControllerMP) mc.playerController;
        NavigationInputBridge.setBreakingBlock(true);
        if (!started || !controller.gtnhrts$isHittingBlock()) {
            started = true;
            InputOverrideHandler.syncPlayerPosAndLookPacket(mc, aim.rotation);
            mc.playerController.clickBlock(pos.x, pos.y, pos.z, aim.hit.sideHit);
        } else {
            mc.playerController.onPlayerDamageBlock(pos.x, pos.y, pos.z, aim.hit.sideHit);
        }
        mc.thePlayer.swingItem();
        return true;
    }

    void cancel(Minecraft mc) {
        if (!started) return;
        NavigationInputBridge.setBreakingBlock(false);
        if (mc != null && mc.playerController != null) mc.playerController.resetBlockRemoving();
        started = false;
    }
}
