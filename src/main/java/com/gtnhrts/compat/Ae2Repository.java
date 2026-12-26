package com.gtnhrts.compat;

import appeng.api.implementations.tiles.IMEChest;
import appeng.api.storage.data.IAEFluidStack;
import appeng.api.storage.data.IAEItemStack;
import appeng.client.gui.implementations.GuiMEMonitorable;
import appeng.client.me.ItemRepo;
import appeng.container.implementations.ContainerMEMonitorable;
import appeng.parts.reporting.AbstractPartTerminal;
import appeng.tile.networking.TileCableBus;
import appeng.util.item.AEFluidStackType;
import appeng.util.item.AEItemStack;
import appeng.util.item.AEItemStackType;
import appeng.util.item.FluidList;
import appeng.util.item.IAEStackList;
import appeng.util.item.ItemList;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Status;
import com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidStack;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/** 仅在 AE2 已加载时调用。rv3-beta-1095/1104 的 ItemList 迭代器会移除记录，不能用于旁路读取。 */
final class Ae2Repository {
    // 只有读取实际终端时才解析客户端 GUI 与仓库字段。
    private static final class Fields {
        static final Field REPO = GtMachineInspector.ReflectionCache.findField(GuiMEMonitorable.class, "repo");
        static final Field LIST = GtMachineInspector.ReflectionCache.findField(ItemRepo.class, "list");
        static final Field CHANNELS = GtMachineInspector.ReflectionCache.findField(IAEStackList.class, "lists");
        static final Field ITEMS = GtMachineInspector.ReflectionCache.findField(ItemList.class, "setRecords");
        static final Field FLUIDS = GtMachineInspector.ReflectionCache.findField(FluidList.class, "records");
    }

    private Ae2Repository() {}

