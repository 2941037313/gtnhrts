package com.gtnhrts.production.execution.actions;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.UnifiedStorageBridge.FluidExchange;
import com.gtnhrts.compat.UnifiedStorageBridge.Ae2Snapshot;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** 单容器收发。只在原窗口内走一次原生操作，随后核对容器、实际毫桶数和网络增量。 */
final class Ae2FluidTransfer {
    private enum Phase { PICK, SEND, WAIT, PUT, VERIFY }
    private final Container window;
    private final Slot landing;
    private FluidExchange exchange;
    private final int inputs, held, requested;
    private int outputs;
    private Phase phase;
    private Ae2Snapshot prior;
    private boolean recheckNeeded;
    private int ticks;
    private boolean rejected;

    private Ae2FluidTransfer(Minecraft mc, Container window, GuiClickDriver clicks, Slot source,
                             Slot landing, FluidExchange exchange) {
        this.window = window;
        this.landing = landing;
        this.exchange = exchange;
        requested = exchange.amount();
        inputs = count(mc, exchange.input());
        outputs = count(mc, exchange.output());
        held = StorageFetchAction.countInPlayerMainInv(mc, exchange.fluid());
        // 多件直接上光标时，AE2 会尝试把产物塞到背包甚至掉落世界。先分出一件，始终保留一个回位。
        if (source != landing) clicks.enqueueMoveExact(window, source, landing, 1);
        phase = Phase.PICK;
    }

