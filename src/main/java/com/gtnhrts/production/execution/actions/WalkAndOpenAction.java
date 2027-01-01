package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.open.ApproachCandidates;
import com.gtnhrts.interaction.open.StorageOpenPolicy;
import com.gtnhrts.building.projection.BlueprintMachineConfig;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.world.RemoteMteGuiProbe;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.PortableGrid;
import com.gtnhrts.navigation.api.Rotation;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.pathing.FlightMotion;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.pathing.MobilityMath;
import com.gtnhrts.navigation.world.MinecraftWorldView;
import java.util.List;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.interaction.window.InventoryReturnSync;
import com.gtnhrts.interaction.window.NativeGuiOpenAttempt;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidContainerRegistry;
import net.minecraftforge.fluids.IFluidContainerItem;

/**
 * 通过导航系统合法引导玩家走到 {@code targetPos} 的原版触及距离内，
 * 瞄准方块的无遮挡可见表面发送右键点击，并等待其服务端 Container GUI 打开。
 */
public final class WalkAndOpenAction implements IExecutionStep {
    private enum Phase {
        INIT,
        WALKING,
        OPENING,
        WAITING_GUI
    }

    public static final int MAX_DRIFT_RETRIES = 4;

    private final BlockPos3 targetPos;
    private final String label;
    private final NativeGuiOpenAttempt<net.minecraft.inventory.Container> exactOpen;
    private ForgeDirection coverSide;
    private BlueprintMachineConfig.InitialSync machineSync;
    private RemoteMteGuiProbe.Read remote;
    private boolean triedRemote;
    private boolean panelOnly;
    private boolean partialSync, nearbyOnly;

    /** Only callers which inspect the panel may own a remote window. */
    WalkAndOpenAction usePanelOnly() {
        panelOnly = true;
        return this;
    }

    static WalkAndOpenAction powerMachine(BlockPos3 pos, String label, BlockPos3 hint, boolean nearby) {
        var sync = nearby ? new BlueprintMachineConfig.InitialSync(pos, "powerSwitch")
                : new BlueprintMachineConfig.InitialSync(pos, "powerSwitch", "powerfail", "hasError");
        var step = new WalkAndOpenAction(pos, label, hint, sync.attempt);
        step.machineSync = sync;
        step.partialSync = true;
        step.nearbyOnly = nearby;
        return step;
    }

    BlueprintMachineConfig.InitialSync readings() { return machineSync; }

    boolean ownsMachineWindow(net.minecraft.inventory.Container open) {
        return machineSync != null && machineSync.attempt.accepted(open);
    }

    boolean powerSynced(net.minecraft.inventory.Container open) {
        return machineSync != null && machineSync.powerSynced(open);
    }
    private int borrowedSlot = -1, parkedSlot = -1;
    private int handSettle;
    private ItemStack parkedStack, borrowedStack;
    private BlockPos3 nextTargetHint;
    private Phase phase = Phase.INIT;
    private int waitTicks;
    private int asyncSyncWaitTicks;
    private int openSettleTicks;
    private int openRetries;
    private StorageOpenPolicy storage;
    private NativeGuiOpenAttempt<net.minecraft.inventory.Container> trackedOpen;
    private net.minecraft.inventory.Container receivedWindow;
    private boolean interruptedStorageSync;

    boolean interruptedStorageSync() { return interruptedStorageSync; }
    boolean receivedStorageWindow() { return receivedWindow != null; }
    private TileEntity requestedTile;
    private OpeningInventory openingInventory;
    private int tileSyncTicks;
    private boolean retriedWrongWindow;
    private int reservedSlot = -1;

    void reservePlayerSlot(int slot) {
        reservedSlot = slot;
    }
    private int driftRetries;
    private int interruptedRetries;
    private Goal walkingGoal;
    private BlockPos3 lastOpenFeet;
    private boolean startedWithUnloadedTarget;
    private boolean triedAdjacentFallback;
    private boolean checkedFullReach;
    private int vantageIndex = 0;
    private String lastTileName = "";
    private String lastOpenContainer = "";
    private String lastUse = "";
    private boolean windowTimedOut;
    private ApproachCandidates approaches;
    private String failureReason = "";
    private boolean approachFailed;
    private boolean inspection;
    private boolean preferWalkExit;
    private List<BlockPos3> furnacePorts = List.of();
    private List<BlockPos3> furnaceInputs = List.of();
    private boolean sessionManagesWindow;
    private boolean checkTeamClaim;

    /** 就地核对时只允许打开手边的容器，不发起寻路。 */
    void requireReachableStand() {
        inspection = true;
        nearbyOnly = true;
        usePanelOnly();
    }

    /** 高炉检查后还要去下一口，步行时让寻路器选有出路的落脚点。 */
    void preferWalkExit() {
        preferWalkExit = true;
    }

    void preferFurnaceStand(ActiveMachineRun run) {
        if (!run.assignedStation.isBlastFurnace() || targetPos.y != run.assignedStation.pos.y) return;
        furnaceInputs = run.parallel == null ? run.assignedStation.inputBuses : run.parallel.buses;
        if (furnaceInputs.isEmpty()) return;
        var ports = new java.util.LinkedHashSet<BlockPos3>();
        var members = run.parallel == null ? List.of(run.assignedStation) : run.parallel.members;
        for (var member : members) {
            ports.add(member.pos);
            ports.addAll(member.inputBuses);
            ports.addAll(member.inputHatches);
            ports.addAll(member.outputBuses);
            ports.addAll(member.outputHatches);
        }
        furnacePorts = List.copyOf(ports);
    }

    boolean approachingStorage() {
        return inspection && phase == Phase.WALKING && openRetries == 0;
    }

    /** 在首次发出开窗请求之前已穷尽可达站位。等待回包超时不属于这种失败。 */
    public boolean failedBeforeOpen() {
        return approachFailed && openRetries == 0;
    }

    public WalkAndOpenAction(BlockPos3 targetPos, String label) {
        this(targetPos, label, null);
    }

    /** GT 只在玩家潜行且空手时打开该面的覆盖板界面。 */
    public static WalkAndOpenAction forCover(BlockPos3 pos, ForgeDirection side,
                                             NativeGuiOpenAttempt<net.minecraft.inventory.Container> attempt) {
        if (side == null || side == ForgeDirection.UNKNOWN) throw new IllegalArgumentException("覆盖板朝向无效");
        WalkAndOpenAction step = new WalkAndOpenAction(pos, "覆盖板 " + side, null, attempt);
        step.coverSide = side;
        return step;
    }

    /** 采集和校验机器时不要触发覆盖板的右键操作。普通合成沿用原来的选面逻辑。 */
    public static WalkAndOpenAction blueprintMachine(BlockPos3 pos, String label, String... controls) {
        BlueprintMachineConfig.InitialSync sync = new BlueprintMachineConfig.InitialSync(pos, controls);
        WalkAndOpenAction step = new WalkAndOpenAction(pos, label, null, sync.attempt);
        step.machineSync = sync;
        return step;
    }

