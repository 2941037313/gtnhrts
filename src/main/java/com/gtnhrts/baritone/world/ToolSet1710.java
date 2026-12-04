package com.gtnhrts.baritone.world;

import com.gtnhrts.RtsConfig;
import net.minecraft.block.Block;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.world.World;
import net.minecraftforge.common.ForgeHooks;

/**
 * GTNH-aware 1.7.10 tool selector.
 * Uses coordinate-aware block hardness & ForgeHooks.canHarvestBlock so GregTech TileEntity ores
 * and GregTech / Tinkers' Construct tools (which do not extend vanilla ItemTool) are evaluated accurately.
 */
public final class ToolSet1710 {
    private ToolSet1710() {}

    public static int getBestHotbarSlot(EntityPlayerSP player, World world, int x, int y, int z) {
        if (player == null || world == null) return 0;
        Block block = world.getBlock(x, y, z);
        int meta = world.getBlockMetadata(x, y, z);
        int origSlot = player.inventory.currentItem;

        int bestSlot = origSlot;
        boolean bestCanHarvest = false;
        float bestRate = -1.0F;

        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = player.inventory.getStackInSlot(slot);
            if (stack != null && stack.getItem() instanceof ItemSword) {
                continue;
            }
            if (isBrokenOrNearBreaking(stack)) {
                continue;
            }

            player.inventory.currentItem = slot;
            boolean canHarvest = block.getMaterial().isToolNotRequired()
                    || ForgeHooks.canHarvestBlock(block, player, meta);
            float rate = computeBreakRatePerTick(player, world, block, meta, x, y, z, stack, canHarvest);
            if (rate <= 0.0F) {
                continue;
            }
            // Strictly prefer any tool that can actually harvest the block (e.g. Tinkers' Construct / GT tools
            // over IguanaTweaks-disabled vanilla pickaxes in GTNH!)
            if ((canHarvest && !bestCanHarvest) || (canHarvest == bestCanHarvest && rate > bestRate)) {
                bestCanHarvest = canHarvest;
                bestRate = rate;
                bestSlot = slot;
            }
        }

