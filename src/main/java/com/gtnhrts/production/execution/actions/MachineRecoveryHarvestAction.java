package com.gtnhrts.production.execution.actions;

import com.gtnhrts.navigation.control.InputOverrideHandler;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.DrainResupply;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.JobRecoveryManager.FluidBalance;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.MachineCleanupHelper;
import com.gtnhrts.production.execution.ProductionInventory;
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
    private int emptyTicks;
    private MachineTransfer.Fluid recoveryDrain;
    private final List<FluidBalance> balances = new ArrayList<>();
    private final Map<BlockPos3, FluidBalance> lineReturns = new HashMap<>();
    private FluidBalance returningFluid;
    private boolean balanceChanged;

    private ProductionLineAction pickup;

    public static MachineRecoveryHarvestAction collectLine(com.gtnhrts.production.execution.ActiveMachineRun run) {
        var recovery = new MachineRecoveryHarvestAction(List.of(), true);
        recovery.pickup = new ProductionLineAction(run, run.boundLine, ProductionLineAction.Mode.RECOVER_OUTPUT);
        return recovery;
    }

    public boolean collectingLine() { return pickup != null; }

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
        for (var balance : balances) if (balance.matches(currentPos, owners.get(currentPos), name)) return balance;
        return null;
    }

    private boolean resident(ItemStack stack) {
        var owner = owners.get(currentPos);
        return owner != null && owner.setup.supplies().stream().anyMatch(
                item -> !item.isFluid() && ItemKeyAdapter.stackMatches(stack, item));
    }
    private final boolean harvestOutputsOnlyIfWorking;
    private final ItemKey orderTarget;
    private final Set<BlockPos3> triedStorages = new HashSet<>();
    private StorageDepositAction deposit;
    private StorageFetchAction restock;
    private final DrainResupply drainSupply = new DrainResupply();
    private int freeBeforeOffload;
    private final GuiClickDriver clicker = new GuiClickDriver();
    private WalkAndOpenAction walkAction;
    private Phase phase = Phase.NEXT_TARGET;
    private boolean orderedTargets;
    private int targetIdx;
    private BlockPos3 currentPos;
    private WorldStation currentStation;
    private int drainAttempts;
    private int fluidDelay;
    private FluidSlotSyncHandler pendingDrainTank;
    private boolean drainWholeStack;
    private int waitWorkingTicks;
    private int itemsExtracted;
    private int receivedTarget;
    private boolean pickingTarget;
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
    private boolean reopening;
    private Slot pickupSource;
    private ItemStack pickupStack;
    private int pickupBefore, pickupWait;
    private static final int MAX_WINDOW_REOPENS = 3;
    private int windowReopenAttempts;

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

    private void creditPickup(int moved) {
        itemsExtracted += moved;
        if (pickingTarget) receivedTarget += moved;
        if (pickingOutput) {
            afterOutput = true;
            var item = ItemKeyAdapter.fromStack(pickupStack);
            if (item != null) recoveredOutputs.merge(item, moved, Math::addExact);
            pickingOutput = false;
        }
        waitWorkingTicks = 0;
        pickingTarget = false;
    }

    private int pickupLimit() {
        return pickingOutput && !sharedWithOtherOrder
                ? Math.min(pickupStack.getMaxStackSize(), pickupSource.getSlotStackLimit()) : pickupStack.stackSize;
    }

    /** 在服务端已确认点击但随后发生窗口关闭时，通过背包精确增量核验已取物品并静默重开当前机器继续回收。 */
    public boolean tryReconcileWindowLoss(Minecraft mc, boolean allAccepted) {
        if (!allAccepted || mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return false;
        if (phase != Phase.CLEAN_OPEN_GUI || currentPos == null || mc.theWorld == null
                || !sameTarget(mc) || windowReopenAttempts >= MAX_WINDOW_REOPENS) {
            return false;
        }
        boolean cursorEmpty = mc.thePlayer.inventory.getItemStack() == null;
        if (!cursorEmpty) return false;
        if (pickupSource != null && pickupStack != null) {
            int gained = reconcileAcceptedPickupAfterWindowLoss(
                    pickupStack.stackSize, pickupLimit(), pickupBefore, countExact(mc), true, true);
            if (gained <= 0) return false;
            creditPickup(gained);
            com.gtnhrts.FailureLog.event("RECOVERY_CONFIRMED_AFTER_CLOSE " + currentPos + " slot="
                    + pickupSource.slotNumber + " gained=" + gained);
            pickupSource = null;
            pickupStack = null;
            pickupWait = 0;
            clicker.clear();
            windowReopenAttempts++;
            reopening = true;
            openCurrentMachine(mc);
            return true;
        }
        return false;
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
    private String failureReason = "";

    public MachineRecoveryHarvestAction(List<BlockPos3> machinePositions, boolean harvestOutputsOnlyIfWorking) {
        this(machinePositions, harvestOutputsOnlyIfWorking, null);
    }

    public MachineRecoveryHarvestAction(List<BlockPos3> machinePositions, ItemKey orderTarget) {
        this(machinePositions, true, orderTarget);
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

    private void addUniquePos(BlockPos3 p, WorldStation owner) {
        if (p != null && owner != null && owner.type == StationType.GT_MULTIBLOCK) {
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
        return MultiblockTransfers.sameWindow(recoveryConnection, mc.getNetHandler(), recoveryWindow, open,
                recoveryWindowId, open.windowId, HeadlessContainerHelper.isPlayerOwnedWindow(mc))
                && sameTarget(mc)
                && (boundPort == null || boundPort.valid(mc))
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
        for (var station : discovered) {
            if (station.type != StationType.GT_MULTIBLOCK || members.stream().anyMatch(m -> m.pos.equals(station.pos)))
                continue;
            for (var port : MultiblockTransfers.Port.values())
                if (MultiblockTransfers.attached(station, pos, port)) return true;
        }
        return false;
    }

    public int getItemsExtracted() {
        return itemsExtracted;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (pickup != null) return pickup.tick(mc);
        if (phase != Phase.NEXT_TARGET && currentPos != null && !canVisit(currentPos)) {
            return blocked("在途机器已受保护，停止回收", "Protected machine", currentPos);
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        switch (phase) {
            case NEXT_TARGET: {
                if (!orderedTargets) {
                    orderedTargets = true;
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    List<BlockPos3> sorted = orderTargetsNearestNeighbor(targets, feet);
                    targets.clear();
                    targets.addAll(sorted);
                }
                while (targetIdx < targets.size()) {
                    BlockPos3 cand = targets.get(targetIdx++);
                    if (!canVisit(cand)) {
                        if (harvestOutputsOnlyIfWorking) return blocked("在途机器未登记或已受保护，请核对产物", "Unknown or protected machine", cand);
                        continue;
                    }
                    TileEntity te = mc.theWorld.getTileEntity(cand.x, cand.y, cand.z);
                    if (te == null && harvestOutputsOnlyIfWorking) {
                        return blocked("无法确认在途机器", "Cannot verify machine", cand);
                    }
                    if (te != null) {
                        currentPos = cand;
                        reopens = 0;
                        reopening = false;
                        openCurrentMachine(mc);
                        drainAttempts = 0;
                        drainSupply.resetAttempts();
                        waitWorkingTicks = 0;
                        windowReopenAttempts = 0;
                        pendingDrainTank = null;
                        fluidDelay = 0;
                        return Status.RUNNING;
                    }
                }
                if (harvestOutputsOnlyIfWorking) for (var balance : balances) {
                    if (balance.pending()) return blocked("本单余液未核实，请检查输入槽与仓室",
                            "Unverified return. Check the input tank", balance.port());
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
                    if (harvestOutputsOnlyIfWorking) return blocked("无法抵达在途机器", "Cannot reach machine", currentPos);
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
                    openTicks = settledTicks = 0;
                    afterOutput = false;
                    boundPort = null;
                    sharedWithOtherOrder = false;
                    emptyTicks = 0;
                    List<WorldStation> members = participants.get(currentPos);
                    if (members != null) {
                        var port = role(members, currentPos);
                        if (port == null)
                            return blocked("共用仓室的输入输出方向冲突，请核对", "Conflicting recovery port roles", currentPos);
                        sharedWithOtherOrder = harvestOutputsOnlyIfWorking && otherOwner(currentPos, members,
                                StationRegistry.get().getAllDiscoveredSortedByDistance(currentPos));
                        boundPort = MultiblockWindow.capture(mc, currentPos, port, members);
                        if (boundPort == null) return blocked("回收仓室或控制器已改变", "Recovery port changed", currentPos);
                    }
                    phase = Phase.CLEAN_OPEN_GUI;
                }
                return Status.RUNNING;
            }

            case CLEAN_OPEN_GUI: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    // A background GUI may disappear when the commander closes. Keep already credited
                    // pickups and inspect only the original block. Never replay an in-flight click or drain.
                    boolean pending = pickupSource != null || pendingDrainTank != null || recoveryDrain != null
                            || clicker.hasQueuedOps() || ClickReceipts.live().unsettled() || !failureReason.isEmpty();
                    if (harvestOutputsOnlyIfWorking && recoveryTile != null && !recoveryTile.isInvalid()
                            && canReinspect(reopens, pending, mc.thePlayer.inventory.getItemStack() == null,
                            recoveryConnection, mc.getNetHandler(), recoveryTile,
                            mc.theWorld.getTileEntity(currentPos.x, currentPos.y, currentPos.z))) {
                        reopens++;
                        reopening = true;
                        clicker.clear();
                        com.gtnhrts.FailureLog.event("RECOVERY_REOPEN " + currentPos + " attempt=" + reopens
                                + " extracted=" + itemsExtracted);
                        openCurrentMachine(mc);
                        return Status.RUNNING;
                    }
                    if (harvestOutputsOnlyIfWorking || pickupSource != null) return blocked("回收时界面关闭", "Window closed", currentPos);
                    phase = Phase.NEXT_TARGET;
                    return Status.RUNNING;
                }
                if (!windowMatches(mc, open)) return blocked("回收窗口已更换", "Recovery window changed", currentPos);
                if (++openTicks < 5 || HeadlessContainerHelper.isAsyncSlotSyncPending(open, openTicks))
                    return Status.RUNNING;
                if (advancePendingDrain(mc, open)) {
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
                    creditPickup(moved);
                    com.gtnhrts.FailureLog.event("RECOVERY_CONFIRMED " + currentPos + " slot="
                            + pickupSource.slotNumber + " gained=" + moved);
                    pickupSource = null;
                    pickupStack = null;
                }
                TileEntity te = mc.theWorld.getTileEntity(currentPos.x, currentPos.y, currentPos.z);
                boolean working = boundPort == null ? isStationWorking(mc, currentPos, currentStation, te)
                        : boundPort.ownerActive(mc);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, currentStation, te);

                // 恢复订单时不拿走其他控制器可能使用的物料。手动清空后允许重新核对并跳过。
                if (sharedWithOtherOrder) {
                    emptyTicks = nextEmptyTicks(emptyTicks, working, portEmpty(open, slots, boundPort.port()));
                    if (emptyTicks >= 12) {
                        phase = Phase.CLOSING;
                        return Status.RUNNING;
                    }
                    if (++waitWorkingTicks >= 100)
                        return blocked("共用仓室有物料、仍在加工或未同步，请核对后继续",
                                "Check shared port contents, activity and sync before resuming", currentPos);
                    return Status.RUNNING;
                }

                if (harvestOutputsOnlyIfWorking && !knownLayout(open, slots)) {
                    if (openTicks < 40) return Status.RUNNING;
                    return blocked("未能核对机器槽位，请检查输出", "Cannot verify machine slots", currentPos);
                }

                boolean returnOnly = lineReturns.containsKey(currentPos);
                if (!returnOnly) {
                    for (Slot outSlot : slots.machineOutputSlots) {
                        if (takeOrMakeRoom(mc, open, slots, outSlot)) return Status.RUNNING;
                    }
                    if (takeOrMakeRoom(mc, open, slots, slots.fluidContainerOutSlot)) return Status.RUNNING;
                }

                // 改总量后仍须收完已投批次。每次实际收货重置等待，不因长配方超过五秒中断订单。
                if (harvestOutputsOnlyIfWorking && working) {
                    settledTicks = 0;
                    int limit = orderTarget == null ? 100 : Math.max(100, com.gtnhrts.RtsConfig.machineWaitTimeoutTicks);
                    if (++waitWorkingTicks >= limit) return blocked("机器仍在加工，完工后请继续", "Machine busy, resume after completion", currentPos);
                    return Status.RUNNING;
                }

                // 3. 当机器处于空闲状态或全量清理模式时，取出所有非编程电路的残留输入物品（含工作台合成格残留）
                if (!returnOnly && (!harvestOutputsOnlyIfWorking || !working)) {
                    Slot residualIn = slots.machineInputSlots.stream().filter(slot ->
                            slot != slots.circuitSlot && slot.getHasStack() && !resident(slot.getStack())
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
                        var balance = output ? null : inputBalance(cur.getFluid().getName());
                        if (returnOnly && (balance == null || !balance.pending())) continue;
                        if (!output && harvestOutputsOnlyIfWorking) {
                            if (balance == null || balance.initial() > 0) continue;
                            if (!balance.canReclaim(cur.amount)) {
                                if (openTicks < 40) return Status.RUNNING;
                                return blocked("输入槽余液与上次记录不符，请核对", "Unexpected input fluid", currentPos);
                            }
                        }
                        if (!output && owners.get(currentPos) != null && owners.get(currentPos).setup.supplies().stream()
                                .anyMatch(item -> item.isFluid() && item.getFluidName().equalsIgnoreCase(cur.getFluid().getName()))) continue;
                        if (mustWaitForFluid(harvestOutputsOnlyIfWorking, output, fh.canDrainSlot(), drainAttempts))
                            return blocked("输出液未收完，请核对液位与容器", "Uncollected fluid output", currentPos);
                        if (fh.canDrainSlot() && (output || balance != null || drainAttempts < 4)) {
                            FluidGuiHelper.DrainFit fit = FluidGuiHelper.preferSafeContainer(mc,
                                    slots, cur, Map.of(), harvestOutputsOnlyIfWorking ? fh : null, balance != null, Integer.MAX_VALUE);
                            if (fit == null && harvestOutputsOnlyIfWorking && ProductionInventory.freeSlots(mc) == 0
                                    && needsRoomForFilledCell(slots, cur)) {
                                return startOffload(mc);
                            }
                            if (fit == null && harvestOutputsOnlyIfWorking && (output || balance != null)) {
                                if (ProductionInventory.freeSlots(mc) == 0) return startOffload(mc);
                                drainSupply.request(currentPos, cur, false, 0);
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
                                drainWholeStack = MachineProcessAction.DrainBatch.plan(cur.amount, fit.unitMb(), cur.amount,
                                        fit.source().getStack().stackSize, fit.room(), true).wholeStack();
                                var stack = fit.source().getStack();
                                drainWholeStack = MultiblockTransfers.mayBatchDrain(drainWholeStack, stack.stackSize,
                                        fit.room(), fit.unitMb(), cur.amount, cur.amount);
                                recoveryDrain = new MachineTransfer.Fluid(mc, open, fh, stack, cur, null, fit.filled(),
                                        fit.unitMb(), drainWholeStack ? stack.stackSize : 1, drainWholeStack,
                                        !output || !harvestOutputsOnlyIfWorking || sharedWithOtherOrder, false);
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

                // 首次开窗、停机或取走一组后都等待尾包，避免把客户端占位空槽当作已收齐。
                if (harvestOutputsOnlyIfWorking && ++settledTicks < 12) return Status.RUNNING;
                if (harvestOutputsOnlyIfWorking && boundPort == null && !balances.isEmpty()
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
                phase = Phase.NEXT_TARGET;
                return Status.RUNNING;
            }

            case DONE:
                return Status.DONE;
        }
        return Status.RUNNING;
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

    private static boolean portEmpty(Container open, ContainerSlotAdapter slots, MultiblockTransfers.Port port) {
        return switch (port) {
            case INPUT_BUS, OUTPUT_BUS -> {
                var items = port == MultiblockTransfers.Port.INPUT_BUS ? slots.machineInputSlots : slots.machineOutputSlots;
                yield !items.isEmpty() && items.stream().noneMatch(Slot::getHasStack);
            }
            case INPUT_HATCH, OUTPUT_HATCH -> {
                var tanks = FluidGuiHelper.findFluidHandlers(open);
                yield !tanks.isEmpty() && tanks.stream().allMatch(tank -> {
                    FluidStack value = tank.getValue();
                    return value == null || value.amount == 0;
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

    private boolean takeOrMakeRoom(Minecraft mc, Container open, ContainerSlotAdapter slots, Slot source) {
        if (source == null || !source.getHasStack()) return false;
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
            pickingPrivateInput = !pickingOutput && !sharedWithOtherOrder && slots.machineInputSlots.contains(source);
            afterOutput = false;
            pickingTarget = pickingOutput && orderTarget != null && !orderTarget.isFluid() && !orderTarget.isSmelteryFluid()
                    && ItemKeyAdapter.stackMatches(source.getStack(), orderTarget);
            pickupSource = source;
            pickupStack = source.getStack().copy();
            pickupBefore = countExact(mc);
            pickupWait = 0;
            if (pickingOutput && !sharedWithOtherOrder) OutputPickup.shiftPrivate(clicker, open, source);
            else if (pickingPrivateInput) OutputPickup.shiftPrivateInput(clicker, open, source);
            else clicker.enqueueShiftClick(open, source.slotNumber);
            clicker.tick(mc);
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
        if (!drainSupply.stalled() && drainSupply.hasCompatible(mc, Map.of())) {
            drainSupply.returning();
            openCurrentMachine(mc);
            return Status.RUNNING;
        }
        if (ProductionInventory.freeSlots(mc) == 0) {
            drainSupply.returning();
            return startOffload(mc);
        }
        restock = drainSupply.fetch(mc, Map.of());
        if (restock != null) return Status.RUNNING;
        failureReason = drainSupply.message();
        return Status.FAILED;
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
            deposit = SurplusDeposit.forRecovery(mc, orderTarget, currentPos, triedStorages);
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
        if (recoveryDrain.reopen(open) != pendingDrainTank || !recoveryDrain.sameFluid(pendingDrainTank))
            throw new ClickReceipts.Hold("回收液槽已改变 @" + currentPos);
        if (!clicker.isIdle()) {
            clicker.tick(mc);
            return true;
        }
        if (fluidDelay-- > 0) return true;
        if (recoveryDrain.sent == 0) {
            if (recoveryDrain.returningCursor) {
                if (!recoveryDrain.returnCursor(mc, open, clicker)) clicker.tick(mc);
                else {
                    recoveryDrain = null;
                    pendingDrainTank = null;
                    drainAttempts--;
                }
                return true;
            }
            ItemStack cursor = mc.thePlayer.inventory.getItemStack();
            if (cursor == null && ++recoveryDrain.wait < MultiblockTransfers.WAIT_TICKS) return true;
            int now = FluidGuiHelper.getFluidAmountInTank(pendingDrainTank, recoveryDrain.name);
            if (!ItemStack.areItemStacksEqual(cursor, recoveryDrain.source)
                    || !recoveryDrain.before.equals(recoveryDrain.read(mc))
                    || recoveryDrain.strict && now != recoveryDrain.tankBefore)
                throw new ClickReceipts.Hold("排液前容器或液位已变化 @" + currentPos);
            if (!FluidGuiHelper.canDrainInto(pendingDrainTank, cursor)
                    || now != recoveryDrain.tankBefore && now < (long) recoveryDrain.maxPerCell * recoveryDrain.limit) {
                // No fluid packet was sent. Return the unchanged cell and read the new level.
                recoveryDrain.returningCursor = true;
                return true;
            }
            recoveryDrain.sent = recoveryDrain.limit;
            recoveryDrain.wait = 0;
            FluidGuiHelper.clickFluidSlot(pendingDrainTank, drainWholeStack);
            fluidDelay = 3;
            return true;
        }
        int confirmed = recoveryDrain.received(mc, pendingDrainTank, !recoveryDrain.returningCursor);
        if (confirmed <= 0 || confirmed != recoveryDrain.witnessed) {
            if (++recoveryDrain.wait < MultiblockTransfers.WAIT_TICKS) return true;
            throw new ClickReceipts.Hold("回收排液未能核对液位与容器，已停止 @" + currentPos);
        }
        recoveryDrain.returningCursor = true;
        if (!recoveryDrain.returnCursor(mc, open, clicker)) {
            clicker.tick(mc);
            return true;
        }
        if (boundPort != null ? boundPort.port() == MultiblockTransfers.Port.OUTPUT_HATCH
                : !pendingDrainTank.canFillSlot()) {
            recoveredOutputs.merge(ItemKey.fluid(recoveryDrain.name), confirmed, Math::addExact);
            if (orderTarget != null && orderTarget.isFluid()
                    && orderTarget.getFluidName().equalsIgnoreCase(recoveryDrain.name)) receivedTarget += confirmed;
        }
        com.gtnhrts.FailureLog.event("回收排液已核对 @" + currentPos + " " + recoveryDrain.name + " " + confirmed + " mB");
        if (returningFluid != null) {
            returningFluid.settle(balances, confirmed);
            balanceChanged = true;
            returningFluid = null;
        }
        pendingDrainTank = null;
        recoveryDrain = null;
        drainSupply.resetAttempts();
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
        return pickup == null ? failureReason : pickup.getFailureReason();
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
        pendingDrainTank = null;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
