package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.TransferBalance;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

/** 一次仓储移动的物品实收量。相同物品换格不改变总量，标签不同的同名工具不能抵扣。 */
final class StorageTransferBalance {
    private final Container window;
    private final int id;
    private final Object host;
    private final OpeningInventory opening;
    private final ItemStack item;
    private final int requested;
    private final long source, destination;
    private final List<Slot> fromSlots, toSlots;
    private ClickReceipts.Confirmation lastClick;
    private long witnessed;
    private Object connection;
    private boolean dispatched;
    private boolean consistent = true;
    private boolean acknowledgements = true;
    private boolean allAccepted = true;
    private boolean depositing;
    private record Split(Slot source, Slot target, int targetBefore) {}
    private Split split;
    private long heldAfter;
    private boolean returnedRemainder;
    private int depositReads, dispatches;
    private boolean pausedSplit;

    StorageTransferBalance(Container window, Object host, ItemStack sample, int requested,
                           List<Slot> from, List<Slot> to) {
        this.window = window;
        this.id = window.windowId;
        this.host = host;
        opening = host instanceof TileEntity tile
                ? OpeningInventory.capture(tile, new BlockPos3(tile.xCoord, tile.yCoord, tile.zCoord)) : null;
        this.item = sample.copy();
        this.requested = requested;
        this.fromSlots = from;
        this.toSlots = to;
        this.source = count(from);
        // ME 的目标不在槽位列表中，仓库读数另由 Ae2WindowCache 核对本次点击后的网络修订号。
        this.destination = to == null ? -1 : count(to);
    }

    /** 来源槽可能已清空或被其他物品占用，账单只使用点击前的样本。 */
    ItemStack sample() { return item.copy(); }

