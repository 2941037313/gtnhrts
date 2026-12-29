package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.production.execution.ProductionInventory;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StorageAccessConfig;

import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.MachineCleanupHelper;
import com.rtsforeman.legacy.production.execution.ProductionJob;

import com.cleanroommc.modularui.value.sync.FluidSlotSyncHandler;
import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.execution.ActiveMachineRun;
import com.rtsforeman.legacy.production.execution.gui.ContainerSlotAdapter;
import com.rtsforeman.legacy.production.execution.gui.FluidGuiHelper;
import com.rtsforeman.legacy.production.execution.gui.GtCircuitHelper;
import com.rtsforeman.legacy.production.execution.gui.GuiClickDriver;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.WorldStation;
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
     *   <li>对发生无进展停滞（{@code emptyCollectVisits >= 1}）且控制器未激活的多方块，即使当前配方本身不产流体，也强制顺带巡检 {@code Output Hatch} 排空历史残留流体；</li>
     *   <li>输出仓抽液验证同时取「流体仓液位下降量」与「玩家背包同种流体净增加量」的上界，防止高炉边抽液边新排入 3,000L 二氧化碳时误判抽液量为 0L。</li>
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

        /** 判断在 {@code Output Hatch} 缺少空流体容器时，是否应标记 {@code sawOutputFluidWaitingForCells} 请求外层回收或补造空单元。 */
        public static boolean shouldFlagWaitingForEmptyCellsOnOutputHatch(boolean stageComplete,
                                                                          boolean isTargetFluid,
                                                                          boolean byproductUnblockPass) {
            return !stageComplete && (isTargetFluid || byproductUnblockPass);
        }

        /** 综合流体仓液位下降量与玩家随身同种流体增加量计算真实抽液毫桶数，免疫机器并发排液导致的负差值假象。 */
        public static int computeVerifiedOutputDrainMb(int tankBeforeMb,
                                                       int tankAfterMb,
                                                       int playerInvBeforeMb,
                                                       int playerInvAfterMb) {
            int tankDecrease = Math.max(0, tankBeforeMb - tankAfterMb);
            int invGain = Math.max(0, playerInvAfterMb - playerInvBeforeMb);
            return Math.max(tankDecrease, invGain);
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
        VERIFY_CONTROLLER,
        CHECK_OLD_FLUID,
        REPAIR_MAINTENANCE_WALK,
        REPAIR_MAINTENANCE_CLICK,
        ENABLE_WORK_WALK,
        ENABLE_WORK_CLICK,
        WALK_AND_OPEN_SUB,
        IN_INPUT_BUS,
        IN_INPUT_HATCH,
        BEGIN_OUTPUT_COLLECTION,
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
    private int verifiedControllers, controllerWait;
    private long controllerSince;
    private boolean maintenanceAttempted;
    private boolean finalByproductCheck;
    private BlockPos3 repairController;
    private Phase afterWalkPhase;
    private Phase afterClosePhase;
    private WalkAndOpenAction activeWalk;
    private TankDecantAction decant;
    private BlockPos3 activeHatchPos;
    private record CatalystMove(Container window, ItemKey key, int inventoryBefore, int busBefore, boolean loading) {}
    private CatalystMove catalystMove;
    private int catalystSyncTicks;
    private int insertedSlot;
    private boolean revisitedForSolids;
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
    private int previousDrainSync;

    private boolean loggedInputBus;
    private int circuitAttempts;
    private int circuitSettle;
    private int circuitReopenRetries;
    private int busSyncWait;
    private record PendingBusLoad(Container window, ItemKey key, ItemStack sample, int requested, int before) {}
    private PendingBusLoad pendingBusLoad;
    private int busSettleTicks;
    private final BusLoadProgress busLoads = new BusLoadProgress();
    private int collectSettleTicks;
    private int groupPickupBefore = -1;
    private int groupPickupWait;
    private int groupPickupMisses;
    private int initialTargetCount = -1;
    /** [FIX-035]：本次访问中作为多方块输入投入总线/输入仓的、与主产物等价的目标单位数（修正净产出基准）。 */
    private int targetUnitsLoadedAsInputThisVisit;
    private int visitCollected;
    private boolean loadedAnythingThisVisit;
    /** [FIX-047]：本次访问期间是否已启动过输出总线/输出仓的产物收取流程（确保补料结束后必走一次收货与排副产）。 */
    private boolean outputCollectionStartedThisVisit;
    private int totalWaitTicks;
    private int pollCooldown;
    private int ticksSinceProgress;

    private FluidSlotSyncHandler pendingFluidTank;
    private boolean pendingFluidBatch;
    private int pendingFluidBurstClicks = 1;
    private int fluidStepDelay;
    private int fluidCursorWait;
    private Map.Entry<ItemKey, Integer> pendingFluidInputEntry;
    private String pendingFluidInputName;
    private int pendingFluidInvBefore;
    private int pendingPourSentMb;
    private int pourSyncTicks;
    private long lastPourCursorMb;
    /** [FIX-060]：多方块流体输入仓倾倒前玩家背包（含光标）持有的固体主产物总件数，用于核算倾倒消耗的同目标满单元。 */
    private int pendingFluidTargetSolidBefore = -1;
    private FluidSlotSyncHandler pendingDrainTank;
    private String pendingDrainFluidName;
    private int pendingDrainBeforeMb;
    /** [FIX-047]：点击输出仓抽液前玩家背包（含光标）持有的该流体总毫桶数，用于抵御机器并发产出造成的仓内液位不降反升假象。 */
    private int pendingDrainInvBefore;
    private int drainZeroAttempts;
    private boolean sawOutputFluidWaitingForCells;
    /** [FIX-029]：本次多方块访问期间是否成功从任意输出仓抽出过流体。 */
    private boolean drainedAnyFluidThisVisit;
    private final Map<String, Integer> drainedMb = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private int outputShiftAttempts;
    /** [FIX-065]：多方块输出总线按具体输出槽编号独立追踪 Shift 点击次数，防止跨槽误触发整叠精确搬移。 */
    private int lastOutputShiftSlotNumber = -1;
    private boolean loggedOutputBus;
    private boolean byproductUnblockPass;
    private int fullByproductHatchIdx = -1;
    private int fullByproductHatchMb;
    private boolean hatchFullThisPass;
    private int hatchCleanAttempts;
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
        this.activeOutputHatches = station.outputHatches;
        for (Map.Entry<ItemKey, Integer> e : run.remainingFluidsToLoad.entrySet()) {
            if (e.getValue() > 0) {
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

    private WorldStation portOwner(BlockPos3 p) {
        return run.parallel == null ? station : run.parallel.owner(p);
    }

    public WorldStation getStation() {
        return station;
    }

    private boolean occupiedBeforeLoad;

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
        return live;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (decant != null) {
            Status result = decant.tick(mc);
            if (result == Status.FAILED) failureReason = decant.getFailureReason();
            if (result != Status.DONE) return result;
            decant = null;
            startWalkTo(activeHatchPos, station.displayName + " Input Hatch", Phase.IN_INPUT_HATCH);
            return Status.RUNNING;
        }
        if (station != null && !StorageAccessConfig.get().canOperateDirectly(station)) {
            failureReason = "工作站受保护，已停止交互 @" + station.pos;
            return Status.FAILED;
        }
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }

        if (!GtMachineInspector.bindingLive(mc.theWorld, station.pos)
                || (run.parallel != null && run.parallel.members.stream().anyMatch(member ->
                !GtMachineInspector.bindingLive(mc.theWorld, member.pos)
                || !com.rtsforeman.legacy.world.StorageAccessConfig.get().isPublicStationPermitted(member, playerFeet(mc))))) {
            failureReason = "手动绑定的控制器或仓室未加载或已更换，请检查工作区 @" + station.pos;
            return Status.FAILED;
        }
        if (!run.outputBoxesChecked) {
            if (!run.loadedOnce) {
                var members = run.parallel == null ? java.util.List.of(station) : run.parallel.members;
                long since = System.nanoTime() - 5_000_000_000L;
                for (var member : members) {
                    if (Boolean.FALSE.equals(GtMachineInspector.confirmedStructure(mc.theWorld, member.pos, since))) {
                        failureReason = "控制器报告结构未成型，未投料 @" + member.pos;
                        return Status.FAILED;
                    }
                }
            }
            if (!run.loadedOnce && run.isWorkingInWorld(mc)) {
                occupiedBeforeLoad = true;
                failureReason = "机器仍在加工，暂缓清理输出总线 @" + station.pos;
                return Status.FAILED;
            }
            Status status = adjacentOutput.prepare(mc, run);
            if (status == Status.FAILED) failureReason = adjacentOutput.failure;
            if (status != Status.DONE) return status;
        }
        boolean firstLoad = mode == Mode.LOAD_ONLY && pendingBusLoad == null && catalystMove == null
                && !loadedAnythingThisVisit && !run.loadedOnce
                && com.rtsforeman.legacy.RtsConfig.avoidBusyMachines;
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
                    var outlets = run.parallel == null ? station.outputHatches : run.parallel.outputs;
                    if (previousFluidHatch < outlets.size()) {
                        previousFluidWindow = null;
                        previousFluidWait = 0;
                        startWalkTo(outlets.get(previousFluidHatch), "检查原有产液", Phase.CHECK_OLD_FLUID);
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
                        controllerWait = 0;
                        controllerSince = System.nanoTime();
                        startWalkTo(members.get(verifiedControllers).pos, "核对结构、维护与开机状态", Phase.VERIFY_CONTROLLER);
                        return Status.RUNNING;
                    }
                }
                run.checkingOldOutputs = false;
                initialTargetCount = countTargetInPlayerInv(mc);
                // 初始化多方块本次访问的同目标输入消耗偏移基准（FIX-035）
                targetUnitsLoadedAsInputThisVisit = 0;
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

            case VERIFY_CONTROLLER: {
                Container window = HeadlessContainerHelper.getOpenServerContainer(mc);
                var member = run.parallel == null ? station : run.parallel.members.get(verifiedControllers);
                if (window == null || !IdleOutputCleanup.matchesWindow(mc, window, member.pos)) {
                    failureReason = "控制器窗口不匹配，未投料 @" + member.pos;
                    return Status.FAILED;
                }
                Integer errors = GtMachineInspector.controllerErrors(mc.theWorld, member.pos, controllerSince);
                if (++controllerWait < 8 || (errors == null && controllerWait < 80)) return Status.RUNNING;
                if (errors == null || (errors & com.rtsforeman.legacy.world.ControllerStatus.STRUCTURE_ERROR) != 0) {
                    failureReason = (errors == null ? "控制器状态未同步" : "多方块结构未成型") + "，未投料 @" + member.pos;
                    return Status.FAILED;
                }
                if (window instanceof com.cleanroommc.modularui.screen.ModularContainer gui) {
                    var panel = gui.getSyncManager().getMainPSM();
                    var power = panel == null ? null : panel.findSyncHandlerNullable("powerSwitch",
                            com.cleanroommc.modularui.value.sync.BooleanSyncValue.class);
                    if (power != null && !power.getBoolValue()) {
                        if (controllerWait < 25) return Status.RUNNING;
                        failureReason = "控制器已关机，请先开启机器 @" + member.pos;
                        return Status.FAILED;
                    }
                }
                if (!GtMachineInspector.controllerRecipeReady(mc.theWorld, member.pos, stage.recipe)) {
                    if (controllerWait < 40) return Status.RUNNING;
                    failureReason = stage.recipe.isTreeFarm()
                            ? "树场控制器需要预先放入能产出 " + stage.recipe.primaryOutput.displayName + " 的树苗 @" + member.pos
                            : "无法确认配方所需的控制器烙印或培养皿，请预先配置 @" + member.pos;
                    return Status.FAILED;
                }
                if ((errors & com.rtsforeman.legacy.world.ControllerStatus.MAINTENANCE_ERRORS) != 0) {
                    BlockPos3 hatch = member.getMaintenanceHatchPos();
                    if (maintenanceAttempted || hatch == null || findDuctTapeOrToolboxSlot(mc) < 0
                            || !GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, member.pos, hatch)) {
                        failureReason = "控制器报告维护故障，未投料 @" + member.pos + " (errorID=" + errors + ")";
                        return Status.FAILED;
                    }
                    repairController = member.pos;
                    activeHatchPos = hatch;
                    maintenanceAttempted = true;
                    maintAttempts = maintWaitTicks = 0;
                    maintPathStarted = false;
                    closeAndThen(Phase.REPAIR_MAINTENANCE_WALK);
                    return Status.RUNNING;
                }
                verifiedControllers++;
                maintenanceAttempted = false;
                closeAndThen(Phase.INIT);
                return Status.RUNNING;
            }

            case CHECK_OLD_FLUID: {
                return checkPreviousFluid(mc);
            }

            case REPAIR_MAINTENANCE_WALK: {
                BlockPos3 maintPos = activeHatchPos;
                if (maintPos == null || !GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, repairController, maintPos)) {
                    NavigationEngine.get().cancel();
                    phase = Phase.INIT;
                    return Status.RUNNING;
                }
                if (isWithinMaintenanceReach(mc, maintPos)) {
                    NavigationEngine.get().cancel();
                    phase = Phase.REPAIR_MAINTENANCE_CLICK;
                    maintWaitTicks = 0;
                    return Status.RUNNING;
                }
                if (!maintPathStarted) {
                    maintPathStarted = true;
                    HeadlessContainerHelper.closeServerContainerSafely(mc);
                    NavigationEngine.get().setGoalAndPath(
                            Goals.near(maintPos.x, maintPos.y, maintPos.z, 2));
                    return Status.RUNNING;
                }
                NavigationEngine.State st = NavigationEngine.get().getState();
                if (st == NavigationEngine.State.ARRIVED
                        || st == NavigationEngine.State.IDLE
                        || st == NavigationEngine.State.FAILED) {
                    if (isWithinMaintenanceReach(mc, maintPos)) {
                        phase = Phase.REPAIR_MAINTENANCE_CLICK;
                        maintWaitTicks = 0;
                        return Status.RUNNING;
                    }
                    GtnhRtsMod.LOG.warn("[Multiblock] Could not reach Maintenance Hatch @{}; rechecking controller", maintPos);
                    phase = Phase.INIT;
                    return Status.RUNNING;
                }
                return Status.RUNNING;
            }

            case REPAIR_MAINTENANCE_CLICK: {
                BlockPos3 maintPos = activeHatchPos;
                if (maintPos == null || !GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, repairController, maintPos)) {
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
                com.rtsforeman.legacy.navigation.api.Rotation rot = com.rtsforeman.legacy.navigation.api.Rotation.lookAt(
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
                com.rtsforeman.legacy.navigation.api.Rotation rot = com.rtsforeman.legacy.navigation.api.Rotation.lookAt(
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
                    failureReason = activeWalk.getFailureReason();
                    return Status.FAILED;
                }
                if (st == Status.DONE) {
                    loggedInputBus = false;
                    loggedOutputBus = false;
                    circuitAttempts = 0;
                    circuitSettle = 0;
                    busSyncWait = 0;
                    collectSettleTicks = 0;
                    hatchCleanAttempts = 0;
                    drainZeroAttempts = 0;
                    outputShiftAttempts = 0;
                    phase = afterWalkPhase;
                }
                return Status.RUNNING;
            }

            case IN_INPUT_BUS: {
                if (catalystMove != null && catalystMove.window() != HeadlessContainerHelper.getOpenServerContainer(mc)) {
                    return catalystFailure(catalystMove.key());
                }
                if (pendingBusLoad != null && pendingBusLoad.window() != HeadlessContainerHelper.getOpenServerContainer(mc)) {
                    failureReason = "Input Bus GUI closed during loading @" + activeHatchPos;
                    return Status.FAILED;
                }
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
                Container open = mc.thePlayer.openContainer;
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (pendingBusLoad != null) {
                    if (busSettleTicks-- > 0) return Status.RUNNING;
                    if (!confirmBusLoad(mc)) {
                        closeAndThen(Phase.DONE_OR_FAIL);
                        return Status.RUNNING;
                    }
                }
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (!IdleOutputCleanup.matchesWindow(mc, open, activeHatchPos)
                        || !GtMachineInspector.liveItemBus(mc.theWorld, portOwner(activeHatchPos), activeHatchPos, true)) return changedBus();
                if (catalystMove != null) return confirmCatalyst(mc, slots);
                if (stage.recipe.isTreeFarm()) {
                    if (!run.catalystsLoaded.isEmpty()) {
                        // Keep the bus open. Remove the tool as soon as processing starts, or after
                        // 40 ticks even if the active bit was never synced (normal cycle = 100 ticks).
                        if (!run.isWorkingInWorld(mc) && ++treeToolWait < 40) return Status.RUNNING;
                        phase = Phase.IN_RETRIEVE_CATALYSTS;
                        return Status.RUNNING;
                    }
                    if (++busSyncWait < 8) return Status.RUNNING;
                    if (slots.machineInputSlots.stream().anyMatch(s -> s != slots.circuitSlot && s.getHasStack())
                            || run.isWorkingInWorld(mc) || run.catalystsToLoad.size() != 1) {
                        failureReason = "树场输入总线非空或正在运行，已停止放入工具 @" + activeHatchPos;
                        return Status.FAILED;
                    }
                }
                if (firstLoad && slots.machineInputSlots.stream().anyMatch(s -> s != slots.circuitSlot && s.getHasStack()
                        && !requiredInput(s.getStack()))) {
                    // 刚打开的总线有时先显示上次缓存。同步期间只等，不投料也不移动现有物品。
                    if (!loggedInputBus && ++busSyncWait < 12) return Status.RUNNING;
                    occupiedBeforeLoad = true;
                    failureReason = "Input bus occupied before loading @" + activeHatchPos;
                    return Status.FAILED;
                }
                if (!loggedInputBus) {
                    busSyncWait = 0;
                    loggedInputBus = true;
                    GtnhRtsMod.LOG.info("[Multiblock] Opened Input Bus@{} container={} inputs={} playerSlots={} hasGhost={} curCircuit={} reqCircuit={}",
                            activeHatchPos, open.getClass().getSimpleName(),
                            slots.machineInputSlots.size(), slots.playerSlots.size(),
                            GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot),
                            GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot), stage.recipe.requiredCircuit);
                }

                // 1. 在输入总线上配置虚拟编程电路，并等待服务端回包确认同步生效！
                if (!stage.recipe.isTreeFarm() && GtCircuitHelper.hasGhostCircuit(open, slots.circuitSlot)) {
                    int req = stage.recipe.requiredCircuit <= 0 ? -1 : stage.recipe.requiredCircuit;
                    int cur = GtCircuitHelper.readCurrentCircuit(open, te, slots.circuitSlot);
                    if (cur != req) {
                        if (circuitSettle > 0) {
                            circuitSettle--;
                            return Status.RUNNING;
                        }
                        if (circuitAttempts < 5) {
                            circuitAttempts++;
                            if (GtCircuitHelper.trySetCircuit(open, slots.circuitSlot, req)) {
                                circuitSettle = 8;
                                return Status.RUNNING;
                            }
                        }
                        if (circuitReopenRetries < 2) {
                            circuitReopenRetries++;
                            circuitAttempts = 0;
                            circuitSettle = 0;
                            GtnhRtsMod.LOG.warn("[Multiblock] Circuit #{} not confirmed on Input Bus@{} (reopen retry {}/2) — closing & reopening",
                                    req, activeHatchPos, circuitReopenRetries);
                            HeadlessContainerHelper.closeServerContainerSafely(mc);
                            startWalkTo(activeHatchPos, station.displayName + " Input Bus",
                                    Phase.IN_INPUT_BUS, nextInputBusHint(inputBusIdx));
                            return Status.RUNNING;
                        }
                    } else if (circuitAttempts > 0) {
                        GtnhRtsMod.LOG.info("[Multiblock] Server confirmed ghost circuit #{} on Input Bus@{}",
                                cur, activeHatchPos);
                    }
                }

                // 1b. 在装入本轮新配方物料前，先清理该输入总线中残留的任何冲突旧物品！
                if (!com.rtsforeman.legacy.RtsConfig.avoidBusyMachines && mode != Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit) {
                    Slot residualBus = MachineCleanupHelper.findConflictingInputSlot(
                            slots.machineInputSlots, stage.consumedInputs, stage.requiredTools, slots.circuitSlot);
                    if (residualBus != null && stage.recipe.usesReusableInputs())
                        return inputBlocked("输入总线已占用");
                    if (residualBus != null && MachineCleanupHelper.canPlayerReceive(slots, residualBus.getStack())) {
                        GtnhRtsMod.LOG.info("[Multiblock] Clearing leftover item {}x {} from Input Bus@{} before next craft",
                                residualBus.getStack().stackSize, residualBus.getStack().getDisplayName(), activeHatchPos);
                        clicker.enqueueShiftClick(open, residualBus.slotNumber);
                        return Status.RUNNING;
                    }
                }

                // 2. 放入非消耗催化剂 / 模具
                if (stage.recipe.usesReusableInputs()) {
                    // 合并所有输入总线的实物，先排除已安装的份数，再决定是否需要拿取。
                    var present = StationRegistry.readMachineInputs(mc.theWorld, station);
                    for (ItemKey key : stage.requiredTools) {
                        int needed = java.util.Collections.frequency(stage.requiredTools, key);
                        int have = Math.max(present.getOrDefault(key, 0), matchingSlots(slots, key));
                        int pending = java.util.Collections.frequency(run.catalystsToLoad, key);
                        if (have < needed - pending) return inputBlocked("机内材料已变化 " + key.displayName);
                        while (pending > needed - have && pending > 0) {
                            run.catalystsToLoad.remove(key);
                            pending--;
                        }
                    }
                }
                for (ItemKey cat : new ArrayList<>(run.catalystsToLoad)) {
                    Slot src = findMatchingPlayerSlot(slots, cat);
                    Slot dst = null;
                    if (src != null) for (Slot s : slots.machineInputSlots) {
                        if (s != slots.circuitSlot && !s.getHasStack() && s.isItemValid(src.getStack())) {
                            dst = s;
                            break;
                        }
                    }
                    if (stage.recipe.isTreeFarm() && (src == null || dst == null
                            || com.rtsforeman.legacy.navigation.world.ToolSet1710.isUnusableForCrafting(src.getStack())
                            || !dst.isItemValid(src.getStack()))) {
                        failureReason = "树场工具不可用或输入总线拒收 " + cat.displayName + " @" + activeHatchPos;
                        return Status.FAILED;
                    }
                    if (src != null && dst != null) {
                        insertedSlot = dst.slotNumber;
                        beginCatalystMove(mc, open, slots, cat, true);
                        clicker.enqueueMoveExact(open, src, dst, 1);
                        return Status.RUNNING;
                    }
                }

                if (!run.catalystsToLoad.isEmpty()) {
                    if (inputBusIdx + 1 < activeInputBuses.size()) {
                        inputBusIdx++;
                        closeAndThen(Phase.IN_INPUT_BUS);
                        return Status.RUNNING;
                    }
                    return inputBlocked("缺少非消耗材料或输入总线拒收 " + run.catalystsToLoad.get(0).displayName);
                }

                // 找到可用模具槽时可能已越过能接收原料的前几个总线。
                if (inputBusIdx > 0 && stage.recipe.usesReusableInputs() && !revisitedForSolids
                        && countPositive(run.remainingItemsToLoad) > 0) {
                    revisitedForSolids = true;
                    inputBusIdx = 0;
                    closeAndThen(Phase.IN_INPUT_BUS);
                    return Status.RUNNING;
                }
                // 3. 放入固体消耗性输入原料
                for (Map.Entry<ItemKey, Integer> entry : run.remainingItemsToLoad.entrySet()) {
                    int need = entry.getValue();
                    if (run.parallel != null) need = run.parallel.limit(activeHatchPos, entry.getKey(), need);
                    if (need <= 0) continue;
                    ItemKey key = entry.getKey();
                    // 跳过本趟流式装填中手头已耗尽的原料键，继续装填其余可用固体输入（FIX-034）
                    if (exhaustedSolidInputsThisVisit.contains(key)) continue;
                    Slot src = findMatchingPlayerSlot(slots, key);
                    if (src == null || src.getStack() == null) {
                        int mainInvCount = countInPlayerMainInv(mc, key);
                        if (mainInvCount > 0 && busSyncWait < 20) {
                            busSyncWait++;
                            return Status.RUNNING;
                        }
                        // [FIX-034]：流式多波次投料下，若该固体已至少装入 1 批或本次已有装填进展，先跳过该项继续装填其余固体并在下波补投
                        int initialSolidNeed = stage.consumedInputs.getOrDefault(key, need);
                        int singleBatchSolid = Math.max(1, initialSolidNeed / Math.max(1, stage.batches));
                        boolean loadedAtLeastOneBatch = (initialSolidNeed - entry.getValue()) >= singleBatchSolid;
                        if (mode == Mode.COLLECT_OR_TOPUP
                                || (mode == Mode.LOAD_ONLY && (loadedAnythingThisVisit || loadedAtLeastOneBatch))) {
                            busSyncWait = 0;
                            exhaustedSolidInputsThisVisit.add(key);
                            continue;
                        }
                        failureReason = "Missing input in inventory for multiblock: " + need + "x " + key.displayName
                                + " (mainInv=" + mainInvCount + ", playerSlots=" + slots.playerSlots.size() + ")";
                        closeAndThen(Phase.DONE_OR_FAIL);
                        return Status.RUNNING;
                    }
                    Slot dst = findFreeInputBusSlot(slots.machineInputSlots, key, countOtherUnloadedBusTypes(slots.machineInputSlots, key));
                    if (dst == null) {
                        continue; // 当前输入总线对该物品已装满；继续尝试装入配方所需的其他不同输入原料！
                    }
                    int space = dst.getHasStack()
                            ? (dst.getStack().getMaxStackSize() - dst.getStack().stackSize)
                            : src.getStack().getMaxStackSize();
                    int move = Math.min(need, Math.min(src.getStack().stackSize, Math.max(1, space)));
                    String mismatch = run.smeltingMismatch(src.getStack());
                    if (mismatch != null) {
                        failureReason = mismatch;
                        closeAndThen(Phase.DONE_OR_FAIL);
                        return Status.RUNNING;
                    }
                    GtnhRtsMod.LOG.info("[Multiblock] Loading {}x {} into Input Bus@{} (slot {} -> {})",
                            move, key.displayName, activeHatchPos, src.slotNumber, dst.slotNumber);
                    // FIX-035：累加投入输入总线的固体栈中所含的与主产物等价的目标单位数
                    pendingBusLoad = new PendingBusLoad(open, key, src.getStack().copy(), move,
                            ProductionInventory.countSolidIncludingCursor(mc, key));
                    busSettleTicks = 3;
                    clicker.enqueueMoveExact(open, src, dst, move);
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
                if (!GtMachineInspector.liveFluidHatch(mc.theWorld, portOwner(activeHatchPos), activeHatchPos, true)) {
                    failureReason = "流体仓或控制器已变化，请重新扫描 @" + activeHatchPos;
                    return Status.FAILED;
                }
                Container open = mc.thePlayer.openContainer;
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (stage.recipe.usesReusableInputs()) {
                    var live = StationRegistry.readMachineInputs(mc.theWorld, station);
                    for (ItemKey key : stage.requiredTools)
                        if (live.getOrDefault(key, 0) < java.util.Collections.frequency(stage.requiredTools, key))
                            return inputBlocked("无法确认非消耗材料 " + key.displayName);
                }
                Map.Entry<ItemKey, Integer> req = fluidLoadQueue.get(fluidLoadIdx);
                ItemKey fluidKey = req.getKey();
                int needMb = req.getValue();
                if (run.parallel != null) {
                    needMb = run.parallel.limit(activeHatchPos, fluidKey, needMb);
                    if (needMb == 0 && req.getValue() > 0) hatchFullThisPass = true;
                }

                // 仅当该流体输入仓内已无任何同种槽位或空闲槽位时，才排空冲突的残留流体
                // （完整保留四重 / 九重多流体输入仓 MTEHatchMultiInput 内合法共存的其他流体！）
                // 且严禁排空 fluidLoadQueue 中后续待注入条目正好需要的流体！
                if (needMb > 0 && hatchCleanAttempts < 4 && drainZeroAttempts < 3
                        && FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName()) == null) {
                    boolean blockedByQueuedFluid = false;
                    for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
                        FluidStack cur = fh.getValue();
                        if (cur != null && cur.getFluid() != null && cur.amount > 0
                                && !cur.getFluid().getName().equalsIgnoreCase(fluidKey.getFluidName())) {
                            if (com.rtsforeman.legacy.RtsConfig.avoidBusyMachines || isFluidNeededByQueue(cur.getFluid().getName())) {
                                blockedByQueuedFluid = true;
                                continue;
                            }
                            FluidGuiHelper.DrainFit emptyCell = FluidGuiHelper.findDrainContainer(
                                    slots, cur, buildLiveReservedSolidItems());
                            if (emptyCell != null) {
                                hatchCleanAttempts++;
                                beginFluidDrainClick(mc, open, emptyCell, fh, cur, cur.amount);
                                return Status.RUNNING;
                            }
                        }
                    }
                    if (blockedByQueuedFluid) {
                        hatchFullThisPass = true;
                    }
                }

                if (needMb > 0 && !hatchFullThisPass) {
                    FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName());
                    if (tank == null) {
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
                            req.setValue(req.getValue() - used);
                            if (run.parallel != null) run.parallel.accepted(activeHatchPos, fluidKey, used);
                            needMb -= used;
                            if (needMb == 0 && req.getValue() > 0) hatchFullThisPass = true;
                        }
                        if (needMb > 0 && tank.getFluidTank() != null
                                && tank.getFluidTank().getFluidAmount() >= tank.getFluidTank().getCapacity()) {
                            hatchFullThisPass = true;
                        }
                    }
                }
                if (needMb > 0 && !hatchFullThisPass) {
                    FluidSlotSyncHandler tank = FluidGuiHelper.findInputTankFor(open, fluidKey.getFluidName());
                    FluidGuiHelper.SelectedFluidSlot selectedCell = FluidGuiHelper.selectPlayerSlotWithFluid(
                            slots, fluidKey.getFluidName(), needMb, buildLiveReservedSolidItems(), run, tank);
                    Slot cellSlot = selectedCell != null ? selectedCell.slot : null;
                    if (cellSlot == null || cellSlot.getStack() == null) {
                        if (FluidGuiHelper.onlyOversized(slots, fluidKey.getFluidName(), needMb, tank)) {
                            decant = TankDecantAction.select(mc, fluidKey.getFluidName(), needMb,
                                    buildLiveReservedSolidItems(), activeHatchPos);
                            if (decant != null) return Status.RUNNING;
                            failureReason = "输入仓 @" + activeHatchPos + " 无法定量注入 " + fluidKey.displayName
                                    + "，请提供不超过 " + needMb + " L 的分装容器";
                            closeAndThen(Phase.DONE_OR_FAIL);
                            return Status.RUNNING;
                        }
                        // [FIX-034]：支持不可堆叠流体桶的多波次流式补液；若补料访问零装填则标记流体仓已满以便拉长下次重访间隔
                        int initialFluidNeed = stage.consumedInputs.getOrDefault(fluidKey, needMb);
                        int singleBatchFluid = Math.max(1, initialFluidNeed / Math.max(1, stage.batches));
                        boolean pouredAtLeastOneBatch = (initialFluidNeed - req.getValue()) >= singleBatchFluid;
                        if (mode == Mode.COLLECT_OR_TOPUP
                                || (mode == Mode.LOAD_ONLY && (loadedAnythingThisVisit || pouredAtLeastOneBatch))) {
                            if (mode == Mode.COLLECT_OR_TOPUP && !loadedAnythingThisVisit) {
                                run.lastFluidLoadStoppedByTankFull = true;
                            }
                        } else {
                            failureReason = "Missing fluid for multiblock: " + needMb + "L " + fluidKey.displayName;
                            closeAndThen(Phase.DONE_OR_FAIL);
                            return Status.RUNNING;
                        }
                    } else {
                        FluidStack fs = ItemKeyAdapter.getContainedFluid(cellSlot.getStack());
                        int cellMb = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                        int stackCount = cellSlot.getStack().stackSize;
                        // FIX-040：若该槽位内混有受实体预留保护的满单元份额，严格禁用整叠 batchAll 并截断连续点击上限
                        int[] clickPlan = ProductionJob.FluidContainerReservationPolicy.computePourClickPlan(
                                stackCount, selectedCell.maxPourableCount, cellMb, needMb);
                        boolean batchAll = clickPlan[0] != 0;
                        int burstClicks = Math.max(1, clickPlan[1]);
                        int estMb = batchAll ? cellMb * stackCount : cellMb * burstClicks;
                        GtnhRtsMod.LOG.info("[Multiblock] Pouring up to {}L {} into Input Hatch@{} (need {}L, batch={}, burst={})",
                                estMb, fluidKey.displayName, activeHatchPos, needMb, batchAll, burstClicks);
                        pendingFluidInputEntry = req;
                        pendingFluidInputName = fluidKey.getFluidName();
                        pendingFluidInvBefore = countFluidInPlayerIncludingCursor(mc, pendingFluidInputName);
                        pendingFluidTargetSolidBefore = (stage.recipe.primaryOutput != null && !stage.recipe.primaryOutput.isFluid())
                                ? countSolidTargetIncludingCursor(mc)
                                : -1;
                        beginFluidSlotClick(open, cellSlot, tank, batchAll, burstClicks);
                        loadedAnythingThisVisit = true;
                        return Status.RUNNING;
                    }
                }
                boolean overflowedToNextHatch = hatchFullThisPass && req.getValue() > 0
                        && fluidHatchOverflowOffset + 1 < activeInputHatches.size();
                if (hatchFullThisPass && !overflowedToNextHatch && req.getValue() > 0) {
                    run.lastFluidLoadStoppedByTankFull = true;
                }
                hatchFullThisPass = false;
                if (overflowedToNextHatch) {
                    fluidHatchOverflowOffset++;
                    GtnhRtsMod.LOG.info("[Multiblock] Input Hatch@{} full for {} (remaining {}L) -> overflowing to hatch offset {}",
                            activeHatchPos, fluidKey.displayName, req.getValue(), fluidHatchOverflowOffset);
                    closeAndThen(Phase.IN_INPUT_HATCH);
                    return Status.RUNNING;
                }

                fluidLoadIdx++;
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

            case WAIT_PROCESSING: {
                if (!run.isComplete()) updateCollectedDelta(mc);
                if (run.isComplete()) {
                    if (run.outputBlockedByInventory) return Status.DONE;
                    if (!finalByproductCheck && stage.recipe.primaryOutput.isFluid() && !outputBuses().isEmpty()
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
                        BlockPos3 catBus = run.firstInsertedBus();
                        if (catBus == null || !station.inputBuses.contains(catBus)) return catalystFailure(cat);
                        BlockPos3 reclaimHint = populateReclaimHatchQueue(mc) ? reclaimHatchQueue.get(0) : null;
                        startWalkTo(catBus, station.displayName + " Input Bus", Phase.IN_RETRIEVE_CATALYSTS, reclaimHint);
                        return Status.RUNNING;
                    }
                    if (beginResidualInputHatchReclaim(mc)) {
                        return Status.RUNNING;
                    }
                    return Status.DONE;
                }

                boolean active = run.isWorkingInWorld(mc);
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
                    // [FIX-029]：多方块已停机且输出仓有流体待排但连续缺乏空单元时，受限重试超限后快速报错触发自动重规划补做空单元
                    if (run.requestNextTreeCycle()) return Status.DONE;
                    if (sawOutputFluidWaitingForCells && !active && visitCollected == 0
                            && !loadedAnythingThisVisit && !drainedAnyFluidThisVisit) {
                        run.waitingForCellsVisits++;
                        if (MachineProcessAction.OutputFluidWaitPolicy.shouldFailWaitingForEmptyCells(
                                true, false, 0, false, false, run.waitingForCellsVisits)) {
                            failureReason = station.displayName + " Output Hatch blocked/full ("
                                    + (run.waitingOutputFluidName != null && !run.waitingOutputFluidName.isEmpty()
                                            ? run.waitingOutputFluidName : "fluid")
                                    + ") and no empty Fluid Cells available";
                            return Status.FAILED;
                        }
                    }
                    if (visitCollected > 0 || loadedAnythingThisVisit || drainedAnyFluidThisVisit) {
                        if (!run.isComplete()
                                && ActiveMachineRun.ChancedRunPolicy.shouldResetPollSawActive(
                                        run.hasRemainingInputsToLoad(), false, active)) {
                            run.sawActive = false;
                        }
                        run.emptyCollectVisits = 0;
                        return Status.DONE;
                    }
                    if (active || sawOutputFluidWaitingForCells) {
                        run.emptyCollectVisits = 0;
                        return Status.DONE;
                    }
                    run.emptyCollectVisits++;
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
                    if (run.emptyCollectVisits >= 5) {
                    if (stage.recipe.hasChancedInputs()) {
                        failureReason = station.displayName + " 未收齐产物，请核对概率消耗的原料 " + stage.recipe.inputs
                                + " (" + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
                        return Status.FAILED;
                    }
                        failureReason = station.displayName + " stalled (" + run.collectedOutput + "/"
                                + stage.expectedOutputCount + ", check energy/maintenance/coils/hatches)";
                        return Status.FAILED;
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

                int dynamicWaitLimit = Math.max(RtsConfig.machineWaitTimeoutTicks * 2,
                        stage.recipe.durationTicks * Math.max(1, stage.batches) + 2400);
                if (totalWaitTicks > dynamicWaitLimit) {
                    failureReason = "Timed out waiting for multiblock " + station.displayName + " ("
                            + run.collectedOutput + "/" + stage.expectedOutputCount + ")";
                    return Status.FAILED;
                }
                if (ticksSinceProgress > RtsConfig.machineStallTimeoutTicks * 2) {
                    failureReason = run.inaccessibleOutputBox != null ? AdjacentOutput.denied(run.inaccessibleOutputBox)
                            : station.displayName + " stalled (check energy/maintenance/coils/hatches)";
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
                Container open = mc.thePlayer.openContainer;
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                WorldStation owner = portOwner(activeHatchPos);
                if (owner == null || !IdleOutputCleanup.matchesWindow(mc, open, activeHatchPos)
                        || !GtMachineInspector.liveItemBus(mc.theWorld, owner, activeHatchPos, false)) return changedBus();
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, owner, te);
                if (!loggedOutputBus) {
                    if (++busSyncWait < 5 || (busSyncWait < 12 && slots.machineOutputSlots.stream().noneMatch(Slot::getHasStack)))
                        return Status.RUNNING;
                    if (slots.machineOutputSlots.isEmpty()) return changedBus();
                    loggedOutputBus = true;
                    int nonEmptyOut = 0;
                    for (Slot os : slots.machineOutputSlots) if (os.getHasStack()) nonEmptyOut++;
                    GtnhRtsMod.LOG.info("[Multiblock] Opened Output Bus@{} outputs={} (nonEmpty={}) playerSlots={}",
                            activeHatchPos, slots.machineOutputSlots.size(), nonEmptyOut, slots.playerSlots.size());
                }
                if (groupPickupBefore >= 0) {
                    if (++groupPickupWait < 4) return Status.RUNNING;
                    updateCollectedDelta(mc);
                    if (run.collectedOutput <= groupPickupBefore) {
                        if (groupPickupWait < 15) return Status.RUNNING;
                        if (++groupPickupMisses >= 3) {
                            failureReason = "未确认从共用输出总线取出成品 @" + activeHatchPos;
                            return Status.FAILED;
                        }
                    } else {
                        groupPickupMisses = 0;
                    }
                    groupPickupBefore = -1;
                }
                if (stage.recipe.primaryOutput.isFluid()) {
                    Status extra = adjacentOutput.handleByproducts(mc, run, activeHatchPos, open, slots,
                            slots.machineOutputSlots, clicker, false, true);
                    if (extra == Status.FAILED) failureReason = adjacentOutput.failure;
                    if (extra != Status.DONE) return extra;
                    if (run.outputBlockedByInventory) {
                        closeAndThen(Phase.WAIT_PROCESSING);
                        return Status.RUNNING;
                    }
                } else for (Slot outSlot : slots.machineOutputSlots) {
                    if (run.parallel != null && run.isComplete()) break;
                    if (outSlot.getHasStack()) {
                        ItemStack outSt = outSlot.getStack();
                        if (run.parallel != null && !ItemKeyAdapter.stackMatches(outSt, stage.recipe.primaryOutput)) continue;
                        if (!outSlot.canTakeStack(mc.thePlayer)
                                || !com.rtsforeman.legacy.production.execution.HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, outSt)) {
                            failureReason = "输出物品不可取或需要防热、防寒装备 " + outSt.getDisplayName() + " @" + activeHatchPos;
                            return Status.FAILED;
                        }
                        if (run.parallel != null && !run.canCollectWholeStack(activeHatchPos, outSt.stackSize)) {
                            failureReason = "共用输出总线中的成品超过本批剩余数量，请核对 @" + activeHatchPos;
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
                        if (run.parallel != null) {
                            groupPickupBefore = run.collectedOutput;
                            groupPickupWait = 0;
                        }
                        int nextAttempts = MachineProcessAction.OutputCollectionPolicy.updatePerSlotShiftAttempts(
                                lastOutputShiftSlotNumber, outSlot.slotNumber, outputShiftAttempts);
                        lastOutputShiftSlotNumber = outSlot.slotNumber;
                        if (nextAttempts <= 2) {
                            outputShiftAttempts = nextAttempts;
                            clicker.enqueueShiftClick(open, outSlot.slotNumber);
                        } else {
                            ItemStack dstSt = dst.getStack();
                            int dstCap = Math.min(dst.getSlotStackLimit(), outSt.getMaxStackSize());
                            int safeMove = MachineProcessAction.OutputCollectionPolicy.computeSafeExactMoveAmount(
                                    outSt.stackSize, dstSt != null, dstSt != null ? dstSt.stackSize : 0, dstCap);
                            if (safeMove > 0) {
                                clicker.enqueueMoveExact(open, outSlot, dst, safeMove);
                            } else {
                                clicker.enqueueShiftClick(open, outSlot.slotNumber);
                            }
                            outputShiftAttempts = 0;
                            lastOutputShiftSlotNumber = -1;
                        }
                        collectSettleTicks = 2;
                        ticksSinceProgress = 0;
                        return Status.RUNNING;
                    }
                }
                outputShiftAttempts = 0;
                lastOutputShiftSlotNumber = -1;
                if (collectSettleTicks > 0) {
                    collectSettleTicks--;
                    return Status.RUNNING;
                }
                updateCollectedDelta(mc);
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
                Status status = adjacentOutput.visit(mc, run, () -> updateCollectedDelta(mc));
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
                if (!GtMachineInspector.liveFluidHatch(mc.theWorld, portOwner(activeHatchPos), activeHatchPos, false)) {
                    failureReason = "流体仓或控制器已变化，请重新扫描 @" + activeHatchPos;
                    return Status.FAILED;
                }
                Container open = mc.thePlayer.openContainer;
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                updateCollectedDelta(mc);
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                FluidSlotSyncHandler tank = FluidGuiHelper.findOutputTankWith(open, null);
                String targetFluidName = stage.recipe.primaryOutput.isFluid() ? stage.recipe.primaryOutput.getFluidName() : null;
                int curTankMb = (tank != null && tank.getValue() != null) ? tank.getValue().amount : 0;
                if (MultiblockTopUpCollectPolicy.shouldDrainOutputHatchTank(
                        stage.recipe.primaryOutput.isFluid(), run.isComplete(), byproductUnblockPass, drainZeroAttempts, curTankMb)) {
                    FluidStack curOut = tank.getValue();
                    boolean isTargetFluid = targetFluidName == null
                            || (curOut.getFluid() != null && curOut.getFluid().getName().equalsIgnoreCase(targetFluidName));
                    if (!isTargetFluid && !byproductUnblockPass) {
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
                        FluidGuiHelper.DrainFit emptyCell = FluidGuiHelper.findDrainContainer(
                                slots, curOut, buildLiveReservedSolidItems(), tank, false);
                        if (emptyCell != null) {
                            int remNeedMb;
                            if (byproductUnblockPass) {
                                // [FIX-038 / BUG-038]：将占仓异种流体/满仓副产物完整排空至 0L，彻底解除单流体输出仓的异种流体死锁！
                                remNeedMb = OutputHatchUnblockPolicy.computeUnblockDrainTargetMb(curOut.amount);
                                loadedAnythingThisVisit = true;
                            } else {
                                remNeedMb = stage.recipe.primaryOutput.isFluid()
                                        ? Math.max(0, stage.expectedOutputCount - run.collectedOutput)
                                        : curOut.amount;
                            }
                            beginFluidDrainClick(mc, open, emptyCell, tank, curOut, remNeedMb);
                            collectSettleTicks = 2;
                            ticksSinceProgress = 0;
                            return Status.RUNNING;
                        } else if (MultiblockTopUpCollectPolicy.shouldFlagWaitingForEmptyCellsOnOutputHatch(
                                run.isComplete(), isTargetFluid, byproductUnblockPass)) {
                            if (FluidGuiHelper.countFreePlayerSlots(slots) == 0) {
                                run.outputBlockedByInventory = true;
                                closeAndThen(Phase.WAIT_PROCESSING);
                                return Status.RUNNING;
                            }
                            // 仅当当前工序尚未收齐主产物时，才在缺少空单元时记录待排流体名以触发回收或补做空单元；已完工阶段顺手清理尾液无空单元时直接放行完结（FIX-047）
                            sawOutputFluidWaitingForCells = true;
                            run.waitingOutputFluidName = (curOut.getFluid() != null && curOut.getFluid().getName() != null)
                                    ? curOut.getFluid().getName() : "fluid";
                            GtnhRtsMod.LOG.info("[Multiblock] Output Hatch@{} holds {}L {} (waiting for empty Universal Fluid Cells)",
                                    activeHatchPos, curOut.amount, run.waitingOutputFluidName);
                        }
                    }
                }
                if (collectSettleTicks > 0) {
                    collectSettleTicks--;
                    return Status.RUNNING;
                }
                updateCollectedDelta(mc);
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
                        || !activeHatchPos.equals(run.firstInsertedBus())) {
                    closeAndThen(stage.recipe.isTreeFarm() ? Phase.DONE_OR_FAIL : Phase.WAIT_PROCESSING);
                    return Status.RUNNING;
                }
                ItemKey cat = run.catalystsLoaded.get(0);
                if (open == null || (catalystMove != null && catalystMove.window() != open)) return catalystFailure(cat);
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                if (!GtMachineInspector.liveItemBus(mc.theWorld, station, activeHatchPos, true)) return changedBus();
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (catalystMove != null) return confirmCatalyst(mc, slots);
                for (Slot inSlot : slots.machineInputSlots) {
                    if (!stage.recipe.isTreeFarm() && (run.insertedSlots == null || run.insertedSlots.isEmpty()
                            || inSlot.slotNumber != run.insertedSlots.get(0))) continue;
                    if (inSlot.getHasStack() && ItemKeyAdapter.stackMatches(inSlot.getStack(), cat)) {
                        Slot dest = findFreeSlotForStack(slots.playerSlots, inSlot.getStack());
                        if (dest == null) {
                            run.outputBlockedByInventory = true;
                            closeAndThen(Phase.DONE_OR_FAIL);
                            return Status.RUNNING;
                        }
                        beginCatalystMove(mc, open, slots, cat, false);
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
                if (!GtMachineInspector.liveFluidHatch(mc.theWorld, portOwner(activeHatchPos), activeHatchPos, true)) {
                    failureReason = "流体仓或控制器已变化，请重新扫描 @" + activeHatchPos;
                    return Status.FAILED;
                }
                Container open = mc.thePlayer.openContainer;
                if (advancePendingFluidClick(mc, open)) {
                    return Status.RUNNING;
                }
                if (!clicker.isIdle() || !clicker.ensureCursorEmpty(mc, open)) {
                    clicker.tick(mc);
                    return Status.RUNNING;
                }
                TileEntity te = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
                ContainerSlotAdapter slots = ContainerSlotAdapter.inspect(open, station, te);
                if (hatchCleanAttempts < 3 && drainZeroAttempts < 3) {
                    for (FluidSlotSyncHandler fh : FluidGuiHelper.findFluidHandlers(open)) {
                        FluidStack cur = fh.getValue();
                        if (cur == null || cur.getFluid() == null || cur.amount <= 0 || !fh.canDrainSlot()) continue;
                        String name = cur.getFluid().getName().toLowerCase(java.util.Locale.ROOT);
                        int initial = run.initialHatchFluids.getOrDefault(activeHatchPos, java.util.Collections.emptyMap())
                                .getOrDefault(name, 0);
                        int poured = run.pouredHatchFluids.getOrDefault(activeHatchPos, java.util.Collections.emptyMap())
                                .getOrDefault(name, 0);
                        if (initial == 0 && !ProductionJob.PipedInputFluidPolicy
                                .shouldRetainInputTankFluidOnCleanup(cur.amount, initial, poured)) {
                            FluidGuiHelper.DrainFit emptyCell = FluidGuiHelper.findDrainContainer(
                                    slots, cur, buildLiveReservedSolidItems(), fh, true);
                            if (emptyCell != null) {
                                hatchCleanAttempts++;
                                GtnhRtsMod.LOG.info("[Multiblock] Reclaiming {}L residual {} from Input Hatch@{}",
                                        cur.amount, cur.getFluid().getName(), activeHatchPos);
                                beginFluidDrainClick(mc, open, emptyCell, fh, cur, cur.amount);
                                return Status.RUNNING;
                            }
                        }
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
                phase = afterClosePhase;
                return Status.RUNNING;
            }

            case DONE_OR_FAIL:
                return failureReason.isEmpty() ? Status.DONE : Status.FAILED;
        }
        return Status.RUNNING;
    }

    private Status checkPreviousFluid(Minecraft mc) {
        Container open = HeadlessContainerHelper.getOpenServerContainer(mc);
        var owner = portOwner(activeHatchPos);
        if (run.isWorkingInWorld(mc) || !GtMachineInspector.liveFluidHatch(mc.theWorld, owner, activeHatchPos, false)
                || !IdleOutputCleanup.matchesWindow(mc, open, activeHatchPos)
                || (previousFluidWindow != null && previousFluidWindow != open)) {
            failureReason = "输出仓、窗口或机器运行状态已变化 @" + activeHatchPos;
            return Status.FAILED;
        }
        previousFluidWindow = open;
        if (advancePendingFluidClick(mc, open)) return Status.RUNNING;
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
            // 多仓有可能分装不同流体。非目标液体没有堵住唯一出口时留给原有排堵流程处理。
            if (!target && extraMb == 0 && (owner.outputHatches.size() > 1 || handlers.size() > 1)) continue;
            if (!target && extraMb > 0 && tank.getFluidTank() != null
                    && fluid.amount + extraMb <= tank.getFluidTank().getCapacity()) continue;
            TileEntity tile = mc.theWorld.getTileEntity(activeHatchPos.x, activeHatchPos.y, activeHatchPos.z);
            var slots = ContainerSlotAdapter.inspect(open, owner, tile);
            var fit = FluidGuiHelper.findDrainContainer(slots, fluid, buildLiveReservedSolidItems(), tank, true);
            if (fit == null) {
                adjacentOutput.oldOutputs.needsSpace = FluidGuiHelper.countFreePlayerSlots(slots) == 0;
                failureReason = "收取原有产液需要可用容器 @" + activeHatchPos + "，剩余 " + fluid.amount + " L " + name;
                return Status.FAILED;
            }
            if (!com.rtsforeman.legacy.production.execution.HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, fit.filled())) {
                failureReason = "收取原有产液需要防热或防寒装备 @" + activeHatchPos;
                return Status.FAILED;
            }
            previousDrainSync = 15;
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
        return new BlockPos3(
                (int) Math.floor(mc.thePlayer.posX),
                (int) Math.floor(mc.thePlayer.posY + 0.52D),
                (int) Math.floor(mc.thePlayer.posZ));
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
            } else if (!station.outputHatches.isEmpty()) {
                BlockPos3 oh = station.outputHatches.get(0);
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
        activeOutputHatches = HatchOrderPolicy.orderNearestNeighbor(run.parallel == null ? station.outputHatches : run.parallel.outputs, hatchOrigin);

        if (run.parallel == null && !run.sharedFurnaceBuses.isEmpty()) {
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

    /** 统计玩家主背包及鼠标光标中与当前固体主产物匹配的物品总件数（FIX-060）。 */
    private int countSolidTargetIncludingCursor(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || stage.recipe.primaryOutput == null
                || stage.recipe.primaryOutput.isFluid()) {
            return 0;
        }
        int sum = countTargetInPlayerInv(mc);
        ItemStack cursor = mc.thePlayer.inventory != null ? mc.thePlayer.inventory.getItemStack() : null;
        if (cursor != null && cursor.stackSize > 0 && ItemKeyAdapter.stackMatches(cursor, stage.recipe.primaryOutput)) {
            sum += cursor.stackSize;
        }
        return sum;
    }

    private Phase afterOutputBuses(Minecraft mc) {
        if (finalByproductCheck) return Phase.WAIT_PROCESSING;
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
                remaining.put(key, need - accepted);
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

    private boolean confirmBusLoad(Minecraft mc) {
        PendingBusLoad load = pendingBusLoad;
        pendingBusLoad = null;
        int after = ProductionInventory.countSolidIncludingCursor(mc, load.key());
        int accepted = busLoads.record(run.remainingItemsToLoad, load.key(), load.requested(), load.before(), after);
        if (accepted > 0) {
            if (run.parallel != null) run.parallel.accepted(activeHatchPos, load.key(), accepted);
            loadedAnythingThisVisit = true;
            targetUnitsLoadedAsInputThisVisit += MachineProcessAction.computeTargetUnitsContainedInInputStack(
                    load.sample(), stage.recipe.primaryOutput, accepted);
        }
        if (accepted < load.requested()) {
            GtnhRtsMod.LOG.info("[Multiblock] Input Bus@{} accepted {}/{} {} (remaining {})",
                    activeHatchPos, accepted, load.requested(), load.key().displayName,
                    run.remainingItemsToLoad.get(load.key()));
        }
        if (busLoads.stalled()) {
            failureReason = com.rtsforeman.legacy.client.RtsI18n.zhEn("输入总线连续三次未接收 ", "Input bus rejected 3 transfers of ")
                    + load.key().displayName + " @" + activeHatchPos;
            return false;
        }
        return true;
    }

    /** 同一次自动访问途中，玩家窗口已核对入账的部分不能再按背包增量计一次。 */
    public void excludeManualPickup(int count) {
        if (initialTargetCount >= 0) initialTargetCount += count;
    }

    private void updateCollectedDelta(Minecraft mc) {
        if (initialTargetCount < 0) return;
        int cur = countTargetInPlayerInv(mc);
        // [FIX-035]：扣除本次访问作为输入装入多方块的同目标单位，确保输入与输出同种流体/物品时净收集增量准确
        int delta = MachineProcessAction.TargetDeltaPolicy.computeVisitCollectedDelta(
                cur, initialTargetCount, targetUnitsLoadedAsInputThisVisit);
        if (delta > visitCollected) {
            run.collectedOutput = (int) Math.min(stage.expectedOutputCount,
                    (long) run.collectedOutput + (delta - visitCollected));
            run.everSawActivity = true;
            visitCollected = delta;
            run.emptyCollectVisits = 0;
            run.waitingForCellsVisits = 0;
            ticksSinceProgress = 0;
        }
    }

    private boolean hasCarryableRemainingItems() {
        for (int v : run.remainingItemsToLoad.values()) {
            if (v > 0) return true;
        }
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
        int hatchIdx = Math.floorMod(fluidLoadIdx + fluidHatchOverflowOffset, activeInputHatches.size());
        hatchCleanAttempts = 0;
        drainZeroAttempts = 0;
        BlockPos3 hatch = activeInputHatches.get(hatchIdx);
        // 从绑定关系得到当前物理仓的份额。只有无法直接投放的大罐时，先分装再走到仓口。
        var request = fluidLoadQueue.get(fluidLoadIdx);
        String name = request.getKey().getFluidName();
        int assigned = run.parallel == null ? request.getValue()
                : run.parallel.limit(hatch, request.getKey(), request.getValue());
        var owner = portOwner(hatch);
        if (assigned >= 1000 && owner != null && owner.inputFluidVolume(0) > assigned
                && (assigned < request.getValue() || run.sharedFluidDemand.contains(name.toLowerCase(java.util.Locale.ROOT)))) {
            boolean ready = false;
            for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                if (stack == null || !ItemKeyAdapter.canSupplyMachineFluid(stack)) continue;
                var held = ItemKeyAdapter.getContainedFluid(stack);
                if (held != null && held.amount <= assigned && held.getFluid().getName().equalsIgnoreCase(name)) {
                    ready = true;
                    break;
                }
            }
            if (!ready) {
                decant = TankDecantAction.select(mc, name, assigned, buildLiveReservedSolidItems(), hatch);
                if (decant != null) {
                    activeHatchPos = hatch;
                    return;
                }
            }
        }
        BlockPos3 nextHint = null;
        if (fluidLoadIdx + 1 < fluidLoadQueue.size() && activeInputHatches.size() > 1) {
            BlockPos3 nh = activeInputHatches.get(Math.floorMod(fluidLoadIdx + 1, activeInputHatches.size()));
            if (!nh.equals(hatch)) {
                nextHint = nh;
            }
        } else if (mode == Mode.FULL) {
            List<BlockPos3> follow = !stage.recipe.primaryOutput.isFluid() && !outputBuses().isEmpty()
                    ? HatchOrderPolicy.orderNearestNeighbor(outputBuses(), hatch)
                    : HatchOrderPolicy.orderNearestNeighbor(station.outputHatches, hatch);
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

    private Status changedBus() {
        failureReason = RtsI18n.zhEn("总线或控制器已变化，请重新扫描 ", "Bus or controller changed, rescan ")
                + station.pos + " / " + activeHatchPos;
        return Status.FAILED;
    }

    private boolean requiredInput(ItemStack stack) {
        if (!stage.recipe.usesReusableInputs()) return false;
        for (ItemKey k : stage.requiredTools) if (ItemKeyAdapter.stackMatches(stack, k)) return true;
        return false;
    }

    private static int matchingSlots(ContainerSlotAdapter slots, ItemKey key) {
        int count = 0;
        for (Slot s : slots.machineInputSlots) if (s != slots.circuitSlot && s.getHasStack()
                && ItemKeyAdapter.stackMatches(s.getStack(), key)) count++;
        return count;
    }

    private Status inputBlocked(String reason) {
        occupiedBeforeLoad = mode == Mode.LOAD_ONLY && !loadedAnythingThisVisit && !run.loadedOnce
                && pendingBusLoad == null && pendingFluidInputEntry == null && catalystMove == null
                && run.catalystsLoaded.isEmpty();
        failureReason = reason + "，已停止投料 @" + station.pos;
        return Status.FAILED;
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

    private void beginCatalystMove(Minecraft mc, Container open, ContainerSlotAdapter slots, ItemKey key, boolean loading) {
        catalystMove = new CatalystMove(open, key, ProductionInventory.countSolidIncludingCursor(mc, key),
                busCount(slots, key), loading);
        catalystSyncTicks = 0;
    }

    private Status confirmCatalyst(Minecraft mc, ContainerSlotAdapter slots) {
        if (++catalystSyncTicks < 5) return Status.RUNNING;
        var move = catalystMove;
        var key = move.key();
        int delta = move.loading() ? 1 : -1;
        if (busCount(slots, key) - move.busBefore() != delta
                || move.inventoryBefore() - ProductionInventory.countSolidIncludingCursor(mc, key) != delta) {
            if (catalystSyncTicks < 20) return Status.RUNNING;
            if (move.loading() && !stage.recipe.isTreeFarm() && move.busBefore() == busCount(slots, key)
                    && move.inventoryBefore() == ProductionInventory.countSolidIncludingCursor(mc, key)
                    && mc.thePlayer.inventory.getItemStack() == null) {
                catalystMove = null;
                return inputBlocked("输入总线拒收 " + key.displayName);
            }
            return catalystFailure(key);
        }
        if (move.loading()) {
            run.catalystsToLoad.remove(key);
            run.catalystsLoaded.add(key);
            if (run.insertedSlots == null) run.insertedSlots = new ArrayList<>();
            run.insertedSlots.add(insertedSlot);
            if (run.insertedBuses == null) run.insertedBuses = new ArrayList<>();
            run.insertedBuses.add(activeHatchPos);
            if (stage.recipe.isTreeFarm()) run.treeToolInserted();
            run.catalystBuses.put(key, activeHatchPos);
            loadedAnythingThisVisit = true;
        } else {
            run.catalystsLoaded.remove(key);
            if (run.insertedSlots != null && !run.insertedSlots.isEmpty()) run.insertedSlots.remove(0);
            if (run.insertedBuses != null && !run.insertedBuses.isEmpty()) run.insertedBuses.remove(0);
            run.catalystBuses.remove(key);
        }
        catalystMove = null;
        return Status.RUNNING;
    }

    private boolean populateReclaimHatchQueue(Minecraft mc) {
        reclaimHatchQueue.clear();
        if (inputHatches().isEmpty()) return false;
        List<BlockPos3> raw = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
            if (!e.getKey().isFluid() || e.getValue() <= 0) continue;
            String fn = e.getKey().getFluidName();
            if (run.getPouredInputFluidMb(fn) > e.getValue()
                    || (e.getValue() % 1000 != 0 && !isRawAbundantFluid(fn))) {
                // 一种流体可能跨多个仓。只复查本次实际参与投料的仓。
                for (var hatch : run.pouredHatchFluids.entrySet()) {
                    if (hatch.getValue().containsKey(fn.toLowerCase(java.util.Locale.ROOT))
                            && !raw.contains(hatch.getKey())) raw.add(hatch.getKey());
                }
            }
        }
        if (raw.isEmpty()) return false;
        reclaimHatchQueue.addAll(HatchOrderPolicy.orderNearestNeighbor(raw, playerFeet(mc)));
        return !reclaimHatchQueue.isEmpty();
    }

    private static boolean isRawAbundantFluid(String fName) {
        return "water".equalsIgnoreCase(fName) || "oil".equalsIgnoreCase(fName) || "oil_heavy".equalsIgnoreCase(fName);
    }

    private void startWalkTo(BlockPos3 pos, String label, Phase nextPhase) {
        startWalkTo(pos, label, nextPhase, null);
    }

    private void startWalkTo(BlockPos3 pos, String label, Phase nextPhase, BlockPos3 nextTargetHint) {
        activeHatchPos = pos;
        activeWalk = new WalkAndOpenAction(pos, label, nextTargetHint);
        afterWalkPhase = nextPhase;
        phase = Phase.WALK_AND_OPEN_SUB;
    }

    private void closeAndThen(Phase next) {
        afterClosePhase = next;
        phase = Phase.CLOSE_SUB;
    }

    private void beginFluidSlotClick(Container open, Slot cellSlot, FluidSlotSyncHandler targetTank, boolean batchFullStack) {
        beginFluidSlotClick(open, cellSlot, targetTank, batchFullStack, 1);
    }

    private void beginFluidSlotClick(Container open, Slot cellSlot, FluidSlotSyncHandler targetTank, boolean batchFullStack, int burstClicks) {
        clicker.enqueueLeftClick(open, cellSlot.slotNumber);
        pendingFluidTank = targetTank;
        pendingFluidBatch = batchFullStack;
        pendingFluidBurstClicks = Math.max(1, burstClicks);
        fluidStepDelay = 1;
        fluidCursorWait = 0;
        pendingPourSentMb = 0;
        lastPourCursorMb = 0;
        pourSyncTicks = 12;
    }

    private void beginFluidDrainClick(Minecraft mc, Container open, FluidGuiHelper.DrainFit fit,
                                      FluidSlotSyncHandler targetTank, FluidStack fluid, int neededMb) {
        MachineProcessAction.DrainBatch batch = MachineProcessAction.DrainBatch.plan(fluid.amount, fit.unitMb(),
                neededMb, fit.source().getStack().stackSize, fit.room(), drainZeroAttempts == 0);
        if (batch.clicks() == 0) return;
        pendingDrainTank = targetTank;
        pendingDrainFluidName = fluid.getFluid().getName();
        pendingDrainBeforeMb = fluid.amount;
        pendingDrainInvBefore = countFluidInPlayerIncludingCursor(mc, pendingDrainFluidName);
        GtnhRtsMod.LOG.info("[Multiblock] Draining {}L {} at {} (need={}L, batch={}, burst={}, room={})",
                fluid.amount, pendingDrainFluidName, activeHatchPos, neededMb, batch.wholeStack(), batch.clicks(), fit.room());
        beginFluidSlotClick(open, fit.source(), targetTank, batch.wholeStack(), batch.clicks());
    }

    private boolean advancePendingFluidClick(Minecraft mc, Container open) {
        if (pendingFluidTank != null) {
            if (!clicker.isIdle()) {
                clicker.tick(mc);
                return true;
            }
            if (fluidStepDelay > 0) {
                fluidStepDelay--;
                return true;
            }
            ItemStack cursor = mc.thePlayer.inventory.getItemStack();
            if (cursor == null && fluidCursorWait < 4) {
                fluidCursorWait++;
                return true;
            }
            if (cursor != null && ((pendingDrainTank != null && !FluidGuiHelper.canDrainInto(pendingDrainTank, cursor))
                    || (pendingFluidInputEntry != null && !FluidGuiHelper.canPourFrom(pendingFluidTank, cursor, pendingFluidInputName)))) {
                pendingFluidTank = null;
                pendingFluidBurstClicks = 0;
                fluidStepDelay = 3;
                return true;
            }
            if (cursor != null && pendingFluidInputEntry != null) {
                FluidStack held = ItemKeyAdapter.getContainedFluid(cursor);
                long cursorMb = (long) held.amount * cursor.stackSize;
                // 上次点击还没有改变光标时不重复发包。达到仓容或本仓额度后立刻停止。
                if (lastPourCursorMb > 0 && cursorMb >= lastPourCursorMb && pourSyncTicks-- > 0) return true;
                if ((lastPourCursorMb == 0 || cursorMb < lastPourCursorMb)
                        && FluidGuiHelper.clickFluidSlot(pendingFluidTank, pendingFluidBatch)) {
                    long sent = pendingFluidBatch ? cursorMb : held.amount;
                    pendingPourSentMb = (int) Math.min(Integer.MAX_VALUE, pendingPourSentMb + sent);
                    lastPourCursorMb = cursorMb;
                    pourSyncTicks = 12;
                    if (!pendingFluidBatch && --pendingFluidBurstClicks > 0 && cursor.stackSize > 1) {
                        fluidStepDelay = 1;
                        return true;
                    }
                }
                pendingFluidTank = null;
                fluidStepDelay = 3;
                return true;
            }
            if (cursor != null) {
                if (pendingFluidBatch) {
                    FluidGuiHelper.clickFluidSlot(pendingFluidTank, true);
                    pendingFluidTank = null;
                    pendingFluidBurstClicks = 0;
                    fluidStepDelay = 3;
                } else {
                    // 按 tick 节拍限流：每 tick 最多发送 1 个 SYNC_CLICK，确保服务端干净地同步鼠标光标与流体仓状态
                    FluidGuiHelper.clickFluidSlot(pendingFluidTank, false);
                    pendingFluidBurstClicks--;
                    if (pendingFluidBurstClicks <= 0 || cursor.stackSize <= 1) {
                        pendingFluidTank = null;
                        pendingFluidBurstClicks = 0;
                        fluidStepDelay = 3;
                    } else {
                        fluidStepDelay = 1;
                    }
                }
            } else {
                GtnhRtsMod.LOG.warn("[Multiblock] Cursor stayed empty before clicking fluid slot @{}", activeHatchPos);
                if (pendingDrainTank != null) {
                    drainZeroAttempts++;
                    pendingDrainTank = null;
                    pendingDrainFluidName = null;
                }
                pendingFluidTank = null;
                pendingFluidBurstClicks = 0;
                fluidStepDelay = 3;
            }
            return true;
        }
        if (fluidStepDelay > 0) {
            fluidStepDelay--;
            if (fluidStepDelay == 0) {
                if (pendingFluidInputEntry != null) {
                    int after = countFluidInPlayerIncludingCursor(mc, pendingFluidInputName);
                    int actualPoured = MachineProcessAction.InputTopUpLogic.confirmedPour(
                            pendingPourSentMb, pendingFluidInvBefore, after, pourSyncTicks--);
                    if (actualPoured < 0) {
                        fluidStepDelay = 1;
                        return true;
                    }
                    if (actualPoured > 0) {
                        ItemKey input = pendingFluidInputEntry.getKey();
                        int currentRem = pendingFluidInputEntry.getValue();
                        // 并联多输入仓灌液时，本仓超额灌入的余量不能抵扣其他独立输入仓的额度。
                        int credited = run.parallel != null
                                ? Math.min(actualPoured, run.parallel.limit(activeHatchPos, input, currentRem))
                                : actualPoured;
                        int rem = Math.max(0, currentRem - credited);
                        pendingFluidInputEntry.setValue(rem);
                        run.lastFluidLoadStoppedByTankFull = false;
                        run.recordPouredInputFluid(pendingFluidInputName, actualPoured);
                        run.pouredHatchFluids.computeIfAbsent(activeHatchPos, p -> new java.util.LinkedHashMap<>())
                                .merge(pendingFluidInputName.toLowerCase(java.util.Locale.ROOT), actualPoured, Integer::sum);
                        if (run.parallel != null) {
                            run.parallel.accepted(activeHatchPos, input, credited);
                            if (rem > 0 && run.parallel.limit(activeHatchPos, input, rem) == 0) hatchFullThisPass = true;
                        }
                        if (stage.recipe.primaryOutput != null && stage.recipe.primaryOutput.isFluid()
                                && stage.recipe.primaryOutput.getFluidName().equalsIgnoreCase(pendingFluidInputName)) {
                            targetUnitsLoadedAsInputThisVisit += actualPoured;
                        } else if (pendingFluidTargetSolidBefore >= 0
                                && stage.recipe.primaryOutput != null
                                && !stage.recipe.primaryOutput.isFluid()) {
                            int afterSolidTarget = countSolidTargetIncludingCursor(mc);
                            targetUnitsLoadedAsInputThisVisit += MachineProcessAction.TargetDeltaPolicy
                                    .computeConsumedSolidTargetOnFluidPour(true, pendingFluidTargetSolidBefore, afterSolidTarget);
                        }
                        GtnhRtsMod.LOG.info("[Multiblock] Verified {}L {} poured (remaining {}L)",
                                actualPoured, pendingFluidInputName, rem);
                    } else {
                        hatchFullThisPass = true;
                        // [FIX-034]：仅当所有活动输入仓均已尝试且满仓无法再倒时，才标记因仓满停倒（等待 300 tick 消耗后再访）
                        if (fluidHatchOverflowOffset + 1 >= activeInputHatches.size()) {
                            run.lastFluidLoadStoppedByTankFull = true;
                        }
                        GtnhRtsMod.LOG.info("[Multiblock] Input Hatch@{} full for {} (0L poured)",
                                activeHatchPos, pendingFluidInputName);
                    }
                    pendingFluidTargetSolidBefore = -1;
                    pendingFluidInputEntry = null;
                    pendingFluidInputName = null;
                }
                if (pendingDrainTank != null) {
                    int afterMb = FluidGuiHelper.getFluidAmountInTank(pendingDrainTank, pendingDrainFluidName);
                    int afterInvMb = pendingDrainFluidName != null
                            ? countFluidInPlayerIncludingCursor(mc, pendingDrainFluidName) : pendingDrainInvBefore;
                    int actualDrained = MultiblockTopUpCollectPolicy.computeVerifiedOutputDrainMb(
                            pendingDrainBeforeMb, afterMb, pendingDrainInvBefore, afterInvMb);
                    if (phase == Phase.CHECK_OLD_FLUID && (afterInvMb <= pendingDrainInvBefore
                            || afterInvMb - pendingDrainInvBefore != pendingDrainBeforeMb - afterMb)) {
                        if (previousDrainSync-- > 0) {
                            fluidStepDelay = 1;
                            return true;
                        }
                        drainZeroAttempts = 3;
                        actualDrained = 0;
                    }
                    if (actualDrained > 0) {
                        drainZeroAttempts = 0;
                        // 实测多方块输出仓流体减少或玩家背包收到抽出流体，标记本次排液有效并重置空单元等待计数（FIX-029 / FIX-047）
                        drainedAnyFluidThisVisit = true;
                        if (phase == Phase.IN_OUTPUT_HATCH && pendingDrainFluidName != null) {
                            drainedMb.merge(pendingDrainFluidName, actualDrained, Integer::sum);
                        }
                        run.waitingForCellsVisits = 0;
                        GtnhRtsMod.LOG.info("[Multiblock] Verified drained {}L {} from Hatch@{} (tank {} -> {}, invGain={}L)",
                                actualDrained, pendingDrainFluidName, activeHatchPos,
                                pendingDrainBeforeMb, afterMb, Math.max(0, afterInvMb - pendingDrainInvBefore));
                    } else {
                        drainZeroAttempts++;
                        GtnhRtsMod.LOG.warn("[Multiblock] Fluid drain yielded 0L for {} at Hatch@{} (attempt {}/3, batch={})",
                                pendingDrainFluidName, activeHatchPos, drainZeroAttempts, pendingFluidBatch);
                    }
                    pendingDrainTank = null;
                    pendingDrainFluidName = null;
                }
            }
            return true;
        }
        return false;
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
        if (stage.recipe.requiredCircuit >= 0 && station.inputBuses.isEmpty()) {
            failureReason = station.displayName + " requires an Input Bus to configure Programmed Circuit #" + stage.recipe.requiredCircuit;
            phase = Phase.DONE_OR_FAIL;
            return Status.FAILED;
        }
        refreshOrderedInputPaths(mc);
        if (!run.catalystsToLoad.isEmpty() && activeInputBuses.isEmpty())
            return inputBlocked("没有可用输入总线");
        if ((!run.remainingItemsToLoad.isEmpty() || !run.catalystsToLoad.isEmpty() || stage.recipe.requiredCircuit >= 0)
                && !activeInputBuses.isEmpty()) {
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

    public static boolean isWithinMaintenanceReach(Minecraft mc, BlockPos3 pos) {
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

    private static int countFluidInPlayerIncludingCursor(Minecraft mc, String fluidName) {
        int sum = FluidGuiHelper.countFluidInPlayerInventory(mc, fluidName);
        ItemStack cursor = mc.thePlayer != null ? mc.thePlayer.inventory.getItemStack() : null;
        if (cursor != null && cursor.stackSize > 0) {
            FluidStack fs = ItemKeyAdapter.getContainedFluid(cursor);
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fs.getFluid().getName().equalsIgnoreCase(fluidName)) {
                sum = (int) Math.min(Integer.MAX_VALUE, sum + (long) fs.amount * cursor.stackSize);
            }
        }
        return sum;
    }

    private int countTargetInPlayerInv(Minecraft mc) {
        ItemKey out = stage.recipe.primaryOutput;
        if (out.isFluid()) {
            int sum = FluidGuiHelper.countFluidInPlayerInventory(mc, out.getFluidName());
            ItemStack cursor = (mc != null && mc.thePlayer != null && mc.thePlayer.inventory != null)
                    ? mc.thePlayer.inventory.getItemStack() : null;
            if (cursor != null && cursor.stackSize > 0) {
                FluidStack fs = ItemKeyAdapter.getContainedFluid(cursor);
                if (fs != null && fs.getFluid() != null && fs.amount > 0
                        && fs.getFluid().getName().equalsIgnoreCase(out.getFluidName())) {
                    sum += fs.amount * cursor.stackSize;
                }
            }
            return sum;
        }
        return ProductionInventory.countSolidIncludingCursor(mc, out);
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

    private static Slot findMatchingPlayerSlot(ContainerSlotAdapter slots, ItemKey key) {
        for (Slot s : slots.playerSlots) {
            if (s.getHasStack() && ItemKeyAdapter.stackMatches(s.getStack(), key)) {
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

    private static Slot findFreeInputBusSlot(List<Slot> targetSlots, ItemKey key, int reserveEmptyForOtherTypes) {
        for (Slot s : targetSlots) {
            ItemStack st = s.getStack();
            if (st != null && ItemKeyAdapter.stackMatches(st, key) && st.stackSize < st.getMaxStackSize()) {
                return s;
            }
        }
        boolean alreadyPresent = false;
        int emptyCount = 0;
        Slot firstEmpty = null;
        for (Slot s : targetSlots) {
            if (!s.getHasStack()) {
                emptyCount++;
                if (firstEmpty == null) firstEmpty = s;
            } else if (ItemKeyAdapter.stackMatches(s.getStack(), key)) {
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
                + " wait=" + totalWaitTicks + " noProgress=" + ticksSinceProgress
                + " fluid=" + pendingFluidInputName + " heldBefore=" + pendingFluidInvBefore
                + " sent=" + pendingPourSentMb + " pourSync=" + pourSyncTicks + " drain=" + pendingDrainFluidName
                + " drained=" + drainedMb + " startedCollection=" + outputCollectionStartedThisVisit
                + (activeWalk != null ? " " + activeWalk.diagnosticDetail() : "");
    }

    @Override
    public String getStatusText() {
        if (decant != null) return decant.getStatusText();
        if (adjacentOutput.status() != null) return adjacentOutput.status();
        if (phase == Phase.WALK_AND_OPEN_SUB && activeWalk != null) {
            return activeWalk.getStatusText();
        }
        String verb = mode == Mode.LOAD_ONLY
                ? com.rtsforeman.legacy.client.RtsI18n.tr("gtnhrts.action.loading_mb", "Loading MB ")
                : (mode == Mode.COLLECT_OR_TOPUP
                        ? com.rtsforeman.legacy.client.RtsI18n.tr("gtnhrts.action.collecting_mb", "Collecting MB ")
                        : com.rtsforeman.legacy.client.RtsI18n.tr("gtnhrts.action.processing_mb", "Multiblock "));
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
        if (decant != null) decant.cancel(mc);
        adjacentOutput.cancel(mc);
        if (activeWalk != null) activeWalk.cancel(mc);
        clicker.clear();
        pendingBusLoad = null;
        pendingFluidTank = null;
        pendingFluidInputEntry = null;
        pendingFluidInputName = null;
        HeadlessContainerHelper.closeServerContainerSafely(mc);
    }
}