        player.inventory.currentItem = origSlot;
        return bestSlot;
    }

    public static double estimateBreakTicks(EntityPlayerSP player, World world, int x, int y, int z) {
        if (player == null || world == null) return 1_000_000.0;
        Block block = world.getBlock(x, y, z);
        float hardness = block.getBlockHardness(world, x, y, z);
        if (hardness < 0.0F) {
            return 1_000_000.0;
        }
        if (hardness == 0.0F) {
            return 1.0;
        }
        int bestSlot = getBestHotbarSlot(player, world, x, y, z);
        int origSlot = player.inventory.currentItem;
        player.inventory.currentItem = bestSlot;
        int meta = world.getBlockMetadata(x, y, z);
        boolean canHarvest = block.getMaterial().isToolNotRequired()
                || ForgeHooks.canHarvestBlock(block, player, meta);
        float rate = computeBreakRatePerTick(player, world, block, meta, x, y, z,
                player.inventory.getStackInSlot(bestSlot), canHarvest);
        player.inventory.currentItem = origSlot;

        if (rate <= 0.0F) {
            return 1_000_000.0;
        }
        return Math.ceil(1.0 / rate) + 1.0;
    }

    public static boolean isNearBreaking(ItemStack stack) {
        return isBrokenOrNearBreaking(stack);
    }

    public static boolean isBrokenOrNearBreaking(ItemStack stack) {
        if (stack == null || stack.getItem() == null) {
            return false;
        }
        // 1. Tinkers' Construct / IguanaTweaks tools (InfiTool NBT: Broken, Damage, TotalDurability)
        if (stack.hasTagCompound() && stack.getTagCompound().hasKey("InfiTool")) {
            net.minecraft.nbt.NBTTagCompound infi = stack.getTagCompound().getCompoundTag("InfiTool");
            if (infi.getBoolean("Broken")) {
                return true;
            }
            int totalDur = infi.getInteger("TotalDurability");
            int dmg = infi.getInteger("Damage");
            if (totalDur > 0 && (totalDur - dmg) <= RtsConfig.toolMinDurability) {
                return true;
            }
            return false;
        }
        // 2. GregTech 5u MetaGeneratedTool NBT durability (GT.ToolStats: Damage / MaxDamage)
        // Bug #10: GT5u scales Damage/MaxDamage by ~100 per container craft (50-400 per craft!),
        // so comparing raw remaining <= 5 allowed 50-durability tools to shatter mid-craft!
        if (stack.hasTagCompound() && stack.getTagCompound().hasKey("GT.ToolStats")) {
            net.minecraft.nbt.NBTTagCompound stats = stack.getTagCompound().getCompoundTag("GT.ToolStats");
            long maxDmg = stats.getLong("MaxDamage");
            if (maxDmg <= 0) maxDmg = stats.getInteger("MaxDamage");
            long dmg = stats.getLong("Damage");
            if (dmg <= 0) dmg = stats.getInteger("Damage");
            if (maxDmg > 0) {
                int dmgPerCraft = readGtDamagePerCraft(stack);
                return isGtToolDurabilityLow(dmg, maxDmg, dmgPerCraft, RtsConfig.toolMinDurability);
            }
            return false;
        }
        if (!stack.isItemStackDamageable()) {
            return false;
        }
        int max = stack.getMaxDamage();
        // In GTNH (IguanaTweaks), disabled vanilla pickaxes/tools have maxDamage == 1 -> treat as unusable!
        if (max <= 1) {
            return stack.getItem() instanceof net.minecraft.item.ItemTool;
        }
        int remaining = max - stack.getItemDamage();
        return remaining <= RtsConfig.toolMinDurability;
    }

    /** Pure-Java headless-testable GT5u durability guard (zero Minecraft class references, Bug #10). */
    public static final class DurabilityPolicy {
        private DurabilityPolicy() {}

        public static boolean isGtToolDurabilityLow(long dmg, long maxDmg, int damagePerCraft, int minCrafts) {
            if (maxDmg <= 0) return false;
            long remaining = maxDmg - dmg;
            if (remaining <= 0) return true;
            int perCraft = Math.max(100, damagePerCraft);
            long safeThreshold = Math.min(maxDmg / 5L, (long) Math.max(1, minCrafts) * (long) perCraft);
            long required = Math.max(perCraft, safeThreshold);
            return remaining < required;
        }
    }

    public static boolean isGtToolDurabilityLow(long dmg, long maxDmg, int damagePerCraft, int minCrafts) {
        return DurabilityPolicy.isGtToolDurabilityLow(dmg, maxDmg, damagePerCraft, minCrafts);
    }

    /** Estimates how many safe crafting-grid uses remain on {@code stack} before reaching near-breaking threshold. */
    public static int estimateSafeCraftUses(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return 64;
        if (isBrokenOrNearBreaking(stack)) return 0;
        if (stack.hasTagCompound() && stack.getTagCompound().hasKey("GT.ToolStats")) {
            net.minecraft.nbt.NBTTagCompound stats = stack.getTagCompound().getCompoundTag("GT.ToolStats");
            long maxDmg = stats.getLong("MaxDamage");
            if (maxDmg <= 0) maxDmg = stats.getInteger("MaxDamage");
            long dmg = stats.getLong("Damage");
            if (dmg <= 0) dmg = stats.getInteger("Damage");
            if (maxDmg > 0) {
                int perCraft = Math.max(100, readGtDamagePerCraft(stack));
                long threshold = Math.max(perCraft, Math.min(maxDmg / 5L, (long) Math.max(1, RtsConfig.toolMinDurability) * perCraft));
                long usable = Math.max(0L, (maxDmg - dmg) - threshold);
                return (int) Math.min(64L, Math.max(1L, usable / perCraft));
            }
        }
        if (stack.isItemStackDamageable() && stack.getMaxDamage() > 1) {
            int rem = (stack.getMaxDamage() - stack.getItemDamage()) - RtsConfig.toolMinDurability;
            return Math.max(1, Math.min(64, rem));
        }
        return 64;
    }

    private static int readGtDamagePerCraft(ItemStack stack) {
        try {
            java.lang.reflect.Method mStats = stack.getItem().getClass().getMethod("getToolStats", ItemStack.class);
            Object ts = mStats.invoke(stack.getItem(), stack);
            if (ts != null) {
                java.lang.reflect.Method mDmg = ts.getClass().getMethod("getToolDamagePerContainerCraft");
                Object v = mDmg.invoke(ts);
                if (v instanceof Number && ((Number) v).intValue() > 0) {
                    return ((Number) v).intValue();
                }
            }
        } catch (Throwable ignored) {}
        return 100;
    }

    private static float computeBreakRatePerTick(EntityPlayerSP player, World world, Block block, int meta,
                                                 int x, int y, int z, ItemStack stack, boolean canHarvest) {
        float hardness = block.getBlockHardness(world, x, y, z);
        if (hardness < 0.0F) return 0.0F;
        if (hardness == 0.0F) return 1.0F;

        // Forge 1.7.10 getBreakSpeed invokes Item.getDigSpeed(stack, block, meta) + Efficiency + Haste + IguanaTweaks!
        float speed;
        try {
            speed = player.getBreakSpeed(block, false, meta, x, y, z);
        } catch (Throwable ignored) {
            speed = stack != null ? stack.getItem().getDigSpeed(stack, block, meta) : 1.0F;
            if (speed > 1.0F && stack != null) {
                int eff = EnchantmentHelper.getEnchantmentLevel(Enchantment.efficiency.effectId, stack);
                if (eff > 0) {
                    speed += eff * eff + 1;
                }
            }
        }
        if (speed <= 0.0F) return 0.0F;
        float divisor = canHarvest ? 30.0F : 100.0F;
        return speed / hardness / divisor;
    }
}
