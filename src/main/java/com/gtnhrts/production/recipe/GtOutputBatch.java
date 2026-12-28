package com.gtnhrts.production.recipe;

import gregtech.api.util.GTRecipe;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.function.IntUnaryOperator;

/** 同一批的必出产物可能跨多个物品槽或流体槽，规划用总量，匹配机器仍按实际槽数。 */
public record GtOutputBatch(int first, int amount, int slots) {
    /** 与 GT 的 NEI 展示共用基础概率。QFT 的聚焦电路和等离子体在运行时才会改变概率。 */
    public record Chances(int[] items, int[] fluids) {
        public static Chances forRecipe(String machine, GTRecipe recipe) {
            if ("gt.recipe.quantumforcesmelter".equals(machine)) {
                int items = recipe.mOutputs == null ? 0 : recipe.mOutputs.length;
                int fluids = recipe.mFluidOutputs == null ? 0 : recipe.mFluidOutputs.length;
                if (items + fluids > 1) return distributed(items, fluids);
            }
            return new Chances(recipe.mOutputChances, recipe.mFluidOutputChances);
        }

        static Chances distributed(int items, int fluids) {
            int[] base = new int[Math.max(items, fluids)];
            java.util.Arrays.fill(base, 10000 / (items + fluids));
            return new Chances(base, base);
        }

        int item(int slot) { return chance(items, slot); }
        int fluid(int slot) { return chance(fluids, slot); }
    }

    public static GtOutputBatch of(ItemStack[] outputs, int[] chances, int index) {
        ItemStack chosen = outputs[index];
        if (chosen == null || chosen.getItem() == null || chosen.stackSize <= 0)
            return new GtOutputBatch(index, 0, 0);
        return group(index, chosen.stackSize, outputs.length, chances,
                i -> sameOutput(chosen, outputs, chances, i) ? outputs[i].stackSize : 0);
    }

    public static GtOutputBatch ofFluid(FluidStack[] outputs, int[] chances, int index) {
        FluidStack chosen = outputs[index];
        if (chosen == null || chosen.getFluid() == null || chosen.amount <= 0)
            return new GtOutputBatch(index, 0, 0);
        return group(index, chosen.amount, outputs.length, chances,
                i -> sameFluid(chosen, outputs, chances, i) ? outputs[i].amount : 0);
    }

    private static GtOutputBatch group(int index, int count, int length, int[] chances, IntUnaryOperator matchingAmount) {
        if (length == 1 || !guaranteed(chances, index)) return new GtOutputBatch(index, count, 1);
        int first = index, slots = 1;
        long amount = count;
        for (int i = 0; i < length; i++) {
            if (i == index) continue;
            int extra = matchingAmount.applyAsInt(i);
            if (extra <= 0) continue;
            first = Math.min(first, i);
            amount += extra;
            slots++;
        }
        // An unrepresentable batch must not turn into a small, apparently valid order.
        return new GtOutputBatch(first, amount > Integer.MAX_VALUE ? 0 : (int) amount, slots);
    }

    boolean includes(ItemStack[] outputs, int[] chances, int index) {
        return index == first || slots > 1 && sameOutput(outputs[first], outputs, chances, index);
    }

    private static boolean sameOutput(ItemStack chosen, ItemStack[] outputs, int[] chances, int index) {
        ItemStack other = outputs[index];
        return other != null && other.stackSize > 0 && guaranteed(chances, index)
                && other.getItem() == chosen.getItem() && other.getItemDamage() == chosen.getItemDamage()
                && ItemStack.areItemStackTagsEqual(other, chosen);
    }

    boolean includesFluid(FluidStack[] outputs, int[] chances, int index) {
        return index == first || slots > 1 && sameFluid(outputs[first], outputs, chances, index);
    }

    private static boolean sameFluid(FluidStack chosen, FluidStack[] outputs, int[] chances, int index) {
        FluidStack other = outputs[index];
        return other != null && other.amount > 0 && guaranteed(chances, index) && chosen.isFluidEqual(other);
    }

    private static boolean guaranteed(int[] chances, int i) {
        return chance(chances, i) >= 10000;
    }

    private static int chance(int[] chances, int i) {
        return chances == null || i >= chances.length ? 10000 : chances[i];
    }
}