    private static int count(Minecraft mc, ItemStack sample) {
        int count = 0;
        for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (ClickPrediction.sameKind(sample, stack)) count += stack.stackSize;
        }
        return count;
    }

    // A single tank returns to the very same slot. Never split a protected stack or take a parked hotbar loan.
    static boolean canExchange(int index, ItemStack stack) {
        return !TaskManager.isReservedProductionHotbarSlot(index) || index >= 0 && index < 9
                && stack != null && stack.stackSize == 1 && ItemKeyAdapter.isBulkFluidCarrier(stack);
    }

    static Slot landing(List<Slot> slots, Slot source, FluidExchange exchange) {
        if (source.getStack().stackSize == 1) return source.isItemValid(exchange.output()) ? source : null;
        for (Slot slot : slots) {
            if (!slot.getHasStack() && !TaskManager.isReservedProductionHotbarSlot(slot.getSlotIndex())
                    && slot.isItemValid(exchange.input()) && slot.isItemValid(exchange.output())) return slot;
        }
        return null;
    }

    static Ae2FluidTransfer fill(Minecraft mc, Container open, GuiClickDriver clicks, ItemKey fluid,
                                 int amount, Map<ItemKey, Integer> reserved, Predicate<ItemStack> permitted) {
        var request = ItemKeyAdapter.toFluidStack(fluid, amount);
        if (request == null || mc.thePlayer.inventory.getItemStack() != null) return null;
        var slots = ContainerSlotAdapter.inspect(open, null, null).playerSlots;
        var pending = new LinkedHashMap<>(reserved);
        Slot source = null, dest = null;
        FluidExchange best = null;
        for (Slot slot : slots) {
            ItemStack stack = slot.getStack();
            if (ProductionInventory.availableInStack(stack, pending) <= 0 || !slot.canTakeStack(mc.thePlayer)
                    || !canExchange(slot.getSlotIndex(), stack) || !FluidCarrierChoice.enabled(stack)) continue;
            var candidate = UnifiedStorageBridge.ae2FluidExchange(stack, request);
            if (candidate == null || candidate.amount() > amount || !candidate.fluid().equals(fluid)
                    || !permitted.test(candidate.output())) continue;
            Slot empty = landing(slots, slot, candidate);
            if (empty == null) continue;
            if (best == null || FluidCarrierChoice.score(stack, candidate.amount(), amount)
                    > FluidCarrierChoice.score(best.input(), best.amount(), amount)) {
                source = slot;
                dest = empty;
                best = candidate;
            }
        }
        return best == null ? null : new Ae2FluidTransfer(mc, open, clicks, source, dest, best);
    }

    static Ae2FluidTransfer drain(Minecraft mc, Container open, GuiClickDriver clicks, int index, ItemStack expected) {
        if (mc.thePlayer.inventory.getItemStack() != null || !canExchange(index, expected)) return null;
        var slots = ContainerSlotAdapter.inspect(open, null, null).playerSlots;
        for (Slot slot : slots) {
            if (slot.getSlotIndex() != index || !slot.canTakeStack(mc.thePlayer)
                    || !ClickPrediction.same(expected, slot.getStack())) continue;
            var exchange = UnifiedStorageBridge.ae2FluidExchange(expected, null);
            if (exchange == null) return null;
            Slot empty = landing(slots, slot, exchange);
            return empty == null ? null : new Ae2FluidTransfer(mc, open, clicks, slot, empty, exchange);
        }
        return null;
    }

    ItemKey fluid() { return exchange.fluid(); }
    // PICK/SEND 只整理了背包。WAIT 之后须有服务端返回的实物，禁止重放 ME 请求。
    int afterClose(Minecraft mc) {
        if (mc.thePlayer.inventory.getItemStack() != null) return -1;
        if (phase == Phase.PICK || phase == Phase.SEND) return 0;
        if (rejected) return count(mc, exchange.input()) == inputs && count(mc, exchange.output()) == outputs
                && StorageFetchAction.countInPlayerMainInv(mc, fluid()) == held ? 0 : -1;
        int delta = StorageFetchAction.countInPlayerMainInv(mc, fluid()) - held;
        return count(mc, exchange.input()) == inputs - 1 && count(mc, exchange.output()) == outputs + 1
                && delta == (exchange.deposit() ? -amount() : amount()) ? amount() : -1;
    }

    int amount() { return rejected ? 0 : exchange.amount(); }

    String failure() {
        if (rejected) return RtsI18n.zhEn("ME 未收发流体，请检查权限、容量、供电和容器",
                "No fluid transferred. Check ME access, capacity, power and container");
        if (amount() == requested) return "";
        String volume = amount() + "/" + requested + " mB";
        return exchange.deposit()
                ? RtsI18n.zhEn("ME 仅接收 " + volume + "，余量已放回背包",
                        "ME accepted " + volume + " · Remainder returned to inventory")
                : RtsI18n.zhEn("ME 仅取出 " + volume + "，已放回背包",
                        "ME supplied " + volume + " · Container returned to inventory");
    }

    static boolean confirmed(Ae2Snapshot before, Ae2Snapshot after, ItemKey key, int delta,
                             int heldDelta, int inputDelta, int outputDelta) {
        return before.available() && after.available() && before.fluidChannel() && after.fluidChannel()
                && after.inventoryRevision() > before.inventoryRevision() && delta != 0
                && before.fluids().getOrDefault(key, 0L) - after.fluids().getOrDefault(key, 0L) == delta
                && heldDelta == delta && inputDelta == -1 && outputDelta == 1;
    }

    /**
     * 满盘时 ME 可能不下发任何新列表。仅在原容器已核实回位、网络无变化时，
     * 关闭原窗并复用单站盘点读取新列表。此路径没有收发动作，原失败提示仍交给玩家。
     */
    static boolean needsRecheck(Ae2Snapshot prior, Ae2Snapshot after) {
        return prior.available() && after.available() && prior.fluidChannel() && after.fluidChannel()
                && prior.inventoryRevision() > 0 && prior.inventoryRevision() == after.inventoryRevision();
    }

    Recheck recheckAfterRejection(Minecraft mc, BlockPos3 pos) {
        if (!recheckNeeded || HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return null;
        WorldStation station = StationRegistry.get().getStationAt(pos);
        if (station == null) return null;
        Object host = Recheck.host(mc, pos);
        if (host == null) return null;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        return HeadlessContainerHelper.getOpenServerContainer(mc) == null ? new Recheck(station, host) : null;
    }

    static final class Recheck {
        private final BlockPos3 pos;
        private final Object original;
        private final ChestIndexAction reader;

        private Recheck(WorldStation station, Object original) {
            this.pos = station.pos;
            this.original = original;
            reader = new ChestIndexAction(List.of(station));
        }

        private static Object host(Minecraft mc, BlockPos3 pos) {
            if (WorldStation.AE2_WIRELESS_POS.equals(pos))
                return UnifiedStorageBridge.wirelessLinkIdentity(UnifiedStorageBridge.findLinkedWirelessTerminalStack(mc.thePlayer));
            var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
            return tile != null && !tile.isInvalid() && UnifiedStorageBridge.isAe2TerminalOrChest(tile) ? tile : null;
        }

        IExecutionStep.Status tick(Minecraft mc) {
            if (mc.thePlayer.inventory.getItemStack() != null || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                    || !original.equals(host(mc, pos)) || StationRegistry.get().getStationAt(pos) == null) {
                cancel(mc);
                return IExecutionStep.Status.FAILED;
            }
            reader.tick(mc);
            return reader.isDone() ? IExecutionStep.Status.FAILED : IExecutionStep.Status.RUNNING;
        }

        void cancel(Minecraft mc) { reader.cancel(mc); }

        String status() {
            return RtsI18n.zhEn("ME 未收发流体，正在核对库存", "No ME fluid transferred. Rechecking stock");
        }
    }

    /** 返回 true 表示已核对并收回容器。此时调用方检查 failure()，拒收或部分收发都不得重发。 */
    boolean tick(Minecraft mc, BlockPos3 pos, Ae2WindowCache repository, GuiClickDriver clicks) {
        if (mc.thePlayer.openContainer != window || !repository.matches(mc, window, pos))
            throw new ClickReceipts.Hold(RtsI18n.zhEn("ME 流体操作中窗口已变化，请核对容器",
                    "ME window changed during fluid transfer. Check the container"));
        if (!clicks.isIdle()) {
            clicks.tick(mc);
            return false;
        }
        ItemStack cursor = mc.thePlayer.inventory.getItemStack();
        switch (phase) {
            case PICK -> {
                if (cursor != null || !ClickPrediction.same(exchange.input(), landing.getStack())
                        || !landing.canTakeStack(mc.thePlayer)) {
                    rejected = true;
                    return true;
                }
                clicks.enqueueLeftClick(window, landing.slotNumber);
                phase = Phase.SEND;
            }
            case SEND -> {
                if (rejected || landing.getHasStack() || !ClickPrediction.same(exchange.input(), cursor)
                        || count(mc, exchange.input()) != inputs - 1 || count(mc, exchange.output()) != outputs) {
                    rejected = true;
                    if (!clicks.ensureCursorEmpty(mc, window, false, landing)) {
                        clicks.tick(mc);
                        return false;
                    }
                    return true;
                }
                prior = UnifiedStorageBridge.readAe2Snapshot(mc, window);
                if (prior.available() && prior.fluidChannel()) {
                    repository.sent(pos, prior);
                    if (UnifiedStorageBridge.sendAe2FluidExchange(mc, window, prior, exchange)) {
                        if (!exchange.deposit())
                            StationRegistry.get().reserveAe2Fluid(pos, fluid(), amount());
                        phase = Phase.WAIT;
                        return false;
                    }
                }
                rejected = true;
                phase = Phase.PUT;
            }
            case WAIT -> {
                if (ClickPrediction.same(exchange.input(), cursor)) {
                    if (++ticks < Ae2SyncWindow.MAX_TICKS) return false;
                    rejected = true;
                } else if (!ClickPrediction.same(exchange.output(), cursor)) {
                    var partial = exchange.partialResult(cursor);
                    if (partial == null || !landing.isItemValid(cursor))
                        throw new ClickReceipts.Hold(RtsI18n.zhEn("ME 返回的容器或装液量不符，请核对光标和网络",
                                "Unexpected container or fluid volume. Check the cursor and ME network"));
                    exchange = partial;
                    outputs = count(mc, cursor);
                }
                phase = Phase.PUT;
            }
            case PUT -> {
                if (landing.getHasStack() || !ClickPrediction.same(rejected ? exchange.input() : exchange.output(), cursor))
                    throw new ClickReceipts.Hold(RtsI18n.zhEn("ME 流体容器返回槽或光标已变化",
                            "ME container return slot or cursor changed"));
                clicks.enqueueLeftClick(window, landing.slotNumber);
                phase = Phase.VERIFY;
                ticks = 0;
            }
            case VERIFY -> {
                Ae2Snapshot after = UnifiedStorageBridge.readAe2Snapshot(mc, window);
                if (rejected) {
                    if (cursor == null && ClickPrediction.same(exchange.input(), landing.getStack())
                            && prior.available() && after.available() && prior.fluidChannel() && after.fluidChannel()
                            && prior.fluids().getOrDefault(fluid(), 0L).equals(after.fluids().getOrDefault(fluid(), 0L))
                            && count(mc, exchange.input()) == inputs && count(mc, exchange.output()) == outputs
                            && StorageFetchAction.countInPlayerMainInv(mc, fluid()) == held) {
                        recheckNeeded = needsRecheck(prior, after);
                        return true;
                    }
                    throw new ClickReceipts.Hold(RtsI18n.zhEn("ME 流体操作未确认，请核对网络和容器",
                            "Unconfirmed ME fluid transfer. Check the network and container"));
                }
                if (afterClose(mc) > 0 || cursor == null && ClickPrediction.same(exchange.output(), landing.getStack())
                        && confirmed(prior, after, fluid(),
                        exchange.deposit() ? -amount() : amount(), StorageFetchAction.countInPlayerMainInv(mc, fluid()) - held,
                        count(mc, exchange.input()) - inputs, count(mc, exchange.output()) - outputs)) return true;
                if (++ticks >= Ae2SyncWindow.MAX_TICKS)
                    throw new ClickReceipts.Hold(RtsI18n.zhEn("ME 流体收发数量未能核对，请检查原网络和背包",
                            "Fluid totals do not match. Check the original ME network and inventory"));
            }
        }
        return false;
    }
}
