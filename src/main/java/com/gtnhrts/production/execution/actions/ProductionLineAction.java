package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.FindItBridge;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.interaction.window.ChestWindowSync;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.lines.AdaptiveHarvestTracker;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.lines.VirtualMachineShadow;
import com.gtnhrts.production.lines.VirtualMachineShadowManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.actions.LinePortInventory.*;

/**
 * 统一支持全部三种 {@link ProductionLine} 模式的纯客户端执行步骤：
 * <ul>
 *   <li>{@link ProductionLine.Mode#SINGLE_MACHINE_PROXY}：先记录输出箱的旧货，再经输入箱分批投料。
 *       {@link VirtualMachineShadow} 仅预测验货时机，按背包实收的新增成品结算。</li>
 *   <li>{@link ProductionLine.Mode#BLACK_BOX}：向专用/通用 INPUT_PORT 投入多路原料，
 *       并通过 4 级零手动定时器的 {@link AdaptiveHarvestTracker} 收取多路产物，自动学习真实观测周期耗时。</li>
 *   <li>{@link ProductionLine.Mode#PASSIVE}：从显式 OUTPUT_PORT（或 AE2）执行零输入只读收取，
 *       当被动产线库存仍在累积时采用 4 级自适应轮询等待。</li>
 * </ul>
 */
public final class ProductionLineAction implements IExecutionStep {
    public enum Mode {
        CHECK_OUTPUTS,
        LOAD_ONLY,
        COLLECT_OR_TOPUP,
        RECOVER_OUTPUT
    }

    private enum Phase {
        INIT,
        FEED_NEXT_PORT,
        FEED_WALK_AND_OPEN,
        FEED_PUT_ITEMS,
        FEED_CLOSE,
        HARVEST_FINDIT_WAIT,
        HARVEST_NEXT_PORT,
        HARVEST_AE2_PICK_FAST,
        HARVEST_WIRELESS_OPEN,
        HARVEST_WALK_AND_OPEN,
        HARVEST_FROM_DRAWER,
        HARVEST_TAKE_ITEMS,
        HARVEST_CLOSE,
        DONE_OR_FAIL
    }

    private final ActiveMachineRun run;
    private final ProductionPlan.PlannedStage stage;
    private final ProductionLine line;
    private final Mode mode;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private BlockPos3 nextTargetHint;

    private Phase phase = Phase.INIT;
    private WalkAndOpenAction activeWalk;
    private BlastFurnaceCheck furnaceCheck;
    private boolean furnaceChecked, diagnosing;
    private Ae2PickBlockFetchAction activeAe2Pick;
    private BlockPos3 activePortPos;
    private boolean activePortIsAe2;
    private int extraIndex = -1;
    private StorageFetchAction tankHarvest;
    private FluidDisposeAction tankFeed;
    private ItemKey tankItem;
    private int tankBefore, tankLimit;
    private Map<ItemKey, Integer> reserved = Map.of();

    public ProductionLineAction withReservations(Map<ItemKey, Integer> items) {
        reserved = items;
        return this;
    }

    private ItemKey harvestItem() {
        return extraIndex < 0 ? stage.recipe.primaryOutput : stage.recipe.extraOutputs.get(extraIndex).item;
    }

    private Map<BlockPos3, Integer> baseline() {
        return extraIndex < 0 ? run.baselineOutputSnapshot
                : run.lineBaselines.computeIfAbsent(harvestItem(), ignored -> new LinkedHashMap<>());
    }

    private int perBatch() {
        return extraIndex < 0 ? stage.recipe.primaryOutputCount : stage.recipe.extraOutputs.get(extraIndex).count;
    }

    private int received() {
        return extraIndex < 0 ? run.collectedOutput : run.lineExtras.getOrDefault(harvestItem(), 0);
    }

    /** 每个声明的产物都要在首次投料前独立采样，并按本单完整投料批次收取。 */
    private boolean nextOutput(Minecraft mc) {
        if (mode == Mode.RECOVER_OUTPUT || run.outputBlockedByInventory) return false;
        while (extraIndex + 1 < stage.recipe.extraOutputs.size()) {
            extraIndex++;
            if (!run.collectsExtra(harvestItem())) continue;
            if (!checkingOutputs && remainingToHarvest() == 0) continue;
            if (!prepareOutputPorts(mc)) throw new ClickReceipts.Hold(failureReason);
            phase = Phase.HARVEST_NEXT_PORT;
            return true;
        }
        extraIndex = -1;
        return false;
    }

    /** 按目标输入端口分组的投料队列：输入端口坐标 ->（ItemKey -> 剩余待投入数量）。 */
    private final List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> feedQueue = new ArrayList<>();
    private int feedPortIdx, tankSyncTicks;
    private int unitsFedThisVisit;
    private boolean sawFullInputPort;
    private BlockPos3 lastFullInputPortPos;
    private boolean didTopUpThisVisit;
    private int feedSettleTicks;
    private PendingMove pendingMove;
    private int transportWait;

    /** 输出端口收获访问队列。 */
    private final List<ProductionLine.PortBinding> harvestPorts = new ArrayList<>();
    /** 首次投料前复用收货路线，只读各输出箱，不允许取货。 */
    private boolean checkingOutputs;
    private final StationRead outputRead = new StationRead();
    private int windowAllowance = -1;
    private StorageTransferBalance balance;
    private int pendingUnit;
    private int settleWait;
    private Object transferLink;
    private int transferWindowId;
    private Container portWindow;
    private int portNumber;
    private ActiveMachineRun.OutputHost portHost;
    private int outputReopens;
    private int harvestPortIdx;
    private int harvestSettleTicks;
    private int visitCollected;
    private int findItWaitTicks;
    private boolean shadowReconciledThisOpen;
    private int wirelessWaitTicks;
    private int wirelessRetries;
    private int ae2RepoWaitTicks;
    private int meWindowTicks;
    private final Ae2SyncWindow meListing = new Ae2SyncWindow();
    private final Ae2WindowCache meCache = new Ae2WindowCache();
    private int meMaxGain;
    private UnifiedStorageBridge.Ae2Transfer meTransfer;
    private int meCursorCount;
    private long meBeforeRevision;
    private ItemStack meSample;
    private int ae2CooldownTicks;
    private int ae2LastInvCount = -1;
    private int ae2StallTicks;
    private int drawerCooldownTicks, drawerMisses, drawerAdjustments;
    private StorageFetchAction.DrawerWithdrawal drawerPickup;
    private TileEntity drawerHost;
    private DrawerHand drawerHand;
    private boolean releaseDrawerHand;
    private Status afterDrawerRestore;
    private String failureReason = "";
    private AdjacentOutput adjacentOutput;
    private StorageFetchAction takeBack;
    private int takeBackLeft;
    private boolean retryDirect;

    public boolean retryDirect() { return retryDirect; }

    private Status directInstead(String reason) {
        com.gtnhrts.FailureLog.event("自动进料改为直投 " + run.autoFeed.feeder.pos() + " → "
                + run.assignedStation.pos + " " + reason + " 剩余=" + run.getRemainingTopUpDeficits());
        run.autoFeed = null;
        run.boundLine = null;
        retryDirect = run.hasRemainingInputsToLoad();
        failureReason = "";
        return Status.DONE;
    }

    private Status recoverFeed(Minecraft mc) {
        var feed = run.autoFeed;
        if (takeBack == null) {
            takeBackLeft = feed.recover();
            takeBack = new StorageFetchAction(feed.feeder.pos(), Map.of(feed.material, takeBackLeft),
                    run.assignedStation.pos);
        }
        var status = takeBack.tick(mc);
        int left = takeBack.remainingUnits(feed.material);
        if (left < takeBackLeft) feed.restore(run, takeBackLeft - left);
        takeBackLeft = left;
        if (status == Status.RUNNING) return status;
        if (takeBack.hasPendingTransfer()) {
            failureReason = takeBack.getFailureReason();
            return Status.FAILED;
        }
        return directInstead("进料箱余量未下降，按实际拿回数量续投");
    }

    public ProductionLineAction(ActiveMachineRun run, ProductionLine line, Mode mode) {
        this.run = run;
        this.stage = run.stage;
        this.line = line;
        // 首次开箱时暂停会留下已登记、但尚未完成输出核对的运行实例。
        this.mode = mode == Mode.RECOVER_OUTPUT ? mode : run.needsOutputCheckBeforeDirectLoad() ? Mode.CHECK_OUTPUTS
                : !run.loadedOnce && (run.usesExternalInput() || line.mode == ProductionLine.Mode.BLACK_BOX)
                ? Mode.LOAD_ONLY : mode;
    }

    void selectRecoveryItem(ItemKey item) {
        if (stage.recipe.primaryOutput.equals(item)) return;
        for (int i = 0; i < stage.recipe.extraOutputs.size(); i++) {
            if (stage.recipe.extraOutputs.get(i).item.equals(item) && run.collectsExtra(item)) {
                extraIndex = i;
                return;
            }
        }
        throw new IllegalArgumentException("No output route");
    }

    public boolean checksBeforeDirectLoad() { return mode == Mode.CHECK_OUTPUTS; }

    private boolean needsOutputBaseline() {
        return checksBeforeDirectLoad() || !run.loadedOnce && baseline().isEmpty()
                && (run.usesExternalOutput() || line.mode == ProductionLine.Mode.BLACK_BOX);
    }

    public boolean hasPendingTransfer() {
        return takeBack != null && takeBack.hasPendingTransfer()
                || adjacentOutput != null && adjacentOutput.hasPendingTransfer()
                || tankFeed != null && tankFeed.pendingLineClick() || tankHarvest != null && tankHarvest.hasPendingTransfer()
                || pendingMove != null || drawerPickup != null || drawerHand != null || ae2LastInvCount >= 0
                || activeAe2Pick != null && activeAe2Pick.pendingTransfer() || clicker.hasQueuedOps();
    }

    @Override public PreLoadFailure preLoadFailure() {
        return mode == Mode.LOAD_ONLY && run.usesExternalInput() && !diagnosing && !furnaceChecked
                && furnaceCheck != null && furnaceCheck.failure() != null && !hasPendingTransfer()
                && run.hasUntouchedInputs() ? furnaceCheck.failureKind() : null;
    }

