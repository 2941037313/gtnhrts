package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.FindItBridge;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.lines.AdaptiveHarvestTracker;
import com.gtnhrts.production.lines.MachineIoProgress;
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
        COLLECT_OR_TOPUP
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
    private Ae2PickBlockFetchAction activeAe2Pick;
    private BlockPos3 activePortPos;
    private boolean activePortIsAe2;

    /** 按目标输入端口分组的投料队列：输入端口坐标 ->（ItemKey -> 剩余待投入数量）。 */
    private final List<Map.Entry<BlockPos3, Map<ItemKey, Integer>>> feedQueue = new ArrayList<>();
    private int feedPortIdx;
    private int unitsFedThisVisit;
    private boolean sawFullInputPort;
    private BlockPos3 lastFullInputPortPos;
    private boolean didTopUpThisVisit;
    private int feedSettleTicks;
    private PendingMove pendingMove;
    private PortClickReceipt receipt;
    private int transportWait;
    private int resyncTicks;

    /** 输出端口收获访问队列。 */
    private final List<ProductionLine.PortBinding> harvestPorts = new ArrayList<>();
    /** 首次投料前复用收货路线，只读各输出箱，不允许取货。 */
    private boolean checkingOutputs;
    private MachineIoProgress.OutputWindow outputWindow;
    private int harvestPortIdx;
    private int harvestSettleTicks;
    private int initialTargetInvCount = -1;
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
    private int ae2CooldownTicks;
    private int ae2LastInvCount = -1;
    private int ae2StallTicks;
    private int drawerCooldownTicks;
    private int drawerStallTicks;
    private int drawerLastInvCount = -1;
    private String failureReason = "";

    public ProductionLineAction(ActiveMachineRun run, ProductionLine line, Mode mode) {
        this.run = run;
        this.stage = run.stage;
        this.line = line;
        // 首次开箱时暂停会留下已登记、但尚未完成输出核对的运行实例。
        this.mode = run.needsOutputCheckBeforeDirectLoad() ? Mode.CHECK_OUTPUTS
                : run.usesExternalInput() && !run.loadedOnce ? Mode.LOAD_ONLY : mode;
    }

    public boolean checksBeforeDirectLoad() { return mode == Mode.CHECK_OUTPUTS; }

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
        if (activePortPos != null && !WorldStation.AE2_WIRELESS_POS.equals(activePortPos)) {
            return activePortPos;
        }
        if (mode == Mode.COLLECT_OR_TOPUP || (run.usesMachineIo() && !run.loadedOnce)) {
            for (ProductionLine.PortBinding pb : line.findOutputPortsFor(stage.recipe.primaryOutput)) {
                if (!pb.isAe2()) return pb.pos;
            }
            for (ProductionLine.PortBinding pb : line.outputPorts) {
                if (!pb.isAe2()) return pb.pos;
            }
        }
        return line.getAnchorPos();
    }

    @Override
    public Status tick(Minecraft mc) {
        StorageAccessConfig access = StorageAccessConfig.get();
        if (!access.isLinePermitted(line) || (activePortPos != null && !access.isLinePortPermitted(line, activePortPos))) {
            failureReason = "产线或端口已禁用 " + line.name + " @" + activePortPos;
            return Status.FAILED;
        }
        // 别的产物仍有可用出口，不代表本单能收料。投料与中途补投都要核对目标出口。
        if ((!run.usesMachineIo() || run.usesExternalOutput()) && !run.isComplete()
                && phase != Phase.FEED_CLOSE && phase != Phase.HARVEST_CLOSE
                && phase != Phase.DONE_OR_FAIL && !ProductionLineRecipeBridge.canDeliver(line, stage.recipe.primaryOutput)) {
            failureReason = RtsI18n.zhEn("没有可用的目标输出口", "No permitted output port")
                    + " · " + line.name + " · " + stage.recipe.primaryOutput.displayName;
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                initialTargetInvCount = countTargetInPlayerInv(mc);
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
                                line.name, stage.expectedOutputCount, stage.recipe.primaryOutput.displayName);
                        return Status.DONE;
                    }
                    if (!buildFeedQueue(mc)) return Status.FAILED;
                    if (run.usesExternalOutput() && !run.loadedOnce) {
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

                if (run.usesExternalOutput() && run.baselineOutputSnapshot.isEmpty()) {
                    failureReason = RtsI18n.zhEn("缺少投料前的输出箱记录，请核对成品 · ",
                            "Missing pre-load output count. Check the output port · ") + line.name;
                    return Status.FAILED;
                }
                // Mode.COLLECT_OR_TOPUP：优先排列 AE2 端口（0 走位），再按最近邻排列实体输出端口！
                if (!prepareOutputPorts(mc)) return Status.FAILED;

                // 第 2 级 FindIt 静默探测：若追踪器处于 FINDIT_PROBE 模式且手上没有待补投的输入物料，
                // 先发送单次 FindIt 脉冲查询，仅当我们的 OUTPUT_PORT 高亮响应时才走过去开箱！
                if (!run.hasRemainingInputsToLoad()
                        && run.harvestTracker != null
                        && run.harvestTracker.getTier() == AdaptiveHarvestTracker.Tier.FINDIT_PROBE
                        && !stage.recipe.primaryOutput.isFluid()) {
                    ItemStack probeStack = ItemKeyAdapter.toStack(stage.recipe.primaryOutput);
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
                activePortPos = entry.getKey();
                activePortIsAe2 = ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(activePortPos);
                if (activePortIsAe2) {
                    failureReason = "INPUT_PORT cannot be virtual AE2 terminal on line '" + line.name + "'";
                    return Status.FAILED;
                }
                BlockPos3 portHint = resolveNextFeedHint(feedPortIdx);
                activeWalk = new WalkAndOpenAction(activePortPos,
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
                    confirmFeed(mc);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, null, te);
                List<Slot> dstSlots = !slots.storageSlots.isEmpty() ? slots.storageSlots : slots.machineInputSlots;
                if (dstSlots.isEmpty()) {
                    failureReason = "Input port @" + activePortPos + " has no accessible inventory slots";
                    phase = Phase.FEED_CLOSE;
                    return Status.RUNNING;
                }

                Map<ItemKey, Integer> portNeeds = feedQueue.get(feedPortIdx).getValue();
                boolean movedAny = false;
                Iterable<Map.Entry<ItemKey, Integer>> order = run.usesMachineIo()
                        ? ProductionLineRecipeBridge.LineExecutionPolicy.feedOrder(portNeeds, stage.consumedInputs)
                        : portNeeds.entrySet();
                for (Map.Entry<ItemKey, Integer> req : order) {
                    int need = req.getValue();
                    if (need <= 0) continue;
                    ItemKey key = req.getKey();
                    Slot src = findMatchingPlayerSlot(slots.playerSlots, key);
                    if (src == null || !src.getHasStack()) continue;
                    ItemStack st = src.getStack();
                    int perCellMb = key.isFluid() ? resolveFluidPerContainerMb(st) : 1;
                    int itemCountToMove;
                    if (key.isFluid()) {
                        int cellsNeeded = Math.max(1, (need + perCellMb - 1) / perCellMb);
                        itemCountToMove = Math.min(st.stackSize, cellsNeeded);
                    } else {
                        itemCountToMove = Math.min(st.stackSize, need);
                    }
                    Slot dst = findDestinationSlot(dstSlots, st, run.usesMachineIo() ? itemCountToMove : 1);
                    if (dst == null) {
                        sawFullInputPort = true;
                        lastFullInputPortPos = activePortPos;
                        GtnhRtsMod.LOG.warn("[ProdLine] Input port @{} full while feeding {}x {}",
                                activePortPos, itemCountToMove, key.displayName);
                        continue;
                    }
                    int actualMove = Math.min(itemCountToMove, freeSpace(dst, st));
                    int actualSatisfied = key.isFluid() ? actualMove * perCellMb : actualMove;
                    String mismatch = run.smeltingMismatch(st);
                    if (mismatch != null) {
                        failureReason = mismatch;
                        phase = Phase.FEED_CLOSE;
                        return Status.RUNNING;
                    }
                    pendingMove = new PendingMove(open, key, countPlayerUnits(mc, key), actualSatisfied);
                    transportWait = 0;
                    clicker.enqueueMoveExact(open, src, dst, actualMove);
                    if (run.usesMachineIo()) dispatchPortClick(mc, open);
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
                            line.name, stage.recipe.primaryOutput.displayName);
                    return Status.DONE;
                }
                GtnhRtsMod.LOG.info("[ProdLine] Tier-2 FindIt probe HIT for '{}' -> walking to harvest {}!",
                        line.name, stage.recipe.primaryOutput.displayName);
                harvestPortIdx = 0;
                phase = Phase.HARVEST_NEXT_PORT;
                return Status.RUNNING;
            }

            case HARVEST_NEXT_PORT: {
                if (checkingOutputs && harvestPortIdx >= harvestPorts.size()) {
                    if (run.baselineOutputSnapshot.isEmpty()) {
                        failureReason = RtsI18n.zhEn("无法核对输出箱，已停止投料 · ", "Cannot verify output before loading · ") + line.name;
                        return Status.FAILED;
                    }
                    checkingOutputs = false;
                    if (checksBeforeDirectLoad()) return Status.DONE;
                    run.loadedOnce = true;
                    activePortPos = null;
                    phase = Phase.FEED_NEXT_PORT;
                    return Status.RUNNING;
                }
                updateCollectedDelta(mc);
                if (run.usesMachineIo() && !checkingOutputs && remainingToHarvest() == 0) {
                    return finishHarvestVisit(mc);
                }
                if (run.isComplete() || run.outputBlockedByInventory || harvestPortIdx >= harvestPorts.size()) {
                    return finishHarvestVisit(mc);
                }
                ProductionLine.PortBinding pb = harvestPorts.get(harvestPortIdx);
                if (!access.isLinePortPermitted(line, pb.pos)
                        || (run.usesMachineIo() && !checkingOutputs && !run.baselineOutputSnapshot.containsKey(pb.pos))) {
                    harvestPortIdx++;
                    return Status.RUNNING;
                }
                activePortPos = pb.pos;
                meWindowTicks = 0;
                meListing.reset();
                meCache.reset();
                ae2LastInvCount = -1;
                activePortIsAe2 = pb.isAe2()
                        || ProductionLineRecipeBridge.LineExecutionPolicy.isWirelessAe2Port(activePortPos);
                shadowReconciledThisOpen = false;
                outputWindow = null;
                harvestSettleTicks = 0;
                ae2RepoWaitTicks = 0;

                if (activePortIsAe2) {
                    activeWalk = null;
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    int remNeed = Math.max(1, stage.expectedOutputCount - run.collectedOutput);
                    // 当目标物品不在背包中时，PASSIVE 单组固体 AE2 无线拉取走零 GUI 的 PickBlock 极速通道
                    if (line.mode == ProductionLine.Mode.PASSIVE
                            && !stage.recipe.primaryOutput.isFluid()
                            && countTargetInPlayerInv(mc) <= 0
                            && remNeed <= Math.max(1, ProductionPlanner.estimateMaxStackSize(stage.recipe.primaryOutput))
                            && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer)
                            && UnifiedStorageBridge.isAe2PickBlockSupported()) {
                        ItemStack proto = ItemKeyAdapter.toStack(stage.recipe.primaryOutput);
                        if (proto != null && proto.getItem() != null) {
                            activeAe2Pick = new Ae2PickBlockFetchAction(stage.recipe.primaryOutput, proto);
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

                TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
                if (te != null && StorageDrawerBridge.isStorageDrawer(te)) {
                    // 从储物抽屉（Storage Drawer）执行零 GUI 左键直取收获！
                    Map<ItemKey, Integer> liveContents = StorageDrawerBridge.readContents(te);
                    if (checkingOutputs) {
                        saveBaseline(countMatching(liveContents, stage.recipe.primaryOutput));
                        harvestPortIdx++;
                        return Status.RUNNING;
                    }
                    int liveCount = countMatching(liveContents, stage.recipe.primaryOutput);
                    reconcileShadowIfProxy(liveCount);
                    int baseline = run.baselineOutputSnapshot.getOrDefault(activePortPos, 0);
                    int remNeed = remainingToHarvest();
                    int clampable = ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                            line.mode, remNeed, liveCount, baseline);
                    if (clampable <= 0) {
                        harvestPortIdx++;
                        return Status.RUNNING;
                    }
                    activeWalk = null;
                    NavigationEngine.get().setGoalAndPath(
                            Goals.near(activePortPos, 2));
                    drawerCooldownTicks = 0;
                    drawerStallTicks = 0;
                    drawerLastInvCount = -1;
                    phase = Phase.HARVEST_WALK_AND_OPEN;
                    return Status.RUNNING;
                }

                BlockPos3 portHint = resolveNextHarvestHint(harvestPortIdx);
                activeWalk = new WalkAndOpenAction(activePortPos,
                        line.name + RtsI18n.zhEn(" 输出口", " Output Port"), portHint);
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
                    activeAe2Pick = null;
                    updateCollectedDelta(mc);
                    if (run.isComplete()) {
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
                    // 正在走向储物抽屉（无需打开任何 GUI 窗口！）
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    if (activePortPos.distSq(feet) <= 16.0D) {
                        NavigationEngine.get().cancel();
                        phase = Phase.HARVEST_FROM_DRAWER;
                        return Status.RUNNING;
                    }
                    NavigationEngine.State bst = NavigationEngine.get().getState();
                    if (bst == NavigationEngine.State.ARRIVED
                            || bst == NavigationEngine.State.IDLE) {
                        phase = Phase.HARVEST_FROM_DRAWER;
                        return Status.RUNNING;
                    }
                    if (bst == NavigationEngine.State.FAILED) {
                        failureReason = "Cannot path to Drawer OUTPUT_PORT @" + activePortPos;
                        return Status.FAILED;
                    }
                    return Status.RUNNING;
                }
                Status st = activeWalk.tick(mc);
                if (st == Status.FAILED) {
                    failureReason = activeWalk.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    phase = Phase.HARVEST_TAKE_ITEMS;
                }
                return Status.RUNNING;
            }

            case HARVEST_FROM_DRAWER: {
                if (drawerCooldownTicks > 0) {
                    drawerCooldownTicks--;
                    return Status.RUNNING;
                }
                updateCollectedDelta(mc);
                if (run.isComplete()) {
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                int nowInv = countTargetInPlayerInv(mc);
                if (drawerLastInvCount >= 0 && nowInv <= drawerLastInvCount) {
                    drawerStallTicks++;
                    if (drawerStallTicks >= 3) {
                        harvestPortIdx++;
                        phase = Phase.HARVEST_NEXT_PORT;
                        return Status.RUNNING;
                    }
                } else if (drawerLastInvCount >= 0 && nowInv > drawerLastInvCount) {
                    recordCollected(nowInv - drawerLastInvCount);
                    drawerLastInvCount = -1;
                    drawerStallTicks = 0;
                }
                TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
                StorageDrawerBridge.SlotMatch match = StorageDrawerBridge.findMatchingSlot(te, stage.recipe.primaryOutput);
                if (match == null || match.storedCount <= 0) {
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                int remNeed = remainingToHarvest();
                int baseline = run.baselineOutputSnapshot.getOrDefault(activePortPos, 0);
                boolean isFluidOut = stage.recipe.primaryOutput.isFluid();
                int perCellMb = isFluidOut ? resolveFluidPerContainerMb(match.prototype) : 1;
                int liveUnits = isFluidOut ? match.storedCount * perCellMb : match.storedCount;
                int clampedUnits = ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                        line.mode, remNeed, liveUnits, baseline);
                if (clampedUnits <= 0) {
                    harvestPortIdx++;
                    phase = Phase.HARVEST_NEXT_PORT;
                    return Status.RUNNING;
                }
                int itemsWanted = isFluidOut ? Math.max(1, (clampedUnits + perCellMb - 1) / perCellMb) : clampedUnits;
                int maxAllowedItems = isFluidOut ? Math.max(0, clampedUnits / perCellMb) : clampedUnits;
                boolean takeStack = itemsWanted >= Math.max(1, match.prototype.getMaxStackSize())
                        && (line.mode != ProductionLine.Mode.BLACK_BOX || maxAllowedItems >= Math.max(1, match.prototype.getMaxStackSize()));
                int side = StorageDrawerBridge.getFrontSide(te);
                float[] hit = StorageDrawerBridge.computeHitCoordsForSlot(mc.theWorld, activePortPos, te, match.slotIndex);
                drawerLastInvCount = nowInv;
                StorageDrawerBridge.sendTakeClick(mc, activePortPos, side, hit[0], hit[1], hit[2], takeStack);
                drawerCooldownTicks = 3;
                return Status.RUNNING;
            }

            case HARVEST_TAKE_ITEMS: {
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
                    if (held.stackSize != 1 || !ItemKeyAdapter.stackMatches(held, stage.recipe.primaryOutput))
                        throw new ClickReceipts.Hold("产线 ME 取货的光标物品不符，请核对");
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
                    int received = outputWindow.received(countTargetInPlayerInv(mc));
                    if (received > 0) {
                        recordCollected(received);
                    } else {
                        phase = Phase.HARVEST_CLOSE;
                    }
                    pendingMove = null;
                    return Status.RUNNING;
                }

                // AE2 无线终端 / 有线 ME 终端输出端口
                if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                    if (ae2CooldownTicks > 0) {
                        ae2CooldownTicks--;
                        return Status.RUNNING;
                    }
                    int nowInv = countTargetInPlayerInv(mc);
                    if (ae2LastInvCount >= 0) {
                        int gain = nowInv - ae2LastInvCount;
                        if (gain == 0 && ++ae2StallTicks < Ae2SyncWindow.MAX_TICKS) return Status.RUNNING;
                        if (gain <= 0 || gain > meMaxGain)
                            throw new ClickReceipts.Hold("产线 ME 取货未确认或数量不符，停止后续提取");
                        recordCollected(gain);
                        ae2LastInvCount = -1;
                    }
                    updateCollectedDelta(mc);
                    if (run.isComplete()) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    var snapshot = UnifiedStorageBridge.readAe2Snapshot(mc, open);
                    if (!meListing.ready(++meWindowTicks, open, snapshot)) {
                        if (++ae2RepoWaitTicks < Ae2SyncWindow.MAX_TICKS) return Status.RUNNING;
                        StationRegistry.get().invalidateAe2Snapshot(activePortPos);
                        failureReason = "未能同步产线 ME 输出库存 @" + activePortPos;
                        return Status.FAILED;
                    }
                    var aeEntries = snapshot.entries();
                    if (checkingOutputs || (!shadowReconciledThisOpen && !aeEntries.isEmpty())) {
                        shadowReconciledThisOpen = true;
                        Map<ItemKey, Integer> aeMap = new LinkedHashMap<>();
                        for (UnifiedStorageBridge.StoredEntry se : aeEntries) {
                            ItemKey k = ItemKeyAdapter.fromStack(se.template);
                            if (k != null) ItemKey.mergeStock(aeMap, k, se.count);
                            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(se.template);
                            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                                ItemKey fk = ItemKeyAdapter.fromFluid(fs);
                                if (fk != null) ItemKey.mergeStock(aeMap, fk,
                                        (int) Math.min(Integer.MAX_VALUE, (long) fs.amount * se.count));
                            }
                        }
                        if (checkingOutputs) {
                            saveBaseline(countMatching(aeMap, stage.recipe.primaryOutput));
                            phase = Phase.HARVEST_CLOSE;
                            return Status.RUNNING;
                        }
                        reconcileShadowIfProxy(countMatching(aeMap, stage.recipe.primaryOutput));
                    }
                    int remNeed = remainingToHarvest();
                    ItemKey target = stage.recipe.primaryOutput;
                    UnifiedStorageBridge.StoredEntry match = null;
                    for (UnifiedStorageBridge.StoredEntry se : aeEntries) {
                        if (se.count > 0 && ItemKeyAdapter.stackMatches(se.template, target)) {
                            match = se;
                            break;
                        }
                    }
                    if (match == null) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    int perCellMb = target.isFluid() ? resolveFluidPerContainerMb(match.template) : 1;
                    int liveUnits = (int) Math.min(Integer.MAX_VALUE, (long) match.count * perCellMb);
                    int baseline = run.baselineOutputSnapshot.getOrDefault(activePortPos, 0);
                    int clampedNeed = ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                            line.mode, remNeed, liveUnits, baseline);
                    if (clampedNeed <= 0) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    if (line.mode == ProductionLine.Mode.BLACK_BOX && perCellMb > clampedNeed) {
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    int maxStack = Math.max(1, match.template.getMaxStackSize());
                    boolean takeStack = (long) perCellMb * maxStack <= clampedNeed && ProductionInventory.freeSlots(mc) > 0;
                    if (!takeStack && GuiClickDriver.cursorDestination(open, match.template) == null) {
                        run.outputBlockedByInventory = true;
                        phase = Phase.HARVEST_CLOSE;
                        return Status.RUNNING;
                    }
                    ItemStack matchTemplate = match.template;
                    if (UnifiedStorageBridge.tryWithdrawFromOpenAe2Terminal(mc, open, target, takeStack, clampedNeed,
                            s -> s.isItemEqual(matchTemplate) && ItemStack.areItemStackTagsEqual(s, matchTemplate))) {
                        ae2LastInvCount = nowInv;
                        meMaxGain = (int) Math.min(Integer.MAX_VALUE, (long) perCellMb * (takeStack ? maxStack : 1));
                        meCache.sent(activePortPos, snapshot);
                        ae2StallTicks = 0;
                        ae2CooldownTicks = 4;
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

                if (checkingOutputs) {
                    if (srcSlots.isEmpty()) {
                        failureReason = RtsI18n.zhEn("输出箱没有可读槽位 · ", "No readable output slots · ") + activePortPos;
                        return Status.FAILED;
                    }
                    if (++harvestSettleTicks < 3) return Status.RUNNING;
                    saveBaseline(countInOutputSlots(srcSlots, stage.recipe.primaryOutput));
                    phase = Phase.HARVEST_CLOSE;
                    return Status.RUNNING;
                }
                int liveInPort = countInOutputSlots(srcSlots, stage.recipe.primaryOutput);
                // 取走箱内成品前，先用真实库存覆写影子状态并自动校准 speedFactor 速率因子！
                if (!shadowReconciledThisOpen) {
                    shadowReconciledThisOpen = true;
                    reconcileShadowIfProxy(liveInPort);
                }

                updateCollectedDelta(mc);
                ItemKey target = stage.recipe.primaryOutput;
                int remNeed = remainingToHarvest();
                int baseline = run.baselineOutputSnapshot.getOrDefault(activePortPos, 0);
                int clampedNeed = ProductionLineRecipeBridge.LineExecutionPolicy.computeClampableHarvest(
                        line.mode, remNeed, liveInPort, baseline);
                if (run.usesMachineIo()) {
                    if (outputWindow == null) {
                        outputWindow = new MachineIoProgress.OutputWindow(countTargetInPlayerInv(mc), clampedNeed);
                    }
                    clampedNeed = Math.min(clampedNeed, outputWindow.remaining());
                }
                boolean tookAny = false;
                if (clampedNeed > 0) {
                    for (Slot s : srcSlots) {
                        if (!s.getHasStack()) continue;
                        ItemStack st = s.getStack();
                        if (!ItemKeyAdapter.stackMatches(st, target)) continue;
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
                            int cellsNeeded = Math.max(1, (clampedNeed + perCellMb - 1) / perCellMb);
                            takeItems = Math.min(Math.min(st.stackSize, dstSpace), cellsNeeded);
                        } else {
                            takeItems = Math.min(Math.min(st.stackSize, dstSpace), clampedNeed);
                        }
                        if (takeItems <= 0) continue;
                        if (run.usesMachineIo()) {
                            pendingMove = new PendingMove(open, target, countTargetInPlayerInv(mc), takeItems * perCellMb);
                            transportWait = 0;
                        }
                        clicker.enqueueMoveExact(open, s, dst, takeItems);
                        // 读取槽位和第一次拿起必须在同一 tick 完成，防止管道在两者之间扩大源堆。
                        if (run.usesMachineIo()) dispatchPortClick(mc, open);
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
                    if (outputWindow != null) recordCollected(outputWindow.received(countTargetInPlayerInv(mc)));
                    if (UnifiedStorageBridge.isAe2MonitorableContainer(open)) {
                        if (!meCache.matches(mc, open, activePortPos)) {
                            failureReason = "收货结束前 ME 终端发生变化";
                            return Status.FAILED;
                        }
                        if (!meCache.observe(mc, open, activePortPos)) return Status.RUNNING;
                    } else StationRegistry.get().recordOpenStorageContainer(activePortPos, open);
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                updateCollectedDelta(mc);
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
                + stage.recipe.primaryOutput.displayName;
        return false;
    }

    private void saveBaseline(int count) {
        run.baselineOutputSnapshot.put(activePortPos, count);
        com.gtnhrts.FailureLog.event("投料前核对输出口 @" + activePortPos + " 原有=" + count
                + " " + stage.recipe.primaryOutput.displayName);
        GtnhRtsMod.LOG.info("[ProdLine] '{}' output @{} before feeding: {}x {}",
                line.name, activePortPos, count, stage.recipe.primaryOutput.displayName);
    }

    private boolean buildFeedQueue(Minecraft mc) {
        feedQueue.clear();
        Map<BlockPos3, Map<ItemKey, Integer>> grouped = new LinkedHashMap<>();
        // 先核对整批物品和流体，防止部分端口受保护时投了一半才发现进不去。
        for (Map<ItemKey, Integer> input : java.util.Arrays.asList(run.remainingItemsToLoad, run.remainingFluidsToLoad)) {
            for (Map.Entry<ItemKey, Integer> e : input.entrySet()) {
                if (e.getValue() <= 0) continue;
                ProductionLine.PortBinding pb = line.findBestInputPortFor(e.getKey());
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
            if (run.usesMachineIo() && sawFullInputPort) {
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
        if (firstLoad) {
            initHarvestTracker(mc);
        }
        return Status.DONE;
    }

    /** 每次确实从背包发出一组就记账。暂停后重建动作时，已交给管道的数量仍然有效。 */
    private void updateFedBatches() {
        run.machineIo().recordTransfer();
        run.emptyCollectVisits = 0;
        int fed = ProductionLineRecipeBridge.LineExecutionPolicy.computeFullyFedBatches(
                stage.batches, stage.consumedInputs, run.remainingItemsToLoad, run.remainingFluidsToLoad);
        int additional = fed - run.fedShadowBatches;
        if (additional <= 0) return;
        run.fedShadowBatches = fed;
        VirtualMachineShadow shadow = VirtualMachineShadowManager.get().getOrCreate(line);
        if (shadow == null) return;
        int tier = run.assignedStation != null ? run.assignedStation.tier : stage.recipe.minTier;
        int duration = VirtualMachineShadow.computeOverclockedDuration(stage.recipe.durationTicks, stage.recipe.minTier, tier);
        shadow.enqueueFedWork(stage.recipe.primaryOutput, stage.recipe.primaryOutputCount,
                stage.recipe.extraOutputs, duration, additional);
    }

    private List<ProductionLine.PortBinding> permittedOutputPorts() {
        List<ProductionLine.PortBinding> outputs = line.findOutputPortsFor(stage.recipe.primaryOutput);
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
        boolean allSynced = true;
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
                base = countMatching(snap.get(WorldStation.AE2_WIRELESS_POS), stage.recipe.primaryOutput);
            } else if (mc != null && mc.theWorld != null) {
                TileEntity te = mc.theWorld.getTileEntity(port.pos.x, port.pos.y, port.pos.z);
                boolean synced = te != null && StorageDrawerBridge.isClientSyncedStorage(te);
                if (!synced) allSynced = false;
                if (synced) {
                    base = countMatching(StorageDrawerBridge.readContents(te), stage.recipe.primaryOutput);
                } else {
                    base = countMatching(snap.get(port.pos), stage.recipe.primaryOutput);
                }
            } else {
                allSynced = false;
            }
            run.baselineOutputSnapshot.put(port.pos, base);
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
        updateCollectedDelta(mc);
        // 若产线尚未收齐目标产量，且玩家背包里还带着该产线剩余的补料输入，立即顺手补投进去！
        if ((!run.usesMachineIo() || run.usesExternalInput())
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
        updateCollectedDelta(mc);
        if (run.isComplete()) {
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
                    stage.recipe.primaryOutput.displayName);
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
            if (run.outputBlockedByInventory || !run.machineIo().stalledAfterEmptyVisit()) return Status.DONE;
            failureReason = line.name + " · " + (run.hasRemainingInputsToLoad()
                    ? RtsI18n.zhEn("输入箱长时间无法补料，请检查空位和物品过滤", "Cannot feed. Check input space and filters")
                    : RtsI18n.zhEn("输出箱长时间没有新成品，请检查机器、供能和管道方向", "Check machine, power and transfer direction"))
                    + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
            return Status.FAILED;
        }
        int maxEmpty = (line.mode == ProductionLine.Mode.PASSIVE) ? 24 : 12;
        if (run.emptyCollectVisits >= maxEmpty) {
            failureReason = "Production line '" + line.name + "' stalled (" + run.collectedOutput + "/"
                    + stage.expectedOutputCount + " " + stage.recipe.primaryOutput.displayName + ")";
            return Status.FAILED;
        }
        return Status.DONE;
    }

    private void reconcileShadowIfProxy(int liveCount) {
        if (line.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY) return;
        VirtualMachineShadow sh = VirtualMachineShadowManager.get().getOrCreate(line);
        if (sh != null) {
            ItemKey target = stage.recipe.primaryOutput;
            int added = Math.max(0, liveCount - run.baselineOutputSnapshot.getOrDefault(activePortPos, 0));
            sh.reconcileWithRealOutput(Map.of(target, added), target, stage.recipe.primaryOutputCount);
        }
    }

    /** 另一条管道提前送来的货也不能代替尚未投料的批次。 */
    int remainingToHarvest() {
        long expected = stage.expectedOutputCount;
        if (run.usesMachineIo()) {
            expected = Math.min(expected, (long) run.batchesAvailableForHarvest() * stage.recipe.primaryOutputCount);
        }
        return (int) Math.max(0, expected - run.collectedOutput);
    }

    void recordCollected(int taken) {
        if (!run.usesMachineIo()) return;
        taken = Math.min(taken, remainingToHarvest());
        if (taken <= 0) return;
        run.collectedOutput += taken;
        visitCollected += taken;
        run.machineIo().recordTransfer();
        run.emptyCollectVisits = 0;
        VirtualMachineShadow sh = VirtualMachineShadowManager.get().getByLineId(line.id);
        if (sh != null) {
            sh.recordHarvested(stage.recipe.primaryOutput, taken);
        }
    }

    /** 只监听本动作的窗口点击。拒绝时等服务端重发槽位，不重放旧点击队列。 */
    private boolean moveSettled(Minecraft mc, Container open) {
        if (receipt != null && receipt.rejected()) {
            clicker.clear();
            clearReceipt();
            transportWait = 0;
            resyncTicks = 5;
        }
        if (resyncTicks > 0) {
            resyncTicks--;
            return false;
        }
        // 同一组搬运中，前一次点击有可能因漏斗改变槽位而被拒绝。等回执再继续分堆。
        if (receipt != null && receipt.waiting()) {
            if (++transportWait >= 200) {
                failureReason = RtsI18n.zhEn("未收到服务器的物品转移确认，请核对箱子和背包 · ",
                        "Transfer unconfirmed. Check chest and inventory · ") + activePortPos;
                clearReceipt();
            }
            return false;
        }
        if (pendingMove != null && phase == Phase.HARVEST_TAKE_ITEMS && clicker.isIdle()
                && mc.thePlayer.inventory.getItemStack() != null) {
            // 服务器拒绝拿取时，整个源堆仍可能留在光标上，其中包含开工前就有的旧货。
            // 此时通用的清空光标逻辑会把旧货也放进背包，必须优先退回刚才的输出箱。
            TileEntity te = mc.theWorld.getTileEntity(activePortPos.x, activePortPos.y, activePortPos.z);
            ContainerSlotAdapter ports = ContainerSlotAdapter.inspect(open, null, te);
            Slot back = findDestinationSlot(ports.storageSlots, mc.thePlayer.inventory.getItemStack());
            if (back == null) {
                failureReason = RtsI18n.zhEn("输出箱已满，无法退回余料 · ", "No room to return output · ") + activePortPos;
                return false;
            }
            clicker.enqueueLeftClick(open, back.slotNumber);
        }
        if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
            if (pendingMove != null && run.usesMachineIo()) {
                dispatchPortClick(mc, open);
            } else {
                clicker.tick(mc);
            }
            return false;
        }
        if (pendingMove == null) return true;
        if (++transportWait < 3) return false;
        clearReceipt();
        return true;
    }

    private void dispatchPortClick(Minecraft mc, Container open) {
        transportWait = 0;
        if (receipt == null) receipt = PortClickReceipt.begin(mc.getNetHandler(), open.windowId);
        receipt.capture(() -> clicker.tick(mc));
    }

    private void clearReceipt() {
        if (receipt != null) {
            receipt.clear();
            receipt = null;
        }
    }

    private void confirmFeed(Minecraft mc) {
        PendingMove move = pendingMove;
        pendingMove = null;
        int inHand = countPlayerUnits(mc, move.key());
        ItemStack cursor = mc.thePlayer.inventory.getItemStack();
        if (cursor != null && ItemKeyAdapter.stackMatches(cursor, move.key())) {
            inHand += cursor.stackSize * (move.key().isFluid() ? resolveFluidPerContainerMb(cursor) : 1);
        }
        int delivered = move.delivered(inHand);
        if (delivered <= 0) {
            // 拒绝写入时不扣原料，也不在同一个窗口无限重试。
            sawFullInputPort = true;
            lastFullInputPortPos = activePortPos;
            phase = Phase.FEED_CLOSE;
            return;
        }
        Map<ItemKey, Integer> needs = feedQueue.get(feedPortIdx).getValue();
        needs.put(move.key(), Math.max(0, needs.get(move.key()) - delivered));
        decrementRunRemaining(move.key(), delivered);
        unitsFedThisVisit += delivered;
        if (run.usesMachineIo()) updateFedBatches();
        GtnhRtsMod.LOG.info("[ProdLine] Fed {}x {} into '{}' INPUT_PORT@{}",
                delivered, move.key().displayName, line.name, activePortPos);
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

    private void updateCollectedDelta(Minecraft mc) {
        if (initialTargetInvCount < 0 || checkingOutputs || mode == Mode.LOAD_ONLY || run.usesMachineIo()) return;
        int cur = countTargetInPlayerInv(mc);
        int delta = Math.max(0, cur - initialTargetInvCount);
        if (delta > visitCollected) {
            run.collectedOutput += (delta - visitCollected);
            visitCollected = delta;
            run.emptyCollectVisits = 0;
        }
    }

    private int countTargetInPlayerInv(Minecraft mc) {
        return countPlayerUnits(mc, stage.recipe.primaryOutput);
    }

    @Override
    public String getStatusText() {
        if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
            String action = checkingOutputs || checksBeforeDirectLoad() ? RtsI18n.zhEn("核对输出箱", "Checking output")
                    : (mode == Mode.LOAD_ONLY || didTopUpThisVisit)
                    ? RtsI18n.zhEn("投料", "Feeding") : RtsI18n.zhEn("收取成品", "Collecting");
            return line.name + " · " + action + " · " + stage.recipe.primaryOutput.displayName
                    + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
        }
        return (line.mode == ProductionLine.Mode.PASSIVE
                ? RtsI18n.zhEn("被动产线 ", "Passive Line ")
                : RtsI18n.zhEn("黑箱产线 ", "Black-Box Line "))
                + line.name + " -> " + stage.recipe.primaryOutput.displayName
                + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        clearReceipt();
        if (run.usesMachineIo() && checkingOutputs) run.baselineOutputSnapshot.clear();
        if (failureReason.isEmpty() && run.usesMachineIo() && pendingMove != null && mc != null && mc.thePlayer != null
                && pendingMove.window() == HeadlessContainerHelper.getOpenServerContainer(mc)) {
            if (phase == Phase.FEED_PUT_ITEMS) confirmFeed(mc);
            else if (phase == Phase.HARVEST_TAKE_ITEMS && outputWindow != null) {
                recordCollected(outputWindow.received(countTargetInPlayerInv(mc)));
            }
            pendingMove = null;
        }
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
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
