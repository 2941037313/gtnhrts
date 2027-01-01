package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.JobRecoveryManager.RecoverySnapshot;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.ContainerHopper;
import net.minecraft.inventory.IInventory;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityHopper;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Read-only observation of player deposits while a line order awaits pickup.
 * Only an actual block use, synced chest and accepted clicks can produce a receipt.
 * A cache refresh or an increase on one side alone is never a delivery. */
public final class ManualDelivery {
    private static final ManualDelivery LIVE = new ManualDelivery();
    public static ManualDelivery live() { return LIVE; }

    private BlockPos3 requested, pos;
    private Object connection;
    private TileEntity tile;
    private Container chest;
    private IInventory storage;
    private RecoverySnapshot order;
    private int number, waited;
    private final Set<Short> pending = new HashSet<>();
    private Map<ItemKey, Counts> before, after;
    record Counts(int bag, int chest) {}

    synchronized void requested(BlockPos3 clicked) { requested = clicked; }

    synchronized void reset() {
        requested = pos = null;
        connection = tile = null;
        chest = null;
        storage = null;
        order = null;
        before = after = null;
        pending.clear();
        number = waited = 0;
    }

    synchronized void opened(Minecraft mc, Container window, RecoverySnapshot snapshot) {
        BlockPos3 clicked = requested;
        reset();
        if (clicked == null || snapshot == null || snapshot.pendingDeliveries.isEmpty()
                || window == null || mc.theWorld == null || !mc.theWorld.blockExists(clicked.x, clicked.y, clicked.z)) return;
        var host = mc.theWorld.getTileEntity(clicked.x, clicked.y, clicked.z);
        if (!storageTile(mc, clicked, host)) return;
        BlockPos3 partner = StationRegistry.findPairedDoubleChestPos(mc.theWorld, clicked);
        if (host.getClass() == TileEntityHopper.class) {
            // 联机窗口使用独立的客户端库存，读取窗口里的五格才能看见玩家手动拿放。
            if (!(window instanceof ContainerHopper) || window.inventorySlots.size() < 5) return;
            var inventory = window.getSlot(0).inventory;
            if (inventory == null || inventory.getSizeInventory() != 5) return;
            for (int i = 1; i < 5; i++) if (window.getSlot(i).inventory != inventory) return;
            storage = inventory;
        } else if (window instanceof ContainerChest box) {
            storage = box.getLowerChestInventory();
            int expected = partner == null ? ((IInventory) host).getSizeInventory() : 54;
            if (storage == null || expected <= 0 || storage.getSizeInventory() != expected) return;
        } else {
            // Modded slot GUIs must expose the clicked inventory itself. Virtual ME slots
            // and drawer icons aren't storage counts and require explicit confirmation.
            if (!(host instanceof IInventory inventory) || partner != null) return;
            boolean found = false;
            for (Object entry : window.inventorySlots) {
                if (!(entry instanceof net.minecraft.inventory.Slot slot)) return;
                if (slot.inventory == mc.thePlayer.inventory) continue;
                if (slot.inventory != inventory) return;
                found = true;
            }
            if (!found) return;
            storage = inventory;
        }
        pos = StationRegistry.DoubleChestPolicy.isCanonicalHalf(clicked, partner) ? clicked : partner;
        tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        connection = mc.getNetHandler();
        chest = window;
        order = snapshot;
    }

    private static boolean storageTile(Minecraft mc, BlockPos3 pos, TileEntity tile) {
        return tile instanceof IInventory && !tile.isInvalid() && (tile instanceof TileEntityChest
                || tile.getClass() == TileEntityHopper.class && !GtMachineInspector.transitHopper(mc.theWorld, pos, tile)
                || StationRegistry.StorageTilePolicy.isGenericStorageClassName(tile.getClass().getName()));
    }

    static boolean permitted(Minecraft mc, BlockPos3 pos, ItemKey item) {
        if (!mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                || !storageTile(mc, pos, mc.theWorld.getTileEntity(pos.x, pos.y, pos.z))) return false;
        var partner = StationRegistry.findPairedDoubleChestPos(mc.theWorld, pos);
        var access = StorageAccessConfig.get();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        return StationRegistry.DoubleChestPolicy.isCanonicalHalf(pos, partner)
                && access.isStorageReadable(pos, feet, item) && access.isStorageWritable(pos, feet)
                && (partner == null || access.isStorageReadable(partner, feet, item) && access.isStorageWritable(partner, feet));
    }

