package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.TransferBalance;
import com.gtnhrts.production.execution.FluidDelivery;
import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.production.execution.MultiblockBatch;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.execution.ProductionRecorder;
import com.gtnhrts.world.StorageAccessConfig;

import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.HotItemSafetyHelper;
import com.gtnhrts.production.execution.actions.MultiblockTransfers.Port;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.execution.ProductionJob;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.DrainResupply;
import com.gtnhrts.interaction.click.ContainerSlotAdapter;
import com.gtnhrts.interaction.click.CursorReturn;
import com.gtnhrts.production.execution.gui.FluidGuiHelper;
import com.gtnhrts.interaction.click.GtCircuitHelper;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.StageMetrics;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 通过合法寻路走位与多方块仓室 GUI 执行 GT5u 多方块机器工序（工业高炉 EBF、大型化学反应釜 LCR 等），
 * 支持异步并行执行模式（{@link Mode#LOAD_ONLY} 与 {@link Mode#COLLECT_OR_TOPUP}）。
 */
public final class MultiblockProcessAction implements IExecutionStep.FluidCollector {
    public enum Mode {
        FULL,
        LOAD_ONLY,
        COLLECT_OR_TOPUP
    }

    /**
     * 可无头测试的纯 Java 多方块输入/输出总线与流体仓访问排序，以及多流体输入仓（Multi-Input Hatch）免关窗连倒策略。
     */
    public static final class HatchOrderPolicy {
        private HatchOrderPolicy() {}

        public static List<BlockPos3> orderNearestNeighbor(List<BlockPos3> positions, BlockPos3 startFeet) {
            if (positions == null || positions.isEmpty()) return java.util.Collections.emptyList();
            if (positions.size() == 1 || startFeet == null) return new ArrayList<>(positions);
            List<BlockPos3> remaining = new ArrayList<>(positions);
            List<BlockPos3> ordered = new ArrayList<>(remaining.size());
            BlockPos3 cur = startFeet;
            while (!remaining.isEmpty()) {
                int bestIdx = 0;
                double bestCost = travelCost(cur, remaining.get(0));
                for (int i = 1; i < remaining.size(); i++) {
                    double c = travelCost(cur, remaining.get(i));
                    if (c < bestCost) {
                        bestCost = c;
                        bestIdx = i;
                    }
                }
                BlockPos3 chosen = remaining.remove(bestIdx);
                ordered.add(chosen);
                cur = chosen;
            }
            return ordered;
        }

        /** 只有新派发且没有任何投料、产出或活动记录的工序可以改道。 */
        public static boolean canReroute(Mode mode, ActiveMachineRun run, boolean openedInput, boolean loadedThisVisit) {
            return mode == Mode.LOAD_ONLY && !openedInput && !loadedThisVisit && run.hasUntouchedInputs();
        }

        /** 同一总线坐标只试一次，包括手动绑定列表中重复出现的位置。 */
        public static int nextUntriedBus(List<BlockPos3> buses, int current) {
            for (int i = current + 1; i < buses.size(); i++) {
                if (buses.indexOf(buses.get(i)) == i) return i;
            }
            return -1;
        }

        public static double travelCost(BlockPos3 from, BlockPos3 to) {
            if (from == null || to == null) return Double.MAX_VALUE;
            double dx = to.x - from.x;
            double dy = to.y - from.y;
            double dz = to.z - from.z;
            double extraVertical = Math.abs(dy) > 2.0D ? (Math.abs(dy) - 2.0D) * 1.5D : 0.0D;
            return Math.sqrt(dx * dx + dy * dy + dz * dz) + extraVertical;
        }

        public static boolean shouldStayOpenForNextFluid(BlockPos3 activeHatchPos,
                                                         List<BlockPos3> orderedInputHatches,
                                                         int nextFluidIdx,
                                                         int totalFluids,
                                                         int nextOverflowOffset) {
            if (activeHatchPos == null || orderedInputHatches == null || orderedInputHatches.isEmpty()) {
                return false;
            }
            if (nextFluidIdx < 0 || nextFluidIdx >= totalFluids) {
                return false;
            }
            int idx = Math.floorMod(nextFluidIdx + Math.max(0, nextOverflowOffset), orderedInputHatches.size());
            return activeHatchPos.equals(orderedInputHatches.get(idx));
        }

        public static BlockPos3 resolveNextHint(List<BlockPos3> currentSequence,
                                                int currentIdx,
                                                List<BlockPos3> followUpSequence) {
            if (currentSequence != null && currentIdx + 1 < currentSequence.size()) {
                BlockPos3 next = currentSequence.get(currentIdx + 1);
                BlockPos3 cur = currentIdx >= 0 ? currentSequence.get(currentIdx) : null;
                if (next != null && !next.equals(cur)) {
                    return next;
                }
            }
            if (followUpSequence != null && !followUpSequence.isEmpty()) {
                BlockPos3 next = followUpSequence.get(0);
                BlockPos3 cur = (currentSequence != null && currentIdx >= 0 && currentIdx < currentSequence.size())
                        ? currentSequence.get(currentIdx) : null;
                if (next != null && !next.equals(cur)) {
                    return next;
                }
            }
            return null;
        }
    }

    /**
     * [FIX-038 / BUG-038]：多方块输出仓（Output Hatch）异种流体占仓与副产物背压排堵策略（零 Minecraft 类依赖）：
     * <ul>
     *   <li>GT5u 单流体输出仓（如 LV 8,000L 输出仓 {@code metaID=61}）只要残留 {@code >= 1L} 的异种流体（如 {@code 5000L carbondioxide}），
     *       便无法接收新配方的目标流体（如 {@code sulfurdioxide}），导致 EBF / LCR / DT 控制器直接停机死锁！</li>
     *   <li>首轮目标流体扫描阶段记录所有含有非零异种流体（{@code curOutAmountMb > 0}，不再硬卡 {@code >= 8000L} 阈值）的输出仓；</li>
     *   <li>一旦扫完所有输出仓确认 {@code visitCollected == 0 && !stageComplete && !controllerActive}，立即启动 {@code byproductUnblockPass}
     *       将该异种阻挡流体彻底排空至 {@code 0L}（{@code remNeedMb = curOutAmountMb}，绝不截断在 {@code 4000L} 留下残液继续锁仓！）。</li>
     * </ul>
     */
    public static final class OutputHatchUnblockPolicy {
        private OutputHatchUnblockPolicy() {}

        /** 判断当前扫描到的非目标流体输出仓（只要液量 {@code > 0} 且大于已记录值）是否应记为候选占仓排堵目标。 */
        public static boolean shouldRecordCandidateBlockingHatch(boolean isTargetFluid,
                                                                 int curOutAmountMb,
                                                                 int bestRecordedAmountMb) {
            return !isTargetFluid && curOutAmountMb > 0 && curOutAmountMb > bestRecordedAmountMb;
        }

        /** 判断在扫完所有输出仓且未收到目标产物、同时多方块控制器已停机时，是否应立即启动异种流体/副产物排空流程。 */
        public static boolean shouldStartByproductUnblockPass(int outputHatchIdx,
                                                              int totalOutputHatches,
                                                              int visitCollected,
                                                              boolean stageComplete,
                                                              int candidateHatchIdx,
                                                              boolean controllerActive) {
            return outputHatchIdx >= totalOutputHatches
                    && totalOutputHatches > 0
                    && visitCollected == 0
                    && !stageComplete
                    && candidateHatchIdx >= 0
                    && !controllerActive;
        }

        /** 计算排堵模式下需从占仓输出仓抽出的目标毫桶数（完整排空至 {@code 0L} 以彻底释放单流体输出仓）。 */
        public static int computeUnblockDrainTargetMb(int curOutAmountMb) {
            return Math.max(0, curOutAmountMb);
        }
    }

    /**
     * [FIX-047 / BUG-047]：大容量多方块工序「边补料边收货排副产」全链路协调策略（零 Minecraft 类依赖）：
     * <ul>
     *   <li>当多方块工序的总固体投料超过输入总线容量上限（如 4 槽 LV 输入总线上限 256 件，而工业高炉烧制 244x 铝锭需 610x 氧化铝粉 + 183x 碳粉）时，
     *       {@link Mode#COLLECT_OR_TOPUP} 在尝试补充输入总线/输入仓后，<b>严禁提前短路跳往 {@code WAIT_PROCESSING}</b>，
     *       必须紧接着进入 {@code BEGIN_OUTPUT_COLLECTION} 完整巡检 {@code Output Bus} 与 {@code Output Hatch}，同步收取已烧好的锭并排空二氧化碳副产物；</li>
     *   <li>仅当玩家随身背包内确实携带有待补投的剩余固体/催化剂时才在 {@link Mode#COLLECT_OR_TOPUP} 首步访问输入总线，杜绝空手白跑输入总线；</li>
     *   <li>当主产物为固体且存在流体副产物（如铝锭 + 3000L 二氧化碳）时，即便刚从 {@code Output Bus} 收齐最后一批固体主产物使 {@code stageComplete == true}，
     *       只要手头仍有空流体单元，也必须在紧随其后的 {@code Output Hatch} 访问中顺手抽空残余副产物流体，防止留下 15,000L 二氧化碳堵死下一轮高炉任务；</li>
     *   <li>对发生无进展停滞（{@code emptyCollectVisits >= 1}）且控制器未激活的多方块，只复核已观察到存液的 {@code Output Hatch} 是否堵塞；</li>
     *   <li>输出仓抽液只按确实装入玩家容器的毫桶数入账，并发产液另做整批核验。</li>
     * </ul>
     */
    public static final class MultiblockTopUpCollectPolicy {
        /** 单座多方块输入总线在单轮流式补料预取中每种固体原料建议携带的基准上限（2 组 = 128 件/总线）。 */
        public static final int TOPUP_CARRY_ITEMS_PER_INPUT_BUS = 128;

        private MultiblockTopUpCollectPolicy() {}

        /** 判断 {@link Mode#COLLECT_OR_TOPUP} 首步是否应当先走向输入总线补投固体原料或催化剂。 */
        public static boolean shouldVisitInputBusOnCollectOrTopUp(boolean hasRemainingSolidOrCatalyst,
                                                                  boolean playerCarryingAnyRemainingSolidOrCatalyst,
                                                                  boolean hasInputBuses) {
            return hasRemainingSolidOrCatalyst && playerCarryingAnyRemainingSolidOrCatalyst && hasInputBuses;
        }

        /** 判断在完成输入总线/输入仓补料扫描后，是否必须紧接着衔接输出总线与输出仓的产物收取与副产排空。 */
        public static boolean shouldProceedToOutputCollectionAfterTopUp(Mode mode,
                                                                        boolean outputCollectionStartedThisVisit) {
            return mode == Mode.COLLECT_OR_TOPUP && !outputCollectionStartedThisVisit;
        }

        /** 判断在扫完 {@code Output Bus} 后是否应当继续前往 {@code Output Hatch} 抽取流体产物/副产物或排查占仓残液。 */
        public static boolean shouldCheckOutputHatchesAfterOutputBus(boolean recipeProducesFluid,
                                                                     int emptyCollectVisits,
                                                                     int visitCollected,
                                                                     boolean controllerActive,
                                                                     boolean hasOutputHatches) {
            if (!hasOutputHatches) {
                return false;
            }
            return recipeProducesFluid || (emptyCollectVisits >= 1 && visitCollected <= 0 && !controllerActive);
        }

        /** 判断打开 {@code Output Hatch} 后是否应继续抽取仓内流体（兼容固体主产物刚收齐后的尾批副产二氧化碳清理）。 */
        public static boolean shouldDrainOutputHatchTank(boolean primaryOutputIsFluid,
                                                         boolean stageComplete,
                                                         boolean byproductUnblockPass,
                                                         int drainZeroAttempts,
                                                         int tankFluidAmountMb) {
            if (drainZeroAttempts >= 3 || tankFluidAmountMb <= 0) {
                return false;
            }
            return !stageComplete || !primaryOutputIsFluid || byproductUnblockPass;
        }

        /** 仅对未完工的目标液体或需疏通的副产物请求排液容器。 */
        public static boolean shouldFlagWaitingForEmptyCellsOnOutputHatch(boolean stageComplete,
                                                                          boolean isTargetFluid,
                                                                          boolean byproductUnblockPass) {
            return !stageComplete && (isTargetFluid || byproductUnblockPass);
        }

        /** 液位下降只用于交叉核验，未收到的流体不能计作产物。 */
        public static int computeVerifiedOutputDrainMb(int tankBeforeMb,
                                                       int tankAfterMb,
                                                       int playerInvBeforeMb,
                                                       int playerInvAfterMb) {
            int gain = playerInvAfterMb - playerInvBeforeMb;
            return gain > 0 && (long) tankBeforeMb - tankAfterMb <= gain ? gain : 0;
        }

        /** 计算多方块 {@code COLLECT_OR_TOPUP} 单趟前往仓储补取每种固体原料的目标携带上限，留足背包空槽用于收锭与排液。 */
        public static int computeMultiblockTopUpTargetCarryPerSolidKey(int remainingDeficit,
                                                                       int inputBusCount,
                                                                       int singleBatchMin) {
            if (remainingDeficit <= 0) return 0;
            int busCap = Math.max(1, inputBusCount) * TOPUP_CARRY_ITEMS_PER_INPUT_BUS;
            int waveCap = Math.max(Math.max(1, singleBatchMin), busCap);
            return Math.min(remainingDeficit, waveCap);
        }
    }

    private enum Phase {
        INIT,
        CHECK_OLD_FLUID,
        REPAIR_MAINTENANCE_CLICK,
        ENABLE_WORK_WALK,
        ENABLE_WORK_CLICK,
        WALK_AND_OPEN_SUB,
        IN_INPUT_BUS,
        IN_INPUT_HATCH,
        BEGIN_OUTPUT_COLLECTION,
        READ_OUTPUTS,
        WAIT_PROCESSING,
        IN_OUTPUT_BUS,
        IN_OUTPUT_CHEST,
        IN_OUTPUT_HATCH,
        IN_RETRIEVE_CATALYSTS,
        IN_RECLAIM_INPUT_HATCHES,
        CLOSE_SUB,
        DONE_OR_FAIL
    }

    private final ActiveMachineRun run;
    private final AdjacentOutput adjacentOutput = new AdjacentOutput();
    private final ProductionPlan.PlannedStage stage;
    private final WorldStation station;
    private final Mode mode;
    private final GuiClickDriver clicker = new GuiClickDriver();

    private Phase phase = Phase.INIT;
    private int verifiedControllers;
    private final StationRead previousLiquid = new StationRead();
    private final StationRead outletRead = new StationRead();
    private final java.util.ArrayDeque<BlockPos3> outlets = new java.util.ArrayDeque<>();
    private final java.util.Set<BlockPos3> emptyThisCollection = new java.util.LinkedHashSet<>();
    private BlastFurnaceCheck preflight;
    private WorldStation failedController;
    private PreLoadFailure controllerFailure;
    private BlastFurnaceCheck diagnosis;
    private int probeMember;
    private String firstProblem;
    private WorldStation problemStation;
    private boolean specificProblem;

    /** 已扫过输出与副产物，再去逐台读控制器。任一炉还在加工时继续等实收。 */
    private Status diagnose(Minecraft mc) {
        if (diagnosis == null) {
            var member = members().get(probeMember);
            diagnosis = new BlastFurnaceCheck(run, member, true);
        }
        Status status = diagnosis.tick(mc);
        if (status == Status.RUNNING) return status;
        if (status == Status.DONE && !specificProblem) {
            run.emptyCollectVisits = 0;
            return resumeCollection(mc);
        }
        if (!specificProblem && (firstProblem == null || diagnosis.specific())) {
            firstProblem = diagnosis.failure();
            problemStation = members().get(probeMember);
            specificProblem = diagnosis.specific();
        }
        diagnosis.cancel(mc);
        diagnosis = null;
        if (++probeMember < members().size()) {
            diagnosis = new BlastFurnaceCheck(run, members().get(probeMember), true);
            return Status.RUNNING;
        }
        // 读控制器期间也可能刚出货。先让出并重新收一次，只有连续空访才报告。
        if (run.controllerProbes++ == 0) {
            traceOutlets(mc, true);
            return resumeCollection(mc);
        }
        traceOutlets(mc, false);
        failureReason = firstProblem + "\n已收=" + run.collectedOutput + "/" + stage.expectedOutputCount
                + " 空访=" + run.emptyCollectVisits + " 控制器复核=" + run.controllerProbes
                + " 物品出口=" + station.outputBuses + " 外接箱=" + run.outputBoxes.keySet() + run.transitDetail()
                + "\n" + run.busDiagnostic();
        return Status.FAILED;
    }

    // 两次控制器核对之间，顺着当前输出面重新请求读数。没有投料前库存的新出口只报告，不领旧货。
    private void traceOutlets(Minecraft mc, boolean refresh) {
        var telemetry = com.gtnhrts.world.WorkshopObservations.get();
        var product = stage.recipe.primaryOutput;
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        var checked = new java.util.HashSet<BlockPos3>();
        for (var member : members()) {
            for (var port : product.isFluid() ? member.outputHatches : member.outputBuses) {
                if (!checked.add(port)) continue;
                if (refresh) telemetry.approach(member, port);
                if (!mc.theWorld.blockExists(port.x, port.y, port.z)) continue;
                var tile = mc.theWorld.getTileEntity(port.x, port.y, port.z);
                if (!(tile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt)) continue;
                var face = gt.getFrontFacing();
                if (face == null || face == net.minecraftforge.common.util.ForgeDirection.UNKNOWN) continue;
                var start = port.offset(face.offsetX, face.offsetY, face.offsetZ);
                var ends = GtMachineInspector.outlets(mc.theWorld, start, face, product.isFluid());
                com.gtnhrts.FailureLog.event("复查出料 @" + port + " " + face + " → " + start + " 可见终点=" + ends);
                for (var pos : ends) {
                    if (checked.contains(pos) || run.otherRunPorts.contains(pos)
                            || !StorageAccessConfig.get().isStorageReadable(pos, feet, product)) continue;
                    if (refresh) telemetry.requestStorage(pos);
                    else {
                        var stock = telemetry.contents(pos);
                        if (stock == null) continue;
                        long seen = stock.entries().stream().filter(e -> product.matches(e.key())).mapToLong(e -> e.amount()).sum();
                        if (seen > 0) com.gtnhrts.FailureLog.event("出口可见 " + product.displayName + " ×" + seen
                                + " @" + pos + " 时间=" + stock.observedMs() + " 投料前记录=" + run.outputBoxes.get(pos));
                    }
                }
            }
        }
    }

    private Status resumeCollection(Minecraft mc) {
        if (mode != Mode.FULL) return Status.DONE;
        diagnosis = null;
        firstProblem = null;
        problemStation = null;
        specificProblem = false;
        probeMember = ticksSinceProgress = totalWaitTicks = 0;
        beginOutputCollection(mc);
        return Status.RUNNING;
    }

    private String controllerDetail = "";

    public WorldStation failedController() { return failedController; }
    /** Display only. A post-load diagnosis must not participate in pre-load reassignment. */
    public WorldStation diagnosedController() { return problemStation; }
    private boolean maintenanceAttempted;
    // 退避或改派后重建动作也不能再给同一台控制器贴胶带。
    private java.util.Set<BlockPos3> repairs = new java.util.HashSet<>();
    public void shareRepairs(java.util.Set<BlockPos3> attempted) { repairs = attempted; }
    private boolean finalByproductCheck;
    private boolean collectedSolidByproduct;

    static String busSummary(List<Slot> slots) {
        var occupied = new java.util.StringJoiner(", ", "[", "]");
        for (Slot slot : slots) {
            var item = slot.getStack();
            if (item == null || item.stackSize <= 0) continue;
            var key = ItemKeyAdapter.fromStack(item);
            occupied.add(slot.getSlotIndex() + "=" + (key == null ? "?" : key.canonicalKey()) + "×" + item.stackSize);
        }
        return occupied.toString();
    }
    private MultiblockWindow repairWindow;
    private TileEntity repairHatch;
    private long repairReadAt;

    // 控制器关窗后只允许短时使用同一台机器的维修回执。换仓、换机或更新的正常读数会撤销它。
    private boolean canRepair(Minecraft mc, BlockPos3 hatch) {
        if (repairWindow == null || repairHatch == null || System.nanoTime() - repairReadAt > 5_000_000_000L
                || !repairWindow.sameParts(mc) || !GtMachineInspector.permittedMaintenanceHatch(
                mc.theWorld, repairWindow.pos(), hatch)
                || repairHatch != mc.theWorld.getTileEntity(hatch.x, hatch.y, hatch.z) || repairHatch.isInvalid())
            return false;
        var newer = GtMachineInspector.controllerErrors(mc.theWorld, repairWindow.pos(), repairReadAt);
        return newer == null || GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, repairWindow.pos(), hatch);
    }

    private Phase afterWalkPhase;
    private Phase afterClosePhase;
    private WalkAndOpenAction activeWalk;
    private BlockPos3 activeHatchPos;
    private MultiblockWindow window;
    private record CatalystMove(ItemKey key, int inventoryBefore, int busBefore, boolean loading, Slot destination,
                                ItemStack sample) {}
    private CatalystMove catalystMove;
    private int catalystSyncTicks;
    private int treeToolWait;

    private List<BlockPos3> activeInputBuses;
    private List<BlockPos3> activeInputHatches;
    private List<BlockPos3> activeOutputBuses;
    private List<BlockPos3> activeOutputHatches;

    private final List<Map.Entry<ItemKey, Integer>> fluidLoadQueue = new ArrayList<>();
    private final List<BlockPos3> reclaimHatchQueue = new ArrayList<>();
    private int reclaimHatchIdx;
    private int inputBusIdx;
    private int outputBusIdx;
    private int fluidLoadIdx;
    private int fluidHatchOverflowOffset;
    private int outputHatchIdx;
    private int previousFluidHatch;
    private Container previousFluidWindow;
    private int previousFluidWait;

    private boolean loggedInputBus;
    private boolean circuitSent;
    private int circuitWait;
    private boolean checkingInputBuses;
    private int busSyncWait;
    private int bindingWait;
    private record BusTransfer(ItemKey key, ItemStack sample, int requested, int playerBefore,
                               int busBefore, Slot destination, boolean loading, MachineTransfer.Solid receipt) {}
    private BusTransfer pendingBus;
    private int inputRetries, fluidRetries;
    private int permissionCheckTicks;
    private Slot rejectedTarget;

    private void reselectPort(boolean fluid) {
        if ((fluid ? ++fluidRetries : ++inputRetries) <= 3) return;
        failureReason = portReason(RtsI18n.zhEn("当前仓室没有可用槽位", "No usable slot at this port"));
        closeAndThen(Phase.DONE_OR_FAIL);
    }
    private boolean ownerWasActive;
    private int busSettleTicks;

    /** 服务器已经把玩家背包和光标都纠正回来了。清掉失效的取货意图，下一次按新库存选格。 */
    private BlockPos3 plainPickup;
    @Override public boolean reconcileRejected(Minecraft mc) {
        if (phase == Phase.IN_OUTPUT_CHEST) return adjacentOutput.reconcileRejected(mc);
        if (phase != Phase.IN_OUTPUT_BUS || window == null || !window.valid(mc)
                || mc.thePlayer.inventory.getItemStack() != null) return false;
        var open = window.container();
        if (pendingBus == null) {
            if (!adjacentOutput.discardEmptyShift(mc, open)) return false;
        } else {
            var receipt = pendingBus.receipt();
            if (pendingBus.loading() || !OutputPickup.emptyShift(mc, open, open.windowId, receipt.machineSlot,
                    receipt.gain(mc.thePlayer.inventory))) return false;
            plainPickup = activeHatchPos;
            pendingBus = null;
        }
        clicker.clear();
        loggedOutputBus = false;
        busSyncWait = 0;
        // 整窗已同步，下一次从当前总线重读。未成交不计作空访。
        return true;
    }
    private final BusLoadProgress busLoads = new BusLoadProgress();
    private int collectSettleTicks;
    private int visitCollected;
    private boolean loadedAnythingThisVisit;
    /** [FIX-047]：本次访问期间是否已启动过输出总线/输出仓的产物收取流程（确保补料结束后必走一次收货与排副产）。 */
    private boolean outputCollectionStartedThisVisit;
    private int totalWaitTicks;
    private int pollCooldown;
    private int ticksSinceProgress;

    private MultiblockFluidClick pendingFluid;
    private Map.Entry<ItemKey, Integer> pendingFluidInputEntry;
    private int drainZeroAttempts;
    /** [FIX-029]：本次多方块访问期间是否成功从任意输出仓抽出过流体。 */
    private boolean drainedAnyFluidThisVisit;
    private final Map<String, Integer> drainedMb = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private boolean loggedOutputBus;
    private boolean byproductUnblockPass;
    private int fullByproductHatchIdx = -1;
    private int fullByproductHatchMb;
    private boolean hatchFullThisPass;
    private int hatchCleanAttempts;
    private String blockedInputFluid;
    private int maintAttempts;
    private int maintWaitTicks;
    private boolean maintPathStarted;
    /** [FIX-034]：本次多方块装填访问中手头已投完的固体原料键集合（避免中断同次访问内其余固体输入的装填）。 */
    private final java.util.Set<ItemKey> exhaustedSolidInputsThisVisit = new java.util.HashSet<>();
    /** [FIX-040]：除当前多方块阶段外，其余未完成工序及最终目标预留的受保护原料与工具映射表（防倾倒误吞实体水单元/化学单元）。 */
    private final Map<ItemKey, Integer> protectedIngredients;
    private String failureReason = "";

    public MultiblockProcessAction(ProductionPlan.PlannedStage stage) {
        this(new ActiveMachineRun(stage, 0L), Mode.FULL, java.util.Collections.emptyMap());
    }

    public MultiblockProcessAction(ActiveMachineRun run, Mode mode) {
        this(run, mode, java.util.Collections.emptyMap());
    }

    /**
     * 构造带外部受保护原料定额表 {@code protectedIngredients} 的多方块执行动作（FIX-040），
     * 确保向输入仓倾倒通用流体时绝不侵占其他工序预留的实体满流体单元。
     */
    public MultiblockProcessAction(ActiveMachineRun run, Mode mode, Map<ItemKey, Integer> protectedIngredients) {
        this.run = run;
        this.stage = run.stage;
        this.station = run.assignedStation;
        this.mode = mode;
        this.protectedIngredients = protectedIngredients != null ? protectedIngredients : java.util.Collections.emptyMap();
        this.activeInputBuses = inputBuses();
        this.activeInputHatches = inputHatches();
        this.activeOutputBuses = outputBuses();
        this.activeOutputHatches = outputHatches();
        for (Map.Entry<ItemKey, Integer> e : run.remainingFluidsToLoad.entrySet()) {
            if (e.getValue() > 0 && run.directInput(e.getKey())) {
                fluidLoadQueue.add(e);
            }
        }
    }

    private List<BlockPos3> inputBuses() {
        return run.parallel == null ? station.inputBuses : run.parallel.buses;
    }

    private List<BlockPos3> outputBuses() {
        return run.parallel == null ? station.outputBuses : run.parallel.outputBuses;
    }

    private List<BlockPos3> inputHatches() {
        return run.parallel == null ? station.inputHatches : run.parallel.hatches;
    }

    private List<BlockPos3> outputHatches() {
        return run.parallel == null ? station.outputHatches : run.parallel.outputs;
    }

    /** 两侧独立时保留另一侧的整只容器。合并到一个进料口后，优先一次够量且能收回尾数的容器。 */
    public static FluidGuiHelper.SelectedFluidSlot selectHatchCell(ActiveMachineRun run, ContainerSlotAdapter slots,
            ItemKey key, int need, Map<ItemKey, Integer> reserved, FluidSlotSyncHandler tank, boolean privateInput) {
        String name = key.getFluidName();
        var group = run.parallel;
        if (group != null && (group.independentBlastFeeds || group.hatches.size() == 1
                && run.assignedStation.isBlastFurnace() && StageMetrics.canShareBlastFeed(run.stage.recipe))) {
            int other = run.remainingFluidsToLoad.getOrDefault(key, 0) - need;
            boolean topUp = run.canTopUpSplitOxygen(name);
            var demand = topUp ? run.committedFluidDemandMb : run.sharedFluidDemandMb;
            int keep = group.independentBlastFeeds
                    ? demand.getOrDefault(name.toLowerCase(java.util.Locale.ROOT), 0) : 0;
            var pour = MultiblockBatch.nextPour(slots.playerSlots.stream().map(Slot::getStack).toList(),
                    reserved, key, need, other, keep);
            if (pour != null) {
                var selected = FluidGuiHelper.selectPlayerSlotWithFluid(slots, name, need, reserved, run, tank,
                        privateInput, pour);
                if (selected != null) return selected.maxPourableCount <= pour.count() ? selected
                        : new FluidGuiHelper.SelectedFluidSlot(selected.slot, pour.count());
                // 无法回抽时仍保留已分给另一侧的定量罐。
                if (topUp && other > 0 && !tank.canDrainSlot()) return null;
            }
        }
        return FluidGuiHelper.selectPlayerSlotWithFluid(slots, name, need, reserved, run, tank, privateInput);
    }

    private List<WorldStation> members() {
        return run.parallel == null ? List.of(station) : run.parallel.members;
    }

    private WorldStation portOwner(BlockPos3 p) {
        return run.parallel == null ? station : run.parallel.owner(p);
    }

    public boolean hasPendingTransfer() {
        return pendingBus != null || catalystMove != null || pendingFluid != null || circuitSent
                || adjacentOutput.hasPendingTransfer() || clicker.hasQueuedOps();
    }

    public boolean canFinishLoading() {
        return (phase == Phase.IN_INPUT_BUS || phase == Phase.IN_INPUT_HATCH) && run.boundLine == null
                && !stage.recipe.isTreeFarm() && !hasPendingTransfer() && run.hasRemainingInputsToLoad()
                && loadedAnythingThisVisit;
    }

    private ClickReceipts.Hold hold(String reason) {
        return new ClickReceipts.Hold(portReason(reason));
    }

    private String portReason(String reason) {
        return activeHatchPos == null ? reason : reason + " @" + activeHatchPos;
    }

    private final Map<BlockPos3, Integer> portReopens = new java.util.HashMap<>();

    /** 原版点击等 S32，液面点击等实物。保留总线账单到原口重新同步，绝不重发原点击。 */
    public boolean tryAcceptBeforeWindowLoss(Minecraft mc) {
        if (window == null || window.port() == null || !window.sameParts(mc) || !window.pos().equals(activeHatchPos)
                || HeadlessContainerHelper.isServerContainerOpen(mc) || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || mc.thePlayer.inventory.getItemStack() != null || catalystMove != null || circuitSent
                || adjacentOutput.hasPendingTransfer() || phase == Phase.CLOSE_SUB) return false;
        var receipts = ClickReceipts.live();
        if (receipts.unsettled() && (!receipts.owns(window.container())
                || !receipts.allAcceptedOnSameConnection(mc.getNetHandler()))) return false;
        if (pendingBus != null) {
            if (portReopens.merge(activeHatchPos, 1, Integer::sum) > 2) return false;
            var receipt = pendingBus.receipt();
            receipt.accepted();
            if (!receipt.attempted && receipt.gain(mc.thePlayer.inventory) == 0) pendingBus = null;
            busSettleTicks = 0;
        } else if (pendingFluid != null) {
            int amount = pendingFluid.afterClose(mc);
            if (amount == 0) return false;
            pendingFluid.cancelRefresh();
            settleFluidClick(mc, amount);
            if (phase == Phase.CLOSE_SUB) {
                clicker.clear();
                window = null;
                return true;
            }
        } else return false;
        restartPort();
        return true;
    }

    private boolean reopenPort(Minecraft mc) {
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open != null && (window == null || open != window.container())) return false;
        if (window == null || window.port() == null || !window.sameParts(mc) || hasPendingTransfer()
                || ClickReceipts.live().unsettled() || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || mc.thePlayer.inventory.getItemStack() != null || phase == Phase.CLOSE_SUB
                || portReopens.merge(activeHatchPos, 1, Integer::sum) > 2) return false;
        if (open != null) HeadlessContainerHelper.closeServerContainerSafely(mc);
        restartPort();
        return true;
    }

    private void restartPort() {
        window = null;
        clicker.clear();
        previousFluidWindow = null;
        previousFluidWait = 0;
        startWalkTo(activeHatchPos, station.displayName, phase);
    }

    private Status missingPortSlots(Minecraft mc, String reason) {
        if (hasPendingTransfer()) {
            if (++busSyncWait < MultiblockTransfers.WAIT_TICKS) return Status.RUNNING;
            return invalidPort(reason);
        }
        if (reopenPort(mc)) return Status.RUNNING;
        if (phase == Phase.IN_INPUT_BUS && inputBusIdx + 1 < activeInputBuses.size()) inputBusIdx++;
        else if (phase == Phase.IN_OUTPUT_BUS && outputBusIdx + 1 < activeOutputBuses.size()) outputBusIdx++;
        else return invalidPort(reason);
        closeAndThen(phase);
        return Status.RUNNING;
    }

    private Status invalidPort(String reason) {
        if (hasPendingTransfer()) throw hold(reason);
        failureReason = portReason(reason);
        return Status.FAILED;
    }

    public WorldStation getStation() {
        return station;
    }

    private boolean occupiedBeforeLoad;
    private boolean busyDuringCleanup;
    private boolean openedInput;
    private boolean noInputRoute;

    @Override public PreLoadFailure preLoadFailure() {
        if (hasPendingTransfer()) return null;
        if (failedController != null) return (run.boundLine == null || run.usesMachineIo()) && !openedInput
                && !loadedAnythingThisVisit && mode != Mode.COLLECT_OR_TOPUP && run.hasUntouchedInputs()
                ? controllerFailure : null;
        return noInputRoute && HatchOrderPolicy.canReroute(mode, run, openedInput, loadedAnythingThisVisit)
                ? PreLoadFailure.NO_PATH : null;
    }

    public boolean needsOldOutputSpace() {
        return adjacentOutput.oldOutputs.needsSpace;
    }

    public boolean occupiedBeforeLoad() {
        return occupiedBeforeLoad;
    }

    @Override
    public int drainedFluidMb(String fluidName) {
        return drainedMb.getOrDefault(fluidName, 0);
    }

    public ActiveMachineRun getRun() {
        return run;
    }

    public Mode getMode() {
        return mode;
    }

    public BlockPos3 getCurrentHighlightPos() {
        if (adjacentOutput.currentBus() != null) return adjacentOutput.currentBus();
        return activeHatchPos != null ? activeHatchPos : station.pos;
    }

    /**
     * 组合其余未完成阶段的实体原料预留表与当前多方块阶段尚未装入输入总线的固体待投余量，生成实时受保护实体物品映射（FIX-040）。
     */
    private Map<ItemKey, Integer> buildLiveReservedSolidItems() {
        Map<ItemKey, Integer> live = new java.util.LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : protectedIngredients.entrySet()) {
            ItemKey k = e.getKey();
            int v = e.getValue() != null ? e.getValue() : 0;
            if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                live.merge(k, v, Integer::sum);
            }
        }
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            ItemKey k = e.getKey();
            int v = e.getValue() != null ? e.getValue() : 0;
            if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                live.merge(k, v, Integer::sum);
            }
        }
        for (ItemKey key : run.catalystsToLoad) live.merge(key, 1, Integer::sum);
        return live;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (station != null && !run.directOperationPermitted()) {
            var rules = StorageAccessConfig.get();
            var access = rules.stationAccess(station, null);
            if (!hasPendingTransfer() && (access == StorageAccessConfig.Access.UNKNOWN
                    || access == StorageAccessConfig.Access.OUT_OF_RANGE || access == StorageAccessConfig.Access.NOT_LISTED)
                    && ++permissionCheckTicks <= 20) return Status.RUNNING;
            String reason = com.gtnhrts.production.recipe.StationDiagnostics.restriction(station, rules, null);
            return invalidPort(reason.isEmpty() ? RtsI18n.zhEn("产线已接管或端口绑定已变化，请检查产线设置",
                    "Line ownership or ports changed. Check line settings") : reason);
        }
        permissionCheckTicks = 0;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return invalidPort("多方块交互时世界已变化");
        }

        BlockPos3 competing = run.activeExternalController(mc.theWorld);
        if (competing != null) {
            if (run.hasUntouchedInputs() && !hasPendingTransfer()) {
                occupiedBeforeLoad = true;
                return invalidPort("共用端口的另一台控制器已启动，暂缓投料 @" + competing);
            }
            throw hold("共用端口的其他控制器已启动，请核对物料 @" + competing);
        }
        if (!liveBindings(mc)) {
            return invalidPort("手动绑定的控制器或仓室未加载或已更换，请检查工作区");
        }
        if (window != null && !window.valid(mc)) {
            if (tryAcceptBeforeWindowLoss(mc) || reopenPort(mc)) return Status.RUNNING;
            if (pendingFluid != null && (pendingFluid.refreshingAfterClose(mc)
                    || tryAcceptBeforeWindowLoss(mc))) return Status.RUNNING;
            return invalidPort("多方块窗口、控制器或仓室已变化，请核对");
        }
        if (window == null && HeadlessContainerHelper.isServerContainerOpen(mc)
                && switch (phase) {
                    case IN_INPUT_BUS, IN_INPUT_HATCH, IN_OUTPUT_BUS, IN_OUTPUT_HATCH,
                            IN_RECLAIM_INPUT_HATCHES, IN_RETRIEVE_CATALYSTS, CHECK_OLD_FLUID -> true;
                    default -> false;
                }) return invalidPort("出现未绑定的多方块窗口");
        if (diagnosis != null) return diagnose(mc);
        if (!run.outputBoxesChecked) {
            // 首次采样还没有投料。控制器重新启动时只核销已取的旧货，随后交给调度器退避。
            if (!run.loadedOnce && run.isWorkingInWorld(mc)) busyDuringCleanup = true;
            if (busyDuringCleanup && !hasPendingTransfer()) return deferCleanup();
            Status status = adjacentOutput.prepare(mc, run);
            if (status == Status.FAILED) failureReason = adjacentOutput.failure;
            if (status != Status.DONE) return status;
        }
        boolean firstLoad = mode == Mode.LOAD_ONLY && !hasPendingTransfer()
                && !loadedAnythingThisVisit && !run.loadedOnce && run.hasUntouchedInputs()
                && com.gtnhrts.RtsConfig.avoidBusyMachines;
        if (firstLoad && (phase == Phase.INIT || phase == Phase.IN_INPUT_BUS || phase == Phase.IN_INPUT_HATCH)
                && clicker.isIdle() && run.isWorkingInWorld(mc)) {
            occupiedBeforeLoad = true;
            failureReason = "Multiblock occupied before loading";
            return Status.FAILED;
        }

        switch (phase) {
            case INIT: {
                // 按物理坐标逐个检查将要用到的流体输出仓。确认收妥旧液后才记录首批产量基线。
                if (!run.loadedOnce && mode != Mode.COLLECT_OR_TOPUP && run.boundLine == null
                        && stage.recipe.producesFluid()) {
                    var outlets = outputHatches();
                    if (previousFluidHatch < outlets.size()) {
                        var hatch = outlets.get(previousFluidHatch);
                        if (previousLiquid.port(mc, portOwner(hatch), hatch)) return Status.RUNNING;
                        var stock = previousLiquid.stock();
                        previousLiquid.reset();
                        if (stock == null || stock.entries().stream().noneMatch(this::mustDrainPrevious)) {
                            previousFluidHatch++;
                            return Status.RUNNING;
                        }
                        previousFluidWindow = null;
                        previousFluidWait = 0;
                        startWalkTo(hatch, "收取原有产液", Phase.CHECK_OLD_FLUID);
                        return Status.RUNNING;
                    }
                }
                if (stage.recipe.isTreeFarm() && (station.inputBuses.size() != 1 || station.outputBuses.isEmpty()
                        || run.parallel != null || stage.requiredTools.size() != 1)) {
                    failureReason = "树场需要一个独立输入总线、输出总线和一件工具 @" + station.pos;
                    return Status.FAILED;
                }
                if (stage.recipe.isTreeFarm() && !run.catalystsLoaded.isEmpty()) {
                    startWalkTo(station.inputBuses.get(0), "收回树场工具", Phase.IN_RETRIEVE_CATALYSTS);
                    return Status.RUNNING;
                }
                if ((!run.loadedOnce && mode != Mode.COLLECT_OR_TOPUP)
                        || (stage.recipe.isTreeFarm() && !run.catalystsToLoad.isEmpty())) {
                    var members = run.parallel == null ? List.of(station) : run.parallel.members;
                    if (verifiedControllers < members.size()) {
                        var member = members.get(verifiedControllers);
                        if (preflight == null) preflight = new BlastFurnaceCheck(run, member, false);
                        var status = preflight.tick(mc);
                        if (status == Status.RUNNING) return status;
                        controllerDetail = member.pos + " " + preflight.detail();
                        var hatch = member.getMaintenanceHatchPos();
                        if (preflight.repairWindow() != null && !maintenanceAttempted && hatch != null
                                && isWithinMaintenanceReach(mc, hatch)
                                && findDuctTapeOrToolboxSlot(mc) >= 0
                                && GtMachineInspector.permittedMaintenanceHatch(mc.theWorld, member.pos, hatch)
                                && repairs.add(member.pos)) {
                            repairWindow = preflight.repairWindow();
                            preflight = null;
                            repairHatch = mc.theWorld.getTileEntity(hatch.x, hatch.y, hatch.z);
                            repairReadAt = System.nanoTime();
                            activeHatchPos = hatch;
                            maintenanceAttempted = true;
                            maintAttempts = maintWaitTicks = 0;
                            phase = Phase.REPAIR_MAINTENANCE_CLICK;
                            return Status.RUNNING;
                        }
                        if (status == Status.FAILED) {
                            failedController = member;
                            controllerFailure = preflight.failureKind();
                            failureReason = preflight.failure();
                            return status;
                        }
                        if (!GtMachineInspector.controllerRecipeReady(mc.theWorld, member.pos, stage.recipe)) {
                            failureReason = stage.recipe.isTreeFarm()
                                    ? "树场控制器需要预先放入能产出 " + stage.recipe.primaryOutput.displayName + " 的树苗 @" + member.pos
                                    : "无法确认配方所需的控制器烙印或培养皿，请预先配置 @" + member.pos;
                            return Status.FAILED;
                        }
                        verifiedControllers++;
                        preflight = null;
                        maintenanceAttempted = false;
                        return Status.RUNNING;
                    }
                }
                run.checkingOldOutputs = false;
                visitCollected = 0;
                outputCollectionStartedThisVisit = false;
                GtnhRtsMod.LOG.info("[Multiblock] {} {} for {} (remItems={}, remFluids={})",
                        mode, station.displayName, stage, countPositive(run.remainingItemsToLoad), fluidLoadQueue.size());

                if (mode == Mode.COLLECT_OR_TOPUP) {
                    if (run.isComplete()) {
                        phase = Phase.WAIT_PROCESSING;
                        return Status.RUNNING;
                    }
                    // FIX-047：仅当玩家随身确实携带有待补投的剩余固体/催化剂或流体时才先去输入端补料，补完后必串联进入输出端收货排副产！
                    if (MultiblockTopUpCollectPolicy.shouldVisitInputBusOnCollectOrTopUp(
                            hasCarryableRemainingItems(), hasCarriedRemainingItemsInPlayerInv(mc), !inputBuses().isEmpty())) {
                        refreshOrderedInputPaths(mc);
                        inputBusIdx = 0;
                        startWalkTo(activeInputBuses.get(0), station.displayName + " Input Bus #1",
                                Phase.IN_INPUT_BUS, nextInputBusHint(0));
                    } else if (hasCarryableRemainingFluids() && hasCarriedRemainingFluidsInPlayerInv(mc) && !inputHatches().isEmpty()) {
                        activeInputHatches = HatchOrderPolicy.orderNearestNeighbor(inputHatches(), playerFeet(mc));
                        fluidLoadIdx = 0;
                        fluidHatchOverflowOffset = 0;
                        startNextFluidHatchLoad(mc);
                    } else {
                        beginOutputCollection(mc);
                    }
                    return Status.RUNNING;
                }

                return startEnableOrLoading(mc);
            }

            case CHECK_OLD_FLUID: {
                return checkPreviousFluid(mc);
            }

            case REPAIR_MAINTENANCE_CLICK: {
                BlockPos3 maintPos = activeHatchPos;
                if (!isWithinMaintenanceReach(mc, maintPos) || !canRepair(mc, maintPos)) {
                    GtnhRtsMod.LOG.info("[Multiblock] Maintenance Hatch @{} requires recheck", maintPos);
                    phase = Phase.INIT;
                    return Status.RUNNING;
                }
                if (maintWaitTicks > 0) {
                    maintWaitTicks--;
                    return Status.RUNNING;
                }
                if (maintAttempts >= 1) {
                    // 离开控制器窗口后错误位可能仍是旧值，不能在未收到新回执时反复消耗胶带。
                    phase = Phase.INIT;
                    return Status.RUNNING;
                }
                int slot = findDuctTapeOrToolboxSlot(mc);
                if (slot < 0) {
                    phase = Phase.INIT;
                    return Status.RUNNING;
                }
                if (slot >= 9) {
                    int hb = 8;
                    for (int i = 8; i >= 0; i--) {
                        if (mc.thePlayer.inventory.mainInventory[i] == null) { hb = i; break; }
                    }
                    HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, hb);
                    maintWaitTicks = 3;
                    return Status.RUNNING;
                }
                mc.thePlayer.inventory.currentItem = slot;
                mc.playerController.updateController();
                net.minecraftforge.common.util.ForgeDirection front = net.minecraftforge.common.util.ForgeDirection.NORTH;
                TileEntity mteTile = mc.theWorld.getTileEntity(maintPos.x, maintPos.y, maintPos.z);
                if (mteTile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                    net.minecraftforge.common.util.ForgeDirection f =
                            ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) mteTile).getFrontFacing();
                    if (f != null && f != net.minecraftforge.common.util.ForgeDirection.UNKNOWN) front = f;
                }
                net.minecraft.util.Vec3 hitVec = net.minecraft.util.Vec3.createVectorHelper(
                        maintPos.x + 0.5 + front.offsetX * 0.5,
                        maintPos.y + 0.5 + front.offsetY * 0.5,
                        maintPos.z + 0.5 + front.offsetZ * 0.5);
                net.minecraft.util.Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
                com.gtnhrts.navigation.api.Rotation rot = com.gtnhrts.navigation.api.Rotation.lookAt(
                        eye.xCoord, eye.yCoord, eye.zCoord, hitVec.xCoord, hitVec.yCoord, hitVec.zCoord);
                NavigationEngine.get().input().faceInteraction(mc.thePlayer, rot);
                if (mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                            rot.yaw, rot.pitch, mc.thePlayer.onGround));
                }
                ItemStack held = mc.thePlayer.getCurrentEquippedItem();
                boolean ok = mc.playerController.onPlayerRightClick(
                        mc.thePlayer, mc.theWorld, held,
                        maintPos.x, maintPos.y, maintPos.z, front.ordinal(), hitVec);
                if (ok) mc.thePlayer.swingItem();
                maintAttempts++;
                maintWaitTicks = 5;
                GtnhRtsMod.LOG.info("[Multiblock] Applied {} to Maintenance Hatch @{} face={} (attempt {}, ok={})",
                        held != null ? held.getDisplayName() : "?", maintPos, front, maintAttempts, ok);
                return Status.RUNNING;
            }

            case ENABLE_WORK_WALK: {
                if (!GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, station.pos)) {
                    NavigationEngine.get().cancel();
                    return startLoadingAfterMaintenance(mc);
                }
                if (isWithinMaintenanceReach(mc, station.pos)) {
                    NavigationEngine.get().cancel();
                    phase = Phase.ENABLE_WORK_CLICK;
                    maintWaitTicks = 0;
                    return Status.RUNNING;
                }
                if (!maintPathStarted) {
                    maintPathStarted = true;
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    NavigationEngine.get().setGoalAndPath(
                            Goals.near(station.pos.x, station.pos.y, station.pos.z, 2));
                    return Status.RUNNING;
                }
                NavigationEngine.State st = NavigationEngine.get().getState();
                if (st == NavigationEngine.State.ARRIVED
                        || st == NavigationEngine.State.IDLE
                        || st == NavigationEngine.State.FAILED) {
                    if (isWithinMaintenanceReach(mc, station.pos)) {
                        phase = Phase.ENABLE_WORK_CLICK;
                        maintWaitTicks = 0;
                        return Status.RUNNING;
                    }
                    return startLoadingAfterMaintenance(mc);
                }
                return Status.RUNNING;
            }

            case ENABLE_WORK_CLICK: {
                if (!GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, station.pos)) {
                    GtnhRtsMod.LOG.info("[Multiblock] {} controller @{} verified work-enabled (allowed=true)!",
                            station.displayName, station.pos);
                    return startLoadingAfterMaintenance(mc);
                }
                if (maintWaitTicks > 0) {
                    maintWaitTicks--;
                    return Status.RUNNING;
                }
                if (maintAttempts >= 3) {
                    return startLoadingAfterMaintenance(mc);
                }
                int slot = findSoftMalletSlot(mc);
                if (slot < 0) {
                    return startLoadingAfterMaintenance(mc);
                }
                if (slot >= 9) {
                    int hb = 8;
                    for (int i = 8; i >= 0; i--) {
                        if (mc.thePlayer.inventory.mainInventory[i] == null) { hb = i; break; }
                    }
                    HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, hb);
                    maintWaitTicks = 3;
                    return Status.RUNNING;
                }
                mc.thePlayer.inventory.currentItem = slot;
                mc.playerController.updateController();
                net.minecraftforge.common.util.ForgeDirection front = net.minecraftforge.common.util.ForgeDirection.SOUTH;
                TileEntity ctrlTile = mc.theWorld.getTileEntity(station.pos.x, station.pos.y, station.pos.z);
                if (ctrlTile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                    net.minecraftforge.common.util.ForgeDirection f =
                            ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) ctrlTile).getFrontFacing();
                    if (f != null && f != net.minecraftforge.common.util.ForgeDirection.UNKNOWN) front = f;
                }
                net.minecraft.util.Vec3 hitVec = net.minecraft.util.Vec3.createVectorHelper(
                        station.pos.x + 0.5 + front.offsetX * 0.5,
                        station.pos.y + 0.5 + front.offsetY * 0.5,
                        station.pos.z + 0.5 + front.offsetZ * 0.5);
                net.minecraft.util.Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
                com.gtnhrts.navigation.api.Rotation rot = com.gtnhrts.navigation.api.Rotation.lookAt(
                        eye.xCoord, eye.yCoord, eye.zCoord, hitVec.xCoord, hitVec.yCoord, hitVec.zCoord);
                NavigationEngine.get().input().faceInteraction(mc.thePlayer, rot);
                if (mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(new net.minecraft.network.play.client.C03PacketPlayer.C05PacketPlayerLook(
                            rot.yaw, rot.pitch, mc.thePlayer.onGround));
                }
                ItemStack held = mc.thePlayer.getCurrentEquippedItem();
                boolean ok = mc.playerController.onPlayerRightClick(
                        mc.thePlayer, mc.theWorld, held,
                        station.pos.x, station.pos.y, station.pos.z, front.ordinal(), hitVec);
                if (ok) mc.thePlayer.swingItem();
                maintAttempts++;
                maintWaitTicks = 5;
                GtnhRtsMod.LOG.info("[Multiblock] Soft-mallet enabling {} controller @{} face={} (attempt {}, ok={})",
                        station.displayName, station.pos, front, maintAttempts, ok);
                return Status.RUNNING;
            }

            case WALK_AND_OPEN_SUB: {
                Status st = activeWalk.tick(mc);
                if (st == Status.FAILED) {
                    if (afterWalkPhase == Phase.IN_INPUT_BUS && activeWalk.failedBeforeOpen()
                            && HatchOrderPolicy.canReroute(mode,run,openedInput,loadedAnythingThisVisit)) {
                        int next = HatchOrderPolicy.nextUntriedBus(activeInputBuses,inputBusIdx);
                        if (next >= 0) {
                            GtnhRtsMod.LOG.warn("[Multiblock] Input bus @{} unreachable, trying @{} before loading",
                                    activeHatchPos,activeInputBuses.get(next));
                            activeWalk.cancel(mc);
                            inputBusIdx = next;
                            startWalkTo(activeInputBuses.get(next),station.displayName + " Input Bus #" + (next + 1),
                                    Phase.IN_INPUT_BUS,nextInputBusHint(next));
                            return Status.RUNNING;
                        }
                        noInputRoute = true;
                    }
                    failureReason = activeWalk.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    Port port = switch (afterWalkPhase) {
                        case IN_INPUT_BUS, IN_RETRIEVE_CATALYSTS -> Port.INPUT_BUS;
                        case IN_OUTPUT_BUS -> Port.OUTPUT_BUS;
                        case IN_INPUT_HATCH, IN_RECLAIM_INPUT_HATCHES -> Port.INPUT_HATCH;
                        case IN_OUTPUT_HATCH, CHECK_OLD_FLUID -> Port.OUTPUT_HATCH;
                        default -> throw hold("无法确认多方块交互类型");
                    };
                    window = MultiblockWindow.capture(mc, activeHatchPos, port, members());
                    // 开窗和多方块绑定可能相差几刻。此时尚未点击，只重读当前窗口。
                    if (window == null && HeadlessContainerHelper.isServerContainerOpen(mc)
                            && !HeadlessContainerHelper.isPlayerOwnedWindow(mc) && ++bindingWait <= 4)
                        return Status.RUNNING;
                    if (window == null) {
                        if (!HeadlessContainerHelper.isServerContainerOpen(mc)
                                && !HeadlessContainerHelper.isPlayerOwnedWindow(mc) && !hasPendingTransfer()
                                && mc.thePlayer.inventory.getItemStack() == null
                                && portReopens.merge(activeHatchPos, 1, Integer::sum) <= 2) {
                            startWalkTo(activeHatchPos, station.displayName, afterWalkPhase);
                            return Status.RUNNING;
                        }
                        return invalidPort("无法核对多方块窗口的实际方块");
                    }
                    activeWalk = null;
                    if (afterWalkPhase == Phase.IN_INPUT_BUS || afterWalkPhase == Phase.IN_INPUT_HATCH) openedInput = true;
                    loggedInputBus = false;
                    loggedOutputBus = false;
                    circuitWait = 0;
                    busSyncWait = 0;
                    collectSettleTicks = 0;
                    hatchCleanAttempts = 0;
                    drainZeroAttempts = 0;
                    phase = afterWalkPhase;
                }
                return Status.RUNNING;
            }

            case IN_INPUT_BUS: {
                if (!HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (inputBusIdx < activeInputBuses.size()) {
                        startWalkTo(activeInputBuses.get(inputBusIdx),
                                station.displayName + " Input Bus #" + (inputBusIdx + 1),
                                Phase.IN_INPUT_BUS, nextInputBusHint(inputBusIdx));
                    } else if (fluidLoadIdx < fluidLoadQueue.size()
                            && (mode != Mode.COLLECT_OR_TOPUP || hasCarriedRemainingFluidsInPlayerInv(mc))) {
                        startNextFluidHatchLoad(mc);
                    } else if (mode == Mode.LOAD_ONLY) {
                        run.loadedOnce = true;
                        phase = Phase.DONE_OR_FAIL;
                    } else if (MultiblockTopUpCollectPolicy.shouldProceedToOutputCollectionAfterTopUp(
                            mode, outputCollectionStartedThisVisit)) {
                        beginOutputCollection(mc);
                    } else {
                        phase = Phase.WAIT_PROCESSING;
                        pollCooldown = 15;
                    }
                    return Status.RUNNING;
                }
                Container open = window.container();
                TileEntity te = window.tile();
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, portOwner(activeHatchPos), te);
                if (++busSyncWait < 8 && !com.gtnhrts.interaction.window.ChestWindowSync.received(open))
                    return Status.RUNNING;
                if (slots.machineInputSlots.isEmpty()) return missingPortSlots(mc, "输入总线槽位已变化");
                if (pendingBus == null) {
                    run.lastInputBusContents.put(activeHatchPos, busSummary(slots.machineInputSlots));
                    com.gtnhrts.world.WorkshopObservations.get().window(activeHatchPos, open, slots.machineInputSlots);
                }
                if (pendingBus != null || catalystMove != null) {
                    if (!stage.recipe.isTreeFarm() && circuitState(open, te, slots) != MultiblockTransfers.Circuit.READY)
                        throw hold("投料过程中编程电路已改变");
                    verifyDestination();
                    ownerWasActive |= window.ownerActive(mc);
                }
                if (advanceBusClicks(mc, open, slots)) return Status.RUNNING;
                if (pendingBus != null) return confirmBusTransfer(mc, slots);
                if (catalystMove != null) return confirmCatalyst(mc, slots);
                if (stage.recipe.isTreeFarm()) {
                    if (!run.catalystsLoaded.isEmpty()) {
                        // Keep the bus open. Remove the tool as soon as processing starts, or after
                        // 40 ticks even if the active bit was never synced (normal cycle = 100 ticks).
                        if (!run.isWorkingInWorld(mc) && ++treeToolWait < 40) return Status.RUNNING;
                        phase = Phase.IN_RETRIEVE_CATALYSTS;
                        return Status.RUNNING;
                    }
                    if (slots.machineInputSlots.stream().anyMatch(s -> s != slots.circuitSlot && s.getHasStack())
                            || run.isWorkingInWorld(mc) || run.catalystsToLoad.size() != 1) {
                        failureReason = "树场输入总线非空或正在运行，已停止放入工具 @" + activeHatchPos;
                        return Status.FAILED;
                    }
                }
                // 每一条物理总线独立核对，后续总线不能借用第一条的许可。
                Map<ItemKey, Integer> current = inputContents(slots);
                if (!MultiblockTransfers.accountedFor(run.loadedBusItems.getOrDefault(activeHatchPos, Map.of()), current)) {
                    if (busSyncWait < 12) return Status.RUNNING;
                    if (!run.hasUntouchedInputs() || loadedAnythingThisVisit || circuitSent)
                        throw hold("输入总线中发现非本工序物品或数量异常，请核对余料 " + current);
                    occupiedBeforeLoad = RtsConfig.avoidBusyMachines;
                    return invalidPort("输入总线已有物品，请核对余料 " + current);
                }
                if (run.loadedBusItems.containsKey(activeHatchPos))
                    run.loadedBusItems.put(activeHatchPos, current);
                if (!loggedInputBus) {
                    loggedInputBus = true;
                    GtnhRtsMod.LOG.info("[Multiblock] Input Bus@{} inputs={} reqCircuit={}",
                            activeHatchPos, slots.machineInputSlots.size(), stage.recipe.requiredCircuit);
                }
                if (!stage.recipe.isTreeFarm()) {
                    switch (circuitState(open, te, slots)) {
                        case SEND -> {
                            if (station.setup.circuit() >= 0) throw hold("预设电路已变化，请核对 #" + station.setup.circuit());
                            if (!current.isEmpty() || window.ownerActive(mc))
                                throw hold("输入总线已有原料或正在加工，无法安全更改电路");
                            circuitSent = true;
                            if (!GtCircuitHelper.trySetCircuit(open, slots.circuitSlot, stage.recipe.requiredCircuit))
                                throw hold("无法确认编程电路设置请求");
                            return Status.RUNNING;
                        }
                        case WAIT -> { circuitWait++; return Status.RUNNING; }
                        case HOLD -> throw hold("未确认编程电路 #" + stage.recipe.requiredCircuit);
                        case READY -> circuitSent = false;
                    }
                }
                if (checkingInputBuses) {
                    if (++inputBusIdx < activeInputBuses.size()) {
                        closeAndThen(Phase.IN_INPUT_BUS);
                        return Status.RUNNING;
                    }
                    checkingInputBuses = false;
                    inputBusIdx = 0;
                    java.util.Collections.reverse(activeInputBuses);
                }

                // 2. 放入非消耗催化剂 / 模具
                for (ItemKey cat : new ArrayList<>(run.catalystsToLoad)) {
                    Slot src = findMatchingPlayerSlot(mc, slots, cat);
                    Slot dst = src == null ? null : findFreeInputBusSlot(slots.machineInputSlots, src.getStack(), 0);
                    if (stage.recipe.isTreeFarm() && (src == null || dst == null
                            || com.gtnhrts.navigation.world.ToolSet1710.isUnusableForCrafting(src.getStack())
                            || !dst.isItemValid(src.getStack()))) {
                        failureReason = "树场工具不可用或输入总线拒收 " + cat.displayName + " @" + activeHatchPos;
                        return Status.FAILED;
                    }
                    if (src != null && dst != null) {
                        if (!src.canTakeStack(mc.thePlayer)) {
                            reselectPort(false);
                            return Status.RUNNING;
                        }
                        beginCatalystMove(mc, slots, cat, true, src, dst);
                        clicker.enqueueMoveExact(open, src, dst, 1);
                        return Status.RUNNING;
                    }
                }

                // 3. 放入固体消耗性输入原料
                for (Map.Entry<ItemKey, Integer> entry : run.remainingItemsToLoad.entrySet()) {
                    if (!run.directInput(entry.getKey())) continue;
                    int need = entry.getValue();
                    if (run.parallel != null) need = run.parallel.limit(activeHatchPos, entry.getKey(), need);
                    if (need <= 0) continue;
                    ItemKey key = entry.getKey();
                    // 跳过本趟流式装填中手头已耗尽的原料键，继续装填其余可用固体输入（FIX-034）
                    if (exhaustedSolidInputsThisVisit.contains(key)) continue;
                    Slot src = findMatchingPlayerSlot(mc, slots, key);
                    if (src == null || src.getStack() == null) {
                        int mainInvCount = countInPlayerMainInv(mc, key);
                        if (mainInvCount > 0 && busSyncWait < 20) {
                            return Status.RUNNING;
                        }
                        // [FIX-034]：流式多波次投料下，若该固体已至少装入 1 批或本次已有装填进展，先跳过该项继续装填其余固体并在下波补投
                        int initialSolidNeed = stage.consumedInputs.getOrDefault(key, need);
                        int singleBatchSolid = Math.max(1, initialSolidNeed / Math.max(1, stage.batches));
                        boolean loadedAtLeastOneBatch = (initialSolidNeed - entry.getValue()) >= singleBatchSolid;
                        if (mode == Mode.COLLECT_OR_TOPUP
                                || (mode == Mode.LOAD_ONLY && (loadedAnythingThisVisit || loadedAtLeastOneBatch))) {
                            exhaustedSolidInputsThisVisit.add(key);
                            continue;
                        }
                        if (mainInvCount == 0 && run.boundLine == null) {
                            run.missingCarriedInput = key;
                        } else {
                            failureReason = "Missing input in inventory for multiblock: " + need + "x " + key.displayName
                                    + " (mainInv=" + mainInvCount + ", playerSlots=" + slots.playerSlots.size() + ")";
                        }
                        closeAndThen(Phase.DONE_OR_FAIL);
                        return Status.RUNNING;
                    }
                    int reserve = countOtherUnloadedBusTypes(slots.machineInputSlots, key);
                    var targets = rejectedTarget == null ? slots.machineInputSlots
                            : slots.machineInputSlots.stream().filter(slot -> slot != rejectedTarget).toList();
                    Slot dst = findFreeInputBusSlot(targets, src.getStack(), reserve);
                    if (dst == null) {
                        for (var other : slots.playerSlots) {
                            if (other == src || !other.canTakeStack(mc.thePlayer)
                                    || ProductionInventory.usable(other.getStack()) <= 0
                                    || !ItemKeyAdapter.stackMatches(other.getStack(), key)) continue;
                            dst = findFreeInputBusSlot(targets, other.getStack(), reserve);
                            if (dst != null) {
                                src = other;
                                break;
                            }
                        }
                    }
                    if (dst == null && rejectedTarget != null) {
                        rejectedTarget = null;
                        dst = findFreeInputBusSlot(slots.machineInputSlots, src.getStack(), reserve);
                    }
                    if (dst == null) {
                        continue; // 当前输入总线对该物品已装满；继续尝试装入配方所需的其他不同输入原料！
                    }
                    int space = Math.min(dst.getSlotStackLimit(), src.getStack().getMaxStackSize())
                            - (dst.getHasStack() ? dst.getStack().stackSize : 0);
                    int move = Math.min(need, Math.min(ProductionInventory.usable(src.getStack()), space));
                    if (move <= 0) continue;
                    String mismatch = run.smeltingMismatch(src.getStack());
                    if (mismatch != null) {
                        failureReason = mismatch;
                        closeAndThen(Phase.DONE_OR_FAIL);
                        return Status.RUNNING;
                    }
                    GtnhRtsMod.LOG.info("[Multiblock] Loading {}x {} into Input Bus@{} (slot {} -> {})",
                            move, key.displayName, activeHatchPos, src.slotNumber, dst.slotNumber);
                    if (!beginBusTransfer(mc, slots, key, src, dst, move, true)) return Status.RUNNING;
                    clicker.enqueueBusInput(open, src, dst, move);
                    dispatchBus(mc, open);
                    return Status.RUNNING;
                }

                // 若当前输入总线已塞满且该多方块机器配有多格输入总线，继续尝试下一个输入总线！
                if ((countPositive(run.remainingItemsToLoad) > 0 || !run.catalystsToLoad.isEmpty())
                        && inputBusIdx + 1 < activeInputBuses.size()) {
                    inputBusIdx++;
                    closeAndThen(Phase.IN_INPUT_BUS);
                    return Status.RUNNING;
                }

                if (fluidLoadIdx < fluidLoadQueue.size()
                        && (mode != Mode.COLLECT_OR_TOPUP || hasCarriedRemainingFluidsInPlayerInv(mc))) {
                    closeAndThen(Phase.IN_INPUT_HATCH);
                } else if (mode == Mode.LOAD_ONLY) {
                    run.loadedOnce = true;
                    GtnhRtsMod.LOG.info("[Multiblock] Loaded {} -> leaving to run asynchronously ({})",
                            station.displayName, stage);
                    closeAndThen(Phase.DONE_OR_FAIL);
                } else if (MultiblockTopUpCollectPolicy.shouldProceedToOutputCollectionAfterTopUp(
                        mode, outputCollectionStartedThisVisit)) {
                    // FIX-047：补完（或检查完已满的）输入总线后必须继续前往 Output Bus / Output Hatch 收取产物并排空副产物流体！
                    closeAndThen(Phase.BEGIN_OUTPUT_COLLECTION);
                } else {
                    closeAndThen(Phase.WAIT_PROCESSING);
                }
                return Status.RUNNING;
            }

            case IN_INPUT_HATCH: {
                if (!HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (fluidLoadIdx < fluidLoadQueue.size()) {
                        startNextFluidHatchLoad(mc);
                    } else if (mode == Mode.LOAD_ONLY) {
                        run.loadedOnce = true;
                        GtnhRtsMod.LOG.info("[Multiblock] Loaded {} fluids -> leaving to run asynchronously ({})",
                                station.displayName, stage);
                        phase = Phase.DONE_OR_FAIL;
                    } else if (mode == Mode.COLLECT_OR_TOPUP) {
                        beginOutputCollection(mc);
                    } else {
                        phase = Phase.WAIT_PROCESSING;
                        pollCooldown = 15;
                    }
                    return Status.RUNNING;
                }
                if (++busSyncWait < 6) return Status.RUNNING;
                Container open = window.container();
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, portOwner(activeHatchPos), window.tile());
                com.gtnhrts.world.WorkshopObservations.get().window(activeHatchPos, open, List.of());
                Map.Entry<ItemKey, Integer> req = fluidLoadQueue.get(fluidLoadIdx);
                ItemKey fluidKey = req.getKey();
                int needMb = req.getValue();
                boolean splitBlast = run.parallel != null && run.parallel.independentBlastFeeds;
                if (run.parallel != null) {
                    needMb = run.parallel.limit(activeHatchPos, fluidKey, needMb);
                }

                // 仅当该流体输入仓内已无任何同种槽位或空闲槽位时，才排空冲突的残留流体
                // （完整保留四重 / 九重多流体输入仓 MTEHatchMultiInput 内合法共存的其他流体！）
                // 且严禁排空 fluidLoadQueue 中后续待注入条目正好需要的流体！
                if (needMb > 0 && hatchCleanAttempts < 4 && drainZeroAttempts < 3
                        && FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName()) == null) {
                    boolean blockedByQueuedFluid = false;
                    for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
                        if (!fh.canFillSlot()) continue;
                        FluidStack cur = fh.getValue();
                        if (cur != null && cur.getFluid() != null && cur.amount > 0
                                && !cur.getFluid().getName().equalsIgnoreCase(fluidKey.getFluidName())) {
                            if (!fh.canDrainSlot() || !window.idleInput(mc) || isFluidNeededByQueue(cur.getFluid().getName())) {
                                blockedByQueuedFluid = true;
                                blockedInputFluid = cur.getLocalizedName();
                                continue;
                            }
                            // 输入仓窗口无法控制关联控制器，空闲也不能保证倒回后不会开工。
                            FluidGuiHelper.DrainFit emptyCell = run.drainSupply.usable(mc, FluidGuiHelper.preferSafeContainer(mc,
                                    slots, cur, buildLiveReservedSolidItems(), fh, true, Integer.MAX_VALUE));
                            if (emptyCell != null) {
                                hatchCleanAttempts++;
                                run.beforePreviousOutput(mc);
                                beginFluidDrainClick(mc, open, emptyCell, fh, cur, cur.amount);
                                return Status.RUNNING;
                            }
                            if (fluidHatchOverflowOffset + 1 >= activeInputHatches.size())
                                return requestDrainSupplies(cur, true, 0);
                        }
                    }
                    if (blockedByQueuedFluid) {
                        hatchFullThisPass = true;
                    }
                }

                if (needMb > 0 && !hatchFullThisPass) {
                    FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName());
                    if (tank == null) {
                        if (FluidGuiHelper.findFluidHandlers(open).stream().noneMatch(FluidSlotSyncHandler::canFillSlot)
                                && reopenPort(mc)) return Status.RUNNING;
                        if (fluidHatchOverflowOffset + 1 < activeInputHatches.size()) {
                            hatchFullThisPass = true;
                        } else {
                            failureReason = "Input Hatch @" + activeHatchPos + " cannot accept " + fluidKey.displayName;
                            closeAndThen(Phase.DONE_OR_FAIL);
                            return Status.RUNNING;
                        }
                    } else {
                        // 在向该输入仓倾倒我们自己的流体单元前，仅对仓内原本已有的同种流体抵扣一次需求量！
                        String name = fluidKey.getFluidName().toLowerCase(java.util.Locale.ROOT);
                        int alreadyInTank = FluidGuiHelper.getFluidAmountInTank(tank, name);
                        if (run.initialHatchFluids.computeIfAbsent(activeHatchPos, p -> new java.util.LinkedHashMap<>())
                                .putIfAbsent(name, alreadyInTank) == null) {
                            if (alreadyInTank > 0) run.recordInitialStandingInputFluid(fluidKey.getFluidName(), alreadyInTank);
                            int used = Math.min(needMb, Math.max(0, alreadyInTank));
                            if (!sharedPort(Port.INPUT_HATCH))
                                MachineTransfer.reuseInput(run, window.tile(), open, tank, alreadyInTank, used);
                            req.setValue(req.getValue() - used);
                            if (run.parallel != null) run.parallel.accepted(activeHatchPos, fluidKey, used);
                            needMb -= used;
                        }
                        if (needMb > 0 && tank.getFluidTank() != null
                                && tank.getFluidTank().getFluidAmount() >= tank.getFluidTank().getCapacity()) {
                            hatchFullThisPass = true;
                        }
                    }
                }
                // 独立进料口配额已足或容器只适合另一侧，都不表示仓满。
                boolean tryOtherSide = splitBlast && needMb == 0;
                if (!splitBlast && needMb == 0 && req.getValue() > 0) hatchFullThisPass = true;
                if (needMb > 0 && !hatchFullThisPass) {
                    FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName());
                    var reserved = buildLiveReservedSolidItems();
                    var selectedCell = selectHatchCell(run, slots, fluidKey, needMb, reserved, tank,
                            !sharedPort(Port.INPUT_HATCH));
                    if (selectedCell == null && run.parallel != null) {
                        int reassigned = run.parallel.reassignToFedFurnaces(activeHatchPos, fluidKey, req.getValue());
                        if (reassigned > 0) {
                            req.setValue(req.getValue() - reassigned);
                            com.gtnhrts.FailureLog.event("高炉共用总线，已注液的炉代做 " + activeHatchPos
                                    + " 的 " + reassigned + " L " + fluidKey.getFluidName() + "，待注入=" + req.getValue());
                            return Status.RUNNING;
                        }
                    }
                    Slot cellSlot = selectedCell != null ? selectedCell.slot : null;
                    if (cellSlot == null || cellSlot.getStack() == null) {
                        boolean oversized = FluidGuiHelper.onlyOversized(slots, fluidKey.getFluidName(), needMb, tank);
                        if (splitBlast && req.getValue() > needMb && fluidHatchOverflowOffset == 0
                                && (oversized || run.canTopUpSplitOxygen(fluidKey.getFluidName()))) {
                            // 本仓无法回抽时，另一仓可能恰有可用的定量罐。
                            tryOtherSide = true;
                        } else if (oversized) {
                            failureReason = FluidGuiHelper.excessMessage(fluidKey, needMb, stage, activeHatchPos);
                            if (splitBlast)
                                failureReason += run.parallel.otherHatchNeeds(activeHatchPos, fluidKey);
                            closeAndThen(Phase.DONE_OR_FAIL);
                            return Status.RUNNING;
                        }
                        // 用完了随身容器应立即续取，只有实际满仓才延后补料。
                        int initialFluidNeed = stage.consumedInputs.getOrDefault(fluidKey, needMb);
                        int singleBatchFluid = Math.max(1, initialFluidNeed / Math.max(1, stage.batches));
                        boolean pouredAtLeastOneBatch = (initialFluidNeed - req.getValue()) >= singleBatchFluid;
                        if (tryOtherSide || mode == Mode.COLLECT_OR_TOPUP
                                || (mode == Mode.LOAD_ONLY && (loadedAnythingThisVisit || pouredAtLeastOneBatch))) {
                            if (mode == Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit) {
                                run.lastFluidLoadStoppedByTankFull = FluidGuiHelper.tankFull(tank);
                                if (!tryOtherSide) run.requestFluidIfShort(fluidKey, run.isWorkingInWorld(mc) || run.progressing());
                            }
                        } else if (FluidGuiHelper.tankFull(tank)) {
                            run.lastFluidLoadStoppedByTankFull = true;
                        } else {
                            if (run.boundLine == null) run.missingCarriedInput = fluidKey;
                            else failureReason = "Missing fluid for multiblock: " + needMb + "L " + fluidKey.displayName;
                            closeAndThen(Phase.DONE_OR_FAIL);
                            return Status.RUNNING;
                        }
                    } else {
                        FluidStack fs = ItemKeyAdapter.getContainedFluid(cellSlot.getStack());
                        if (fs == null || fs.amount <= 0 || !cellSlot.canTakeStack(mc.thePlayer)
                                || tank == null || tank.getFluidTank() == null) {
                            reselectPort(true);
                            return Status.RUNNING;
                        }
                        int room = tank.getFluidTank().getCapacity() - tank.getFluidTank().getFluidAmount();
                        int[] plan = ProductionJob.FluidContainerReservationPolicy.computePourClickPlan(
                                cellSlot.getStack().stackSize, selectedCell.maxPourableCount, fs.amount, needMb);
                        if (plan[1] <= 0) {
                            reselectPort(true);
                            return Status.RUNNING;
                        }
                        if (room < fs.amount && !ItemKeyAdapter.isPartialFluidContainer(cellSlot.getStack())) {
                            hatchFullThisPass = true;
                            return Status.RUNNING;
                        }
                        boolean whole = plan[0] != 0 && (long) fs.amount * cellSlot.getStack().stackSize <= room;
                        pendingFluidInputEntry = req;
                        pendingFluid = new MultiblockFluidClick(mc, clicker, window, tank, cellSlot,
                                fs, null, fs.amount, whole, inputBatchSize(fluidKey), sharedPort(Port.INPUT_HATCH),
                                selectedCell.keepSharedRemainder);
                        return Status.RUNNING;
                    }
                }
                boolean overflowedToNextHatch = (hatchFullThisPass || tryOtherSide) && req.getValue() > 0
                        && fluidHatchOverflowOffset + 1 < activeInputHatches.size();
                if (overflowedToNextHatch && splitBlast) {
                    overflowedToNextHatch = req.getValue() > needMb && FluidGuiHelper.countUnreservedFluidMb(
                            mc, fluidKey.getFluidName(), buildLiveReservedSolidItems()) > 0;
                }
                if (hatchFullThisPass && !overflowedToNextHatch && req.getValue() > 0) {
                    if (blockedInputFluid != null && req.getValue().equals(stage.consumedInputs.get(fluidKey))
                            && !run.isWorkingInWorld(mc)) {
                        // 一滴都未投，去输出仓等不到成品。明确指出冲突，留住原机已投的固体。
                        failureReason = RtsI18n.zhEn("输入仓仍有 ", "Input hatch still holds ") + blockedInputFluid
                                + RtsI18n.zhEn("，没有空闲可用的仓注入 ", ". No idle hatch for ") + fluidKey.displayName;
                        closeAndThen(Phase.DONE_OR_FAIL);
                        return Status.RUNNING;
                    }
                    run.lastFluidLoadStoppedByTankFull = true;
                }
                hatchFullThisPass = false;
                if (overflowedToNextHatch) {
                    fluidHatchOverflowOffset++;
                    GtnhRtsMod.LOG.info("[Multiblock] Input Hatch@{} switching for {} (remaining {}L) -> hatch offset {}",
                            activeHatchPos, fluidKey.displayName, req.getValue(), fluidHatchOverflowOffset);
                    closeAndThen(Phase.IN_INPUT_HATCH);
                    return Status.RUNNING;
                }

                fluidLoadIdx++;
                blockedInputFluid = null;
                fluidHatchOverflowOffset = 0;
                if (fluidLoadIdx < fluidLoadQueue.size()) {
                    // 四重 / 九重多流体输入仓优化：若下一项待注入流体指向当前正打开的同一个输入仓，
                    // 直接留在 IN_INPUT_HATCH 状态紧接着继续倾倒，省去关窗再重开的无谓开销！
                    if (HatchOrderPolicy.shouldStayOpenForNextFluid(
                            activeHatchPos, activeInputHatches, fluidLoadIdx, fluidLoadQueue.size(), fluidHatchOverflowOffset)) {
                        hatchCleanAttempts = 0;
                        drainZeroAttempts = 0;
                        GtnhRtsMod.LOG.info("[Multiblock] Staying open on Multi-Input Hatch@{} for fluid #{}/{}",
                                activeHatchPos, fluidLoadIdx + 1, fluidLoadQueue.size());
                        return Status.RUNNING;
                    }
                    closeAndThen(Phase.IN_INPUT_HATCH);
                } else if (mode == Mode.LOAD_ONLY) {
                    run.loadedOnce = true;
                    GtnhRtsMod.LOG.info("[Multiblock] Loaded {} -> leaving to run asynchronously ({})",
                            station.displayName, stage);
                    closeAndThen(Phase.DONE_OR_FAIL);
                } else if (MultiblockTopUpCollectPolicy.shouldProceedToOutputCollectionAfterTopUp(
                        mode, outputCollectionStartedThisVisit)) {
                    // FIX-047：输入仓补液结束后同样必须串联前往 Output Bus / Output Hatch 收取产物！
                    closeAndThen(Phase.BEGIN_OUTPUT_COLLECTION);
                } else {
                    closeAndThen(Phase.WAIT_PROCESSING);
                }
                return Status.RUNNING;
            }

            case BEGIN_OUTPUT_COLLECTION: {
                beginOutputCollection(mc);
                return Status.RUNNING;
            }

            case READ_OUTPUTS: {
                if (!outlets.isEmpty()) {
                    var pos = outlets.peek();
                    if (outletRead.port(mc, portOwner(pos), pos, run.outstandingAt(pos))) return Status.RUNNING;
                    var stock = outletRead.stock();
                    outletRead.reset();
                    outlets.remove();
                    boolean skip = run.skipEmptyOutlet(pos, stock);
                    com.gtnhrts.FailureLog.event("收货前遥测 @" + pos + " " + (stock == null ? "未返回库存"
                            : stock.source() + (skip ? " 确认空，跳过" : stock.entries().isEmpty()
                            ? " 未能确认空，核对实物" : " 发现存货")));
                    if (skip) {
                        activeOutputBuses = activeOutputBuses.stream().filter(p -> !p.equals(pos)).toList();
                        activeOutputHatches = activeOutputHatches.stream().filter(p -> !p.equals(pos)).toList();
                    }
                    if (!outlets.isEmpty()) return Status.RUNNING;
                }
                collectFromOutlets();
                return Status.RUNNING;
            }

            case WAIT_PROCESSING: {
                if (run.isComplete()) {
                    if (run.outputBlockedByInventory) return Status.DONE;
                    if (!finalByproductCheck && !outputBuses().isEmpty()
                            && run.expectedSolidByproducts().entrySet().stream().anyMatch(
                            e -> run.receivedByproducts.getOrDefault(e.getKey(), 0) < e.getValue())) {
                        finalByproductCheck = true;
                        beginOutputCollection(mc);
                        return Status.RUNNING;
                    }
                    if (!run.pendingOutputBuses().isEmpty()) {
                        Status result = adjacentOutput.finishBuses(mc, run);
                        if (result == Status.FAILED) failureReason = adjacentOutput.failure;
                        if (result != Status.DONE || run.outputBlockedByInventory) return result;
                    }
                    GtnhRtsMod.LOG.info("[Multiblock] Completed {} ({}/{} {})",
                            station.displayName, run.collectedOutput, stage.expectedOutputCount,
                            stage.recipe.primaryOutput.displayName);
                    if (!run.catalystsLoaded.isEmpty()) {
                        ItemKey cat = run.catalystsLoaded.get(0);
                        BlockPos3 catBus = run.catalystBuses.get(cat);
                        if (catBus == null || !inputBuses().contains(catBus)) return catalystFailure(cat);
                        BlockPos3 reclaimHint = populateReclaimHatchQueue(mc) ? reclaimHatchQueue.get(0) : null;
                        startWalkTo(catBus, station.displayName + " Input Bus", Phase.IN_RETRIEVE_CATALYSTS, reclaimHint);
                        return Status.RUNNING;
                    }
                    if (beginResidualInputHatchReclaim(mc)) {
                        return Status.RUNNING;
                    }
                    return Status.DONE;
                }

                boolean active = run.isWorkingInWorld(mc) || run.progressing();
                if (active) {
                    run.sawActive = true;
                    run.everSawActivity = true;
                    run.emptyCollectVisits = 0;
                    ticksSinceProgress = 0;
                } else {
                    ticksSinceProgress++;
                }

                // 在 COLLECT_OR_TOPUP 模式下，刚扫完输出（或补完输入）-> 立即返回，让玩家继续并行跑其他机器！
                if (mode == Mode.COLLECT_OR_TOPUP) {
                    if (run.outputBlockedByInventory) return Status.DONE;
                    if (run.requestNextTreeCycle()) return Status.DONE;
                    // 没有新氧可取时，先将已耗至余量的那一口抽回，下一趟仍按另一口的原配额投。
                    if (!loadedAnythingThisVisit && run.canTopUpSplitOxygen("oxygen") && run.hasRemainingInputsToLoad()
                            && run.hatchReturns.pending() && !hasCarriedRemainingFluidsInPlayerInv(mc)
                            && beginResidualInputHatchReclaim(mc)) return Status.RUNNING;
                    if (!loadedAnythingThisVisit
                            && run.requestBusSupply(active, hasCarriedRemainingItemsInPlayerInv(mc))) {
                        com.gtnhrts.FailureLog.event("输出已核对，返回补取总线原料 " + run.busDiagnostic());
                        return Status.DONE;
                    }
                    if (visitCollected > 0 || loadedAnythingThisVisit || drainedAnyFluidThisVisit || collectedSolidByproduct) {
                        if (!run.isComplete()
                                && ActiveMachineRun.ChancedRunPolicy.shouldResetPollSawActive(
                                        run.hasRemainingInputsToLoad(), false, active)) {
                            run.sawActive = false;
                        }
                        run.emptyCollectVisits = 0;
                        return Status.DONE;
                    }
                    if (active && run.needsBlastCheck()) return diagnose(mc);
                    if (active) {
                        run.emptyCollectVisits = 0;
                        return Status.DONE;
                    }
                    if (run.awaitingDelivery() || !run.countEmptyMultiblockVisit()) return Status.DONE;
                    if (run.inaccessibleOutputBox != null && run.emptyCollectVisits >= 2) {
                        failureReason = AdjacentOutput.denied(run.inaccessibleOutputBox);
                        return Status.FAILED;
                    }
                    // Bug #107 + [FIX-065]：概率产出的多方块工序跑完全部已装填批次仍未达标 -> 触发干净的本地补料或差额重规划
                    if (ActiveMachineRun.ChancedRunPolicy.isChancedBatchWaveExhausted(
                            stage.recipe.outputChance,
                            run.loadedOnce,
                            run.sawActive || run.everSawActivity || run.collectedOutput > 0,
                            run.hasRemainingInputsToLoad(),
                            false,
                            active)
                            && run.emptyCollectVisits >= 2) {
                        run.chancedShortfall = true;
                        GtnhRtsMod.LOG.info("[Multiblock] Chanced stage {} finished batches with {}/{} ({}%) -> requesting auto-retry/replan",
                                station.displayName, run.collectedOutput, stage.expectedOutputCount, stage.recipe.outputChance / 100.0);
                        return Status.DONE;
                    }
                    if (run.emptyCollectVisits >= 3) {
                        if (run.hasRemainingInputsToLoad() && !run.fedOutputStillDue()) {
                            // Let the scheduler fetch the next wave. Do not label a starved machine as stalled.
                            run.emptyCollectVisits = 0;
                            return Status.DONE;
                        }
                        if (stage.recipe.hasChancedInputs()) {
                            failureReason = station.displayName + " 未收齐产物，请核对概率消耗的原料 " + stage.recipe.inputs
                                    + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
                            return Status.FAILED;
                        }
                        return diagnose(mc);
                    }
                    return Status.DONE;
                }

                // 传统 Mode.FULL 原地等待循环
                totalWaitTicks++;
                if (pollCooldown > 0) {
                    pollCooldown--;
                    if (run.sawActive && !active) {
                        pollCooldown = 0;
                    }
                }
                if (pollCooldown <= 0) {
                    for (int i = 0; i < fluidLoadQueue.size(); i++) {
                        if (fluidLoadQueue.get(i).getValue() > 0) {
                            fluidLoadIdx = i;
                            fluidHatchOverflowOffset = 0;
                            hatchFullThisPass = false;
                            startNextFluidHatchLoad(mc);
                            return Status.RUNNING;
                        }
                    }
                    beginOutputCollection(mc);
                    return Status.RUNNING;
                }

                int dynamicWaitLimit = run.waitLimit(false);
                if (totalWaitTicks > dynamicWaitLimit && !run.progressing()) {
                    return diagnose(mc);
                }
                if (ticksSinceProgress > run.waitLimit(true)) {
                    if (run.inaccessibleOutputBox == null) return diagnose(mc);
                    failureReason = AdjacentOutput.denied(run.inaccessibleOutputBox);
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case IN_OUTPUT_BUS: {
                if (!HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (outputBusIdx < activeOutputBuses.size()) {
                        BlockPos3 hint = HatchOrderPolicy.resolveNextHint(
                                activeOutputBuses, outputBusIdx,
                                stage.recipe.producesFluid() ? activeOutputHatches : java.util.Collections.emptyList());
                        startWalkTo(activeOutputBuses.get(outputBusIdx),
                                station.displayName + " Output Bus #" + (outputBusIdx + 1), Phase.IN_OUTPUT_BUS, hint);
                        return Status.RUNNING;
                    }
                    phase = Phase.WAIT_PROCESSING;
                    pollCooldown = 40;
                    return Status.RUNNING;
                }
                Container open = window.container();
                if (pendingBus != null) {
                    verifyDestination();
                    ownerWasActive |= window.ownerActive(mc);
                }
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, portOwner(activeHatchPos), window.tile());
                if (advanceBusClicks(mc, open, slots)) return Status.RUNNING;
                if (!loggedOutputBus) {
                    // 第一帧可能还是上次打开时的输出。等首个整窗同步，未发送整窗的机器仍走短等待。
                    if (++busSyncWait < 8 && !com.gtnhrts.interaction.window.ChestWindowSync.received(open))
                        return Status.RUNNING;
                    if (busSyncWait < 12 && slots.machineOutputSlots.stream().noneMatch(Slot::getHasStack))
                        return Status.RUNNING;
                    if (slots.machineOutputSlots.isEmpty()) return missingPortSlots(mc, "输出总线槽位已变化");
                    loggedOutputBus = true;
                    int nonEmptyOut = 0;
                    for (Slot os : slots.machineOutputSlots) if (os.getHasStack()) nonEmptyOut++;
                    GtnhRtsMod.LOG.info("[Multiblock] Opened Output Bus@{} outputs={} (nonEmpty={}) playerSlots={}",
                            activeHatchPos, slots.machineOutputSlots.size(), nonEmptyOut, slots.playerSlots.size());
                }
                if (pendingBus != null) return confirmBusTransfer(mc, slots);
                com.gtnhrts.world.WorkshopObservations.get().window(activeHatchPos, open, slots.machineOutputSlots);
                // 先腾出被无关物品占住的真实输出槽，不能把它们记成目标或副产物。
                if (run.boundLine == null && !run.sharedFurnaceBuses.containsKey(activeHatchPos)) {
                    var cleanup = adjacentOutput.oldOutputs;
                    var clean = cleanup.tick(mc, open, slots, clicker, activeHatchPos, run, true);
                    if (clean == Status.FAILED && cleanup.needsSpace) {
                        run.outputBlockedByInventory = true;
                        closeAndThen(Phase.DONE_OR_FAIL);
                        return Status.RUNNING;
                    }
                    if (clean == Status.FAILED) failureReason = cleanup.failure;
                    if (clean != Status.DONE) return clean;
                }
                run.lastOutputBusContents.put(activeHatchPos, busSummary(slots.machineOutputSlots));
                if (!stage.recipe.primaryOutput.isFluid()) {
                    long count = 0;
                    for (Slot slot : slots.machineOutputSlots)
                        if (slot.getHasStack() && ItemKeyAdapter.stackMatches(slot.getStack(), stage.recipe.primaryOutput))
                            count += slot.getStack().stackSize;
                    run.observePrimary(activeHatchPos, (int) Math.min(Integer.MAX_VALUE, count));
                }
                // 主产物先交下游。若副产物刚点击过，仍须先结掉这一笔才能发下一次点击。
                if (!adjacentOutput.confirmingExtra() && !stage.recipe.primaryOutput.isFluid()) for (Slot outSlot : slots.machineOutputSlots) {
                    if (run.isComplete()) break;
                    if (outSlot.getHasStack()) {
                        ItemStack outSt = outSlot.getStack();
                        if (!ItemKeyAdapter.stackMatches(outSt, stage.recipe.primaryOutput)) continue;
                        if (!outSlot.canTakeStack(mc.thePlayer)) continue;
                        if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, outSt)) {
                            failureReason = (HotItemSafetyHelper.isCryogenicStack(outSt) ? "缺少防寒装备 " : "缺少隔热防护 ")
                                    + outSt.getDisplayName() + " @" + activeHatchPos;
                            return Status.FAILED;
                        }
                        Slot dst = findFreeSlotForStack(slots.playerSlots, outSt);
                        if (dst == null) {
                            run.outputBlockedByInventory = true;
                            GtnhRtsMod.LOG.info("[Multiblock] Player inventory full while collecting {}x {} from Output Bus@{} -> closing to offload",
                                     outSt.stackSize, outSt.getDisplayName(), activeHatchPos);
                            closeAndThen(Phase.WAIT_PROCESSING);
                            return Status.RUNNING;
                        }
                        int limit = run.remainingBusOutput(activeHatchPos);
                        int take = OutputPickup.amount(outSlot, dst, limit);
                        if (take == 0) continue; // Try another slot or bus before waiting for this pile to change.
                        beginBusPickup(mc, slots, outSlot, dst, take);
                        return Status.RUNNING;
                    }
                }
                if (!run.expectedSolidByproducts().isEmpty()) {
                    long beforeExtra = run.receivedByproducts.values().stream().mapToLong(Integer::longValue).sum();
                    Status extra = adjacentOutput.handleByproducts(mc, run, activeHatchPos, open, slots,
                            slots.machineOutputSlots, clicker, false, true, !sharedPort(Port.OUTPUT_BUS));
                    if (run.receivedByproducts.values().stream().mapToLong(Integer::longValue).sum() > beforeExtra) {
                        collectedSolidByproduct = true;
                        run.emptyCollectVisits = ticksSinceProgress = 0;
                    }
                    if (extra == Status.FAILED) failureReason = adjacentOutput.failure;
                    if (extra != Status.DONE) return extra;
                    if (run.outputBlockedByInventory) {
                        closeAndThen(Phase.WAIT_PROCESSING);
                        return Status.RUNNING;
                    }
                }
                if (slots.machineOutputSlots.stream().noneMatch(Slot::getHasStack)) {
                    emptyThisCollection.add(activeHatchPos);
                    run.confirmCollectedBuses(emptyThisCollection);
                }
                if ((!run.isComplete() || finalByproductCheck) && outputBusIdx + 1 < activeOutputBuses.size()) {
                    outputBusIdx++;
                    closeAndThen(Phase.IN_OUTPUT_BUS);
                    return Status.RUNNING;
                }
                if ((!run.isComplete() || finalByproductCheck) && !run.outputBoxes.isEmpty() && run.loadedOnce && !byproductUnblockPass) {
                    adjacentOutput.collect(run);
                    closeAndThen(Phase.IN_OUTPUT_CHEST);
                } else {
                    closeAndThen(afterOutputBuses(mc));
                }
                return Status.RUNNING;
            }

            case IN_OUTPUT_CHEST: {
                Status status = adjacentOutput.visit(mc, run, this::recordOutput);
                if (status == Status.FAILED) failureReason = adjacentOutput.failure;
                if (status != Status.DONE) return status;
                if (run.outputBlockedByInventory) return Status.DONE;
                phase = afterOutputBuses(mc);
                return Status.RUNNING;
            }

            case IN_OUTPUT_HATCH: {
                if (!HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    if (outputHatchIdx < activeOutputHatches.size()) {
                        BlockPos3 hint = byproductUnblockPass ? null
                                : HatchOrderPolicy.resolveNextHint(
                                        activeOutputHatches, outputHatchIdx, java.util.Collections.emptyList());
                        startWalkTo(activeOutputHatches.get(outputHatchIdx),
                                station.displayName + " Output Hatch #" + (outputHatchIdx + 1), Phase.IN_OUTPUT_HATCH, hint);
                    } else {
                        pollCooldown = 50;
                        phase = Phase.WAIT_PROCESSING;
                    }
                    return Status.RUNNING;
                }
                if (++busSyncWait < 6) return Status.RUNNING;
                Container open = window.container();
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, portOwner(activeHatchPos), window.tile());
                com.gtnhrts.world.WorkshopObservations.get().window(activeHatchPos, open, List.of());
                String targetFluidName = stage.recipe.primaryOutput.isFluid() ? stage.recipe.primaryOutput.getFluidName() : null;
                FluidSlotSyncHandler tank = FluidGuiHelper.findOutputTankWith(open, targetFluidName);
                if (tank == null) tank = FluidGuiHelper.findOutputTankWith(open, null);
                if (tank == null && FluidGuiHelper.findFluidHandlers(open).stream().noneMatch(FluidSlotSyncHandler::canDrainSlot)
                        && reopenPort(mc)) return Status.RUNNING;
                int curTankMb = (tank != null && tank.getValue() != null) ? tank.getValue().amount : 0;
                if (targetFluidName != null) run.observePrimary(activeHatchPos,
                        curTankMb > 0 && targetFluidName.equalsIgnoreCase(tank.getValue().getFluid().getName()) ? curTankMb : 0);
                if (MultiblockTopUpCollectPolicy.shouldDrainOutputHatchTank(
                        stage.recipe.primaryOutput.isFluid(), run.isComplete(), byproductUnblockPass, drainZeroAttempts, curTankMb)) {
                    FluidStack curOut = tank.getValue();
                    String actual = curOut.getFluid().getName();
                    boolean isTargetFluid = targetFluidName == null || actual.equalsIgnoreCase(targetFluidName);
                    boolean shared = sharedPort(Port.OUTPUT_HATCH);
                    int quota = shared ? outputFluidLimit(actual) : Integer.MAX_VALUE;
                    boolean primary = isTargetFluid && targetFluidName != null;
                    if (primary && stage.recipe.primaryOutput.isFluid())
                        quota = Math.min(quota, Math.max(0, stage.expectedOutputCount - run.collectedOutput));
                    if (primary && MachineProcessAction.postponeDrain(curTankMb,
                            tank.getFluidTank() == null ? 0 : tank.getFluidTank().getCapacity(),
                            run.primaryPerBatch(), stage.expectedOutputCount - run.collectedOutput, run.isWorkingInWorld(mc))) {
                        // Let the next batch finish. This visit can continue to other hatches.
                    } else if (quota == 0 || primary && run.isComplete()) {
                        // Leave surplus in the hatch. Other hatches may still hold this run's output.
                    } else if (!isTargetFluid && !byproductUnblockPass) {
                        // 在尚未检查完所有输出仓是否存有 targetFluid 之前，绝不浪费空流体单元去抽非目标副产物流体！
                        // [FIX-038 / BUG-038]：记录任何含有 >0L 异种流体的输出仓（包括 <8000L 的残余 CO2/副产物），以便控制器因异种流体占仓停机时彻底排空解锁！
                        if (OutputHatchUnblockPolicy.shouldRecordCandidateBlockingHatch(
                                isTargetFluid, curOut.amount, fullByproductHatchMb)) {
                            fullByproductHatchIdx = outputHatchIdx;
                            fullByproductHatchMb = curOut.amount;
                        }
                        GtnhRtsMod.LOG.info("[Multiblock] Output Hatch@{} holds byproduct {}L {} (skipping on target-fluid pass for {})",
                                activeHatchPos, curOut.amount, curOut.getFluid().getName(), targetFluidName);
                    } else {
                        FluidGuiHelper.DrainFit emptyCell = run.drainSupply.usable(mc, FluidGuiHelper.preferSafeContainer(mc,
                                slots, curOut, buildLiveReservedSolidItems(), tank, false, quota, true));
                        if (emptyCell != null) {
                            int remNeedMb;
                            if (byproductUnblockPass && !isTargetFluid) {
                                // [FIX-038 / BUG-038]：将占仓异种流体/满仓副产物完整排空至 0L，彻底解除单流体输出仓的异种流体死锁！
                                remNeedMb = OutputHatchUnblockPolicy.computeUnblockDrainTargetMb(curOut.amount);
                            } else {
                                remNeedMb = stage.recipe.primaryOutput.isFluid()
                                        ? Math.max(0, stage.expectedOutputCount - run.collectedOutput)
                                        : curOut.amount;
                            }
                            beginFluidDrainClick(mc, open, emptyCell, tank, curOut, Math.min(quota, remNeedMb));
                            collectSettleTicks = 2;
                            ticksSinceProgress = 0;
                            return Status.RUNNING;
                        } else if (MultiblockTopUpCollectPolicy.shouldFlagWaitingForEmptyCellsOnOutputHatch(
                                run.isComplete(), isTargetFluid, byproductUnblockPass)) {
                            int expected = targetFluidName != null && isTargetFluid
                                    ? Math.max(0, stage.expectedOutputCount - run.collectedOutput) : 0;
                            if (!DrainResupply.waitForFullCell(curTankMb, expected, run.isWorkingInWorld(mc),
                                    tank.getFluidTank() == null ? 0 : tank.getFluidTank().getCapacity()))
                                return requestDrainSupplies(curOut, false, expected, quota);
                        }
                    }
                }
                if (collectSettleTicks > 0) {
                    collectSettleTicks--;
                    return Status.RUNNING;
                }
                if (byproductUnblockPass) {
                    // 排堵流程将该背压/异种流体输出仓彻底排空（或手头空单元用尽）后返回 WAIT_PROCESSING 继续监控
                    pollCooldown = 50;
                    closeAndThen(Phase.WAIT_PROCESSING);
                    return Status.RUNNING;
                }
                outputHatchIdx++;
                if (outputHatchIdx >= activeOutputHatches.size()) {
                    boolean ctrlActive = run.isWorkingInWorld(mc);
                    if (OutputHatchUnblockPolicy.shouldStartByproductUnblockPass(
                            outputHatchIdx, activeOutputHatches.size(), visitCollected,
                            run.isComplete(), fullByproductHatchIdx, ctrlActive)) {
                        GtnhRtsMod.LOG.info("[Multiblock] {} idle with blocking non-target Output Hatch #{} ({}L) -> unblocking to 0L!",
                                station.displayName, fullByproductHatchIdx + 1, fullByproductHatchMb);
                        byproductUnblockPass = true;
                        outputHatchIdx = fullByproductHatchIdx;
                        drainZeroAttempts = 0;
                        closeAndThen(Phase.IN_OUTPUT_HATCH);
                        return Status.RUNNING;
                    }
                }
                pollCooldown = 50;
                closeAndThen(outputHatchIdx < activeOutputHatches.size() ? Phase.IN_OUTPUT_HATCH : Phase.WAIT_PROCESSING);
                return Status.RUNNING;
            }

            case IN_RETRIEVE_CATALYSTS: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (run.catalystsLoaded.isEmpty()
                        || !activeHatchPos.equals(run.catalystBuses.get(run.catalystsLoaded.get(0)))) {
                    closeAndThen(stage.recipe.isTreeFarm() ? Phase.DONE_OR_FAIL : Phase.WAIT_PROCESSING);
                    return Status.RUNNING;
                }
                ItemKey cat = run.catalystsLoaded.get(0);
                if (open == null) return catalystFailure(cat);
                if (catalystMove != null) verifyDestination();
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, portOwner(activeHatchPos), window.tile());
                if (catalystMove != null) return confirmCatalyst(mc, slots);
                for (Slot inSlot : slots.machineInputSlots) {
                    if (inSlot.getHasStack() && ItemKeyAdapter.stackMatches(inSlot.getStack(), cat)) {
                        Slot dest = findFreeSlotForStack(slots.playerSlots, inSlot.getStack());
                        if (dest == null) {
                            run.outputBlockedByInventory = true;
                            closeAndThen(Phase.DONE_OR_FAIL);
                            return Status.RUNNING;
                        }
                        if (!inSlot.canTakeStack(mc.thePlayer) || !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, inSlot.getStack()))
                            throw hold("无法安全收回催化剂 " + cat.displayName);
                        beginCatalystMove(mc, slots, cat, false, inSlot, dest);
                        clicker.enqueueMoveExact(open, inSlot, dest, 1);
                        return Status.RUNNING;
                    }
                }
                return ++busSyncWait < 12 ? Status.RUNNING : catalystFailure(cat);
            }

            case IN_RECLAIM_INPUT_HATCHES: {
                if (reclaimHatchIdx >= reclaimHatchQueue.size()) {
                    phase = Phase.DONE_OR_FAIL;
                    return Status.RUNNING;
                }
                if (!HeadlessContainerHelper.isServerContainerOpen(mc)) {
                    BlockPos3 hint = HatchOrderPolicy.resolveNextHint(
                            reclaimHatchQueue, reclaimHatchIdx, java.util.Collections.emptyList());
                    startWalkTo(reclaimHatchQueue.get(reclaimHatchIdx),
                            station.displayName + " Input Hatch (reclaim)", Phase.IN_RECLAIM_INPUT_HATCHES, hint);
                    return Status.RUNNING;
                }
                if (++busSyncWait < 6) return Status.RUNNING;
                Container open = window.container();
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, portOwner(activeHatchPos), window.tile());
                var refunds = run.hatchReturns.at(activeHatchPos);
                if (!refunds.isEmpty()) {
                    var due = refunds.entrySet().iterator().next();
                    var tank = FluidGuiHelper.findInputTankFor(open, due.getKey());
                    int live = tank == null ? 0 : FluidGuiHelper.getFluidAmountInTank(tank, due.getKey());
                    boolean split = run.splitOxygenReturn(activeHatchPos, due.getKey());
                    // 本单从空仓投氧、已收齐成品，原仓也已稳定排空。只冲销余量，不虚增实收。
                    if (live == 0 && busSyncWait >= 20 && run.isComplete() && run.boundLine == null
                            && "oxygen".equals(due.getKey()) && station.isBlastFurnace()
                            && run.initialHatchFluids.getOrDefault(activeHatchPos, Map.of()).getOrDefault("oxygen", -1) == 0
                            && run.pouredHatchFluids.getOrDefault(activeHatchPos, Map.of()).getOrDefault("oxygen", 0) >= due.getValue()
                            && tank != null && !tank.isPhantom() && MachineProcessAction.emptyMoldTank(open)) {
                        run.hatchReturns.settle(activeHatchPos, due.getKey(), 0, due.getValue());
                        run.partialHatchCarriers.remove(activeHatchPos);
                        com.gtnhrts.FailureLog.event("完工氧气仓已空 @" + activeHatchPos + " 核销余量=" + due.getValue() + "L 实收=0");
                        return Status.RUNNING;
                    }
                    // 尚有配方用氧时留在原仓，不能用整罐把正在烧的粉断供。
                    if (!run.isComplete() && (!split || live > due.getValue())) {
                        closeAndThen(Phase.DONE_OR_FAIL);
                        return Status.RUNNING;
                    }
                    boolean ownRemainder = split || run.isComplete() && run.canCycleHatch(due.getKey())
                            && run.initialHatchFluids.getOrDefault(activeHatchPos, Map.of()).getOrDefault(due.getKey(), -1) == 0
                            && window.ownedInput();
                    boolean matches = ownRemainder ? window.ownedInput() && tank != null && !tank.isPhantom()
                            && tank.getFluidTank() != null && tank.getFluidTank().getFluidAmount() == live
                            && FluidDelivery.forInput(stage, due.getKey()).extraBatches(due.getValue(), live) >= 0
                            : !window.ownerActive(mc) && live == due.getValue();
                    if (tank == null || !tank.canDrainSlot() || !matches) {
                        if (busSyncWait < 80) return Status.RUNNING;
                        throw hold("无法核对输入仓余液 " + due.getKey() + "，应回收 " + due.getValue() + " L，当前 " + live + " L");
                    }
                    if (live < due.getValue()) {
                        // 刚开窗时客户端可能还只看见默认空槽。
                        if (live == 0 && busSyncWait < 20) return Status.RUNNING;
                        run.hatchReturns.settle(activeHatchPos, due.getKey(), 0, due.getValue() - live);
                        if (live == 0) {
                            run.partialHatchCarriers.remove(activeHatchPos);
                            return Status.RUNNING;
                        }
                    }
                    if (drainZeroAttempts >= 3) throw hold("无法确认输入仓退液 @" + activeHatchPos);
                    var reserved = buildLiveReservedSolidItems();
                    var fit = returnFit(mc, slots, tank, reserved);
                    fit = run.drainSupply.usable(mc, fit);
                    if (fit == null) return requestDrainSupplies(tank.getValue(), false, 0);
                    beginFluidDrainClick(mc, open, fit, tank, tank.getValue(), live);
                    busSyncWait = 0;
                    return Status.RUNNING;
                }
                if (run.parallel != null && run.parallel.sharedReturnMb() > 0) {
                    var batch = run.parallel;
                    String name = batch.sharedFluid().toLowerCase(java.util.Locale.ROOT);
                    int poured = run.pouredHatchFluids.getOrDefault(activeHatchPos, java.util.Map.of()).getOrDefault(name, 0);
                    int initial = run.initialHatchFluids.getOrDefault(activeHatchPos, java.util.Map.of()).getOrDefault(name, 0);
                    var tank = FluidGuiHelper.findInputTankFor(open, name);
                    int live = tank == null ? 0 : FluidGuiHelper.getFluidAmountInTank(tank, name);
                    // 共用总线允许跨仓代做整批，不能假定每台恰好消耗当初为它分配的量。
                    if (window.ownerActive(mc) && !(run.isComplete() && run.canCycleHatch(name) && window.ownedInput())) {
                        closeAndThen(Phase.DONE_OR_FAIL);
                        return Status.RUNNING;
                    }
                    if (initial != 0 || !batch.canReturn(activeHatchPos, poured, live)
                            || live > 0 && !tank.canDrainSlot()) {
                        if (busSyncWait < 80) return Status.RUNNING;
                        throw hold("共用输入仓余液与实际投料不符 @" + activeHatchPos + " · " + name + " " + live + " L");
                    }
                    if (live > 0) {
                        if (drainZeroAttempts >= 3) throw hold("无法确认共用输入仓退液 @" + activeHatchPos);
                        var fit = run.drainSupply.usable(mc, returnFit(mc, slots, tank, buildLiveReservedSolidItems()));
                        if (fit == null) return requestDrainSupplies(tank.getValue(), false, 0);
                        beginFluidDrainClick(mc, open, fit, tank, tank.getValue(), live);
                        busSyncWait = 0;
                        return Status.RUNNING;
                    }
                    if (reclaimHatchIdx + 1 == reclaimHatchQueue.size()) {
                        if (busSyncWait < 80) return Status.RUNNING;
                        throw hold("共用输入仓仍有 " + batch.sharedReturnMb() + " L " + name + " 余液未核实");
                    }
                }
                reclaimHatchIdx++;
                closeAndThen(reclaimHatchIdx < reclaimHatchQueue.size() ? Phase.IN_RECLAIM_INPUT_HATCHES : Phase.DONE_OR_FAIL);
                return Status.RUNNING;
            }

            case CLOSE_SUB: {
                Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (open != null) {
                    if (advancePendingFluidClick(mc, open)) {
                        return Status.RUNNING;
                    }
                    if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                        clicker.tick(mc);
                        return Status.RUNNING;
                    }
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                }
                window = null;
                phase = afterClosePhase;
                return Status.RUNNING;
            }

            case DONE_OR_FAIL:
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
        }
        return Status.RUNNING;
    }

    private Status requestDrainSupplies(FluidStack fluid, boolean previous, int plannedMb) {
        return requestDrainSupplies(fluid, previous, plannedMb, Integer.MAX_VALUE);
    }

    private Status requestDrainSupplies(FluidStack fluid, boolean previous, int plannedMb, int quota) {
        if (hasPendingTransfer() || !clicker.isIdle()) throw hold("正在核对排液，暂不能离开输出仓");
        if (phase == Phase.IN_RECLAIM_INPUT_HATCHES) run.drainSupply.requestReturn(activeHatchPos, fluid);
        else run.drainSupply.request(activeHatchPos, fluid, previous, plannedMb, quota);
        closeAndThen(Phase.DONE_OR_FAIL);
        return Status.RUNNING;
    }

    private Status deferCleanup() {
        occupiedBeforeLoad = true;
        failureReason = "机器仍在加工，暂缓清理原有产物 @" + station.pos;
        return Status.FAILED;
    }

    private boolean mustDrainPrevious(com.gtnhrts.world.MachineReading.Content fluid) {
        if (fluid.amount() <= 0 || !fluid.key().isFluid()) return false;
        if (stage.recipe.primaryOutput.matches(fluid.key())) return true;
        long extra = 0;
        for (var product : stage.recipe.extraOutputs)
            if (product.item.matches(fluid.key())) extra += (long) product.count * stage.batches;
        return extra == 0 || fluid.capacity() == null || extra + fluid.amount() > fluid.capacity();
    }

    private Status checkPreviousFluid(Minecraft mc) {
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        var owner = portOwner(activeHatchPos);
        if (!GtMachineInspector.liveFluidHatch(mc.theWorld, owner, activeHatchPos, false)
                || !IdleOutputCleanup.matchesWindow(mc, open, activeHatchPos)
                || (previousFluidWindow != null && previousFluidWindow != open)) {
            return invalidPort("输出仓或窗口已变化");
        }
        previousFluidWindow = open;
        busyDuringCleanup |= run.isWorkingInWorld(mc);
        if (advancePendingFluidClick(mc, open)) return Status.RUNNING;
        if (busyDuringCleanup) return deferCleanup();
        if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
            clicker.tick(mc);
            return Status.RUNNING;
        }
        if (++previousFluidWait < 6) return Status.RUNNING;
        if (drainZeroAttempts >= 3) {
            failureReason = "未确认已收取原有产液 @" + activeHatchPos;
            return Status.FAILED;
        }
        // 点击后满容器可能还在鼠标上，等归入物品栏再记恢复基线。
        run.confirmPreviousOutput(mc);
        var handlers = FluidGuiHelper.findFluidHandlers(open);
        if (handlers.stream().noneMatch(FluidSlotSyncHandler::canDrainSlot)) {
            return missingPortSlots(mc, "未能核对输出仓的流体槽");
        }
        for (var tank : handlers) {
            var fluid = tank.getValue();
            if (!tank.canDrainSlot() || fluid == null || fluid.amount <= 0 || fluid.getFluid() == null) continue;
            String name = fluid.getFluid().getName();
            boolean target = stage.recipe.primaryOutput.isFluid()
                    && name.equalsIgnoreCase(stage.recipe.primaryOutput.getFluidName());
            long extraMb = 0;
            for (var extra : stage.recipe.extraOutputs) {
                if (extra.item.isFluid() && name.equalsIgnoreCase(extra.item.getFluidName())) {
                    extraMb += (long) extra.count * stage.batches;
                }
            }
            // 只保留能容下本批的同种副产液。其它旧液先装入兼容容器，投料后从零开始计产。
            if (!target && extraMb > 0 && tank.getFluidTank() != null
                    && fluid.amount + extraMb <= tank.getFluidTank().getCapacity()) continue;
            TileEntity tile = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
            var slots = ContainerSlotAdapter.inspect(open, owner, tile);
            var fit = run.drainSupply.usable(mc, FluidGuiHelper.preferSafeContainer(mc, slots, fluid, buildLiveReservedSolidItems(), tank, true, Integer.MAX_VALUE, true));
            if (fit == null) {
                return requestDrainSupplies(fluid, true, target ? stage.expectedOutputCount
                        : (int) Math.min(Integer.MAX_VALUE, extraMb));
            }
            run.beforePreviousOutput(mc);
            beginFluidDrainClick(mc, open, fit, tank, fluid, fluid.amount);
            return Status.RUNNING;
        }
        previousFluidHatch++;
        previousFluidWindow = null;
        closeAndThen(Phase.INIT);
        return Status.RUNNING;
    }

    private static BlockPos3 playerFeet(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return null;
        return InputOverrideHandler.getPlayerFeet(mc.thePlayer);
    }

    private void refreshOrderedInputPaths(Minecraft mc) {
        BlockPos3 feet = playerFeet(mc);
        activeInputBuses = HatchOrderPolicy.orderNearestNeighbor(inputBuses(), feet);
        BlockPos3 hatchOrigin = !activeInputBuses.isEmpty() ? activeInputBuses.get(0) : feet;
        activeInputHatches = HatchOrderPolicy.orderNearestNeighbor(inputHatches(), hatchOrigin);
    }

    private BlockPos3 nextInputBusHint(int currentIdx) {
        if (currentIdx + 1 < activeInputBuses.size()
                && (countPositive(run.remainingItemsToLoad) > 1 || !run.catalystsToLoad.isEmpty())) {
            return activeInputBuses.get(currentIdx + 1);
        }
        if (fluidLoadIdx < fluidLoadQueue.size() && !activeInputHatches.isEmpty()) {
            BlockPos3 cur = (currentIdx >= 0 && currentIdx < activeInputBuses.size()) ? activeInputBuses.get(currentIdx) : null;
            BlockPos3 nh = activeInputHatches.get(0);
            if (!nh.equals(cur)) return nh;
        }
        if (mode == Mode.COLLECT_OR_TOPUP) {
            BlockPos3 cur = (currentIdx >= 0 && currentIdx < activeInputBuses.size()) ? activeInputBuses.get(currentIdx) : null;
            if (hasItemOutputs() && !outputBuses().isEmpty()) {
                BlockPos3 ob = outputBuses().get(0);
                if (!ob.equals(cur)) return ob;
            } else if (!outputHatches().isEmpty()) {
                BlockPos3 oh = outputHatches().get(0);
                if (!oh.equals(cur)) return oh;
            }
        }
        return null;
    }

    private boolean hasItemOutputs() {
        return !stage.recipe.primaryOutput.isFluid() || stage.recipe.extraOutputs.stream()
                .anyMatch(extra -> extra.count > 0 && !extra.item.isFluid());
    }

    private void beginOutputCollection(Minecraft mc) {
        // A manual first wave can skip LOAD_ONLY. This visit may have supplied the last input.
        if (mode == Mode.COLLECT_OR_TOPUP && run.creditedInputs && !run.hasRemainingInputsToLoad())
            run.loadedOnce = true;
        emptyThisCollection.clear();
        outputCollectionStartedThisVisit = true;
        outputBusIdx = 0;
        outputHatchIdx = 0;
        byproductUnblockPass = false;
        fullByproductHatchIdx = -1;
        fullByproductHatchMb = 0;
        BlockPos3 feet = playerFeet(mc);
        activeOutputBuses = HatchOrderPolicy.orderNearestNeighbor(outputBuses(), feet);
        BlockPos3 hatchOrigin = (hasItemOutputs() && !activeOutputBuses.isEmpty())
                ? activeOutputBuses.get(activeOutputBuses.size() - 1) : feet;
        // A silent solid-output bus does not implicate every fluid port. Inspect only observed blockage
        // candidates unless this recipe actually has fluid products.
        var candidates = outputHatches();
        if (!stage.recipe.producesFluid()) {
            candidates = candidates.stream().filter(pos -> {
                var seen = com.gtnhrts.world.WorkshopObservations.get().contents(pos);
                return seen != null && seen.entries().stream().anyMatch(row -> row.key().isFluid());
            }).toList();
        }
        activeOutputHatches = HatchOrderPolicy.orderNearestNeighbor(candidates, hatchOrigin);
        // A scheduled collection is an opportunity to read, not a reason to tour every outlet.
        outlets.clear();
        if (hasItemOutputs() && (run.parallel != null || run.sharedFurnaceBuses.isEmpty()))
            outlets.addAll(activeOutputBuses);
        else activeOutputBuses = List.of();
        outlets.addAll(activeOutputHatches);
        if (outlets.isEmpty()) collectFromOutlets();
        else phase = Phase.READ_OUTPUTS;
    }

    private void collectFromOutlets() {
        if (run.parallel == null && !run.sharedFurnaceBuses.isEmpty()
                || hasItemOutputs() && activeOutputBuses.isEmpty() && !run.outputBoxes.isEmpty()) {
            // 任何一台共用输入的炉子都可能先吃料。所有相关总线都按投料前的基线收取，不能直接整格搬走。
            adjacentOutput.collect(run);
            phase = Phase.IN_OUTPUT_CHEST;
        } else if (hasItemOutputs() && !activeOutputBuses.isEmpty()) {
            BlockPos3 hint = HatchOrderPolicy.resolveNextHint(
                    activeOutputBuses, 0,
                    stage.recipe.producesFluid() ? activeOutputHatches : java.util.Collections.emptyList());
            startWalkTo(activeOutputBuses.get(0), station.displayName + " Output Bus #1", Phase.IN_OUTPUT_BUS, hint);
        } else if (!activeOutputHatches.isEmpty()) {
            BlockPos3 hint = HatchOrderPolicy.resolveNextHint(activeOutputHatches, 0, java.util.Collections.emptyList());
            startWalkTo(activeOutputHatches.get(0), station.displayName + " Output Hatch #1", Phase.IN_OUTPUT_HATCH, hint);
        } else if (!activeOutputBuses.isEmpty()) {
            BlockPos3 hint = HatchOrderPolicy.resolveNextHint(activeOutputBuses, 0, java.util.Collections.emptyList());
            startWalkTo(activeOutputBuses.get(0), station.displayName + " Output Bus #1", Phase.IN_OUTPUT_BUS, hint);
        } else {
            phase = Phase.WAIT_PROCESSING;
        }
    }

    private Phase afterOutputBuses(Minecraft mc) {
        if (finalByproductCheck) return Phase.WAIT_PROCESSING;
        // 固体配方还缺本轮首批液体时不可能产出。先投好对应输入仓，再处理可能的副产物堵塞。
        if (!stage.recipe.producesFluid() && run.remainingFluidsToLoad.entrySet().stream().anyMatch(e ->
                e.getValue() > 0 && e.getValue().equals(stage.consumedInputs.get(e.getKey()))))
            return Phase.WAIT_PROCESSING;
        boolean ctrlActiveAfterBus = run.isWorkingInWorld(mc);
        if (stage.recipe.primaryOutput.isFluid() && !activeOutputHatches.isEmpty()) return Phase.IN_OUTPUT_HATCH;
        boolean alsoFluid = MultiblockTopUpCollectPolicy.shouldCheckOutputHatchesAfterOutputBus(
                stage.recipe.producesFluid(), run.emptyCollectVisits, visitCollected,
                ctrlActiveAfterBus, !activeOutputHatches.isEmpty());
        pollCooldown = 50;
        return alsoFluid ? Phase.IN_OUTPUT_HATCH : Phase.WAIT_PROCESSING;
    }

    /** 总线会自动整理，机器也可能立刻吃料。不能用某一格的增量判断是否投料成功。 */
    static final class BusLoadProgress {
        private int rejected;

        int record(Map<ItemKey, Integer> remaining, ItemKey key, int requested, int before, int after) {
            int need = remaining.getOrDefault(key, 0);
            int accepted = MachineProcessAction.InputTopUpLogic.computeVerifiedSolidLoadedDelta(
                    before, after, Math.min(need, requested));
            if (accepted > 0) {
                remaining.put(key, TransferBalance.remaining(need, accepted));
                rejected = 0;
            } else {
                rejected++;
            }
            return accepted;
        }

        boolean stalled() {
            return rejected >= 3;
        }
    }

    private MultiblockTransfers.Circuit circuitState(Container open, TileEntity te, ContainerSlotAdapter slots) {
        return MultiblockTransfers.circuit(stage.recipe.requiredCircuit,
                GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot),
                GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot), circuitSent, circuitWait);
    }

    private boolean sharedPort(Port kind) {
        if ((kind == Port.OUTPUT_HATCH || kind == Port.OUTPUT_BUS) && run.sharedOutputPorts.contains(activeHatchPos)
                || kind == Port.OUTPUT_BUS && run.sharedFurnaceBuses.containsKey(activeHatchPos)) return true;
        WorldStation owner = portOwner(activeHatchPos);
        if (owner == null || StorageAccessConfig.get().otherBindingCount(owner.pos, activeHatchPos) > 0) return true;
        if (run.parallel == null) return false;
        return members().stream().filter(m -> MultiblockTransfers.attached(m, activeHatchPos, kind)).limit(2).count() > 1;
    }

    private int inputBatchSize(ItemKey key) {
        int total = stage.consumedInputs.getOrDefault(key, 0);
        return stage.batches > 0 && total % stage.batches == 0 ? total / stage.batches : 0;
    }

    private int outputBatchSize(String name) {
        if (stage.recipe.primaryOutput.isFluid() && name.equalsIgnoreCase(stage.recipe.primaryOutput.getFluidName()))
            return run.primaryPerBatch();
        long count = 0;
        for (var extra : stage.recipe.extraOutputs)
            if (extra.item.isFluid() && name.equalsIgnoreCase(extra.item.getFluidName())) count += Math.max(0, extra.count);
        return (int) Math.min(Integer.MAX_VALUE, count);
    }

    private int outputFluidLimit(String name) {
        boolean target = stage.recipe.primaryOutput.isFluid() && name.equalsIgnoreCase(stage.recipe.primaryOutput.getFluidName());
        int perBatch = outputBatchSize(name);
        if (!target && perBatch == 0) return run.boundLine == null ? Integer.MAX_VALUE : 0;
        int maximum = target ? run.maximumOutput(perBatch) : run.maximumByproduct(perBatch);
        int received = target ? run.collectedOutput
                : run.receivedFluidExtras.getOrDefault(name.toLowerCase(java.util.Locale.ROOT), 0);
        return Math.max(0, maximum - received);
    }

    private Map<ItemKey, Integer> inputContents(ContainerSlotAdapter slots) {
        Map<ItemKey, Integer> current = new java.util.LinkedHashMap<>();
        for (Slot slot : slots.machineInputSlots) {
            if (slot != slots.circuitSlot && slot.getHasStack() && !stage.recipe.resident(slot.getStack())) {
                current.merge(ItemKeyAdapter.fromStack(slot.getStack()), slot.getStack().stackSize, Integer::sum);
            }
        }
        return current;
    }

    private static boolean sameStack(ItemStack item, ItemStack sample) {
        return item != null && item.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(item, sample);
    }

    private static int countStack(List<Slot> slots, ItemStack sample) {
        int total = 0;
        for (Slot slot : slots) if (sameStack(slot.getStack(), sample)) total += slot.getStack().stackSize;
        return total;
    }

    private static int inventoryStack(Minecraft mc, ItemStack sample) {
        int count = 0;
        for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory))
            if (sameStack(stack, sample)) count += stack.stackSize;
        var cursor = mc.thePlayer.inventory.getItemStack();
        return sameStack(cursor, sample) ? count + cursor.stackSize : count;
    }

    private boolean liveBindings(Minecraft mc) {
        return GtMachineInspector.bindingLive(mc.theWorld, station.pos)
                && (run.parallel == null || run.parallel.members.stream().allMatch(member ->
                GtMachineInspector.bindingLive(mc.theWorld, member.pos)
                && StorageAccessConfig.get().canOperateDirectly(member)
                && StorageAccessConfig.get().isPublicStationPermitted(member, playerFeet(mc))));
    }

    private ContainerSlotAdapter busSlots() {
        return ContainerSlotAdapter.inspect(window.container(), portOwner(activeHatchPos), window.tile());
    }

    @Override
    public CursorReturn recoverCursor(Minecraft mc) {
        if (phase == Phase.IN_OUTPUT_CHEST) return adjacentOutput.recoverCursor(mc, run, this::recordOutput);
        var move = pendingBus;
        if (move == null || window == null || !window.valid(mc)) return null;
        var receipt = move.receipt();
        var open = window.container();
        int direction = move.loading() ? 1 : -1;
        return receipt.recoverCursor(mc, open, clicker, () -> {
            if (pendingBus != move || !run.directOperationPermitted() || !window.valid(mc)
                    || !liveBindings(mc) || run.activeExternalController(mc.theWorld) != null) return false;
            var slots = busSlots();
            return receipt.matches(slots, receipt.currentSlot(open))
                    && (!move.loading() || stage.recipe.isTreeFarm()
                    || circuitState(open, window.tile(), slots) == MultiblockTransfers.Circuit.READY);
        }, amount -> {
            var slots = busSlots();
            int playerNow = inventoryStack(mc, move.sample());
            int atBus = countStack(move.loading() ? slots.machineInputSlots : slots.machineOutputSlots, move.sample());
            if (playerNow != countStack(slots.playerSlots, move.sample())
                    || direction * (move.playerBefore() - playerNow) != amount
                    || direction * (atBus - move.busBefore()) != amount)
                throw hold("归位后背包和总线数量不符，请核对物料");
            if (amount == 0) pendingBus = null;
            else settleBusTransfer(slots, playerNow, atBus, amount);
        });
    }

    private void verifyDestination() {
        if (!clicker.hasQueuedOps()) return;
        Slot dst = pendingBus != null ? pendingBus.destination() : catalystMove.destination();
        ItemStack sample = pendingBus != null ? pendingBus.sample() : catalystMove.sample();
        if (dst != null && (dst.slotNumber < 0 || dst.slotNumber >= window.container().inventorySlots.size()
                || window.container().inventorySlots.get(dst.slotNumber) != dst
                || !dst.isItemValid(sample) || dst.getHasStack() && !sameStack(dst.getStack(), sample))) {
            if (pendingBus == null || !pendingBus.loading()) throw hold("搬运目标槽位已改变");
            clicker.cancelInputForRetry();
        }
    }

    private void beginBusPickup(Minecraft mc, ContainerSlotAdapter slots, Slot source, Slot destination, int take) {
        boolean whole = take == source.getStack().stackSize;
        boolean shift = whole && !activeHatchPos.equals(plainPickup);
        if (!beginBusTransfer(mc, slots, stage.recipe.primaryOutput, source, shift ? null : destination, take, false)) return;
        Container open = window.container();
        plainPickup = null;
        if (shift && !sharedPort(Port.OUTPUT_BUS)) {
            pendingBus.receipt().output = OutputPickup.shiftPrivate(clicker, open, source);
        } else {
            OutputPickup.enqueue(clicker, open, source, destination, take, shift);
        }
        dispatchBus(mc, open);
    }

    private void dispatchBus(Minecraft mc, Container open) {
        var receipt = pendingBus.receipt();
        boolean attempted = receipt.attempted;
        receipt.dispatch(mc, open, clicker);
        if (!attempted && receipt.attempted) {
            ProductionRecorder.transferStep("BUS_SENT", activeHatchPos, pendingBus.key(),
                    receipt.kind + " window=" + open.windowId + " slot=" + receipt.index
                            + " requested=" + pendingBus.requested() + " witnessed=" + receipt.witnessed());
        }
    }

    private boolean beginBusTransfer(Minecraft mc, ContainerSlotAdapter slots, ItemKey key, Slot src,
                                  Slot dst, int requested, boolean loading) {
        if (window.port() != (loading ? Port.INPUT_BUS : Port.OUTPUT_BUS)
                || !(loading ? slots.machineInputSlots.contains(dst) : slots.machineOutputSlots.contains(src)))
            throw hold("收发目标不是本次绑定的物品总线 @" + activeHatchPos);
        ItemStack sample = src.getStack().copy();
        int before = inventoryStack(mc, sample);
        if (!src.canTakeStack(mc.thePlayer) || before != countStack(slots.playerSlots, sample)) {
            reselectPort(false);
            return false;
        }
        var receipt = new MachineTransfer.Solid(mc.thePlayer.inventory,
                loading ? MachineTransfer.Kind.INPUT : MachineTransfer.Kind.OUTPUT, loading ? dst : src,
                sample, key, requested, 0);
        if (loading) receipt.inputSource = src;
        pendingBus = new BusTransfer(key, sample, requested, before,
                countStack(loading ? slots.machineInputSlots : slots.machineOutputSlots, sample), dst, loading, receipt);
        ownerWasActive = window.ownerActive(mc);
        busSettleTicks = 0;
        Slot bag = loading ? src : dst;
        ProductionRecorder.transferStep("BUS_PLAN", activeHatchPos, key,
                receipt.kind + " controller=" + station.pos + " window=" + window.container().windowId
                        + " portSlot=" + receipt.index + " bagSlot=" + (bag == null ? -1 : bag.getSlotIndex())
                        + " requested=" + requested + " bagBefore=" + before + " busBefore=" + pendingBus.busBefore());
        return true;
    }

    private boolean advanceBusClicks(Minecraft mc, Container open, ContainerSlotAdapter slots) {
        if (pendingBus != null) {
            var receipt = pendingBus.receipt();
            // TaskManager 在两次动作 tick 之间核对了上一批原版事务。
            receipt.accepted();
            Slot target = receipt.currentSlot(open);
            boolean valid = receipt.matches(slots, target);
            if (!valid) {
                if (!pendingBus.loading() || receipt.attempted && !receipt.witnessedTransfer(receipt.witnessed()))
                    throw hold("总线收发槽位已变化");
                clicker.cancelInputForRetry();
            }
            if (pendingBus.loading() && clicker.inputDrift()) {
                if (ClickReceipts.live().unsettled() || !clicker.returnInput(mc, open, receipt.inputSource)) return true;
                int placed = receipt.witnessed();
                // 退回量被服务端修正时仍须走整条总线的净增、物品和配额检查。
                if (valid && receipt.confirmedTopUpLimit(mc.thePlayer.inventory, target) > 0
                        && -receipt.gain(mc.thePlayer.inventory) > placed) {
                    clicker.clear();
                    return true;
                }
                if (placed == 0 && receipt.attempted && (!valid || !receipt.confirmedNoOp(mc, target))
                        || placed < 0 || placed > pendingBus.requested() || placed > 0 && !receipt.witnessedTransfer(placed)
                        || -receipt.gain(mc.thePlayer.inventory) != placed) {
                    if (++receipt.wait <= 3) return true;
                    throw hold("归位后背包与总线投料回执不符");
                }
                clicker.clear();
                if (placed == 0) {
                    rejectedTarget = pendingBus.destination();
                ProductionRecorder.transferStep("BUS_RESELECT", activeHatchPos, pendingBus.key(),
                        "slot=" + receipt.index + " targetChanged=true placed=0 retry=" + (inputRetries + 1));
                    pendingBus = null;
                    reselectPort(false);
                }
                // 已实收的部分仍走整条总线和物理配额核对，失效格不能再用于补满。
                return placed == 0 || valid;
            }
            if (!clicker.isIdle()) {
                dispatchBus(mc, open);
                return true;
            }
        }
        if (clicker.isIdle() && clicker.ensureCursorEmpty(mc, open)) return false;
        adjacentOutput.advancePickup(mc, clicker);
        return true;
    }

    private Status confirmBusTransfer(Minecraft mc, ContainerSlotAdapter slots) {
        var move = pendingBus;
        if (++busSettleTicks < 4 && move.receipt().output == null
                && !move.receipt().witnessedTransfer(move.requested())) return Status.RUNNING;
        int playerNow = inventoryStack(mc, move.sample());
        int busNow = countStack(move.loading() ? slots.machineInputSlots : slots.machineOutputSlots, move.sample());
        int direction = move.loading() ? 1 : -1;
        int transferred = direction * (move.playerBefore() - playerNow);
        int atBus = direction * (busNow - move.busBefore());
        int perBatch = move.loading() ? inputBatchSize(move.key()) : stage.recipe.primaryOutputCount;
        // 自动整理可移动整组，按总线合计核实。若机器在同步前吃料或补货，另需本次原版点击的两端等量证据。
        var receipt = move.receipt();
        // A private bus can finish a short recipe before the controller's active flag arrives.
        // A shared bus still needs its owner's activity and the original port checks.
        boolean shared = sharedPort(move.loading() ? Port.INPUT_BUS : Port.OUTPUT_BUS);
        boolean privatePickup = false;
        if (!move.loading()) {
            int confirmed = receipt.received(mc.thePlayer.inventory, window.container().getSlot(receipt.machineSlot));
            if (confirmed > 0 && confirmed < transferred) transferred = confirmed;
            privatePickup = !shared && transferred > 0 && (receipt.output != null
                    ? confirmed == transferred : receipt.witnessedTransfer(transferred));
        }
        int topUpLimit = move.loading() && transferred > move.requested()
                ? receipt.confirmedTopUpLimit(mc.thePlayer.inventory, window.container().getSlot(receipt.machineSlot)) : 0;
        boolean witnessed = topUpLimit > 0 || receipt.witnessedTransfer(transferred) && (ownerWasActive || !shared);
        boolean inventoryMatches = playerNow == countStack(slots.playerSlots, move.sample());
        if (!inventoryMatches || !(privatePickup || MultiblockTransfers.matched(move.requested(), transferred, atBus,
                        witnessed, perBatch, topUpLimit))) {
            if (busSettleTicks < MultiblockTransfers.WAIT_TICKS) return Status.RUNNING;
            // 先等完整核对期。整理把缺口移到别格时，只撤销未成交的补满，下一刻按原配额重新选槽。
            if (move.loading() && transferred == 0 && atBus <= 0 && inventoryMatches && inputRetries < 3
                    && clicker.isIdle() && window.container().getSlot(receipt.machineSlot) == move.destination()
                    && (sortedTopUpReturned(mc, slots, atBus) || atBus == 0 && receipt.inputUnmoved(mc, move.destination()))) {
                rejectedTarget = move.destination();
                ProductionRecorder.transferStep("BUS_RESELECT", activeHatchPos, move.key(),
                        "slot=" + receipt.index + " bagDelta=0 busDelta=" + atBus + " retry=" + (inputRetries + 1));
                reselectPort(false);
                pendingBus = null;
                return Status.RUNNING;
            }
            ProductionRecorder.transferStep("BUS_UNRESOLVED", activeHatchPos, move.key(),
                    receipt.kind + " window=" + window.container().windowId + " portSlot=" + receipt.index
                            + " requested=" + move.requested() + " bag=" + move.playerBefore() + "→" + playerNow
                            + " bus=" + move.busBefore() + "→" + busNow + " inventoryMatches=" + inventoryMatches
                            + " witnessed=" + witnessed + " shared=" + shared + " waited=" + busSettleTicks);
            throw hold("总线收发未确认 " + move.key().displayName + "，请求 " + move.requested()
                    + "，背包变化 " + transferred + "，总线变化 " + atBus);
        }
        settleBusTransfer(slots, playerNow, busNow, transferred);
        return Status.RUNNING;
    }

    private boolean sortedTopUpReturned(Minecraft mc, ContainerSlotAdapter slots, int busDelta) {
        var move = pendingBus;
        var receipt = move.receipt();
        Slot src = receipt.inputSource;
        Slot dst = move.destination();
        // confirmedTopUpLimit 要求完整的补满点击回执、原目标格、同物与空光标。
        return !ClickReceipts.live().unsettled() && clicker.isIdle()
                && window.container().getSlot(receipt.machineSlot) == dst
                && receipt.confirmedTopUpLimit(mc.thePlayer.inventory, dst) > 0
                && slots.playerSlots.contains(src) && ItemStack.areItemStacksEqual(src.getStack(), move.sample())
                // 共用口也只看本批原组是否完整退回；其他炉吃掉的旧料不扣本单配额。
                && (busDelta < 0 || dst.getHasStack() && dst.getStack().stackSize == receipt.machineBefore + move.requested())
                && MultiblockTransfers.accountedFor(run.loadedBusItems.getOrDefault(activeHatchPos, Map.of()),
                        inputContents(slots));
    }

    private void settleBusTransfer(ContainerSlotAdapter slots, int playerNow, int busNow, int transferred) {
        var move = pendingBus;
        if (move.loading()) {
            int need = run.remainingItemsToLoad.getOrDefault(move.key(), 0);
            if (run.parallel != null) need = run.parallel.limit(activeHatchPos, move.key(), need);
            if (transferred > need) throw hold("投料数量超过本总线配额");
            var allowed = new java.util.LinkedHashMap<>(run.loadedBusItems.getOrDefault(activeHatchPos, Map.of()));
            allowed.merge(ItemKeyAdapter.fromStack(move.sample()), transferred, Integer::sum);
            var current = inputContents(slots);
            if (!MultiblockTransfers.accountedFor(allowed, current)) throw hold("投料时总线出现其他物品");
            inputRetries = 0;
            rejectedTarget = null;
            run.loadedBusItems.put(activeHatchPos, current);
            run.awaitingBusSupply = false;
            busLoads.record(run.remainingItemsToLoad, move.key(), transferred, move.playerBefore(), playerNow);
            if (run.parallel != null) run.parallel.accepted(activeHatchPos, move.key(), transferred);
            loadedAnythingThisVisit = true;
        } else {
            if ((move.receipt().output == null || sharedPort(Port.OUTPUT_BUS))
                    && !run.canCollectWholeStack(activeHatchPos, transferred)) throw hold("实收超过本批剩余产量");
            run.collectedAt(activeHatchPos, transferred);
            recordOutput(transferred);
        }
        Slot playerSlot = move.loading() ? move.receipt().inputSource : move.destination();
        ProductionRecorder.transferStep("BUS_MATCHED", activeHatchPos, move.key(),
                move.receipt().kind + " bag=" + move.playerBefore() + "→" + playerNow
                        + " bus=" + move.busBefore() + "→" + busNow + " requested=" + move.requested()
                        + " confirmed=" + transferred + " waited=" + busSettleTicks);
        recordPortMove(move.loading() ? ItemMovements.Action.LOAD : ItemMovements.Action.RECEIVE,
                ItemKeyAdapter.fromStack(move.sample()), transferred, move.receipt().index,
                playerSlot == null ? -1 : playerSlot.getSlotIndex(), move.playerBefore(), playerNow);
        pendingBus = null;
    }

    private void recordPortMove(ItemMovements.Action action, ItemKey key, int amount, int slot,
                                int bagSlot, Integer bagBefore, Integer bagAfter) {
        boolean loading = action == ItemMovements.Action.LOAD || action == ItemMovements.Action.USE;
        ItemMovements.machine(action, key, amount, loading, activeHatchPos, slot, bagSlot);
        ProductionRecorder.observe(r -> r.portTransfer(run, action, activeHatchPos, key, amount,
                slot, bagSlot, bagBefore, bagAfter, false));
    }

    private void recordOutput(int received) {
        if (received <= 0) return;
        run.collectedOutput = (int) Math.min(Integer.MAX_VALUE, (long) run.collectedOutput + received);
        run.recordMachineProgress();
        visitCollected = (int) Math.min(Integer.MAX_VALUE, (long) visitCollected + received);
        run.everSawActivity = true;
        run.emptyCollectVisits = 0;
        run.waitingForCellsVisits = 0;
        ticksSinceProgress = 0;
    }

    private boolean hasCarryableRemainingItems() {
        for (var entry : run.remainingItemsToLoad.entrySet())
            if (entry.getValue() > 0 && run.directInput(entry.getKey())) return true;
        return !run.catalystsToLoad.isEmpty();
    }

    private boolean hasCarryableRemainingFluids() {
        for (Map.Entry<ItemKey, Integer> e : fluidLoadQueue) {
            if (e.getValue() > 0) return true;
        }
        return false;
    }

    /** 检查玩家随身主背包中是否真实持有当前多方块尚待补投的任意固体消耗品或未装填催化剂（FIX-047）。 */
    private boolean hasCarriedRemainingItemsInPlayerInv(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return false;
        for (ItemKey cat : run.catalystsToLoad) {
            if (cat != null && countInPlayerMainInv(mc, cat) > 0) {
                return true;
            }
        }
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0
                    && countInPlayerMainInv(mc, e.getKey()) > 0) {
                return true;
            }
        }
        return false;
    }

    /** 检查玩家随身主背包中是否真实持有当前多方块尚待补投的任意输入流体容器（FIX-047）。 */
    private boolean hasCarriedRemainingFluidsInPlayerInv(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return false;
        for (Map.Entry<ItemKey, Integer> e : fluidLoadQueue) {
            ItemKey fk = e.getKey();
            int need = e.getValue() != null ? e.getValue() : 0;
            if (fk != null && fk.isFluid() && need > 0
                    && FluidGuiHelper.countFluidInPlayerInventory(mc, fk.getFluidName()) > 0) {
                return true;
            }
        }
        return false;
    }

    private static int countPositive(Map<ItemKey, Integer> map) {
        int c = 0;
        for (int v : map.values()) if (v > 0) c++;
        return c;
    }

    private boolean isFluidNeededByQueue(String fluidName) {
        if (fluidName == null) return false;
        if (stage.recipe.piped(fluidName)) return true;
        for (var key : stage.consumedInputs.keySet())
            if (key.isFluid() && fluidName.equalsIgnoreCase(key.getFluidName())) return true;
        for (Map.Entry<ItemKey, Integer> e : fluidLoadQueue) {
            if (e.getKey() != null && e.getKey().isFluid() && fluidName.equalsIgnoreCase(e.getKey().getFluidName())) {
                return true;
            }
        }
        return false;
    }

    private void startNextFluidHatchLoad(Minecraft mc) {
        if (inputHatches().isEmpty()) {
            failureReason = station.displayName + " has no Input Hatches";
            phase = Phase.DONE_OR_FAIL;
            return;
        }
        if (activeInputHatches == null || activeInputHatches.isEmpty()) {
            activeInputHatches = HatchOrderPolicy.orderNearestNeighbor(inputHatches(), playerFeet(mc));
        }
        if (run.parallel != null && run.parallel.independentBlastFeeds && fluidHatchOverflowOffset == 0) {
            var req = fluidLoadQueue.get(fluidLoadIdx);
            int near = run.parallel.limit(activeInputHatches.get(0), req.getKey(), req.getValue());
            if (near == 0) fluidHatchOverflowOffset++;
            else if (run.canTopUpSplitOxygen(req.getKey().getFluidName())
                    && MultiblockBatch.preferOtherHatch(ProductionInventory.slots(mc.thePlayer.inventory.mainInventory),
                            buildLiveReservedSolidItems(), req.getKey(), near, req.getValue() - near,
                            run.committedFluidDemandMb.getOrDefault("oxygen", 0))) {
                activeInputHatches = List.of(activeInputHatches.get(1), activeInputHatches.get(0));
            }
        }
        int hatchIdx = Math.floorMod(fluidLoadIdx + fluidHatchOverflowOffset, activeInputHatches.size());
        hatchCleanAttempts = 0;
        drainZeroAttempts = 0;
        BlockPos3 hatch = activeInputHatches.get(hatchIdx);
        BlockPos3 nextHint = null;
        if (fluidLoadIdx + 1 < fluidLoadQueue.size() && activeInputHatches.size() > 1) {
            BlockPos3 nh = activeInputHatches.get(Math.floorMod(fluidLoadIdx + 1, activeInputHatches.size()));
            if (!nh.equals(hatch)) {
                nextHint = nh;
            }
        } else if (mode == Mode.FULL) {
            List<BlockPos3> follow = !stage.recipe.primaryOutput.isFluid() && !outputBuses().isEmpty()
                    ? HatchOrderPolicy.orderNearestNeighbor(outputBuses(), hatch)
                    : HatchOrderPolicy.orderNearestNeighbor(outputHatches(), hatch);
            if (!follow.isEmpty() && !follow.get(0).equals(hatch)) {
                nextHint = follow.get(0);
            }
        }
        startWalkTo(hatch, station.displayName + " Input Hatch #" + (hatchIdx + 1), Phase.IN_INPUT_HATCH, nextHint);
    }

    private boolean beginResidualInputHatchReclaim(Minecraft mc) {
        if (!populateReclaimHatchQueue(mc)) return false;
        reclaimHatchIdx = 0;
        BlockPos3 hint = HatchOrderPolicy.resolveNextHint(reclaimHatchQueue, 0, java.util.Collections.emptyList());
        startWalkTo(reclaimHatchQueue.get(0), station.displayName + " Input Hatch (reclaim)",
                Phase.IN_RECLAIM_INPUT_HATCHES, hint);
        return true;
    }

    private Status catalystFailure(ItemKey key) {
        failureReason = RtsI18n.zhEn("无法确认模具转移，请核对背包和输入总线 ", "Check catalyst in inventory and input bus ")
                + key.displayName + " @" + activeHatchPos;
        return Status.FAILED;
    }

    private static int busCount(ContainerSlotAdapter slots, ItemKey key) {
        int count = 0;
        for (Slot slot : slots.machineInputSlots) {
            if (slot.getHasStack() && ItemKeyAdapter.stackMatches(slot.getStack(), key)) count += slot.getStack().stackSize;
        }
        return count;
    }

    private void beginCatalystMove(Minecraft mc, ContainerSlotAdapter slots, ItemKey key, boolean loading,
                                   Slot source, Slot destination) {
        catalystMove = new CatalystMove(key, ProductionInventory.countSolidIncludingCursor(mc, key),
                busCount(slots, key), loading, destination, source.getStack().copy());
        catalystSyncTicks = 0;
    }

    private Status confirmCatalyst(Minecraft mc, ContainerSlotAdapter slots) {
        if (++catalystSyncTicks < 5) return Status.RUNNING;
        var move = catalystMove;
        var key = move.key();
        int delta = move.loading() ? 1 : -1;
        if (busCount(slots, key) - move.busBefore() != delta
                || move.inventoryBefore() - ProductionInventory.countSolidIncludingCursor(mc, key) != delta) {
            if (catalystSyncTicks < MultiblockTransfers.WAIT_TICKS) return Status.RUNNING;
            throw hold("未能确认催化剂收发 " + key.displayName);
        }
        var allowed = new java.util.LinkedHashMap<>(run.loadedBusItems.getOrDefault(activeHatchPos, Map.of()));
        allowed.merge(ItemKeyAdapter.fromStack(move.sample()), delta, Integer::sum);
        var current = inputContents(slots);
        if (!MultiblockTransfers.accountedFor(allowed, current)) throw hold("催化剂转移时总线混入其他物品");
        run.loadedBusItems.put(activeHatchPos, current);
        if (move.loading()) {
            run.catalystsToLoad.remove(key);
            run.catalystsLoaded.add(key);
            if (stage.recipe.isTreeFarm()) run.treeToolInserted();
            run.catalystBuses.put(key, activeHatchPos);
            loadedAnythingThisVisit = true;
        } else {
            run.catalystsLoaded.remove(key);
            run.catalystBuses.remove(key);
        }
        recordPortMove(move.loading() ? ItemMovements.Action.USE : ItemMovements.Action.RECEIVE, key, 1,
                move.loading() ? move.destination().getSlotIndex() : -1, -1, null, null);
        catalystMove = null;
        return Status.RUNNING;
    }

    private boolean populateReclaimHatchQueue(Minecraft mc) {
        reclaimHatchQueue.clear();
        if (inputHatches().isEmpty()) return false;
        List<BlockPos3> raw = new ArrayList<>(run.hatchReturns.ports());
        if (run.parallel != null && run.parallel.sharedReturnMb() > 0) {
            String name = run.parallel.sharedFluid().toLowerCase(java.util.Locale.ROOT);
            for (var hatch : run.pouredHatchFluids.entrySet()) {
                if (hatch.getValue().containsKey(name) && !raw.contains(hatch.getKey())) raw.add(hatch.getKey());
            }
        }
        if (raw.isEmpty()) return false;
        reclaimHatchQueue.addAll(HatchOrderPolicy.orderNearestNeighbor(raw, playerFeet(mc)));
        return !reclaimHatchQueue.isEmpty();
    }

    private boolean needsInputBusVisit() {
        return hasCarryableRemainingItems() || !run.usesExternalInput() && !fluidLoadQueue.isEmpty()
                || stage.recipe.requiredCircuit > 0;
    }

    private BlockPos3 afterFurnaceCheck(BlockPos3 pos) {
        List<BlockPos3> ports;
        if (!inputBuses().isEmpty() && needsInputBusVisit()) ports = inputBuses();
        else if (!fluidLoadQueue.isEmpty()) ports = inputHatches();
        else if (hasItemOutputs() && !outputBuses().isEmpty()) ports = outputBuses();
        else ports = outputHatches();
        return ports.stream().min(java.util.Comparator.comparingDouble(p -> HatchOrderPolicy.travelCost(pos, p)))
                .orElse(null);
    }

    private void startWalkTo(BlockPos3 pos, String label, Phase nextPhase) {
        boolean check = station.isBlastFurnace() && nextPhase == Phase.CHECK_OLD_FLUID;
        startWalkTo(pos, label, nextPhase, check ? afterFurnaceCheck(pos) : null);
        if (check) activeWalk.preferWalkExit();
    }

    private void startWalkTo(BlockPos3 pos, String label, Phase nextPhase, BlockPos3 nextTargetHint) {
        bindingWait = 0;
        com.gtnhrts.world.WorkshopObservations.get().approach(station, pos);
        activeHatchPos = pos;
        activeWalk = new WalkAndOpenAction(pos, label, nextTargetHint);
        activeWalk.preferFurnaceStand(run);
        afterWalkPhase = nextPhase;
        phase = Phase.WALK_AND_OPEN_SUB;
    }

    private void closeAndThen(Phase next) {
        afterClosePhase = next;
        phase = Phase.CLOSE_SUB;
    }

    private FluidGuiHelper.DrainFit returnFit(Minecraft mc, ContainerSlotAdapter slots,
            FluidSlotSyncHandler tank, Map<ItemKey, Integer> reserved) {
        String name = tank.getValue().getFluid().getName();
        var original = run.lastPourCarriers.getOrDefault(name, run.partialHatchCarriers.get(activeHatchPos));
        if (original == null && "oxygen".equals(name)) original = run.reclaimedOxygenTank;
        return FluidGuiHelper.returnContainer(mc, slots, tank, reserved,
                window.ownedInput() && run.canCycleHatch(name), original);
    }

    static FluidGuiHelper.DrainFit refillOriginalTank(Minecraft mc, ContainerSlotAdapter slots,
            FluidSlotSyncHandler tank, Map<ItemKey, Integer> reserved, int live, int keep,
            java.util.function.Predicate<ItemStack> original) {
        var pending = new java.util.LinkedHashMap<>(reserved);
        for (var slot : slots.playerSlots) {
            var stack = slot.getStack();
            if (stack == null || !slot.canTakeStack(mc.thePlayer) || ProductionInventory.availableInStack(stack, pending) <= 0
                    || !original.test(stack) || !FluidCarrierChoice.enabled(stack)) continue;
            var held = ItemKeyAdapter.getContainedFluid(stack);
            if (held == null || keep > 0 && FluidGuiHelper.countUnreservedFluidMb(mc, "oxygen", reserved)
                    - held.amount < keep) continue;
            var plan = FluidGuiHelper.refillPlan(tank, stack, live);
            if (plan != null && FluidGuiHelper.canReturnRefill(slots, slot, plan.result()))
                return new FluidGuiHelper.DrainFit(slot, plan.result(), plan.gain(), 1);
        }
        return null;
    }

    private void beginFluidDrainClick(Minecraft mc, Container open, FluidGuiHelper.DrainFit fit,
                                      FluidSlotSyncHandler tank, FluidStack fluid, int neededMb) {
        if (!HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fit.filled()))
            throw hold(HotItemSafetyHelper.carrierWarning(fit.filled()));
        int stack = fit.source().getStack().stackSize;
        MachineProcessAction.DrainBatch batch = MachineProcessAction.DrainBatch.plan(fluid.amount, fit.unitMb(),
                neededMb, stack, fit.room(), true);
        if (batch.clicks() <= 0 || open != window.container()) throw hold("抽液量或窗口已变化");
        boolean whole = MultiblockTransfers.mayBatchDrain(batch.wholeStack(), stack, fit.room(),
                fit.unitMb(), fluid.amount, neededMb);
        int perBatch = phase == Phase.IN_OUTPUT_HATCH ? outputBatchSize(fluid.getFluid().getName()) : 0;
        if (phase == Phase.IN_OUTPUT_HATCH && perBatch == 0) run.beforePreviousOutput(mc);
        pendingFluid = new MultiblockFluidClick(mc, clicker, window, tank, fit.source(),
                fluid, fit.filled(), fit.unitMb(), whole, perBatch,
                phase != Phase.IN_OUTPUT_HATCH || sharedPort(Port.OUTPUT_HATCH), false,
                phase == Phase.IN_RECLAIM_INPUT_HATCHES ? run : null);
    }

    private boolean advancePendingFluidClick(Minecraft mc, Container open) {
        if (pendingFluid == null) return false;
        if (open != window.container()) throw hold("流体窗口已更换");
        boolean stopBeforeDrain = phase == Phase.CHECK_OLD_FLUID && busyDuringCleanup
                || phase == Phase.IN_INPUT_HATCH && !pendingFluid.pouring() && !window.idleInput(mc);
        return settleFluidClick(mc, pendingFluid.advance(mc, clicker, stopBeforeDrain));
    }

    private boolean settleFluidClick(Minecraft mc, int amount) {
        if (amount == 0) return true;
        if (amount == MachineTransfer.Fluid.CONSUMED) amount = 0;
        else if (amount < 0) {
            pendingFluid.trace("HATCH_RESELECT");
            pendingFluid = null;
            pendingFluidInputEntry = null;
            if (!busyDuringCleanup) reselectPort(true);
            return true;
        }
        fluidRetries = 0;
        String name = pendingFluid.name();
        if (pendingFluid.pouring()) {
            int remaining = pendingFluidInputEntry.getValue();
            long remainingFluidMb = pendingFluid.keepSharedRemainder()
                    ? FluidGuiHelper.countUnreservedFluidMb(mc, name, buildLiveReservedSolidItems())
                    : -1L;
            int credited = pendingFluid.confirmInput(run, amount, remainingFluidMb);
            remaining -= credited;
            ProductionRecorder.transferStep("HATCH_MATCHED", activeHatchPos, ItemKey.fluid(name),
                    "poured=" + amount + "L credited=" + credited + "L remaining=" + remaining + "L");
            loadedAnythingThisVisit = true;
            pendingFluidInputEntry = null;
            GtnhRtsMod.LOG.info("[Multiblock] Verified {}L {} poured at {} (credited {}, remaining {})",
                    amount, name, activeHatchPos, credited, remaining);
        } else {
            drainedAnyFluidThisVisit |= amount > 0;
            if (phase == Phase.IN_INPUT_HATCH) {
                // 只有空单元实收与仓内减量一致才能继续，同一仓超过四单元也要接完。
                hatchCleanAttempts = 0;
                com.gtnhrts.FailureLog.event("输入仓腾空 " + name + " " + amount + " L @" + activeHatchPos);
            }
            if (phase == Phase.IN_OUTPUT_HATCH && outputBatchSize(name) > 0) {
                if (sharedPort(Port.OUTPUT_HATCH) && amount > outputFluidLimit(name))
                    throw hold("共用仓实收流体超过本批配额 " + name);
                drainedMb.merge(name, amount, Math::addExact);
                if (stage.recipe.primaryOutput.isFluid() && name.equalsIgnoreCase(stage.recipe.primaryOutput.getFluidName())) {
                    run.collectedAt(activeHatchPos, amount);
                    recordOutput(Math.min(amount, Math.max(0, stage.expectedOutputCount - run.collectedOutput)));
                } else {
                    run.receivedFluidExtras.merge(name.toLowerCase(java.util.Locale.ROOT), amount, Math::addExact);
                }
                run.waitingForCellsVisits = 0;
            }
            if (phase == Phase.IN_RECLAIM_INPUT_HATCHES && run.hatchReturns.at(activeHatchPos)
                    .containsKey(name.toLowerCase(java.util.Locale.ROOT))) {
                run.hatchReturns.settle(activeHatchPos, name, amount, pendingFluid.consumed());
                run.partialHatchCarriers.remove(activeHatchPos);
                run.reclaimedOxygenTank = run.hatchReturns.pending() ? pendingFluid.returnedOxygenTank(run) : null;
            } else if (phase == Phase.IN_RECLAIM_INPUT_HATCHES && run.parallel != null
                    && name.equalsIgnoreCase(run.parallel.sharedFluid())) {
                run.parallel.settleReturn(activeHatchPos, amount, pendingFluid.consumed());
            }
            if (phase == Phase.IN_RECLAIM_INPUT_HATCHES && pendingFluid.returnedCarrier() != null)
                run.lastPourCarriers.put(name, pendingFluid.returnedCarrier().copy());
            run.drainSupply.resetAttempts();
            if (amount > 0) GtnhRtsMod.LOG.info("[Multiblock] Verified {}L {} drained at {}", amount, name, activeHatchPos);
        }
        boolean previous = !pendingFluid.pouring() && (phase == Phase.CHECK_OLD_FLUID || phase == Phase.IN_INPUT_HATCH
                || phase == Phase.IN_OUTPUT_HATCH && outputBatchSize(name) == 0);
        if (previous) run.confirmPreviousOutput(mc);
        if (!pendingFluid.pouring()) ProductionRecorder.transferStep("HATCH_DRAINED", activeHatchPos,
                ItemKey.fluid(name), "phase=" + phase + " actual=" + amount + "L consumed="
                        + pendingFluid.consumed() + "L previous=" + previous);
        recordPortMove(pendingFluid.pouring() ? ItemMovements.Action.LOAD
                        : previous ? ItemMovements.Action.PREVIOUS : ItemMovements.Action.RECEIVE,
                ItemKey.fluid(name), amount, pendingFluid.tankIndex(), pendingFluid.bagSlot(), null, null);
        pendingFluid = null;
        return true;
    }

    private Status startEnableOrLoading(Minecraft mc) {
        if (GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, station.pos) && findSoftMalletSlot(mc) >= 0) {
            GtnhRtsMod.LOG.info("[Multiblock] {} controller @{} has work disabled -> tapping with Soft Mallet!",
                    station.displayName, station.pos);
            activeHatchPos = station.pos;
            maintAttempts = 0;
            maintWaitTicks = 0;
            maintPathStarted = false;
            phase = Phase.ENABLE_WORK_WALK;
            return Status.RUNNING;
        }
        return startLoadingAfterMaintenance(mc);
    }

    public static int findSoftMalletSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return -1;
        for (int i = 0; i < ProductionInventory.limit(mc.thePlayer.inventory.mainInventory); i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.getItem() == null || st.stackSize <= 0) continue;
            String reg = cpw.mods.fml.common.registry.GameData.getItemRegistry().getNameForObject(st.getItem());
            if ("gregtech:gt.metatool.01".equals(reg) && st.getItemDamage() == 14) {
                return i;
            }
            try {
                int[] ids = net.minecraftforge.oredict.OreDictionary.getOreIDs(st);
                if (ids != null) {
                    for (int id : ids) {
                        if ("craftingToolSoftHammer".equals(net.minecraftforge.oredict.OreDictionary.getOreName(id))) {
                            return i;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return -1;
    }

    private Status startLoadingAfterMaintenance(Minecraft mc) {
        if (hasCarryableRemainingItems() && inputBuses().isEmpty()) {
            return invalidPort("配方需要物品输入总线，未找到可用的实际端口");
        }
        if (stage.recipe.requiredCircuit > 0 && inputBuses().isEmpty()) {
            failureReason = station.displayName + " requires an Input Bus to configure Programmed Circuit #" + stage.recipe.requiredCircuit;
            phase = Phase.DONE_OR_FAIL;
            return Status.FAILED;
        }
        refreshOrderedInputPaths(mc);
        if (!activeInputBuses.isEmpty() && needsInputBusVisit()) {
            // 先逐个核对可能参与配方的总线，再从最后打开的总线开始投料。
            checkingInputBuses = activeInputBuses.size() > 1 && !run.loadedOnce;
            inputBusIdx = 0;
            startWalkTo(activeInputBuses.get(0), station.displayName + " Input Bus #1",
                    Phase.IN_INPUT_BUS, nextInputBusHint(0));
        } else if (!fluidLoadQueue.isEmpty()) {
            fluidLoadIdx = 0;
            fluidHatchOverflowOffset = 0;
            startNextFluidHatchLoad(mc);
        } else if (mode == Mode.LOAD_ONLY) {
            run.loadedOnce = true;
            return Status.DONE;
        } else {
            phase = Phase.WAIT_PROCESSING;
            pollCooldown = 10;
        }
        return Status.RUNNING;
    }

    private static boolean isWithinMaintenanceReach(Minecraft mc, BlockPos3 pos) {
        net.minecraft.util.Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        double dx = (pos.x + 0.5) - eye.xCoord;
        double dy = (pos.y + 0.5) - eye.yCoord;
        double dz = (pos.z + 0.5) - eye.zCoord;
        double reach = Math.max(3.5, (mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5) - 0.35);
        return dx * dx + dy * dy + dz * dz <= reach * reach;
    }

    /**
     * 严格优先查找可重复使用的维护工具箱（{@code ItemGTToolbox} / {@code ItemToolbox}），
     * 仅在未携带工具箱时才回退使用一次性消耗品胶带（Duct Tape）！
     */
    public static int findDuctTapeOrToolboxSlot(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return -1;
        // 第一轮：严格优先选用可重复使用的 GT 维护工具箱 / IC2 工具箱（内部必须已装有 NBT 工具！）
        for (int i = 0; i < ProductionInventory.limit(mc.thePlayer.inventory.mainInventory); i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.getItem() == null || st.stackSize <= 0) continue;
            String cls = st.getItem().getClass().getSimpleName();
            if ("ItemGTToolbox".equals(cls) || "ItemToolbox".equals(cls)) {
                if (st.hasTagCompound() && !st.getTagCompound().hasNoTags()) {
                    return i;
                }
            }
        }
        // 第二轮：仅当身上没有装好工具的工具箱时，才回退使用胶带（Duct Tape）
        for (int i = 0; i < ProductionInventory.limit(mc.thePlayer.inventory.mainInventory); i++) {
            ItemStack st = mc.thePlayer.inventory.mainInventory[i];
            if (st == null || st.getItem() == null || st.stackSize <= 0) continue;
            String reg = cpw.mods.fml.common.registry.GameData.getItemRegistry().getNameForObject(st.getItem());
            if ("gregtech:gt.metaitem.01".equals(reg) && st.getItemDamage() == 32764) {
                return i;
            }
            try {
                int[] ids = net.minecraftforge.oredict.OreDictionary.getOreIDs(st);
                if (ids != null) {
                    for (int id : ids) {
                        if ("craftingDuctTape".equals(net.minecraftforge.oredict.OreDictionary.getOreName(id))) {
                            return i;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return -1;
    }

    private static int countInPlayerMainInv(Minecraft mc, ItemKey key) {
        int sum = 0;
        for (ItemStack st : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (st != null && ItemKeyAdapter.stackMatches(st, key)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private static Slot findMatchingPlayerSlot(Minecraft mc, ContainerSlotAdapter slots, ItemKey key) {
        for (Slot s : slots.playerSlots) {
            if (s.canTakeStack(mc.thePlayer) && ProductionInventory.usable(s.getStack()) > 0 && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
                return s;
            }
        }
        return null;
    }

    private int countOtherUnloadedBusTypes(List<Slot> busSlots, ItemKey currentKey) {
        int other = 0;
        for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
            if (e.getValue() <= 0 || e.getKey().equals(currentKey)) continue;
            boolean present = false;
            for (Slot s : busSlots) {
                if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), e.getKey())) {
                    present = true;
                    break;
                }
            }
            if (!present) other++;
        }
        return other + run.catalystsToLoad.size();
    }

    private static Slot findFreeInputBusSlot(List<Slot> targetSlots, ItemStack sample, int reserveEmptyForOtherTypes) {
        for (Slot s : targetSlots) {
            ItemStack st = s.getStack();
            if (s.isItemValid(sample) && sameStack(st, sample)
                    && st.stackSize < Math.min(s.getSlotStackLimit(), st.getMaxStackSize())) return s;
        }
        boolean alreadyPresent = false;
        int emptyCount = 0;
        Slot firstEmpty = null;
        for (Slot s : targetSlots) {
            if (!s.getHasStack() && s.isItemValid(sample) && s.getSlotStackLimit() > 0) {
                emptyCount++;
                if (firstEmpty == null) firstEmpty = s;
            } else if (sameStack(s.getStack(), sample)) {
                alreadyPresent = true;
            }
        }
        if (firstEmpty == null) return null;
        if (alreadyPresent && emptyCount <= reserveEmptyForOtherTypes) return null;
        return firstEmpty;
    }

    private static Slot findFreeSlotForStack(List<Slot> targetSlots, ItemStack sample) {
        if (targetSlots == null || sample == null) return null;
        Slot empty = null;
        Slot partialAny = null;
        for (Slot s : targetSlots) {
            if (!s.isItemValid(sample) || s.getSlotStackLimit() <= 0) continue;
            ItemStack cur = s.getStack();
            if (cur == null) {
                if (empty == null) empty = s;
            } else if (cur.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(cur, sample)) {
                int cap = Math.min(s.getSlotStackLimit(), cur.getMaxStackSize());
                if (cur.stackSize + sample.stackSize <= cap) {
                    return s;
                }
                if (partialAny == null && cur.stackSize < cap) {
                    partialAny = s;
                }
            }
        }
        return empty != null ? empty : partialAny;
    }

    @Override
    public String diagnosticDetail() {
        return "多方块 " + station.displayName + "@" + station.pos + " recipe=" + stage.recipe.recipeId
                + " mode=" + mode + " phase=" + phase + " " + run.shortLabel() + " 当前端口=" + activeHatchPos
                + " 输入总线=" + activeInputBuses + " 输入仓=" + activeInputHatches
                + " 输出总线=" + activeOutputBuses + " 输出仓=" + activeOutputHatches + " 完工待清=" + run.pendingOutputBuses()
                + " 曾有加工或收货=" + run.everSawActivity + " 已收=" + run.collectedOutput + "/" + run.expectedHarvest()
                + "\n" + run.busDiagnostic() + "\n wait=" + totalWaitTicks + " noProgress=" + ticksSinceProgress
                + " fluid=" + pendingFluid + " bus=" + pendingBus + " catalyst=" + catalystMove
                + " circuitSent=" + circuitSent + " controller=" + controllerDetail
                + " drained=" + drainedMb + " startedCollection=" + outputCollectionStartedThisVisit
                + (activeWalk != null ? " " + activeWalk.diagnosticDetail() : "");
    }

    @Override
    public String getStatusText() {
        if (diagnosis != null) return diagnosis.label();
        if (adjacentOutput.status() != null) return adjacentOutput.status();
        if (phase == Phase.WALK_AND_OPEN_SUB && activeWalk != null) {
            return activeWalk.getStatusText();
        }
        String verb = mode == Mode.LOAD_ONLY
                ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.loading_mb", "Loading MB ")
                : (mode == Mode.COLLECT_OR_TOPUP
                        ? com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.collecting_mb", "Collecting MB ")
                        : com.gtnhrts.client.RtsI18n.tr("gtnhrts.action.processing_mb", "Multiblock "));
        String unit = stage.recipe.primaryOutput.isFluid() ? "L " : "x ";
        return verb + station.displayName + " (" + run.collectedOutput + "/"
                + stage.expectedOutputCount + unit + stage.recipe.primaryOutput.displayName + ")";
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        if (pendingFluid != null) pendingFluid.cancelRefresh();
        if (diagnosis != null) diagnosis.cancel(mc);
        if (preflight != null) preflight.cancel(mc);
        previousLiquid.reset();
        outletRead.reset();
        adjacentOutput.cancel(mc);
        if (activeWalk != null) activeWalk.cancel(mc);
        clicker.clear();
        if (!hasPendingTransfer() && window != null
                && window.container() == HeadlessContainerHelper.getOpenServerContainer(mc))
            HeadlessContainerHelper.closeServerContainerSafely(mc);
    }

    @Override public boolean needsEmptySlotForCover() {
        return activeWalk != null && activeWalk.needsEmptySlotForCover();
    }
}
