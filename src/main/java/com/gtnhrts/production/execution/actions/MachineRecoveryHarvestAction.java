package com.gtnhrts.production.execution.actions;

import com.gtnhrts.navigation.control.InputOverrideHandler;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.DrainResupply;
import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.production.execution.FluidDelivery;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.JobRecoveryManager.FluidBalance;
import com.gtnhrts.production.execution.JobRecoveryManager.RecoverySnapshot;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.MachineCleanupHelper;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.ProductionJob.FluidContainerReservationPolicy;
import com.gtnhrts.production.execution.SurplusDeposit;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.EnderIoMachine;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorkshopObservations;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 多用途机器产物回收与残留清理执行步骤，服务于以下两大场景：
 * <ul>
 *   <li><b>中断任务恢复</b>：依次访问此前在途运行的单方块/多方块机器，收回所有已加工成品、催化剂
 *       以及剩余原料/流体，确保后续重新规划时准确计入世界中的真实加工进度；</li>
 *   <li><b>按需机器清理</b>：一键排空单方块机器、多方块（输入/输出总线与流体仓）或工作站中
 *       除编程电路以外的全部残留物品与流体。</li>
 * </ul>
 */
public final class MachineRecoveryHarvestAction implements IExecutionStep {
    private enum Phase {
        NEXT_TARGET,
        WALK_AND_OPEN,
        CLEAN_OPEN_GUI,
        OFFLOAD,
        RESTOCK,
        CLOSING,
        DONE
    }

    private final List<BlockPos3> targets = new ArrayList<>();
    private final Map<BlockPos3, WorldStation> owners = new HashMap<>();
    private final Map<BlockPos3, List<WorldStation>> participants = new HashMap<>();
    private MultiblockWindow boundPort;
    private boolean sharedWithOtherOrder;
    private MachineTransfer.Fluid recoveryDrain;
    private final List<FluidBalance> balances = new ArrayList<>();
    private Map<ItemKey, Integer> otherOrders = Map.of();
    private int otherOxygenMb;
    private final Map<BlockPos3, FluidBalance> lineReturns = new HashMap<>();
    private FluidBalance returningFluid;
    private boolean balanceChanged;

    private ProductionLineAction pickup;

    public static MachineRecoveryHarvestAction collectLine(com.gtnhrts.production.execution.ActiveMachineRun run) {
        var recovery = new MachineRecoveryHarvestAction(List.of(), true);
        recovery.pickup = new ProductionLineAction(run, run.boundLine, ProductionLineAction.Mode.RECOVER_OUTPUT);
        return recovery;
    }

    public static MachineRecoveryHarvestAction collectLine(com.gtnhrts.production.execution.ActiveMachineRun run, ItemKey item) {
        var recovery = collectLine(run);
        recovery.pickup.selectRecoveryItem(item);
        return recovery;
    }

    public boolean collectingLine() { return pickup != null; }

    private com.gtnhrts.interaction.click.CursorReturn returningCursor;
    private int cursorRetries;

    public boolean recoverLineCursor(Minecraft mc) {
        if (pickup == null || returningCursor != null || cursorRetries >= 3
                || HeadlessContainerHelper.shouldYieldContainerActions(mc)) return false;
        returningCursor = pickup.recoverCursor(mc);
        if (returningCursor == null) return false;
        cursorRetries++;
        return true;
    }

    /** Only a unique, currently visited controller. Never a delivery chest or a previous port. */
    public WorldStation visitingMachine() {
        if (phase != Phase.WALK_AND_OPEN && phase != Phase.CLEAN_OPEN_GUI || currentPos == null
                || participants.getOrDefault(currentPos, List.of()).size() > 1) return null;
        return owners.get(currentPos);
    }

    public MachineRecoveryHarvestAction withBalances(List<FluidBalance> values) {
        balances.addAll(values);
        for (var value : values) {
            if (value.lineId().isEmpty() || !value.pending()) continue;
            // 仅为本单直投的输入槽开窗，不能顺带清理外置箱、物品槽或机器输出。
            lineReturns.putIfAbsent(value.port(), value);
            addUniquePos(value.port(), lineOwner(value));
        }
        return this;
    }

    private static WorldStation lineOwner(FluidBalance value) {
        var line = ProductionLineStore.get().findSingleMachineProxy(value.controller());
        if (line == null || !value.lineId().equals(line.id) || line.routesInput(ItemKey.fluid(value.fluid()))) return null;
        var station = StationRegistry.get().getStationAt(value.controller());
        if (station == null || station.metaTileId != value.meta()) return null;
        if (station.type == StationType.GT_MULTIBLOCK ? !station.inputHatches.contains(value.port())
                : station.type != StationType.GT_SINGLEBLOCK || !station.pos.equals(value.port())) return null;
        return station.withSetup(line.setup);
    }

    public List<FluidBalance> takeBalanceUpdate() {
        if (!balanceChanged) return null;
        balanceChanged = false;
        return List.copyOf(balances);
    }

    private FluidBalance inputBalance(String name) {
        for (var balance : balances) {
            if (balance.blast() != null && balance.poured() == 0) continue;
            if (balance.matches(currentPos, owners.get(currentPos), name)) return balance;
        }
        return null;
    }

    private FluidBalance finishedOxygenReturn() {
        if (!harvestOutputsOnlyIfWorking || sharedWithOtherOrder || boundPort == null
                || boundPort.port() != MultiblockTransfers.Port.INPUT_HATCH || !owners.get(currentPos).isBlastFurnace())
            return null;
        var balance = inputBalance("oxygen");
        return balance != null && balance.oxygenPerBatch() > 0 && boundPort.ownedInput() ? balance : null;
    }

    private FluidBalance reconcileOxygen(FluidBalance balance, int live) {
        var updated = balance.afterConsumption(live);
        if (updated != balance) {
            balances.set(balances.indexOf(balance), updated);
            balanceChanged = true;
        }
        return updated;
    }

    private boolean resident(ItemStack stack) {
        var owner = owners.get(currentPos);
        return owner != null && owner.setup.supplies().stream().anyMatch(
                item -> !item.isFluid() && ItemKeyAdapter.stackMatches(stack, item));
    }
    private final boolean harvestOutputsOnlyIfWorking;
    private final ItemKey orderTarget;
    private RecoverySnapshot order;
    private ItemKey material;
    private int needed;
    private WorldStation sourceMachine;
    private Map<ItemKey, Integer> materialReservations = Map.of();
    private long awaitTicks;
    private boolean remainingOutput;

    /** 一次只找一种，取到足够的整叠或整容器后交给上层按实物重算，不向本单交货。 */
    public static MachineRecoveryHarvestAction findMaterials(BlockPos3 pos, ItemKey item, int amount,
                                                              Map<ItemKey, Integer> reserved) {
        if (item == null || amount <= 0) throw new IllegalArgumentException("No material requested");
        var action = new MachineRecoveryHarvestAction(List.of(), true);
        action.material = item;
        action.needed = amount;
        action.sourceMachine = StationRegistry.get().getRecoveryStation(pos);
        action.expandTargets(List.of(pos));
        action.materialReservations = reserved;
        action.reserveForOtherOrders(reserved);
        return action;
    }

    public boolean findingMaterials() { return material != null; }

    public MachineRecoveryHarvestAction awaitBatch(long ticks) {
        awaitTicks = Math.min(ticks, Math.max(100, com.gtnhrts.RtsConfig.machineWaitTimeoutTicks));
        return this;
    }

    public static long batchTicks(WorldStation station, ItemKey item) {
        var live = WorkshopObservations.get().sample(station);
        if (live == null || live.current().expected().stream().noneMatch(entry -> item.equals(entry.key()))
                || live.current().outputs().stream().anyMatch(entry -> item.equals(entry.key()))) return 0;
        return Math.max(0, live.remainingTicks(System.currentTimeMillis()));
    }

    public boolean unsettledMove() {
        return returningCursor != null || pickup != null && pickup.hasPendingTransfer()
                || pickupSource != null || recoveryDrain != null || pendingDrainTank != null
                || restock != null && restock.hasPendingTransfer() || deposit != null && deposit.hasPendingTransfer();
    }

    private int units(ItemStack stack) {
        if (!material.isFluid()) return ItemKeyAdapter.stackMatches(stack, material) ? 1 : 0;
        if (!ItemKeyAdapter.canSupplyMachineFluid(stack)) return 0;
        var fluid = ItemKeyAdapter.getContainedFluid(stack);
        return fluid != null && material.equals(ItemKeyAdapter.fromFluid(fluid)) ? fluid.amount : 0;
    }

    private boolean wanted(ItemStack stack) {
        if (findingMaterials()) return needed > 0 && units(stack) > 0;
        if (order == null) return true;
        var item = ItemKeyAdapter.fromStack(stack);
        if (order.transfers().accepts(currentPos, item)) return sharedDue(item) > 0;
        var fluid = ItemKeyAdapter.getContainedFluid(stack);
        return fluid != null && order.transfers().accepts(currentPos, ItemKeyAdapter.fromFluid(fluid));
    }

    private int portPriority(BlockPos3 pos) {
        if (sourceMachine.outputBuses.contains(pos) || sourceMachine.outputHatches.contains(pos)) {
            var live = WorkshopObservations.get().contents(pos);
            if (live != null && live.entries().stream().anyMatch(e -> material.equals(e.key()))) return 0;
            return sourceMachine.outputHatches.contains(pos) == material.isFluid() ? 1 : 2;
        }
        return 3;
    }
    private final Set<BlockPos3> triedStorages = new HashSet<>();
    private StorageDepositAction deposit;
    private StorageFetchAction restock;
    private final DrainResupply drainSupply = new DrainResupply();
    private Map<ItemKey, Integer> drainReserved = Map.of();
    private int freeBeforeOffload;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private WalkAndOpenAction walkAction;
    private Phase phase = Phase.NEXT_TARGET;
    private boolean orderedTargets;
    private int targetIdx;
    private BlockPos3 currentPos;
    private WorldStation currentStation;
    private int drainAttempts, drainReselections;
    private int fluidDelay;
    private FluidSlotSyncHandler pendingDrainTank;
    private boolean drainWholeStack;
    private final RecoveryRounds rounds = new RecoveryRounds();
    private long recoveryTick;
    private boolean waitingHere;
    private String waitHint = "";
    private long nextCheck;
    private int itemsExtracted;
    private long fluidExtracted;
    private int receivedTarget, previousTarget;

    public int takePreviousTarget() {
        int count = previousTarget;
        previousTarget = 0;
        return count;
    }

