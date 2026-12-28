package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;

import java.util.function.Predicate;

/** 取料前用一只容器的副本验证目标液体，并确定该怎么与独立储罐交互。 */
public enum TankContainerFill {
    UNAVAILABLE, NORMAL, SNEAK;

    /** GT 灌装槽按实际可注入量工作。不能靠需求值截断一次自动灌装。 */
    public static int bulkFillAmount(ItemStack empty, FluidStack fluid, int need, boolean standaloneTank) {
        if (standaloneTank || need <= 0 || fluid == null || fluid.amount <= 0
                || !ItemKeyAdapter.isBulkFluidCarrier(empty)) return 0;
        ItemStack sample = empty.copy();
        sample.stackSize = 1;
        try {
            var carrier = (IFluidContainerItem) sample.getItem();
            var before = carrier.getFluid(sample);
            if (before != null && !before.isFluidEqual(fluid)) return 0;
            int prior = before == null ? 0 : before.amount;
            int added = carrier.fill(sample, fluid.copy(), true);
            var after = carrier.getFluid(sample);
            if (added <= 0 || added > fluid.amount || after == null || !after.isFluidEqual(fluid)
                    || after.amount != (long) prior + added) return 0;
            var drained = carrier.drain(sample, added, true);
            var rest = carrier.getFluid(sample);
            return drained != null && drained.amount == added && drained.isFluidEqual(fluid)
                    && (rest == null ? prior == 0 : rest.amount == prior && rest.isFluidEqual(fluid)) ? added : 0;
        } catch (RuntimeException | LinkageError ignored) {
            return 0;
        }
    }

    public static TankContainerFill check(ItemStack empty, FluidStack fluid, boolean standaloneTank) {
        return check(empty, fluid, standaloneTank, null);
    }

    /** 指定产物时，打水工序需要一整桶水，同时需要返回配方指定的实体容器。 */
    public static TankContainerFill check(ItemStack empty, FluidStack fluid, boolean standaloneTank, ItemKey requestedOutput) {
        return check(empty, fluid, standaloneTank, requestedOutput, filled -> true);
    }

    /** 交互前用副本模拟满容器。独立罐普通右键和潜行取液的结果可能不同。 */
    public static TankContainerFill standalone(ItemStack empty, FluidStack fluid, Predicate<ItemStack> canCarry) {
        return check(empty, fluid, true, null, canCarry);
    }

    private static TankContainerFill check(ItemStack empty, FluidStack fluid, boolean standaloneTank, ItemKey requestedOutput,
                                           Predicate<ItemStack> canCarry) {
        if (empty == null || empty.stackSize <= 0 || fluid == null || fluid.getFluid() == null || fluid.amount <= 0
                || ItemKeyAdapter.isDedicatedFluidComponentStack(empty) || !ItemKeyAdapter.isEmptyFluidContainer(empty)) {
            return UNAVAILABLE;
        }
        if (!standaloneTank && requestedOutput == null) {
            return FluidGuiHelper.canContainerAcceptFluid(empty, fluid) ? NORMAL : UNAVAILABLE;
        }

        // BC 储罐和 Extra Utilities 桶鼓的普通右键都会查询这个注册表。注册成空容器只说明能装某种液体。
        ItemStack single = empty.copy();
        single.stackSize = 1;
        ItemStack filled = FluidContainerRegistry.fillFluidContainer(fluid.copy(), single);
        if (matchesResult(filled, fluid, requestedOutput)) return canCarry.test(filled) ? NORMAL : UNAVAILABLE;

        // 潜行时 IC2 通用单元能通过物品自己的 onItemUse 从 IFluidHandler 取液。
        // 其它动态容器可能只有 GUI 灌装接口，不能仅凭它实现 IFluidContainerItem 就用来右键。
        if (!(empty.getItem() instanceof IFluidContainerItem)) return UNAVAILABLE;
        if (standaloneTank && !"IC2:itemFluidCell".equals(ItemKeyAdapter.getCachedRegistryId(empty.getItem()))) {
            return UNAVAILABLE;
        }
        IFluidContainerItem container = (IFluidContainerItem) empty.getItem();
        try {
            if (container.fill(single, fluid.copy(), true) <= 0 || !matchesResult(single, fluid, requestedOutput)) {
                return UNAVAILABLE;
            }
            if (!canCarry.test(single)) return UNAVAILABLE;
            return standaloneTank ? SNEAK : NORMAL;
        } catch (RuntimeException ignored) {
            return UNAVAILABLE;
        }
    }

    private static boolean matchesResult(ItemStack filled, FluidStack fluid, ItemKey requestedOutput) {
        FluidStack contained = ItemKeyAdapter.getContainedFluid(filled);
        if (contained == null || contained.amount <= 0 || contained.amount > fluid.amount || !contained.isFluidEqual(fluid)) {
            return false;
        }
        return requestedOutput == null || (contained.amount == FluidContainerRegistry.BUCKET_VOLUME
                && ItemKeyAdapter.stackMatches(filled, requestedOutput));
    }
}
