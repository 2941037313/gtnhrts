package com.gtnhrts.production.execution.actions;

import com.gtnhrts.FailureLog;
import com.gtnhrts.production.execution.SupplyVisits;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationRegistry.StorageSelector;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** One terminal/API request. Production jobs own their own partial waves and never enter this loop. */
public final class DirectFetchAction implements IExecutionStep {
    static final int MAX_VISITS = 64;
    private static final int MAX_STALLED_TICKS = 2400;

    private final ItemKey target;
    private final int requested;
    private final Set<BlockPos3> attempted = new HashSet<>();
    private Object world, player;
    private StorageFetchAction visit;
    private StorageDepositAction makeRoom;
    private final Set<BlockPos3> triedPacks = new HashSet<>();
    private int freeBefore;
    private int visits, stalledTicks, inventoryBefore;
    private final SupplyVisits history = new SupplyVisits();
    private int scannedRemaining = -1;
    private int refreshTicks;
    private int refreshRevision;
    private String failure = "";
    private Status state = Status.RUNNING;

    public DirectFetchAction(ItemKey target, int requested) {
        this.target = target;
        this.requested = requested;
    }

    public static int maximum(ItemKey target) {
        return target.isFluid() ? 36 * 64 * 1000 : 36 * 64;
    }

    public boolean start(Minecraft mc) {
        if (world != null || target == null || requested < 1 || requested > maximum(target)) return false;
        world = mc.theWorld;
        player = mc.thePlayer;
        inventoryBefore = StorageFetchAction.countInPlayerMainInv(mc, target);
        if (inventoryBefore > Integer.MAX_VALUE - requested) {
            fail(zhEn("背包数量超出可核对范围", "Cannot verify this amount in the inventory"));
            return false;
        }
        return advance(mc) == Status.RUNNING;
    }

    // Each visit receives exactly the previous visit's remainder. This is measured in items or mB,
    // never in stacks, physical fluid carriers, cached stock, or the player's pre-existing inventory.
    @Override public boolean reconcileRejected(Minecraft mc) {
        return makeRoom != null ? makeRoom.reconcileRejected(mc) : visit != null && visit.reconcileRejected(mc);
    }

    public boolean tryAcceptBeforeWindowLoss(Minecraft mc) {
        if (makeRoom != null) return makeRoom.tryAcceptBeforeWindowLoss(mc);
        return visit != null && visit.tryAcceptBeforeWindowLoss(mc);
    }

    int remaining() {
        return visit == null ? requested : visit.remainingUnits(target);
    }

    private long received() {
        return (long) requested - remaining() + (visit == null ? 0 : visit.directSurplus());
    }

    boolean inventoryMatches(int before, int now) {
        return (long) now - before == received();
    }

    public String progress() {
        int left = remaining();
        String unit = target.isFluid() ? " mB" : "";
        return target.displayName + zhEn(" · 确认实收 ", " · Received ") + received() + unit
                + zhEn(" · 未取 ", " · Remaining ") + left + unit;
    }

    public BlockPos3 getChestPos() {
        return visit == null ? null : visit.getChestPos();
    }

    Map<ItemKey, Set<BlockPos3>> exhausted() {
        return attempted.isEmpty() ? Map.of() : Map.of(target, Set.copyOf(attempted));
    }

    private boolean canSwitch() {
        return state == Status.RUNNING && visits < MAX_VISITS && remaining() > 0
                && (visit == null || !visit.hasPendingTransfer());
    }

    BlockPos3 select(Map<BlockPos3, Map<ItemKey, Integer>> snapshot, BlockPos3 feet, Predicate<BlockPos3> readable) {
        if (!canSwitch()) return null;
        int need = remaining();
        var candidates = new ArrayList<StorageSelector.FetchCandidate>();
        for (var source : snapshot.entrySet()) {
            BlockPos3 pos = source.getKey();
            if (attempted.contains(pos) || !readable.test(pos)) continue;
            int stock = 0;
            for (var entry : source.getValue().entrySet()) {
                if (entry.getValue() > 0 && entry.getKey().matches(target))
                    stock = (int) Math.min(Integer.MAX_VALUE, (long) stock + entry.getValue());
            }
            if (stock > 0) candidates.add(new StorageSelector.FetchCandidate(pos, 1, 0, stock >= need, stock));
        }
        return StorageSelector.selectBestFetch(candidates, feet);
    }

    StorageFetchAction beginVisit(BlockPos3 source, BlockPos3 partner) {
        if (!canSwitch() || !attempted.add(source))
            throw new IllegalStateException("Invalid storage visit " + source);
        if (partner != null) attempted.add(partner);
        visits++;
        stalledTicks = 0;
        return visit = StorageFetchAction.direct(source, target, remaining());
    }

