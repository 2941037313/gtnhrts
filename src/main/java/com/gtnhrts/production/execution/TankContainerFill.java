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

    public enum Source {
        GUI, STANDALONE, COLUMN;

        public static Source of(net.minecraft.tileentity.TileEntity tile) {
            if (!com.gtnhrts.compat.UnifiedStorageBridge.isStandaloneFluidTank(tile)) return GUI;
            return com.gtnhrts.compat.UnifiedStorageBridge.StandaloneFluidTankPolicy
                    .isBuildCraftColumnTankClass(tile.getClass().getName()) ? COLUMN : STANDALONE;
        }

        public boolean allowsLargeCell(ItemStack stack) {
            return this == COLUMN && ItemKeyAdapter.isGtLargeFluidCell(stack)
                    && ItemKeyAdapter.isEmptyFluidContainer(stack);
        }
    }

    /** 同一只罐的两次原生操作。净增量以操作前为基线，不能用第二拍的总装量结算。 */
    public record PourThenDrain(int poured, int gain, ItemStack intermediate, ItemStack result) {
        public int drained() { return poured + gain; }

        public static PourThenDrain simulate(ItemStack stack, FluidStack fluid, long level, long capacity, int quota) {
            if (stack == null || stack.stackSize != 1 || fluid == null || level <= 0 || level >= capacity
                    || !ItemKeyAdapter.isBulkFluidCarrier(stack)
                    || !(stack.getItem() instanceof IFluidContainerItem carrier)) return null;
            try {
                ItemStack middle = stack.copy();
                FluidStack held = carrier.getFluid(middle);
                if (held == null || held.amount <= 0 || !held.isFluidEqual(fluid)) return null;
                int prior = held.amount;
                int pour = (int) Math.min(prior, capacity - level);
                int gain = (int) Math.min(level, (long) carrier.getCapacity(middle) - prior);
                if (gain <= 0 || gain > quota) return null;
                var removed = carrier.drain(middle, pour, true);
                var left = carrier.getFluid(middle);
                if (removed == null || removed.amount != pour || !removed.isFluidEqual(fluid)
                        || (left == null ? prior != pour : left.amount != prior - pour || !left.isFluidEqual(fluid)))
                    return null;
                var result = middle.copy();
                var offer = fluid.copy();
                offer.amount = (int) Math.min(Integer.MAX_VALUE, level + pour);
                if (carrier.fill(result, offer, true) != pour + gain) return null;
                var filled = carrier.getFluid(result);
                return filled != null && filled.isFluidEqual(fluid) && filled.amount == prior + gain
                        ? new PourThenDrain(pour, gain, middle, result) : null;
            } catch (RuntimeException | LinkageError unsupported) {
                return null;
            }
        }
    }

    /** GT 灌装槽按实际可注入量工作。不能靠需求值截断一次自动灌装。 */
    public static int bulkFillAmount(ItemStack empty, FluidStack fluid, int need, boolean standaloneTank) {
        return bulkFillAmount(empty, fluid, need, standaloneTank ? Source.STANDALONE : Source.GUI);
    }

    public static int bulkFillAmount(ItemStack empty, FluidStack fluid, int need, Source source) {
        if (source != Source.GUI && !source.allowsLargeCell(empty)) return 0;
        return bulkFillAmount(empty, fluid, need, filled -> true);
    }

    public static int bulkFillAmount(ItemStack empty, FluidStack fluid, int need, Predicate<ItemStack> canCarry) {
        if (need <= 0 || fluid == null || fluid.amount <= 0
                || !ItemKeyAdapter.isBulkFluidCarrier(empty)) return 0;
        ItemStack sample = empty.copy();
        sample.stackSize = 1;
        try {
            var carrier = (IFluidContainerItem) sample.getItem();
            var before = carrier.getFluid(sample);
            if (before != null && !before.isFluidEqual(fluid)) return 0;
            int prior = before == null ? 0 : before.amount;
            if (prior > 0 && empty.stackSize != 1) return 0;
            int added = carrier.fill(sample, fluid.copy(), true);
            var after = carrier.getFluid(sample);
            if (added <= 0 || added > fluid.amount || after == null || !after.isFluidEqual(fluid)
                    || after.amount != (long) prior + added || !canCarry.test(sample)) return 0;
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
    public static TankContainerFill check(ItemStack empty, FluidStack fluid, Source source, Predicate<ItemStack> canCarry) {
        if (source.allowsLargeCell(empty))
            return bulkFillAmount(empty, fluid, 1, canCarry) > 0 ? SNEAK : UNAVAILABLE;
        return check(empty, fluid, source != Source.GUI, null, canCarry);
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