    private InputOverrideHandler.AimHit findAim(Minecraft mc) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (MinecraftWorldView.liveStops(mc.theWorld).isDoorway(feet.x,feet.y,feet.z)) return null;
        if (coverSide != null) return UseItemOnBlockAction.resolveGtCoverAim(mc, targetPos, coverSide);
        InputOverrideHandler.AimHit hit = InputOverrideHandler.findReachableBlockHit(mc, targetPos);
        if (machineSync == null) return hit;
        TileEntity te = mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z);
        if (hit != null && !GtMachineInspector.hasGregTechCoverAtSide(te, ForgeDirection.getOrientation(hit.hit.sideHit))) {
            return hit;
        }
        for (ForgeDirection side : ForgeDirection.VALID_DIRECTIONS) {
            if (GtMachineInspector.hasGregTechCoverAtSide(te, side)) continue;
            hit = InputOverrideHandler.findReachableBlockSideHit(mc, targetPos, side, false);
            if (hit != null) return hit;
        }
        return null;
    }

    public WalkAndOpenAction(BlockPos3 targetPos, String label, BlockPos3 nextTargetHint) {
        this(targetPos, label, nextTargetHint, null);
    }

    /** 自动访问实体设备时持续核对领地。蓝图核验和手动操作沿用各自的授权路径。 */
    public static WalkAndOpenAction automatic(BlockPos3 targetPos, String label, BlockPos3 nextTargetHint) {
        WalkAndOpenAction action = new WalkAndOpenAction(targetPos, label, nextTargetHint);
        action.checkTeamClaim = !WorldStation.isZeroWalkVirtualStorage(targetPos);
        return action;
    }

    static WalkAndOpenAction storage(BlockPos3 targetPos, String label, BlockPos3 nextTargetHint) {
        WalkAndOpenAction action = automatic(targetPos, label, nextTargetHint);
        if (!WorldStation.isZeroWalkVirtualStorage(targetPos)) {
            action.storage = new StorageOpenPolicy(RtsConfig.storageOpenTimeoutTicks, RtsConfig.storageOpenRetries);
            action.trackedOpen = new NativeGuiOpenAttempt<>((gui, window) -> action.matchesTargetWindow(window));
        }
        return action;
    }

    private boolean matchesTargetWindow(net.minecraft.inventory.Container window) {
        if (openingInventory != null) return openingInventory.matchesWindow(window);
        if (requestedTile == null || requestedTile.isInvalid()) return false;
        if (window instanceof com.cleanroommc.modularui.screen.ModularContainer modular
                && modular.getGuiData() instanceof com.cleanroommc.modularui.factory.PosGuiData data) {
            return data.getTileEntity() == requestedTile;
        }
        // 原版箱子回包只带窗口类型和大小，无法从客户端还原坐标。
        if (requestedTile instanceof TileEntityFurnace) {
            return window instanceof net.minecraft.inventory.ContainerFurnace;
        }
        if (requestedTile instanceof TileEntityChest) {
            return window instanceof net.minecraft.inventory.ContainerChest;
        }
        if (requestedTile.getClass() == net.minecraft.tileentity.TileEntityHopper.class)
            return window instanceof net.minecraft.inventory.ContainerHopper;
        if (CompartmentProxyHelper.isCraftingStationTile(requestedTile)
                || CompartmentProxyHelper.isCraftingStationContainer(window)) {
            return CompartmentProxyHelper.matchesCraftingStationTile(window, requestedTile);
        }
        if (CompartmentProxyHelper.isBinnieContainer(window)
                || com.gtnhrts.world.StationRegistry.isBinnieCompartmentTile(requestedTile)) {
            return CompartmentProxyHelper.matchesBinnieTargetTile(window, requestedTile);
        }
        return !UnifiedStorageBridge.isAe2TerminalOrChest(requestedTile)
                || UnifiedStorageBridge.isAe2MonitorableContainer(window);
    }

    private int waitBudget() {
        return storage == null ? HeadlessContainerHelper.MACHINE_OPEN_TICKS : storage.timeout(openRetries);
    }

    /** 走近途中单箱可能刚拼成双箱。每次发右键前按实物核对，避免沿用旧单箱的授权。 */
    boolean canOpenChest(World world, StorageAccessConfig access) {
        return access.inStorageRange(targetPos, null)
                && InspectionVisit.chestMatches(world, targetPos, access.chestPartner(targetPos));
    }

    boolean hasTeamAccess() {
        // null 只校验静态领地，未安装 ServerUtilities 时仍由原操作决定附近范围和中心。
        return !checkTeamClaim || StorageAccessConfig.get().workChunks().contains(null, targetPos);
    }

    WalkAndOpenAction(BlockPos3 targetPos, String label, BlockPos3 nextTargetHint,
                      NativeGuiOpenAttempt<net.minecraft.inventory.Container> exactOpen) {
        this.targetPos = targetPos;
        this.label = label;
        this.nextTargetHint = nextTargetHint;
        this.exactOpen = exactOpen;
    }

    public void setNextTargetHint(BlockPos3 nextTargetHint) {
        this.nextTargetHint = nextTargetHint;
    }

    public BlockPos3 getNextTargetHint() {
        return nextTargetHint;
    }

    private final CoverSpace coverSpace = new CoverSpace();

    @Override public boolean needsEmptySlotForCover() { return coverSpace.requested; }

    static final class CoverSpace {
        static final String FULL = "打开覆盖板需要一个空背包格，请腾出一格";
        private boolean requested;

        Status blocked(boolean cover, boolean full, boolean safe) {
            if (!cover || !full || !safe || requested) return Status.FAILED;
            requested = true;
            return Status.RUNNING;
        }

        void ready() { requested = false; }
    }

    public BlockPos3 getTargetPos() {
        return targetPos;
    }

    @Override
    public Status tick(Minecraft mc) {
        Phase before = phase;
        Status result = advance(mc);
        // A target already in reach needs no extra walking tick. Only advance
        // into OPENING once, never retry a sent request in the same tick.
        if (result == Status.RUNNING && phase == Phase.OPENING && (before == Phase.INIT || before == Phase.WALKING)
                && !HeadlessContainerHelper.isServerContainerOpen(mc)) result = advance(mc);
        if (result != Status.RUNNING) HeadlessContainerHelper.retireStorageOpen(trackedOpen);
        return result;
    }

    boolean remoteCandidate(Minecraft mc) {
        return panelOnly && !triedRemote && coverSide == null && (exactOpen == null || machineSync != null)
                && mc.theWorld.provider != null && mc.theWorld.blockExists(targetPos.x, targetPos.y, targetPos.z)
                && mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z)
                instanceof gregtech.api.metatileentity.BaseMetaTileEntity;
    }

    private Status advance(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Player not in world";
            return Status.FAILED;
        }

        PortableGrid grid = PortableGrid.at(targetPos);
        if (grid != null) return openPortable(mc, grid);
        if (WorldStation.AE2_WIRELESS_POS.equals(targetPos)) return openWireless(mc);
        if (!hasTeamAccess()) {
            failureReason = RtsI18n.zhEn("目标不在已同步的本队领地内，已停止访问",
                    "Target outside synced team claims. Access stopped.");
            if (phase != Phase.INIT || remote != null) cancel(mc);
            return Status.FAILED;
        }
        if (remote != null) {
            if (remote.pending(mc, null)) return Status.RUNNING;
            var request = remote;
            remote = null;
            if (request.opened() != null) {
                machineSync = request.controls();
                receivedWindow = request.opened();
                return Status.DONE;
            }
            // 尚未点击任何槽位，服务端未提供可操作的窗口才转普通开窗。
            if (HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return Status.RUNNING;
        }
        if (trackedOpen != null) {
            if (HeadlessContainerHelper.isPlayerOwnedWindow(mc)) return Status.RUNNING;
            if (requestedTile != null && !sameTarget(mc.theWorld)) {
                // Block and tile updates can land in separate ticks. Wait on the original
                // request without sending another right-click or touching any slots.
                if (storage != null && ++tileSyncTicks <= Math.min(waitBudget(), 20)) return Status.RUNNING;
                failureReason = RtsI18n.zhEn("开窗期间容器被替换或卸载 ", "Container replaced or unloaded ") + targetPos;
                return Status.FAILED;
            }
            tileSyncTicks = 0;
            var window = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (window != null && phase != Phase.INIT && !trackedOpen.accepted(window)) {
                var hidden = HeadlessContainerHelper.getActiveHeadlessGui();
                // No slot has been touched. Discard only a window owned by automation.
                if (!retriedWrongWindow && phase == Phase.WAITING_GUI && receivedWindow == null
                        && hidden != null && hidden.inventorySlots == window
                        && mc.thePlayer.inventory.getItemStack() == null && !ClickReceipts.live().unsettled()) {
                    retriedWrongWindow = true;
                    HeadlessContainerHelper.retireStorageOpen(trackedOpen);
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    phase = Phase.INIT;
                    com.gtnhrts.FailureLog.event("旧窗口迟到，重新定位 " + label + "@" + targetPos);
                    return Status.RUNNING;
                }
                failureReason = RtsI18n.zhEn("收到与本次请求不符的容器窗口 ", "Unexpected container window ") + targetPos;
                return Status.FAILED;
            }
            if (receivedWindow != null && window != receivedWindow) {
                interruptedStorageSync = storage != null && window == null
                        && !UnifiedStorageBridge.isAe2MonitorableContainer(receivedWindow);
                failureReason = "Container closed or replaced while synchronizing @" + targetPos;
                return Status.FAILED;
            }
            // 首次请求的回包可能在换站位或下一次右键前到达。沿用该窗口，避免第二次打开覆盖它。
            if (openRetries > 0 && window != null && phase != Phase.WAITING_GUI) {
                if (phase == Phase.WALKING) NavigationEngine.get().cancel();
                phase = Phase.WAITING_GUI;
                waitTicks = 0;
            }
        }
        switch (phase) {
            case INIT: {
                com.gtnhrts.FailureLog.event("准备打开 " + label + "@" + targetPos);
                // 出发寻路前先关闭任何无关的服务端容器（绝不关闭 RTS 自身的 BuilderScreen！）
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                if (remoteCandidate(mc)) {
                    triedRemote = true;
                    remote = RemoteMteGuiProbe.Read.forInspection(targetPos, machineSync);
                    if (remote.pending(mc, null)) return Status.RUNNING;
                    remote = null;
                }
                InputOverrideHandler.AimHit directHit = findAim(mc);
                double initHorizSpeed = Math.hypot(mc.thePlayer.motionX, mc.thePlayer.motionZ);
                NavigationEngine nav = NavigationEngine.get();
                boolean steady = !nav.settlingFlight(mc) && (!nav.isActuallyFlying(mc)
                        || com.gtnhrts.navigation.pathing.FlightMotion.settled(initHorizSpeed, mc.thePlayer.motionY));
                if (directHit != null && steady && (isWithinSafeEarlyCancelMargin(mc, directHit) || initHorizSpeed <= 0.03D)) {
                    NavigationEngine.get().cancel();
                    phase = Phase.OPENING;
                    return Status.RUNNING;
                }
                return startApproach(mc);
            }

            case WALKING: {
                // 若初始时 targetPos 位于未加载区块，如今走近后区块已加载，则升级一次为带视线（LOS）的复合目标
                if (startedWithUnloadedTarget
                        && mc.theWorld.blockExists(targetPos.x, targetPos.y, targetPos.z)
                        && InputOverrideHandler.getPlayerFeet(mc.thePlayer).distSq(targetPos) <= 28.0D * 28.0D) {
                    startedWithUnloadedTarget = false;
                    return startApproach(mc);
                }

                NavigationEngine nav = NavigationEngine.get();
                NavigationEngine.State st = nav.getState();
                boolean arrived = st == NavigationEngine.State.ARRIVED;
                // 路过高处或正在下台阶时也可能短暂看见目标。不要在选定的落脚点之前撤掉路线。
                if (walkingGoal instanceof Goals.VisibleStand stand && stand.preferDestination() && nav.isBusy())
                    return Status.RUNNING;
                // 右键超时后必须先走到新站位，否则原地仍有视线会立即取消新路线。
                boolean stableReach = !nav.settlingFlight(mc) || !inspection && mc.thePlayer.capabilities.isFlying
                        && com.gtnhrts.navigation.pathing.FlightMotion.settled(
                        Math.hypot(mc.thePlayer.motionX, mc.thePlayer.motionZ), mc.thePlayer.motionY)
                        && walkingGoal.canStopAt(MinecraftWorldView.liveStops(mc.theWorld),
                        InputOverrideHandler.getPlayerFeet(mc.thePlayer));
                if ((openRetries == 0 || arrived) && stableReach) {
                    InputOverrideHandler.AimHit hit = findAim(mc);
                    if (hit != null && (arrived || isWithinSafeEarlyCancelMargin(mc, hit))) {
                        if (!arrived) nav.cancel();
                        phase = Phase.OPENING;
                        return Status.RUNNING;
                    }
                }
                if (nav.isBusy()) return Status.RUNNING;

                BlockPos3 endpoint = nav.getLastEndpoint();
                boolean noPath = nav.failedToFindPath();
                if (approachingStorage() && (noPath || st == NavigationEngine.State.FAILED)) return noApproach();
                if (!noPath && (endpoint == null || !walkingGoal.isInGoal(endpoint))) {
                    // 导航被取消或分段执行中断，尚不能判定这批站位不可达。
                    if (++interruptedRetries > 2) {
                        if (tryAnotherApproach(mc, endpoint, false)) return Status.RUNNING;
                        approachFailed = true;
                        failureReason = "导航多次中断 " + label + " @" + targetPos + " " + nav.getLastFailureReason();
                        return Status.FAILED;
                    }
                    walkTo(walkingGoal);
                    return Status.RUNNING;
                }
                if (tryAnotherApproach(mc, endpoint, noPath)) return Status.RUNNING;
                if ((storage != null || machineSync != null) && !checkedFullReach
                        && !(walkingGoal instanceof Goals.VisibleStand)) {
                    checkedFullReach = true;
                    if (mc.theWorld.blockExists(targetPos.x, targetPos.y, targetPos.z)
                            && mc.theWorld.isAirBlock(targetPos.x, targetPos.y, targetPos.z)) {
                        approachFailed = true;
                        failureReason = label + " @" + targetPos + RtsI18n.zhEn(" 原位置是空气，请检查绑定位置",
                                " is missing. Check the binding");
                        return Status.FAILED;
                    }
                    var newStands = fullReachStands(mc);
                    if (!newStands.isEmpty()) {
                        approaches = new ApproachCandidates(newStands, newStands);
                        walkTo(approachGoal(mc, newStands));
                        return Status.RUNNING;
                    }
                }
                if (!inspection && !triedAdjacentFallback) {
                    triedAdjacentFallback = true;
                    walkTo(new Goals.GoalAdjacentBlock(targetPos));
                    return Status.RUNNING;
                }
                approachFailed = true;
                if (arrived) {
                    failureReason = machineSync != null ? "无法点击机器，请留出一个未贴覆盖板的可见面 " + targetPos
                            : label + " @" + targetPos + RtsI18n.zhEn(" 没有能碰到的露出面，请检查位置和遮挡",
                                    " has no reachable face. Check its position and obstructions");
                } else {
                    failureReason = "Cannot path to " + label + " @" + targetPos + ": " + nav.getLastFailureReason();
                }
                return Status.FAILED;
            }

            case OPENING: {
                if (handSettle > 0) {
                    handSettle--;
                    return Status.RUNNING;
                }
                if (ClickReceipts.live().unsettled() || InventoryReturnSync.waitingToOpen(mc.thePlayer)
                        || mc.thePlayer.inventory.getItemStack() != null) return Status.RUNNING;
                InputOverrideHandler.AimHit aim = findAim(mc);
                if (aim == null) {
                    // 因惯性滑出触及范围；限制最大重试次数，严防动量来回震荡导致死循环
                    driftRetries++;
                    com.gtnhrts.FailureLog.event("滑出触及范围重走 #" + driftRetries + " " + label + "@" + targetPos);
                    if (driftRetries > MAX_DRIFT_RETRIES) {
                        failureReason = "Repeatedly drifted out of reach of " + label + " @" + targetPos;
                        return Status.FAILED;
                    }
                    if (openRetries > 0 && walkingGoal != null) walkTo(walkingGoal);
                    else return startApproach(mc);
                    return Status.RUNNING;
                }
                int playerSelection = mc.thePlayer.inventory.currentItem;
                try {
                    boolean ready = coverSide != null ? selectEmptyHand(mc) : selectSafeInteractionHotbarSlot(mc);
                    // 刚从箱子取出的物品可能在换位同一帧又同步到手上。等换位确认后再看实际选中格。
                    if (handSettle > 0) return Status.RUNNING;
                    if (!ready) {
                        if (InventoryReturnSync.waiting(mc.thePlayer)) return Status.RUNNING;
                        failureReason = coverSide != null ? RtsI18n.zhEn(CoverSpace.FULL, "Free one inventory slot to open the cover")
                                : RtsI18n.zhEn("请腾出一个可安全开机的快捷栏位置", "Free a safe hotbar slot to open")
                                        + " " + label + " @" + targetPos;
                        Status blocked = coverSpace.blocked(coverSide != null,
                                mc.thePlayer.inventory.getFirstEmptyStack() < 0,
                                borrowedSlot < 0 && openRetries == 0 && mc.thePlayer.inventory.getItemStack() == null);
                        if (blocked == Status.RUNNING) phase = Phase.INIT;
                        return blocked;
                    }
                    if (coverSpace.requested) failureReason = "";
                    coverSpace.ready();
                    TileEntity openingTe = mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z);
                if (storage != null && openingTe != null
                        && com.gtnhrts.world.StationRegistry.StorageTilePolicy.excluded(openingTe.getClass().getName())) {
                    failureReason = RtsI18n.zhEn("此方块不是可存取的仓库 ", "Not a storage inventory ") + targetPos;
                    return Status.FAILED;
                }
                    if (storage != null && GtMachineInspector.usesSeparatePorts(openingTe)) {
                        failureReason = RtsI18n.zhEn("主控制器不是仓储，请选择进出料口 ", "Select an I/O port, not the controller ") + targetPos;
                        return Status.FAILED;
                    }
                    if (storage != null && (openingTe == null || openingTe.isInvalid())) {
                        failureReason = RtsI18n.zhEn("开箱目标不可用 ", "Storage is unavailable ") + targetPos;
                        return Status.FAILED;
                    }
                    if (openingTe instanceof TileEntityChest && (openingTe.isInvalid()
                            || !canOpenChest(mc.theWorld, StorageAccessConfig.get()))) {
                        failureReason = RtsI18n.zhEn("无法确认箱子范围或配对，请刷新设备后重试",
                                "Cannot verify chest access or pairing. Refresh devices and retry.");
                        cancel(mc);
                        return Status.FAILED;
                    }
                    lastTileName = openingTe != null ? openingTe.getClass().getSimpleName() : "none";
                    lastOpenFeet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    Runnable open = () -> {
                        if (coverSide == null) {
                            ItemStack held = mc.thePlayer.getCurrentEquippedItem();
                            boolean handled = NavigationEngine.get().input().rightClickBlockNow(mc, aim);
                            lastUse = " hand=" + (held == null ? "empty" : net.minecraft.item.Item.getIdFromItem(held.getItem())
                                    + "@" + held.getItemDamage()) + " side=" + aim.hit.sideHit
                                    + " sneak=" + mc.thePlayer.isSneaking() + " clientHandled=" + handled;
                        } else {
                            NavigationEngine.get().input().faceInteraction(mc.thePlayer, aim.rotation);
                            InputOverrideHandler.syncPlayerPosAndLookPacket(mc, aim.rotation);
                            InputOverrideHandler.rightClickBlockWithSneak(mc, null, targetPos.x, targetPos.y, targetPos.z,
                                    aim.hit.sideHit, aim.hit.hitVec, true);
                        }
                    };
                    // A late response to the first right click must never compete with a second one.
                    // Keep mod-specific workbenches, covers, terminals and wireless access on their own protocols.
                    if (exactOpen == null && openingTe != null && (openingTe.getClass() == TileEntityChest.class
                            || openingTe.getClass() == TileEntityFurnace.class)) {
                        if (trackedOpen == null) trackedOpen = new NativeGuiOpenAttempt<>((gui, window) -> matchesTargetWindow(window));
                        trackedOpen.trackBlockUse(mc.getNetHandler(), targetPos);
                    }
                    if (trackedOpen == null) HeadlessContainerHelper.runAutoContainerOpen(exactOpen, open);
                    else {
                        requestedTile = openingTe;
                        openingInventory = OpeningInventory.capture(openingTe, targetPos);
                        HeadlessContainerHelper.runStorageOpen(trackedOpen, waitBudget(), open);
                    }
                } finally {
                    if (mc.thePlayer.inventory.currentItem != playerSelection) {
                        mc.thePlayer.inventory.currentItem = playerSelection;
                        mc.playerController.updateController();
                    }
                }
                waitTicks = 0;
                asyncSyncWaitTicks = 0;
                openSettleTicks = 0;
                phase = Phase.WAITING_GUI;
                return Status.RUNNING;
            }

            case WAITING_GUI: {
                if (HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    net.minecraft.inventory.Container open =
                            HeadlessContainerHelper.getOpenServerContainer(mc);
                    if (trackedOpen != null) receivedWindow = open;
                    if (machineSync != null) {
                        if (!machineSync.attempt.accepted(open)) {
                            failureReason = RtsI18n.zhEn("未打开本次请求的 GT 机器界面 ",
                                    "Requested GT machine window not received ") + targetPos;
                            return Status.FAILED;
                        }
                        if ((!partialSync || nearbyOnly) && !machineSync.ready()
                                || partialSync && machineSync.recognizes(open, "itemAutoOutput")
                                && machineSync.received(open, "itemAutoOutput") == null) {
                            if (++waitTicks <= 80) return Status.RUNNING;
                            failureReason = RtsI18n.zhEn("等待服务端同步机器配置超时 ",
                                    "Timed out waiting for machine controls ") + targetPos;
                            return Status.FAILED;
                        }
                    }
                    if (openingInventory != null && !com.gtnhrts.interaction.window.ChestWindowSync.received(open)) {
                        if (++waitTicks <= waitBudget()) return Status.RUNNING;
                        interruptedStorageSync = storage != null;
                        failureReason = RtsI18n.zhEn("等待容器库存同步超时 ", "Inventory sync timed out ") + targetPos;
                        return Status.FAILED;
                    }
                    if (HeadlessContainerHelper.isAsyncSlotSyncPending(open, asyncSyncWaitTicks)) {
                        asyncSyncWaitTicks++;
                        openSettleTicks = 0;
                        return Status.RUNNING;
                    }
                    // 在收到 S2DPacketOpenWindow / SLOT_REG 后短暂等待，让 S30PacketWindowItems / MUI 同步包填满容器槽位
                    openSettleTicks++;
                    if (openSettleTicks >= 3 || machineSync != null && !partialSync
                            || com.gtnhrts.interaction.window.ChestWindowSync.received(open)) {
                        lastOpenContainer = open.getClass().getSimpleName() + "#" + open.windowId
                                + "(" + open.inventorySlots.size() + "格)";
                        com.gtnhrts.FailureLog.event("已打开 " + label + "@" + targetPos
                                + " container=" + lastOpenContainer
                                + (lastTileName.isEmpty() ? "" : " tile=" + lastTileName));
                        return Status.DONE;
                    }
                    return Status.RUNNING;
                }
                openSettleTicks = 0;
                waitTicks++;
                if (waitTicks > waitBudget()) {
                    openRetries++;
                    String curContainer = mc.thePlayer.openContainer == null ? "null"
                            : mc.thePlayer.openContainer.getClass().getSimpleName() + "#" + mc.thePlayer.openContainer.windowId;
                    boolean retry = storage == null ? !nearbyOnly && openRetries < 3 : storage.retry(openRetries, receivedWindow != null);
                    boolean waitForFirst = retry && trackedOpen != null && !trackedOpen.canRepeatBlockUse(mc.getNetHandler());
                    com.gtnhrts.FailureLog.event((waitForFirst ? "继续等待原开窗 #" : retry ? "打开超时重试 #" : "打开超时停止 #")
                            + openRetries + " " + label + "@" + targetPos
                            + " wait=" + waitTicks + " tile=" + lastTileName + " curContainer=" + curContainer + lastUse);
                    if (!retry) {
                        windowTimedOut = true;
                        failureReason = "Timed out opening GUI of " + label + " @" + targetPos
                                + (storage == null ? "" : " (" + openRetries + RtsI18n.zhEn(" 次尝试)", " attempts)"));
                        return Status.FAILED;
                    }
                    if (waitForFirst) {
                        // Spend the next bounded retry interval waiting for the original response.
                        // A server that omits block updates can still open normally, but gets no blind repeat.
                        waitTicks = 0;
                        return Status.RUNNING;
                    }
                    if (storage != null && openRetries == 1 && findAim(mc) != null) {
                        phase = Phase.OPENING;
                        return Status.RUNNING;
                    }
                    // 若在当前格子右键未能打开 GUI，进一步贴近到更近的无遮挡视线站位格重试
                    if (!tryAnotherApproach(mc, lastOpenFeet, false)) phase = Phase.OPENING;
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private boolean isWithinSafeEarlyCancelMargin(Minecraft mc, InputOverrideHandler.AimHit hit) {
        if (hit == null || hit.hit == null || hit.hit.hitVec == null) return false;
        double rawReach = mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5D;
        net.minecraft.util.Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        double dx = hit.hit.hitVec.xCoord - eye.xCoord;
        double dy = hit.hit.hitVec.yCoord - eye.yCoord;
        double dz = hit.hit.hitVec.zCoord - eye.zCoord;
        double hitDistSq = dx * dx + dy * dy + dz * dz;
        double horizSpeed = Math.hypot(mc.thePlayer.motionX, mc.thePlayer.motionZ);
        return MobilityMath.canEarlyCancelWalkForOpen(hitDistSq, rawReach, horizSpeed);
    }

    private Status noApproach() {
        approachFailed = true;
        failureReason = RtsI18n.zhEn("没有可到达的开箱位置 ", "No reachable position to open ") + targetPos;
        return Status.FAILED;
    }

    private Status startApproach(Minecraft mc) {
        if (nearbyOnly) return noApproach();
        if (!mc.theWorld.blockExists(targetPos.x, targetPos.y, targetPos.z)) {
            if (inspection) return noApproach();
            startedWithUnloadedTarget = true;
            walkTo(new Goals.GoalGetToBlock(targetPos));
            return Status.RUNNING;
        }
        startedWithUnloadedTarget = false;
        approaches = standPositions(mc, false);
        if (inspection && approaches.current().isEmpty()) return noApproach();
        walkTo(approaches.current().isEmpty() ? new Goals.GoalGetToBlock(targetPos) : approachGoal(mc, approaches.current()));
        return Status.RUNNING;
    }

    private static List<BlockPos3> visibleStands(Minecraft mc, BlockPos3 target, boolean excludeFeet, BlockPos3 hint) {
        var plan = InputOverrideHandler.computeLineOfSightVantagePlan(mc, target, excludeFeet, hint);
        var stops = MinecraftWorldView.liveStops(mc.theWorld);
        return plan.allRankedVantages.stream().filter(p -> !stops.isDoorway(p.x, p.y, p.z)).toList();
    }

    /** 无界面容器需要实际命中方块，不能仅凭走到附近就交互。 */
    static boolean walkToVisibleStand(Minecraft mc, BlockPos3 target, BlockPos3 hint) {
        var positions = visibleStands(mc, target, true, hint);
        if (positions.isEmpty()) positions = fullReachStands(mc, target, hint);
        if (positions.isEmpty()) return false;
        NavigationEngine.get().approach(new Goals.VisibleStand(target, java.util.Set.copyOf(positions), false),
                RtsConfig.allowPathBreakBlocks, RtsConfig.allowPathPlaceBlocks);
        return true;
    }

    /** 无界面方块仍须在到达后实际瞄准。目标没加载时先走近，下一次从可触及的站位中选。 */
    static void approachBlock(Minecraft mc, BlockPos3 target, boolean retry) {
        if (!retry && walkToVisibleStand(mc, target, null)) return;
        var stands = retry ? fullReachStands(mc, target, null) : List.<BlockPos3>of();
        NavigationEngine.get().approach(stands.isEmpty() ? new Goals.GoalGetToBlock(target)
                : new Goals.VisibleStand(target, java.util.Set.copyOf(stands), false));
    }

    private List<BlockPos3> fullReachStands(Minecraft mc) {
        return fullReachStands(mc, targetPos, nextTargetHint);
    }

    private static List<BlockPos3> fullReachStands(Minecraft mc, BlockPos3 targetPos, BlockPos3 nextTargetHint) {
        var stops = MinecraftWorldView.liveStops(mc.theWorld);
        return InputOverrideHandler.fullReachVantages(mc, targetPos, nextTargetHint)
                .stream().filter(p -> !stops.isDoorway(p.x, p.y, p.z)).toList();
    }

    private ApproachCandidates standPositions(Minecraft mc, boolean excludeFeet) {
        var ranked = visibleStands(mc, targetPos, excludeFeet, nextTargetHint);
        if ((storage != null || machineSync != null) && ranked.isEmpty()) ranked = fullReachStands(mc);
        // 八个高分站位可能全在楼下。将所有能点到机器的站位同时交给寻路器，由可达路线决定在哪层停。
        return new ApproachCandidates(ranked, ranked);
    }

    private Goal approachGoal(Minecraft mc, List<BlockPos3> positions) {
        Goals.WalkExit exit = null;
        if (preferWalkExit && nextTargetHint != null && !inspection && !NavigationEngine.get().canUseFlightVantages(mc)) {
            var stops = MinecraftWorldView.liveStops(mc.theWorld);
            var supported = new java.util.HashSet<BlockPos3>();
            for (var p : positions) if (stops.isSafeGround(p.x, p.y, p.z)) supported.add(p);
            exit = new Goals.WalkExit(nextTargetHint, supported);
        }
        List<BlockPos3> shared = List.of();
        if (!furnacePorts.isEmpty()) {
            var nav = NavigationEngine.get();
            boolean canFly = nav.canUseFlightVantages(mc);
            var stops = MinecraftWorldView.liveStops(mc.theWorld);
            double reach = InputOverrideHandler.vantageReach(mc);
            shared = BlastFurnaceStand.shared(targetPos, positions, furnacePorts, furnaceInputs, stand -> {
                boolean hover = canFly && nav.permitsFlight(stand.x, stand.y, stand.z);
                if (!hover && !stops.isSafeGround(stand.x, stand.y, stand.z)) return null;
                double y = hover ? stand.y + FlightMotion.HEIGHT_OFFSET
                        : InputOverrideHandler.resolveStandSurfaceY(mc.theWorld, stand.x, stand.y, stand.z);
                var eye = net.minecraft.util.Vec3.createVectorHelper(stand.x + .5, y + 1.62, stand.z + .5);
                return port -> mc.theWorld.blockExists(port.x, port.y, port.z)
                        && InputOverrideHandler.findReachableBlockHitFrom(mc.theWorld, eye, port, reach) != null;
            });
        }
        return new Goals.VisibleStand(targetPos, java.util.Set.copyOf(positions), inspection, exit, shared);
    }

    private void walkTo(Goal goal) {
        walkingGoal = goal;
        phase = Phase.WALKING;
        boolean hover = com.gtnhrts.RtsConfig.movementStrategy == com.gtnhrts.navigation.MovementStrategy.FLIGHT;
        var nav = NavigationEngine.get();
        nav.approach(goal, !inspection && RtsConfig.allowPathBreakBlocks,
                !inspection && RtsConfig.allowPathPlaceBlocks, !hover && RtsConfig.movementStrategy.canTakeOff());
    }

    private boolean tryAnotherApproach(Minecraft mc, BlockPos3 attempted, boolean noPath) {
        List<BlockPos3> next;
        if (approaches == null) {
            // 直接开箱失败时还没有候选表，只排除发出右键的那一格。
            approaches = standPositions(mc, false);
            next = attempted == null ? approaches.current() : approaches.advance(attempted, false);
        } else {
            next = approaches.advance(attempted, noPath);
        }
        if (next.isEmpty()) return false;
        vantageIndex++;
        walkTo(approachGoal(mc, next));
        return true;
    }

    @Override
    public String diagnosticDetail() {
        return "打开 " + label + "@" + targetPos + " phase=" + phase + " wait=" + waitTicks
                + " retries=" + openRetries + " driftRetries=" + driftRetries + " vantageIndex=" + vantageIndex
                + (lastTileName.isEmpty() ? "" : " tile=" + lastTileName)
                + (lastOpenContainer.isEmpty() ? "" : " open=" + lastOpenContainer);
    }

    @Override
    public String getStatusText() {
        if (storage != null && phase == Phase.WAITING_GUI) {
            return RtsI18n.trf("gtnhrts.action.waiting_gui", "Waiting for %s GUI", label)
                    + RtsI18n.zhEn(" · 尝试 ", " · Attempt ") + (openRetries + 1) + "/" + (storage.retries() + 1)
                    + " · " + waitTicks + "/" + waitBudget() + " tick";
        }
        switch (phase) {
            case WALKING: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.walking", "Walking to %s @%s", label, targetPos);
            case OPENING: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.opening", "Opening %s", label);
            case WAITING_GUI: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.waiting_gui", "Waiting for %s GUI", label);
            default: return com.gtnhrts.client.RtsI18n.trf("gtnhrts.action.preparing", "Preparing to visit %s", label);
        }
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    String recoveryProblem() {
        if (!windowTimedOut) return failureReason;
        return label + RtsI18n.zhEn(" · 已到达，未收到机器界面", " · In reach, no machine window received")
                + " @" + targetPos;
    }

    /** 作为会话开窗器时只撤销导航、请求和临时借位。由持有原窗口的会话决定是否关窗。 */
    void delegateWindowClosingToSession() {
        sessionManagesWindow = true;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (remote != null) {
            remote.cancel();
            remote = null;
        }
        NavigationEngine.get().cancel();
        if (trackedOpen != null) {
            HeadlessContainerHelper.retireStorageOpen(trackedOpen);
        } else if (phase == Phase.WAITING_GUI || phase == Phase.OPENING) {
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        }
        if (!sessionManagesWindow) HeadlessContainerHelper.closeServerContainerSafely(mc);
        restoreBorrowedHand(mc);
    }

    private int previousHand = -1, gridHand = -1;
    private int restoreTick = -1;

    static int portableWaitTicks(PortableGrid grid) {
        return HeadlessContainerHelper.MACHINE_OPEN_TICKS * (grid.backpack() ? 2 : 1);
    }

    private Status openPortable(Minecraft mc, PortableGrid grid) {
        var player = mc.thePlayer;
        var inventory = player.inventory;
        if (HeadlessContainerHelper.isPlayerOwnedWindow(mc) || inventory.getItemStack() != null)
            return portableFailure("请先核对手持物和当前窗口");
        if (phase == Phase.WAITING_GUI) {
            var window = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (window != null && window.windowId > 0 && trackedOpen.accepted(window)
                    && grid.matchesWindow(window.getClass().getName()))
                return Status.DONE;
            if (window != null) return portableFailure("随身工作台窗口不符 · " + window.getClass().getSimpleName());
            if (--waitTicks <= 0) return portableFailure("服务器尚未打开随身工作台");
            if (waitTicks == HeadlessContainerHelper.MACHINE_OPEN_TICKS)
                com.gtnhrts.FailureLog.event("仍在等同一次随身工作台请求 " + grid);
            return Status.RUNNING;
        }
        if (HeadlessContainerHelper.isServerContainerOpen(mc)) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.RUNNING;
        }
        if (InventoryReturnSync.waiting(player) || ClickReceipts.live().unsettled()) return Status.RUNNING;
        boolean worn = grid == PortableGrid.WORN;
        if (!worn && gridHand < 0) {
            if (BackpackStorageBridge.craftingGrid(inventory.mainInventory[targetPos.x], false) != grid)
                return portableFailure("随身工作台已换位，请重新规划");
            previousHand = inventory.currentItem;
            if (targetPos.x >= 9) {
                if (!HeadlessContainerHelper.swapMainInventoryToHotbar(mc, targetPos.x, 8))
                    return portableFailure("无法借用快捷栏打开随身工作台");
                parkedSlot = targetPos.x;
                parkedStack = ItemStack.copyItemStack(inventory.mainInventory[parkedSlot]);
            } else {
                inventory.currentItem = targetPos.x;
                mc.playerController.updateController();
            }
            gridHand = inventory.currentItem;
            handSettle = 3;
            return Status.RUNNING;
        }
        if (handSettle-- > 0) return Status.RUNNING;
        ItemStack stack = worn ? BackpackStorageBridge.wornAdventure(player) : inventory.getCurrentItem();
        if ((!worn && inventory.currentItem != gridHand) || BackpackStorageBridge.craftingGrid(stack, worn) != grid)
            return portableFailure("随身工作台已变化");
        trackedOpen = new NativeGuiOpenAttempt<>((gui, window) -> window != null
                && grid.matchesWindow(window.getClass().getName()));
        // Keep the hand and the same request until a delayed server GUI arrives.
        waitTicks = portableWaitTicks(grid);
        if (grid.backpack()) {
            // ItemAdventureBackpack ignores right-clicks aimed at blocks (including liquids).
            // In that case send its held-item GUI request without interacting with the block.
            if (!worn && InputOverrideHandler.rayTraceFromEye(mc.theWorld, InputOverrideHandler.getEyePosition(player),
                    new Rotation(player.rotationYaw, player.rotationPitch), 5.0, true) == null) {
                HeadlessContainerHelper.runStorageOpen(trackedOpen, waitTicks,
                        () -> mc.playerController.sendUseItem(player, mc.theWorld, stack));
            } else {
                boolean[] sent = {false};
                HeadlessContainerHelper.runStorageOpen(trackedOpen, waitTicks,
                        () -> sent[0] = BackpackStorageBridge.openAdventure(worn));
                if (!sent[0]) return portableFailure("探险背包未响应");
            }
        } else {
            Rotation aim = haloAim(mc, stack);
            if (aim == null) return portableFailure("无法确认合成环的工作台扇区，已取消右键");
            HeadlessContainerHelper.runAutoContainerOpen(trackedOpen,
                    () -> InputOverrideHandler.sendUseItemFacing(mc, stack, aim));
        }
        phase = Phase.WAITING_GUI;
        return Status.RUNNING;
    }

    private static Rotation haloAim(Minecraft mc, ItemStack stack) {
        var player = mc.thePlayer;
        var tag = stack.getTagCompound();
        if (tag == null || !tag.getBoolean("equipped") || !tag.hasKey("rotationBase", 5)) return null;
        float yaw = PortableGrid.haloYaw(tag.getFloat("rotationBase"));
        if (!Float.isFinite(yaw)) return null;
        // Verify against the mod itself. Other segments assign or execute stored recipes.
        float old = player.rotationYaw;
        try {
            var halo = Class.forName("vazkii.botania.common.item.ItemCraftingHalo");
            var segment = halo.getDeclaredMethod("getSegmentLookedAt", ItemStack.class,
                    net.minecraft.entity.EntityLivingBase.class);
            segment.setAccessible(true);
            player.rotationYaw = yaw;
            return Integer.valueOf(0).equals(segment.invoke(null, stack, player))
                    ? new Rotation(yaw, player.rotationPitch) : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        } finally {
            player.rotationYaw = old;
        }
    }

    private Status portableFailure(String reason) {
        failureReason = reason;
        if (phase == Phase.WAITING_GUI) HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
        return Status.FAILED;
    }

    boolean reservedForGrid(int index) {
        return index == gridHand || parkedSlot >= 0 && index == parkedSlot;
    }

    boolean portableStillHeld(Minecraft mc) {
        var grid = PortableGrid.at(targetPos);
        if (grid == null) return true;
        if (grid == PortableGrid.WORN) return BackpackStorageBridge.wornAdventure(mc.thePlayer) != null;
        var inv = mc.thePlayer.inventory;
        return inv.currentItem == gridHand && BackpackStorageBridge.grid(inv.getCurrentItem(), false) == grid;
    }

    /** Wait for final window-zero corrections. Never swap a changed slot or an unconfirmed cursor. */
    boolean restorePortable(Minecraft mc) {
        if (gridHand < 0 || mc == null || mc.thePlayer == null || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || HeadlessContainerHelper.isServerContainerOpen(mc)) return true;
        var inv = mc.thePlayer.inventory;
        if (inv.getItemStack() != null || ClickReceipts.live().unsettled() || InventoryReturnSync.waiting(mc.thePlayer))
            return false;
        if (restoreTick < 0) restoreTick = mc.thePlayer.ticksExisted + 4;
        if (mc.thePlayer.ticksExisted < restoreTick) return false;
        if (parkedSlot >= 0 && BackpackStorageBridge.grid(inv.mainInventory[gridHand], false) == PortableGrid.at(targetPos)
                && ItemStack.areItemStacksEqual(inv.mainInventory[parkedSlot], parkedStack)) {
            int source = HeadlessContainerHelper.findPlayerInventoryContainerSlot(mc, parkedSlot);
            if (source >= 0) HeadlessContainerHelper.playerInventoryWindowClick(mc, source, gridHand, 2);
        }
        if (inv.currentItem == gridHand) {
            inv.currentItem = previousHand;
            mc.playerController.updateController();
        }
        gridHand = -1;
        return true;
    }

    private Status openWireless(Minecraft mc) {
        if (phase == Phase.INIT) {
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            phase = Phase.OPENING;
            return Status.RUNNING;
        }
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (phase == Phase.WAITING_GUI && UnifiedStorageBridge.isAe2MonitorableContainer(open)) return Status.DONE;
        if (open != null || openRetries >= 6 && waitTicks <= 0) {
            failureReason = com.gtnhrts.client.RtsI18n.zhEn("无线终端未打开，请检查电量、连接和覆盖范围",
                    "Wireless terminal unavailable. Check power, link and range.");
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
            return Status.FAILED;
        }
        if (waitTicks-- > 0) return Status.RUNNING;
        int result = UnifiedStorageBridge.tryOpenPlayerWirelessTerminal(mc, reservedSlot);
        if (result == UnifiedStorageBridge.WIRELESS_WAIT_SYNC) return Status.RUNNING;
        if (result < 0) {
            failureReason = "Missing linked AE2 wireless terminal";
            return Status.FAILED;
        }
        if (result > 0) {
            HeadlessContainerHelper.markAutoContainerOpenRequested();
            phase = Phase.WAITING_GUI;
        }
        openRetries++;
        waitTicks = result == 0 ? 3 : 12;
        return Status.RUNNING;
    }

    private boolean sameTarget(World world) {
        if (!world.blockExists(targetPos.x, targetPos.y, targetPos.z)) return false;
        var live = world.getTileEntity(targetPos.x, targetPos.y, targetPos.z);
        return openingInventory != null ? openingInventory.matches(live) : requestedTile == live && !requestedTile.isInvalid();
    }

    private boolean selectEmptyHand(Minecraft mc) {
        if (mc.thePlayer.inventory.getItemStack() != null) return false;
        ItemStack[] slots = mc.thePlayer.inventory.mainInventory;
        for (int i = 0; i < 9; i++) {
            if (slots[i] != null) continue;
            mc.thePlayer.inventory.currentItem = i;
            mc.playerController.updateController();
            return true;
        }
        if (borrowedSlot >= 0) return false;
        for (int i = 9; i < 36; i++) {
            if (slots[i] != null) continue;
            if (InventoryReturnSync.waiting(mc.thePlayer) || !HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, 8)) return false;
            borrowedSlot = mc.thePlayer.inventory.currentItem;
            parkedSlot = i;
            parkedStack = ItemStack.copyItemStack(slots[i]);
            handSettle = 3;
            return slots[borrowedSlot] == null;
        }
        return false;
    }

    /** 只还原本次借位，玩家期间动过任一格就不再碰它。 */
    private void restoreBorrowedHand(Minecraft mc) {
        if (borrowedSlot < 0 || parkedStack == null || mc == null || mc.thePlayer == null
                || ClickReceipts.live().unsettled() || InventoryReturnSync.waiting(mc.thePlayer)
                || mc.thePlayer.inventory.getItemStack() != null || HeadlessContainerHelper.isServerContainerOpen(mc)) return;
        ItemStack[] slots = mc.thePlayer.inventory.mainInventory;
        if (ItemStack.areItemStacksEqual(borrowedStack, slots[borrowedSlot])
                && ItemStack.areItemStacksEqual(parkedStack, slots[parkedSlot])) {
            int slot = HeadlessContainerHelper.findPlayerInventoryContainerSlot(mc, parkedSlot);
            if (slot >= 0) HeadlessContainerHelper.playerInventoryWindowClick(mc, slot, borrowedSlot, 2);
        }
        borrowedSlot = -1;
    }

    /**
     * 避免手持扳手、螺丝刀、软锤、流体容器或可放置方块去右键 GT 机器 / 多方块仓室
     * （否则可能误旋转机器朝向、切换设置、灌入流体或在机器表面放上方块，而不是打开 GUI）。
     * 点击前通过 {@code updateController()}（C09PacketHeldItemChange）同步快捷栏选中槽位。
     */
    private boolean selectSafeInteractionHotbarSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return false;
        int cur = mc.thePlayer.inventory.currentItem;
        ItemStack held = (cur >= 0 && cur < 9) ? mc.thePlayer.inventory.mainInventory[cur] : null;
        // 重试开窗时也优先用现有空手，避免手持物截走右键，不要求额外腾格。
        if (held != null && (openRetries > 0 || GtMachineInspector.usesSeparatePorts(
                mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z)))) {
            for (int i = 0; i < 9; i++) {
                if (mc.thePlayer.inventory.mainInventory[i] == null) {
                    mc.thePlayer.inventory.currentItem = i;
                    mc.playerController.updateController();
                    return true;
                }
            }
            // A full hotbar can make every retry use the same item that intercepted the first click.
            if (openRetries > 0 && storage == null && !nearbyOnly && borrowedSlot < 0
                    && mc.thePlayer.inventory.getFirstEmptyStack() >= 9) return selectEmptyHand(mc);
        }
        if (!isRiskyRightClickItem(held)) {
            return true;
        }
        int bestSlot = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null) {
                bestSlot = i;
                break;
            }
            if (bestSlot < 0 && !isRiskyRightClickItem(st)) {
                bestSlot = i;
            }
        }
        if (bestSlot >= 0 && bestSlot != cur) {
            mc.thePlayer.inventory.currentItem = bestSlot;
            if (mc.playerController != null) {
                mc.playerController.updateController();
            }
            return true;
        }
        // Bug #100：若快捷栏全部 9 个槽位都拿着高风险工具/方块，从主背包（9..35）把安全物品或空槽交换到 8 号槽！
        if (bestSlot < 0) {
            if (nearbyOnly || borrowedSlot >= 0) return false;
            for (int i = 9; i < 36; i++) {
                ItemStack st = mc.thePlayer.inventory.mainInventory[i];
                if (st == null || !isRiskyRightClickItem(st)) {
                    if (InventoryReturnSync.waiting(mc.thePlayer) || !HeadlessContainerHelper.swapMainInventoryToHotbar(mc, i, 8)) return false;
                    if (checkTeamClaim && StorageAccessConfig.get().workChunks().usesClaims()
                            && ItemStack.areItemStacksEqual(st, mc.thePlayer.inventory.getCurrentItem())) {
                        borrowedSlot = mc.thePlayer.inventory.currentItem;
                        parkedSlot = i;
                        borrowedStack = ItemStack.copyItemStack(st);
                        parkedStack = ItemStack.copyItemStack(mc.thePlayer.inventory.mainInventory[i]);
                    }
                    // 先在背包窗口完成这笔换位，下一次进入开机动作时再核对手持物。
                    handSettle = 3;
                    return !isRiskyRightClickItem(mc.thePlayer.inventory.getCurrentItem());
                }
            }
        }
        // 36 格全是方块也可以打开普通箱子。原版箱子在非潜行时优先处理右键，
        // 仅接受没有额外使用行为的原版 ItemBlock，绝不把这个例外用于机器、覆盖板或模组容器。
        if (storage != null && !mc.thePlayer.isSneaking()) {
            TileEntity tile = mc.theWorld.getTileEntity(targetPos.x, targetPos.y, targetPos.z);
            if (tile == null || tile.getClass() != TileEntityChest.class || tile.isInvalid()) return false;
            var block = mc.theWorld.getBlock(targetPos.x, targetPos.y, targetPos.z);
            if (block != net.minecraft.init.Blocks.chest && block != net.minecraft.init.Blocks.trapped_chest) return false;
            for (int i = 0; i < 9; ++i) {
                ItemStack stack = mc.thePlayer.inventory.mainInventory[i];
                if (stack != null && stack.getItem().getClass() == ItemBlock.class
                        && ItemKeyAdapter.getCachedRegistryId(stack.getItem()).startsWith("minecraft:")) {
                    mc.thePlayer.inventory.currentItem = i;
                    mc.playerController.updateController();
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isRiskyRightClickItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        if (stack.getItem() instanceof ItemBlock) return true;
        if (BackpackStorageBridge.isAnyBackpackItem(stack)) return true;
        // Bug #100：GT5u 的 MetaGeneratedItem（gt.metaitem.01/.02/.03）对矿粉/锭/矿石/模具也全局实现了 IFluidContainerItem！
        // 因此仅将真正装有流体或真正可装流体的空流体容器视为高风险右键物品！
        if (ItemKeyAdapter.getContainedFluid(stack) != null
                || ItemKeyAdapter.isEmptyFluidContainer(stack)) {
            return true;
        }
        if (stack.getItem() instanceof net.minecraft.item.ItemFlintAndSteel
                || stack.getItem() instanceof net.minecraft.item.ItemFireball
                || stack.getItem() instanceof net.minecraft.item.ItemBucket
                || stack.getItem() instanceof net.minecraft.item.ItemHoe
                || stack.getItem() instanceof net.minecraft.item.ItemShears
                || stack.getItem() instanceof net.minecraft.item.ItemFishingRod) {
            return true;
        }
        try {
            if (FluidContainerRegistry.isContainer(stack)) return true;
        } catch (Throwable ignored) {}
        String cls = stack.getItem().getClass().getName().toLowerCase();
        if (cls.contains("metageneratedtool") || cls.contains("gt_meta_tool")
                || cls.contains("itemgttoolbox") || cls.contains("itemtoolbox")
                || cls.contains("wrench") || cls.contains("screwdriver") || cls.contains("mallet")
                || cls.contains("crowbar") || cls.contains("soldering") || cls.contains("wirecutter")
                || cls.contains("chisel") || cls.contains("wirelessterminal") || cls.contains("wirelesscrafting")
                || cls.contains("flintandsteel") || cls.contains("lighter") || cls.contains("wand")
                || cls.contains("constructabletrigger") || cls.contains("projector") || cls.contains("spray")
                || cls.contains("defoliageaxe") || cls.contains("healingaxe")) {
            return true;
        }
        String unloc = stack.getItem().getUnlocalizedName(stack);
        if (unloc != null) {
            String l = unloc.toLowerCase();
            return l.contains("wrench") || l.contains("screwdriver") || l.contains("mallet")
                    || l.contains("crowbar") || l.contains("soldering") || l.contains("bucket")
                    || l.contains("cell") || l.contains("flintandsteel") || l.contains("chisel")
                    || l.contains("wireless") || l.contains("projector") || l.contains("wand")
                    || l.contains("ducttape") || l.contains("spray") || l.contains("toolbox");
        }
        return false;
    }
}
