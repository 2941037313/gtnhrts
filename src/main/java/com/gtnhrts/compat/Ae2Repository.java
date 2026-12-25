package com.gtnhrts.compat;

import appeng.api.implementations.tiles.IMEChest;
import appeng.api.storage.data.IAEItemStack;
import appeng.client.gui.implementations.GuiMEMonitorable;
import appeng.client.me.ItemRepo;
import appeng.container.implementations.ContainerMEMonitorable;
import appeng.parts.reporting.AbstractPartTerminal;
import appeng.tile.networking.TileCableBus;
import appeng.util.item.AEItemStack;
import appeng.util.item.AEItemStackType;
import appeng.util.item.IAEStackList;
import appeng.util.item.ItemList;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Status;
import com.gtnhrts.compat.UnifiedStorageBridge.StoredEntry;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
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

    /** 排序、搜索、暂停、置顶和流体显示行都不代表可取走的物品。只读原始物品通道。 */
    private static Set<?> rows(ItemRepo repo) throws IllegalAccessException {
        if (Fields.LIST == null || Fields.CHANNELS == null || Fields.ITEMS == null) return null;
        Object list = Fields.LIST.get(repo);
        if (list instanceof IAEStackList && Fields.CHANNELS.get(list) instanceof Map<?, ?> channels)
            list = channels.get(AEItemStackType.ITEM_STACK_TYPE);
        return list instanceof ItemList && Fields.ITEMS.get(list) instanceof Set<?> items ? items : null;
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
        if (cached != null) return cached;
        Ae2Snapshot result = Rows.decode(rows(repo), update.revision, IAEItemStack.class,
                IAEItemStack::getStackSize, Ae2Repository::template);
        if (last != update || gui != active(mc, open)) return UNSYNCED;
        if (result.available()) {
            update.observed = true;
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
                items.add(new StoredEntry(template, (int) Math.min(UnifiedStorageBridge.MAX_SAFE_READ_COUNT, count)));
            }
            return new Ae2Snapshot(items.isEmpty() ? Ae2Status.EMPTY : Ae2Status.AVAILABLE, items, revision);
        }
    }

    /** 按相同来源匹配原生堆叠，保留真实 NBT 和部分装液量。绝不用图标或搜索结果重建目标。 */
    static Selection select(Minecraft mc, Container open, ToLongFunction<ItemStack> score) throws IllegalAccessException {
        Update update = last;
        if (read(mc, open).status() != Ae2Status.AVAILABLE) return null;
        GuiContainer gui = active(mc, open);
        if (gui == null || update == null || !update.matches(gui, open)) return null;
        Set<?> rows = rows((ItemRepo) Fields.REPO.get(gui));
        if (rows == null) return null;
        long bestScore = -1;
        IAEItemStack best = null;
        for (Object row : rows) {
            if (!(row instanceof IAEItemStack stack) || stack.getStackSize() <= 0) continue;
            ItemStack item = template(stack);
            if (item == null) continue;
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
}