    public ProductionLineAction withNextTargetHint(BlockPos3 hint) {
        this.nextTargetHint = hint;
        if (this.activeWalk != null && !hasNextPortInCurrentPhase()) {
            this.activeWalk.setNextTargetHint(hint);
        }
        return this;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    private boolean hasNextPortInCurrentPhase() {
        if (phase == Phase.FEED_WALK_AND_OPEN) {
            return feedPortIdx + 1 < feedQueue.size();
        }
        if (phase == Phase.HARVEST_WALK_AND_OPEN) {
            return peekNextPhysicalHarvestPortPos(harvestPortIdx + 1) != null;
        }
        return false;
    }

    public ProductionLine getLine() {
        return line;
    }

    public BlockPos3 getCurrentHighlightPos() {
        if (furnaceCheck != null) return run.assignedStation.pos;
        if (run.autoFeed != null) return run.autoFeed.feeder.pos();
        if (activePortPos != null && !WorldStation.AE2_WIRELESS_POS.equals(activePortPos)) {
            return activePortPos;
        }
        if (mode == Mode.RECOVER_OUTPUT || mode == Mode.COLLECT_OR_TOPUP || checkingOutputs || needsOutputBaseline()) {
            for (ProductionLine.PortBinding pb : line.findOutputPortsFor(harvestItem())) {
                if (!pb.isAe2()) return pb.pos;
            }
            for (ProductionLine.PortBinding pb : line.outputPorts) {
                if (!pb.isAe2()) return pb.pos;
            }
        }
        return line.getAnchorPos();
    }

    private boolean permittedPort(StorageAccessConfig access) {
        return access.isLinePermitted(line) && (activePortPos == null || access.isLinePortPermitted(line, activePortPos))
                && (!run.usesMachineIo() || run.assignedStation != null && line.ownsMachine(run.assignedStation.pos)
                    && access.isPublicStationPermitted(run.assignedStation, null));
    }

    @Override
    public Status tick(Minecraft mc) {
        if (drawerHand != null && drawerPickup == null) {
            if (!drawerHand.ready(mc, releaseDrawerHand)) return Status.RUNNING;
            if (releaseDrawerHand) {
                drawerHand = null;
                releaseDrawerHand = false;
                if (afterDrawerRestore != null) {
                    var finished = afterDrawerRestore;
                    afterDrawerRestore = null;
                    return finished;
                }
            }
        }
        if (run.autoFeed != null && (takeBack != null || phase == Phase.INIT && run.autoFeed.recover() > 0))
            return recoverFeed(mc);
        var status = tickLine(mc);
        if (status == Status.FAILED && run.autoFeed != null && furnaceCheck == null && adjacentOutput == null
                && !hasPendingTransfer() && mc != null && mc.thePlayer != null && mc.theWorld != null
                && mc.thePlayer.inventory.getItemStack() == null) {
            cancel(mc);
            return directInstead(failureReason);
        }
        if (drawerHand != null && drawerPickup == null && (status != Status.RUNNING || phase != Phase.HARVEST_FROM_DRAWER)) {
            afterDrawerRestore = status;
            releaseDrawerHand = true;
            return Status.RUNNING;
        }
        return status;
    }

    private Status tickLine(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world · " + harvestItem().displayName;
            return Status.FAILED;
        }
        StorageAccessConfig access = StorageAccessConfig.get();
        if (mode == Mode.RECOVER_OUTPUT && (ProductionLineStore.get().getLine(line.id) != line
                || !run.loadedOnce || baseline().isEmpty() || changedOutputHost(mc))) {
            failureReason = RtsI18n.zhEn("产线或原始输出记录已变化", "Line or output baseline changed");
            return Status.FAILED;
        }
        if (!permittedPort(access)) {
            failureReason = "产线或端口已禁用 " + line.name + " @" + activePortPos;
            return Status.FAILED;
        }
        // 别的产物仍有可用出口，不代表本单能收料。投料与中途补投都要核对目标出口。
        if ((!run.usesMachineIo() || run.usesExternalOutput()) && !run.isComplete()
                && phase != Phase.FEED_CLOSE && phase != Phase.HARVEST_CLOSE
                && phase != Phase.DONE_OR_FAIL && !ProductionLineRecipeBridge.canDeliver(line, harvestItem())) {
            failureReason = RtsI18n.zhEn("没有可用的目标输出口", "No permitted output port")
                    + " · " + line.name + " · " + harvestItem().displayName;
            return Status.FAILED;
        }
        if (diagnosing) {
            Status status = furnaceCheck.tick(mc);
            if (status == Status.FAILED) {
                if (run.controllerProbes++ == 0) {
                    furnaceCheck.cancel(mc);
                    return Status.DONE;
                }
                failureReason = furnaceCheck.failure();
            }
            return status;
        }
        if (tankFeed != null || tankHarvest != null) return advanceTank(mc);
        if (phase == Phase.FEED_PUT_ITEMS || phase == Phase.FEED_CLOSE
                || phase == Phase.HARVEST_TAKE_ITEMS || phase == Phase.HARVEST_CLOSE) {
            Container current = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (current == null && resumeClosedOutput(mc)) return Status.RUNNING;
            if (current == null || current != portWindow || current.windowId != portNumber
                    || HeadlessContainerHelper.isPlayerOwnedWindow(mc) || !samePort(mc)) {
                if (hasPendingTransfer()) throw new ClickReceipts.Hold("产线操作未决时窗口已变化 @" + activePortPos);
                failureReason = "产线窗口已关闭或端口已更换 @" + activePortPos;
                return Status.FAILED;
            }
        }
        switch (phase) {
            case INIT: {
                if (!run.loadedOnce && !run.outputBoxesChecked && AdjacentOutput.inputProxy(run)) {
                    if (adjacentOutput == null) adjacentOutput = new AdjacentOutput();
                    Status status = adjacentOutput.prepare(mc, run);
                    if (status == Status.FAILED) failureReason = adjacentOutput.failure;
                    if (status != Status.DONE) return status;
                    adjacentOutput = null;
                }
                visitCollected = 0;
                unitsFedThisVisit = 0;
                sawFullInputPort = false;
                lastFullInputPortPos = null;
                didTopUpThisVisit = false;

                if (checksBeforeDirectLoad()) {
                    checkingOutputs = true;
                    if (!prepareOutputPorts(mc)) return Status.FAILED;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                if (mode == Mode.LOAD_ONLY) {
                    if (line.mode == ProductionLine.Mode.PASSIVE) {
                        // 被动产线（PASSIVE）无需任何输入投料 -> 立即启动自适应收获追踪器！
                        initHarvestTracker(mc);
                        run.loadedOnce = true;
                        GtnhRtsMod.LOG.info("[ProdLine] Armed PASSIVE harvest '{}' for {}x {}",
                                line.name, stage.expectedOutputCount, harvestItem().displayName);
                        return Status.DONE;
                    }
                    if (!buildFeedQueue(mc)) return Status.FAILED;
                    if (needsOutputBaseline()) {
                        checkingOutputs = true;
                        if (!prepareOutputPorts(mc)) return Status.FAILED;
                        phase = Phase.HARVEST_NEXT_PORT;
                        return Status.RUNNING;
                    }
                    if (feedQueue.isEmpty()) {
                        initHarvestTracker(mc);
                        run.loadedOnce = true;
                        return Status.DONE;
                    }
                    feedPortIdx = 0;
                    phase = Phase.FEED_NEXT_PORT;
                    return Status.RUNNING;
                }

                if ((run.usesExternalOutput() || line.mode == ProductionLine.Mode.BLACK_BOX)
                        && baseline().isEmpty()) {
                    failureReason = RtsI18n.zhEn("缺少投料前的输出箱记录，请核对成品 · ",
                            "Missing pre-load output count. Check the output port · ") + line.name;
                    return Status.FAILED;
                }
                // Mode.COLLECT_OR_TOPUP：优先排列 AE2 端口（0 走位），再按最近邻排列实体输出端口！
                if (!prepareOutputPorts(mc)) return Status.FAILED;

                // 第 2 级 FindIt 静默探测：若追踪器处于 FINDIT_PROBE 模式且手上没有待补投的输入物料，
                // 先发送单次 FindIt 脉冲查询，仅当我们的 OUTPUT_PORT 高亮响应时才走过去开箱！
                if (!run.hasRemainingInputsToLoad() && stage.recipe.extraOutputs.isEmpty()
                        && run.harvestTracker != null
                        && run.harvestTracker.getTier() == AdaptiveHarvestTracker.Tier.FINDIT_PROBE
                        && !harvestItem().isFluid()) {
                    ItemStack probeStack = ItemKeyAdapter.toStack(harvestItem());
                    if (probeStack != null) {
                        FindItBridge.clearHighlightedPositions();
                        if (FindItBridge.requestFindItem(probeStack)) {
                            findItWaitTicks = 0;
                            phase = Phase.HARVEST_FINDIT_WAIT;
                            return Status.RUNNING;
                        }
                    }
                }

                harvestPortIdx = 0;
                phase = Phase.HARVEST_NEXT_PORT;
                return Status.RUNNING;
            }

            // ======================== 向输入端口投料 ========================

            case FEED_NEXT_PORT: {
                if (feedPortIdx >= feedQueue.size()) {
                    Status feedDoneStatus = onFeedComplete(mc);
                    if (feedDoneStatus != Status.DONE) {
                        return feedDoneStatus;
                    }
                    return mode == Mode.COLLECT_OR_TOPUP ? finishHarvestAfterOptionalTopUp(mc) : Status.DONE;
                }
                Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry = feedQueue.get(feedPortIdx);
                if (!furnaceChecked && run.usesExternalInput() && run.assignedStation.blast != null) {
                    if (furnaceCheck == null) furnaceCheck = new BlastFurnaceCheck(run, run.assignedStation, false);
                    Status status = furnaceCheck.tick(mc);
                    if (status == Status.FAILED) failureReason = furnaceCheck.failure();
                    if (status != Status.DONE) return status;
                    furnaceCheck = null;
                    furnaceChecked = true;
                    return Status.RUNNING;
                }
                activePortPos = entry.getKey();
                if (run.autoFeed != null && !run.autoFeed.connected(mc.theWorld))
                    return directInstead("未再检测到进料连接");
                activePortIsAe2 = ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(activePortPos);
                if (activePortIsAe2) {
                    failureReason = "INPUT_PORT cannot be virtual AE2 terminal on line '" + line.name + "'";
                    return Status.FAILED;
                }
                if (line.inputPorts.stream().anyMatch(p -> p.pos.equals(activePortPos) && p.tank))
                    return feedTank(mc, entry.getValue());
                BlockPos3 portHint = resolveNextFeedHint(feedPortIdx);
                activeWalk = WalkAndOpenAction.storage(activePortPos,
                        line.name + RtsI18n.zhEn(" 输入口", " Input Port"), portHint);
                feedSettleTicks = 0;
                phase = Phase.FEED_WALK_AND_OPEN;
                return Status.RUNNING;
            }

            case FEED_WALK_AND_OPEN: {
                Status st = activeWalk.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = activeWalk.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    bindPort(mc);
                    phase = Phase.FEED_PUT_ITEMS;
                }
                return Status.RUNNING;
            }

            case FEED_PUT_ITEMS: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null || (pendingMove != null && open != pendingMove.window())) {
                    failureReason = "Input port container closed unexpectedly @" + activePortPos;
                    return Status.FAILED;
                }
                if (!moveSettled(mc, open)) return failureReason.isEmpty() ? Status.RUNNING : Status.FAILED;
                if (pendingMove != null) {
                    int amount = confirmMove(mc, open, true);
                    if (amount > 0) confirmFeed(amount);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, null, te);
                List<Slot> dstSlots = !slots.storageSlots.isEmpty() ? slots.storageSlots : slots.machineInputSlots;
                if (run.autoFeed != null && run.autoFeed.feeder.sourceSlot() >= 0)
                    dstSlots = dstSlots.stream().filter(s -> s.getSlotIndex() == run.autoFeed.feeder.sourceSlot()).toList();
                if (dstSlots.isEmpty()) {
                    failureReason = "Input port @" + activePortPos + " has no accessible inventory slots";
                    phase = Phase.FEED_CLOSE;
                    return Status.RUNNING;
                }

                Map<ItemKey, Integer> portNeeds = feedQueue.get(feedPortIdx).getValue();
                if (run.autoFeed != null && run.autoFeed.firstDelivery()) {
                    var key = run.autoFeed.material;
                    int ready = Math.min(portNeeds.getOrDefault(key, 0), countInOutputSlots(dstSlots, key));
                    if (ready > 0) {
                        portNeeds.merge(key, -ready, Integer::sum);
                        recordAvailable(key, ready);
                    }
                }
                boolean movedAny = false;
                Iterable<Map.Entry<ItemKey, Integer>> order = run.usesMachineIo()
                        ? ProductionLineRecipeBridge.LineExecutionPolicy.feedOrder(portNeeds, stage.consumedInputs)
                        : portNeeds.entrySet();
                for (Map.Entry<ItemKey, Integer> req : order) {
                    int need = req.getValue();
                    if (need <= 0) continue;
                    ItemKey key = req.getKey();
                    var carrier = key.isFluid() ? fluidFeed(slots.playerSlots, key, need, reserved) : null;
                    if (key.isFluid() && carrier == null) continue;
                    Slot src = carrier != null ? carrier.slot() : findMatchingPlayerSlot(slots.playerSlots, key);
                    if (src == null || !src.getHasStack()) continue;
                    ItemStack st = src.getStack();
                    int perCellMb = carrier != null ? carrier.volume() : 1;
                    int itemCountToMove = carrier != null ? carrier.count() : Math.min(ProductionInventory.usable(st), need);
                    Slot dst = findDestinationSlot(dstSlots, st, run.usesMachineIo() ? itemCountToMove : 1);
                    if (dst == null) {
                        sawFullInputPort = true;
                        lastFullInputPortPos = activePortPos;
                        run.fullInput(key, activePortPos);
                        GtnhRtsMod.LOG.warn("[ProdLine] Input port @{} full while feeding {}x {}",
                                activePortPos, itemCountToMove, key.displayName);
                        continue;
                    }
                    int actualMove = Math.min(itemCountToMove, freeSpace(dst, st));
                    String mismatch = run.smeltingMismatch(st);
                    if (mismatch != null) {
                        failureReason = mismatch;
                        phase = Phase.FEED_CLOSE;
                        return Status.RUNNING;
                    }
                    if (!src.canTakeStack(mc.thePlayer)) continue;
                    beginMove(mc, open, te, key, st, actualMove, perCellMb, slots.playerSlots, dstSlots);
                    balance.trackSplit(src, dst);
                    clicker.enqueueDeposit(open, src, dst, actualMove);
                    dispatchPortClick(mc, open);
                    movedAny = true;
                    feedSettleTicks = 0;
                    break;
                }
                if (!movedAny) {
                    feedSettleTicks++;
                    if (feedSettleTicks >= 2) {
                        phase = Phase.FEED_CLOSE;
                    }
                }
                return Status.RUNNING;
            }