    private Status advance(Minecraft mc) {
        if (visits >= MAX_VISITS) return fail(zhEn("达到单次取物访问上限", "Storage visit limit reached"));
        var registry = StationRegistry.get();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Predicate<BlockPos3> readable = pos -> StorageAccessConfig.get().isStorageReadable(pos, feet, target);
        attempted.removeIf(pos -> history.refreshed(target, pos));
        BlockPos3 next = select(registry.getFetchSnapshot(exhausted()), feet, readable);
        if (next == null && scannedRemaining != remaining()) {
            scannedRemaining = remaining();
            registry.scanAroundPlayer();
            registry.refreshNearbyClientSyncedStorages(mc.theWorld, feet);
            attempted.removeIf(pos -> history.refreshed(target, pos));
            next = select(registry.getFetchSnapshot(exhausted()), feet, readable);
            // 缓存命中的箱子已空，附近其它箱子可能刚刚补过货。只发一轮只读请求，绝不逐箱开窗。
            if (next == null && visit != null) {
                int requestedReads = 0;
                for (var station : registry.getStationsSortedByDistance(feet)) {
                    var p = station.pos;
                    if (station.type != com.gtnhrts.world.StationType.STORAGE || WorldStation.isZeroWalkVirtualStorage(p)
                            || !mc.theWorld.blockExists(p.x, p.y, p.z) || !readable.test(p)) continue;
                    com.gtnhrts.world.WorkshopObservations.get().requestStorage(p);
                    if (++requestedReads == 8) break;
                }
                if (requestedReads > 0) {
                    refreshTicks = 24;
                    refreshRevision = registry.getStorageRevision();
                    FailureLog.event("取物换源前复查附近库存 " + requestedReads + " 处 " + progress());
                    return Status.RUNNING;
                }
            }
        }
        if (next == null && refreshTicks > 0) return Status.RUNNING;
        refreshTicks = 0;
        if (next == null) {
            String why = received() > 0
                    ? zhEn("已保留取到的部分，没有找到可补齐余量的库存", "Partial delivery retained. No source for the remainder")
                    : zhEn("未找到可继续取物的来源", "No readable source remaining");
            if (visit != null && visit.atPacketLimit()) why = zhEn("本次访问已达操作上限", "Withdrawal limit reached");
            else if (visit != null && (received() == 0 || !visit.getFailureReason().isEmpty())) why += " · " + visit.skipReason();
            return fail(why);
        }
        if (visit != null) {
            FailureLog.event("取物换源 @" + getChestPos() + " -> " + next + " " + progress() + " " + visit.skipReason());
            if (visit.canTryOtherStorage()) visit.cancel(mc);
        }
        beginVisit(next, partner(mc, next));
        return Status.RUNNING;
    }

    private static BlockPos3 partner(Minecraft mc, BlockPos3 pos) {
        return WorldStation.isZeroWalkVirtualStorage(pos) ? null : StationRegistry.findPairedDoubleChestPos(mc.theWorld, pos);
    }

    @Override
    public Status tick(Minecraft mc) {
        if (state != Status.RUNNING) return state;
        if (mc.theWorld != world || mc.thePlayer != player || visit == null)
            return fail(zhEn("世界或玩家已改变，停止取物", "World or player changed"));
        if (makeRoom != null) return tickMakeRoom(mc);
        if (refreshTicks > 0) {
            int revision = StationRegistry.get().getStorageRevision();
            if (--refreshTicks > 0 && revision == refreshRevision) return Status.RUNNING;
            refreshRevision = revision;
            return advance(mc);
        }
        if (++stalledTicks > MAX_STALLED_TICKS)
            throw new ClickReceipts.Hold(zhEn("取物长时间无进展，请核对背包和来源", "Withdrawal stalled. Check inventory and source"));
        int before = remaining();
        Status result = visit.tick(mc);
        if (remaining() < before) stalledTicks = 0;
        if (result == Status.RUNNING) return result;
        // A manual transfer or a late second slot update must not be counted as a new withdrawal.
        if (!visit.hasPendingTransfer() && !inventoryMatches(inventoryBefore, StorageFetchAction.countInPlayerMainInv(mc, target)))
            throw new ClickReceipts.Hold(zhEn("背包净增量与取物回执不符，请核对物品", "Inventory change differs from withdrawal receipts"));
        boolean held = mc.thePlayer.inventory.getItemStack() != null;
        if (visit.stoppedByInventorySpace() && !held && canSwitch() && startMakeRoom(mc))
            return Status.RUNNING;
        Status settled = finishVisit(result, held, visit.stoppedByInventorySpace());
        if (settled != Status.RUNNING) return settled;
        // The partner may have been in an unloaded chunk at selection time.
        BlockPos3 partner = partner(mc, getChestPos());
        if (partner != null) attempted.add(partner);
        var pos = getChestPos();
        boolean empty = visit.getStorageExhaustedKeys().contains(target);
        if (!WorldStation.isVirtualBackpackPos(pos)) {
            history.remember(target, pos, remaining(), empty);
            retryPartial(empty, StationRegistry.get().getStoredCountIn(pos, target));
        }
        return advance(mc);
    }

