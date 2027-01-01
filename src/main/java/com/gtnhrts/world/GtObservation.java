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
        var stack = decodeItem(item, count);
        if (stack == null) return;
        int amount = stack.stackSize;
        var key = ItemKeyAdapter.fromStack(stack);
        if (key != null) result.add(new Content(key, amount, null));
    }

    // 1.7.10 保存的是数字 id，部分提供者给注册名。GT 的完整堆叠数可能超过 byte。
    static ItemStack decodeItem(NBTTagCompound item, Integer count) {
        int amount = count != null ? count : item.getInteger("Count");
        if (amount <= 0) return null;
        var data = (NBTTagCompound) item.copy();
        if (item.hasKey("id", 8)) {
            var type = cpw.mods.fml.common.registry.GameData.getItemRegistry().getObject(item.getString("id"));
            if (type == null) return null;
            data.setShort("id", (short) net.minecraft.item.Item.getIdFromItem(type));
        } else if (!item.hasKey("id", 99)) return null;
        var stack = ItemStack.loadItemStackFromNBT(data);
        if (stack == null || stack.getItem() == null) return null;
        stack.stackSize = amount;
        return stack;
    }

    /** GT 的 itemCount 和 storedCount 已包含同种输出，不能再把输出槽加一次。null 表示未同步。 */
    static List<ItemStack> digitalChest(NBTTagCompound data) {
        if (!data.hasKey("itemCount", 99)) return null;
        long count = data.getLong("itemCount");
        if (count == 0) return List.of();
        if (count < 0 || !data.hasKey("itemType", 10)) return null;
        var item = decodeItem(data.getCompoundTag("itemType"), (int) Math.min(count,
                com.gtnhrts.compat.UnifiedStorageBridge.MAX_SAFE_READ_COUNT));
        return item == null ? null : List.of(item);
    }

    static List<ItemStack> digitalChest(net.minecraft.inventory.Container open, Object count) {
        if (!(count instanceof Number n) || n.longValue() < 0) return null;
        if (n.longValue() == 0) return List.of();
        if (!(open instanceof com.cleanroommc.modularui.screen.ModularContainer gui)
                || gui.getScreen() == null || gui.getScreen().getMainPanel() == null) return null;
        // 只用数字箱的存货展示控件。锁定物品的筛选格和实际输出槽都不能代替它。
        var widgets = new java.util.ArrayDeque<com.cleanroommc.modularui.api.widget.IWidget>();
        widgets.add(gui.getScreen().getMainPanel());
        ItemStack type = null;
        while (!widgets.isEmpty()) {
            var widget = widgets.removeFirst();
            if (widget instanceof com.cleanroommc.modularui.widgets.ItemDisplayWidget display) {
                var item = display.getStackForRecipeViewer();
                if (item == null || item.getItem() == null) continue;
                if (type != null && !type.isItemEqual(item)) return null;
                type = item;
            }
            widgets.addAll(widget.getChildren());
        }
        if (type == null) return null;
        var stock = type.copy();
        stock.stackSize = (int) Math.min(n.longValue(), com.gtnhrts.compat.UnifiedStorageBridge.MAX_SAFE_READ_COUNT);
        return List.of(stock);
    }

    // 只用物理库存列表，不能把控制器的 outputItemStack 或配方需求算进总线。
    static List<ItemStack> inventory(NBTTagCompound data) {
        for (var name : List.of("Items", "Inventory", "list")) {
            if (!data.hasKey(name, 9)) continue;
            var list = data.getTagList(name, 10);
            var stacks = new ArrayList<ItemStack>();
            for (int i = 0; i < list.tagCount(); i++) {
                var value = list.getCompoundTagAt(i);
                var stack = decodeItem(value, null);
                if (stack != null) stacks.add(stack);
            }
            return stacks;
        }
        return List.of();
    }

    // 带槽号的物理库存列表可以确认空格。摘要、截断或解码失败只能补充已读到的物品。
    static boolean completeInventory(NBTTagCompound data, int decoded, int slots) {
        for (String name : List.of("Items", "Inventory")) {
            if (!(data.getTag(name) instanceof net.minecraft.nbt.NBTTagList list)) continue;
            if (slots <= 0 || decoded != list.tagCount() || decoded > slots) return false;
            var seen = new java.util.HashSet<Integer>();
            for (int i = 0; i < decoded; i++) {
                var row = list.getCompoundTagAt(i);
                if (!row.hasKey("Slot", 99)) return false;
                int index = row.getInteger("Slot");
                if (index < 0 || index >= slots || !seen.add(index)) return false;
            }
            return true;
        }
        return false;
    }

    static boolean emptyBus(NBTTagCompound data) {
        for (var name : List.of("Items", "Inventory", "list")) {
            if (data.getTag(name) instanceof net.minecraft.nbt.NBTTagList list)
                return list.tagCount() == 0;
        }
        return false;
    }

    static List<Content> storedFluids(NBTTagCompound data) {
        var contents = new ArrayList<Content>();
        // WAILAPlugins' IFluidHandler provider wraps each fluid in a lower-case "fluid" tag.
        // A compatibility provider may also supply Tanks for the same physical tank.
        if (data.hasKey("fluidInfo", 9)) {
            var list = data.getTagList("fluidInfo", 10);
            for (int i = 0; i < Math.min(LIMIT, list.tagCount()); i++) readTank(contents, list.getCompoundTagAt(i));
            if (!contents.isEmpty()) return List.copyOf(contents);
        }
        for (var key : List.of("Tanks", "tanks", "mTanks", "mFluids")) {
            if (!data.hasKey(key, 9)) continue;
            var list = data.getTagList(key, 10);
            for (int i = 0; i < list.tagCount(); i++) readTank(contents, list.getCompoundTagAt(i));
            return List.copyOf(contents);
        }
        for (var key : List.of("mFluid", "Tank", "tank", "Fluid", "fluid")) {
            if (!data.hasKey(key, 10)) continue;
            readTank(contents, data.getCompoundTag(key));
            if (!contents.isEmpty()) return List.copyOf(contents);
        }
        readTank(contents, data);
        return List.copyOf(contents);
    }

    private static void readTank(List<Content> contents, NBTTagCompound data) {
        var fluid = data.hasKey("Fluid", 10) ? data.getCompoundTag("Fluid")
                : data.hasKey("fluid", 10) ? data.getCompoundTag("fluid") : data;
        if (fluid.hasKey("FluidName", 8))
            fluid(contents, FluidStack.loadFluidStackFromNBT(fluid),
                    data.hasKey("capacity", 99) ? data.getInteger("capacity") : data.getInteger("Capacity"));
    }

    /** Only an explicitly empty single tank can clear a previous reading. Missing NBT is unknown. */
    static int emptyTankCapacity(NBTTagCompound data) {
        var list = data.getTagList("fluidInfo", 10);
        if (list.tagCount() != 1) return 0;
        var tank = list.getCompoundTagAt(0);
        return tank.hasKey("fluid") || tank.hasKey("FluidName") || tank.hasKey("Fluid")
                ? 0 : Math.max(0, tank.getInteger("capacity"));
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