    private int sharedDue(ItemKey item) {
        return sharedWithOtherOrder && order != null
                ? order.transfers().remaining(currentPos, item) : Integer.MAX_VALUE;
    }

    // 整组取回时可能带出邻炉的同种货。实物照收，只有这次投料对应的数量计入订单。
    private int recordPickup(ItemKey item, int moved, int slot, boolean prior, boolean target) {
        int own = prior ? 0 : order == null ? moved
                : order.transfers().receive(currentPos, item, moved, sharedWithOtherOrder);
        if (own > 0) ItemMovements.machine(ItemMovements.Action.RECEIVE, item, own, false, currentPos, slot, -1);
        if (moved > own) {
            ItemMovements.machine(ItemMovements.Action.PREVIOUS, item, moved - own, false, currentPos, slot, -1);
            if (target && !findingMaterials()) previousTarget += moved - own;
        }
        return own;
    }
    private boolean pickingTarget;
    private boolean pickingBlast;
    private ItemKey pickupFluid;
    private boolean pickingOutput;
    private final Map<ItemKey, Integer> recoveredOutputs = new HashMap<>();

    /** 只登记输出槽的实收，退回的原料和回抽的余液不属于本单新产物。 */
    public Map<ItemKey, Integer> takeRecoveredOutputs() {
        if (recoveredOutputs.isEmpty()) return Map.of();
        var result = Map.copyOf(recoveredOutputs);
        recoveredOutputs.clear();
        return result;
    }

    public int takeReceivedTarget() {
        int amount = receivedTarget;
        receivedTarget = 0;
        return amount;
    }
    private Container recoveryWindow;
    private int recoveryWindowId, openTicks, settledTicks;
    private boolean afterOutput, pickingPrivateInput;
    private Object recoveryConnection;
    private TileEntity recoveryTile;
    private int reopens;
    private final java.util.Set<BlockPos3> deferredWindows = new java.util.HashSet<>();
    private boolean reopening;
    private Slot pickupSource;
    private ItemStack pickupStack;
    private ClickReceipts.Confirmation pickupConfirmation;
    private int pickupBefore, pickupWait;
    private boolean retryPickup;

    static int received(int sourceBefore, int sourceNow, int inventoryBefore, int inventoryNow) {
        int gained = inventoryNow - inventoryBefore;
        return gained > 0 && gained == sourceBefore - sourceNow ? gained : 0;
    }

    static boolean canReinspect(int attempts, boolean pending, boolean cursorEmpty,
                                Object link, Object currentLink, Object tile, Object currentTile) {
        return attempts < 2 && !pending && cursorEmpty && link != null && link == currentLink
                && tile != null && tile == currentTile;
    }

    private boolean sameTarget(Minecraft mc) {
        return recoveryConnection != null && recoveryConnection == mc.getNetHandler()
                && recoveryTile != null && !recoveryTile.isInvalid()
                && recoveryTile == mc.theWorld.getTileEntity(currentPos.x, currentPos.y, currentPos.z);
    }

    /** 已确认的整组 Shift 可以带回发包期间新增的同种产物。 */
    static int reconcileAcceptedPickupAfterWindowLoss(int sourceBefore, int limit,
                                                      int inventoryBefore,
                                                      int inventoryNow,
                                                      boolean allAccepted,
                                                      boolean cursorEmpty) {
        if (!allAccepted || !cursorEmpty || sourceBefore <= 0) return 0;
        int gained = inventoryNow - inventoryBefore;
        return gained >= sourceBefore && gained <= limit ? gained : 0;
    }

    private void creditPickup(int moved, boolean afterClose) {
        itemsExtracted += moved;
        if (moved > 0) {
            reopens = 0;
            retryPickup = false;
        }
        if (findingMaterials()) {
            needed = (int) Math.max(0, needed - (long) moved * units(pickupStack));
            if (needed == 0 && pickingOutput && !afterClose && pickupSource.getHasStack())
                remainingOutput = units(pickupSource.getStack()) > 0;
        }
        if (pickingOutput) {
            afterOutput = true;
            var item = ItemKeyAdapter.fromStack(pickupStack);
            boolean previous = findingMaterials() || sharedWithOtherOrder && !pickingBlast && !pickingTarget
                    && sharedDue(item) == Integer.MAX_VALUE;
            int own = recordPickup(item, moved, pickupSource.getSlotIndex(), previous, pickingTarget);
            // 已取走的副产物不能留到下一次凭相同数量再次认领。
            if (sharedWithOtherOrder) settleBlastOutput(null, moved);
            if (own > 0) creditOrderOutput(item, own);
        } else {
            ItemMovements.machine(ItemMovements.Action.RESTORE, ItemKeyAdapter.fromStack(pickupStack),
                    moved, false, currentPos, pickupSource.getSlotIndex(), -1);
        }
        com.gtnhrts.FailureLog.event((afterClose ? "RECOVERY_CONFIRMED_AFTER_CLOSE " : "RECOVERY_CONFIRMED ")
                + currentPos + " slot=" + pickupSource.slotNumber + " gained=" + moved);
        clearPickup();
    }

    private void creditOrderOutput(ItemKey item, int moved) {
        int units = pickupFluid == null ? 0 : order.receiveCells(currentPos, recoveryTile, pickupStack,
                MachineProcessAction.computeTargetUnitsContainedInInputStack(pickupStack, pickupFluid, moved));
        if (units > 0 && !pickupFluid.equals(orderTarget)) {
            // 本单新制的中间料只按升数入账，同一批不能再作为单元物品使用。
            recoveredOutputs.merge(pickupFluid, units, Math::addExact);
        } else {
            receivedTarget += pickingTarget ? moved : units;
            if (item != null) recoveredOutputs.merge(item, moved, Math::addExact);
        }
    }

