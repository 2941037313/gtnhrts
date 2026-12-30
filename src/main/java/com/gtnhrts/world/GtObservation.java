package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.MachineReading.Content;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTankInfo;

import java.util.ArrayList;
import java.util.List;

/** GT5 的正常 Waila 字段和本地快照。长度缺失、空槽省略和旧版本字段不构成判空依据。 */
final class GtObservation {
    private static final int LIMIT = 64;

    static MachineReading read(NBTTagCompound tag, boolean multi, MachineReading.Source source, long now) {
        String suffix = multi ? "" : "SingleBlock";
        Integer progress = number(tag, "progress" + suffix);
        Integer total = number(tag, "maxProgress" + suffix);
        return read(tag, multi, source, now, progress, total);
    }

    // Optional fields already present in some Waila replies. This copy never enters
    // the execution cache, even when the entire standard progress pair is absent.
    static MachineReading hudClock(NBTTagCompound tag, boolean multi, MachineReading regular, long now) {
        if (regular != null) {
            var work = regular.work();
            if (work.progress() != null && work.total() != null && (work.progress() != 0 || work.total() != 0))
                return null;
            if (regular.interrupted() || Boolean.FALSE.equals(work.active())) return null;
        }
        Integer progress = number(tag, "mProgresstime"), total = number(tag, "mMaxProgresstime");
        if (progress == null || total == null || progress < 0 || progress >= total) return null;
        if (regular == null) return read(tag, multi, MachineReading.Source.WAILA, now, progress, total);
        var work = regular.work();
        var display = new MachineReading.Work(work.active(), work.allowed(), progress, total,
                work.stuttering(), work.ventBlocked(), work.outputBlocked());
        return new MachineReading(regular.source(), regular.observedMs(), display, regular.power(),
                regular.structure(), regular.inputs(), regular.outputs(), regular.expected());
    }

    private static MachineReading read(NBTTagCompound tag, boolean multi, MachineReading.Source source, long now,
                                       Integer progress, Integer total) {
        String suffix = multi ? "" : "SingleBlock";
        Boolean active = flag(tag, "isActive" + suffix);
        if (active == null && progress == null && total == null) return null;
        var work = new MachineReading.Work(active, flag(tag, "isAllowedToWork" + suffix), progress, total,
                flag(tag, "stutteringSingleBlock"), flag(tag, "blockedSteamVentSingleBlock"),
                flag(tag, "outputBlockedSingleBlock"));
        var power = new MachineReading.Power(quantity(tag, "Eu"), quantity(tag, "MaxEu"),
                quantity(tag, multi ? "energyUsage" : "eut"));
        var structure = new MachineReading.Structure(flag(tag, "incompleteStructure"), flag(tag, "hasProblems"),
                number(tag, "maxParallelRecipes"), tag.hasKey("efficiency", 5) ? tag.getFloat("efficiency") : null);
        var inputs = new ArrayList<Content>();
        var outputs = new ArrayList<Content>();
        var expected = new ArrayList<Content>();
        if (multi) {
            // 控制器只报告当前配方产物。总线、流体仓的现货必须独立观测。
            int count = tag.getInteger("outputItemLength");
            for (int i = 0; i < Math.min(count, LIMIT); i++)
                item(expected, tag, "outputItemStack" + i, number(tag, "outputItemCount" + i));
            count = tag.getInteger("outputFluidLength");
            for (int i = 0; i < Math.min(count, LIMIT); i++) {
                var key = ItemKeyAdapter.fromFluid(FluidRegistry.getFluid(tag.getString("outputFluidName" + i)));
                int amount = tag.getInteger("outputFluidCount" + i);
                if (key != null && amount > 0) expected.add(new Content(key, amount, null));
            }
        } else {
            single(inputs, tag, "input");
            single(outputs, tag, "output");
            single(expected, tag, "outputRecipe");
        }
        return new MachineReading(source, now, work, power, structure, inputs, outputs, expected);
    }

    private static void single(List<Content> result, NBTTagCompound tag, String name) {
        // 允许第一个槽为空、第二个槽有物品。
        for (int i = 0; i < LIMIT; i++) item(result, tag, name + "Items" + i, null);
        if (tag.hasKey(name + "Fluid", 10)) {
            var fluid = FluidStack.loadFluidStackFromNBT(tag.getCompoundTag(name + "Fluid"));
            fluid(result, fluid, 0);
        }
    }

    private static void item(List<Content> result, NBTTagCompound tag, String name, Integer count) {
        if (!tag.hasKey(name, 10)) return;
        NBTTagCompound item = tag.getCompoundTag(name);
        if (!item.hasKey("id", 99)) return;
        // GTUtility.saveItem 把大堆栈的 Count 写成 int。多方块另有完整数量字段。
        int amount = count != null ? count : item.getInteger("Count");
        if (amount <= 0) return;
        var stack = ItemStack.loadItemStackFromNBT((NBTTagCompound) item.copy());
        if (stack == null || stack.getItem() == null) return;
        stack.stackSize = amount;
        var key = ItemKeyAdapter.fromStack(stack);
        if (key != null) result.add(new Content(key, amount, null));
    }

    static List<Content> tanks(List<?> tanks) {
        var result = new ArrayList<Content>();
        for (Object value : tanks) {
            if (value instanceof FluidTankInfo info) fluid(result, info.fluid, info.capacity);
            if (result.size() == LIMIT) break;
        }
        return List.copyOf(result);
    }

    private static void fluid(List<Content> result, FluidStack stack, int capacity) {
        if (stack == null || stack.amount <= 0) return;
        var key = ItemKeyAdapter.fromFluid(stack);
        if (key != null) result.add(new Content(key, stack.amount, capacity >= stack.amount ? capacity : null));
    }

    private static Integer number(NBTTagCompound tag, String name) {
        return tag.hasKey(name, 3) ? tag.getInteger(name) : null;
    }

    private static Long quantity(NBTTagCompound tag, String name) {
        return tag.hasKey(name, 99) ? tag.getLong(name) : null;
    }

    private static Boolean flag(NBTTagCompound tag, String name) {
        return tag.hasKey(name, 1) ? tag.getBoolean(name) : null;
    }
}