            case FEED_CLOSE: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    StationRegistry.get().recordOpenStorageContainer(activePortPos, open);
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                if (!failureReason.isEmpty()) return Status.FAILED;
                feedPortIdx++;
                phase = Phase.FEED_NEXT_PORT;
                return Status.RUNNING;
            }

            // ======================== 从输出端口收获 ========================

            case HARVEST_FINDIT_WAIT: {
                findItWaitTicks++;
                if (findItWaitTicks < 8) {
                    return Status.RUNNING;
                }
                List<BlockPos3> hits = FindItBridge.getHighlightedPositions();
                boolean matchedPort = false;
                for (ProductionLine.PortBinding pb : harvestPorts) {
                    if (!pb.isAe2() && hits.contains(pb.pos)) {
                        matchedPort = true;
                        break;
                    }
                }
                if (!matchedPort) {
                    // FindIt 确认输出端口内目标产物为 0 -> 省去一次白跑开箱！
                    if (run.harvestTracker != null) {
                        run.harvestTracker.recordEmptyProbe();
                    }
                    GtnhRtsMod.LOG.debug("[ProdLine] Tier-2 FindIt probe miss for '{}' ({}) -> skipping chest open",
                            line.name, harvestItem().displayName);
                    return Status.DONE;
                }
                GtnhRtsMod.LOG.info("[ProdLine] Tier-2 FindIt probe HIT for '{}' -> walking to harvest {}!",
                        line.name, harvestItem().displayName);
                harvestPortIdx = 0;
                phase = Phase.HARVEST_NEXT_PORT;
                return Status.RUNNING;
            }

            case HARVEST_NEXT_PORT: {
                if (checkingOutputs && harvestPortIdx >= harvestPorts.size()) {
                    if (baseline().isEmpty()) {
                        failureReason = RtsI18n.zhEn("出料口未返回库存，开一次出料箱或储罐后继续 · ",
                                "No output inventory received. Open the output chest or tank once, then resume · ") + line.name;
                        return Status.FAILED;
                    }
                    if (nextOutput(mc)) return Status.RUNNING;
                    checkingOutputs = false;
                    if (checksBeforeDirectLoad()) return Status.DONE;
                    // 黑盒产线需在真正投料后才启动计时，避免快速产物被记作旧库存。
                    if (run.usesMachineIo()) run.loadedOnce = true;
                    activePortPos = null;
                    phase = Phase.FEED_NEXT_PORT;
                    return Status.RUNNING;
                }
                if (!checkingOutputs && (remainingToHarvest() == 0 || run.outputBlockedByInventory || harvestPortIdx >= harvestPorts.size())) {
                    if (nextOutput(mc)) return Status.RUNNING;
                    return finishHarvestVisit(mc);
                }
                ProductionLine.PortBinding pb = harvestPorts.get(harvestPortIdx);
                if (!access.isLinePortPermitted(line, pb.pos)
                        || (line.mode != ProductionLine.Mode.PASSIVE && !checkingOutputs
                        && !baseline().containsKey(pb.pos))) {
                    harvestPortIdx++;
                    return Status.RUNNING;
                }
                activePortPos = pb.pos;
                if (pb.tank) return harvestTank(mc);
                meWindowTicks = 0;
                meListing.reset();
                meCache.reset();
                ae2LastInvCount = -1;
                activePortIsAe2 = pb.isAe2()
                        || ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(activePortPos);
                shadowReconciledThisOpen = false;
                windowAllowance = -1;
                harvestSettleTicks = 0;
                ae2RepoWaitTicks = 0;

                if (activePortIsAe2) {
                    activeWalk = null;
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    int remNeed = Math.max(1, stage.expectedOutputCount - run.collectedOutput);
                    // 当目标物品不在背包中时，PASSIVE 单组固体 AE2 无线拉取走零 GUI 的 PickBlock 极速通道
                    if (line.mode == ProductionLine.Mode.PASSIVE
                            && !harvestItem().isFluid()
                            && countTargetInPlayerInv(mc) <= 0
                            && remNeed == Math.max(1, ProductionPlanner.estimateMaxStackSize(harvestItem()))
                            && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)
                            && UnifiedStorageBridge.isAe2PickBlockSupported()) {
                        ItemStack proto = ItemKeyAdapter.toStack(harvestItem());
                        if (proto != null && proto.getItem() != null) {
                            activeAe2Pick = new Ae2PickBlockFetchAction(harvestItem(), proto);
                            phase = Phase.HARVEST_AE2_PICK_FAST;
                            return Status.RUNNING;
                        }
                    }
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    ae2RepoWaitTicks = 0;
                    ae2CooldownTicks = 2;
                    ae2LastInvCount = -1;
                    ae2StallTicks = 0;
                    phase = Phase.HARVEST_WIRELESS_OPEN;
                    return Status.RUNNING;
                }

                // 远端木桶可能尚未加载。沿原路线开箱后再验归属，也不能把替换它的抽屉当成本单输出。
                var original = run.baselineOutputHosts.get(activePortPos);
                TileEntity te = original != null && original.barrel() != null ? null : portTile(mc);
                if (te != null && StorageDrawerBridge.isStorageDrawer(te)) {
                    // 从储物抽屉（Storage Drawer）执行零 GUI 左键直取收获！
                    Map<ItemKey, Integer> liveContents = StorageDrawerBridge.readContents(te);
                    if (checkingOutputs) {
                        saveBaseline(mc, countMatching(liveContents, harvestItem()));
                        harvestPortIdx++;
                        return Status.RUNNING;
                    }
                    int liveCount = countMatching(liveContents, harvestItem());
                    reconcileShadowIfProxy(liveCount);
                    int baseline = baseline().getOrDefault(activePortPos, 0);
                    int remNeed = remainingToHarvest();
                    int clampable = ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                            line.mode, remNeed, liveCount, baseline);
                    if (clampable <= 0) {
                        harvestPortIdx++;
                        return Status.RUNNING;
                    }
                    activeWalk = null;
                    drawerAdjustments = drawerMisses = drawerCooldownTicks = 0;
                    var slot = StorageDrawerBridge.findMatchingSlot(te, harvestItem());
                    if (slot != null && !StorageFetchAction.withinDrawerReach(mc, activePortPos, te, slot.slotIndex, false))
                        StorageFetchAction.approachDrawer(mc, activePortPos, te, slot.slotIndex);
                    drawerPickup = null;
                    phase = Phase.HARVEST_WALK_AND_OPEN;
                    return Status.RUNNING;
                }

                if (outputRead.storage(activePortPos)) return Status.RUNNING;
                int seen = outputRead.balance(mc, harvestItem(), checkingOutputs);
                outputRead.reset();
                if (checkingOutputs && (seen >= 0 || te == null)) {
                    if (te != null) saveBaseline(mc, seen);
                    harvestPortIdx++;
                    return Status.RUNNING;
                }
                if (seen >= 0 && ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                        line.mode, remainingToHarvest(), seen, baseline().getOrDefault(activePortPos, 0)) == 0) {
                    harvestPortIdx++;
                    return Status.RUNNING;
                }
                BlockPos3 portHint = resolveNextHarvestHint(harvestPortIdx);
                activeWalk = WalkAndOpenAction.storage(activePortPos,
                        line.name + RtsI18n.zhEn(" 输出口", " Output Port"), portHint);
                if (checkingOutputs) activeWalk.requireReachableStand();
                phase = Phase.HARVEST_WALK_AND_OPEN;
                return Status.RUNNING;
            }

            case HARVEST_AE2_PICK_FAST: {
                if (activeAe2Pick == null) {
                    phase = Phase.HARVEST_WIRELESS_OPEN;
                    return Status.RUNNING;
                }
                Status ps = activeAe2Pick.tick(mc);
                if (ps == Status.DONE) {
                    int received = activeAe2Pick.receivedCount();
                    activeAe2Pick = null;
                    recordCollected(received);
                    if (remainingToHarvest() == 0) {
                        if (nextOutput(mc)) return Status.RUNNING;
                        return finishHarvestVisit(mc);
                    }
                    // 若单次拉取仅拿到半组且仍需更多数量，继续打开无线终端提取剩余部分
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    ae2RepoWaitTicks = 0;
                    ae2CooldownTicks = 2;
                    ae2LastInvCount = -1;
                    ae2StallTicks = 0;
                    phase = Phase.HARVEST_WIRELESS_OPEN;
                    return Status.RUNNING;
                }
                if (ps == Status.FAILED) {
                    if (activeAe2Pick.pendingTransfer()) throw new ClickReceipts.Hold("产线无线直拉尚未核对，请检查背包");
                    activeAe2Pick = null;
                    // 回退为直接打开 AE2 无线终端界面提取（例如背包已有部分同种物品或需核对终端库存列表时）
                    wirelessWaitTicks = 0;
                    wirelessRetries = 0;
                    ae2RepoWaitTicks = 0;
                    ae2CooldownTicks = 2;
                    ae2LastInvCount = -1;
                    ae2StallTicks = 0;
                    phase = Phase.HARVEST_WIRELESS_OPEN;
                    return Status.RUNNING;
                }
                return Status.RUNNING;
            }

            case HARVEST_WIRELESS_OPEN: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                    bindPort(mc);
                    ae2RepoWaitTicks = 0;
                    ae2CooldownTicks = 2;
                    phase = Phase.HARVEST_TAKE_ITEMS;
                    return Status.RUNNING;
                }
                if (wirelessWaitTicks > 0) {
                    wirelessWaitTicks--;
                    return Status.RUNNING;
                }
                if (wirelessRetries >= 6) {
                    HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                int res = UnifiedStorageBridge.tryOpenPlayerWirelessTerminal(mc);
                if (res == UnifiedStorageBridge.WIRELESS_WAIT_SYNC) return Status.RUNNING;
                if (res < 0) {
                    failureReason = "Missing linked AE2 Wireless Terminal in inventory for line '" + line.name + "'";
                    return Status.FAILED;
                }
                if (res > 0) {
                    HeadlessContainerHelper.markAutoContainerOpenRequested();
                }
                wirelessRetries++;
                wirelessWaitTicks = (res == 0) ? 3 : 12;
                return Status.RUNNING;
            }

            case HARVEST_WALK_AND_OPEN: {
                if (activeWalk == null) {
                    var te = portTile(mc);
                    var slot = te == null ? null : StorageDrawerBridge.findMatchingSlot(te, harvestItem());
                    if (slot == null || StorageFetchAction.withinDrawerReach(mc, activePortPos, te,
                            slot.slotIndex, drawerAdjustments > 0)) {
                        NavigationEngine.get().cancel();
                        phase = Phase.HARVEST_FROM_DRAWER;
                        return Status.RUNNING;
                    }
                    if (NavigationEngine.get().isBusy()) return Status.RUNNING;
                    if (drawerAdjustments++ == 0) {
                        StorageFetchAction.approachDrawer(mc, activePortPos, te, slot.slotIndex);
                    } else if (harvestPortIdx + 1 < harvestPorts.size() || visitCollected > 0) {
                        harvestPortIdx++;
                        phase = Phase.HARVEST_NEXT_PORT;
                    } else {
                        failureReason = "无法到达产线抽屉正面 @" + activePortPos + " " + NavigationEngine.get().getLastFailureReason();
                        return Status.FAILED;
                    }
                    return Status.RUNNING;
                }
                Status st = activeWalk.tick(mc);
                if (st == Status.FAILED) {
                    if (activeWalk.failedBeforeOpen() && (harvestPortIdx + 1 < harvestPorts.size()
                            || checkingOutputs || visitCollected > 0)) {
                        com.gtnhrts.FailureLog.event("输出口不可达，改查本产线其他输出口 " + activeWalk.getFailureReason());
                        harvestPortIdx++;
                        phase = Phase.HARVEST_NEXT_PORT;
                        return Status.RUNNING;
                    }
                    failureReason = activeWalk.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    bindPort(mc);
                    phase = Phase.HARVEST_TAKE_ITEMS;
                }
                return Status.RUNNING;
            }

            case HARVEST_FROM_DRAWER: {
                if (drawerCooldownTicks > 0) {
                    drawerCooldownTicks--;
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
                if (drawerPickup != null && (drawerHost != te || drawerHost.isInvalid() || transferLink != mc.getNetHandler()))
                    throw new ClickReceipts.Hold("产线抽屉或连接已更换，请核对收货");
                StorageDrawerBridge.SlotMatch match = StorageDrawerBridge.findMatchingSlot(te, harvestItem());
                int nowInv = countTargetInPlayerInv(mc);
                if (drawerPickup != null) {
                    var result = drawerPickup.check(mc, te, nowInv, match);
                    if (result == StorageFetchAction.DrawerReceipt.APPROACH && match != null) {
                        drawerPickup.approachingFront();
                        StorageFetchAction.approachDrawer(mc, activePortPos, te, match.slotIndex);
                        return Status.RUNNING;
                    }
                    if (result == StorageFetchAction.DrawerReceipt.WAIT) return Status.RUNNING;
                    if (drawerPickup.approaching()) NavigationEngine.get().cancel();
                    if (result == StorageFetchAction.DrawerReceipt.UNCERTAIN)
                        throw new ClickReceipts.Hold("产线抽屉未能确认收货，请检查背包 @" + activePortPos);
                    if (result == StorageFetchAction.DrawerReceipt.UNCHANGED) {
                        // 服务端已同步且两边未变。释放原回执，再按本轮真实缺口重选子格。
                        drawerPickup = null;
                        StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, activePortPos);
                        if (++drawerMisses <= 1) return Status.RUNNING;
                        if (harvestPortIdx + 1 < harvestPorts.size() || visitCollected > 0) {
                            harvestPortIdx++;
                            phase = Phase.HARVEST_NEXT_PORT;
                            return Status.RUNNING;
                        }
                        failureReason = "重新点击后产线抽屉和背包均无变化 " + harvestItem().displayName + " @" + activePortPos;
                        return Status.FAILED;
                    }
                    if (result != StorageFetchAction.DrawerReceipt.RECEIVED) return Status.RUNNING;
                    drawerMisses = 0;
                    recordCollected(nowInv - drawerPickup.inventoryBefore);
                    drawerPickup = null;
                    StationRegistry.get().refreshClientSyncedStorageAt(mc.theWorld, activePortPos);
                    if (drawerHand != null && (!drawerHand.empty(mc) || remainingToHarvest() <= 0)) {
                        releaseDrawerHand = true;
                        return Status.RUNNING;
                    }
                }
                if (remainingToHarvest() <= 0) {
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                if (match == null || match.storedCount <= 0) {
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                int remNeed = remainingToHarvest();
                int baseline = baseline().getOrDefault(activePortPos, 0);
                boolean isFluidOut = harvestItem().isFluid();
                int perCellMb = isFluidOut ? resolveFluidPerContainerMb(match.prototype) : 1;
                int liveUnits = (int) Math.min(Integer.MAX_VALUE, (long) match.storedCount * perCellMb);
                int clampedUnits = ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                        line.mode, remNeed, liveUnits, baseline);
                if (clampedUnits <= 0) {
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                int count = Math.max(1, match.prototype.getMaxStackSize());
                if ((line.mode != ProductionLine.Mode.PASSIVE && clampedUnits < perCellMb)
                        || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, match.prototype)) {
                    throw new ClickReceipts.Hold("产线抽屉无法安全分离余量或需要防护 @" + activePortPos);
                }
                boolean takeStack = (long) count * perCellMb <= clampedUnits && ProductionInventory.freeSlots(mc) > 0;
                if (!takeStack && ProductionInventory.freeSlots(mc) == 0
                        && !hasMergeSpace(mc, match.prototype)) {
                    run.outputBlockedByInventory = true;
                    return finishHarvestAfterOptionalTopUp(mc);
                }
                drawerHost = te;
                transferLink = mc.getNetHandler();
                drawerPickup = StorageFetchAction.DrawerWithdrawal.begin(mc, te, harvestItem(), nowInv, match,
                        takeStack ? count : 1, perCellMb, true);
                if (drawerPickup == null) {
                    failureReason = "抽屉余量已变化 @" + activePortPos;
                    return Status.FAILED;
                }
                var click = StorageDrawerBridge.sendTakeClick(mc, activePortPos, te, match.slotIndex, takeStack);
                if (click != StorageDrawerBridge.TakeResult.SENT) {
                    if (click == StorageDrawerBridge.TakeResult.UNKNOWN)
                        throw new ClickReceipts.Hold(click.reason() + " @" + activePortPos);
                    drawerPickup = null;
                    if (click == StorageDrawerBridge.TakeResult.NO_HAND && drawerHand == null
                            && com.gtnhrts.compat.FunctionalDrawer.isDrawer(te)) {
                        drawerHand = DrawerHand.borrow(mc, match.prototype);
                        if (drawerHand != null) return Status.RUNNING;
                    }
                    failureReason = click.reason() + " @" + activePortPos;
                    return Status.FAILED;
                }
                drawerCooldownTicks = 3;
                return Status.RUNNING;
            }

            case HARVEST_TAKE_ITEMS: {
                if (!sameOutputChest(mc)) {
                    failureReason = RtsI18n.zhEn("输出箱已拆分或合并，请核对已有成品 · ",
                            "Output chest changed. Check existing items · ") + activePortPos;
                    return Status.FAILED;
                }
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if ((activePortIsAe2 || ae2LastInvCount >= 0 || UnifiedStorageBridge.isAe2MonitorableContainer(open))
                        && !meCache.matches(mc, open, activePortPos)) {
                    StationRegistry.get().invalidateAe2Snapshot(activePortPos);
                    if (ae2LastInvCount >= 0) throw new ClickReceipts.Hold("产线取货的 ME 窗口已变化，请核对背包");
                    failureReason = "产线输出终端已变化 @" + activePortPos;
                    return Status.FAILED;
                }
                if (ae2LastInvCount >= 0 && mc.thePlayer.inventory.getItemStack() != null) {
                    ItemStack held = mc.thePlayer.inventory.getItemStack();
                    if (meTransfer == null || meCursorCount > 0 && !clicker.hasQueuedOps())
                        throw new ClickReceipts.Hold("产线 ME 取货的光标物品不符，请核对");
                    if (!meTransfer.cursorReady(held)) {
                        if (++ae2StallTicks < Ae2SyncWindow.MAX_TICKS) return Status.RUNNING;
                        throw new ClickReceipts.Hold("产线 ME 只收到部分光标物品，请核对");
                    }
                    meCursorCount = held.stackSize;
                }
                if (pendingMove != null && pendingMove.window() != open) {
                    failureReason = RtsI18n.zhEn("取货时输出箱已关闭 · ", "Output closed during collection · ") + activePortPos;
                    return Status.FAILED;
                }
                if (open == null) {
                    if (checkingOutputs) {
                        failureReason = RtsI18n.zhEn("核对时输出箱已关闭 · ", "Output closed during check · ") + activePortPos;
                        return Status.FAILED;
                    }
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                if (!moveSettled(mc, open)) return failureReason.isEmpty() ? Status.RUNNING : Status.FAILED;
                if (pendingMove != null) {
                    int received = confirmMove(mc, open, false);
                    if (received > 0) confirmHarvest(received);
                    return Status.RUNNING;
                }

                // AE2 无线终端 / 有线 ME 终端输出端口
                if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                    if (ae2CooldownTicks > 0) {
                        ae2CooldownTicks--;
                        return Status.RUNNING;
                    }
                    var snapshot = UnifiedStorageBridge.readAe2Snapshot(mc, open);
                    if (ae2LastInvCount >= 0) {
                        int gain = countExactInBag(mc, meSample) - ae2LastInvCount;
                        boolean fresh = snapshot.available()
                                && Ae2WindowCache.canPublish(meBeforeRevision, snapshot.inventoryRevision());
                        if (gain < 0 || gain > meMaxGain)
                            throw new ClickReceipts.Hold("产线 ME 取货数量不符，停止后续提取");
                        if (!fresh || gain == 0 || meTransfer != null && meTransfer.cursor()
                                && (meCursorCount == 0 || gain != meCursorCount)) {
                            if (++ae2StallTicks < Ae2SyncWindow.MAX_TICKS) return Status.RUNNING;
                            throw new ClickReceipts.Hold("产线 ME 取货未确认，请核对网络和背包");
                        }
                        int unit = harvestItem().isFluid() ? resolveFluidPerContainerMb(meSample) : 1;
                        recordCollected((int) Math.min(Integer.MAX_VALUE, (long) gain * unit));
                        ae2LastInvCount = -1;
                        meTransfer = null;
                        meSample = null;
                    }
                    if (!checkingOutputs && remainingToHarvest() == 0) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    if (!meListing.ready(++meWindowTicks, open, snapshot)) {
                        if (++ae2RepoWaitTicks < Ae2SyncWindow.MAX_TICKS) return Status.RUNNING;
                        StationRegistry.get().invalidateAe2Snapshot(activePortPos);
                        failureReason = "未能同步产线 ME 输出库存 @" + activePortPos;
                        return Status.FAILED;
                    }
                    var aeEntries = snapshot.entries();
                    int remNeed = remainingToHarvest();
                    ItemKey target = harvestItem();
                    int liveUnits = 0;
                    UnifiedStorageBridge.StoredEntry match = null;
                    for (var entry : aeEntries) {
                        if (entry.count <= 0 || entry.template == null || !ItemKeyAdapter.stackMatches(entry.template, target))
                            continue;
                        if (target.isFluid() && !ItemKeyAdapter.canSupplyMachineFluid(entry.template)) continue;
                        int unit = target.isFluid() ? resolveFluidPerContainerMb(entry.template) : 1;
                        liveUnits = (int) Math.min(Integer.MAX_VALUE, liveUnits + (long) entry.count * unit);
                        if (match == null || target.isFluid() && unit < resolveFluidPerContainerMb(match.template))
                            match = entry;
                    }
                    if (checkingOutputs) {
                        saveBaseline(mc, liveUnits);
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    if (!shadowReconciledThisOpen) {
                        shadowReconciledThisOpen = true;
                        reconcileShadowIfProxy(liveUnits);
                    }
                    if (match == null) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    int perCellMb = target.isFluid() ? resolveFluidPerContainerMb(match.template) : 1;
                    if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, match.template))
                        throw new ClickReceipts.Hold("收取产线 ME 产物需要防护装备");
                    int baseline = baseline().getOrDefault(activePortPos, 0);
                    int clampedNeed = ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                            line.mode, remNeed, liveUnits, baseline);
                    if (clampedNeed <= 0) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    if (line.mode != ProductionLine.Mode.PASSIVE && perCellMb > clampedNeed) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    int maxStack = Math.max(1, match.template.getMaxStackSize());
                    boolean takeStack = match.count >= maxStack && (long) perCellMb * maxStack <= clampedNeed
                            && ProductionInventory.freeSlots(mc) > 0;
                    if (!takeStack && GuiClickDriver.cursorDestination(open, match.template) == null) {
                        run.outputBlockedByInventory = true;
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    ItemStack matchTemplate = match.template.copy();
                    int before = countExactInBag(mc, matchTemplate);
                    meTransfer = UnifiedStorageBridge.requestAe2Items(mc, open, target, takeStack, clampedNeed,
                            s -> s.isItemEqual(matchTemplate) && ItemStack.areItemStackTagsEqual(s, matchTemplate),
                            StorageFetchAction.MAX_WITHDRAW_PACKETS_PER_VISIT, true);
                    if (meTransfer != null) {
                        ae2LastInvCount = before;
                        meSample = matchTemplate;
                        meBeforeRevision = snapshot.inventoryRevision();
                        meMaxGain = meTransfer.maxItems();
                        meCursorCount = 0;
                        meCache.withdrawing(activePortPos, snapshot, meTransfer);
                        ae2StallTicks = 0;
                        ae2CooldownTicks = meTransfer.cursor() && !target.isFluid() ? 0 : 4;
                        ae2RepoWaitTicks = 0;
                    } else {
                        phase = Phase.HARVEST_CLOSE;
                    }
                    return Status.RUNNING;
                }

                // 普通箱子 / 更多箱子 / 木桶 / 缓冲器输出端口
                TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, null, te);
                List<Slot> srcSlots = !slots.storageSlots.isEmpty() ? slots.storageSlots : slots.machineOutputSlots;

                if (checkingOutputs && srcSlots.isEmpty()) {
                    failureReason = RtsI18n.zhEn("输出箱没有可读槽位 · ", "No readable output slots · ") + activePortPos;
                    return Status.FAILED;
                }
                boolean syncing = checkingOutputs && (harvestSettleTicks < 2
                        || HeadlessContainerHelper.isAsyncSlotSyncPending(open, harvestSettleTicks + 1));
                if (syncing || (checkingOutputs || portHost.barrel() != null) && ChestWindowSync.waiting(open)) {
                    if (++harvestSettleTicks < 80) return Status.RUNNING;
                    failureReason = "产线输出箱尚未同步 @" + activePortPos;
                    return Status.FAILED;
                }
                if (checkingOutputs) {
                    saveBaseline(mc, countInOutputSlots(srcSlots, harvestItem()));
                    phase = Phase.HARVEST_CLOSE;
                    return Status.RUNNING;
                }
                int liveInPort = countInOutputSlots(srcSlots, harvestItem());
                // 取走箱内成品前，先用真实库存覆写影子状态并自动校准 speedFactor 速率因子！
                if (!shadowReconciledThisOpen) {
                    shadowReconciledThisOpen = true;
                    reconcileShadowIfProxy(liveInPort);
                }

                ItemKey target = harvestItem();
                int remNeed = remainingToHarvest();
                int baseline = baseline().getOrDefault(activePortPos, 0);
                int clampedNeed = ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                        line.mode, remNeed, liveInPort, baseline);
                // 恢复时最后一件可能还在管道中。只在首笔点击前等新货，已取过的窗口不追加额度。
                if (mode == Mode.RECOVER_OUTPUT && portHost.barrel() != null && windowAllowance < 0
                        && clampedNeed == 0 && remNeed > 0 && ++harvestSettleTicks < 30) return Status.RUNNING;
                if (windowAllowance < 0 && !target.isFluid() && baseline > 0) {
                    for (var slot : srcSlots) {
                        var sample = slot.getStack();
                        if (sample == null || !ItemKeyAdapter.stackMatches(sample, target)) continue;
                        if (sample.stackSize > sample.getMaxStackSize()) run.oversizedOutputs.add(activePortPos);
                        if (sample.stackSize > sample.getMaxStackSize()
                                && OutputPickup.waitForStack(clampedNeed, remNeed, sample.getMaxStackSize(), harvestSettleTicks)) {
                            harvestSettleTicks++;
                            return Status.RUNNING;
                        }
                        break;
                    }
                }
                if (windowAllowance < 0) windowAllowance = clampedNeed;
                clampedNeed = Math.min(clampedNeed, windowAllowance);
                boolean tookAny = false;
                if (clampedNeed > 0) {
                    for (Slot s : srcSlots) {
                        if (!s.getHasStack()) continue;
                        ItemStack st = s.getStack();
                        if (!ItemKeyAdapter.stackMatches(st, target)) continue;
                        if (!s.canTakeStack(mc.thePlayer) || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, st))
                            throw new ClickReceipts.Hold("产线收货槽不可取或缺少防护装备 @" + activePortPos);
                        Slot dst = findDestinationSlot(slots.playerSlots, st);
                        if (dst == null) {
                            run.outputBlockedByInventory = true;
                            GtnhRtsMod.LOG.info("[ProdLine] Player inventory full while harvesting from '{}' @{}",
                                    line.name, activePortPos);
                            break;
                        }
                        int dstSpace = freeSpace(dst, st);
                        int perCellMb = target.isFluid() ? resolveFluidPerContainerMb(st) : 1;
                        int takeItems;
                        if (target.isFluid()) {
                            int cellsNeeded = line.mode == ProductionLine.Mode.PASSIVE
                                    ? 1 + (clampedNeed - 1) / perCellMb : clampedNeed / perCellMb;
                            takeItems = Math.min(Math.min(st.stackSize, dstSpace), cellsNeeded);
                        } else {
                            takeItems = Math.min(Math.min(st.stackSize, dstSpace), clampedNeed);
                        }
                        takeItems = OutputPickup.amount(s, dst, takeItems);
                        if (takeItems < Math.min(st.stackSize, st.getMaxStackSize()) && s.isItemValid(st)
                                && !StorageAccessConfig.get().isAvailableForPort(activePortPos, true)) continue;
                        if (takeItems <= 0) continue;
                        beginMove(mc, open, te, target, st, takeItems, perCellMb, srcSlots, slots.playerSlots);
                        balance.trackSplit(s, dst);
                        OutputPickup.enqueue(clicker, open, s, dst, takeItems, false);
                        dispatchPortClick(mc, open);
                        tookAny = true;
                        harvestSettleTicks = 0;
                        GtnhRtsMod.LOG.info("[ProdLine] Harvesting {}x {} from '{}' OUTPUT_PORT@{}",
                                takeItems, target.displayName, line.name, activePortPos);
                        break;
                    }
                }
                if (!tookAny) {
                    harvestSettleTicks++;
                    if (harvestSettleTicks >= 2) {
                        phase = Phase.HARVEST_CLOSE;
                    }
                }
                return Status.RUNNING;
            }

            case HARVEST_CLOSE: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                        if (!meCache.matches(mc, open, activePortPos)) {
                            failureReason = "收货结束前 ME 终端发生变化";
                            return Status.FAILED;
                        }
                        if (!meCache.observe(mc, open, activePortPos)) return Status.RUNNING;
                    } else StationRegistry.get().recordOpenStorageContainer(activePortPos, open);
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                harvestPortIdx++;
                phase = Phase.HARVEST_NEXT_PORT;
                return Status.RUNNING;
            }

            case DONE_OR_FAIL:
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
        }
        return Status.RUNNING;
    }

    private static List<ProductionLine.PortBinding> orderOutputPortsNearestNeighbor(
            List<ProductionLine.PortBinding> ports, BlockPos3 startFeet) {
        if (ports == null || ports.size() <= 1) {
            return ports == null ? java.util.Collections.emptyList() : new ArrayList<>(ports);
        }
        List<ProductionLine.PortBinding> ordered = new ArrayList<>(ports.size());
        List<ProductionLine.PortBinding> physical = new ArrayList<>(ports.size());
        for (ProductionLine.PortBinding pb : ports) {
            if (pb == null) continue;
            if (pb.isAe2() || WorldStation.isZeroWalkVirtualStorage(pb.pos)) {
                ordered.add(pb);
            } else {
                physical.add(pb);
            }
        }
        if (physical.size() <= 1) {
            ordered.addAll(physical);
            return ordered;
        }
        List<BlockPos3> rawPositions = new ArrayList<>(physical.size());
        for (ProductionLine.PortBinding pb : physical) {
            rawPositions.add(pb.pos);
        }
        List<BlockPos3> sortedPos = ChestIndexAction.Routing.sortNearestNeighbor(rawPositions, startFeet);
        boolean[] used = new boolean[physical.size()];
        for (BlockPos3 sp : sortedPos) {
            for (int i = 0; i < physical.size(); i++) {
                if (!used[i] && sp.equals(physical.get(i).pos)) {
                    ordered.add(physical.get(i));
                    used[i] = true;
                }
            }
        }
        for (int i = 0; i < physical.size(); i++) {
            if (!used[i]) ordered.add(physical.get(i));
        }
        return ordered;
    }

    private BlockPos3 resolveNextFeedHint(int currentIdx) {
        for (int i = currentIdx + 1; i < feedQueue.size(); i++) {
            BlockPos3 p = feedQueue.get(i).getKey();
            if (p != null && !WorldStation.isZeroWalkVirtualStorage(p)) return p;
        }
        return nextTargetHint;
    }

    private BlockPos3 peekNextPhysicalHarvestPortPos(int fromIdx) {
        for (int i = fromIdx; i < harvestPorts.size(); i++) {
            ProductionLine.PortBinding pb = harvestPorts.get(i);
            if (pb != null && !pb.isAe2() && !WorldStation.isZeroWalkVirtualStorage(pb.pos)) {
                return pb.pos;
            }
        }
        if (!didTopUpThisVisit && run.hasRemainingInputsToLoad() && line.mode != ProductionLine.Mode.PASSIVE) {
            for (ProductionLine.PortBinding inPort : line.inputPorts) {
                if (inPort != null && !inPort.isAe2()) return inPort.pos;
            }
        }
        return null;
    }

    private BlockPos3 resolveNextHarvestHint(int currentIdx) {
        BlockPos3 nextPort = peekNextPhysicalHarvestPortPos(currentIdx + 1);
        if (nextPort == null && checksBeforeDirectLoad()) return run.assignedStation.pos;
        if (nextPort == null && checkingOutputs && !feedQueue.isEmpty()) return feedQueue.get(0).getKey();
        return nextPort != null ? nextPort : nextTargetHint;
    }

    private boolean prepareOutputPorts(Minecraft mc) {
        harvestPorts.clear();
        harvestPortIdx = 0;
        harvestPorts.addAll(orderOutputPortsNearestNeighbor(
                permittedOutputPorts(), InputOverrideHandler.getPlayerFeet(mc.thePlayer)));
        if (!harvestPorts.isEmpty()) return true;
        failureReason = line.name + RtsI18n.zhEn(" 没有匹配的输出口 · ", " has no output for ")
                + harvestItem().displayName;
        return false;
    }

    static boolean outputChestMatches(ActiveMachineRun run, BlockPos3 pos, BlockPos3 known, BlockPos3 live) {
        boolean recorded = run.baselineOutputSnapshot.containsKey(pos) || run.baselineChestPartners.containsKey(pos)
                || run.lineBaselines.values().stream().anyMatch(map -> map.containsKey(pos));
        return java.util.Objects.equals(known, live) && (!recorded || java.util.Objects.equals(run.baselineChestPartners.get(pos), live));
    }

    private void saveBaseline(Minecraft mc, int count) {
        if (!WorldStation.isZeroWalkVirtualStorage(activePortPos)) {
            var tile = portTile(mc);
            run.baselineOutputHosts.put(activePortPos, phase == Phase.HARVEST_TAKE_ITEMS ? portHost
                    : new ActiveMachineRun.OutputHost(tile, mc.getNetHandler(),
                    OpeningInventory.isBarrel(tile) ? OpeningInventory.capture(tile, activePortPos) : null));
        }
        baseline().put(activePortPos, count);
        run.baselineChestPartners.put(activePortPos, StorageAccessConfig.get().chestPartner(activePortPos));
        com.gtnhrts.FailureLog.event("投料前核对输出口 @" + activePortPos + " 原有=" + count
                + " " + harvestItem().displayName);
        GtnhRtsMod.LOG.info("[ProdLine] '{}' output @{} before feeding: {}x {}",
                line.name, activePortPos, count, harvestItem().displayName);
    }

    private TileEntity tankHost(Minecraft mc) {
        var tile = portTile(mc);
        if (tile == null || tile.isInvalid() || !UnifiedStorageBridge.isDisposalTank(mc.theWorld, activePortPos))
            throw new ClickReceipts.Hold("产线储罐已变化 @" + activePortPos);
        var previous = run.lineTankHosts.putIfAbsent(activePortPos, tile);
        if (previous != null && previous != tile) throw new ClickReceipts.Hold("产线储罐已更换，请核对液位 @" + activePortPos);
        return tile;
    }

    private WalkAndOpenAction tankWalk;
    private Container tankWindow;
    private int tankReadAttempts, lostTankFeeds;
    private String tankProblem;
    private final Map<ItemKey, java.util.Set<BlockPos3>> triedTanks = new LinkedHashMap<>();
    private final List<ItemStack> rejectedCarriers = new ArrayList<>();
    private ItemStack feedingCarrier;

    private void closeTankRead(Minecraft mc) {
        if (tankWindow != null && tankWindow == HeadlessContainerHelper.getOpenServerContainer(mc)
                && !HeadlessContainerHelper.isPlayerOwnedWindow(mc))
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        tankWindow = null;
        tankWalk = null;
        tankSyncTicks = 0;
    }

    // GT 的关窗空读数可能仅仅是客户端默认值。开窗同步后才选容器或登记开工前库存。
    // null 表示本轮仍在读取，连续两次超时才把未知交给调用方。
    private UnifiedStorageBridge.TankReading readPortTank(Minecraft mc, TileEntity tile) {
        boolean gt = UnifiedStorageBridge.isGtDigitalTank(tile);
        if (gt && tankWindow == null) {
            if (tankWalk == null) {
                if (HeadlessContainerHelper.getOpenServerContainer(mc) != null) return null;
                tankWalk = new WalkAndOpenAction(activePortPos, line.name);
                if (checkingOutputs) tankWalk.requireReachableStand();
                tankWalk.delegateWindowClosingToSession();
            }
            Status status = tankWalk.tick(mc);
            if (status == Status.RUNNING) return null;
            if (status == Status.DONE) tankWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (tankWindow == null) tankSyncTicks = 40;
        }
        tankSyncTicks++;
        if (gt && tankWindow != null && (tankWindow != HeadlessContainerHelper.getOpenServerContainer(mc)
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || !com.gtnhrts.compat.GtStorageTank.matchesWindow(tankWindow, tile))) {
            // 丢弃旧读窗，不关闭玩家接手的窗口。走未同步的有限重试和换口。
            tankWindow = null;
            tankSyncTicks = 40;
        }
        if (!gt || tankWindow != null && tankSyncTicks >= 5 && ChestWindowSync.received(tankWindow)) {
            var reading = UnifiedStorageBridge.readTank(tile);
            if (reading.known()) {
                tankSyncTicks = tankReadAttempts = 0;
                return reading;
            }
        }
        if (tankSyncTicks < 40) return null;
        closeTankRead(mc);
        if (++tankReadAttempts < 2) return null;
        tankReadAttempts = 0;
        return new UnifiedStorageBridge.TankReading(false, null);
    }

    private void deferTank(ItemKey key, int need, String reason) {
        var tried = triedTanks.computeIfAbsent(key, ignored -> new java.util.HashSet<>());
        tried.add(activePortPos);
        for (var port : line.inputsFor(key)) {
            if (!port.tank || tried.contains(port.pos)
                    || !StorageAccessConfig.get().isLinePortPermitted(line, port.pos)) continue;
            run.fullInput(key, activePortPos);
            feedQueue.add(Map.entry(port.pos, new LinkedHashMap<>(Map.of(key, need))));
            return;
        }
        tankProblem = line.name + " · " + key.displayName + RtsI18n.zhEn(" 还需 ", " needs ")
                + need + " L @" + activePortPos + " · " + reason;
    }

    private Status feedTank(Minecraft mc, Map<ItemKey,Integer> needs) {
        if (needs.values().stream().noneMatch(n -> n > 0)) {
            feedPortIdx++;
            return Status.RUNNING;
        }
        var tile = tankHost(mc);
        var reading = readPortTank(mc, tile);
        if (reading == null) return Status.RUNNING;
        var current = reading.contents();
        int capacity = UnifiedStorageBridge.safeTankCapacity(tile);
        int space = capacity - (current == null ? 0 : current.amount);
        if (run.autoFeed != null && run.autoFeed.firstDelivery() && current != null
                && run.autoFeed.material.matches(ItemKeyAdapter.fromFluid(current))) {
            var key = run.autoFeed.material;
            int ready = Math.min(current.amount, needs.getOrDefault(key, 0));
            if (ready > 0) {
                needs.merge(key, -ready, Integer::sum);
                recordAvailable(key, ready);
            }
        }
        for (var entry : needs.entrySet()) {
            int need = entry.getValue();
            if (need <= 0) continue;
            ItemKey key = entry.getKey();
            if (!key.isFluid()) throw new ClickReceipts.Hold("储罐只接受流体 @" + activePortPos);
            String name = key.getFluidName();
            boolean gt = tankWindow != null;
            boolean surface = gt && GtTankClick.tank(tankWindow, name, true) != null;
            var keep = new LinkedHashMap<>(reserved);
            FluidDisposeAction.TankFeed best = null;
            boolean found = false, available = false, mixed = false, rejected = false;
            int smallest = Integer.MAX_VALUE;
            for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                int free = ProductionInventory.availableInStack(stack, keep);
                var held = ItemKeyAdapter.getContainedFluid(stack);
                if (held == null || held.getFluid() == null || held.amount <= 0
                        || !name.equalsIgnoreCase(held.getFluid().getName())) continue;
                found = true;
                if (free <= 0) continue;
                available = true;
                if (current != null && !current.isFluidEqual(held)) { mixed = true; continue; }
                smallest = Math.min(smallest, held.amount);
                if (rejectedCarriers.stream().anyMatch(s -> s.isItemEqual(stack) && ItemStack.areItemStackTagsEqual(s, stack))) {
                    rejected = true;
                    continue;
                }
                var candidate = FluidDisposeAction.TankFeed.select(stack, gt, need, space, surface);
                if (candidate != null && (best == null || candidate.amount() > best.amount()
                        || candidate.amount() == best.amount() && held.amount < best.fluid().amount)) best = candidate;
            }
            if (best != null && reading.known() && capacity > 0) {
                tankItem = key;
                tankBefore = countPlayerUnits(mc, key);
                tankLimit = best.amount();
                feedingCarrier = best.source().copy();
                tankFeed = FluidDisposeAction.feed(line, activePortPos, tile, best, mc);
                if (gt) {
                    tankFeed.useOpenTank(tankWindow, mc);
                    tankWindow = null;
                    tankWalk = null;
                }
                return Status.RUNNING;
            }
            String reason;
            if (!reading.known()) reason = RtsI18n.zhEn("储罐液位未同步", "Tank level not synchronized");
            else if (!found) reason = RtsI18n.zhEn("背包缺少这种流体", "Fluid missing from inventory");
            else if (!available) reason = RtsI18n.zhEn("容器已预留或不可用", "Containers reserved or unavailable");
            else if (mixed && smallest == Integer.MAX_VALUE)
                reason = RtsI18n.zhEn("罐中已有其他流体", "Tank contains a different fluid");
            else if (capacity <= 0) reason = RtsI18n.zhEn("请检查销毁开关和实际容量", "Check void mode and physical capacity");
            else if (space <= 0) {
                sawFullInputPort = true;
                lastFullInputPortPos = activePortPos;
                reason = RtsI18n.zhEn("输入罐已满", "Input tank full");
            }
            else if (rejected) reason = RtsI18n.zhEn("容器或输入槽未接受投液", "Container or input slot did not transfer fluid");
            else if (smallest > space && space <= need)
                reason = RtsI18n.zhEn("剩余容量不足整只倒入，仅余 ", "Not enough room for a whole container, free ") + space + " L";
            else reason = RtsI18n.zhEn("没有可按缺口倒入的容器，最小装量 ", "No suitable container within quota, smallest charge ")
                        + smallest + " L";
            deferTank(key, need, reason);
            // 仅移出本次访问的该端口。订单缺口只在确认实收后扣减。
            entry.setValue(0);
        }
        closeTankRead(mc);
        rejectedCarriers.clear();
        feedPortIdx++;
        return Status.RUNNING;
    }

    private Status harvestTank(Minecraft mc) {
        var tile = tankHost(mc);
        var key = harvestItem();
        if (!key.isFluid()) throw new ClickReceipts.Hold("储罐没有可收取的物品");
        int live = -1;
        if (tankWalk == null && tankReadAttempts == 0) {
            if (outputRead.storage(activePortPos)) return Status.RUNNING;
            live = outputRead.balance(mc, key, checkingOutputs);
            outputRead.reset();
        }
        if (live < 0) {
            boolean stationary = checkingOutputs && UnifiedStorageBridge.isGtDigitalTank(tile);
            var reading = stationary ? readPortTank(mc, tile) : UnifiedStorageBridge.readTank(tile);
            if (reading == null) return Status.RUNNING;
            if (stationary) closeTankRead(mc);
            var fluid = reading.known() ? reading.contents() : null;
            if (!reading.known() || !stationary && fluid == null && UnifiedStorageBridge.isGtDigitalTank(tile)) {
                harvestPortIdx++;
                return Status.RUNNING;
            }
            live = fluid != null && fluid.getFluid() != null && key.getFluidName().equalsIgnoreCase(fluid.getFluid().getName())
                    ? fluid.amount : 0;
        }
        if (checkingOutputs) saveBaseline(mc, live);
        else {
            tankLimit = ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                    line.mode, remainingToHarvest(), live, baseline().getOrDefault(activePortPos,0));
            if (tankLimit > 0) {
                // 持续产线允许整只取回，超出目标的部分仍留在背包，仅按订单缺口记进度。
                if (line.mode == ProductionLine.Mode.PASSIVE && tankLimit < 1000) tankLimit = Math.min(1000, live);
                tankItem = key;
                tankBefore = countPlayerUnits(mc,key);
                tankHarvest = StorageFetchAction.lineTank(line, activePortPos, tile, key, tankLimit)
                        .withPlayerReservations(reserved);
                return Status.RUNNING;
            }
        }
        harvestPortIdx++;
        return Status.RUNNING;
    }

    private Status advanceTank(Minecraft mc) {
        tankHost(mc);
        if (tankFeed != null && tankFeed.lostUnusedWindow(mc)) {
            tankFeed = null;
            if (++lostTankFeeds >= 2) {
                var needs = feedQueue.get(feedPortIdx).getValue();
                deferTank(tankItem, needs.get(tankItem), "进料前储罐窗口多次变化");
                needs.put(tankItem, 0);
                lostTankFeeds = 0;
            }
            return Status.RUNNING;
        }
        IExecutionStep operation = tankFeed != null ? tankFeed : tankHarvest;
        Status status = operation.tick(mc);
        if (status == Status.RUNNING) return status;
        if (hasPendingTransfer()) throw new ClickReceipts.Hold("储罐操作待核对 @" + activePortPos);
        int after = countPlayerUnits(mc,tankItem);
        if (tankFeed != null) {
            lostTankFeeds = 0;
            int amount = tankBefore - after;
            if (amount == 0 && tankFeed.storedMb() == 0) {
                tankFeed = null;
                // 只有未发出液面点击、没有待核对的实物搬运才可能到这里。
                // 重读真实液位，并尝试其他装量，不以零进展推断满罐。
                rejectedCarriers.add(feedingCarrier);
                if (rejectedCarriers.size() >= 3) {
                    var needs = feedQueue.get(feedPortIdx).getValue();
                    deferTank(tankItem, needs.get(tankItem),
                            RtsI18n.zhEn("多次换容器仍未进液", "No transfer after changing containers"));
                    needs.put(tankItem, 0);
                    rejectedCarriers.clear();
                }
                return Status.RUNNING;
            }
            if (amount <= 0 || amount > tankLimit || amount != tankFeed.storedMb())
                throw new ClickReceipts.Hold("未确认产线进液及容器余量 @" + activePortPos);
            tankFeed = null;
            rejectedCarriers.clear();
            var needs = feedQueue.get(feedPortIdx).getValue();
            needs.put(tankItem, needs.get(tankItem) - amount);
            decrementRunRemaining(tankItem, amount);
            if (run.autoFeed != null) run.autoFeed.delivered(amount, System.currentTimeMillis());
            unitsFedThisVisit = (int) Math.min(Integer.MAX_VALUE, (long) unitsFedThisVisit + amount);
            run.loadedOnce = true;
            if (run.usesMachineIo()) updateFedBatches();
        } else {
            int got = after - tankBefore;
            if (got < 0 || got > tankLimit || got != tankLimit - tankHarvest.remainingUnits(tankItem))
                throw new ClickReceipts.Hold("产线取液量与背包不符 @" + activePortPos);
            recordCollected(got);
            run.outputBlockedByInventory |= tankHarvest.stoppedByInventorySpace();
            tankHarvest = null;
            harvestPortIdx++;
        }
        if (status == Status.FAILED && !run.outputBlockedByInventory) failureReason = operation.getFailureReason();
        return failureReason.isEmpty() ? Status.RUNNING : Status.FAILED;
    }

    private boolean buildFeedQueue(Minecraft mc) {
        feedQueue.clear();
        triedTanks.clear();
        tankProblem = null;
        Map<BlockPos3, Map<ItemKey, Integer>> grouped = new LinkedHashMap<>();
        int ordinal = 0;
        // 先核对整批物品和流体，防止部分端口受保护时投了一半才发现进不去。
        for (Map<ItemKey, Integer> input : java.util.Arrays.asList(run.remainingItemsToLoad, run.remainingFluidsToLoad)) {
            for (Map.Entry<ItemKey, Integer> e : input.entrySet()) {
                if (e.getValue() <= 0) continue;
                if (run.usesMachineIo() && run.directInput(e.getKey())) continue;
                ProductionLine.PortBinding pb = run.nextInput(e.getKey(), ordinal++);
                if (pb == null || pb.isAe2() || !StorageAccessConfig.get().isLinePortPermitted(line, pb.pos)) {
                    failureReason = line.name + " 没有允许投放 " + e.getKey().displayName + " 的输入口";
                    return false;
                }
                grouped.computeIfAbsent(pb.pos, k -> new LinkedHashMap<>())
                        .merge(e.getKey(), e.getValue(), Integer::sum);
            }
        }
        if (grouped.size() <= 1 || mc == null || mc.thePlayer == null) {
            feedQueue.addAll(grouped.entrySet());
            return true;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        List<BlockPos3> orderedPos = ChestIndexAction.Routing.sortNearestNeighbor(
                new ArrayList<>(grouped.keySet()), feet);
        for (BlockPos3 p : orderedPos) {
            Map<ItemKey, Integer> needs = grouped.remove(p);
            if (needs != null) {
                feedQueue.add(new java.util.AbstractMap.SimpleEntry<>(p, needs));
            }
        }
        feedQueue.addAll(grouped.entrySet());
        return true;
    }

    private Status onFeedComplete(Minecraft mc) {
        if (unitsFedThisVisit <= 0 && !feedQueue.isEmpty()) {
            if (run.autoFeed != null) return directInstead("外接容器没有接收新原料");
            if (tankProblem != null && visitCollected == 0 && !sawFullInputPort && mode == Mode.LOAD_ONLY) {
                failureReason = tankProblem;
                return Status.FAILED;
            }
            if (tankProblem != null && mode == Mode.COLLECT_OR_TOPUP) return Status.DONE;
            if (sawFullInputPort && (run.usesMachineIo() || line.mode == ProductionLine.Mode.BLACK_BOX)) {
                // 满箱时保留全部缺口，按补料节奏再试。没有投完一批就没有可领取的产物。
                run.loadedOnce = true;
                return Status.DONE;
            }
            if (!run.loadedOnce || (run.usesMachineIo() && mode == Mode.LOAD_ONLY && run.fedShadowBatches == 0)) {
                if (sawFullInputPort) {
                    failureReason = "Production line '" + line.name + "' INPUT_PORT @"
                            + (lastFullInputPortPos != null ? lastFullInputPortPos : "?") + " is full (0 items loaded)";
                } else {
                    failureReason = "Missing required input items in inventory for production line '" + line.name + "'";
                }
                return Status.FAILED;
            }
            GtnhRtsMod.LOG.info("[ProdLine] Top-up deferred on '{}' (INPUT_PORT currently full; waiting for line to consume buffer)",
                    line.name);
            return Status.DONE;
        }

        boolean firstLoad = !run.loadedOnce;
        run.loadedOnce = true;

        if (run.usesMachineIo() && feedQueue.isEmpty()) updateFedBatches();
        // 黑箱和被动产线保留原来的探测策略。
        if (run.autoFeed == null && (firstLoad || line.mode == ProductionLine.Mode.BLACK_BOX && run.harvestTracker == null)) {
            initHarvestTracker(mc);
        }
        return Status.DONE;
    }

    /** 每次确实从背包发出一组就记账。暂停后重建动作时，已交给管道的数量仍然有效。 */
    private void updateFedBatches() {
        run.machineIo().recordTransfer();
        run.recordMachineProgress();
        run.emptyCollectVisits = 0;
        int fed = ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(
                stage.batches, stage.consumedInputs, run.remainingItemsToLoad, run.remainingFluidsToLoad);
        int additional = fed - run.fedShadowBatches;
        if (additional <= 0) return;
        run.fedShadowBatches = fed;
        if (run.autoFeed != null) return;
        VirtualMachineShadow shadow = VirtualMachineShadowManager.get().getOrCreate(line);
        if (shadow == null) return;
        int tier = run.assignedStation != null ? run.assignedStation.tier : stage.recipe.minTier;
        int duration = VirtualMachineShadow.computeOverclockedDuration(stage.recipe.durationTicks, stage.recipe.minTier, tier);
        shadow.enqueueFedWork(harvestItem(), stage.recipe.primaryOutputCount,
                stage.recipe.extraOutputs, duration, additional);
    }

    private List<ProductionLine.PortBinding> permittedOutputPorts() {
        List<ProductionLine.PortBinding> outputs = line.findOutputPortsFor(harvestItem());
        outputs.removeIf(port -> !StorageAccessConfig.get().isLinePortPermitted(line, port.pos));
        return outputs;
    }

    private void initHarvestTracker(Minecraft mc) {
        if (line.mode != ProductionLine.Mode.BLACK_BOX && line.mode != ProductionLine.Mode.PASSIVE) {
            return;
        }
        List<ProductionLine.PortBinding> outs = permittedOutputPorts();
        if (outs.isEmpty()) return;

        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        boolean allSynced = stage.recipe.extraOutputs.isEmpty();
        boolean anyAe2 = false;
        int primaryBaseline = 0;

        for (int i = 0; i < outs.size(); i++) {
            ProductionLine.PortBinding port = outs.get(i);
            boolean portAe2 = port.isAe2()
                    || ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(port.pos);
            int base = 0;
            if (portAe2) {
                anyAe2 = true;
                allSynced = false;
                base = countMatching(snap.get(WorldStation.AE2_WIRELESS_POS), harvestItem());
            } else if (mc != null && mc.theWorld != null) {
                TileEntity te = mc.theWorld.getTileEntity(port.pos.x, port.pos.y, port.pos.z);
                boolean synced = !port.tank && te != null && StorageDrawerBridge.isClientSyncedStorage(te);
                if (!synced) allSynced = false;
                if (synced) {
                    base = countMatching(StorageDrawerBridge.readContents(te), harvestItem());
                } else {
                    base = countMatching(snap.get(port.pos), harvestItem());
                }
            } else {
                allSynced = false;
            }
            if (line.mode == ProductionLine.Mode.BLACK_BOX) {
                base = baseline().getOrDefault(port.pos, base);
            } else {
                baseline().put(port.pos, base);
            }
            if (i == 0) primaryBaseline = base;
        }

        ProductionLine.PortBinding primaryPort = outs.get(0);
        boolean isPrimaryAe2 = primaryPort.isAe2()
                || ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(primaryPort.pos);
        BlockPos3 feet = mc != null && mc.thePlayer != null ? InputOverrideHandler.getPlayerFeet(mc.thePlayer) : primaryPort.pos;
        double distSq = isPrimaryAe2 ? 0.0D : primaryPort.pos.distSq(feet);
        AdaptiveHarvestTracker.Tier tier = AdaptiveHarvestTracker.selectTier(
                anyAe2 && outs.size() == 1, allSynced, primaryBaseline, distSq, FindItBridge.isAvailable());
        String lrId = ProductionLineRecipeBridge.extractLineRecipeId(stage.recipe.recipeId, line.id);
        double learned = ProductionLineStore.get().getLearnedCycleTicks(
                line.id, lrId, Math.max(60.0D, stage.estimatedDurationTicks()));
        run.harvestTracker = new AdaptiveHarvestTracker(tier, learned);
        GtnhRtsMod.LOG.info("[ProdLine] '{}' armed 4-tier harvest: tier={} baseline={} learnedCycle={}t",
                line.name, tier, primaryBaseline, Math.round(learned));
    }

    private Status finishHarvestVisit(Minecraft mc) {
        // 若产线尚未收齐目标产量，且玩家背包里还带着该产线剩余的补料输入，立即顺手补投进去！
        if (mode != Mode.RECOVER_OUTPUT && (!run.usesMachineIo() || run.usesExternalInput())
                && !run.isComplete() && !didTopUpThisVisit && run.hasRemainingInputsToLoad()
                && line.mode != ProductionLine.Mode.PASSIVE) {
            if (!buildFeedQueue(mc)) return Status.FAILED;
            if (!feedQueue.isEmpty() && hasAnyFeedableInputInPlayerInv(mc)) {
                didTopUpThisVisit = true;
                unitsFedThisVisit = 0;
                sawFullInputPort = false;
                feedPortIdx = 0;
                phase = Phase.FEED_NEXT_PORT;
                return Status.RUNNING;
            }
        }
        return finishHarvestAfterOptionalTopUp(mc);
    }

    private boolean hasAnyFeedableInputInPlayerInv(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return false;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : feedQueue) {
            for (Map.Entry<ItemKey, Integer> need : entry.getValue().entrySet()) {
                if (need.getValue() <= 0 || need.getKey() == null) continue;
                ItemKey key = need.getKey();
                if (key.isFluid()) {
                    if (FluidGuiHelper.countFluidInPlayerInventory(mc, key.getFluidName()) > 0) {
                        return true;
                    }
                } else {
                    for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                        if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, key)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private Status finishHarvestAfterOptionalTopUp(Minecraft mc) {
        if (run.lineOutputsComplete()) {
            if ((line.mode == ProductionLine.Mode.BLACK_BOX || line.mode == ProductionLine.Mode.PASSIVE)
                    && run.harvestTracker != null) {
                int rawElapsed = run.harvestTracker.getTotalElapsedTicks();
                if (line.mode == ProductionLine.Mode.BLACK_BOX || rawElapsed >= 10) {
                    int elapsed = Math.max(10, rawElapsed);
                    double perBatch = elapsed / (double) Math.max(1, stage.batches);
                    String lrId = ProductionLineRecipeBridge.extractLineRecipeId(stage.recipe.recipeId, line.id);
                    ProductionLineStore.get().recordObservedCycleTicks(line.id, lrId, perBatch);
                }
            }
            if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
                VirtualMachineShadow sh = VirtualMachineShadowManager.get().getByLineId(line.id);
                if (sh != null) {
                    sh.clearQueuedWork();
                }
            }
            GtnhRtsMod.LOG.info("[ProdLine] Completed '{}' ({}/{} {})",
                    line.name, run.collectedOutput, stage.expectedOutputCount,
                    harvestItem().displayName);
            return Status.DONE;
        }
        if (visitCollected > 0 || unitsFedThisVisit > 0) {
            run.emptyCollectVisits = 0;
            if (visitCollected > 0 && run.harvestTracker != null) {
                run.harvestTracker.recordPartialProgress();
            }
            return Status.DONE;
        }
        if (run.harvestTracker != null) {
            run.harvestTracker.recordEmptyProbe();
        }
        run.emptyCollectVisits++;
        if (run.usesMachineIo()) {
            if (run.outputBlockedByInventory || run.progressing() || !run.machineIo().stalledAfterEmptyVisit()) return Status.DONE;
            if (tankProblem != null) {
                failureReason = tankProblem;
                return Status.FAILED;
            }
            if (!run.hasRemainingInputsToLoad() && run.isMultiblock() && run.loadedOnce) {
                diagnosing = true;
                furnaceCheck = new BlastFurnaceCheck(run, run.assignedStation, true);
                return Status.RUNNING;
            }
            if (!run.hasRemainingInputsToLoad() && run.loadedOnce
                    && run.assignedStation.type == com.gtnhrts.world.StationType.GT_SINGLEBLOCK) {
                // 外置出料只开了箱子，不能把箱子的控件当成机器读数。
                failureReason = line.name + " · " + GtWindowStatus.single(null, null, run, false, false)
                        + RtsI18n.zhEn("，请同时检查输出管道方向", ". Check output routing too");
                return Status.FAILED;
            }
            failureReason = line.name + " · " + (run.hasRemainingInputsToLoad()
                    ? RtsI18n.zhEn("输入箱长时间无法补料，请检查空位和物品过滤", "Cannot feed. Check input space and filters")
                    : RtsI18n.zhEn("输出箱长时间没有新成品，请检查机器、供能和管道方向", "Check machine, power and transfer direction"))
                    + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
            return Status.FAILED;
        }
        int maxEmpty = (line.mode == ProductionLine.Mode.PASSIVE) ? 24 : 12;
        if (run.emptyCollectVisits >= maxEmpty) {
            if (tankProblem != null) {
                failureReason = tankProblem;
                return Status.FAILED;
            }
            failureReason = line.name + RtsI18n.zhEn(" · 等待产物，检查输出口 · ", " · Waiting for output · ")
                    + run.pendingLineOutput();
            return Status.FAILED;
        }
        return Status.DONE;
    }

    private void reconcileShadowIfProxy(int liveCount) {
        if (line.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY) return;
        VirtualMachineShadow sh = VirtualMachineShadowManager.get().getOrCreate(line);
        if (sh != null) {
            ItemKey target = harvestItem();
            int added = Math.max(0, liveCount - baseline().getOrDefault(activePortPos, 0));
            sh.reconcileWithRealOutput(Map.of(target, added), target, stage.recipe.primaryOutputCount);
        }
    }

    /** 另一条管道提前送来的货也不能代替尚未投料的批次。 */
    int remainingToHarvest() {
        long expected = extraIndex < 0 ? stage.expectedOutputCount : Math.min(Integer.MAX_VALUE, (long) stage.batches * perBatch());
        if (run.usesMachineIo() || line.mode == ProductionLine.Mode.BLACK_BOX) {
            expected = Math.min(expected, (long) run.batchesAvailableForHarvest() * perBatch());
        }
        return (int) Math.max(0, expected - received());
    }

    void recordCollected(int taken) {
        taken = Math.min(taken, remainingToHarvest());
        if (taken <= 0) return;
        if (extraIndex < 0) run.collectedOutput += taken;
        else run.lineExtras.merge(harvestItem(), taken, Math::addExact);
        com.gtnhrts.production.execution.ItemMovements.confirmedAt(
                com.gtnhrts.production.execution.ItemMovements.Action.RECEIVE, activePortPos, harvestItem(), taken);
        visitCollected += taken;
        run.emptyCollectVisits = 0;
        if (!run.usesMachineIo()) return;
        run.machineIo().recordTransfer();
        run.recordMachineProgress();
        VirtualMachineShadow sh = VirtualMachineShadowManager.get().getByLineId(line.id);
        if (sh != null) {
            sh.recordHarvested(harvestItem(), taken);
        }
    }

    private boolean changedOutputHost(Minecraft mc) {
        if (activePortPos == null || WorldStation.isZeroWalkVirtualStorage(activePortPos)) return false;
        var host = run.baselineOutputHosts.get(activePortPos);
        if (host != null && host.barrel() != null
                && (phase == Phase.HARVEST_WALK_AND_OPEN || phase == Phase.HARVEST_NEXT_PORT && portTile(mc) == null))
            return host.link() != mc.getNetHandler();
        return host == null || !host.matches(portTile(mc), mc.getNetHandler());
    }

    private TileEntity portTile(Minecraft mc) {
        return WorldStation.isZeroWalkVirtualStorage(activePortPos) ? null
                : mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
    }

    private void bindPort(Minecraft mc) {
        portWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
        portNumber = portWindow == null ? -1 : portWindow.windowId;
        var original = run.baselineOutputHosts.get(activePortPos);
        if (phase == Phase.HARVEST_WALK_AND_OPEN && original != null && original.barrel() != null) {
            portHost = original;
            return;
        }
        var tile = portTile(mc);
        var barrel = phase == Phase.HARVEST_WALK_AND_OPEN && OpeningInventory.isBarrel(tile)
                ? OpeningInventory.capture(tile, activePortPos) : null;
        portHost = new ActiveMachineRun.OutputHost(tile, mc.getNetHandler(), barrel);
    }

    private boolean samePort(Minecraft mc) {
        var live = portTile(mc);
        if (portHost.tile() == null) return portHost.link() == mc.getNetHandler();
        if (portHost.barrel() == null) return portHost.matches(live, mc.getNetHandler());
        return portHost.link() == mc.getNetHandler() && portHost.barrel().matchesWindow(portWindow, live);
    }

    private boolean closedOutput(Minecraft mc) {
        return (phase == Phase.HARVEST_TAKE_ITEMS || phase == Phase.HARVEST_CLOSE)
                && !activePortIsAe2 && portHost != null && portHost.link() != null
                && (portHost.barrel() != null || portHost.tile() != null && portHost.matches(portTile(mc), mc.getNetHandler()))
                && portWindow != null && portWindow.windowId == portNumber
                && mc.thePlayer.openContainer == mc.thePlayer.inventoryContainer
                && mc.thePlayer.openContainer != null && mc.thePlayer.openContainer.windowId == 0
                && !HeadlessContainerHelper.shouldYieldContainerActions(mc)
                && mc.thePlayer.inventory.getItemStack() == null && samePort(mc) && sameOutputChest(mc);
    }

    private boolean resumeClosedOutput(Minecraft mc) {
        if (ClickReceipts.live().unsettled() || !closedOutput(mc)) return false;
        if (pendingMove != null && !settleClosedOutput(mc)) return false;
        if (hasPendingTransfer()) return false;
        // 该关窗时已经关好，直接推进。否则保留端口索引，重走原开窗及同步流程。
        if (phase == Phase.HARVEST_CLOSE || !checkingOutputs && (windowAllowance == 0 || remainingToHarvest() == 0))
            harvestPortIdx++;
        else if (outputReopens++ >= 2) return false;
        phase = Phase.HARVEST_NEXT_PORT;
        return true;
    }

    @Override public boolean reconcileRejected(Minecraft mc) {
        if (phase != Phase.HARVEST_TAKE_ITEMS || pendingMove == null || balance == null
                || pendingMove.key().isFluid() || mc.thePlayer.inventory.getItemStack() != null
                || HeadlessContainerHelper.shouldYieldContainerActions(mc)
                || countPlayerUnits(mc, pendingMove.key()) != pendingMove.before()
                || !balance.resyncedSourceClick(HeadlessContainerHelper.getOpenServerContainer(mc),
                        portTile(mc), mc.getNetHandler())) return false;
        // There is nothing to put down. Revisit on the normal harvest schedule
        // instead of replaying the queued destination click or spinning on a busy pipe.
        clicker.clear();
        balance = null;
        pendingMove = null;
        phase = Phase.HARVEST_CLOSE;
        return true;
    }

    public boolean tryAcceptBeforeWindowLoss(Minecraft mc) {
        if (tankFeed != null) return tankFeed.tryAcceptBeforeWindowLoss(mc);
        if (tankHarvest != null) return tankHarvest.tryAcceptBeforeWindowLoss(mc);
        return pendingMove != null && mc.theWorld != null && closedOutput(mc) && permittedPort(StorageAccessConfig.get())
                && (mode != Mode.RECOVER_OUTPUT || ProductionLineStore.get().getLine(line.id) == line)
                && settleClosedOutput(mc);
    }

    private boolean settleClosedOutput(Minecraft mc) {
        if (phase != Phase.HARVEST_TAKE_ITEMS || pendingMove.window() != portWindow
                || transferWindowId != portNumber || transferLink != mc.getNetHandler()
                || clicker.hasQueuedOps() || pendingMove.key().isFluid() || pendingUnit != 1) return false;
        int received = balance.acceptedSplit(transferLink, mc.thePlayer.inventory);
        if (received == 0 || received > windowAllowance || received > remainingToHarvest()
                || pendingMove.confirmed(countPlayerUnits(mc, pendingMove.key()), received, 1, false) != received)
            return false;
        balance = null;
        clicker.clear();
        confirmHarvest(received);
        return true;
    }

    private static int countExactInBag(Minecraft mc, ItemStack sample) {
        int count = 0;
        for (ItemStack held : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (held != null && sample.isItemEqual(held) && ItemStack.areItemStackTagsEqual(held, sample))
                count += held.stackSize;
        }
        return count;
    }

    private static boolean hasMergeSpace(Minecraft mc, ItemStack sample) {
        for (var held : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (held != null && sample.isItemEqual(held) && ItemStack.areItemStackTagsEqual(held, sample)
                    && held.stackSize < held.getMaxStackSize()) return true;
        }
        return false;
    }

    private void beginMove(Minecraft mc, Container open, TileEntity host, ItemKey key, ItemStack sample,
                           int items, int unit, List<Slot> from, List<Slot> to) {
        if (host == null || host.isInvalid() || mc.getNetHandler() == null || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || !IdleOutputCleanup.matchesWindow(mc, open, activePortPos) || unit <= 0 || items <= 0
                || (long) items * unit > Integer.MAX_VALUE)
            throw new ClickReceipts.Hold("产线窗口或数量无法确认 @" + activePortPos);
        pendingMove = new PendingMove(open, key, countPlayerUnits(mc, key), items * unit);
        transferLink = mc.getNetHandler();
        transferWindowId = open.windowId;
        pendingUnit = unit;
        balance = new StorageTransferBalance(open, host, sample, items, from, to);
        transportWait = settleWait = 0;
        StationRegistry.get().invalidateStorageSnapshot(activePortPos);
    }

    private boolean sameOutputChest(Minecraft mc) {
        return activePortIsAe2 || !run.usesExternalOutput() && line.mode != ProductionLine.Mode.BLACK_BOX
                || outputChestMatches(run, activePortPos, StorageAccessConfig.get().chestPartner(activePortPos),
                StationRegistry.findPairedDoubleChestPos(mc.theWorld, activePortPos));
    }

    @Override
    public CursorReturn recoverCursor(Minecraft mc) {
        var move = pendingMove;
        boolean feeding = phase == Phase.FEED_PUT_ITEMS;
        if (move == null || balance == null || activePortPos == null
                || !feeding && phase != Phase.HARVEST_TAKE_ITEMS) return null;
        // An output binding grants withdrawal only. Returning its own surplus must
        // additionally respect a player's explicit no-deposit restriction.
        boolean writable = !feeding && StorageAccessConfig.get().isAvailableForPort(activePortPos, true);
        java.util.function.BooleanSupplier permitted = () -> pendingMove == move && permittedPort(StorageAccessConfig.get()) && transferLink == mc.getNetHandler()
                        && samePort(mc)
                        && move.window() == HeadlessContainerHelper.getOpenServerContainer(mc)
                        && move.window().windowId == transferWindowId
                        && IdleOutputCleanup.matchesWindow(mc, move.window(), activePortPos)
                        && (feeding || sameOutputChest(mc))
                        && (!writable || StorageAccessConfig.get().isAvailableForPort(activePortPos, true));
        if (!feeding && !move.key().isFluid() && pendingUnit == 1 && baseline().containsKey(activePortPos)
                && ClickReceipts.live().rejectedPickups(transferLink, move.window(), transferWindowId)) {
            int floor = baseline().get(activePortPos);
            int keep = balance.resyncedQuota(move.window(), portTile(mc), mc.getNetHandler(),
                    mc.thePlayer.inventory.getItemStack(), floor, remainingToHarvest());
            if (keep >= 0) {
                return balance.recoverOutput(mc, move.window(), portTile(mc), clicker, keep, floor, writable, permitted, moved -> {
                    if (moved != keep || moved > remainingToHarvest() || countPlayerUnits(mc, move.key()) - move.before() != moved)
                        throw new ClickReceipts.Hold("产线同步后背包实收不符 @" + activePortPos);
                    balance = null;
                    windowAllowance = moved;
                    confirmHarvest(moved);
                });
            }
        }
        return balance.recoverCursor(mc, move.window(), portTile(mc), clicker, feeding, writable, permitted, moved -> {
            int after = countPlayerUnits(mc, move.key());
            int units = move.confirmed(after, moved, pendingUnit, feeding);
            if (units == 0 && (moved != 0 || after != move.before())
                    || !feeding && (units > windowAllowance || units > remainingToHarvest()))
                throw new ClickReceipts.Hold("归位后产线端口与背包数量不符 @" + activePortPos);
            balance = null;
            if (units == 0) pendingMove = null;
            else if (feeding) confirmFeed(units);
            else confirmHarvest(units);
        });
    }

    private void confirmHarvest(int received) {
        pendingMove = null;
        windowAllowance -= received;
        recordCollected(received);
    }

    private int confirmMove(Minecraft mc, Container open, boolean feeding) {
        var live = portTile(mc);
        var slots = ContainerSlotAdapter.inspect(open, null, live);
        var port = !slots.storageSlots.isEmpty() ? slots.storageSlots
                : feeding ? slots.machineInputSlots : slots.machineOutputSlots;
        int moved = balance.moved(open, live, feeding ? slots.playerSlots : port,
                feeding ? port : slots.playerSlots, false);
        int after = countPlayerUnits(mc, pendingMove.key());
        int units = pendingMove.confirmed(after, moved, pendingUnit, feeding, balance.verified());
        if (units <= 0) {
            if (++settleWait < 40) return 0;
            if (feeding && run.autoFeed != null && moved == 0 && after == pendingMove.before()
                    && mc.thePlayer.inventory.getItemStack() == null) {
                balance = null;
                pendingMove = null;
                phase = Phase.FEED_CLOSE;
                return 0;
            }
            throw new ClickReceipts.Hold("产线转移数量未能核对，已停止重试 @" + activePortPos);
        }
        balance = null;
        return units;
    }

    /** 同一动作的所有点击都要在原连接和窗口确认，不能将服务器退回的物品记入产量。 */
    private boolean moveSettled(Minecraft mc, Container open) {
        if (pendingMove != null && (pendingMove.window() != open || open.windowId != transferWindowId
                || transferLink != mc.getNetHandler() || !balance.matches(open, portTile(mc), false)
                || HeadlessContainerHelper.isPlayerOwnedWindow(mc)))
            throw new ClickReceipts.Hold("产线操作过程中端口或窗口已变化 @" + activePortPos);
        if (pendingMove != null && phase == Phase.HARVEST_TAKE_ITEMS && clicker.isIdle()
                && mc.thePlayer.inventory.getItemStack() != null) {
            throw new ClickReceipts.Hold("产线输出尚在光标上，需核对原槽和本单额度 @" + activePortPos);
        }
        if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open, meTransfer != null)) {
            if (pendingMove != null) {
                if (phase == Phase.HARVEST_TAKE_ITEMS && balance.blockedTarget(mc.thePlayer.inventory.getItemStack()))
                    throw new ClickReceipts.Hold("产线收货落点已被占用");
                dispatchPortClick(mc, open);
            } else {
                clicker.tick(mc);
            }
            return false;
        }
        if (pendingMove == null) return true;
        if (++transportWait < 3 && !balance.verified()) return false;
        if (!balance.settled()) throw new ClickReceipts.Hold("产线转移缺少回执 @" + activePortPos);
        return true;
    }

    private void dispatchPortClick(Minecraft mc, Container open) {
        transportWait = 0;
        // Use the same S32/S30/cursor barrier as other inventory actions before each split.
        balance.dispatch(mc, clicker, phase != Phase.HARVEST_TAKE_ITEMS);
        if (phase == Phase.FEED_PUT_ITEMS && pendingUnit == 1 && !pendingMove.key().isFluid())
            balance.allowLineDeposit(mc.thePlayer.inventory);
    }

    private void confirmFeed(int delivered) {
        PendingMove move = pendingMove;
        pendingMove = null;
        Map<ItemKey, Integer> needs = feedQueue.get(feedPortIdx).getValue();
        needs.put(move.key(), Math.max(0, needs.get(move.key()) - delivered));
        com.gtnhrts.production.execution.ItemMovements.confirmedAt(
                com.gtnhrts.production.execution.ItemMovements.Action.LOAD, activePortPos, move.key(), delivered);
        recordAvailable(move.key(), delivered);
        GtnhRtsMod.LOG.info("[ProdLine] Fed {}x {} into '{}' INPUT_PORT@{}",
                delivered, move.key().displayName, line.name, activePortPos);
    }

    private void recordAvailable(ItemKey key, int delivered) {
        decrementRunRemaining(key, delivered);
        if (run.autoFeed != null) run.autoFeed.delivered(delivered, System.currentTimeMillis());
        if (line.mode == ProductionLine.Mode.BLACK_BOX) run.loadedOnce = true;
        unitsFedThisVisit = (int) Math.min(Integer.MAX_VALUE, (long) unitsFedThisVisit + delivered);
        if (run.usesMachineIo()) updateFedBatches();
    }

    private void decrementRunRemaining(ItemKey key, int amount) {
        if (key == null || amount <= 0) return;
        Map<ItemKey, Integer> map = key.isFluid() ? run.remainingFluidsToLoad : run.remainingItemsToLoad;
        Integer cur = map.get(key);
        if (cur != null) {
            map.put(key, Math.max(0, cur - amount));
            return;
        }
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey() != null && e.getValue() > 0 && e.getKey().matches(key)) {
                e.setValue(Math.max(0, e.getValue() - amount));
                return;
            }
        }
    }


    private int countTargetInPlayerInv(Minecraft mc) {
        return countPlayerUnits(mc, harvestItem());
    }

    @Override
    public String getStatusText() {
        if (furnaceCheck != null) return furnaceCheck.label();
        if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            String action = checkingOutputs || checksBeforeDirectLoad() ? RtsI18n.zhEn("核对输出箱", "Checking output")
                    : (mode == Mode.LOAD_ONLY || didTopUpThisVisit)
                    ? RtsI18n.zhEn("投料", "Feeding") : RtsI18n.zhEn("收取成品", "Collecting");
            return line.name + " · " + action + " · " + harvestItem().displayName
                    + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
        }
        return (line.mode == ProductionLine.Mode.PASSIVE
                ? RtsI18n.zhEn("被动产线 ", "Passive Line ")
                : RtsI18n.zhEn("按批加工 ", "Batch processing "))
                + line.name + " · " + run.pendingLineOutput();
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (takeBack != null) takeBack.cancel(mc);
        if (adjacentOutput != null) adjacentOutput.cancel(mc);
        if (furnaceCheck != null) furnaceCheck.cancel(mc);
        if (tankFeed != null) tankFeed.cancel(mc);
        if (tankHarvest != null) tankHarvest.cancel(mc);
        if (checkingOutputs) {
            run.lineBaselines.clear();
            run.lineTankHosts.clear();
            run.baselineOutputSnapshot.clear();
            run.baselineChestPartners.clear();
            run.baselineOutputHosts.clear();
            run.oversizedOutputs.clear();
        }
        if (hasPendingTransfer() && activePortPos != null)
            StationRegistry.get().invalidateStorageSnapshot(activePortPos);
        if (tankWalk != null) tankWalk.cancel(mc);
        if (activeWalk != null) {
            activeWalk.cancel(mc);
            activeWalk = null;
        }
        if (activeAe2Pick != null) {
            activeAe2Pick.cancel(mc);
            activeAe2Pick = null;
        }
        NavigationEngine.get().cancel();
        clicker.clear();
        HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        if (tankWalk != null) closeTankRead(mc);
        else if (tankFeed == null && !HeadlessContainerHelper.isPlayerOwnedWindow(mc))
            HeadlessContainerHelper.closeServerContainerSafely(mc);
    }

    @Override public boolean needsEmptySlotForCover() {
        return activeWalk != null && activeWalk.needsEmptySlotForCover()
                || tankHarvest != null && tankHarvest.needsEmptySlotForCover();
    }
}
