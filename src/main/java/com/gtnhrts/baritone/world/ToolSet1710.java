package com.gtnhrts.baritone.world;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.execution.GtnhToolMatcher;
import net.minecraft.block.Block;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.world.World;
import net.minecraftforge.common.ForgeHooks;

/**
 * 适配 GTNH 的 1.7.10 工具选择器。
 * 使用感知坐标的方块硬度与 ForgeHooks.canHarvestBlock，从而准确评估格雷科技 TileEntity 矿石
 * 以及未继承原版 ItemTool 的格雷科技 / 匠魂工具。
 */
public final class ToolSet1710 {
    private ToolSet1710() {}

    public static int getBestHotbarSlot(EntityPlayerSP player, World world, int x, int y, int z) {
        return getBestHotbarSlot(player, world, x, y, z, false);
    }

    public static int getBestHotbarSlot(EntityPlayerSP player, World world, int x, int y, int z, boolean singleBlock) {
        if (player == null || player.inventory == null || world == null) return 0;
        Block block = world.getBlock(x, y, z);
        if (block == null) return player.inventory.currentItem;
        int meta = world.getBlockMetadata(x, y, z);
        float hardness = block.getBlockHardness(world, x, y, z);
        int origSlot = player.inventory.currentItem;

        boolean onClientMainThread = false;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            onClientMainThread = mc != null && mc.func_152345_ab();
        } catch (Throwable ignored) {}

        int bestSlot = singleBlock ? -1 : origSlot;
        boolean bestCanHarvest = false;
        float bestRate = -1.0F;

