package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.JobRecoveryManager.RecoverySnapshot;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.IInventory;
import net.minecraft.tileentity.TileEntityChest;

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
    private TileEntityChest tile;
    private ContainerChest chest;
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
        order = null;
        before = after = null;
        pending.clear();
        number = waited = 0;
    }

    synchronized void opened(Minecraft mc, Container window, RecoverySnapshot snapshot) {
        BlockPos3 clicked = requested;
        reset();
        if (clicked == null || snapshot == null || snapshot.pendingDeliveries.isEmpty()
                || window == null || window.getClass() != ContainerChest.class || mc.theWorld == null
                || !mc.theWorld.blockExists(clicked.x, clicked.y, clicked.z)
                || !(mc.theWorld.getTileEntity(clicked.x, clicked.y, clicked.z) instanceof TileEntityChest)) return;
        BlockPos3 partner = StationRegistry.findPairedDoubleChestPos(mc.theWorld, clicked);
        var lower = ((ContainerChest) window).getLowerChestInventory();
        if (lower.getSizeInventory() != (partner == null ? 27 : 54)) return;
        pos = StationRegistry.DoubleChestPolicy.isCanonicalHalf(clicked, partner) ? clicked : partner;
        tile = (TileEntityChest) mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        connection = mc.getNetHandler();
        chest = (ContainerChest) window;
        order = snapshot;
    }

    static boolean permitted(Minecraft mc, BlockPos3 pos, ItemKey item) {
        if (!mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                || !(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) instanceof TileEntityChest tile)
                || tile.isInvalid()) return false;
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
            if (!item.isSmelteryFluid() && permitted(mc, pos, item))
                result.put(item, new Counts(JobRecoveryManager.countTargetInInventory(mc, item),
                        count(chest.getLowerChestInventory(), item)));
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
    synchronized boolean observing() { return chest != null; }

    synchronized RecoverySnapshot tick(Minecraft mc, RecoverySnapshot current) {
        if (chest == null) return current;
        if (order != current || mc.getNetHandler() != connection || tile == null || tile.isInvalid()
                || !mc.theWorld.blockExists(pos.x, pos.y, pos.z)
                || mc.theWorld.getTileEntity(pos.x, pos.y, pos.z) != tile
                || number != 0 && chest.windowId != number || !pending.isEmpty() && ++waited >= 120) {
            reset();
            return current;
        }
        if (!pending.isEmpty()) return current;
        if (after != null) {
            current = current.withDeliveries(current.pendingDeliveries.stream().map(delivery -> {
                Counts start = before.get(delivery.item()), end = after.get(delivery.item());
                if (start == null || end == null || !permitted(mc, pos, delivery.item())) return delivery;
                return delivery.transferred(pos, start.bag, end.bag, start.chest, end.chest);
            }).toList());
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