    // 部分实收且原处仍有货时可再取。零进展时只接受新的已确认读数。
    void retryPartial(boolean empty, int stock) {
        if (!empty && stock > 0 && visit.partlyReceived(target))
            attempted.remove(getChestPos());
    }

    /** A terminal withdrawal promises an increase in the main inventory. Only move other items. */
    private boolean startMakeRoom(Minecraft mc) {
        var registry = StationRegistry.get();
        registry.refreshVirtualCarriedBackpacks(mc.thePlayer);
        var pack = BackpackStorageBridge.positions().stream()
                .filter(BackpackStorageBridge::crafting)
                .filter(p -> registry.getStationAt(p) != null)
                .filter(p -> !triedPacks.contains(p) && registry.getKnownFreeSlots(p) != 0)
                .filter(p -> StorageAccessConfig.get().isStorageReadable(p, null))
                .min(BackpackStorageBridge::compare).orElse(null);
        if (pack == null) return false;
        freeBefore = ProductionInventory.freeSlots(mc);
        int slots = Math.min(4, Math.max(1, (remaining() - 1) / 64 + 1));
        triedPacks.add(pack);
        makeRoom = new StorageDepositAction(pack, Set.of(target), freeBefore + slots);
        return true;
    }

    private Status tickMakeRoom(Minecraft mc) {
        Status result = makeRoom.tick(mc);
        if (result == Status.RUNNING) return result;
        if (result == Status.FAILED) return fail(makeRoom.getFailureReason());
        triedPacks.add(makeRoom.getChestPos());
        makeRoom = null;
        if (ProductionInventory.freeSlots(mc) <= freeBefore)
            return startMakeRoom(mc) ? Status.RUNNING : fail(zhEn("背包空间不足", "Insufficient inventory space"));
        // Resume the same source for its outstanding units only.
        var source = getChestPos();
        attempted.remove(source);
        beginVisit(source, partner(mc, source));
        return Status.RUNNING;
    }

    Status finishVisit(Status result, boolean cursorHeld, boolean full) {
        if (state != Status.RUNNING) return state;
        if (visit.hasPendingTransfer() || cursorHeld) {
            String reason = zhEn("取物回执不明确，请核对背包和来源", "Check unconfirmed withdrawal")
                    + " " + visit.getFailureReason();
            fail(reason);
            throw new ClickReceipts.Hold(reason);
        }
        if (result == Status.DONE && remaining() == 0) return state = Status.DONE;
        if (full) return fail(zhEn("背包空间不足", "Insufficient inventory space"));
        if (result == Status.FAILED && !visit.canTryOtherStorage()) return fail(visit.getFailureReason());
        // A backpack can move to a new slot while being opened. Do not retry either address.
        attempted.add(visit.getChestPos());
        return Status.RUNNING;
    }

    private Status fail(String reason) {
        failure = progress() + " · " + reason;
        return state = Status.FAILED;
    }

    @Override
    public String getStatusText() {
        if (makeRoom != null) return zhEn("正在用随身背包腾位置", "Making room in a backpack") + " · " + progress();
        if (refreshTicks > 0) return zhEn("正在复查附近库存", "Refreshing nearby stock") + " · " + progress();
        return visit == null ? progress() : visit.getStatusText() + " · " + progress();
    }

    @Override
    public String diagnosticDetail() {
        return progress() + " visits=" + visits + (visit == null ? "" : " " + visit.diagnosticDetail());
    }

    @Override
    public String getFailureReason() { return failure; }

    @Override
    public void cancel(Minecraft mc) {
        if (makeRoom != null) {
            makeRoom.cancel(mc);
            makeRoom = null;
        }
        boolean pending = visit != null && visit.hasPendingTransfer();
        if (state == Status.RUNNING) fail(pending
                ? zhEn("已取消，仍有回执待核对", "Cancelled with a withdrawal awaiting verification")
                : zhEn("已取消取物", "Fetch cancelled"));
        if (visit != null && mc != null && mc.theWorld == world && mc.thePlayer == player) {
            if (pending) HeadlessContainerHelper.requestPlayerHandoff(mc);
            visit.cancel(mc);
        }
    }
}