        if (onClientMainThread) {
            try {
                for (int slot = 0; slot < 9; slot++) {
                    ItemStack stack = player.inventory.getStackInSlot(slot);
                    if (stack != null && stack.getItem() instanceof ItemSword) {
                        continue;
                    }
                    if (isBrokenOrNearBreaking(stack) || (singleBlock && GtnhToolMatcher.isAreaOfEffectTool(stack))) {
                        continue;
                    }
                    player.inventory.currentItem = slot;
                    boolean canHarvest = block.getMaterial().isToolNotRequired()
                            || ForgeHooks.canHarvestBlock(block, player, meta);
                    float rate = computeBreakRatePerTick(player, world, block, meta, x, y, z, stack, canHarvest);
                    if (rate <= 0.0F || (singleBlock && !canHarvest && !player.capabilities.isCreativeMode)) {
                        continue;
                    }
                    if ((canHarvest && !bestCanHarvest) || (canHarvest == bestCanHarvest && rate > bestRate)) {
                        bestCanHarvest = canHarvest;
                        bestRate = rate;
                        bestSlot = slot;
                    }
                }
            } finally {
                player.inventory.currentItem = origSlot;
            }
        } else {
            for (int slot = 0; slot < 9; slot++) {
                ItemStack stack = player.inventory.getStackInSlot(slot);
                if (stack != null && stack.getItem() instanceof ItemSword) {
                    continue;
                }
                if (isBrokenOrNearBreaking(stack) || (singleBlock && GtnhToolMatcher.isAreaOfEffectTool(stack))) {
                    continue;
                }
                boolean canHarvest = canStackHarvestBlockReadOnly(block, meta, stack);
                float rate = computeStackBreakRateReadOnly(player, block, meta, hardness, stack, canHarvest);
                if (rate <= 0.0F || (singleBlock && !canHarvest && !player.capabilities.isCreativeMode)) {
                    continue;
                }
                if ((canHarvest && !bestCanHarvest) || (canHarvest == bestCanHarvest && rate > bestRate)) {
                    bestCanHarvest = canHarvest;
                    bestRate = rate;
                    bestSlot = slot;
                }
            }
        }
        return bestSlot;
    }

    /**
     * 可安全在 {@code gtnhrts-pathfinder} 后台 A* 线程中调用的线程安全挖掘耗时估算器：
     * 绝不修改 {@code player.inventory.currentItem}，也绝不触发仅限客户端主线程的 Forge 事件！
     */
    public static double estimateBreakTicks(EntityPlayerSP player, World world, int x, int y, int z) {
        if (player == null || player.inventory == null || world == null) return 1_000_000.0;
        Block block = world.getBlock(x, y, z);
        if (block == null) return 0.0;
        int meta = world.getBlockMetadata(x, y, z);
        return estimateBreakTicks(player, world, block, meta, x, y, z);
    }

    public static double estimateBreakTicks(EntityPlayerSP player, World world, Block block, int meta, int x, int y, int z) {
        if (player == null || player.inventory == null || world == null) return 1_000_000.0;
        if (block == null) return 0.0;
        float hardness = block.getBlockHardness(world, x, y, z);
        if (hardness < 0.0F) {
            return 1_000_000.0;
        }
        if (hardness == 0.0F) {
            return 1.0;
        }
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
            boolean canHarvest = canStackHarvestBlockReadOnly(block, meta, stack);
            float rate = computeStackBreakRateReadOnly(player, block, meta, hardness, stack, canHarvest);
            if (rate <= 0.0F) {
                continue;
            }
            if ((canHarvest && !bestCanHarvest) || (canHarvest == bestCanHarvest && rate > bestRate)) {
                bestCanHarvest = canHarvest;
                bestRate = rate;
            }
        }
        if (bestRate <= 0.0F) {
            return 1_000_000.0;
        }
        return Math.ceil(1.0 / bestRate) + 1.0;
    }

    public static boolean canStackHarvestBlock(Block block, int meta, ItemStack stack) {
        return canStackHarvestBlockReadOnly(block, meta, stack);
    }

    private static boolean canStackHarvestBlockReadOnly(Block block, int meta, ItemStack stack) {
        if (block == null) return false;
        if (block.getMaterial().isToolNotRequired()) return true;
        if (stack == null || stack.getItem() == null || isBrokenOrNearBreaking(stack)) return false;
        try {
            if (ForgeHooks.canToolHarvestBlock(block, meta, stack)) {
                return true;
            }
        } catch (Throwable ignored) {}
        try {
            String reqTool = block.getHarvestTool(meta);
            if (reqTool != null) {
                int reqLvl = block.getHarvestLevel(meta);
                int toolLvl = stack.getItem().getHarvestLevel(stack, reqTool);
                if (toolLvl < 0 && stack.hasTagCompound() && stack.getTagCompound().hasKey("InfiTool")) {
                    net.minecraft.nbt.NBTTagCompound infi = stack.getTagCompound().getCompoundTag("InfiTool");
                    java.util.Set<String> classes = stack.getItem().getToolClasses(stack);
                    if (classes != null && classes.contains(reqTool)) {
                        toolLvl = Math.max(infi.getInteger("HarvestLevel"), infi.getInteger("HarvestLevel2"));
                    }
                }
                if (toolLvl >= 0) {
                    return toolLvl >= reqLvl;
                }
            }
            if (stack.getItem().canHarvestBlock(block, stack)) {
                return true;
            }
            return stack.getItem().getDigSpeed(stack, block, meta) > 1.5F && reqTool != null && block.getHarvestLevel(meta) <= 1;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static float computeStackBreakRateReadOnly(EntityPlayerSP player,
                                                       Block block,
                                                       int meta,
                                                       float hardness,
                                                       ItemStack stack,
                                                       boolean canHarvest) {
        if (hardness < 0.0F) return 0.0F;
        if (hardness == 0.0F) return 1.0F;
        float speed = 1.0F;
        if (stack != null && stack.getItem() != null) {
            try {
                speed = stack.getItem().getDigSpeed(stack, block, meta);
            } catch (Throwable ignored) {
                speed = 1.0F;
            }
            if (speed > 1.0F) {
                try {
                    int eff = EnchantmentHelper.getEnchantmentLevel(Enchantment.efficiency.effectId, stack);
                    if (eff > 0) {
                        speed += eff * eff + 1;
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (player != null) {
            try {
                if (player.isPotionActive(net.minecraft.potion.Potion.digSpeed)) {
                    int amp = player.getActivePotionEffect(net.minecraft.potion.Potion.digSpeed).getAmplifier();
                    speed *= 1.0F + (amp + 1) * 0.2F;
                }
                if (player.isPotionActive(net.minecraft.potion.Potion.digSlowdown)) {
                    int amp = player.getActivePotionEffect(net.minecraft.potion.Potion.digSlowdown).getAmplifier();
                    speed *= Math.max(0.05F, 1.0F - (amp + 1) * 0.2F);
                }
            } catch (Throwable ignored) {}
        }
        if (speed <= 0.0F) return 0.0F;
        float divisor = canHarvest ? 30.0F : 100.0F;
        return speed / hardness / divisor;
    }

    public static boolean isNearBreaking(ItemStack stack) {
        return isBrokenOrNearBreaking(stack);
    }

    public static boolean isBrokenOrNearBreaking(ItemStack stack) {
        if (stack == null || stack.getItem() == null) {
            return false;
        }
        // 1. 匠魂 / IguanaTweaks 工具（读取 InfiTool NBT：Broken、Damage、TotalDurability）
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
        // 2. GregTech 5u MetaGeneratedTool 的 NBT 耐久度（GT.ToolStats：Damage / MaxDamage）
        // Bug #10：GT5u 每次容器合成会扣除约 100 点放大后的 Damage/MaxDamage（单次合成消耗 50–400 点！），
        // 因此原先按原始剩余值 <= 5 判定会导致仅剩 50 点内部耐久的工具在合成中途碎裂！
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
        // 在 GTNH（IguanaTweaks）中，被禁用的原版镐/工具其 maxDamage == 1，应直接视为不可用！
        if (max <= 1) {
            return stack.getItem() instanceof net.minecraft.item.ItemTool;
        }
        int remaining = max - stack.getItemDamage();
        return remaining <= RtsConfig.toolMinDurability;
    }

    /**
     * 判断非匠魂的 GT5u {@code MetaGeneratedTool}（如研钵、锻造锤）是否仍具备至少完成 1 次单格容器合成的真实耐久。
     * 当工具进入濒临损坏区（{@code isNearBreaking == true}）但仍可完成最后 1..4 次单次合成时，
     * 允许 {@code CraftStationAction} 以单批安全上限（{@code safeBatchCap = 1}）用尽其剩余寿命直至自然碎裂消失，
     * 避免将未碎裂的残血 GT 工具反复退回背包并提前复制出 6–7 把重复工具！
     */
    public static boolean canCompleteSingleGtContainerCraft(ItemStack stack) {
        if (stack == null || stack.getItem() == null || !stack.hasTagCompound()) {
            return false;
        }
        net.minecraft.nbt.NBTTagCompound tag = stack.getTagCompound();
        // 匠魂工具（InfiTool）必须严格保留濒临碎裂保护以供修理，绝不可用尽碎裂；仅对 GT5u MetaGeneratedTool 放行
        if (tag.hasKey("InfiTool") || !tag.hasKey("GT.ToolStats")) {
            return false;
        }
        net.minecraft.nbt.NBTTagCompound stats = tag.getCompoundTag("GT.ToolStats");
        // 兼容 GT5u 不同版本 NBT 中 Long 或 Integer 编码的 MaxDamage / Damage 字段
        long maxDmg = stats.getLong("MaxDamage");
        if (maxDmg <= 0) maxDmg = stats.getInteger("MaxDamage");
        long dmg = stats.getLong("Damage");
        if (dmg <= 0) dmg = stats.getInteger("Damage");
        if (maxDmg <= 0) {
            return false;
        }
        int dmgPerCraft = readGtDamagePerCraft(stack);
        return DurabilityPolicy.canCompleteSingleGtCraft(dmg, maxDmg, dmgPerCraft);
    }

    /** 判断工具是否已彻底无法用于容器合成（已损坏、濒临碎裂的匠魂工具，或剩余耐久不足 1 次合成的 GT 工具）。 */
    public static boolean isUnusableForCrafting(ItemStack stack) {
        return isBrokenOrNearBreaking(stack) && !canCompleteSingleGtContainerCraft(stack);
    }

    /** 计算同类重复工具去重择优评分（健康工具严格优于濒临损坏工具，同档位按剩余耐久择优）。 */
    public static long getToolRetentionScore(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return -1L;
        boolean unusable = isUnusableForCrafting(stack);
        boolean nearBreaking = isBrokenOrNearBreaking(stack);
        if (stack.hasTagCompound() && stack.getTagCompound().hasKey("InfiTool")) {
            net.minecraft.nbt.NBTTagCompound infi = stack.getTagCompound().getCompoundTag("InfiTool");
            if (infi.getBoolean("Broken")) return -1L;
            long rem = Math.max(0L, (long) infi.getInteger("TotalDurability") - (long) infi.getInteger("Damage"));
            return DurabilityPolicy.computeToolRetentionScore(unusable, nearBreaking, rem);
        }
        if (stack.hasTagCompound() && stack.getTagCompound().hasKey("GT.ToolStats")) {
            net.minecraft.nbt.NBTTagCompound stats = stack.getTagCompound().getCompoundTag("GT.ToolStats");
            long maxDmg = stats.getLong("MaxDamage");
            if (maxDmg <= 0) maxDmg = stats.getInteger("MaxDamage");
            long dmg = stats.getLong("Damage");
            if (dmg <= 0) dmg = stats.getInteger("Damage");
            long rem = maxDmg > 0 ? Math.max(0L, maxDmg - dmg) : 100_000L;
            return DurabilityPolicy.computeToolRetentionScore(unusable, nearBreaking, rem);
        }
        if (stack.isItemStackDamageable() && stack.getMaxDamage() > 1) {
            long rem = Math.max(0L, (long) stack.getMaxDamage() - (long) stack.getItemDamage());
            return DurabilityPolicy.computeToolRetentionScore(unusable, nearBreaking, rem);
        }
        return DurabilityPolicy.computeToolRetentionScore(unusable, nearBreaking, 100_000L);
    }

    /** 纯 Java 无头可测试的 GT5u 工具耐久保护逻辑（零 Minecraft 类引用，Bug #10 & FIX-010）。 */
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

        /**
         * 判断 GT5u 工具剩余内部耐久是否足以支撑至少 1 次容器合成（GT5u 最小单次损耗按 100 内部单位兜底）。
         */
        public static boolean canCompleteSingleGtCraft(long dmg, long maxDmg, int damagePerCraft) {
            if (maxDmg <= 0) return false;
            long remaining = maxDmg - dmg;
            int perCraft = Math.max(100, damagePerCraft);
            return remaining >= perCraft;
        }

        /**
         * 计算工具留存与提取优先级评分：
         * <ul>
         *   <li>彻底无法用于合成（{@code unusableForCrafting}）返回 {@code -1L}；</li>
         *   <li>健康工具附加 {@code 1_000_000_000L} 基础分，严格优先于濒临损坏但仍可单次收尾的残血工具（{@code 0L} 基础分）；</li>
         *   <li>同一健康档位内按钳制后的剩余耐久 {@code [0, 900_000_000]} 择优。</li>
         * </ul>
         */
        public static long computeToolRetentionScore(boolean unusableForCrafting,
                                                     boolean nearBreaking,
                                                     long remainingDurability) {
            if (unusableForCrafting) {
                return -1L;
            }
            long clampedRem = Math.max(0L, Math.min(900_000_000L, remainingDurability));
            return (nearBreaking ? 0L : 1_000_000_000L) + clampedRem;
        }
    }

    public static boolean isGtToolDurabilityLow(long dmg, long maxDmg, int damagePerCraft, int minCrafts) {
        return DurabilityPolicy.isGtToolDurabilityLow(dmg, maxDmg, damagePerCraft, minCrafts);
    }

    /** 估算 {@code stack} 在触及濒临损坏阈值之前，还能在合成格中安全使用的剩余次数。 */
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

        // Forge 1.7.10 的 getBreakSpeed 会完整计入 Item.getDigSpeed(stack, block, meta)、效率附魔、急迫效果及 IguanaTweaks 修正！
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