    @Override public boolean reconcileRejected(Minecraft mc) {
        if (restock != null) return restock.reconcileRejected(mc);
        if (deposit != null) return deposit.reconcileRejected(mc);
        if (pickup != null) return pickup.reconcileRejected(mc);
        if (phase != Phase.CLEAN_OPEN_GUI || pickupSource == null || pickupConfirmation == null
                || HeadlessContainerHelper.shouldYieldContainerActions(mc)) return false;
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open == null || !windowMatches(mc, open)
                || !OutputPickup.correctedShift(mc, open, recoveryWindowId, pickupSource.slotNumber)) return false;
        int now = countExact(mc);
        if (now != pickupBefore) {
            var rest = pickupSource.getStack();
            if (rest != null && !sameItem(rest)) return false;
            int moved = received(pickupStack.stackSize, rest == null ? 0 : rest.stackSize, pickupBefore, now);
            if (moved <= 0 || moved > pickupLimit()) return false;
            clicker.clear();
            creditPickup(moved, false);
            return true;
        }
        clicker.clear();
        clearPickup();
        settledTicks = 0;
        // 不重放旧槽号。下一刻重新检查实际内容，连续两次未成交才重新开窗。
        if (retryPickup) {
            if (reopens >= 2) {
                failureReason = RtsI18n.zhEn("服务器反复拒绝取物，背包没有增加", "Repeated pickup refusals, no items received")
                        + " @" + currentPos;
                return true;
            }
            reopens++;
            reopening = true;
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            openCurrentMachine(mc);
        }
        retryPickup = !retryPickup;
        return true;
    }

    private void clearPickup() {
        pickupSource = null;
        pickupStack = null;
        pickupFluid = null;
        pickupConfirmation = null;
        pickupWait = 0;
        pickingBlast = pickingTarget = pickingOutput = pickingPrivateInput = false;
    }

    private int pickupLimit() {
        return pickingOutput && !sharedWithOtherOrder
                ? Math.min(pickupStack.getMaxStackSize(), pickupSource.getSlotStackLimit()) : pickupStack.stackSize;
    }

    /** 在服务端已确认点击但随后发生窗口关闭时，通过背包精确增量核验已取物品并静默重开当前机器继续回收。 */
    @Override public boolean tryAcceptBeforeWindowLoss(Minecraft mc) { return tryReconcileWindowLoss(mc, true); }

    public boolean tryReconcileWindowLoss(Minecraft mc, boolean allAccepted) {
        if (!allAccepted || mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return false;
        if (restock != null) return restock.tryAcceptBeforeWindowLoss(mc);
        if (deposit != null) return deposit.tryAcceptBeforeWindowLoss(mc);
        if (pickup != null) return pickup.tryAcceptBeforeWindowLoss(mc);
        if (recoveryDrain != null) return settleClosedDrain(mc);
        if (phase != Phase.CLEAN_OPEN_GUI || currentPos == null || mc.theWorld == null
                || !sameTarget(mc) || pickupSource == null || pickupStack == null || clicker.hasQueuedOps()) return false;
        int gained = reconcileAcceptedPickupAfterWindowLoss(pickupStack.stackSize, pickupLimit(),
                pickupBefore, countExact(mc), allAccepted, mc.thePlayer.inventory.getItemStack() == null);
        if (gained <= 0) return false;
        creditPickup(gained, true);
        clicker.clear();
        // 背包已经增加，继续核对原机剩余的货。没有实收的连续关窗仍由 canReinspect 限制。
        if (findingMaterials() && needed == 0) {
            phase = Phase.NEXT_TARGET;
        } else {
            reopening = true;
            openCurrentMachine(mc);
        }
        return true;
    }

    private boolean settleClosedDrain(Minecraft mc) {
        if (mc.thePlayer.inventory.getItemStack() != null || !sameTarget(mc)
                || recoveryConnection != mc.getNetHandler() || HeadlessContainerHelper.getOpenServerContainer(mc) != null
                || boundPort != null && !boundPort.sameParts(mc)) return false;
        if (ClickReceipts.live().unsettled() && !ClickReceipts.live().owns(recoveryWindow)) return false;
        if (recoveryDrain.sent == 0) retryDrain();
        else {
            int amount = recoveryDrain.afterClose(mc);
            if (amount <= 0) return false;
            finishDrain(amount);
        }
        clicker.clear();
        return true;
    }

    private int countExact(Minecraft mc) {
        int count = 0;
        for (ItemStack item : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (sameItem(item)) count += item.stackSize;
        }
        return count;
    }

    private boolean sameItem(ItemStack stack) {
        return stack != null && pickupStack.isItemEqual(stack) && ItemStack.areItemStackTagsEqual(pickupStack, stack);
    }
    private final java.util.Set<BlockPos3> skippedMachines = new java.util.LinkedHashSet<>();
    private final Set<BlockPos3> deferredReturns = new java.util.HashSet<>();

    public java.util.Set<BlockPos3> skippedMachines() {
        return java.util.Set.copyOf(skippedMachines);
    }

    private void skipUnavailable(BlockPos3 port) {
        // 扫描刷新时登记可能暂时消失，先收别处，最后仍按原有权限和机型核对一次。
        if (harvestOutputsOnlyIfWorking && !findingMaterials()
                && balances.stream().anyMatch(b -> b.pending() && b.port().equals(port))
                && deferredReturns.add(port)) {
            targets.add(port);
            com.gtnhrts.FailureLog.event("回收点暂不可用，稍后重查余液 @" + port);
            return;
        }
        remainingOutput = true;
        var owner = owners.get(port);
        if (owner == null) skippedMachines.add(port);
        else for (var machine : participants.getOrDefault(port, List.of(owner))) skippedMachines.add(machine.pos);
        com.gtnhrts.FailureLog.event("跳过已保护、已变更或未登记的回收点 @" + port);
    }

    private String failureReason = "";

    public MachineRecoveryHarvestAction(List<BlockPos3> machinePositions, boolean harvestOutputsOnlyIfWorking) {
        this(machinePositions, harvestOutputsOnlyIfWorking, null);
    }

    public MachineRecoveryHarvestAction(List<BlockPos3> machinePositions, ItemKey orderTarget) {
        this(machinePositions, true, orderTarget);
    }

    public MachineRecoveryHarvestAction(RecoverySnapshot order) {
        this(List.of(), order.target);
        this.order = order;
        withBalances(order.fluidBalances);
        expandTargets(order.inFlightMachines);
    }

    public void reserveForOtherOrders(Map<ItemKey, Integer> items) {
        if (items.isEmpty()) return;
        otherOxygenMb = items.getOrDefault(ItemKey.fluid("oxygen"), 0);
        otherOrders = FluidContainerReservationPolicy.computeLocalChestSolidReservations(
                StationRegistry.get().getStorageContentsSnapshot(), null, items);
    }

    private MachineRecoveryHarvestAction(List<BlockPos3> machinePositions, boolean recovery, ItemKey orderTarget) {
        this.harvestOutputsOnlyIfWorking = recovery;
        this.orderTarget = orderTarget;
        expandTargets(machinePositions);
    }

    /** 从起点 {@code origin} 出发的贪心最近邻访问路径排序（纯函数、确定性结果）。 */
    public static List<BlockPos3> orderTargetsNearestNeighbor(List<BlockPos3> raw, BlockPos3 origin) {
        if (raw == null || raw.size() <= 1) {
            return raw == null ? new ArrayList<>() : new ArrayList<>(raw);
        }
        List<BlockPos3> remaining = new ArrayList<>();
        for (BlockPos3 p : raw) {
            if (p != null) remaining.add(p);
        }
        List<BlockPos3> ordered = new ArrayList<>(remaining.size());
        BlockPos3 cur = origin != null ? origin : (remaining.isEmpty() ? null : remaining.get(0));
        while (!remaining.isEmpty()) {
            int bestIdx = 0;
            double bestDist = Double.MAX_VALUE;
            for (int i = 0; i < remaining.size(); i++) {
                BlockPos3 cand = remaining.get(i);
                double d = cur != null ? cand.distSq(cur) : 0.0;
                if (d < bestDist) {
                    bestDist = d;
                    bestIdx = i;
                }
            }
            cur = remaining.remove(bestIdx);
            ordered.add(cur);
        }
        return ordered;
    }

    private void expandTargets(List<BlockPos3> rawPositions) {
        if (rawPositions == null) return;
        for (BlockPos3 p : rawPositions) {
            if (p == null) continue;
            WorldStation st = StationRegistry.get().getRecoveryStation(p);
            if (st != null && st.type == StationType.GT_MULTIBLOCK) {
                for (BlockPos3 ob : st.outputBuses) addUniquePos(ob, st);
                for (BlockPos3 oh : st.outputHatches) addUniquePos(oh, st);
                for (BlockPos3 ib : st.inputBuses) addUniquePos(ib, st);
                for (BlockPos3 ih : st.inputHatches) addUniquePos(ih, st);
            } else {
                addUniquePos(p, st);
            }
        }
    }

    private boolean relevantPort(BlockPos3 pos, WorldStation owner) {
        if (findingMaterials()) {
            var seen = WorkshopObservations.get().contents(pos);
            if (seen != null && seen.entries().stream().anyMatch(row -> material.matches(row.key()))) return true;
            // Outputs may still be travelling. An unrelated input bus is never an alternate exit.
            return material.isFluid() ? owner.outputHatches.contains(pos) : owner.outputBuses.contains(pos);
        }
        return order == null || order.transfers().includes(owner.pos, pos)
                || balances.stream().anyMatch(b -> b.pending() && b.port().equals(pos));
    }

    private void addUniquePos(BlockPos3 p, WorldStation owner) {
        if (p != null && owner != null && owner.type == StationType.GT_MULTIBLOCK) {
            if (!relevantPort(p, owner)) return;
            var members = participants.computeIfAbsent(p, ignored -> new ArrayList<>());
            if (members.stream().noneMatch(w -> w.pos.equals(owner.pos))) members.add(owner);
        }
        if (p != null && !owners.containsKey(p)) {
            targets.add(p);
            owners.put(p, owner);
        }
    }

    // getRecoveryStation 同时复查控制器的白名单和全部仓室的工作区、禁令。
    // 仓室只需仍属于这台机器，不要求另外加入机器白名单。
    private boolean canVisit(BlockPos3 target) {
        WorldStation old = owners.get(target);
        if (old == null) return false;
        if (lineReturns.containsKey(target)) {
            for (var entry : balances) if (entry.port().equals(target) && lineOwner(entry) == null) return false;
            return true;
        }
        return ownersStillValid(target, participants.getOrDefault(target, List.of(old)),
                StationRegistry.get()::getRecoveryStation);
    }

    static boolean ownersStillValid(BlockPos3 target, List<WorldStation> original,
                                    java.util.function.Function<BlockPos3, WorldStation> lookup) {
        if (original.isEmpty()) return false;
        var expected = role(original, target);
        for (var old : original) {
            var live = lookup.apply(old.pos);
            if (live == null || old.type != live.type || !old.pos.equals(live.pos) || old.metaTileId != live.metaTileId
                    || !java.util.Objects.equals(old.machineId, live.machineId)) return false;
            if (!target.equals(old.pos) && (expected == null || role(List.of(live), target) != expected)) return false;
        }
        return true;
    }

    private boolean windowMatches(Minecraft mc, Container open) {
        if (!MultiblockTransfers.sameWindow(recoveryConnection, mc.getNetHandler(), recoveryWindow, open,
                recoveryWindowId, open.windowId, HeadlessContainerHelper.isPlayerOwnedWindow(mc))) return false;
        if (!sameTarget(mc)) {
            // 原版熔炉亮灭会替换客户端方块实体，服务端的同一窗口仍在同步槽位。
            var live = mc.theWorld.getTileEntity(currentPos.x, currentPos.y, currentPos.z);
            if (boundPort != null || !(open instanceof net.minecraft.inventory.ContainerFurnace)
                    || !(recoveryTile instanceof net.minecraft.tileentity.TileEntityFurnace)
                    || !(live instanceof net.minecraft.tileentity.TileEntityFurnace) || live.isInvalid()) return false;
            recoveryTile = live;
            com.gtnhrts.FailureLog.event("熔炉方块更新，沿用原窗口 " + recoveryWindowId + " @" + currentPos);
        }
        return (boundPort == null || boundPort.valid(mc))
                && IdleOutputCleanup.matchesWindow(mc, open, currentPos);
    }

    static MultiblockTransfers.Port role(List<WorldStation> members, BlockPos3 pos) {
        MultiblockTransfers.Port role = null;
        for (var member : members) {
            boolean attached = false;
            for (var candidate : MultiblockTransfers.Port.values()) {
                if (!MultiblockTransfers.attached(member, pos, candidate)) continue;
                if (role != null && role != candidate) return null;
                role = candidate;
                attached = true;
            }
            if (!attached) return null;
        }
        return role;
    }

    static boolean otherOwner(BlockPos3 pos, List<WorldStation> members, List<WorldStation> discovered) {
        return unrecordedOwner(pos, members, discovered) != null;
    }

    private static BlockPos3 unrecordedOwner(BlockPos3 pos, List<WorldStation> members, List<WorldStation> discovered) {
        for (var station : discovered) {
            if (station.type != StationType.GT_MULTIBLOCK || members.stream().anyMatch(m -> m.pos.equals(station.pos)))
                continue;
            for (var port : MultiblockTransfers.Port.values())
                if (MultiblockTransfers.attached(station, pos, port)) return station.pos;
        }
        return null;
    }

    // 先从本组独用的出口确认产液，再核对共用总线。每一笔实收都随原投液记录保存。
    private void settleBlastOutput(String fluid, int moved) {
        for (int i = 0; i < balances.size(); i++) {
            var balance = balances.get(i);
            var extra = balance.blast();
            if (extra == null) continue;
            if (fluid == null ? !extra.bus().equals(currentPos) || !extra.item().equals(ItemKeyAdapter.fromStack(pickupStack))
                    : !extra.drain().equals(currentPos) || !extra.fluid().equalsIgnoreCase(fluid)) continue;
            balances.set(i, balance.withBlastOutput(fluid == null ? extra.collected(moved) : extra.received(moved)));
            balanceChanged = true;
        }
    }

    private boolean verifiedBlastOutput(Minecraft mc, ItemStack stack) {
        if (stack == null || boundPort.port() != MultiblockTransfers.Port.OUTPUT_BUS) return false;
        for (int i = 0; i < balances.size(); i++) {
            var balance = balances.get(i);
            var extra = balance.blast();
            if (extra == null || !extra.bus().equals(currentPos) || extra.count() != stack.stackSize
                    || !extra.item().equals(ItemKeyAdapter.fromStack(stack))) continue;
            var members = participants.get(currentPos);
            if (members.size() < 2 || members.stream().noneMatch(m -> balance.matches(balance.port(), m, balance.fluid()))
                    || members.stream().anyMatch(m -> !m.isBlastFurnace() || !m.inputHatches.contains(balance.port())
                    || !m.outputHatches.contains(extra.drain()))) continue;
            var discovered = StationRegistry.get().getAllDiscoveredSortedByDistance(currentPos);
            if (otherOwner(extra.drain(), members, discovered) || otherOwner(balance.port(), members, discovered))
                return false;
            for (var station : discovered) {
                if (station.type != StationType.GT_MULTIBLOCK) continue;
                if (station.inputBuses.contains(currentPos) || station.inputHatches.contains(currentPos)
                        || station.outputHatches.contains(currentPos)) return false;
                if (!station.outputBuses.contains(currentPos)) continue;
                var p = station.pos;
                if (!station.isBlastFurnace() || StationRegistry.get().getRecoveryStation(p) == null
                        || !mc.theWorld.blockExists(p.x, p.y, p.z)) return false;
                var active = GtMachineInspector.observedActivity(mc.theWorld.getTileEntity(p.x, p.y, p.z), station.metaTileId);
                if (Boolean.TRUE.equals(active) && members.stream().noneMatch(m -> m.pos.equals(p))) {
                    // 见过组外控制器开工，即使随后停机，也不能再靠数量相同来认领。
                    balances.set(i, balance.withBlastOutput(null));
                    balanceChanged = true;
                }
                if (!Boolean.FALSE.equals(active)) return false;
            }
            // 分次收液时也要先核对外组开工，不能把已失效的凭据带到下次回收。
            if (extra.remainingMb() == 0) return true;
        }
        return false;
    }

    public int getItemsExtracted() {
        return itemsExtracted;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (returningCursor != null) {
            if (!HeadlessContainerHelper.shouldYieldContainerActions(mc) && returningCursor.tick(mc)) returningCursor = null;
            return Status.RUNNING;
        }
        if (pickup != null) return pickup.tick(mc);
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        recoveryTick++;
        boolean waitingForWork = waitingHere;
        waitingHere = false;
        if (phase != Phase.NEXT_TARGET && phase != Phase.DONE && currentPos != null && !canVisit(currentPos)) {
            if (unsettledMove() || !clicker.isIdle() || mc.thePlayer.inventory.getItemStack() != null)
                return blocked("机器权限已变化，仍有未确认的回收", "Access changed during pickup", currentPos);
            skipUnavailable(currentPos);
            if (restock != null) restock.cancel(mc);
            if (drainSupply.pending()) drainSupply.returning();
            if (deposit != null) deposit.cancel(mc);
            if (walkAction != null) walkAction.cancel(mc);
            restock = null;
            deposit = null;
            if (recoveryWindow != null && HeadlessContainerHelper.getOpenServerContainer(mc) == recoveryWindow
                    && !HeadlessContainerHelper.isPlayerOwnedWindow(mc))
                HeadlessContainerHelper.closeServerContainerSafely(mc);
            phase = Phase.NEXT_TARGET;
            return Status.RUNNING;
        }

        switch (phase) {
            case NEXT_TARGET: {
                if (!orderedTargets) {
                    orderedTargets = true;
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    List<BlockPos3> sorted = orderTargetsNearestNeighbor(targets, feet);
                    if (findingMaterials() && sourceMachine != null) {
                        sorted.removeIf(p -> !material.isFluid() && (sourceMachine.inputHatches.contains(p)
                                || sourceMachine.outputHatches.contains(p)));
                        sorted.sort(java.util.Comparator.comparingInt(this::portPriority));
                    } else if (harvestOutputsOnlyIfWorking && owners.values().stream().anyMatch(s -> s != null && s.isBlastFurnace())) {
                        var all = StationRegistry.get().getAllDiscoveredSortedByDistance(feet);
                        sorted.sort(java.util.Comparator.comparing(p -> participants.containsKey(p)
                                && owners.get(p).isBlastFurnace() && otherOwner(p, participants.get(p), all)));
                    }
                    targets.clear();
                    targets.addAll(sorted);
                }
                if (awaitTicks > 0 && sourceMachine != null) {
                    WorkshopObservations.get().watch(sourceMachine);
                    // 后续炉次不得重置本次等待上限。
                    awaitTicks = Math.min(awaitTicks, batchTicks(sourceMachine, material));
                    if (awaitTicks-- > 0) return Status.RUNNING;
                }
                while (targetIdx < targets.size() && (!findingMaterials() || needed > 0)) {
                    BlockPos3 cand = targets.get(targetIdx++);
                    if (!canVisit(cand)) {
                        skipUnavailable(cand);
                        continue;
                    }
                    TileEntity te = mc.theWorld.getTileEntity(cand.x, cand.y, cand.z);
                    // 远处区块可能尚未加载。续单先走到已登记的机器，开窗后再核实方块与仓室。
                    if (te != null || harvestOutputsOnlyIfWorking) {
                        return visitTarget(mc, cand);
                    }
                }
                if (!rounds.empty()) {
                    var next = rounds.next(recoveryTick, pos -> stillWorking(mc, pos) && !blockedOutput(pos));
                    if (next != null) {
                        if (canVisit(next)) return visitTarget(mc, next);
                        skipUnavailable(next);
                        return Status.RUNNING;
                    }
                    if (rounds.waiting()) return Status.RUNNING;
                    failureReason = rounds.reason();
                    return Status.FAILED;
                }
                if (findingMaterials() && sourceMachine != null && !remainingOutput
                        && targets.subList(targetIdx, targets.size()).stream().noneMatch(p ->
                            sourceMachine.outputBuses.contains(p) || sourceMachine.outputHatches.contains(p))
                        && batchTicks(sourceMachine, material) == 0)
                    StationRegistry.get().inspectedOutput(sourceMachine.pos, material);
                if (harvestOutputsOnlyIfWorking) for (var balance : balances) {
                    if (!balance.pending()) continue;
                    if (skippedMachines.contains(balance.controller()))
                        return blocked("回收点已无法访问，请检查机器登记和权限 · " + balance.fluid(),
                                "Check machine registration and access · " + balance.fluid(), balance.port());
                    return blocked("未能核对输入槽余液 · " + balance.fluid(),
                            "Could not verify remaining input fluid · " + balance.fluid(), balance.port());
                }
                phase = Phase.DONE;
                return Status.DONE;
            }

            case WALK_AND_OPEN: {
                if (reopening && !sameTarget(mc))
                    return blocked("重新核对时原机器或连接已变化", "Recovery target changed", currentPos);
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    // 清理可以跳过，恢复时必须保留未能核实的在途任务。
                    if (harvestOutputsOnlyIfWorking) {
                        failureReason = walkAction.recoveryProblem();
                        return Status.FAILED;
                    }
                    GtnhRtsMod.LOG.warn("[MachineCleanup] Skipping unreachable {}: {}", currentPos, walkAction.getFailureReason());
                    phase = Phase.NEXT_TARGET;
                    return Status.RUNNING;
                }
                if (st == Status.DONE) {
                    reopening = false;
                    recoveryWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
                    recoveryConnection = mc.getNetHandler();
                    recoveryWindowId = recoveryWindow == null ? -1 : recoveryWindow.windowId;
                    recoveryTile = mc.theWorld.getTileEntity(currentPos.x, currentPos.y, currentPos.z);
                    currentStation = StationRegistry.get().getStationAt(currentPos);
                    openTicks = settledTicks = 0;
                    afterOutput = false;
                    boundPort = null;
                    sharedWithOtherOrder = false;
                    List<WorldStation> members = participants.get(currentPos);
                    if (members != null) {
                        var port = role(members, currentPos);
                        if (port == null)
                            return blocked("共用仓室的输入输出方向冲突，请核对", "Conflicting recovery port roles", currentPos);
                        sharedWithOtherOrder = harvestOutputsOnlyIfWorking && otherOwner(currentPos, members,
                                StationRegistry.get().getAllDiscoveredSortedByDistance(currentPos));
                        boundPort = MultiblockWindow.capture(mc, currentPos, port, members);
                        // 开窗后立即关闭也走下方同一条重开路径。
                        if (boundPort == null && recoveryWindow != null)
                            return blocked("回收仓室或控制器已改变", "Recovery port changed", currentPos);
                    }
                    phase = Phase.CLEAN_OPEN_GUI;
                }
                return Status.RUNNING;
            }

            case CLEAN_OPEN_GUI: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    // 关屏动画可能让回收晚于 poll/reset 执行。拒绝后的重同步不等于服务端接受。
                    if (recoveryDrain != null && !ClickReceipts.live().unsettled()) {
                        if (settleClosedDrain(mc) || ++recoveryDrain.wait < MultiblockTransfers.WAIT_TICKS)
                            return Status.RUNNING;
                    }
                    // 冷却中的 Shift 尚未发出，换窗后重新选槽。已发出的点击只核对实收，不重放。
                    if (pickupSource != null && pickupConfirmation == null && clicker.hasQueuedOps()) {
                        clicker.clear();
                        clearPickup();
                    }
                    if (pickupConfirmation != null && pickupConfirmation.accepted()) {
                        if (tryReconcileWindowLoss(mc, true)) return Status.RUNNING;
                        if (sameTarget(mc) && mc.thePlayer.inventory.getItemStack() == null
                                && countExact(mc) == pickupBefore && ++pickupWait < 40)
                            return Status.RUNNING;
                    }
                    // A background GUI may disappear when the commander closes. Keep already credited
                    // pickups and inspect only the original block. Never replay an in-flight click or drain.
                    boolean pending = unsettledMove() || clicker.hasQueuedOps() || ClickReceipts.live().unsettled()
                            || !failureReason.isEmpty() || HeadlessContainerHelper.isPlayerOwnedWindow(mc);
                // 原版炉已同步到空输入、空输出且连续稳定，收尾时关窗无需再去开一次。
                if (!pending && recoveryWindow instanceof net.minecraft.inventory.ContainerFurnace
                        && settledTicks >= 2 && sameTarget(mc) && mc.thePlayer.inventory.getItemStack() == null
                        && !recoveryWindow.getSlot(0).getHasStack() && !recoveryWindow.getSlot(2).getHasStack()) {
                    phase = Phase.NEXT_TARGET;
                    return Status.RUNNING;
                }
                    com.gtnhrts.FailureLog.event("回收窗口中断 @" + currentPos + " window=" + recoveryWindowId
                            + " ticks=" + openTicks + " waiting=" + waitingForWork + " collected=" + itemsExtracted
                            + " sameTarget=" + sameTarget(mc) + " source=" + HeadlessContainerHelper.closeSource(recoveryWindow));
                    // 已扫完可收槽、只是在等加工。界面关闭后由遥测唤醒，别为同一炉反复开窗。
                    if (waitingForWork && !pending && harvestOutputsOnlyIfWorking && !findingMaterials()
                            && mc.thePlayer.inventory.getItemStack() == null && sameTarget(mc)
                            && (boundPort == null || boundPort.sameParts(mc)) && stillWorking(mc, currentPos)) {
                        rounds.checkedOutput(currentPos, System.currentTimeMillis());
                        rounds.busy(currentPos, recoveryTick);
                        phase = Phase.NEXT_TARGET;
                        return Status.RUNNING;
                    }
                    boolean blastInput = boundPort != null && !sharedWithOtherOrder && owners.get(currentPos).isBlastFurnace()
                            && (boundPort.port() == MultiblockTransfers.Port.INPUT_BUS
                            || boundPort.port() == MultiblockTransfers.Port.INPUT_HATCH);
                    if (recoveryTile != null && !recoveryTile.isInvalid()
                            && canReinspect(reopens, pending, mc.thePlayer.inventory.getItemStack() == null,
                            recoveryConnection, mc.getNetHandler(), recoveryTile,
                            mc.theWorld.getTileEntity(currentPos.x, currentPos.y, currentPos.z))
                            && (!blastInput || boundPort.sameParts(mc))) {
                        // 普通输入要等停机。已完工且有独立计量的氧气可重开原口核对。
                        if (blastInput && boundPort.ownerActive(mc) && finishedOxygenReturn() == null) {
                            if (!findingMaterials()) return waitForMachine(mc);
                            phase = Phase.NEXT_TARGET;
                            return Status.RUNNING;
                        }
                        reopens++;
                        reopening = true;
                        clicker.clear();
                        com.gtnhrts.FailureLog.event("RECOVERY_REOPEN " + currentPos + " attempt=" + reopens
                                + " extracted=" + itemsExtracted);
                        openCurrentMachine(mc);
                        return Status.RUNNING;
                    }
                    // 已收的货保留。只读断窗时先处理其余目标，最后再回来检查这台机器一次。
                    if (!pending && reopens >= 2 && boundPort == null && !findingMaterials()
                            && targetIdx < targets.size() && sameTarget(mc) && mc.thePlayer.inventory.getItemStack() == null
                            && deferredWindows.add(currentPos)) {
                        targets.add(currentPos);
                        com.gtnhrts.FailureLog.event("回收窗口中断，稍后复查 " + currentPos + " 已收=" + itemsExtracted);
                        phase = Phase.NEXT_TARGET;
                        return Status.RUNNING;
                    }
                    if (harvestOutputsOnlyIfWorking || pickupSource != null) {
                        if (!failureReason.isEmpty()) return Status.FAILED;
                        if (unsettledMove()) return blocked("回收界面关闭，最后一次转移尚未核实",
                                "Window closed before the last transfer was verified", currentPos);
                        return blocked("回收界面关闭，未能继续检查原机", "Recovery window closed before inspection finished", currentPos);
                    }
                    phase = Phase.NEXT_TARGET;
                    return Status.RUNNING;
                }
                if (!windowMatches(mc, open)) return blocked("回收窗口已更换", "Recovery window changed", currentPos);
                if (++openTicks < 5 || HeadlessContainerHelper.isAsyncSlotSyncPending(open, openTicks))
                    return Status.RUNNING;
                if (advancePendingDrain(mc, open)) {
                    return Status.RUNNING;
                }
                if (pickupSource != null && clicker.hasQueuedOps()) {
                    if (sharedWithOtherOrder && (!ItemStack.areItemStacksEqual(pickupStack, pickupSource.getStack())
                            || pickingBlast && !verifiedBlastOutput(mc, pickupStack))) {
                        clicker.clear();
                        clearPickup();
                        return Status.RUNNING;
                    }
                    tickPickup(mc);
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }

                if (!failureReason.isEmpty()) return Status.FAILED;
                if (pickupSource != null) {
                    ItemStack remaining = pickupSource.getStack();
                    int moved = -1;
                    if (pickingPrivateInput) {
                        moved = OutputPickup.inputGain(pickupStack, countExact(mc) - pickupBefore, pickupSource);
                    } else if (remaining == null || sameItem(remaining)) {
                        int now = countExact(mc);
                        moved = received(pickupStack.stackSize, remaining == null ? 0 : remaining.stackSize, pickupBefore, now);
                        if (pickingOutput && !sharedWithOtherOrder && now > pickupBefore && now - pickupBefore <= pickupLimit())
                            moved = now - pickupBefore;
                    }
                    if (moved < 0 || moved == 0 && !pickingPrivateInput) {
                        if (++pickupWait < 40) return Status.RUNNING;
                        return blocked("收货槽与背包增量不符，请核对", "Unconfirmed recovery transfer", currentPos);
                    }
                    creditPickup(moved, false);
                }
                if (findingMaterials() && needed == 0) {
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }
                if (findingMaterials()) WorkshopObservations.get().watch(sourceMachine);
                TileEntity te = mc.theWorld.getTileEntity(currentPos.x, currentPos.y, currentPos.z);
                boolean working = boundPort == null ? isStationWorking(mc, currentPos, currentStation, te)
                        : boundPort.ownerActive(mc);
                if (harvestOutputsOnlyIfWorking && boundPort == null && currentStation != null) {
                    WorkshopObservations.get().watch(currentStation);
                    working = com.gtnhrts.production.execution.ActiveMachineRun.processing(currentStation, working);
                }
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, currentStation, te);

                // 燃料还有余火不代表还有一炉在烧。空输入时仍照常收尾，并等待最后的槽位同步。
                if (open instanceof net.minecraft.inventory.ContainerFurnace && !slots.machineInputSlots.isEmpty())
                    working = FurnaceWindow.read(slots, te, working).cooking();

                // 共用的输出总线和输出仓仍要收空。共用输入留在原位，不能把另一台机器的供料一同抽走。
                if (sharedWithOtherOrder && (boundPort.port() == MultiblockTransfers.Port.INPUT_BUS
                        || boundPort.port() == MultiblockTransfers.Port.INPUT_HATCH)) {
                    if (!findingMaterials() && working) return waitForMachine(mc);
                    if (!findingMaterials() && openTicks < 12) return Status.RUNNING;
                    phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                if (harvestOutputsOnlyIfWorking && !knownLayout(open, slots)) {
                    if (openTicks < 40) return Status.RUNNING;
                    if (reinspect(mc)) return Status.RUNNING;
                    return blocked("重新打开后仍未能核对机器槽位", "Cannot verify machine slots after reopening", currentPos);
                }

                var oxygen = finishedOxygenReturn();
                boolean returnOnly = lineReturns.containsKey(currentPos) || oxygen != null;
                if (!returnOnly) {
                    for (Slot outSlot : slots.machineOutputSlots) {
                        if (takeOrMakeRoom(mc, open, slots, outSlot)) return Status.RUNNING;
                    }
                    if (takeOrMakeRoom(mc, open, slots, slots.fluidContainerOutSlot)) return Status.RUNNING;
                }

                // 3. 当机器处于空闲状态或全量清理模式时，取出所有非编程电路的残留输入物品（含工作台合成格残留）
                if (!returnOnly && (!harvestOutputsOnlyIfWorking || !working)) {
                    Slot residualIn = slots.machineInputSlots.stream().filter(slot ->
                            slot != slots.circuitSlot && slot.getHasStack() && wanted(slot.getStack()) && !resident(slot.getStack())
                                    && MachineCleanupHelper.findAnyNonCircuitItemSlot(List.of(slot), slots.circuitSlot) != null)
                            .findFirst().orElse(null);
                    // 清掉堵机产物后机器可能立即吃料，先让工作状态同步。每刻仍先查输出和 working。
                    if (harvestOutputsOnlyIfWorking && afterOutput && residualIn != null && settledTicks < 6) {
                        settledTicks++;
                        return Status.RUNNING;
                    }
                    if (takeOrMakeRoom(mc, open, slots, residualIn)) return Status.RUNNING;
                    Slot residualGrid = MachineCleanupHelper.findAnyNonCircuitItemSlot(slots.craftGridSlots, slots.circuitSlot);
                    if (takeOrMakeRoom(mc, open, slots, residualGrid)) return Status.RUNNING;
                }

                // 自动恢复只处理可验证的投入。产线机器只回收已登记的输入余液。
                if (harvestOutputsOnlyIfWorking || drainAttempts < 4) {
                    for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
                        FluidStack cur = fh.getValue();
                        if (cur == null || cur.getFluid() == null || cur.amount <= 0) continue;
                        boolean output = boundPort != null
                                ? boundPort.port() == MultiblockTransfers.Port.OUTPUT_HATCH
                                : !fh.canFillSlot();
                        if (findingMaterials() && (fh.isPhantom() || !material.equals(ItemKeyAdapter.fromFluid(cur))
                                || sharedWithOtherOrder || !output && working || !fh.canDrainSlot())) continue;
                        if (output && !wantedFluid(cur)) continue;
                        var balance = output ? null : inputBalance(cur.getFluid().getName());
                        if (returnOnly && (balance == null || !balance.pending())) continue;
                        if (!output && harvestOutputsOnlyIfWorking && !findingMaterials()) {
                            if (working && oxygen == null || balance == null || balance.initial() > 0) continue;
                            if (balance == oxygen && fh.getFluidTank() != null && !fh.isPhantom()
                                    && fh.getFluidTank().getFluidAmount() == cur.amount) {
                                balance = reconcileOxygen(balance, cur.amount);
                                oxygen = balance;
                            }
                            if (!balance.canReclaim(cur.amount)) {
                                if (openTicks < 40) return Status.RUNNING;
                                if (reinspect(mc)) return Status.RUNNING;
                                return blocked("输入槽余液与上次记录不符，请核对", "Unexpected input fluid", currentPos);
                            }
                        }
                        if (!output && owners.get(currentPos) != null && owners.get(currentPos).setup.supplies().stream()
                                .anyMatch(item -> item.isFluid() && item.getFluidName().equalsIgnoreCase(cur.getFluid().getName()))) continue;
                        if (drainReselections > 3) return blocked("液槽或容器暂不可用", "Tank or container unavailable", currentPos);
                        if (mustWaitForFluid(harvestOutputsOnlyIfWorking, output || findingMaterials(), fh.canDrainSlot(), drainAttempts))
                            return blocked("输出液未收完，请核对液位与容器", "Uncollected fluid output", currentPos);
                        if (fh.canDrainSlot() && (findingMaterials() || output || balance != null || drainAttempts < 4)) {
                            boolean split = oxygen != null && balance == oxygen && balance.due() == cur.amount
                                    && !fh.isPhantom() && balance.shared() == null && balance.lineId().isEmpty();
                            var tanks = split ? balance.tanks() : null;
                            Map<ItemKey, Integer> reserved = tanks == null ? otherOrders : tanks.reserved();
                            if (tanks != null && !otherOrders.isEmpty()) {
                                // 停单后其他订单可能已取料。同一份预留不能和快照重复扣减。
                                var live = new java.util.LinkedHashMap<>(reserved);
                                otherOrders.forEach((key, n) -> live.merge(key, n, Math::max));
                                reserved = live;
                            }
                            int demand = findingMaterials() ? needed : output
                                    ? Math.min(cur.amount, sharedDue(ItemKeyAdapter.fromFluid(cur))) : cur.amount;
                            var fit = findingMaterials()
                                    ? FluidGuiHelper.materialContainer(mc, slots, cur, reserved, fh, DrainResupply.materialLimit(demand))
                                    : FluidGuiHelper.preferSafeContainer(mc, slots, cur, reserved,
                                            harvestOutputsOnlyIfWorking ? fh : null, balance != null, Integer.MAX_VALUE);
                        if (balance != null && !working && !findingMaterials()
                                    && harvestOutputsOnlyIfWorking && boundPort == null && !returnOnly
                                    && currentStation != null && currentStation.type == StationType.GT_SINGLEBLOCK
                                    && slots.machineInputSlots.stream().noneMatch(s -> s != slots.circuitSlot && s.getHasStack())) {
                            fit = FluidGuiHelper.returnContainer(mc, slots, fh, reserved, true, null);
                            }
                        if (tanks != null) {
                                int keep = Math.max(tanks.keep(), otherOxygenMb);
                                var original = MultiblockProcessAction.refillOriginalTank(mc, slots, fh, reserved,
                                        cur.amount, keep, tanks::matches);
                                if (original != null) fit = original;
                            }
                            if (harvestOutputsOnlyIfWorking) fit = drainSupply.usable(mc, fit);
                            if (fit == null && harvestOutputsOnlyIfWorking && ProductionInventory.freeSlots(mc) == 0
                                    && needsRoomForFilledCell(slots, cur)) {
                                return startOffload(mc);
                            }
                            if (fit == null && harvestOutputsOnlyIfWorking && (findingMaterials() || output || balance != null)) {
                                if (ProductionInventory.freeSlots(mc) == 0) return startOffload(mc);
                                drainReserved = findingMaterials() ? materialReservations : reserved;
                                if (findingMaterials()) drainSupply.requestMaterial(currentPos, cur, demand);
                                else drainSupply.request(currentPos, cur, false, 0);
                                HeadlessContainerHelper.closeServerContainerSafely(mc);
                                phase = Phase.RESTOCK;
                                return Status.RUNNING;
                            }
                            if (fit != null) {
                                if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fit.filled())) {
                                    failureReason = HotItemSafetyHelper.carrierWarning(fit.filled()) + " @" + currentPos;
                                    return Status.FAILED;
                                }
                                settledTicks = 0;
                                drainAttempts++;
                                drainWholeStack = MachineProcessAction.DrainBatch.plan(cur.amount, fit.unitMb(), demand,
                                        fit.source().getStack().stackSize, fit.room(), true).wholeStack();
                                var stack = fit.source().getStack();
                                drainWholeStack = MultiblockTransfers.mayBatchDrain(drainWholeStack, stack.stackSize,
                                        fit.room(), fit.unitMb(), cur.amount, demand);
                                recoveryDrain = new MachineTransfer.Fluid(mc, open, fh, stack, cur, null, fit.filled(),
                                        fit.unitMb(), drainWholeStack ? stack.stackSize : 1, drainWholeStack,
                                        !findingMaterials() && (!output || !harvestOutputsOnlyIfWorking || sharedWithOtherOrder), false);
                                if (split) recoveryDrain.returnUsage = new FluidDelivery(balance.oxygenPerBatch(), true);
                                recoveryDrain.origin = fit.source();
                                clicker.enqueueLeftClick(open, fit.source().slotNumber);
                                pendingDrainTank = fh;
                                returningFluid = balance;
                                fluidDelay = 1;
                                return Status.RUNNING;
                            }
                        }
                    }
                }

                // 找料已处理完可安全取出的目标，等首次同步的尾包即可。旁物、共用余液和运行灯不参与结账。
                if (findingMaterials()) {
                    if (openTicks >= 12) phase = Phase.CLOSING;
                    return Status.RUNNING;
                }

                // 首次开窗、停机或取走一组后都等待尾包，避免把客户端占位空槽当作已收齐。
                // 投料还在加工时先给两个出口腾位置，观察到停机后才回收输入。
                if (harvestOutputsOnlyIfWorking && working && oxygen == null) {
                    settledTicks = 0;
                    return waitForMachine(mc);
                }
                if (harvestOutputsOnlyIfWorking) {
                    settledTicks = nextEmptyTicks(settledTicks, false,
                            !sharedWithOtherOrder || portEmpty(open, slots, boundPort.port()));
                    if (settledTicks < 12) return Status.RUNNING;
                }
                if (oxygen != null && MachineProcessAction.emptyMoldTank(open)) reconcileOxygen(oxygen, 0);
                if (harvestOutputsOnlyIfWorking && (boundPort == null || !sharedWithOtherOrder
                        && boundPort.port() == MultiblockTransfers.Port.INPUT_HATCH) && !balances.isEmpty()
                        && MachineProcessAction.emptyMoldTank(open)) {
                    for (int i = 0; i < balances.size(); i++) {
                        var balance = balances.get(i);
                        var settled = balance.emptyInput(currentPos, owners.get(currentPos));
                        if (settled != balance) {
                            balances.set(i, settled);
                            balanceChanged = true;
                        }
                    }
                }
                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case RESTOCK:
                return tickRestock(mc);

            case OFFLOAD:
                return tickOffload(mc);

            case CLOSING: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!windowMatches(mc, open)) return blocked("收尾时窗口已更换", "Window changed before close", currentPos);
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                if (boundPort != null && (boundPort.port() == MultiblockTransfers.Port.OUTPUT_BUS
                        || boundPort.port() == MultiblockTransfers.Port.OUTPUT_HATCH))
                    rounds.checkedOutput(currentPos, System.currentTimeMillis());
                phase = Phase.NEXT_TARGET;
                return Status.RUNNING;
            }

            case DONE:
                return Status.DONE;
        }
        return Status.RUNNING;
    }

    private boolean reinspect(Minecraft mc) {
        if (reopens >= 1 || !sameTarget(mc) || mc.thePlayer.inventory.getItemStack() != null
                || ClickReceipts.live().unsettled() || !clicker.isIdle()) return false;
        reopens++;
        reopening = true;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        openCurrentMachine(mc);
        return true;
    }

    private Status visitTarget(Minecraft mc, BlockPos3 pos) {
        currentPos = pos;
        nextCheck = 0;
        waitHint = "";
        retryPickup = false;
        reopens = 0;
        reopening = false;
        drainAttempts = drainReselections = 0;
        drainSupply.resetAttempts();
        pendingDrainTank = null;
        fluidDelay = 0;
        openCurrentMachine(mc);
        return Status.RUNNING;
    }

    private boolean sameMachine(BlockPos3 other) {
        var ownersHere = participants.get(currentPos);
        if (ownersHere == null) return currentPos.equals(other);
        var there = participants.get(other);
        return there != null && there.stream().anyMatch(s -> ownersHere.stream().anyMatch(t -> t.pos.equals(s.pos)));
    }

    private Status waitForMachine(Minecraft mc) {
        // 只剩同一组控制器的仓口时沿用原窗口。不要为了等同一炉去轮流开仓。
        waitingHere = true;
        if (recoveryTick < nextCheck) return Status.RUNNING;
        nextCheck = recoveryTick + 10;
        var station = owners.getOrDefault(currentPos, currentStation);
        var observations = WorkshopObservations.get();
        observations.watch(station);
        var sample = observations.sample(station);
        var work = sample == null || sample.conflict() || !sample.current().recent(System.currentTimeMillis())
                ? null : sample.current().work();
        boolean outputBlocked = work != null && Boolean.TRUE.equals(work.outputBlocked());
        waitHint = GtWindowStatus.interruption(work);
        if (waitHint.isEmpty() && work != null && Boolean.TRUE.equals(work.stuttering()))
            waitHint = RtsI18n.zhEn("供能断续，恢复后继续回收", "Machine stuttering, will resume after recovery");
        boolean moveOn = rounds.waiting();
        for (int i = targetIdx; i < targets.size(); i++) {
            var other = targets.get(i);
            if (!canVisit(other)) continue;
            if (sameMachine(other)) {
                // 输出堵塞时要先去腾空这台机器的出口，不能等它自行停机。
                if (!outputBlocked || !station.outputBuses.contains(other) && !station.outputHatches.contains(other)) continue;
            } else if (stillWorking(mc, other)) continue;
            java.util.Collections.swap(targets, targetIdx, i);
            moveOn = true;
            break;
        }
        if (!moveOn && outputBlocked) {
            for (int i = 0; i < targetIdx; i++) {
                var other = targets.get(i);
                if (other.equals(currentPos) || !sameMachine(other) || !canVisit(other) || !blockedOutput(other)) continue;
                // 这个出口先前已清完，后来才堵住。重排原目标，不重复添加。
                targets.remove(i);
                targets.add(--targetIdx, other);
                moveOn = true;
                break;
            }
        }
        if (!moveOn) {
            if (openTicks % 100 < 10)
                com.gtnhrts.FailureLog.event("回收等待本炉 @" + currentPos + " window=" + recoveryWindowId
                        + " ticks=" + openTicks + " 已收=" + itemsExtracted + " " + waitHint);
            return Status.RUNNING;
        }
        waitingHere = false;
        // 输出已收、光标已清。输入留在原机，先去处理其他可收的目标。
        rounds.busy(currentPos, recoveryTick);
        com.gtnhrts.FailureLog.event("回收等待加工 @" + currentPos + " 待查=" + (targets.size() - targetIdx));
        phase = Phase.CLOSING;
        return Status.RUNNING;
    }

    private boolean blockedOutput(BlockPos3 pos) {
        var members = participants.get(pos);
        var observations = WorkshopObservations.get();
        if (members == null) {
            var station = owners.get(pos);
            if (station == null) return false;
            var sample = observations.sample(station);
            return sample != null && !sample.conflict() && sample.current().recent(System.currentTimeMillis())
                    && (Boolean.TRUE.equals(sample.current().work().outputBlocked())
                        || !sample.current().outputs().isEmpty() && rounds.newOutput(pos, sample.current().observedMs()));
        }
        var stock = observations.contents(pos);
        if (stock == null || stock.entries().stream().noneMatch(row -> order == null
                || order.transfers().accepts(pos, row.key()) && order.transfers().remaining(pos, row.key()) > 0))
            return false;
        for (var member : members) {
            if (!member.outputBuses.contains(pos) && !member.outputHatches.contains(pos)) continue;
            var sample = observations.sample(member);
            if (sample != null && !sample.conflict() && Boolean.TRUE.equals(sample.current().work().outputBlocked()))
                return rounds.newOutput(pos, stock.observedMs());
        }
        return false;
    }

    private boolean stillWorking(Minecraft mc, BlockPos3 pos) {
        if (!canVisit(pos)) return false;
        var machines = participants.get(pos);
        if (machines != null) {
            for (var station : machines) if (busy(mc, station, station.getTelemetryPos())) return true;
            return false;
        }
        var station = owners.get(pos);
        return busy(mc, station, station == null ? pos : station.getTelemetryPos());
    }

    private boolean busy(Minecraft mc, WorldStation station, BlockPos3 pos) {
        if (station != null) WorkshopObservations.get().watch(station);
        var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        // 原版熔炉余火不能作为仍在生产的证据。
        if (tile instanceof net.minecraft.tileentity.TileEntityFurnace furnace)
            return furnace.isBurning() && furnace.getStackInSlot(0) != null;
        boolean lamp = station != null && station.type == StationType.GT_MULTIBLOCK
                ? Boolean.TRUE.equals(GtMachineInspector.observedActivity(tile, station.metaTileId))
                : isStationWorking(mc, pos, station, tile);
        return com.gtnhrts.production.execution.ActiveMachineRun.processing(station, lamp);
    }

    static boolean mustWaitForFluid(boolean recovering, boolean output, boolean canDrain, int attempts) {
        return recovering && output && (!canDrain || attempts >= 64);
    }

    private boolean knownLayout(Container open, ContainerSlotAdapter slots) {
        if (boundPort == null) {
            return !slots.machineOutputSlots.isEmpty() || !slots.machineInputSlots.isEmpty()
                    || !slots.craftGridSlots.isEmpty() || !FluidGuiHelper.findFluidHandlers(open).isEmpty();
        }
        return switch (boundPort.port()) {
            case INPUT_BUS -> !slots.machineInputSlots.isEmpty();
            case OUTPUT_BUS -> !slots.machineOutputSlots.isEmpty();
            case INPUT_HATCH, OUTPUT_HATCH -> !FluidGuiHelper.findFluidHandlers(open).isEmpty();
        };
    }

    static int nextEmptyTicks(int previous, boolean working, boolean verifiedEmpty) {
        return working || !verifiedEmpty ? 0 : previous + 1;
    }

    private boolean wantedFluid(FluidStack stack) {
        if (order == null) return true;
        var key = ItemKeyAdapter.fromFluid(stack);
        return order.transfers().accepts(currentPos, key) && sharedDue(key) > 0;
    }

    // 只等待自己要收的物品清空，其他订单留下的东西不会让共用口一直开着。
    private boolean portEmpty(Container open, ContainerSlotAdapter slots, MultiblockTransfers.Port port) {
        return switch (port) {
            case INPUT_BUS, OUTPUT_BUS -> {
                var items = port == MultiblockTransfers.Port.INPUT_BUS ? slots.machineInputSlots : slots.machineOutputSlots;
                yield !items.isEmpty() && items.stream().noneMatch(s -> s.getHasStack() && wanted(s.getStack()));
            }
            case INPUT_HATCH, OUTPUT_HATCH -> {
                var tanks = FluidGuiHelper.findFluidHandlers(open);
                yield !tanks.isEmpty() && tanks.stream().allMatch(tank -> {
                    FluidStack value = tank.getValue();
                    return value == null || value.amount == 0 || !wantedFluid(value);
                });
            }
        };
    }

    private void openCurrentMachine(Minecraft mc) {
        currentStation = StationRegistry.get().getStationAt(currentPos);
        String label = currentStation != null ? currentStation.displayName : ("Machine@" + currentPos);
        walkAction = new WalkAndOpenAction(currentPos, label, peekNextValidTarget(mc, targetIdx));
        phase = Phase.WALK_AND_OPEN;
    }

    private void tickPickup(Minecraft mc) {
        // 冷却时 Shift 仍在队列里。只绑定实际派发这一笔时的背包基数和原窗口回执。
        pickupBefore = countExact(mc);
        long before = clicker.dispatchCount();
        clicker.tick(mc);
        if (clicker.dispatchCount() != before) pickupConfirmation = ClickReceipts.live().confirmation(recoveryWindow);
    }

    private boolean takeOrMakeRoom(Minecraft mc, Container open, ContainerSlotAdapter slots, Slot source) {
        if (source == null || !source.getHasStack() || !wanted(source.getStack())) return false;
        if (!source.canTakeStack(mc.thePlayer)) {
            failureReason = RtsI18n.zhEn("回收槽位不允许取出", "Blocked recovery slot") + " @" + currentPos;
            return true;
        }
        if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, source.getStack())) {
            failureReason = (HotItemSafetyHelper.isCryogenicStack(source.getStack())
                    ? RtsI18n.zhEn("缺少防寒装备", "Missing frost protection")
                    : RtsI18n.zhEn("缺少隔热防护", "Missing heat protection")) + " @" + currentPos;
            return true;
        }
        if (MachineCleanupHelper.canPlayerReceive(slots, source.getStack())) {
            settledTicks = 0;
            pickingOutput = slots.machineOutputSlots.contains(source) || slots.fluidContainerOutSlot == source;
            pickingBlast = sharedWithOtherOrder && pickingOutput && verifiedBlastOutput(mc, source.getStack());
            pickingPrivateInput = !pickingOutput && !sharedWithOtherOrder && slots.machineInputSlots.contains(source);
            afterOutput = false;
            pickingTarget = pickingOutput && orderTarget != null && !orderTarget.isSmelteryFluid()
                    && !orderTarget.isFluid() && ItemKeyAdapter.stackMatches(source.getStack(), orderTarget);
            pickupFluid = order != null && !sharedWithOtherOrder && source != slots.fluidContainerOutSlot
                    && slots.machineOutputSlots.contains(source) ? order.cellFluid(currentPos, recoveryTile) : null;
            pickupSource = source;
            pickupStack = source.getStack().copy();
            if (pickingOutput && !sharedWithOtherOrder) OutputPickup.shiftPrivate(clicker, open, source);
            else if (pickingPrivateInput) OutputPickup.shiftPrivateInput(clicker, open, source);
            else clicker.enqueueShiftClick(open, source.slotNumber);
            tickPickup(mc);
            return true;
        }
        if (!harvestOutputsOnlyIfWorking) return false;
        startOffload(mc);
        return true;
    }

    // 只在有兼容空单元、装满后却无处放置时腾格。没有容器时跑仓库也无济于事。
    private static boolean needsRoomForFilledCell(ContainerSlotAdapter slots, FluidStack fluid) {
        for (Slot slot : slots.playerSlots) {
            if (!slot.getHasStack() || ItemKeyAdapter.isDedicatedFluidComponentStack(slot.getStack())) continue;
            if (FluidGuiHelper.drainFit(slots, slot, fluid).unitMb() > 0) return true;
        }
        return false;
    }

    private Status startOffload(Minecraft mc) {
        // CLEAN_OPEN_GUI 已等点击队列和光标清空。保留 currentPos 和 targetIdx，不能跳过未收完的机器。
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        freeBeforeOffload = ProductionInventory.freeSlots(mc);
        phase = Phase.OFFLOAD;
        return Status.RUNNING;
    }

    enum OffloadDecision { RESUME, TRY_STORAGE, STOP }

    static OffloadDecision nextOffloadStep(int freeBefore, int freeNow, int attempts) {
        // 部分并堆也可能记作存入成功。只认背包实际空格，最后一只箱子腾出一格也能返回。
        if (freeNow > freeBefore) return OffloadDecision.RESUME;
        // 背包原本就有空格时，机器界面没有可用的玩家槽。继续跑箱子解决不了。
        if (freeBefore > 0 || attempts >= 4) return OffloadDecision.STOP;
        return OffloadDecision.TRY_STORAGE;
    }

    private Status tickRestock(Minecraft mc) {
        if (restock != null) {
            var status = restock.tick(mc);
            if (status == Status.RUNNING) return status;
            if (restock.hasPendingTransfer() || mc.thePlayer.inventory.getItemStack() != null)
                throw new ClickReceipts.Hold("回收补取空容器的操作尚未确认 @" + currentPos);
            if (status == Status.FAILED && !restock.canTryOtherStorage() && !restock.stoppedByInventorySpace()) {
                failureReason = restock.getFailureReason();
                return Status.FAILED;
            }
            if (status == Status.FAILED) restock.cancel(mc);
            drainSupply.fetched(restock);
            restock = null;
        }
        if (!HeadlessContainerHelper.readyForResupply(mc)) return Status.RUNNING;
        if (!drainSupply.stalled() && drainSupply.hasCompatible(mc, drainReserved)) {
            drainSupply.returning();
            openCurrentMachine(mc);
            return Status.RUNNING;
        }
        if (ProductionInventory.freeSlots(mc) == 0) {
            drainSupply.returning();
            return startOffload(mc);
        }
        restock = drainSupply.fetch(mc, drainReserved);
        if (restock != null) return Status.RUNNING;
        String why = drainSupply.missingContainerMessage();
        if (findingMaterials()) {
            failureReason = why;
            return Status.FAILED;
        }
        drainSupply.returning();
        rounds.missing(currentPos, why, targetIdx < targets.size());
        com.gtnhrts.FailureLog.event("回收暂缺容器 " + why);
        phase = Phase.NEXT_TARGET;
        return Status.RUNNING;
    }

    private Status tickOffload(Minecraft mc) {
        if (deposit != null) {
            Status status = deposit.tick(mc);
            if (status == Status.RUNNING) return status;
            if (status == Status.FAILED) {
                GtnhRtsMod.LOG.warn("[Recovery] Offload at {} failed: {}", deposit.getChestPos(), deposit.getFailureReason());
                if (mc.thePlayer.inventory.getItemStack() != null) {
                    return blocked("卸货中断，请先检查手中物品", "Check cursor after interrupted deposit", currentPos);
                }
                deposit.cancel(mc);
            }
            deposit = null;
        }

        int free = ProductionInventory.freeSlots(mc);
        OffloadDecision next = nextOffloadStep(freeBeforeOffload, free, triedStorages.size());
        if (next == OffloadDecision.RESUME) {
            GtnhRtsMod.LOG.info("[Recovery] Free slots={}, resuming machine {}", free, currentPos);
            triedStorages.clear();
            openCurrentMachine(mc);
            return Status.RUNNING;
        }
        if (next == OffloadDecision.TRY_STORAGE) {
            deposit = SurplusDeposit.forRecovery(mc, findingMaterials() ? material : orderTarget,
                    currentPos, triedStorages, materialReservations.keySet());
        }
        if (deposit == null) {
            if (free > 0) return blocked("机器界面无法接收物品，请重新打开后继续",
                    "No usable player slots in machine window. Reopen and resume", currentPos);
            return blocked("背包已满，没有可暂存的材料或可读写仓库，请腾出一格后继续",
                    "Inventory full. Free a slot or provide accessible storage, then resume", currentPos);
        }
        triedStorages.add(deposit.getChestPos());
        GtnhRtsMod.LOG.info("[Recovery] Inventory full at {}, offloading to {}", currentPos, deposit.getChestPos());
        return Status.RUNNING;
    }

    private Status blocked(String zh, String en, BlockPos3 pos) {
        failureReason = RtsI18n.zhEn(zh, en) + " @" + pos;
        return Status.FAILED;
    }

    private boolean advancePendingDrain(Minecraft mc, Container open) {
        if (pendingDrainTank == null) return false;
        boolean changed = recoveryDrain.reopen(open) != pendingDrainTank || !recoveryDrain.sameFluid(pendingDrainTank)
                || recoveryDrain.returnUsage != null && !boundPort.ownedInput();
        if (changed && recoveryDrain.sent != 0) throw new ClickReceipts.Hold("回收液槽已改变 @" + currentPos);
        if (!clicker.isIdle()) {
            if (recoveryDrain.sent == 0 && !recoveryDrain.returningCursor && clicker.hasQueuedOps()
                    && (changed || !recoveryDrain.origin.canTakeStack(mc.thePlayer)
                    || !ItemStack.areItemStacksEqual(recoveryDrain.source, recoveryDrain.origin.getStack()))) {
                clicker.clear();
                retryDrain();
                return true;
            }
            clicker.tick(mc);
            return true;
        }
        if (fluidDelay-- > 0) return true;
        if (recoveryDrain.sent == 0) {
            if (changed) recoveryDrain.returningCursor = true;
            if (recoveryDrain.returningCursor) {
                if (!recoveryDrain.returnCursor(mc, open, clicker)) clicker.tick(mc);
                else retryDrain();
                return true;
            }
            ItemStack cursor = mc.thePlayer.inventory.getItemStack();
            if (cursor == null && ++recoveryDrain.wait < MultiblockTransfers.WAIT_TICKS) return true;
            int now = FluidGuiHelper.getFluidAmountInTank(pendingDrainTank, recoveryDrain.name);
            if (!ItemStack.areItemStacksEqual(cursor, recoveryDrain.source)
                    || !recoveryDrain.before.equals(recoveryDrain.read(mc))
                    || (recoveryDrain.strict || recoveryDrain.returnUsage != null) && now != recoveryDrain.tankBefore
                    || recoveryDrain.refill == null && !FluidGuiHelper.canDrainInto(pendingDrainTank, cursor)
                    || now != recoveryDrain.tankBefore && now < (long) recoveryDrain.maxPerCell * recoveryDrain.limit) {
                // No fluid packet was sent. Return the unchanged cell and read the new level.
                recoveryDrain.returningCursor = true;
                return true;
            }
            if (recoveryDrain.refill == null) {
                recoveryDrain.sent = recoveryDrain.limit;
                recoveryDrain.wait = 0;
                FluidGuiHelper.clickFluidSlot(pendingDrainTank, drainWholeStack);
                fluidDelay = 3;
                return true;
            }
        }
        if (recoveryDrain.refill != null) {
            int net = recoveryDrain.advanceRefill(mc, open, pendingDrainTank, clicker,
                    () -> boundPort == null ? sameTarget(mc) : boundPort.ownedInput());
            if (net < 0 && recoveryDrain.sent == 0) {
                recoveryDrain.returningCursor = true;
                return true;
            }
            if (net == 0) return true;
            return finishDrain(net == MachineTransfer.Fluid.CONSUMED ? 0 : net);
        }
        int confirmed = recoveryDrain.received(mc, pendingDrainTank, !recoveryDrain.returningCursor);
        if (confirmed == MachineTransfer.Fluid.CONSUMED) confirmed = 0;
        else if (confirmed <= 0 || confirmed != recoveryDrain.witnessed) {
            if (++recoveryDrain.wait < MultiblockTransfers.WAIT_TICKS) return true;
            throw new ClickReceipts.Hold("回收排液未能核对液位与容器，已停止 @" + currentPos);
        }
        recoveryDrain.returningCursor = true;
        if (!recoveryDrain.returnCursor(mc, open, clicker)) {
            clicker.tick(mc);
            return true;
        }
        return finishDrain(confirmed);
    }

    private void retryDrain() {
        recoveryDrain = null;
        pendingDrainTank = null;
        returningFluid = null;
        drainAttempts--;
        drainReselections++;
    }

    private boolean finishDrain(int confirmed) {
        if (confirmed > 0) {
            fluidExtracted += confirmed;
            reopens = 0;
        }
        drainReselections = 0;
        if (findingMaterials()) {
            needed = Math.max(0, needed - confirmed);
            remainingOutput = needed == 0 && FluidGuiHelper.getFluidAmountInTank(pendingDrainTank, recoveryDrain.name) > 0;
        }
        if (boundPort != null ? boundPort.port() == MultiblockTransfers.Port.OUTPUT_HATCH
                : !pendingDrainTank.canFillSlot()) {
            var fluid = ItemKey.fluid(recoveryDrain.name);
            boolean inCells = order != null && fluid.equals(order.cellFluid(currentPos, recoveryTile));
            boolean previous = findingMaterials() || sharedWithOtherOrder && !fluid.equals(orderTarget)
                    && sharedDue(fluid) == Integer.MAX_VALUE;
            int own = recordPickup(fluid, confirmed, -1, previous, !inCells && fluid.equals(orderTarget));
            if (own > 0 && (!inCells || fluid.equals(orderTarget))) recoveredOutputs.merge(fluid, own, Math::addExact);
            if (!inCells && fluid.equals(orderTarget)) receivedTarget += own;
            settleBlastOutput(recoveryDrain.name, confirmed);
        } else {
            ItemMovements.machine(ItemMovements.Action.RESTORE, ItemKey.fluid(recoveryDrain.name), confirmed,
                    false, currentPos, -1, -1);
        }
        com.gtnhrts.FailureLog.event("回收排液已核对 @" + currentPos + " " + recoveryDrain.name + " " + confirmed + " mB");
        if (returningFluid != null) {
            returningFluid.settle(balances, confirmed + recoveryDrain.consumed);
            returningFluid.carryOxygenTank(balances, recoveryDrain.source, recoveryDrain.returnedCarrier);
            balanceChanged = true;
            returningFluid = null;
        }
        pendingDrainTank = null;
        recoveryDrain = null;
        drainSupply.resetAttempts();
        if (findingMaterials() && needed == 0) phase = Phase.CLOSING;
        return true;
    }

    private BlockPos3 peekNextValidTarget(Minecraft mc, int fromIdx) {
        for (int i = fromIdx; i < targets.size(); i++) {
            BlockPos3 cand = targets.get(i);
            if (cand == null || !canVisit(cand)) continue;
            if (!mc.theWorld.blockExists(cand.x, cand.y, cand.z)
                    || mc.theWorld.getTileEntity(cand.x, cand.y, cand.z) != null) {
                return cand;
            }
        }
        return null;
    }

    private static boolean isStationWorking(Minecraft mc, BlockPos3 pos, WorldStation station, TileEntity te) {
        if (te == null) return false;
        if (te instanceof net.minecraft.tileentity.TileEntityFurnace) {
            if (((net.minecraft.tileentity.TileEntityFurnace) te).isBurning()) return true;
            if (mc != null && mc.theWorld != null && pos != null
                    && mc.theWorld.getBlock(pos.x, pos.y, pos.z) == net.minecraft.init.Blocks.lit_furnace) {
                return true;
            }
        }
        if ((station != null && station.type == StationType.RAILCRAFT_COKE_OVEN)
                || te.getClass().getName().contains("CokeOven")) {
            if (MachineProcessAction.isRailcraftCokeOvenCooking(te)) {
                return true;
            }
        }
        if (station != null && station.type == StationType.ENDER_IO) return EnderIoMachine.active(te);
        return GtMachineInspector.isMachineActive(te);
    }

    @Override
    public String getStatusText() {
        if (pickup != null) return pickup.getStatusText();
        if (waitingHere && !waitHint.isEmpty()) return waitHint;
        if (waitingHere || phase == Phase.NEXT_TARGET && targetIdx >= targets.size() && rounds.waiting())
            return RtsI18n.zhEn("等待机器完工，自动继续回收", "Waiting for machines to finish, then collecting");
        if (phase == Phase.RESTOCK) return restock != null ? restock.getStatusText() :
                RtsI18n.zhEn("正在为回收补取空容器 @", "Fetching empty containers for recovery @") + currentPos;
        if (phase == Phase.OFFLOAD) {
            return RtsI18n.zhEn("回收时背包已满，正在暂存材料，随后继续收取 @",
                    "Making room to resume collection @") + currentPos;
        }
        return RtsI18n.trf("gtnhrts.action.recovery_cleanup", "Harvesting/cleaning station (%d/%d)...",
                Math.min(targetIdx, targets.size()), Math.max(1, targets.size()));
    }

    @Override
    public String getFailureReason() {
        String reason = pickup == null ? failureReason : pickup.getFailureReason();
        if (reason == null || reason.isEmpty()) return reason;
        if (itemsExtracted > 0) reason += RtsI18n.zhEn(" · 已收回物品 ×", " · Items recovered ×") + itemsExtracted;
        if (fluidExtracted > 0) reason += RtsI18n.zhEn(" · 已收回液体 ", " · Fluid recovered ") + fluidExtracted + " L";
        return reason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (pickup != null) {
            pickup.cancel(mc);
            return;
        }
        if (restock != null) restock.cancel(mc);
        else if (deposit != null) deposit.cancel(mc);
        else if (walkAction != null) walkAction.cancel(mc);
        clicker.clear();
        clearPickup();
        pendingDrainTank = null;
        phase = Phase.DONE;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