    /** 用同一个窗口的实测余量覆盖隔离记录，关窗后不再读取失效的槽位。 */
    void publishStorage(BlockPos3 pos, Container current) {
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || mc.thePlayer.openContainer != current
                || !matches(current, mc.theWorld.getTileEntity(pos.x, pos.y, pos.z), false)
                || mc.thePlayer.inventory.getItemStack() != null || ClickReceipts.live().unsettled()) return;
        com.gtnhrts.world.StationRegistry.get().recordInspectedInventory(pos, current);
    }

    ItemKey itemKey() {
        return ItemKeyAdapter.fromStack(item);
    }

    private long count(List<Slot> slots) {
        long result = 0;
        // 快捷栏绘制空单元可能附加空 NBT。槽位和光标使用相同的回执判定，仍严格核对非空标签。
        for (var slot : slots) result += MachineTransfer.count(slot.getStack(), item);
        return result;
    }

    boolean matches(Container current, Object liveHost, boolean reopened) {
        boolean same = opening == null ? liveHost == host && !(liveHost instanceof TileEntity te && te.isInvalid())
                : liveHost instanceof TileEntity tile && opening.matches(tile);
        return current != null && same
                && (reopened ? host != null : current == window && current.windowId == id);
    }

    void trackSplit(Slot source, Slot target) {
        if (host != null && requested > 0 && requested <= item.stackSize)
            split = new Split(source, target, MachineTransfer.count(target.getStack(), item));
    }

    boolean blockedTarget(ItemStack held) {
        if (split == null || held == null || !matchesStack(held, heldAfter) || pausedSplit) return false;
        long needed = requested - (count(toSlots) - destination);
        if (needed <= 0) return false;
        Slot target = split.target;
        ItemStack in = target.getStack();
        return window.getSlot(target.slotNumber) != target || !target.isItemValid(held)
                || in != null && (!in.isItemEqual(held) || !ItemStack.areItemStackTagsEqual(in, held)
                || Math.min(in.getMaxStackSize(), target.getSlotStackLimit()) - in.stackSize < needed);
    }

    /** Reconstruct the unfinished split from BOTH ends of the same window.
     * An item in transit is not a receipt, and a full return is a legitimate zero. */
    private int cursorCredit(Container open, Object liveHost, ItemStack held) {
        if (split == null || lastClick == null || !consistent || !acknowledgements
                || !matches(open, liveHost, false) || liveHost == null
                || open.getSlot(split.source.slotNumber) != split.source
                || open.getSlot(split.target.slotNumber) != split.target) return -1;
        if (held != null && !lastClick.settled() && ClickReceipts.live().confirmation(open) != lastClick) return -1;
        long debit = source - count(fromSlots);
        long gain = count(toSlots) - destination;
        if (gain < 0 || gain > requested || debit < gain || debit > item.stackSize
                || !matchesStack(held, debit - gain)) return -1;
        if (depositing) {
            if (!matchesStack(split.target.getStack(), split.targetBefore + gain)) return -1;
        } else if (!matchesStack(split.source.getStack(), item.stackSize - debit)) return -1;
        return (int) gain;
    }

    private boolean replacedPickup(Container open, Object hostNow, Object link) {
        return split != null && acknowledgements && dispatches == 1 && link == connection
                && matches(open, hostNow, false) && hostNow != null
                && ClickReceipts.live().resyncedPickup(link, open, id, split.source.slotNumber, lastClick)
                && open.getSlot(split.source.slotNumber) == split.source && open.getSlot(split.target.slotNumber) == split.target;
    }

    private boolean correctedSource(Container open, Object hostNow, Object link) {
        return replacedPickup(open, hostNow, link)
                && count(toSlots) == destination && matchesStack(split.target.getStack(), split.targetBefore);
    }

    // 首次拿起被拒，服务端已替换整窗和光标。空手时按真实净增补账，来源被管道改过也可以重选。
    int resyncedWithdrawal(Container open, Object hostNow, Object link, InventoryPlayer bag) {
        if (depositing || bag.getItemStack() != null || !replacedPickup(open, hostNow, link)
                || split.target.inventory != bag) return -1;
        long gain = count(toSlots) - destination;
        if (gain == 0) return 0;
        return gain > 0 && gain <= requested && source - count(fromSlots) == gain ? (int) gain : -1;
    }

    boolean resyncedSourceClick(Container open, Object hostNow, Object link) {
        return !depositing && !pausedSplit && consistent && correctedSource(open, hostNow, link);
    }

    // 只点了来源格，服务端纠正后两端和原格均未移动。尚未发送的落点点击必须废弃。
    boolean returnedSource(Container open, Object hostNow, Object link, boolean deposit) {
        return depositing == deposit && correctedSource(open, hostNow, link)
                && matchesStack(split.source.getStack(), item.stackSize) && count(fromSlots) == source;
    }

    // After S30 + S2F, only the server cursor may authorize a deposit into the bag.
    int resyncedQuota(Container open, Object hostNow, Object link, ItemStack held, int floor, int quota) {
        if (held == null || MachineTransfer.count(held, item) <= 0 || held.stackSize > held.getMaxStackSize()
                || floor < 0 || quota <= 0 || !resyncedSourceClick(open, hostNow, link)) return -1;
        var live = split.source.getStack();
        long left = count(fromSlots);
        if (live != null && MachineTransfer.count(live, item) <= 0
                || left - MachineTransfer.count(live, item) != source - item.stackSize
                || left + held.stackSize < floor) return -1;
        // The barrel can receive another batch between rendering and pickup. The server
        // replaced both sides of this single click. Never count the predicted cursor.
        return (int) Math.min(Math.min(held.stackSize, quota), left + held.stackSize - floor);
    }

    CursorReturn recoverOutput(Minecraft mc, Container open, Object hostNow, GuiClickDriver clicks, int keep, int floor,
                               boolean writable, BooleanSupplier permitted, IntConsumer settle) {
        var held = mc.thePlayer.inventory.getItemStack();
        if (keep < 0 || !permitted.getAsBoolean() || split.target.inventory != mc.thePlayer.inventory
                || held.stackSize > keep && !writable) return null;
        var slot = split.source;
        clicks.clear();
        IntSupplier actual = () -> (int) (count(toSlots) - destination);
        return new CursorReturn(mc, open, keep, writable ? slot : null, permitted, () -> settle.accept(actual.getAsInt()))
                .originalCapacity(Math.max(item.stackSize, held.stackSize)).verifyBalance(() -> matches(open, opening == null ? hostNow : opening.liveTile(), false)
                        && open.getSlot(slot.slotNumber) == slot && actual.getAsInt() == keep && count(fromSlots) >= floor
                        && (slot.getStack() == null || MachineTransfer.count(slot.getStack(), item) > 0));
    }

    CursorReturn recoverCursor(Minecraft mc, Container open, Object liveHost, GuiClickDriver clicks,
                               boolean deposit, boolean allowReturn, BooleanSupplier permitted, IntConsumer settle) {
        ItemStack held = mc.thePlayer.inventory.getItemStack();
        if (depositing != deposit || held == null || !permitted.getAsBoolean()) return null;
        int received = cursorCredit(open, liveHost, held);
        if (received < 0) return null;
        // A withdrawal can include pre-existing stock or the chest's whole source stack.
        // Deposit leftovers already belong to the player, so all can go back into the bag.
        int keep = deposit ? held.stackSize : requested - received;
        Slot origin = !deposit && allowReturn ? split.source : null;
        clicks.clear();
        IntSupplier credit = () -> cursorCredit(open, opening == null ? liveHost : opening.liveTile(), null);
        return new CursorReturn(mc, open, keep, origin, permitted,
                () -> settle.accept(credit.getAsInt())).verifyBalance(() -> {
            int moved = credit.getAsInt();
            return moved >= received && (!deposit || moved == received);
        });
    }

    // A pipe can refill the chest between clicks. Only acknowledged placements, excluding
    // the cursor, authorize credit. Return the entire unplaced remainder to the source.
    int withdrawalPrefix(Container open, Object liveHost, ItemStack held) {
        if (split == null || depositing || pausedSplit || !consistent || !acknowledgements
                || !matches(open, liveHost, false) || lastClick != null && !settled()
                || open.getSlot(split.source.slotNumber) != split.source
                || open.getSlot(split.target.slotNumber) != split.target) return -1;
        long placed = witnessed - heldAfter;
        if (placed < 0 || placed > requested) return -1;
        if (!matchesStack(held, heldAfter)) {
            // S2F 可撤回刚放下的几件。只认原箱、背包和光标同时守恒的已点击部分。
            int actual = cursorCredit(open, liveHost, held);
            return actual >= 0 && actual <= placed ? actual : -1;
        }
        if (count(toSlots) - destination < placed) return -1;
        return (int) placed;
    }

    int landedSplit(Container open, Object liveHost) {
        if (split == null || depositing || pausedSplit || !consistent || !allAccepted
                || lastClick == null || !lastClick.accepted()) return -1;
        // 拆堆被整窗同步打断时，手上已经空了，改查实际落到背包和原仓的数量。
        return corrected(open, liveHost, fromSlots, toSlots, false);
    }

    Slot returnSlot(ItemStack held) {
        if (GuiClickDriver.room(split.source, held) >= held.stackSize) return split.source;
        // Only ordinary chest slots are interchangeable. Never redirect a machine port.
        if (window instanceof net.minecraft.inventory.ContainerChest)
            for (Slot slot : fromSlots) {
                if (slot.getClass() == Slot.class && slot.inventory == split.source.inventory
                        && GuiClickDriver.room(slot, held) >= held.stackSize) return slot;
            }
        return null;
    }

    void pauseSplit() {
        if (split != null && !depositing && consistent && acknowledgements && lastClick != null && heldAfter > 0)
            pausedSplit = true;
    }

    boolean pausedSplit() { return pausedSplit; }

    private boolean matchesStack(ItemStack stack, long expected) {
        return expected == 0 ? stack == null : expected > 0 && MachineTransfer.count(stack, item) == expected;
    }

    /** 每次只放行原队列的下一步。拿起整组时 witnessed 包含光标，归还余量时它会相应减少。 */
    boolean canFinishSplit(Container open, Object liveHost, ItemStack cursor) {
        if (!pausedSplit || !matches(open, liveHost, false) || !consistent || !settled() || heldAfter <= 0
                || !matchesStack(cursor, heldAfter)) return false;
        Slot source = split.source, target = split.target;
        return open.getSlot(source.slotNumber) == source && open.getSlot(target.slotNumber) == target
                && matchesStack(source.getStack(), item.stackSize - witnessed)
                && matchesStack(target.getStack(), split.targetBefore + witnessed - heldAfter)
                && source.isItemValid(item) && target.isItemValid(item);
    }

    /** 只认暂停前已确认拿起的数量。重新开箱后必须等整窗同步，避免将空占位槽误认成整组取出。 */
    int recoveredSplit(Container open, Object liveHost, List<Slot> from, List<Slot> to) {
        if (!pausedSplit || !matches(open, liveHost, true) || !consistent || !settled() || depositing
                || (open != window && !ChestWindowSync.received(open))) return -1;
        return new TransferBalance((int) Math.min(Integer.MAX_VALUE, witnessed),
                count(to) - destination, source - count(from)).paired();
    }

    /** Count the cursor on the player side throughout a split. Only the change inside
     * each actual click counts. Intervening pipe traffic never contributes to the sum. */
    void dispatch(Minecraft mc, GuiClickDriver clicks, boolean deposit) {
        if (!clicks.hasQueuedOps()) {
            clicks.tick(mc);
            return;
        }
        var inventory = mc.thePlayer.inventory;
        long held = MachineTransfer.count(inventory.getItemStack(), item);
        long beforeFrom = count(fromSlots) + (deposit ? held : 0);
        long beforeTo = toSlots == null ? 0 : count(toSlots) + (deposit ? 0 : held);
        if (!clicks.tick(mc)) return;
        if (!dispatched) connection = mc.getNetHandler();
        dispatched = true;
        dispatches++;
        if (lastClick != null && (!lastClick.settled() || depositing != deposit)) acknowledgements = false;
        if (lastClick != null && !lastClick.accepted()) allAccepted = false;
        depositing = deposit;
        lastClick = ClickReceipts.live().confirmation(window);
        held = MachineTransfer.count(inventory.getItemStack(), item);
        heldAfter = held;
        long loss = beforeFrom - count(fromSlots) - (deposit ? held : 0);
        long gain = toSlots == null ? loss : count(toSlots) + (deposit ? 0 : held) - beforeTo;
        if (lastClick == null) acknowledgements = false;
        if (loss != gain) consistent = false;
        returnedRemainder = loss < 0 && inventory.getItemStack() == null;
        witnessed += loss;
    }

    // 无尽箱可以在客户端放下时直接抽走前一组。整窗纠正后只核本次落点和玩家扣量，
    // 不要求箱内旧库存还在。仍由 ClickReceipts 单独核对光标和来源格。
    void allowLineDeposit(InventoryPlayer bag) {
        if (!depositing || split == null || heldAfter != 0 || !acknowledgements
                || witnessed != requested || requested <= 0 || split.source.inventory != bag
                || split.target.inventory == bag || !toSlots.contains(split.target)) return;
        Slot target = split.target;
        ClickReceipts.live().allowConsumedInput(window, target.slotNumber, () -> {
            if (window.getSlot(target.slotNumber) != target || bag.getItemStack() != null
                    || source - count(fromSlots) != requested
                    || !matchesStack(target.getStack(), (long) split.targetBefore + requested)) return false;
            consistent = true;
            return true;
        });
    }

    /** 只读仍属于玩家的格子。丢窗时不再要求原箱库存静止，也不把预测当成回执。 */
    int afterClose(Minecraft mc, boolean deposit) {
        var bag = mc.thePlayer.inventory;
        if (bag.getItemStack() != null) return -1;
        if (!dispatched) return ClickReceipts.live().unsettled() ? -1 : 0;
        if (connection == null || connection != mc.getNetHandler() || deposit != depositing
                || !acknowledgements || !allAccepted || lastClick == null || heldAfter != 0) return -1;
        var receipts = ClickReceipts.live();
        int shift = resyncedShift();
        if (shift < 0 && (receipts.unsettled() ? !receipts.allAcceptedOnSameConnection(connection, lastClick)
                : !lastClick.accepted())) return -1;
        var player = deposit ? fromSlots : toSlots;
        if (player == null || player.isEmpty() || player.stream().anyMatch(s -> s.inventory != bag)) return -1;
        long change = deposit ? source - count(player) : count(player) - destination;
        if (change < 0 || change > requested) return -1;
        if (shift >= 0) return change == shift ? shift : -1;
        // ME 终端没有可读的目标格，实际接受量可以小于客户端整组移走的预测。
        if (toSlots != null && change != witnessed && (consistent || change != requested)) return -1;
        return (int) change;
    }

    boolean depositUnmoved(Container open) {
        return open == window && open.windowId == id && !ClickReceipts.live().unsettled()
                && (!dispatched || depositing && settled() && witnessed == 0)
                && source == count(fromSlots) && (toSlots == null || destination == count(toSlots));
    }

    boolean settled() {
        return acknowledgements && lastClick != null && lastClick.settled();
    }

    // 服务器已结算整组取料，但整理/转运后主背包没有得到这组。只允许重读换源，不记入实收。
    boolean shiftedAway(Container open, Object liveHost, Object link) {
        return !depositing && split == null && dispatches == 1 && connection == link && link != null
                && matches(open, liveHost, false) && settled() && lastClick.accepted() && heldAfter == 0
                && witnessed == requested && requested > 0 && source - count(fromSlots) == requested
                && toSlots != null && count(toSlots) == destination;
    }

    boolean confirmedNoMove() { return resyncedShift() == 0; }

    private int resyncedShift() {
        if (dispatches != 1 || toSlots == null || !settled()) return -1;
        int amount = lastClick.storageShift();
        return amount <= requested ? amount : -1;
    }

    boolean verified() {
        int shift = resyncedShift();
        return shift >= 0 ? shift > 0 : consistent && settled() && witnessed > 0 && witnessed <= requested;
    }

    /** 箱内可能已分拣或被漏斗抽走。每组都须被接受，且点击本身确实移出了整笔。 */
    boolean acceptedDeposit(Container open, Object liveHost) {
        return depositing && allAccepted && verified() && lastClick.accepted() && heldAfter == 0
                && witnessed == requested && matches(open, liveHost, false);
    }

    /** 最后一批点击的 S32 已齐，丢窗使 poll 无法发布常规确认。 */
    int confirmedBeforeWindowLoss(Object link, int gain) {
        return !depositing && acknowledgements && allAccepted && heldAfter == 0 && gain == requested
                && ClickReceipts.live().allAcceptedOnSameConnection(link, lastClick) ? gain : 0;
    }

    /** 产线拆堆需连同归还余量的最后一击一起确认。只核销这次点击实移且原背包恰好收到的数量。 */
    int acceptedSplit(Object link, net.minecraft.entity.player.InventoryPlayer bag) {
        if (split == null || split.target.inventory != bag || pausedSplit || depositing || !consistent
                || !acknowledgements || !allAccepted || lastClick == null || heldAfter != 0
                || witnessed != requested || count(toSlots) - destination != requested) return 0;
        return ClickReceipts.live().unsettled() ? confirmedBeforeWindowLoss(link, requested)
                : lastClick.accepted() ? requested : 0;
    }

    /** 外接箱可能在点击内补货或刷新大堆叠计数。源端失配时只认整笔 S32 接受且背包恰好实收的请求。 */
    int confirmedOutput(int gain) {
        if (!settled() || depositing || heldAfter != 0 || gain <= 0) return 0;
        int shift = resyncedShift();
        if (shift >= 0) return gain >= shift ? shift : 0;
        if (verified()) return gain >= witnessed ? (int) witnessed : 0;
        return allAccepted && lastClick.accepted() && gain == requested ? gain : 0;
    }

    /** 拾取同种物品后原格放不下，余量已退回。只把点击净移出的数量记作出库。 */
    int splitAfterPickup(Container open, Object liveHost, int actual) {
        if (split == null || pausedSplit || depositing || !returnedRemainder || !consistent || !settled()
                || !matches(open, liveHost, false) || witnessed < 0 || witnessed >= requested
                || open.getSlot(split.source.slotNumber) != split.source
                || open.getSlot(split.target.slotNumber) != split.target) return -1;
        // 拾取可能横跨两格。原目标格必须确有额外增长，整个背包和原箱仍须分别对账。
        int gainedHere = MachineTransfer.count(split.target.getStack(), item) - split.targetBefore;
        if (gainedHere <= witnessed || gainedHere > actual || count(toSlots) - destination != actual
                || source - count(fromSlots) != witnessed
                || !matchesStack(split.source.getStack(), item.stackSize - witnessed)) return -1;
        return (int) witnessed;
    }

    // 整组预测可能被服务器改成部分成交。在原地或重开后用同一组实物重新核算。
    // 不接受只有一端变化的预测，不把鼠标上未放下的余量算作到账。
    TransferBalance snapshot(List<Slot> from, List<Slot> to) {
        long removed = source - count(from), received = count(to) - destination;
        return depositing ? new TransferBalance(requested, removed, received)
                : new TransferBalance(requested, received, removed);
    }

    int corrected(Container open, Object liveHost, List<Slot> from, List<Slot> to, boolean reopened) {
        if (to == null || destination < 0 || !matches(open, liveHost, reopened)
                || !settled() || ClickReceipts.live().unsettled()
                || reopened && !ChestWindowSync.received(open)) return -1;
        int actual = snapshot(from, to).paired();
        int shift = resyncedShift();
        if (shift >= 0) return actual == shift ? shift : -1;
        return actual >= 0 && actual <= witnessed ? actual : -1;
    }

    /** 0 表示双方都没有变化，-1 表示身份或数量不符（可能仍在同步）。 */
    int moved(Container current, Object liveHost, List<Slot> from, List<Slot> to, boolean reopened) {
        if (!matches(current, liveHost, reopened)) return -1;
        if (!reopened && lastClick != null && !lastClick.settled()) return -1;
        // 取回执当时核实的量。之后管道可能已补货，客户端点下去时的预测也可能偏大或偏小。
        int shift = resyncedShift();
        if (shift >= 0) return shift;
        long debit = source - count(from);
        if (!reopened && to != null && verified()) {
            // A hopper may already have removed the deposit or replenished the source.
            // A magnet may add more to the bag, but it cannot increase this receipt.
            long credit = count(to) - destination;
            if (!depositing) return credit >= witnessed ? (int) witnessed : -1;
            if (debit == witnessed) return (int) witnessed;
            // The bag may pick up more of the same item while the server applies the
            // deposit. Require the full acknowledged gain at the destination as well.
            if (item.getMaxStackSize() > 1 && debit >= 0 && debit < witnessed && credit == witnessed && ++depositReads >= 3)
                return (int) witnessed;
            return -1;
        }
        if (destination < 0) return debit >= 0 && debit <= requested ? (int) debit : -1;
        return to == null ? -1 : new TransferBalance(requested, count(to) - destination, debit).paired();
    }
}
