package com.gtnhrts.production.execution.actions;

import com.gtnhrts.navigation.control.InputOverrideHandler;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.MachineCleanupHelper;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.SurplusDeposit;
import com.gtnhrts.production.execution.gui.ContainerSlotAdapter;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.production.execution.gui.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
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
        CLOSING,
        DONE
    }

    private final List<BlockPos3> targets = new ArrayList<>();
    private final Map<BlockPos3, WorldStation> owners = new HashMap<>();
    private final boolean harvestOutputsOnlyIfWorking;
    private final ItemKey orderTarget;
    private final Set<BlockPos3> triedStorages = new HashSet<>();
    private StorageDepositAction deposit;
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
    private Container recoveryWindow;
    private Slot pickupSource;
    private ItemStack pickupStack;
    private int pickupBefore, pickupWait;

    static int received(int sourceBefore, int sourceNow, int inventoryBefore, int inventoryNow) {
        int gained = inventoryNow - inventoryBefore;
        return gained > 0 && gained == sourceBefore - sourceNow ? gained : 0;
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
        WorldStation live = StationRegistry.get().getRecoveryStation(old.pos);
        if (live == null || old.type != live.type || old.metaTileId != live.metaTileId
                || !java.util.Objects.equals(old.machineId, live.machineId)) return false;
        return target.equals(live.pos) || live.outputBuses.contains(target) || live.outputHatches.contains(target)
                || live.inputBuses.contains(target) || live.inputHatches.contains(target);
    }

    public int getItemsExtracted() {
        return itemsExtracted;
    }

    @Override
    public Status tick(Minecraft mc) {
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
                        openCurrentMachine(mc);
                        drainAttempts = 0;
                        waitWorkingTicks = 0;
                        pendingDrainTank = null;
                        fluidDelay = 0;
                        return Status.RUNNING;
                    }
                }
                phase = Phase.DONE;
                return Status.DONE;
            }

            case WALK_AND_OPEN: {
                Status st = walkAction.tick(mc);
                if (st == Status.FAILED) {
                    // 清理可以跳过，恢复时必须保留未能核实的在途任务。
                    if (harvestOutputsOnlyIfWorking) return blocked("无法抵达在途机器", "Cannot reach machine", currentPos);
                    GtnhRtsMod.LOG.warn("[MachineCleanup] Skipping unreachable {}: {}", currentPos, walkAction.getFailureReason());
                    phase = Phase.NEXT_TARGET;
                    return Status.RUNNING;
                }
                if (st == Status.DONE) {
                    recoveryWindow = HeadlessContainerHelper.getOpenServerContainer(mc);
                    phase = Phase.CLEAN_OPEN_GUI;
                }
                return Status.RUNNING;
            }

            case CLEAN_OPEN_GUI: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open == null) {
                    if (harvestOutputsOnlyIfWorking || pickupSource != null) return blocked("回收时界面关闭", "Window closed", currentPos);
                    phase = Phase.NEXT_TARGET;
                    return Status.RUNNING;
                }
                if (open != recoveryWindow) return blocked("回收窗口已更换", "Recovery window changed", currentPos);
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
                    int moved = remaining == null || sameItem(remaining)
                            ? received(pickupStack.stackSize, remaining == null ? 0 : remaining.stackSize,
                                    pickupBefore, countExact(mc)) : 0;
                    if (moved == 0) {
                        if (++pickupWait < 40) return Status.RUNNING;
                        return blocked("收货槽与背包增量不符，请核对", "Unconfirmed recovery transfer", currentPos);
                    }
                    itemsExtracted += moved;
                    com.gtnhrts.FailureLog.event("RECOVERY_CONFIRMED " + currentPos + " slot="
                            + pickupSource.slotNumber + " gained=" + moved);
                    pickupSource = null;
                    pickupStack = null;
                }
                TileEntity te = mc.theWorld.getTileEntity(currentPos.x, currentPos.y, currentPos.z);
                boolean working = isStationWorking(mc, currentPos, currentStation, te);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, currentStation, te);

                // 1. 始终优先收取已加工完成的成品输出
                for (Slot outSlot : slots.machineOutputSlots) {
                    if (takeOrMakeRoom(mc, open, slots, outSlot)) return Status.RUNNING;
                }

                // 2. 若处于恢复模式且机器正在冲刺完成一个短周期配方，最多等待 5 秒顺手收走成品
                if (harvestOutputsOnlyIfWorking && working) {
                    if (++waitWorkingTicks >= 100) return blocked("机器仍在加工，完工后请继续", "Machine busy, resume after completion", currentPos);
                    return Status.RUNNING;
                }

                // 3. 当机器处于空闲状态或全量清理模式时，取出所有非编程电路的残留输入物品（含工作台合成格残留）
                if (!harvestOutputsOnlyIfWorking || !working) {
                    Slot residualIn = MachineCleanupHelper.findAnyNonCircuitItemSlot(slots.machineInputSlots, slots.circuitSlot);
                    if (takeOrMakeRoom(mc, open, slots, residualIn)) return Status.RUNNING;
                    Slot residualGrid = MachineCleanupHelper.findAnyNonCircuitItemSlot(slots.craftGridSlots, slots.circuitSlot);
                    if (takeOrMakeRoom(mc, open, slots, residualGrid)) return Status.RUNNING;
                }

                // 4. 将残留流体全部抽入玩家随身的空通用流体单元（UFC）中
                if (drainAttempts < 4) {
                    for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
                        FluidStack cur = fh.getValue();
                        if (cur != null && cur.getFluid() != null && cur.amount > 0 && fh.canDrainSlot()) {
                            FluidGuiHelper.DrainFit fit = FluidGuiHelper.findDrainContainer(slots, cur, java.util.Collections.emptyMap());
                            if (fit == null && harvestOutputsOnlyIfWorking && ProductionInventory.freeSlots(mc) == 0
                                    && needsRoomForFilledCell(slots, cur)) {
                                return startOffload(mc);
                            }
                            if (fit != null) {
                                drainAttempts++;
                                drainWholeStack = MachineProcessAction.DrainBatch.plan(cur.amount, fit.unitMb(), cur.amount,
                                        fit.source().getStack().stackSize, fit.room(), true).wholeStack();
                                clicker.enqueueLeftClick(open, fit.source().slotNumber);
                                pendingDrainTank = fh;
                                fluidDelay = 1;
                                return Status.RUNNING;
                            }
                        }
                    }
                }

                phase = Phase.CLOSING;
                return Status.RUNNING;
            }

            case OFFLOAD:
                return tickOffload(mc);

            case CLOSING: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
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

    private void openCurrentMachine(Minecraft mc) {
        currentStation = StationRegistry.get().getStationAt(currentPos);
        String label = currentStation != null ? currentStation.displayName : ("Machine@" + currentPos);
        walkAction = new WalkAndOpenAction(currentPos, label, peekNextValidTarget(mc, targetIdx));
        phase = Phase.WALK_AND_OPEN;
    }

    private boolean takeOrMakeRoom(Minecraft mc, Container open, ContainerSlotAdapter slots, Slot source) {
        if (source == null || !source.getHasStack()) return false;
        if (!source.canTakeStack(mc.thePlayer) || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, source.getStack())) {
            failureReason = RtsI18n.zhEn("回收槽位不可取，或缺少防热、防寒装备", "Blocked slot or missing thermal protection") + " @" + currentPos;
            return true;
        }
        if (MachineCleanupHelper.canPlayerReceive(slots, source.getStack())) {
            pickupSource = source;
            pickupStack = source.getStack().copy();
            pickupBefore = countExact(mc);
            pickupWait = 0;
            clicker.enqueueShiftClick(open, source.slotNumber);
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
        if (pendingDrainTank != null) {
            if (!clicker.isIdle()) {
                clicker.tick(mc);
                return true;
            }
            if (fluidDelay > 0) {
                fluidDelay--;
                return true;
            }
            ItemStack cursor = mc.thePlayer.inventory.getItemStack();
            if (cursor != null) {
                FluidGuiHelper.clickFluidSlot(pendingDrainTank, drainWholeStack);
            }
            pendingDrainTank = null;
            fluidDelay = 3;
            return true;
        }
        if (fluidDelay > 0) {
            fluidDelay--;
            return true;
        }
        return false;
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
        return GtMachineInspector.isMachineActive(te);
    }

    @Override
    public String getStatusText() {
        if (phase == Phase.OFFLOAD) {
            return RtsI18n.zhEn("回收时背包已满，正在暂存材料，随后继续收取 @",
                    "Making room to resume collection @") + currentPos;
        }
        return RtsI18n.trf("gtnhrts.action.recovery_cleanup", "Harvesting/cleaning station (%d/%d)...",
                Math.min(targetIdx, targets.size()), Math.max(1, targets.size()));
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (deposit != null) deposit.cancel(mc);
        else if (walkAction != null) walkAction.cancel(mc);
        clicker.clear();
        pendingDrainTank = null;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