    static BlockPos3 attached(Minecraft mc, Container open) {
        Object target = ((ContainerMEMonitorable) open).getTarget();
        TileEntity tile;
        if (target instanceof IMEChest && target instanceof TileEntity chest) {
            tile = chest;
        } else if (target instanceof AbstractPartTerminal part) {
            ForgeDirection side = part.getSide();
            tile = part.getTile();
            if (side == null || side == ForgeDirection.UNKNOWN || !(tile instanceof TileCableBus bus)
                    || bus.getPart(side) != part) return null;
        } else {
            return null;
        }
        if (tile.isInvalid() || tile.getWorldObj() != mc.theWorld
                || mc.theWorld.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord) != tile) return null;
        return new BlockPos3(tile.xCoord, tile.yCoord, tile.zCoord);
    }

    private static final AtomicLong REVISIONS = new AtomicLong();

    private static final class Update {
        final long revision = REVISIONS.incrementAndGet();
        final WeakReference<GuiContainer> gui;
        final WeakReference<Container> container;
        final int windowId;
        boolean observed;
        boolean lostPower;
        boolean itemsEnabled;
        boolean fluidsEnabled;
        WeakReference<Ae2Snapshot> cached = new WeakReference<>(null);

        Update(GuiContainer gui) {
            this.gui = new WeakReference<>(gui);
            this.container = new WeakReference<>(gui.inventorySlots);
            this.windowId = gui.inventorySlots.windowId;
        }

        boolean matches(GuiContainer active, Container open) {
            return gui.get() == active && container.get() == open && windowId == open.windowId;
        }
    }

    // 不跨窗口复用。每个成功应用的分包都会作废上一批读数，包括只有数量变化的增量包。
    private static volatile Update last;

    static void applied(GuiContainer gui) {
        last = new Update(gui);
    }

    private static final Ae2Snapshot UNSYNCED = new Ae2Snapshot(Ae2Status.UNSYNCED, List.of());
    private static final Ae2Snapshot UNPOWERED = new Ae2Snapshot(Ae2Status.UNPOWERED, List.of());

    static GuiContainer active(Minecraft mc, Container open) {
        if (mc == null || mc.thePlayer == null || open == null || mc.thePlayer.openContainer != open
                || open.windowId <= 0 || !(open instanceof ContainerMEMonitorable)) return null;
        GuiContainer hidden = HeadlessContainerHelper.getActiveHeadlessGui();
        if (hidden != null && hidden.inventorySlots == open) return hidden;
        return mc.currentScreen instanceof GuiContainer visible && visible.inventorySlots == open ? visible : null;
    }

    static boolean itemsEnabled(Minecraft mc, Container open) {
        if (!(active(mc, open) instanceof GuiMEMonitorable gui)) return false;
        var filters = gui.getTypeFilter();
        return filters == null || filters.getBoolean(AEItemStackType.ITEM_STACK_TYPE);
    }

    static boolean fluidsEnabled(Minecraft mc, Container open) {
        if (!(active(mc, open) instanceof GuiMEMonitorable gui)) return false;
        var filters = gui.getTypeFilter();
        return filters == null || filters.getBoolean(AEFluidStackType.FLUID_STACK_TYPE);
    }

    /** 两个通道都只读底层记录。搜索结果、置顶图标、流体展示物品均不能代替实际库存。 */
    private static Set<?> rows(ItemRepo repo, boolean fluid) throws IllegalAccessException {
        if (Fields.LIST == null || Fields.CHANNELS == null) return null;
        Object list = Fields.LIST.get(repo);
        if (list instanceof IAEStackList && Fields.CHANNELS.get(list) instanceof Map<?, ?> channels)
            list = channels.get(fluid ? AEFluidStackType.FLUID_STACK_TYPE : AEItemStackType.ITEM_STACK_TYPE);
        if (fluid) {
            if (list == null || list instanceof ItemList) return null;
            if (list instanceof FluidList && Fields.FLUIDS != null && Fields.FLUIDS.get(list) instanceof Set<?> records)
                return records;
            throw new IllegalAccessException("Unsupported ME fluid list");
        }
        return list instanceof ItemList && Fields.ITEMS != null && Fields.ITEMS.get(list) instanceof Set<?> items ? items : null;
    }

    static Ae2Snapshot read(Minecraft mc, Container open) throws IllegalAccessException {
        GuiContainer gui = active(mc, open);
        if (!(gui instanceof GuiMEMonitorable) || Fields.REPO == null || !(Fields.REPO.get(gui) instanceof ItemRepo repo))
            return Rows.UNAVAILABLE;
        // 后台 GUI 不执行 updateScreen()，repo.hasPower() 没有被写入。两种模式均以服务端容器为准。
        Update update = last;
        if (!((ContainerMEMonitorable) open).isPowered()) {
            // 初次开窗可能先收库存、后收供电标记。已可读后再断电则不能沿用之前的包。
            if (update != null && update.matches(gui, open) && update.observed) update.lostPower = true;
            return UNPOWERED;
        }
        if (gui == mc.currentScreen && !repo.hasPower()) return UNPOWERED;
        if (update == null || !update.matches(gui, open) || update.lostPower) return UNSYNCED;
        Ae2Snapshot cached = update.cached.get();
        boolean items = itemsEnabled(mc, open);
        boolean fluids = fluidsEnabled(mc, open);
        if (cached != null && update.itemsEnabled == items && update.fluidsEnabled == fluids) return cached;
        Ae2Snapshot result = Rows.decode(items ? rows(repo, false) : Set.of(), update.revision, IAEItemStack.class,
                IAEItemStack::getStackSize, Ae2Repository::template);
        if (result.available() && fluids) {
            Set<?> nativeRows = rows(repo, true);
            if (nativeRows != null) result = Rows.withFluids(result, nativeRows, IAEFluidStack.class,
                    IAEFluidStack::getStackSize, IAEFluidStack::getFluidStack);
        }
        if (last != update || gui != active(mc, open)) return UNSYNCED;
        if (result.available()) {
            update.observed = true;
            update.itemsEnabled = items;
            update.fluidsEnabled = fluids;
            update.cached = new WeakReference<>(result);
        }
        return result;
    }

    private static ItemStack template(IAEItemStack stack) {
        // 原生 AEItemStack 返回独立的物品和 NBT。第三方实现可能返回内部原型。
        return Rows.single(stack.getItemStack(), stack instanceof AEItemStack);
    }

    /** 与 GUI 和 AE2 具体实现隔离。物品通道损坏时拒绝整批，不能发布部分读数。 */
    static final class Rows {
        private static final Ae2Snapshot UNAVAILABLE = new Ae2Snapshot(Ae2Status.UNAVAILABLE, List.of());

        static ItemStack single(ItemStack item, boolean detached) {
            if (item == null || item.getItem() == null) return null;
            if (!detached) item = item.copy();
            item.stackSize = 1;
            return item;
        }

        static <T> Ae2Snapshot decode(Set<?> rows, long revision, Class<T> type, ToLongFunction<T> quantity,
                Function<T, ItemStack> readTemplate) {
            if (rows == null) return UNAVAILABLE;
            List<StoredEntry> items = new ArrayList<>(rows.size());
            for (Object row : rows) {
                if (!type.isInstance(row)) return UNAVAILABLE;
                T stack = type.cast(row);
                long count = quantity.applyAsLong(stack);
                if (count <= 0) continue;
                ItemStack template = readTemplate.apply(stack);
                if (template == null) return UNAVAILABLE;
                if (displayOnly(template)) continue;
                items.add(new StoredEntry(template, (int) Math.min(UnifiedStorageBridge.MAX_SAFE_READ_COUNT, count)));
            }
            return new Ae2Snapshot(items.isEmpty() ? Ae2Status.EMPTY : Ae2Status.AVAILABLE, items, revision);
        }

        static boolean displayOnly(ItemStack template) {
            return switch (template.getItem().getClass().getName()) {
                case "com.glodblock.github.common.item.ItemFluidDrop",
                     "com.glodblock.github.common.item.ItemFluidPacket",
                     "appeng.items.misc.ItemMEStackPacket",
                     "gregtech.common.items.ItemFluidDisplay" -> true;
                default -> false;
            };
        }

        static <T> Ae2Snapshot withFluids(Ae2Snapshot base, Set<?> rows, Class<T> type,
                ToLongFunction<T> quantity, Function<T, FluidStack> sample) {
            if (!base.available() || rows == null) return UNAVAILABLE;
            Map<ItemKey, Long> fluids = new LinkedHashMap<>();
            for (Object row : rows) {
                if (!type.isInstance(row)) return UNAVAILABLE;
                T stack = type.cast(row);
                long count = quantity.applyAsLong(stack);
                if (count <= 0) continue;
                FluidStack fluid = sample.apply(stack);
                if (fluid == null || fluid.getFluid() == null || fluid.amount <= 0) return UNAVAILABLE;
                // 当前配方键只包含注册名。不能把带 NBT 的变种并到同名普通液体。
                if (fluid.tag != null) continue;
                ItemKey key = ItemKeyAdapter.fromFluid(fluid);
                if (key == null || fluids.put(key, count) != null) return UNAVAILABLE;
            }
            return new Ae2Snapshot(fluids.isEmpty() ? base.status() : Ae2Status.AVAILABLE, base.entries(),
                    base.inventoryRevision(), fluids, true);
        }
    }

    /** 按相同来源匹配原生堆叠，保留真实 NBT 和部分装液量。绝不用图标或搜索结果重建目标。 */
    static Selection select(Minecraft mc, Container open, ToLongFunction<ItemStack> score) throws IllegalAccessException {
        Update update = last;
        if (read(mc, open).status() != Ae2Status.AVAILABLE) return null;
        GuiContainer gui = active(mc, open);
        if (gui == null || update == null || !update.matches(gui, open) || !itemsEnabled(mc, open)) return null;
        Set<?> rows = rows((ItemRepo) Fields.REPO.get(gui), false);
        if (rows == null) return null;
        long bestScore = -1;
        IAEItemStack best = null;
        for (Object row : rows) {
            if (!(row instanceof IAEItemStack stack) || stack.getStackSize() <= 0) continue;
            ItemStack item = template(stack);
            if (item == null || Rows.displayOnly(item)) continue;
            long value = score.applyAsLong(item);
            if (value > bestScore) {
                bestScore = value;
                best = stack;
                if (value == Long.MAX_VALUE) break;
            }
        }
        if (best == null || last != update || gui != active(mc, open)) return null;
        return new Selection(best.copy(), template(best), best.getStackSize());
    }

    record Selection(Object target, ItemStack sample, long count) {}

    /** 只从当前窗口已同步的流体记录复制本次目标。数量上限同时受背包容器和配方本批需求约束。 */
    static IAEFluidStack selectFluid(Minecraft mc, Container open, Ae2Snapshot prior, ItemKey wanted, int amount)
            throws IllegalAccessException {
        Update update = last;
        GuiContainer gui = active(mc, open);
        if (gui == null || update == null || !update.matches(gui, open) || !prior.fluidChannel()
                || update.revision != prior.inventoryRevision() || !fluidsEnabled(mc, open)
                || amount <= 0 || amount > prior.fluids().getOrDefault(wanted, 0L)) return null;
        var records = rows((ItemRepo) Fields.REPO.get(gui), true);
        if (records == null) return null;
        for (Object row : records) {
            if (!(row instanceof IAEFluidStack stack) || stack.getStackSize() < amount) continue;
            FluidStack fluid = stack.getFluidStack();
            if (fluid == null || fluid.tag != null || !wanted.equals(ItemKeyAdapter.fromFluid(fluid))) continue;
            if (last != update || gui != active(mc, open)) return null;
            return stack.copy().setStackSize(amount);
        }
        return null;
    }
}