    private static int count(IInventory inventory, ItemKey key) {
        long count = 0;
        for (int i = 0; i < inventory.getSizeInventory(); i++) {
            var stack = inventory.getStackInSlot(i);
            if (stack == null || stack.stackSize <= 0) continue;
            if (key.isFluid()) {
                var fluid = ItemKeyAdapter.getContainedFluid(stack);
                if (fluid != null && fluid.getFluid() != null && ItemKeyAdapter.canSupplyMachineFluid(stack)
                        && key.getFluidName().equalsIgnoreCase(fluid.getFluid().getName()))
                    count += (long) fluid.amount * stack.stackSize;
            } else if (ItemKeyAdapter.stackMatches(stack, key)) count += stack.stackSize;
        }
        return (int) Math.min(Integer.MAX_VALUE, count);
    }

    private Map<ItemKey, Counts> read(Minecraft mc) {
        var result = new LinkedHashMap<ItemKey, Counts>();
        for (var delivery : order.pendingDeliveries) {
            ItemKey item = delivery.item();
            if (!item.isSmelteryFluid() && (permitted(mc, pos, item) || order.liveOutput(mc, delivery, pos) != null))
                result.put(item, new Counts(JobRecoveryManager.countTargetInInventory(mc, item),
                        count(storage, item)));
        }
        return result;
    }

    public synchronized void sent(Object link, int window, short action) {
        if (chest == null || before == null || link != connection || window != number) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || mc.thePlayer.openContainer != chest || !pending.add(action)) {
            reset();
            return;
        }
        waited = 0;
        // slotClick has already run locally. Wait for all its replies and an empty
        // cursor before certifying a split or a shift-click, even if the GUI closes.
        try {
            after = mc.thePlayer.inventory.getItemStack() == null ? read(mc) : null;
        } catch (RuntimeException | LinkageError ignored) {
            // 可选的手动交货记录不能打断原版发包。读不到可靠快照就放弃这次记录。
            reset();
        }
    }

    public synchronized void confirmed(Object link, int window, short action, boolean accepted) {
        if (link != connection || window != number || !pending.remove(action)) return;
        if (!accepted) reset();
    }

    synchronized boolean awaiting() { return !pending.isEmpty() || after != null; }
    synchronized boolean awaiting(ItemKey item) {
        if (!awaiting() || before == null) return false;
        for (var entry : before.entrySet()) {
            var key = entry.getKey();
            if ((item.matches(key) || key.matches(item))
                    && (after == null || !entry.getValue().equals(after.get(key)))) return true;
        }
        return false;
    }
    synchronized boolean observing() { return chest != null; }

    synchronized RecoverySnapshot tick(Minecraft mc, RecoverySnapshot current) {
        return tick(mc, current, null, null);
    }

    synchronized RecoverySnapshot tick(Minecraft mc, RecoverySnapshot current, ProductionJob paused,
                                       java.util.function.Supplier<RecoverySnapshot> checkpoint) {
        if (chest == null) return current;
        // 同一单的并行机器可能刚刚另存了进度。继续核对原窗口、同一批待交货物。
        if (current != null && current != order && current.returns == order.returns
                && java.util.Objects.equals(order.entryId, current.entryId) && current.target.equals(order.target)
                && current.pendingDeliveries.equals(order.pendingDeliveries)) order = current;
        if (order != current || mc.getNetHandler() != connection || tile == null || tile.isInvalid()
                || !mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                || mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != tile
                || number != 0 && chest.windowId != number || !pending.isEmpty() && ++waited >= 120) {
            reset();
            return current;
        }
        if (!pending.isEmpty()) return current;
        if (after != null) {
            boolean received = false;
            var deliveries = new java.util.ArrayList<JobRecoveryManager.Delivery>();
            for (var delivery : current.pendingDeliveries) {
                Counts start = before.get(delivery.item()), end = after.get(delivery.item());
                if (start == null || end == null) {
                    deliveries.add(delivery);
                    continue;
                }
                if (paused != null && end.bag > start.bag && paused.lineTransfersSettled()) {
                    int gained = end.bag - start.bag;
                    var run = order.manualPickup(mc, delivery, pos, start.chest, end.chest, gained);
                    if (run != null) {
                        paused.manualTransfer(run, pos, delivery.item(), gained, false);
                        received = true;
                    }
                }
                deliveries.add(permitted(mc, pos, delivery.item())
                        ? delivery.transferred(pos, start.bag, end.bag, start.chest, end.chest) : delivery);
            }
            current = current.withDeliveries(deliveries);
            if (received) current = checkpoint.get().preserveDeliveries(current);
            order = current;
            after = null;
        }
        if (mc.thePlayer.openContainer != chest || !HeadlessContainerHelper.isPlayerOwnedWindow(mc)) reset();
        else if (ChestWindowSync.received(chest) && mc.thePlayer.inventory.getItemStack() == null) {
            number = chest.windowId;
            before = read(mc);
        }
        return current;
    }
}
