package com.gtnhrts.execution;

import com.gtnhrts.execution.actions.TinkersSmelteryAction;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.actions.CraftStationAction;
import com.gtnhrts.execution.actions.FluidDisposeAction;
import com.gtnhrts.execution.actions.IExecutionStep;
import com.gtnhrts.execution.actions.MachineProcessAction;
import com.gtnhrts.execution.actions.MultiblockProcessAction;
import com.gtnhrts.execution.actions.StorageDepositAction;
import com.gtnhrts.execution.actions.StorageFetchAction;
import com.gtnhrts.execution.gui.FluidGuiHelper;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.PinnedRecipeSpec;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 并行异步多机器 RTS 生产任务编排调度器。
 *
 * <p>不同于站在单台机器旁干等加工完成，本调度器利用精确的生产者-消费者依赖 DAG
 * （{@link ProductionPlan.PlannedStage#dependsOn}）实现以下流水线调度：
 * <ol>
 *   <li>向单方块机器 / 多方块装填输入原料后立即关闭其 GUI（{@code LOAD_ONLY}），</li>
 *   <li>直接走向下一台独立就绪的机器（工业高炉 EBF、大型化学反应釜 LCR、卷板机、车床、打粉机、合金炉等），
 *       使最多 {@value #MAX_CONCURRENT_MACHINES} 台机器同时并行运转，</li>
 *   <li>实时监控所有运行中 TileEntity 的状态，并在任意机器完成的瞬间折返收取产物（{@code COLLECT_OR_TOPUP}）！</li>
 * </ol>
 */
public final class ProductionJob {
    public enum State {
        RUNNING,
        COMPLETED,
        FAILED,
        CANCELED
    }

    private static final int MAX_CONCURRENT_MACHINES = 32;
    /** 预计运行耗时超过此 tick 数的机器工序将采用异步派发（装填即走）。 */
    private static final int ASYNC_DISPATCH_THRESHOLD_TICKS = 15;
    /** 从箱子 / AE2 批量预取物料时，玩家背包始终至少保留的空闲槽位数。 */
    private static final int MIN_FREE_SLOTS_AFTER_PREFETCH = 6;

    private final ProductionPlan plan;
    private final boolean[] completedStages;
    private int completedCount;
    /** 同一订单跨重试累计已执行的配方。同一产物用过两条路线时，以空串标记歧义。 */
    private final Map<String, String> confirmedRecipes = new LinkedHashMap<>();
    private final Map<Integer, ActiveMachineRun> runningStages = new LinkedHashMap<>();
    /** 当前正在匠魂冶炼炉槽内并行熔化中的异步多物品熔炼任务列表。 */
    private final Map<Integer, ActiveSmelteryMelt> activeSmelteryMelts = new LinkedHashMap<>();
    /** 小型匠魂冶炼炉（如 1x1x1 容量 1440 mB）流式分批浇铸已提前完成的批次数（stageIndex -> batchesDone，FIX-015）。 */
    private final Map<Integer, Integer> streamingCastBatchesDone = new LinkedHashMap<>();
    private final Set<BlockPos3> fullDepositChests = new HashSet<>();

    private static final class ActiveSmelteryMelt {
        final ProductionPlan.PlannedStage stage;
        final BlockPos3 smelteryPos;
        final String fluidName;
        final int expectedPerItemMb;
        int itemsLoadedTotal;
        int currentWaveItems;
        int fluidBeforeWave;
        long pouredDuringWaveMb;
        String allowedAlloy;
        int lastObservedTotalLiquid;
        Map<String, Integer> fluidsSnapshotBefore = Collections.emptyMap();
        long waveStartTick;
        int noFuelTicks;
        boolean waveMelting;

        ActiveSmelteryMelt(ProductionPlan.PlannedStage stage, BlockPos3 smelteryPos, String fluidName) {
            this.stage = stage;
            this.smelteryPos = smelteryPos;
            this.fluidName = fluidName;
            this.expectedPerItemMb = Math.max(1, stage.recipe.primaryOutputCount);
        }
    }
    /** 记录每台单方块机器输出槽上次产出的流体名称，用于流体槽亲和度调度（避免交叉污染）。 */
    private final Map<BlockPos3, String> stationLastOutputFluid = new java.util.HashMap<>();
    /** 无法在流体垃圾桶销毁的多余副产物流体集合（防止陷入无限回收死循环）。 */
    private final Set<String> undisposableFluids = new HashSet<>();
    private long lastDepositZeroTick = -1000L;

    private IExecutionStep activeStep;
    private int activeStepStageIdx = -1;
    private boolean activeStepIsLoad;
    private boolean activeStepIsCollect;
    private BlockPos3 highlightedTarget;
    private long jobTick;
    private int idleZeroRunningTicks;
    private int idleFinishedRunningTicks;
    private boolean pauseNewDispatches;
    /** Bug #15：用户已通过 F6 / KEY_STOP_ALL 显式暂停（保持运行中熔炉不中断，再次按 F6 即可恢复）。 */
    private boolean userPaused;
    /** Bug #15：纯等待熔炉/机器烧制期间自动挂起后台监控，将完整操作权交还给玩家直至加工就绪。 */
    private boolean furnaceSuspended;
    private boolean furnaceReadyNotified;
    private int furnaceWaitIdleTicks;
    /** FIX-009：从暂停或熔炉挂起恢复后的宽限倒计时 tick（宽限期内禁止再次自动挂起，确保立刻完成开箱验货与收取）。 */
    private int postResumeGraceTicks;
    /** FIX-009：处于熔炉自动挂起态且预估剩余烧制时间已归零后的累计超时 tick（达阈值后强制自动唤醒开窗核验）。 */
    private int furnaceOvertimeSuspendedTicks;
    private int consecutiveZeroFetchTicks;
    private int capacityBlockedStage = -1;
    private int offloadForFetchStage = -1;
    private CraftStationAction craftAfterDeposit;
    private int craftAfterDepositStage;
    private int stickyFetchStageIdx = -1;
    private final Set<BlockPos3> currentSweepVisitedChests = new HashSet<>();
    /** [FIX-044]：记录在背包空间充足条件下已开箱核实「无可提取余量」的 (请求物料键 -> 存储坐标集合)，杜绝同一箱子零进展无限死循环。 */
    private final Map<ItemKey, Set<BlockPos3>> exhaustedStoragesForKey = new LinkedHashMap<>();
    private int currentSweepStops;
    private BlockPos3 openCraftingStationPos;
    /** [FIX-059]：按作业 tick 缓存的单方块机器常备输入槽流体抵扣表，保证同一 tick 内多阶段绝不重复分配同一机器储槽。 */
    private long cachedStandingCreditsTick = -1L;
    private Map<Integer, Map<String, Integer>> cachedStandingFluidCredits = Collections.emptyMap();
    private State state = State.RUNNING;
    private String failureReason = "";

    /**
     * [FIX-059 / DOT-PIPED-INPUT-FLUID]：工艺机器输入槽管道常备流体抵扣与完工保留策略（零 Minecraft 类依赖）：
     * <ul>
     *   <li>按具体空闲单方块机器坐标 {@code stationPos} 与原生流体注册名对未启动阶段顺序分配可用输入槽实量，严禁同一储槽跨多阶段重复记账；</li>
     *   <li>若同一机器前序阶段需求异种流体（冲突清槽），立即将该机器标记为已污染不再向后续阶段预支现有流体；</li>
     *   <li>完工回收阶段保留开局前本就存在的常备流体及外部管道持续补入的流体，仅回收本轮任务自行倒入且超出常备基线的有限盈余。</li>
     * </ul>
     */
    public static final class PipedInputFluidPolicy {
        private PipedInputFluidPolicy() {}

        /**
         * 为绑定在指定空闲单方块机器 {@code stationPos} 上的单个待启动阶段分配可抵扣的常备输入流体毫桶数，
         * 并实时扣减该机器剩余可分配储量；若遇到异种流体冲突则标记该机器禁止后续阶段透支。
         */
        public static Map<String, Integer> allocateStageCreditsForStation(
                Map<BlockPos3, Map<String, Integer>> availableByStationFluid,
                Set<BlockPos3> taintedConflictStations,
                BlockPos3 stationPos,
                Map<String, Integer> stageFluidNeeds) {
            if (availableByStationFluid == null || stationPos == null
                    || stageFluidNeeds == null || stageFluidNeeds.isEmpty()) {
                return Collections.emptyMap();
            }
            if (taintedConflictStations != null && taintedConflictStations.contains(stationPos)) {
                return Collections.emptyMap();
            }
            Map<String, Integer> tankMap = availableByStationFluid.get(stationPos);
            if (tankMap == null || tankMap.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, Integer> allocated = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> req : stageFluidNeeds.entrySet()) {
                String rawName = req.getKey();
                int needMb = req.getValue() != null ? req.getValue() : 0;
                if (rawName == null || rawName.trim().isEmpty() || needMb <= 0) continue;
                String norm = rawName.trim().toLowerCase(java.util.Locale.ROOT);
                boolean hasForeignFluid = false;
                for (Map.Entry<String, Integer> te : tankMap.entrySet()) {
                    if (te.getValue() != null && te.getValue() > 0 && !norm.equals(te.getKey())) {
                        hasForeignFluid = true;
                        break;
                    }
                }
                if (hasForeignFluid) {
                    if (taintedConflictStations != null) {
                        taintedConflictStations.add(stationPos);
                    }
                    return Collections.emptyMap();
                }
                int avail = Math.max(0, tankMap.getOrDefault(norm, 0));
                if (avail > 0) {
                    int credit = Math.min(needMb, avail);
                    tankMap.put(norm, avail - credit);
                    allocated.put(norm, credit);
                }
            }
            return allocated;
        }

        /**
         * 判断机器工序完工进入 {@code RETRIEVE_AND_CLEANUP} 时是否应保留输入流体槽内的当前流体而不抽空：
         * <ul>
         *   <li>{@code pouredByThisRunMb <= 0}：本轮从未向该槽倾倒过流体，属开局常备或外部管道自动注入资产，必须保留；</li>
         *   <li>{@code curTankMb <= initialStandingMb}：剩余液量未超过本轮开局前的常备基线，必须保留；</li>
         *   <li>{@code curTankMb > initialStandingMb + pouredByThisRunMb}：运行期间液量超出“初始基线+本轮倾倒量”，证明外部供液管线正持续注入，严禁逆向抽水对抗管线；</li>
         *   <li>其余情形（{@code initialStandingMb < curTankMb <= initialStandingMb + pouredByThisRunMb}）：确系本轮容器超额倒入的有限残液（如向空流体固化机倒入 1000L 熔融钢剩余 424L），返回 {@code false} 正常抽回空单元。</li>
         * </ul>
         */
        public static boolean shouldRetainInputTankFluidOnCleanup(int curTankMb,
                                                                  int initialStandingMb,
                                                                  int pouredByThisRunMb) {
            if (curTankMb <= 0) {
                return true;
            }
            if (pouredByThisRunMb <= 0) {
                return true;
            }
            int safeInitial = Math.max(0, initialStandingMb);
            if (curTankMb <= safeInitial) {
                return true;
            }
            return (long) curTankMb > (long) safeInitial + (long) pouredByThisRunMb;
        }
    }

    /**
     * 可无头测试的纯 Java 状态机：处理 Bug #15 & FIX-009（熔炉后台挂起、看门狗锁定跳过挂起、烧制完成/超时自动恢复与 F6 暂停/恢复切换）。
     */
    public static final class FurnaceSuspendPolicy {
        public static final int MIN_SUSPEND_REMAINING_TICKS = 60;
        public static final int IDLE_WAIT_CONFIRM_TICKS = 5;
        /** 解除挂起后的保护宽限期（200 tick = 10 秒），在此期间禁止重复触发熔炉自动挂起。 */
        public static final int POST_RESUME_GRACE_TICKS = 200;
        /** 预估烧制剩余时间归零后允许继续维持挂起态的最大核验等待 tick（60 tick = 3 秒）。 */
        public static final int MAX_OVERTIME_VERIFY_TICKS = 60;

        private FurnaceSuspendPolicy() {}

        public static boolean shouldAutoSuspendForFurnace(boolean hasActiveStep,
                                                          boolean hasRunningFurnaceOrSmelter,
                                                          long maxRemainingTicks,
                                                          int idleWaitTicks) {
            return !hasActiveStep && hasRunningFurnaceOrSmelter
                    && maxRemainingTicks >= MIN_SUSPEND_REMAINING_TICKS
                    && idleWaitTicks >= IDLE_WAIT_CONFIRM_TICKS;
        }

        /**
         * 会话级自动挂起门控（FIX-009）：当自动化看门狗锁定（{@code watchLockedAutomation}）或刚恢复尚处于宽限期时，
         * 一律禁止进入熔炉挂起，确保无人值守测试与刚唤醒后的收料流程连续推进。
         */
        public static boolean shouldAutoSuspendSession(boolean hasActiveStep,
                                                       boolean hasRunningFurnaceOrSmelter,
                                                       long maxRemainingTicks,
                                                       int idleWaitTicks,
                                                       boolean watchLockedAutomation,
                                                       int postResumeGraceTicks) {
            if (watchLockedAutomation || postResumeGraceTicks > 0) {
                return false;
            }
            return shouldAutoSuspendForFurnace(hasActiveStep, hasRunningFurnaceOrSmelter, maxRemainingTicks, idleWaitTicks);
        }

        public static boolean isCookingComplete(boolean hasAnyStillWorking) {
            return !hasAnyStillWorking;
        }

        /**
         * 判断处于熔炉自动挂起态（非用户 F6 手动暂停）的任务是否应当立即自动唤醒（FIX-009）：
         * 所有机器均已停止工作，或预估烧制时间已归零且超时满 {@link #MAX_OVERTIME_VERIFY_TICKS} 时立即自动恢复以开窗核验产物。
         */
        public static boolean shouldAutoResumeSuspendedFurnace(boolean userPaused,
                                                               boolean furnaceSuspended,
                                                               boolean anyStillWorking,
                                                               long maxRemainingTicks,
                                                               int overtimeSuspendedTicks) {
            if (userPaused || !furnaceSuspended) {
                return false;
            }
            if (isCookingComplete(anyStillWorking)) {
                return true;
            }
            return maxRemainingTicks <= 0L && overtimeSuspendedTicks >= MAX_OVERTIME_VERIFY_TICKS;
        }
    }

    /**
     * 可无头测试的纯 Java 多箱连扫与批量预取预算策略。
     * 彻底消除 {@code 抽屉1 -> 机器 -> 抽屉2 -> 机器 -> 抽屉3} 横跨基地来回折返跑的问题！
     */
    public static final class ShoppingSweepPolicy {
        public static final double SWEEP_CLUSTER_RADIUS = 14.0D;
        public static final int MAX_SWEEP_STOPS = 6;
        public static final int MAX_SOLID_PREFETCH_CAP = 256;
        public static final int MIN_FREE_SLOTS_FOR_SWEEP = MIN_FREE_SLOTS_AFTER_PREFETCH + 2;

        private ShoppingSweepPolicy() {}

        public static boolean canContinueSweep(int sweepStopsSoFar, int freeSlots, boolean carryingUnprotectedHotItem) {
            return !carryingUnprotectedHotItem
                    && sweepStopsSoFar < MAX_SWEEP_STOPS
                    && freeSlots > MIN_FREE_SLOTS_FOR_SWEEP;
        }

        public static boolean isWithinSweepRange(BlockPos3 playerFeet, BlockPos3 storagePos) {
            if (storagePos == null) return false;
            if (WorldStation.isZeroWalkVirtualStorage(storagePos)) return true;
            if (playerFeet == null) return false;
            return com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(playerFeet, storagePos)
                    <= SWEEP_CLUSTER_RADIUS * SWEEP_CLUSTER_RADIUS + 1.0E-6D;
        }

        public static BlockPos3 selectNextSweepChest(
                List<StationRegistry.StorageSelector.FetchCandidate> candidates,
                BlockPos3 playerFeet,
                Set<BlockPos3> visitedChests,
                int sweepStopsSoFar,
                int freeSlots,
                boolean carryingUnprotectedHotItem) {
            if (!canContinueSweep(sweepStopsSoFar, freeSlots, carryingUnprotectedHotItem)) return null;
            if (candidates == null || candidates.isEmpty()) return null;

            List<StationRegistry.StorageSelector.FetchCandidate> withMandatory = new ArrayList<>();
            List<StationRegistry.StorageSelector.FetchCandidate> upcomingOnly = new ArrayList<>();
            for (StationRegistry.StorageSelector.FetchCandidate c : candidates) {
                if (c == null || c.pos == null || c.availableQty <= 0) continue;
                if (visitedChests != null && visitedChests.contains(c.pos)) continue;
                if (!isWithinSweepRange(playerFeet, c.pos)) continue;
                if (c.mandatoryMatches > 0) {
                    withMandatory.add(c);
                } else if (c.upcomingMatches > 0) {
                    upcomingOnly.add(c);
                }
            }
            if (!withMandatory.isEmpty()) {
                return StationRegistry.StorageSelector.selectBestFetch(withMandatory, playerFeet);
            }
            if (upcomingOnly.isEmpty()) return null;

            // 在仓储区仅含后续工序物料的箱子中，优先选择零走位虚拟存储，否则选最近箱子（<= 3m 内按 upcomingMatches 数量决胜）
            for (StationRegistry.StorageSelector.FetchCandidate c : upcomingOnly) {
                if (WorldStation.isZeroWalkVirtualStorage(c.pos)) {
                    return c.pos;
                }
            }
            double minDist = Double.MAX_VALUE;
            for (StationRegistry.StorageSelector.FetchCandidate c : upcomingOnly) {
                double d = Math.sqrt(com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d < minDist) minDist = d;
            }
            StationRegistry.StorageSelector.FetchCandidate best = null;
            double bestDist = Double.MAX_VALUE;
            for (StationRegistry.StorageSelector.FetchCandidate c : upcomingOnly) {
                double d = Math.sqrt(com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(playerFeet, c.pos));
                if (d > minDist + StationRegistry.StorageSelector.LOCAL_CLUSTER_TOLERANCE + 1.0E-6D) continue;
                boolean better = (best == null)
                        || (c.upcomingMatches > best.upcomingMatches)
                        || (c.upcomingMatches == best.upcomingMatches && d < bestDist - 1.0E-6D)
                        || (c.upcomingMatches == best.upcomingMatches && Math.abs(d - bestDist) <= 1.0E-6D
                                && c.availableQty > best.availableQty);
                if (better) {
                    best = c;
                    bestDist = d;
                }
            }
            return best != null ? best.pos : null;
        }

        /**
         * 计算需从当前容器提取的物品/流体总量：将固体物料预取上限从 {@code 64} 提升至
         * {@code Math.min(256, actualUpcomingDemand)}，同时严格限制在 {@code extraSlotBudget} 槽位预算以内。
         */
        public static int computePreFetchQuantity(int alreadyHave, int alreadyPlanned, int totalUpcomingDemand,
                                                  int availInChest, int maxStackSize, boolean isFluid,
                                                  int extraSlotBudget) {
            return computePreFetchQuantity(alreadyHave, alreadyPlanned, totalUpcomingDemand,
                    availInChest, maxStackSize, isFluid, isFluid ? 1000 : 1, extraSlotBudget);
        }

        /**
         * 支持真实流体容器单件容量 {@code perContainerAmount} 与真实堆叠上限 {@code maxStackSize} 的顺路预取预算计算（FIX-034），
         * 防止将不可堆叠的水陶桶/铁桶（{@code maxStackSize == 1}）误按 64 堆叠流体单元估算而撑爆玩家背包。
         */
        public static int computePreFetchQuantity(int alreadyHave, int alreadyPlanned, int totalUpcomingDemand,
                                                  int availInChest, int maxStackSize, boolean isFluid,
                                                  int perContainerAmount, int extraSlotBudget) {
            int safePlanned = Math.max(0, alreadyPlanned);
            int remainingDemand = Math.max(0, totalUpcomingDemand - Math.max(0, alreadyHave));
            int demandCap = isFluid
                    ? Math.min(16000, remainingDemand)
                    : Math.min(MAX_SOLID_PREFETCH_CAP, remainingDemand);
            int desired = Math.min(Math.max(0, availInChest), Math.max(safePlanned, demandCap));
            if (desired <= safePlanned) return safePlanned;

            // 按容器真实单件毫桶数与真实堆叠上限折算所需背包格数
            int unit = isFluid ? Math.max(1, perContainerAmount) : 1;
            int safeStack = Math.max(1, maxStackSize);
            int itemsBefore = safePlanned > 0 ? (safePlanned + unit - 1) / unit : 0;
            int slotsBefore = itemsBefore > 0 ? Math.max(1, (itemsBefore + safeStack - 1) / safeStack) : 0;
            int maxAllowedSlots = slotsBefore + Math.max(0, extraSlotBudget);
            if (maxAllowedSlots <= 0) return safePlanned;

            int itemsDesired = (desired + unit - 1) / unit;
            int slotsDesired = Math.max(1, (itemsDesired + safeStack - 1) / safeStack);
            if (slotsDesired <= maxAllowedSlots) {
                return desired;
            }
            int clamped = Math.min(desired, maxAllowedSlots * safeStack * unit);
            return Math.max(safePlanned, clamped);
        }
    }

    /**
     * [FIX-034 / BUG-034]：单趟存储提取容量封顶与多波次流式投料策略（零 Minecraft 类依赖，同时覆盖储物抽屉、普通箱子与 AE2 终端）：
     * <ul>
     *   <li>根据存储容器内真实盛装物品/流体容器的 {@code maxStackSize}（如 {@code clayBucketWater@0} / {@code water_bucket} 为 {@code 1}，
     *       {@code IC2:itemFluidCell} 为 {@code 64}）与单件容量 {@code perContainerAmount}，将单趟提取量严格封顶在
     *       {@code Math.max(0, effectiveFreeSlots - 2) * maxStackSize * perContainerAmount + mergeableExistingSpace * perContainerAmount}；</li>
     *   <li>当背包可用空槽已降至安全底线（{@code <= 2} 格）且玩家随身已集齐至少 1 批完整机器输入（{@code alreadyCarried >= singleBatchMin}）时，
     *       本轮剩余缺口封顶返回 {@code 0}，直接放行玩家前往单方块/多方块机器倾倒当前波次（{@code Wave 1 -> 倾倒腾空槽位 -> Wave 2}），
     *       无缝支持 {@code 16,000L..64,000L+} 不可堆叠流体桶的分波次流式补液！</li>
     * </ul>
     */
    public static final class FetchCapacityPolicy {
        /** 单趟取物后必须保留的最低空闲主背包槽位数（供机器退回空桶/副产物周转）。 */
        public static final int MIN_SPARE_INV_SLOTS_AFTER_FETCH = 2;
        /** 可分波次流式投料的机器/补料工序单波次输入槽位估算上限。 */
        public static final int MAX_SINGLE_WAVE_INPUT_SLOTS = 12;

        private FetchCapacityPolicy() {}

        /** 根据当前有效空闲槽位、可合并半组余量、真实容器堆叠上限与首波最低批量门槛，裁算本趟允许提取的最大物料/流体量。 */
        public static int computeMaxFetchAmountForTrip(int requestedAmount,
                                                       int effectiveFreeInvSlots,
                                                       int containerMaxStackSize,
                                                       int perContainerAmount,
                                                       int mergeableExistingSpaceInInv,
                                                       int alreadyCarriedAmount,
                                                       int singleBatchMinAmount) {
            if (requestedAmount <= 0) {
                return 0;
            }
            int safeStack = Math.max(1, containerMaxStackSize);
            int safeUnit = Math.max(1, perContainerAmount);
            int safeMerge = Math.max(0, mergeableExistingSpaceInInv);
            int safeMinBatch = Math.max(1, singleBatchMinAmount);
            int usableEmptySlots = Math.max(0, effectiveFreeInvSlots - MIN_SPARE_INV_SLOTS_AFTER_FETCH);
            long maxItems = (long) usableEmptySlots * (long) safeStack + (long) safeMerge;
            if (maxItems <= 0L) {
                // 若随身已够至少 1 批机器输入，本轮不再强挤最后 2 格安全余量，立即放行去机器倾倒首波
                if (alreadyCarriedAmount >= safeMinBatch) {
                    return 0;
                }
                if (effectiveFreeInvSlots <= 0) {
                    return 0;
                }
                // 尚未凑够首波最低 1 批且仍有空槽时，紧急借用至仅留 1 格兜底以打破启动饥饿
                int emergencySlots = Math.max(1, effectiveFreeInvSlots - 1);
                maxItems = (long) emergencySlots * (long) safeStack;
            }
            long maxAmount = Math.min((long) Integer.MAX_VALUE, maxItems * (long) safeUnit);
            return (int) Math.min((long) requestedAmount, maxAmount);
        }

        /** 对支持多波次流式装填的机器/收取补料工序，将单次前置腾槽需求封顶在 {@link #MAX_SINGLE_WAVE_INPUT_SLOTS} 格。 */
        public static int clampSingleWaveSlotEstimate(int rawEstimatedSlots, boolean streamableMachineOrCollect) {
            int safeRaw = Math.max(0, rawEstimatedSlots);
            if (!streamableMachineOrCollect) {
                return safeRaw;
            }
            return Math.min(MAX_SINGLE_WAVE_INPUT_SLOTS, safeRaw);
        }

        /** 判断当前随身携带的部分输入波次是否已满足机器流式先行启动条件（工具齐全且每种原料均已集齐至少 1 批）。 */
        public static boolean canStreamPartialWaveToMachine(boolean isMachineRecipe,
                                                            boolean allToolsCarried,
                                                            boolean atLeastOneBatchCarried,
                                                            boolean allRemainingDeficitsSlotCapped) {
            return isMachineRecipe && allToolsCarried && atLeastOneBatchCarried && allRemainingDeficitsSlotCapped;
        }
    }

    /**
     * [FIX-035 / BUG-035]：全基地箱子满仓（{@code 54/54}, {@code knownFree == 0}）且玩家背包空槽耗尽时的合并卸货与防误报守卫（零 Minecraft 类依赖）：
     * <ul>
     *   <li>当所有箱子 {@code knownFree == 0} 时，允许挑选存在同种未满组槽位（{@code chestTotal % maxStack > 0}）且剩余组空间足以完整吞并玩家背包杂物堆叠的箱子，
     *       通过合并堆叠释放出完整的玩家背包空槽；</li>
     *   <li>当 {@code deposit == null} 且 {@code fetch == null}，而玩家背包内尚未凑齐启动当前工序所需的最低首波输入/工具时，
     *       立即显式报错“背包与附近存储箱均已装满”，严禁穿过 {@code fetch == null} 空手跑去打开机器误报 {@code Missing input in inventory}！</li>
     * </ul>
     */
    public static final class StorageFullGuardPolicy {
        private StorageFullGuardPolicy() {}

        public static boolean tryNextDepositChest(boolean noFittingSlot, int attemptsWithoutTransfer) {
            return noFittingSlot || attemptsWithoutTransfer > 0;
        }

        public static int depositTarget(int freeSlots, int evictableSlots, int requiredFreeSlots) {
            return Math.min(freeSlots + evictableSlots, requiredFreeSlots + 2);
        }

        /** 计算满槽位箱子中某类可堆叠物品现有的未满组槽位还能额外合并容纳多少件同类物品。 */
        public static int computePartialStackMergeRoom(int chestTotalCount, int maxStackSize) {
            if (chestTotalCount <= 0 || maxStackSize <= 1) {
                return 0;
            }
            int partialRem = chestTotalCount % maxStackSize;
            return partialRem > 0 ? (maxStackSize - partialRem) : 0;
        }

        /** 判断是否处于“无箱可卸、无物可取、随身物料不足且空闲背包槽已触底”的背包+仓储双满死锁态。 */
        public static boolean shouldAbortForFullInventoryAndStorage(boolean depositActionAvailable,
                                                                    boolean fetchActionAvailable,
                                                                    boolean readyToLaunchWithCarriedInputs,
                                                                    int freeInvSlots) {
            if (depositActionAvailable || fetchActionAvailable || readyToLaunchWithCarriedInputs) {
                return false;
            }
            return freeInvSlots <= FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH;
        }
    }

    /**
     * 可无头测试的纯 Java 收益（ROI）决策策略：对比原地等待（{@code Mode.FULL}）与往返跑路
     * + 二次开 GUI（{@code Mode.LOAD_ONLY}）的耗时，并处理邻近机器就绪时的立即抢占收取。
     */
    public static final class TravelAwareDispatchPolicy {
        public static final int INLINE_STAY_MAX_TICKS = 65;
        public static final int SOLO_INLINE_MAX_TICKS = 80;
        public static final double ADJACENT_COLLECT_RADIUS = 5.5D;
        public static final double SPRINT_BLOCKS_PER_TICK = 0.28D;
        public static final int GUI_REOPEN_OVERHEAD_TICKS = 16;

        private TravelAwareDispatchPolicy() {}

        public static int estimateRoundTripWalkTicks(double oneWayBlocks) {
            if (!Double.isFinite(oneWayBlocks)) return Integer.MAX_VALUE;
            double walkEachWay = Math.max(0.0D, oneWayBlocks - 2.5D);
            int walkTicks = (int) Math.ceil((2.0D * walkEachWay) / SPRINT_BLOCKS_PER_TICK);
            return walkTicks + GUI_REOPEN_OVERHEAD_TICKS;
        }

        public static boolean shouldRunAsync(boolean isMultiblock,
                                             boolean producesHotUnprotected,
                                             boolean isChancedOutput,
                                             boolean exceedsSingleLoadCapacity,
                                             int estimatedDurationTicks,
                                             boolean hasOtherWork,
                                             double nearestOtherWorkDistBlocks) {
            if (isMultiblock || producesHotUnprotected || isChancedOutput || exceedsSingleLoadCapacity) {
                return true;
            }
            if (!hasOtherWork) {
                return estimatedDurationTicks > SOLO_INLINE_MAX_TICKS;
            }
            if (estimatedDurationTicks > INLINE_STAY_MAX_TICKS) {
                return true;
            }
            return estimatedDurationTicks > estimateRoundTripWalkTicks(nearestOtherWorkDistBlocks);
        }

        public static final double CHAIN_COLLECT_RADIUS = 10.0D;

        public static boolean shouldPreemptWithAdjacentCollect(double collectDistBlocks, boolean machineStillWorking) {
            return !machineStillWorking && collectDistBlocks <= ADJACENT_COLLECT_RADIUS;
        }

        public static boolean shouldChainReadyCollectBeforePending(boolean isReadyToCollectNow,
                                                                   double collectDistBlocks,
                                                                   double pendingStageDistBlocks) {
            if (!isReadyToCollectNow || !Double.isFinite(collectDistBlocks)) {
                return false;
            }
            if (collectDistBlocks <= CHAIN_COLLECT_RADIUS) {
                return true;
            }
            return Double.isFinite(pendingStageDistBlocks)
                    && collectDistBlocks * 2.0D < pendingStageDistBlocks;
        }
    }

    /**
     * 可无头测试的纯 Java 匠魂冶炼炉并行熔炼防误合金守卫。
     * 禁止将容易发生合金反应的纯金属（如 铜+锡->青铜、钴+阿迪特->玛玉灵）同炉混烧，
     * 除非所有参与并行的熔化子工序全部专供同一道对应的 {@code TIC_SMELTERY_ALLOY} 合金工序。
     */
    public static final class SmelteryMeltGuardPolicy {
        private SmelteryMeltGuardPolicy() {}

        public static String resolveAllowedAlloyForMelt(ProductionPlan plan,
                                                        boolean[] completedStages,
                                                        ProductionPlan.PlannedStage meltStage) {
            if (plan == null || meltStage == null
                    || meltStage.recipe.kind != com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT) {
                return null;
            }
            String foundAlloy = null;
            for (int i = 0; i < plan.stages.size(); i++) {
                if (i == meltStage.stageIndex) continue;
                if (completedStages != null && i < completedStages.length && completedStages[i]) continue;
                ProductionPlan.PlannedStage cand = plan.stages.get(i);
                if (!cand.dependsOn.contains(meltStage.stageIndex)) continue;
                if (cand.recipe.kind != com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                    return null;
                }
                String alloyFluid = cand.recipe.primaryOutput != null
                        ? cand.recipe.primaryOutput.getSmelteryFluidName()
                        : null;
                if (alloyFluid == null || alloyFluid.isEmpty()) {
                    return null;
                }
                if (foundAlloy == null) {
                    foundAlloy = alloyFluid;
                } else if (!foundAlloy.equalsIgnoreCase(alloyFluid)) {
                    return null;
                }
            }
            return foundAlloy;
        }

        /**
         * 多匠魂冶炼炉下游亲和度解析（FIX-018 / BUG-018）：
         * 为 {@code TIC_SMELTERY_MELT} 或 {@code TIC_SMELTERY_ALLOY} 工序沿 DAG {@code dependsOn} 向下游追踪直接或经由炉内合金关联的
         * {@code TIC_CASTING_TABLE} / {@code TIC_CASTING_BASIN} 站点，返回其绑定的 {@code linkedSmelteryPos}。
         */
        public static BlockPos3 resolveDownstreamLinkedSmelteryPos(ProductionPlan plan,
                                                                   ProductionPlan.PlannedStage smelteryStage) {
            if (plan == null || smelteryStage == null) return null;
            com.gtnhrts.recipe.RecipeStep.Kind k = smelteryStage.recipe.kind;
            if (k != com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT
                    && k != com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                return smelteryStage.station != null ? smelteryStage.station.pos : null;
            }
            Set<Integer> upstreamSet = new HashSet<>();
            upstreamSet.add(smelteryStage.stageIndex);
            for (int i = smelteryStage.stageIndex + 1; i < plan.stages.size(); i++) {
                ProductionPlan.PlannedStage cand = plan.stages.get(i);
                boolean depends = false;
                for (int dep : cand.dependsOn) {
                    if (upstreamSet.contains(dep)) {
                        depends = true;
                        break;
                    }
                }
                if (!depends) continue;
                com.gtnhrts.recipe.RecipeStep.Kind ck = cand.recipe.kind;
                if (ck == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                    upstreamSet.add(cand.stageIndex);
                } else if ((ck == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE
                        || ck == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_BASIN)
                        && cand.station != null && cand.station.getLinkedSmelteryPos() != null) {
                    return cand.station.getLinkedSmelteryPos();
                }
            }
            return smelteryStage.station != null ? smelteryStage.station.pos : null;
        }

        /**
         * 计算在不超过冶炼炉液体总容量 {@code maxLiquidMb} 的前提下，本波次最多允许装入多少件该固体原料（FIX-015）。
         * 在 TConstruct {@code SmelteryLogic.heatItems()} 中，若 {@code result.amount > maxLiquid - currentLiquid}，
         * 槽内已加热到 100% 的原料会被永久挂入 {@code waitingSlots} 拒绝熔化！
         */
        public static int computeMaxFitItemsForSmelteryTank(int curTotalLiquidMb,
                                                            int alreadyQueuedWaveMb,
                                                            int perItemMb,
                                                            int maxLiquidMb,
                                                            int remainingItemsNeeded) {
            if (remainingItemsNeeded <= 0) return 0;
            if (maxLiquidMb <= 0 || perItemMb <= 0) return remainingItemsNeeded;
            int freeMb = maxLiquidMb - (Math.max(0, curTotalLiquidMb) + Math.max(0, alreadyQueuedWaveMb));
            if (freeMb < perItemMb) {
                return 0;
            }
            return Math.min(remainingItemsNeeded, freeMb / perItemMb);
        }

        /**
         * 当小型冶炼炉（如 1x1x1 容量 1440 mB）液体余量不足以继续熔化下一件原料（如第 2 份 1000 mB 玻璃粉）时，
         * 计算下游浇铸台/浇铸盆（{@code TIC_CASTING_TABLE} / {@code TIC_CASTING_BASIN}）当前可立即流式放出多少批成品以腾空炉缸（FIX-015）。
         */
        public static int computeStreamingCastSliceBatches(int curTargetFluidMb,
                                                           int castFluidPerBatchMb,
                                                           int remainingCastBatches) {
            if (castFluidPerBatchMb <= 0 || remainingCastBatches <= 0 || curTargetFluidMb < castFluidPerBatchMb) {
                return 0;
            }
            return Math.min(remainingCastBatches, curTargetFluidMb / castFluidPerBatchMb);
        }

        /**
         * 判断冶炼炉液体容量是否已处于彻底无法继续熔化下一件原料且下游无流式浇铸可泄放的容量死锁态（FIX-015）。
         */
        public static boolean isTankCapacityDeadlocked(int curTotalLiquidMb,
                                                       int nextItemMb,
                                                       int maxLiquidMb,
                                                       int drainableCastBatches) {
            return maxLiquidMb > 0
                    && nextItemMb > 0
                    && (Math.max(0, curTotalLiquidMb) + nextItemMb > maxLiquidMb)
                    && drainableCastBatches <= 0;
        }

        public static boolean canCoBatchMeltStage(java.util.Collection<String> existingSmelteryAndBatchFluids,
                                                  List<String> existingBatchStageFluids,
                                                  List<String> existingBatchAllowedAlloys,
                                                  String candidateFluid,
                                                  String candidateAllowedAlloy) {
            if (candidateFluid == null || candidateFluid.trim().isEmpty()) return false;
            if (!com.gtnhrts.compat.tinkers.TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                    existingSmelteryAndBatchFluids, candidateFluid, null)) {
                return true;
            }
            if (candidateAllowedAlloy == null || candidateAllowedAlloy.trim().isEmpty()) {
                return false;
            }
            if (com.gtnhrts.compat.tinkers.TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                    existingSmelteryAndBatchFluids, candidateFluid, candidateAllowedAlloy)) {
                return false;
            }
            if (existingBatchStageFluids != null && existingBatchAllowedAlloys != null) {
                int n = Math.min(existingBatchStageFluids.size(), existingBatchAllowedAlloys.size());
                for (int i = 0; i < n; i++) {
                    String batchFluid = existingBatchStageFluids.get(i);
                    if (batchFluid == null) continue;
                    List<String> withoutBatchFluid = new ArrayList<>();
                    if (existingSmelteryAndBatchFluids != null) {
                        for (String f : existingSmelteryAndBatchFluids) {
                            if (f != null && !f.equalsIgnoreCase(batchFluid)) {
                                withoutBatchFluid.add(f);
                            }
                        }
                    }
                    boolean participates = !com.gtnhrts.compat.tinkers.TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                            withoutBatchFluid, candidateFluid, null);
                    if (participates) {
                        String batchAllowed = existingBatchAllowedAlloys.get(i);
                        if (batchAllowed == null || !batchAllowed.equalsIgnoreCase(candidateAllowedAlloy)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        /**
         * [FIX-032]：收集在 DAG 中直接或间接依赖 {@code rootStageIdx} 的全部下游工序索引集合。
         * 上游 {@code TIC_SMELTERY_MELT} 绝不能等待依赖它自身的下游 {@code TIC_SMELTERY_ALLOY} / {@code TIC_CASTING_*} 工序先完成，
         * 否则一旦炉内存在历史残留反应液（如 {@code 48 mB molten.zinc}）就会陷入永久自我循环等待死锁！
         */
        public static Set<Integer> collectTransitiveDownstreamStages(ProductionPlan plan, int rootStageIdx) {
            if (plan == null || plan.stages == null || rootStageIdx < 0 || rootStageIdx >= plan.stages.size()) {
                return Collections.emptySet();
            }
            Set<Integer> downstream = new HashSet<>();
            boolean changed = true;
            while (changed) {
                changed = false;
                for (int i = 0; i < plan.stages.size(); i++) {
                    if (i == rootStageIdx || downstream.contains(i)) continue;
                    ProductionPlan.PlannedStage s = plan.stages.get(i);
                    for (int dep : s.dependsOn) {
                        if (dep == rootStageIdx || downstream.contains(dep)) {
                            downstream.add(i);
                            changed = true;
                            break;
                        }
                    }
                }
            }
            return downstream;
        }

        /**
         * [FIX-032]：判断当 {@code candidateMeltStageIdx}（产出 {@code candidateFluid}）面对炉内已有流体
         * {@code currentSmelteryFluids} 的意外反应风险时，是否存在**独立（非其自身下游）**的正在运行熔化波次或待浇铸消费工序
         * 即将自然消耗掉该冲突流体。若返回 {@code false}，说明冲突流体属于无人认领的历史残液，必须立即放行主工序触发排液口自动抽空！
         */
        public static boolean hasIndependentBlockingSmelteryWork(ProductionPlan plan,
                                                                 boolean[] completedStages,
                                                                 java.util.Collection<String> activeWaveFluidsOnSmeltery,
                                                                 java.util.Collection<String> currentSmelteryFluids,
                                                                 BlockPos3 smelteryPos,
                                                                 int candidateMeltStageIdx,
                                                                 String candidateFluid,
                                                                 String allowedAlloy) {
            if (plan == null || smelteryPos == null || candidateFluid == null || candidateFluid.isEmpty()) {
                return false;
            }
            if (activeWaveFluidsOnSmeltery != null && !activeWaveFluidsOnSmeltery.isEmpty()) {
                if (com.gtnhrts.compat.tinkers.TinkersRecipeBridge.wouldFluidsReactInSmeltery(
                        activeWaveFluidsOnSmeltery, candidateFluid, allowedAlloy)) {
                    return true;
                }
            }
            String conflictFluid = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.findConflictingResidualFluidInSmeltery(
                    currentSmelteryFluids, candidateFluid, allowedAlloy);
            if (conflictFluid == null || conflictFluid.isEmpty()) {
                return false;
            }
            Set<Integer> downstream = collectTransitiveDownstreamStages(plan, candidateMeltStageIdx);
            for (int i = 0; i < plan.stages.size(); i++) {
                if (i == candidateMeltStageIdx || downstream.contains(i)) continue;
                if (completedStages != null && i < completedStages.length && completedStages[i]) continue;
                ProductionPlan.PlannedStage s = plan.stages.get(i);
                if (s.station == null) continue;
                com.gtnhrts.recipe.RecipeStep.Kind k = s.recipe.kind;
                boolean sameSmeltery = (k == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY
                        && smelteryPos.equals(s.station.pos))
                        || ((k == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE
                                || k == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_BASIN)
                                && smelteryPos.equals(s.station.getLinkedSmelteryPos()));
                if (!sameSmeltery) continue;
                for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                    ItemKey ik = req.getKey();
                    if (ik != null && ik.isSmelteryFluid() && req.getValue() != null && req.getValue() > 0) {
                        if (conflictFluid.equalsIgnoreCase(ik.getSmelteryFluidName())) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }
    }

    public static boolean shouldPromoteIncompleteInlineMachineRun(ActiveMachineRun run) {
        return run != null && !run.isComplete();
    }

    /**
     * 纯可测策略（FIX-028）：当所有主生产工序（包括最终目标物品合成）已 100% 完成，
     * 仅剩前置预防性通用流体单元（UFC）补充工序（{@code stageIdx <= fluidCellBootstrapStageIndex}）发生尾数停滞时，
     * 安全收尾结项而不将已造好的主目标任务误判为整体失败（避免阻断后续投影自动放置）。
     */
    public static final class BootstrapCompletionPolicy {
        private BootstrapCompletionPolicy() {}

        /** 校验失败工序是否仅属于前置预防性 UFC 补充阶段，且其后所有主目标生产阶段均已 100% 完成。 */
        public static boolean canCompleteJobDespiteAuxiliaryBootstrapFailure(int failedStageIdx,
                                                                             int fluidCellBootstrapStageIndex,
                                                                             boolean[] completedStages) {
            if (fluidCellBootstrapStageIndex < 0 || completedStages == null || completedStages.length == 0) {
                return false;
            }
            if (failedStageIdx < 0 || failedStageIdx > fluidCellBootstrapStageIndex) {
                return false;
            }
            if (fluidCellBootstrapStageIndex >= completedStages.length - 1) {
                return false;
            }
            for (int i = fluidCellBootstrapStageIndex + 1; i < completedStages.length; i++) {
                if (!completedStages[i]) {
                    return false;
                }
            }
            return true;
        }
    }

    public static int computeMinFreeSlotsForCollect(int topUpInputSlotsNeeded, int catalystsLoadedCount) {
        int safeTopUp = Math.max(0, topUpInputSlotsNeeded);
        int safeCatalysts = Math.max(0, catalystsLoadedCount);
        return Math.max(4 + safeCatalysts, safeTopUp + safeCatalysts + 2);
    }

    public static int computeNeededCauldronWaterLevels(int batches) {
        return Math.max(1, (Math.max(1, batches) + 63) / 64);
    }

    public static int computeMinFreeSlotsForPendingStage(ProductionPlan.PlannedStage stage, int neededFetchSlots) {
        int safeFetch = Math.max(0, neededFetchSlots);
        int baseMin = Math.max(4, safeFetch + 2);
        if (stage == null || stage.recipe == null || stage.recipe.primaryOutput == null) {
            return baseMin;
        }
        if (stage.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.WATER_FILL
                && !stage.recipe.primaryOutput.isFluid()
                && !stage.recipe.primaryOutput.isSmelteryFluid()) {
            int outMaxStack = Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(stage.recipe.primaryOutput));
            int outCount = Math.max(1, stage.expectedOutputCount);
            int outputSlots = Math.max(1, (outCount + outMaxStack - 1) / outMaxStack);
            int extraExpansionSlots = (outMaxStack <= 1) ? Math.max(0, outCount - Math.max(1, safeFetch)) : 0;
            int waterFillMin = Math.min(28, Math.max(outputSlots + 1, safeFetch + extraExpansionSlots + 1));
            return Math.max(baseMin, waterFillMin);
        }
        return Math.max(baseMin, bucketSlotGrowth(stage) + FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH);
    }

    /**
     * 解析前往收取 {@code run} 时真实访问的世界坐标：
     * 对于绑定了 {@code ProductionLine} 的运行实例，测距目标取 {@code boundLine.outputPorts}
     * （优先取匹配产物的输出端口，否则回退至 {@code boundLine.outputPorts.get(0).pos}），绝不误测到 {@code inputPorts.get(0).pos}！
     */
    public static BlockPos3 resolveCollectTargetPos(ActiveMachineRun run) {
        if (run == null) return null;
        if (run.boundLine != null && !run.boundLine.outputPorts.isEmpty()) {
            if (run.stage != null && run.stage.recipe != null && run.stage.recipe.primaryOutput != null) {
                List<com.gtnhrts.lines.ProductionLine.PortBinding> matched =
                        run.boundLine.findOutputPortsFor(run.stage.recipe.primaryOutput);
                if (matched != null && !matched.isEmpty() && matched.get(0).pos != null) {
                    return matched.get(0).pos;
                }
            }
            return run.boundLine.outputPorts.get(0).pos;
        }
        return run.assignedStation != null ? run.assignedStation.pos : null;
    }

    public static double computeCollectDistanceBlocks(ActiveMachineRun run, BlockPos3 fromPos) {
        BlockPos3 targetPos = resolveCollectTargetPos(run);
        if (targetPos == null) return Double.POSITIVE_INFINITY;
        if (WorldStation.isZeroWalkVirtualStorage(targetPos)) return 0.0D;
        if (fromPos == null || WorldStation.isZeroWalkVirtualStorage(fromPos)) return 0.0D;
        return Math.sqrt(targetPos.distSq(fromPos));
    }

    /**
     * 可无头测试的纯 Java 非机器工作站实时就近选择器
     * （适用于 {@code CRAFTING_STATION}、{@code CAULDRON}、{@code WATER_SOURCE}、{@code TIC_*}）。
     */
    public static final class StationSelectionPolicy {
        public static final double TIC_CRAFTING_STATION_PREF_MARGIN = 8.0D;

        private StationSelectionPolicy() {}

        public static WorldStation selectNearestNonMachineStation(List<WorldStation> candidates,
                                                                  ProductionPlan.PlannedStage stage,
                                                                  BlockPos3 feet,
                                                                  BlockPos3 openCraftingPos,
                                                                  Set<BlockPos3> occupiedPositions) {
            if (stage == null) return null;
            if (stage.recipe.isCraftingRecipe()) {
                // 1. 若屏幕上已经打开了工作站 GUI，立即就地复用（0 走位、0 重新开窗）！
                if (openCraftingPos != null
                        && (occupiedPositions == null || !occupiedPositions.contains(openCraftingPos))) {
                    if (candidates != null) {
                        for (WorldStation cand : candidates) {
                            if (cand != null && cand.type == StationType.CRAFTING_STATION
                                    && openCraftingPos.equals(cand.pos)
                                    && cand.supportsMachine(stage.recipe.machineId, stage.recipe.minTier,
                                            stage.recipe.requiredHeat, stage.recipe.requiresCleanroom)) {
                                return cand;
                            }
                        }
                    }
                    if (stage.station != null && openCraftingPos.equals(stage.station.pos)) {
                        return stage.station;
                    }
                }
                // 2. 纯 2x2 背包手搓配方且当前未打开工作站 -> 保持为 null（0 走位随身合成）
                if (stage.station == null) {
                    return null;
                }
                // 3. 选取距玩家当前脚下最近的可用工作台，仅当匠魂工作站距最近普通工作台 <= 8m 时优先选匠魂工作站！
                WorldStation bestAny = null;
                double bestAnyDist = Double.MAX_VALUE;
                WorldStation bestTic = null;
                double bestTicDist = Double.MAX_VALUE;
                if (candidates != null) {
                    for (WorldStation cand : candidates) {
                        if (cand == null || cand.type != StationType.CRAFTING_STATION) continue;
                        if (occupiedPositions != null && occupiedPositions.contains(cand.pos)) continue;
                        if (!cand.supportsMachine(stage.recipe.machineId, stage.recipe.minTier,
                                stage.recipe.requiredHeat, stage.recipe.requiresCleanroom)) {
                            continue;
                        }
                        double d = feet != null ? Math.sqrt(cand.pos.distSq(feet)) : 0.0D;
                        if (d < bestAnyDist - 1.0E-6D
                                || (Math.abs(d - bestAnyDist) <= 1.0E-6D
                                        && cand.isTinkersCraftingStation()
                                        && (bestAny == null || !bestAny.isTinkersCraftingStation()))) {
                            bestAny = cand;
                            bestAnyDist = d;
                        }
                        if (cand.isTinkersCraftingStation() && d < bestTicDist - 1.0E-6D) {
                            bestTic = cand;
                            bestTicDist = d;
                        }
                    }
                }
                if (bestTic != null && bestAny != null
                        && bestTicDist <= bestAnyDist + TIC_CRAFTING_STATION_PREF_MARGIN + 1.0E-6D) {
                    return bestTic;
                }
                if (bestAny != null) {
                    return bestAny;
                }
                return (occupiedPositions != null && occupiedPositions.contains(stage.station.pos)) ? null : stage.station;
            }

            if (stage.station == null) return null;
            com.gtnhrts.recipe.RecipeStep.Kind kind = stage.recipe.kind;
            // 匠魂冶炼炉控制器的流体状态及自动化产线（ProductionLine）均与各自特定控制器/产线强绑定
            if (kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT
                    || kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY
                    || kind == com.gtnhrts.recipe.RecipeStep.Kind.CHISEL
                    || stage.recipe.isProductionLineRecipe()) {
                return (occupiedPositions != null && occupiedPositions.contains(stage.station.pos)) ? null : stage.station;
            }

            boolean isCasting = (kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE
                    || kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_BASIN);
            BlockPos3 reqSmeltery = isCasting ? stage.station.getLinkedSmelteryPos() : null;

            WorldStation best = null;
            double bestDist = Double.MAX_VALUE;
            if (candidates != null) {
                for (WorldStation cand : candidates) {
                    if (cand == null) continue;
                    if (occupiedPositions != null && occupiedPositions.contains(cand.pos)) continue;
                    if (!cand.supportsMachine(stage.recipe.machineId, stage.recipe.minTier,
                            stage.recipe.requiredHeat, stage.recipe.requiresCleanroom)) {
                        continue;
                    }
                    if (isCasting && !java.util.Objects.equals(cand.getLinkedSmelteryPos(), reqSmeltery)) {
                        continue;
                    }
                    double d = feet != null ? Math.sqrt(cand.pos.distSq(feet)) : 0.0D;
                    if (d < bestDist - 1.0E-6D) {
                        bestDist = d;
                        best = cand;
                    }
                }
            }
            if (best != null) return best;
            return (occupiedPositions != null && occupiedPositions.contains(stage.station.pos)) ? null : stage.station;
        }

        /**
         * 校验候选并行机器站点 {@code candidate} 在机器类型、电压/炉温/超净间、编程电路、固体输入槽、副产物输出槽位下标
         * （{@code primaryOutputSlotIndex < getItemOutputSlots()}）及多方块输入/输出仓室上是否完全具备运行 {@code stage} 的物理资格（零 Minecraft 类依赖，FIX-042）。
         */
        public static boolean canPeerStationExecuteStage(WorldStation candidate, ProductionPlan.PlannedStage stage) {
            if (candidate == null || stage == null || stage.recipe == null) {
                return false;
            }
            com.gtnhrts.recipe.RecipeStep recipe = stage.recipe;
            if (!candidate.supportsMachine(recipe.machineId, recipe.minTier, recipe.requiredHeat, recipe.requiresCleanroom)) {
                return false;
            }
            if (!candidate.supportsCircuit(recipe.requiredCircuit)) {
                return false;
            }
            int fluidIn = 0;
            int solidIn = 0;
            for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
                ItemKey k = e.getKey();
                int qty = e.getValue() != null ? e.getValue() : 0;
                if (k == null || qty <= 0 || k.isSmelteryFluid()) continue;
                if (k.isFluid()) {
                    fluidIn++;
                } else {
                    solidIn++;
                }
            }
            if (solidIn > 0 && com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy
                    .hasAppendedInventoryOnlyEmptyContainer(recipe.recipeId)) {
                solidIn--;
            }
            int itemIn = solidIn + stage.requiredTools.size();
            int fluidOut;
            if (recipe.actualFluidOutputSlots >= 0) {
                fluidOut = recipe.actualFluidOutputSlots;
            } else {
                fluidOut = (recipe.primaryOutput != null && recipe.primaryOutput.isFluid()) ? 1 : 0;
                for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : recipe.extraOutputs) {
                    if (ex != null && ex.item != null && ex.item.isFluid()) fluidOut++;
                }
            }
            boolean primaryIsFluid = recipe.primaryOutput != null && recipe.primaryOutput.isFluid();
            int itemOut = primaryIsFluid ? 0 : 1;
            for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : recipe.extraOutputs) {
                if (ex != null && ex.item != null && !ex.item.isFluid()) itemOut++;
            }
            return candidate.supportsPhysicalCapacity(
                    fluidIn, fluidOut, itemIn, itemOut,
                    recipe.requiredCircuit, primaryIsFluid, recipe.primaryOutputSlotIndex);
        }
    }

    public void setPauseNewDispatches(boolean pause) {
        this.pauseNewDispatches = pause;
    }

    public boolean isPauseNewDispatches() {
        return pauseNewDispatches;
    }

    /** 当玩家通过 F6 手动暂停，或任务因等待熔炉烧制而自动挂起时返回 true（Bug #15）。 */
    public boolean isPausedOrSuspended() {
        return state == State.RUNNING && (userPaused || furnaceSuspended);
    }

    public boolean isUserPaused() {
        return userPaused;
    }

    public boolean isFurnaceSuspended() {
        return furnaceSuspended;
    }

    public boolean isFurnaceReadyForResume() {
        return furnaceSuspended && furnaceReadyNotified;
    }

    /** 更新熔炉后台挂起标志位（支持无头环境下安全验证状态与 HUD 显示）。 */
    public void setFurnaceSuspendedState(boolean suspended, boolean readyNotified) {
        this.furnaceSuspended = suspended;
        this.furnaceReadyNotified = suspended && readyNotified;
    }

    /** 暂停当前的走位与 GUI 交互动作，但不丢弃任务进度或正在燃烧的熔炉状态（Bug #15）。 */
    public void pauseByUser(Minecraft mc) {
        if (state != State.RUNNING) return;
        userPaused = true;
        offloadForFetchStage = -1;
        if (activeStep != null) {
            activeStep.cancel(mc);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = false;
            activeStepIsCollect = false;
        }
        currentSweepVisitedChests.clear();
        exhaustedStoragesForKey.clear();
        currentSweepStops = 0;
        stickyFetchStageIdx = -1;
        closeOpenCraftingStationIfAny(mc);
        highlightedTarget = null;
        try {
            com.gtnhrts.baritone.BaritoneEngine.get().cancel();
        } catch (Throwable ignored) {}
    }

    /** 从 F6 用户手动暂停或熔炉烧制后台自动挂起状态恢复运行（Bug #15 & FIX-009）。 */
    public void resumeFromPause() {
        userPaused = false;
        furnaceSuspended = false;
        furnaceReadyNotified = false;
        furnaceWaitIdleTicks = 0;
        furnaceOvertimeSuspendedTicks = 0;
        postResumeGraceTicks = FurnaceSuspendPolicy.POST_RESUME_GRACE_TICKS;
        fullDepositChests.clear();
        lastDepositZeroTick = -1000L;
        consecutiveZeroFetchTicks = 0;
        currentSweepVisitedChests.clear();
        exhaustedStoragesForKey.clear();
        currentSweepStops = 0;
        // FIX-009：将所有运行中机器的 lastVisitTick 回拨至少 80 tick，使刚解除熔炉挂起的机器立即满足访问冷却门槛并前往验货收取
        long nudgeVisitTick = Math.max(0L, jobTick - 80L);
        for (ActiveMachineRun r : runningStages.values()) {
            if (r != null && r.lastVisitTick > nudgeVisitTick) {
                r.lastVisitTick = nudgeVisitTick;
            }
        }
    }

    public ProductionJob(ProductionPlan plan) {
        this(plan, Collections.emptyMap());
    }

    ProductionJob(ProductionPlan plan, Map<String, String> previouslyConfirmed) {
        this.plan = plan;
        this.confirmedRecipes.putAll(previouslyConfirmed);
        this.completedStages = new boolean[plan.stages.size()];
        if (!plan.success) {
            this.state = State.FAILED;
            this.failureReason = plan.availabilitySummary();
        } else if (plan.stages.isEmpty()) {
            this.state = State.COMPLETED;
        }
    }

    public ProductionPlan getPlan() {
        return plan;
    }

    Map<String, String> getConfirmedRecipes() {
        return Collections.unmodifiableMap(confirmedRecipes);
    }

    /** 只有目标配方也已实际完工，才把这条路线提供给后续订单。 */
    Map<String, String> getSuccessfulRoute() {
        if (state != State.COMPLETED || plan.rootTree == null || plan.rootTree.recipe == null) {
            return Collections.emptyMap();
        }
        String rootPin = confirmedRecipes.get(plan.target.canonicalKey());
        if (rootPin == null || !PinnedRecipeSpec.matchesExactRecipe(plan.rootTree.recipe, rootPin)) {
            return Collections.emptyMap();
        }
        return getConfirmedRecipes();
    }

    /** 返回已完成工序数量（用于向后兼容进度指示器显示）。 */
    public int getCurrentStageIndex() {
        return completedCount;
    }

    public int getCompletedStageCount() {
        return completedCount;
    }

    public int getRunningMachineCount() {
        return runningStages.size();
    }

    public List<ActiveMachineRun> getRunningRunsSnapshot() {
        return new ArrayList<>(runningStages.values());
    }

    public boolean isStageCompleted(int stageIdx) {
        return stageIdx >= 0 && stageIdx < completedStages.length && completedStages[stageIdx];
    }

    public boolean isStageRunning(int stageIdx) {
        return runningStages.containsKey(stageIdx) || activeSmelteryMelts.containsKey(stageIdx);
    }

    private int countCurrentlyMeltingItemsOn(BlockPos3 smelteryPos) {
        int sum = 0;
        for (ActiveSmelteryMelt m : activeSmelteryMelts.values()) {
            if (m.waveMelting && smelteryPos.equals(m.smelteryPos)) {
                sum += m.currentWaveItems;
            }
        }
        return sum;
    }

    public State getState() {
        return state;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public BlockPos3 getHighlightedTarget() {
        return highlightedTarget;
    }

    private static String safeStopKeyLabel() {
        try {
            String lbl = com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel();
            if (lbl != null && !lbl.isEmpty()) return lbl;
        } catch (Throwable ignored) {}
        return "P";
    }

    public String getCurrentStepText() {
        if (state == State.COMPLETED) {
            return RtsI18n.trf("gtnhrts.job.completed", "Completed: %dx %s", plan.targetCount, plan.target.displayName);
        }
        if (state == State.FAILED) {
            return RtsI18n.trf("gtnhrts.job.failed", "Failed: %s", failureReason);
        }
        if (state == State.CANCELED) {
            return RtsI18n.tr("gtnhrts.job.canceled", "Canceled");
        }
        if (userPaused) {
            String keyLbl = safeStopKeyLabel();
            return RtsI18n.zhEn("已暂停 · 按 [" + keyLbl + "] 继续", "Paused · Press [" + keyLbl + "] to resume");
        }
        if (furnaceSuspended) {
            String keyLbl = safeStopKeyLabel();
            if (furnaceReadyNotified) {
                return RtsI18n.zhEn(
                        "烧制已完成 · 按 [" + keyLbl + "] 继续收集",
                        "Smelting complete · Press [" + keyLbl + "] to collect");
            }
            long maxRemTicks = 0L;
            for (ActiveMachineRun r : runningStages.values()) {
                long rem = r.estimateRemainingTicks(jobTick);
                if (rem > maxRemTicks) maxRemTicks = rem;
            }
            long secs = Math.max(1L, (maxRemTicks + 19L) / 20L);
            return RtsI18n.zhEn(
                    "熔炉烧制挂起中（约 " + secs + " 秒）· 按 [" + keyLbl + "] 继续",
                    "Furnace smelting suspended (~" + secs + "s) · Press [" + keyLbl + "] to resume");
        }
        if (activeStep != null) {
            return activeStep.getStatusText();
        }
        if (!runningStages.isEmpty()) {
            StringBuilder sb = new StringBuilder(RtsI18n.trf("gtnhrts.job.parallel_prefix", "Parallel (%d running): ", runningStages.size()));
            int shown = 0;
            for (ActiveMachineRun r : runningStages.values()) {
                if (shown > 0) sb.append(", ");
                WorldStation ws = r.assignedStation != null ? r.assignedStation : r.stage.station;
                sb.append(ws != null ? ws.displayName : "#" + (r.stage.stageIndex + 1));
                if (++shown >= 3) break;
            }
            return sb.toString();
        }
        if (!activeSmelteryMelts.isEmpty()) {
            StringBuilder sb = new StringBuilder(RtsI18n.trf("gtnhrts.job.smeltery_parallel", "Smeltery melting (%d in parallel): ", activeSmelteryMelts.size()));
            int shown = 0;
            for (ActiveSmelteryMelt m : activeSmelteryMelts.values()) {
                if (shown > 0) sb.append(", ");
                sb.append(m.stage.recipe.primaryOutput.displayName);
                if (++shown >= 3) break;
            }
            return sb.toString();
        }
        return RtsI18n.tr("gtnhrts.job.dispatching", "Dispatching next stage...");
    }

    public void tick(Minecraft mc) {
        if (state != State.RUNNING) return;
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return;
        jobTick++;

        // 持续实时观测每一台异步运行中机器与匠魂冶炼炉熔化任务的 TileEntity 激活状态
        for (ActiveMachineRun run : runningStages.values()) {
            run.updateActivity(mc);
        }
        if (!updateActiveSmelteryMelts(mc)) {
            return;
        }

        if (activeStep == null) {
            if (completedCount >= plan.stages.size()) {
                closeOpenCraftingStationIfAny(mc);
                highlightedTarget = null;
                state = State.COMPLETED;
                return;
            }
            // Bug #107：若概率产出工序此前因等待并行兄弟工序而欠产挂起，且如今所有兄弟工序均已完成，
            // 立即触发干净的差额重规划，完整保留所有已合成完毕的并行分支产物！
            if (runningStages.size() == 1 && activeSmelteryMelts.isEmpty()) {
                ActiveMachineRun only = runningStages.values().iterator().next();
                if (only != null && only.chancedShortfall && !only.isComplete()) {
                    triggerChancedDeficitReplan(only);
                    return;
                }
            }
            // Bug #15 & FIX-009：处于用户暂停（F6）或等待熔炉烧制自动挂起期间，仅保留轻量级后台状态监控；
            // 一旦检测到熔炉全部烧完（或预估耗时超时需开箱核验/补燃），立即自动解除挂起并无缝派发收料动作！
            if (userPaused || furnaceSuspended) {
                monitorSuspendedFurnaces(mc);
                if (userPaused || furnaceSuspended) {
                    return;
                }
            }
            if (postResumeGraceTicks > 0) {
                // 递减恢复后防重挂起宽限期计数器
                postResumeGraceTicks--;
            }
            if (craftAfterDeposit != null) {
                if (countFreeMainInvSlots(mc) == 0) {
                    offloadForFetchStage = craftAfterDepositStage;
                    continueOffloadForFetch(mc);
                    return;
                }
                CraftStationAction craft = craftAfterDeposit;
                craftAfterDeposit = null;
                startStep(craft, craftAfterDepositStage, false, false, craft.getStation() == null ? null : craft.getStation().pos);
                return;
            }
            dispatchNextAction(mc);
            if (activeStep == null) {
                if (runningStages.isEmpty() && activeSmelteryMelts.isEmpty() && !pauseNewDispatches) {
                    idleZeroRunningTicks++;
                    idleFinishedRunningTicks = 0;
                    furnaceWaitIdleTicks = 0;
                    if (idleZeroRunningTicks >= 60) {
                        diagnoseAndFailIdleStall(mc);
                    }
                } else if (!runningStages.isEmpty() && !pauseNewDispatches) {
                    idleZeroRunningTicks = 0;
                    boolean anyStillWorking = false;
                    boolean anyFluidOutputStage = false;
                    boolean anyFurnaceOrSmelter = false;
                    long maxRemainingTicks = 0L;
                    for (ActiveMachineRun r : runningStages.values()) {
                        boolean working = r.isWorkingInWorld(mc) || r.isProductionLineRun();
                        if (working) {
                            anyStillWorking = true;
                        }
                        if (r.stage != null && r.stage.recipe.primaryOutput.isFluid()) {
                            anyFluidOutputStage = true;
                        }
                        if (r.stage != null && (r.stage.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.SMELTING
                                || (r.assignedStation != null && r.assignedStation.type == StationType.VANILLA_FURNACE))) {
                            anyFurnaceOrSmelter = true;
                            long rem = r.estimateRemainingTicks(jobTick);
                            if (rem > maxRemainingTicks) maxRemainingTicks = rem;
                        }
                    }
                    // Bug #15 & FIX-009：非自动化看门狗会话且不在恢复宽限期内时，若仅剩慢速熔炉等待，可临时挂起释放视角；
                    // 烧制完成或倒计时结束时由 monitorSuspendedFurnaces 自动恢复收集，彻底杜绝无限卡在挂起提示！
                    if (anyFurnaceOrSmelter && anyStillWorking && !anyFluidOutputStage) {
                        furnaceWaitIdleTicks++;
                        if (FurnaceSuspendPolicy.shouldAutoSuspendSession(
                                false, true, maxRemainingTicks, furnaceWaitIdleTicks,
                                com.gtnhrts.client.AutoInputGuard.watchLocked, postResumeGraceTicks)) {
                            furnaceSuspended = true;
                            furnaceReadyNotified = false;
                            furnaceOvertimeSuspendedTicks = 0;
                            closeOpenCraftingStationIfAny(mc);
                            long secs = Math.max(1L, (maxRemainingTicks + 19L) / 20L);
                            String keyLbl = com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel();
                            String msg = RtsI18n.zhEn(
                                    "熔炉烧制中（约 " + secs + " 秒），任务已挂起释放视角 · 烧好后提醒，按 [" + keyLbl + "] 可继续",
                                    "Furnace smelting (~" + secs + "s); task suspended & camera released · Press [" + keyLbl + "] to resume");
                            com.gtnhrts.ui.island.MuoniumIslandBridge.publishNotice(
                                    RtsI18n.zhEn("熔炉挂起", "Furnace Suspended"),
                                    RtsI18n.zhEn("约 " + secs + " 秒 · 按[" + keyLbl + "]继续",
                                            "~" + secs + "s · Press [" + keyLbl + "] to resume"),
                                    "info");
                            com.gtnhrts.ui.screen.Builder3DHud.postGlobalToast(msg);
                            TaskManager.sendChat(net.minecraft.util.EnumChatFormatting.AQUA + "[GTNH-RTS] " + msg);
                            return;
                        }
                    } else {
                        furnaceWaitIdleTicks = 0;
                    }
                    // FIX-029 / FIX-031：所有在途机器与冶炼炉均已停机但连续 200 tick 无法派发任何收料进展时，
                    // 立即识别空流体单元耗尽或零进展收料死锁并快速失败，交由 TaskManager 自动触发重规划补做空单元！
                    if (!anyStillWorking && activeSmelteryMelts.isEmpty()) {
                        idleFinishedRunningTicks++;
                        if (idleFinishedRunningTicks >= 200) {
                            closeOpenCraftingStationIfAny(mc);
                            int emptyUfc = countTotalEmptyUniversalCells(mc);
                            failureReason = emptyUfc <= 1
                                    ? ("Deadlocked with " + runningStages.size()
                                            + " finished stage(s) unable to drain; out of empty Fluid Cells")
                                    : ("ZERO-PROGRESS COLLECT DEADLOCK: " + runningStages.size()
                                            + " stopped machine(s) unable to collect (emptyUfc=" + emptyUfc + ")");
                            GtnhRtsMod.LOG.error("[ParallelJob] IDLE-FINISHED DEADLOCK: {}", failureReason);
                            state = State.FAILED;
                        }
                    } else {
                        idleFinishedRunningTicks = 0;
                    }
                } else {
                    idleZeroRunningTicks = 0;
                    idleFinishedRunningTicks = 0;
                    furnaceWaitIdleTicks = 0;
                }
                // 所有待执行工序均依赖当前仍在积极加工中的运行态机器
                return;
            }
            idleZeroRunningTicks = 0;
            idleFinishedRunningTicks = 0;
            furnaceWaitIdleTicks = 0;
        }

        IExecutionStep.Status st = activeStep.tick(mc);
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof CraftStationAction
                && ((CraftStationAction) activeStep).needsStorageSpace()) {
            CraftStationAction blocked = (CraftStationAction) activeStep;
            craftAfterDeposit = blocked.resumeAfterDeposit();
            craftAfterDepositStage = activeStepStageIdx;
            openCraftingStationPos = null;
            activeStep = null;
            offloadForFetchStage = craftAfterDepositStage;
            continueOffloadForFetch(mc);
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof StorageDepositAction && offloadForFetchStage >= 0) {
            fullDepositChests.add(((StorageDepositAction) activeStep).getChestPos());
            activeStep.cancel(mc);
            activeStep = null;
            continueOffloadForFetch(mc);
            return;
        }
        if (st == IExecutionStep.Status.FAILED && activeStep instanceof StorageFetchAction
                && ((StorageFetchAction) activeStep).stoppedByInventorySpace()) {
            StorageFetchAction blocked = (StorageFetchAction) activeStep;
            int stageIdx = blocked.getRequestingStage();
            blocked.cancel(mc);
            activeStep = null;
            currentSweepVisitedChests.clear();
            currentSweepStops = 0;
            offloadForFetchStage = stageIdx;
            continueOffloadForFetch(mc);
            return;
        }
        if (st == IExecutionStep.Status.DONE || (st == IExecutionStep.Status.FAILED
                && activeStep instanceof StorageFetchAction && ((StorageFetchAction) activeStep).canTryOtherStorage())) {
            onActiveStepDone(mc);
        } else if (st == IExecutionStep.Status.FAILED) {
            // 先暂存失败原因与工序索引并在清理现场后交由 BootstrapCompletionPolicy 判定是否可忽略辅助启动阶段错误
            String stepErr = activeStep.getFailureReason();
            int failedIdx = activeStepStageIdx;
            activeStep.cancel(mc);
            closeOpenCraftingStationIfAny(mc);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = false;
            activeStepIsCollect = false;
            highlightedTarget = null;
            // FIX-028：若所有主目标生产工序均已完工，仅辅助性的预防性 UFC 制作工序在尾声失败，则直接安全结项
            if (BootstrapCompletionPolicy.canCompleteJobDespiteAuxiliaryBootstrapFailure(
                    failedIdx, plan.fluidCellBootstrapStageIndex, completedStages)) {
                GtnhRtsMod.LOG.warn("[ParallelJob] Auxiliary UFC bootstrap stage #{} failed ({}) after all main target stages completed — completing job cleanly",
                        failedIdx + 1, stepErr);
                runningStages.clear();
                for (int i = 0; i <= plan.fluidCellBootstrapStageIndex && i < completedStages.length; i++) {
                    if (!completedStages[i]) {
                        completedStages[i] = true;
                        completedCount++;
                    }
                }
                state = State.COMPLETED;
                return;
            }
            failureReason = stepErr;
            GtnhRtsMod.LOG.error("[ParallelJob] Active step FAILED (stageIdx={}): {}", failedIdx, failureReason);
            state = State.FAILED;
        }
    }

    private boolean updateActiveSmelteryMelts(Minecraft mc) {
        if (activeSmelteryMelts.isEmpty()) return true;
        List<Integer> completedNow = null;
        for (Map.Entry<Integer, ActiveSmelteryMelt> entry : activeSmelteryMelts.entrySet()) {
            ActiveSmelteryMelt melt = entry.getValue();
            if (!melt.waveMelting) continue;
            TileEntity te = mc.theWorld.getTileEntity(melt.smelteryPos.x, melt.smelteryPos.y, melt.smelteryPos.z);
            if (te == null || !com.gtnhrts.compat.tinkers.TinkersRecipeBridge.isValidSmeltery(te)) {
                failureReason = "Smeltery @" + melt.smelteryPos + " is no longer valid during melting";
                GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                state = State.FAILED;
                return false;
            }
            long elapsed = jobTick - melt.waveStartTick;
            int curFluid = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFluidAmount(te, melt.fluidName);
            int curTotal = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryTotalLiquid(te);
            long expectedDelta = (long) melt.currentWaveItems * melt.expectedPerItemMb;
            boolean hasUnmelted = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.hasSmelteryUnmeltedItems(te);
            int alloyGain = TinkersSmelteryAction.allowedAlloyGain(te, melt.allowedAlloy, melt.fluidsSnapshotBefore);

            if (elapsed >= 15 && TinkersSmelteryAction.isMeltWaveComplete(melt.fluidBeforeWave, curFluid,
                    melt.pouredDuringWaveMb, expectedDelta, hasUnmelted, alloyGain)) {
                melt.waveMelting = false;
                GtnhRtsMod.LOG.info("[SmelteryMelt] Async wave melted ({}x -> {} mB {}, total={} mB) [{}/{}]",
                        melt.currentWaveItems, curFluid, melt.fluidName, curTotal,
                        melt.itemsLoadedTotal, melt.stage.batches);
                if (melt.itemsLoadedTotal >= melt.stage.batches) {
                    if (completedNow == null) completedNow = new ArrayList<>(2);
                    completedNow.add(entry.getKey());
                }
                continue;
            }

            // Bug #87：逐 tick 追踪熔融液体增量（而非仅对比 totalLiquidBeforeWave！）以及实时燃料余量 fuelAmount，
            // 确保即便首块金属锭已熔化，波次中途岩浆耗尽也能被立即捕获！
            boolean liquidGrewSinceLastTick = curTotal > melt.lastObservedTotalLiquid;
            if (liquidGrewSinceLastTick) {
                melt.lastObservedTotalLiquid = curTotal;
                melt.noFuelTicks = 0;
            } else if (hasUnmelted && (!com.gtnhrts.compat.tinkers.TinkersRecipeBridge.isSmelteryActive(te)
                    || com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFuelAmount(te) <= 0)) {
                melt.noFuelTicks++;
                if (melt.noFuelTicks > 200) {
                    int fuel = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFuelAmount(te);
                    failureReason = "Smeltery @" + melt.smelteryPos + " is not heating (fuel=" + fuel
                            + " mB; refill Lava in Seared Tank)";
                    GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                    state = State.FAILED;
                    return false;
                }
            } else {
                melt.noFuelTicks = 0;
            }
            // FIX-015：若炉内固体持续 >100 tick 未熔化且下一件熔出量将超出炉缸上限，优先派发流式分批浇铸泄放炉液；若无路可泄则快速报错
            int maxLiq = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryMaxLiquid(te);
            if (elapsed > 100 && hasUnmelted
                    && SmelteryMeltGuardPolicy.isTankCapacityDeadlocked(curTotal, melt.expectedPerItemMb, maxLiq, 0)) {
                if (activeStep == null && tryDispatchStreamingCastDrain(mc, melt.stage, melt.smelteryPos, te)) {
                    continue;
                }
                if (activeStep == null) {
                    failureReason = "Smeltery @" + melt.smelteryPos + " tank capacity full ("
                            + curTotal + " + " + melt.expectedPerItemMb + " > " + maxLiq
                            + " mB; drain residual fluid or add another Seared Brick wall layer)";
                    GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                    state = State.FAILED;
                    return false;
                }
            }
            if (elapsed > 6000) {
                failureReason = "Timed out melting " + melt.stage.recipe.primaryOutput.displayName + " in Smeltery @" + melt.smelteryPos;
                GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                state = State.FAILED;
                return false;
            }
        }
        if (completedNow != null) {
            for (int idx : completedNow) {
                activeSmelteryMelts.remove(idx);
                markStageCompleted(idx);
            }
        }
        return true;
    }

    private void onActiveStepDone(Minecraft mc) {
        IExecutionStep finished = activeStep;
        int idx = activeStepStageIdx;
        boolean wasLoad = activeStepIsLoad;
        boolean wasCollect = activeStepIsCollect;

        activeStep = null;
        activeStepStageIdx = -1;
        activeStepIsLoad = false;
        activeStepIsCollect = false;

        if (finished instanceof StorageFetchAction) {
            StorageFetchAction fetchDone = (StorageFetchAction) finished;
            BlockPos3 fetchedPos = fetchDone.getChestPos();
            if (fetchedPos != null) {
                currentSweepVisitedChests.add(fetchedPos);
                // FIX-044：若本次在背包仍有空间的正常扫描收尾后，该容器对某些请求键仍未能提供完所需数量，
                // 将该容器标记为对应请求键的已耗尽存储，使下一 tick 立即改访其他箱子或进入缺料重规划，永不在同一箱子上死循环开关！
                for (ItemKey exKey : fetchDone.getStorageExhaustedKeys()) {
                    if (exKey != null) {
                        exhaustedStoragesForKey
                                .computeIfAbsent(exKey, k -> new java.util.LinkedHashSet<>())
                                .add(fetchedPos);
                    }
                }
            }
            if (fetchDone.getTotalFetchedCount() > 0) {
                fullDepositChests.remove(fetchedPos);
                consecutiveZeroFetchTicks = 0;
            } else {
                consecutiveZeroFetchTicks++;
                if (consecutiveZeroFetchTicks >= 2) {
                    stickyFetchStageIdx = -1;
                }
            }
            // 多箱连扫：在横跨基地跑向机器房之前，立即串联顺路打开附近（<= 14m 或零走位虚拟存储）
            // 存有剩余必取缺口或后续工序输入/工具/通用流体单元（UFC）的可读箱子与抽屉！
            StorageFetchAction chainedSweep = fetchDone.stoppedByInventorySpace() ? null : tryCreateChainedSweepFetch(mc);
            if (chainedSweep != null) {
                currentSweepStops++;
                startStep(chainedSweep, -1, false, false, chainedSweep.getChestPos());
                return;
            }
            currentSweepVisitedChests.clear();
            currentSweepStops = 0;
            return;
        }
        if (finished instanceof FluidDisposeAction) {
            FluidDisposeAction disp = (FluidDisposeAction) finished;
            if (disp.getEmptiedCount() <= 0) {
                undisposableFluids.add(disp.getFluidName().toLowerCase());
                GtnhRtsMod.LOG.info("[ParallelJob] Marking {} as non-disposable at Fluid Trash Can to avoid retry loops", disp.getFluidName());
            }
            return; // 已将多余副产物流体单元排空回收为空通用流体单元（UFC）！
        }
        if (finished instanceof StorageDepositAction) {
            StorageDepositAction dep = (StorageDepositAction) finished;
            if (dep.getDepositedCount() > 0 && dep.getChestPos() != null && !exhaustedStoragesForKey.isEmpty()) {
                // FIX-044：有新物品卸入该箱子后，解除该箱子的已耗尽标记以便后续工序可重新读取新存入物料
                for (Set<BlockPos3> set : exhaustedStoragesForKey.values()) {
                    if (set != null) {
                        set.remove(dep.getChestPos());
                    }
                }
                exhaustedStoragesForKey.entrySet().removeIf(e -> e.getValue() == null || e.getValue().isEmpty());
            }
            if (dep.getDepositedCount() == 0) {
                if (offloadForFetchStage >= 0 || StorageFullGuardPolicy.tryNextDepositChest(dep.hadNoFittingSlot(), dep.getDepositAttempts())) {
                    fullDepositChests.add(dep.getChestPos());
                    GtnhRtsMod.LOG.info("[ParallelJob] No items accepted at {}, trying other storage", dep.getChestPos());
                } else {
                    // 没有可移动的物品，换箱也无法腾出背包空间。
                    lastDepositZeroTick = jobTick;
                }
            }
            if (offloadForFetchStage >= 0) {
                if (dep.getDepositedCount() > 0) {
                    offloadForFetchStage = -1;
                } else {
                    // 未腾出空间时直接处理下一个箱子，别再跑回原料箱试取。
                    continueOffloadForFetch(mc);
                }
            }
            return;
        }

        if (finished instanceof com.gtnhrts.execution.actions.TinkersSmelteryAction) {
            com.gtnhrts.execution.actions.TinkersSmelteryAction sm =
                    (com.gtnhrts.execution.actions.TinkersSmelteryAction) finished;
            // 浇铸可能先行腾出炉容。已经取走的同炉同种金属仍属于这波熔炼的实得产量。
            if (sm.getPouredMb() > 0) {
                for (ActiveSmelteryMelt melt : activeSmelteryMelts.values()) {
                    if (melt.waveMelting && melt.smelteryPos.equals(sm.getSmelteryPos())
                            && melt.fluidName.equalsIgnoreCase(sm.getCastFluidName())) {
                        melt.pouredDuringWaveMb += sm.getPouredMb();
                    }
                }
            }
            // FIX-015：累加小型冶炼炉流式分批浇铸进度；仅当累计浇铸批次数达到该工序总批次数时才正式标记工序完成
            if (sm.isStreamingCastSlice() && idx >= 0 && idx < plan.stages.size()) {
                int totalPoured = streamingCastBatchesDone.merge(idx, sm.getBatchesDone(), Integer::sum);
                ProductionPlan.PlannedStage cs = plan.stages.get(idx);
                GtnhRtsMod.LOG.info("[SmelteryCast] Completed streaming cast slice (+{}, total {}/{}) for {}",
                        sm.getBatchesDone(), totalPoured, cs.batches, cs);
                if (totalPoured >= cs.batches) {
                    markStageCompleted(idx);
                    if (completedCount >= plan.stages.size()) {
                        closeOpenCraftingStationIfAny(mc);
                        highlightedTarget = null;
                        state = State.COMPLETED;
                    }
                }
                return;
            }
            if (sm.isLoadWaveOnly() && sm.getBatchMeltSpecs() != null) {
                Map<String, Integer> snapBefore = new LinkedHashMap<>(sm.getFluidsSnapshotBeforeLoad());
                int totalBefore = sm.getTotalLiquidBeforeWave();
                for (com.gtnhrts.execution.actions.TinkersSmelteryAction.MeltLoadSpec spec : sm.getBatchMeltSpecs()) {
                    if (spec.loadedThisVisit <= 0) continue;
                    int sIdx = spec.stage.stageIndex;
                    String fn = spec.stage.recipe.primaryOutput.getSmelteryFluidName();
                    ActiveSmelteryMelt melt = activeSmelteryMelts.computeIfAbsent(sIdx,
                            k -> new ActiveSmelteryMelt(spec.stage, sm.getSmelteryPos(), fn));
                    melt.itemsLoadedTotal = spec.alreadyLoaded + spec.loadedThisVisit;
                    melt.currentWaveItems = spec.loadedThisVisit;
                    melt.fluidBeforeWave = snapBefore.getOrDefault(fn != null ? fn.toLowerCase(java.util.Locale.ROOT) : "", 0);
                    melt.pouredDuringWaveMb = 0;
                    melt.allowedAlloy = spec.allowedAlloyOutput;
                    melt.lastObservedTotalLiquid = totalBefore;
                    melt.fluidsSnapshotBefore = snapBefore;
                    melt.waveStartTick = jobTick;
                    melt.noFuelTicks = 0;
                    melt.waveMelting = true;
                }
                return;
            }
        }

        if (finished instanceof CraftStationAction) {
            CraftStationAction cs = (CraftStationAction) finished;
            if (!cs.isKeepOpenOnDone() || HeadlessContainerHelper.getOpenServerContainer(mc) == null) {
                openCraftingStationPos = null;
            }
        }
        if (wasLoad) {
            ActiveMachineRun run = runningStages.get(idx);
            if (run != null) {
                run.lastVisitTick = jobTick;
                if (run.isComplete()) {
                    markStageCompleted(idx);
                }
            }
        } else if (wasCollect) {
            ActiveMachineRun run = runningStages.get(idx);
            if (run != null) {
                run.lastVisitTick = jobTick;
                if (run.isComplete()) {
                    markStageCompleted(idx);
                } else if (run.chancedShortfall) {
                    handleChancedShortfall(mc, run);
                    if (state == State.FAILED) return;
                }
            }
        } else if (idx >= 0) {
            if (finished instanceof MachineProcessAction) {
                ActiveMachineRun mpRun = ((MachineProcessAction) finished).getRun();
                if (shouldPromoteIncompleteInlineMachineRun(mpRun)) {
                    mpRun.lastVisitTick = jobTick;
                    runningStages.put(idx, mpRun);
                    GtnhRtsMod.LOG.info("[ParallelJob] Mode.FULL stage #{} returned incomplete ({}/{}) -> promoted to runningStages",
                            idx + 1, mpRun.collectedOutput, mpRun.stage.expectedOutputCount);
                    if (mpRun.chancedShortfall) {
                        handleChancedShortfall(mc, mpRun);
                        if (state == State.FAILED) return;
                    }
                    return;
                }
            }
            // 内联执行的 CraftStationAction 或 Mode.FULL 单方块机器工序已彻底完成
            markStageCompleted(idx);
        }

        if (completedCount >= plan.stages.size()) {
            closeOpenCraftingStationIfAny(mc);
            highlightedTarget = null;
            state = State.COMPLETED;
        }
    }

    private void recordCompletedRecipe(String key, String pin) {
        confirmedRecipes.merge(key, pin, (previous, current) ->
                PinnedRecipeSpec.sameSuccessfulRecipe(previous, current) ? current : "");
    }

    private void markStageCompleted(int idx) {
        runningStages.remove(idx);
        if (stickyFetchStageIdx == idx) {
            stickyFetchStageIdx = -1;
        }
        if (idx >= 0 && idx < completedStages.length && !completedStages[idx]) {
            fullDepositChests.clear(); // 新工序需要卸下的物品可能适合刚才放不进的箱子。
            completedStages[idx] = true;
            completedCount++;
            if (idx > plan.fluidCellBootstrapStageIndex) {
                ProductionPlan.PlannedStage stage = plan.stages.get(idx);
                String pin = PinnedRecipeSpec.encodeSuccessfulChoice(stage.recipe);
                String output = stage.recipe.primaryOutput.canonicalKey();
                recordCompletedRecipe(output, pin);
                if (!output.equals(plan.target.canonicalKey()) && plan.rootTree != null
                        && PinnedRecipeSpec.matchesExactRecipe(plan.rootTree.recipe, pin)) {
                    recordCompletedRecipe(plan.target.canonicalKey(), pin);
                }
            }
            GtnhRtsMod.LOG.info("[ParallelJob] Completed stage {}/{}: {} ({} still running in parallel)",
                    completedCount, plan.stages.size(), plan.stages.get(idx), runningStages.size());
        }
    }

    /**
     * Bug #107：当概率产出工序因随机数（RNG）跑完全部已装填批次仍未凑够目标产量时的双层恢复机制：
     * 第 1 层（快速本地补料）：若背包/仓储中已有额外重试批次所需的直接输入，立即向同一台机器补投，无需重规划或打扰并行工序。
     * 第 2 层（完整差额重规划）：若需补做上游中间产物，先等待所有并行兄弟工序收尾，
     * 随后发出 {@code CHANCED_SHORTFALL[...]} 交由 {@link TaskManager} 仅针对剩余缺口重新规划。
     */
    private void handleChancedShortfall(Minecraft mc, ActiveMachineRun run) {
        if (run == null || run.isComplete()) return;
        int missingOut = Math.max(1, run.stage.expectedOutputCount - run.collectedOutput);
        int extraBatches = ProductionPlan.computeChancedRetryBatches(
                missingOut, run.stage.recipe.primaryOutputCount, run.stage.recipe.outputChance);
        if (run.chancedLocalRetries < 8) {
            Map<ItemKey, Integer> extraInputs = ProductionPlan.scaleStageInputsForBatches(run.stage, extraBatches);
            if (!extraInputs.isEmpty()) {
                Map<ItemKey, Integer> avail = collectUnreservedAvailableStock(mc);
                boolean allAvailable = true;
                for (Map.Entry<ItemKey, Integer> req : extraInputs.entrySet()) {
                    if (countMatching(avail, req.getKey()) < req.getValue()) {
                        allAvailable = false;
                        break;
                    }
                }
                if (allAvailable) {
                    for (Map.Entry<ItemKey, Integer> req : extraInputs.entrySet()) {
                        if (req.getKey().isFluid()) {
                            run.remainingFluidsToLoad.merge(req.getKey(), req.getValue(), Integer::sum);
                        } else {
                            run.remainingItemsToLoad.merge(req.getKey(), req.getValue(), Integer::sum);
                        }
                    }
                    run.chancedShortfall = false;
                    run.emptyCollectVisits = 0;
                    run.sawActive = false;
                    run.everSawActivity = false;
                    run.chancedLocalRetries++;
                    GtnhRtsMod.LOG.info("[ParallelJob] Chanced local retry #{}: queuing {} extra batches for {} ({}/{})",
                            run.chancedLocalRetries, extraBatches, run.stage.recipe.primaryOutput.displayName,
                            run.collectedOutput, run.stage.expectedOutputCount);
                    TaskManager.sendChat(net.minecraft.util.EnumChatFormatting.YELLOW + RtsI18n.zhEn(
                            "[GTNH-RTS] 概率产出未凑齐 (" + run.collectedOutput + "/" + run.stage.expectedOutputCount + " "
                                    + run.stage.recipe.primaryOutput.displayName + ")，自动原地补投 "
                                    + extraBatches + " 批重试 (#" + run.chancedLocalRetries + ")",
                            "[GTNH-RTS] Chanced output fell short (" + run.collectedOutput + "/" + run.stage.expectedOutputCount + " "
                                    + run.stage.recipe.primaryOutput.displayName + "); auto-reloading "
                                    + extraBatches + " extra batch(es) (#" + run.chancedLocalRetries + ")"));
                    return;
                }
            }
        }
        // 第 2 层：需补做上游中间产物（或本地重试次数已达上限）-> 待并行兄弟工序全部完成后触发完整差额重规划，
        // 从而确保并行分支已产出的物品完好保留在背包中！
        if (runningStages.size() <= 1 && activeSmelteryMelts.isEmpty()) {
            triggerChancedDeficitReplan(run);
        } else {
            GtnhRtsMod.LOG.info("[ParallelJob] Chanced stage {} waiting for {} sibling parallel stage(s) before deficit replan",
                    run.shortLabel(), runningStages.size() - 1);
        }
    }

    private void triggerChancedDeficitReplan(ActiveMachineRun run) {
        failureReason = "CHANCED_SHORTFALL[" + run.stage.recipe.primaryOutput.displayName
                + " " + run.collectedOutput + "/" + run.stage.expectedOutputCount + "]";
        GtnhRtsMod.LOG.info("[ParallelJob] Requesting deficit replan due to chanced RNG shortfall: {}", failureReason);
        highlightedTarget = null;
        state = State.FAILED;
    }

    private static boolean hasBucketWaveInHand(Map<ItemKey, Integer> playerInv) {
        int carried = 0;
        for (Map.Entry<ItemKey, Integer> e : playerInv.entrySet()) {
            if (e.getKey().isWaterOrConcreteBucket()) carried += e.getValue();
        }
        return carried >= ProductionPlanner.BUCKETS_PER_WAVE;
    }

    private ProductionPlan.PlannedStage findReadyInHandCraftForOpenStation(Minecraft mc, BlockPos3 feet) {
        if (openCraftingStationPos == null || HeadlessContainerHelper.getOpenServerContainer(mc) == null) {
            return null;
        }
        if (isStationOccupied(openCraftingStationPos)) {
            return null;
        }
        WorldStation openStation = StationRegistry.get().getStationAt(openCraftingStationPos);
        Map<ItemKey, Integer> playerInv = collectUnreservedPlayerInventoryStock(mc);
        boolean useBucketsFirst = hasBucketWaveInHand(playerInv);
        ProductionPlan.PlannedStage firstReady = null;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (s.recipe.isMachineRecipe() || s.recipe.isTinkersRecipe()
                    || s.recipe.isTinkersSmelteryRecipe() || s.recipe.isProductionLineRecipe()
                    || !s.recipe.isCraftingRecipe()) {
                continue;
            }
            if (openStation != null && !openStation.supportsMachine(
                    s.recipe.machineId, s.recipe.minTier, s.recipe.requiredHeat, s.recipe.requiresCleanroom)) {
                continue;
            }
            if (!areDependenciesComplete(s)) continue;
            if (isAnyToolLocked(s.requiredTools)) continue;
            if (hasInputsPhysicallyAvailable(playerInv, s)) {
                if (!useBucketsFirst || bucketSlotGrowth(s) < 0) return s;
                if (firstReady == null) firstReady = s;
            }
        }
        return firstReady;
    }

    private BlockPos3 resolvePostCollectTargetHint(Minecraft mc, ActiveMachineRun currentCollect) {
        if (currentCollect == null) return null;
        BlockPos3 fromPos = resolveCollectTargetPos(currentCollect);
        int excludeIdx = currentCollect.stage != null ? currentCollect.stage.stageIndex : -1;
        // 1. 附近还有另一台已加工完毕可收取的机器 -> 直接串联过去收取！
        double bestCollectDist = Double.MAX_VALUE;
        BlockPos3 bestCollectPos = null;
        for (ActiveMachineRun other : runningStages.values()) {
            if (other == currentCollect || (other.stage != null && other.stage.stageIndex == excludeIdx)) continue;
            if (other.chancedShortfall || !other.isReadyToCollectNow(mc, jobTick)) continue;
            BlockPos3 op = resolveCollectTargetPos(other);
            if (op == null || WorldStation.isZeroWalkVirtualStorage(op)) continue;
            double d = computeCollectDistanceBlocks(other, fromPos);
            if (d < bestCollectDist) {
                bestCollectDist = d;
                bestCollectPos = op;
            }
        }
        if (bestCollectPos != null && bestCollectDist <= TravelAwareDispatchPolicy.CHAIN_COLLECT_RADIUS) {
            return bestCollectPos;
        }
        // 2. 本次收取完成后立即解锁的直接下游消费工序
        if (!currentCollect.hasRemainingInputsToLoad() && currentCollect.stage != null) {
            BlockPos3 down = findImmediateDownstreamStationPos(currentCollect.stage);
            if (down != null && !WorldStation.isZeroWalkVirtualStorage(down)) {
                return down;
            }
        }
        if (bestCollectPos != null) {
            return bestCollectPos;
        }
        return peekNextReadyPendingStationPos(mc, fromPos, excludeIdx);
    }

    private BlockPos3 resolvePostStageTargetHint(Minecraft mc, ProductionPlan.PlannedStage currentStage) {
        if (currentStage == null) return null;
        BlockPos3 fromPos = currentStage.station != null ? currentStage.station.pos : null;
        BlockPos3 nextReady = peekNextReadyPendingStationPos(mc, fromPos, currentStage.stageIndex);
        if (nextReady != null && !WorldStation.isZeroWalkVirtualStorage(nextReady)) {
            return nextReady;
        }
        BlockPos3 down = findImmediateDownstreamStationPos(currentStage);
        return (down != null && !WorldStation.isZeroWalkVirtualStorage(down)) ? down : null;
    }

    private BlockPos3 peekNextReadyPendingStationPos(Minecraft mc, BlockPos3 fromPos, int excludeStageIdx) {
        if (mc == null || mc.thePlayer == null) return null;
        BlockPos3 refFeet = fromPos != null ? fromPos : InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<ItemKey, Integer> totalAvail = collectUnreservedAvailableStock(mc);
        BlockPos3 bestPos = null;
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (i == excludeStageIdx || completedStages[i]
                    || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) {
                continue;
            }
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (s.station == null && s.recipe.isCraftingRecipe()) continue;
            if (!areDependenciesComplete(s) || isAnyToolLocked(s.requiredTools)) continue;
            if (!hasInputsPhysicallyAvailable(totalAvail, s)) continue;
            WorldStation ws = s.station != null ? findFreeCompatibleStation(s, refFeet) : null;
            if (ws == null || ws.pos == null || WorldStation.isZeroWalkVirtualStorage(ws.pos)) continue;
            double d = refFeet != null ? Math.sqrt(ws.pos.distSq(refFeet)) : 0.0D;
            if (d < bestDist) {
                bestDist = d;
                bestPos = ws.pos;
            }
        }
        return bestPos;
    }

    private void executeReadyCollect(Minecraft mc, ActiveMachineRun readyToCollect) {
        ProductionPlan.PlannedStage s = readyToCollect.stage;
        if (readyToCollect.outputBlockedByInventory) {
            if (countFreeMainInvSlots(mc) == 0) {
                offloadForFetchStage = s.stageIndex;
                continueOffloadForFetch(mc);
                return;
            }
            readyToCollect.outputBlockedByInventory = false;
        }
        // Batch Fix #44（零滞留防烫伤）：当玩家缺乏隔热防护时，在从已完工机器抽出/收取高温热锭或高温熔融流体之前，
        // 必须预先把下游消费工序所需的全部非高温输入与工具拿齐进背包，让高温物品安全留在机器内部，
        // 直到万事俱备、可以立刻投向下游消费机器的那一刻再取出！
        // （紧接上一行防烫伤前置备料守卫）
        if (!readyToCollect.hasRemainingInputsToLoad()
                && HotItemSafetyHelper.stageProducesHotItem(s)
                && !HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer)) {
            IExecutionStep preHotFetch = createDownstreamNonHotPrepStep(mc, readyToCollect);
            if (preHotFetch != null) {
                BlockPos3 hl = preHotFetch instanceof StorageFetchAction
                        ? ((StorageFetchAction) preHotFetch).getChestPos()
                        : (preHotFetch instanceof StorageDepositAction ? ((StorageDepositAction) preHotFetch).getChestPos() : null);
                startStep(preHotFetch, -1, false, false, hl);
                return;
            }
        }
        BlockPos3 collectPos = resolveCollectTargetPos(readyToCollect);
        // FIX-029：若目标机器此前因缺少空流体单元导致输出流体槽卡满，优先通过流体垃圾桶排空无用副产物单元以回笼空 UFC
        if (readyToCollect.waitingForCellsVisits > 0) {
            IExecutionStep recycle = createUnneededFluidRecycleStep(
                    mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer));
            if (recycle != null) {
                BlockPos3 rPos = recycle instanceof FluidDisposeAction
                        ? ((FluidDisposeAction) recycle).getTargetPos()
                        : (recycle instanceof StorageFetchAction ? ((StorageFetchAction) recycle).getChestPos() : null);
                startStep(recycle, -1, false, false, rPos);
                return;
            }
        }
        Map<ItemKey, Integer> cappedTopUpDeficits = buildCappedTopUpDeficitsForRun(readyToCollect);
        int minFreeForCollect = computeMinFreeSlotsForCollect(
                estimateInputSlotsNeeded(mc, cappedTopUpDeficits, true),
                readyToCollect.catalystsLoaded.size());
        if (readyToCollect.waitingForCellsVisits > 0) {
            minFreeForCollect = Math.max(minFreeForCollect, 6);
        }
        // FIX-034：若玩家随身已携带可立即装填的流式补料波次且无需再取物，跳过前置卸货直接前往机器倾倒补料
        Map<ItemKey, Integer> collectLiveInv = collectUnreservedPlayerInventoryStock(mc);
        int collectFreeSlots = countFreeMainInvSlots(mc);
        boolean carryingReadyTopUpWave = collectFreeSlots >= FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH
                && readyToCollect.waitingForCellsVisits <= 0
                && hasCarriedTopUpPayloadForRun(collectLiveInv, readyToCollect);
        StorageFetchAction topUpFetch = createStorageFetchForCollect(mc, readyToCollect);
        if (!(carryingReadyTopUpWave && topUpFetch == null)) {
            StorageDepositAction deposit = createStorageDepositIfNeeded(
                    mc, s, readyToCollect.getRemainingTopUpDeficits(), minFreeForCollect);
            if (deposit != null) {
                if (collectPos != null && !WorldStation.isZeroWalkVirtualStorage(collectPos)) {
                    deposit.withNextTargetHint(collectPos);
                }
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return;
            }
            topUpFetch = createStorageFetchForCollect(mc, readyToCollect);
        }
        if (topUpFetch != null) {
            if (collectPos != null && !WorldStation.isZeroWalkVirtualStorage(collectPos)) {
                topUpFetch.withNextTargetHint(collectPos);
            }
            startStep(topUpFetch, -1, false, false, topUpFetch.getChestPos());
            return;
        }
        boolean hasOtherWork = hasOtherWorkAvailable(mc, readyToCollect.stage.stageIndex);
        BlockPos3 postCollectHint = resolvePostCollectTargetHint(mc, readyToCollect);
        if (readyToCollect.isProductionLineRun()) {
            com.gtnhrts.execution.actions.ProductionLineAction pla =
                    new com.gtnhrts.execution.actions.ProductionLineAction(
                            readyToCollect, readyToCollect.boundLine,
                            com.gtnhrts.execution.actions.ProductionLineAction.Mode.COLLECT_OR_TOPUP)
                            .withNextTargetHint(postCollectHint);
            startStep(pla, s.stageIndex, false, true, pla.getCurrentHighlightPos());
        } else if (readyToCollect.isMultiblock()) {
            Map<ItemKey, Integer> prot = computePlayerInventorySolidReservationsExcludingStage(s.stageIndex);
            MultiblockProcessAction mb = new MultiblockProcessAction(readyToCollect, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP, prot);
            startStep(mb, s.stageIndex, false, true, mb.getCurrentHighlightPos());
        } else {
            Map<ItemKey, Integer> prot = computePlayerInventorySolidReservationsExcludingStage(s.stageIndex);
            MachineProcessAction mp = new MachineProcessAction(readyToCollect, MachineProcessAction.Mode.COLLECT_OR_TOPUP, hasOtherWork, prot)
                    .withNextTargetHint(postCollectHint);
            startStep(mp, s.stageIndex, false, true, mp.getStation().pos);
        }
    }

    private void dispatchNextAction(Minecraft mc) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        int freeSlots = countFreeMainInvSlots(mc);

        if (stickyFetchStageIdx >= 0) {
            if (stickyFetchStageIdx >= plan.stages.size()
                    || completedStages[stickyFetchStageIdx]
                    || runningStages.containsKey(stickyFetchStageIdx)
                    || activeSmelteryMelts.containsKey(stickyFetchStageIdx)
                    || !areDependenciesComplete(plan.stages.get(stickyFetchStageIdx))) {
                stickyFetchStageIdx = -1;
            }
        }

        // 优先级 -2（防热锭 / 防烫伤与防冻伤紧急保护，FIX-020）：
        // 若玩家当前未具备对应防护且背包内持有真实会造成背包热伤/冻伤的物品（如工业高炉热坎塔尔/热钛/热钨钢锭），
        // 优先将其装入就绪的真空冷冻机 / 待补料运行机器 / 完整备料的消费工序；
        // 若该物品正由当前活动/分批取料工序（如跨多箱凑齐热锭批次）持有且血量安全（> 6.0F），则原地保留继续取齐剩余缺口，
        // 严禁将其卸回箱子引发 StorageFetch <-> [AntiScald] 乒乓死循环！
        List<ItemKey> carriedHots = HotItemSafetyHelper.findAllUnprotectedHotItemsInInventory(mc);
        if (!carriedHots.isEmpty()) {
            Map<ItemKey, Integer> hotCheckInv = collectUnreservedPlayerInventoryStock(mc);
            boolean criticalHealth = mc.thePlayer.getHealth() <= 6.0F;
            WorldStation nearestFluidTrash = findNearestFluidTrash(feet);
            Map<ItemKey, Integer> protectedForTrash = nearestFluidTrash != null ? computeProtectedIngredients() : Collections.emptyMap();
            Set<ItemKey> heldForActiveStage = new HashSet<>();
            List<ItemKey> toOffload = new ArrayList<>();
            for (ItemKey carriedHot : carriedHots) {
                ActiveMachineRun hotTopUp = findRunningHotTopUpStage(carriedHot);
                ProductionPlan.PlannedStage hotConsumer = hotTopUp == null
                        ? findReadyHotConsumerStage(mc, feet, carriedHot) : null;
                boolean consumerIsMultiblock = hotConsumer != null
                        && hotConsumer.station != null
                        && hotConsumer.station.type == StationType.GT_MULTIBLOCK;
                boolean allConsumerInputsInInv = hotConsumer != null
                        && hasAllRequiredInputsInInventory(hotCheckInv, hotConsumer);
                boolean reservedByActive = isHotItemReservedByActiveFetchStage(carriedHot);
                // 若附近配有流体垃圾桶，检查该危险物是否为剩余规划不再需要的无用危险副产物流体单元（可直接排空回收）
                String disposableHotFluid = null;
                if (nearestFluidTrash != null) {
                    String cf = HotItemSafetyHelper.extractContainedFluidName(carriedHot);
                    if (cf != null && !cf.isEmpty()) {
                        String cfLower = cf.toLowerCase(java.util.Locale.ROOT);
                        if (!undisposableFluids.contains(cfLower)
                                && isUnneededDisposableByproduct(cfLower, protectedForTrash)
                                && hasPartialFluidCellInInvFor(mc, cfLower)) {
                            disposableHotFluid = cfLower;
                        }
                    }
                }
                HotItemSafetyHelper.AntiScaldDispatchPolicy.Action action =
                        HotItemSafetyHelper.AntiScaldDispatchPolicy.decideAction(
                                hotTopUp != null,
                                hotConsumer != null,
                                consumerIsMultiblock,
                                allConsumerInputsInInv,
                                reservedByActive,
                                disposableHotFluid != null,
                                criticalHealth);
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.TOP_UP_RUNNING_STAGE && hotTopUp != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Immediately topping up hot {} into running {}",
                            carriedHot.displayName, hotTopUp.stage);
                    if (hotTopUp.isMultiblock()) {
                        Map<ItemKey, Integer> prot = computePlayerInventorySolidReservationsExcludingStage(hotTopUp.stage.stageIndex);
                        MultiblockProcessAction mb = new MultiblockProcessAction(hotTopUp, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP, prot);
                        startStep(mb, hotTopUp.stage.stageIndex, false, true, mb.getCurrentHighlightPos());
                    } else {
                        Map<ItemKey, Integer> prot = computePlayerInventorySolidReservationsExcludingStage(hotTopUp.stage.stageIndex);
                        MachineProcessAction mp = new MachineProcessAction(hotTopUp, MachineProcessAction.Mode.COLLECT_OR_TOPUP, false, prot)
                                .withNextTargetHint(resolvePostCollectTargetHint(mc, hotTopUp));
                        startStep(mp, hotTopUp.stage.stageIndex, false, true, mp.getStation().pos);
                    }
                    return;
                }
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.LAUNCH_READY_CONSUMER && hotConsumer != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Immediately handing off hot {} to {}",
                            carriedHot.displayName, hotConsumer);
                    launchPendingStage(mc, hotConsumer, feet);
                    return;
                }
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.RECYCLE_AT_FLUID_TRASH
                        && nearestFluidTrash != null && disposableHotFluid != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Immediately disposing unneeded hazardous {} cell(s) at Fluid Trash Can@{}",
                            disposableHotFluid, nearestFluidTrash.pos);
                    FluidDisposeAction disp = new FluidDisposeAction(nearestFluidTrash, disposableHotFluid);
                    startStep(disp, -1, false, false, disp.getTargetPos());
                    return;
                }
                if (action == HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.HOLD_FOR_ACTIVE_STAGE_FETCH) {
                    heldForActiveStage.add(carriedHot);
                } else {
                    toOffload.add(carriedHot);
                }
            }
            if (!toOffload.isEmpty()) {
                ItemKey firstHot = toOffload.get(0);
                StorageDepositAction emergencyStash = createHotItemOffloadStep(mc, heldForActiveStage);
                if (emergencyStash != null) {
                    GtnhRtsMod.LOG.info("[AntiScald] Offloading hot {} to safe chest@{}",
                            firstHot.displayName, emergencyStash.getChestPos());
                    startStep(emergencyStash, -1, false, false, emergencyStash.getChestPos());
                    return;
                }
                if (mc.thePlayer.getHealth() < mc.thePlayer.getMaxHealth() * 0.5F) {
                    failureReason = RtsI18n.zhEn(
                            "防烫手保护触发：未穿隔热服携带高温物品 " + firstHot.displayName
                                    + " 且无空闲真空冷冻机/安全箱，已紧急停止防止烧死！",
                            "Anti-scald protection triggered: carrying hot item " + firstHot.displayName
                                    + " without hazmat suit and no free Vacuum Freezer / safe chest — emergency stopped!");
                    GtnhRtsMod.LOG.warn("[AntiScald] {}", failureReason);
                    state = State.FAILED;
                    return;
                }
            }
        }

        // 优先级 -1.5（已打开工作站连续合成）：
        // 当背包已有现成原料的合成工序可直接复用当前已打开的工作站 GUI 时，绝不让优先级 0 强行关窗打断！
        if (!pauseNewDispatches && openCraftingStationPos != null) {
            if (HeadlessContainerHelper.getOpenServerContainer(mc) == null) {
                openCraftingStationPos = null;
            } else {
                ProductionPlan.PlannedStage openCraftStage = findReadyInHandCraftForOpenStation(mc, feet);
                if (openCraftStage != null) {
                    launchPendingStage(mc, openCraftStage, feet);
                    return;
                }
            }
        }

        // 优先级 -1：只要空通用流体单元紧缺（< 16，即便在 UFC 启动制作完成前！）且基地内存在流体垃圾桶，
        // 将装着无用副产物流体（剩余规划需求为 0，如氢气/水银/氟气）的满单元排空回收为空 UFC！
        if (!pauseNewDispatches && countTotalEmptyUniversalCells(mc) < 16) {
            IExecutionStep recycleStep = createUnneededFluidRecycleStep(mc, feet);
            if (recycleStep != null) {
                BlockPos3 hl = recycleStep instanceof FluidDisposeAction
                        ? ((FluidDisposeAction) recycleStep).getTargetPos()
                        : (recycleStep instanceof StorageFetchAction ? ((StorageFetchAction) recycleStep).getChestPos() : null);
                startStep(recycleStep, -1, false, false, hl);
                return;
            }
        }

        // 优先级 -0.5（邻近零等待机器串联收取）：
        // 在横跨基地远距离跑路前，优先顺路收取附近已完工的零等待机器（<= 5.5m 始终触发，非粘性取物期间 <= 10.0m 触发）
        // 避免舍近求远！
        ActiveMachineRun readyToCollect = pickBestReadyCollect(mc, feet);
        double readyCollectDist = computeCollectDistanceBlocks(readyToCollect, feet);
        boolean readyCollectNow = readyToCollect != null && readyToCollect.isReadyToCollectNow(mc, jobTick);
        if (readyToCollect != null) {
            boolean stillWorking = !readyToCollect.isProductionLineRun() && readyToCollect.isWorkingInWorld(mc);
            if (TravelAwareDispatchPolicy.shouldPreemptWithAdjacentCollect(readyCollectDist, stillWorking)
                    || (stickyFetchStageIdx < 0
                            && TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(
                                    readyCollectNow, readyCollectDist, Double.POSITIVE_INFINITY))) {
                executeReadyCollect(mc, readyToCollect);
                return;
            }
        }

        // 优先级 -0.25（粘性多箱连续取物工序）：
        // 在凑齐 stickyFetchStageIdx 的必取缺口期间持续锁定服务该工序，防止从 1 号箱顺带预取的物料
        // 意外解锁了 35m 外的其他工序，导致玩家还没开 2 号箱就被半路截胡拉走！
        if (!pauseNewDispatches && stickyFetchStageIdx >= 0 && runningStages.size() < MAX_CONCURRENT_MACHINES) {
            ProductionPlan.PlannedStage stickyStage = plan.stages.get(stickyFetchStageIdx);
            WorldStation stickyFree = stickyStage.station != null ? findFreeCompatibleStation(stickyStage, feet) : null;
            Map<ItemKey, Integer> totalAvail = collectUnreservedAvailableStock(mc);
            if ((stickyStage.station == null || stickyFree != null)
                    && !isAnyToolLocked(stickyStage.requiredTools)
                    && hasInputsPhysicallyAvailable(totalAvail, stickyStage)) {
                launchPendingStage(mc, stickyStage, feet);
                return;
            }
            stickyFetchStageIdx = -1;
        }

        // 优先级 0：从第 0 tick 起优先启动慢速关键路径机器（如电解机产氧、工业高炉 EBF、LCR、高压釜）、
        // UFC 初始制作、可回收空单元的流体消费工序及固体机器——除非有一台零等待的已完工机器
        // 距离近得多（collectDist * 2.0 < pendingStageDist），此时顺路先收再走！
        if (!pauseNewDispatches && runningStages.size() < MAX_CONCURRENT_MACHINES && freeSlots > 4) {
            int totalEmptyUfc = countTotalEmptyUniversalCells(mc);
            ProductionPlan.PlannedStage readyMachine = pickBestReadyPendingStage(mc, feet, true);
            if (readyMachine != null) {
                boolean pureFluidProducer = readyMachine.recipe.producesFluid() && !stageConsumesFluid(readyMachine);
                int cpTicks = plan.getCriticalPathTicks(readyMachine.stageIndex);
                boolean allowedPreempt = !(totalEmptyUfc < 16 && pureFluidProducer && cpTicks < 600);
                boolean highPriorityStart = isHighPriorityParallelStage(readyMachine)
                        || isBootstrapStage(readyMachine)
                        || stageConsumesFluid(readyMachine)
                        || runningStages.size() < 28;
                if (allowedPreempt && highPriorityStart) {
                    if (readyToCollect != null && !isBootstrapStage(readyMachine)) {
                        WorldStation rmStation = readyMachine.station != null
                                ? findFreeCompatibleStation(readyMachine, feet)
                                : null;
                        double pendingDist = (rmStation != null && rmStation.pos != null && feet != null)
                                ? Math.sqrt(rmStation.pos.distSq(feet))
                                : 0.0D;
                        if (TravelAwareDispatchPolicy.shouldChainReadyCollectBeforePending(
                                readyCollectNow, readyCollectDist, pendingDist)) {
                            executeReadyCollect(mc, readyToCollect);
                            return;
                        }
                    }
                    launchPendingStage(mc, readyMachine, feet);
                    return;
                }
            }
        }

        // 优先级 1：收取任何已彻底完工（或急需补料）的运行中机器，腾出机器槽位并解锁下游工序！
        if (readyToCollect != null) {
            executeReadyCollect(mc, readyToCollect);
            return;
        }

        // 优先级 1b：若异步多波次匠魂冶炼炉已完成当前波次熔化且仍需装填下一波原料，立即前往补投！
        if (!pauseNewDispatches && !activeSmelteryMelts.isEmpty()) {
            for (ActiveSmelteryMelt melt : activeSmelteryMelts.values()) {
                if (!melt.waveMelting && melt.itemsLoadedTotal < melt.stage.batches) {
                    launchParallelSmelteryMelts(mc, melt.stage, melt.smelteryPos);
                    return;
                }
            }
        }

        // 优先级 2：派发任何剩余已就绪的待办工序（工作站手搓、额外机器等）——只要有活可干绝不原地发呆！
        if (!pauseNewDispatches && runningStages.size() < MAX_CONCURRENT_MACHINES) {
            ProductionPlan.PlannedStage readyToStart = pickBestReadyPendingStage(mc, feet, false);
            if (readyToStart != null) {
                launchPendingStage(mc, readyToStart, feet);
                return;
            }
        }

        // 优先级 3：所有待办工序均依赖正在运行中的机器/冶炼炉熔化任务 -> 高亮指示距离最近的运行中目标
        BlockPos3 nearestPos = null;
        double bestDist = Double.MAX_VALUE;
        for (ActiveMachineRun r : runningStages.values()) {
            BlockPos3 rPos = resolveCollectTargetPos(r);
            if (rPos != null && !WorldStation.isZeroWalkVirtualStorage(rPos)) {
                double d = computeCollectDistanceBlocks(r, feet);
                if (d < bestDist) {
                    bestDist = d;
                    nearestPos = rPos;
                }
            }
        }
        if (nearestPos != null) {
            highlightedTarget = nearestPos;
        } else if (!activeSmelteryMelts.isEmpty()) {
            highlightedTarget = activeSmelteryMelts.values().iterator().next().smelteryPos;
        } else {
            highlightedTarget = null;
        }
    }

    private void launchParallelSmelteryMelts(Minecraft mc, ProductionPlan.PlannedStage primary, BlockPos3 smelteryPos) {
        // 汇总指向同一座匠魂冶炼炉的所有就绪且互不反应（或本就用于共熔合金）的 TIC_SMELTERY_MELT 工序，
        // 以便跑一趟就装入所有安全金属，同时严防易反应纯金属（如 铜+锡、钴+阿迪特）串味误合成！
        Map<ItemKey, Integer> totalAvail = collectUnreservedAvailableStock(mc);
        Map<ItemKey, Integer> playerInv = collectUnreservedPlayerInventoryStock(mc);
        List<ProductionPlan.PlannedStage> batchStages = new ArrayList<>();
        List<String> batchStageFluids = new ArrayList<>();
        List<String> batchAllowedAlloys = new ArrayList<>();
        Set<String> allSmelteryFluids = new java.util.LinkedHashSet<>();
        Set<String> claimedFluids = new HashSet<>();

        TileEntity smTe = mc.theWorld != null ? mc.theWorld.getTileEntity(smelteryPos.x, smelteryPos.y, smelteryPos.z) : null;
        for (net.minecraftforge.fluids.FluidStack fs : com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFluids(smTe)) {
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                allSmelteryFluids.add(fs.getFluid().getName().toLowerCase(java.util.Locale.ROOT));
            }
        }
        for (ActiveSmelteryMelt m : activeSmelteryMelts.values()) {
            if (m.waveMelting && smelteryPos.equals(m.smelteryPos) && m.fluidName != null) {
                String mf = m.fluidName.toLowerCase(java.util.Locale.ROOT);
                claimedFluids.add(mf);
                allSmelteryFluids.add(mf);
                batchStageFluids.add(mf);
                batchAllowedAlloys.add(SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, m.stage));
            }
        }

        // 首先加入主熔化工序，并统计当前冶炼炉已有液量、最大容量及在途熔化波次预计新增液量（FIX-015）
        int curTotalLiquid = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryTotalLiquid(smTe);
        int maxLiquid = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryMaxLiquid(smTe);
        int inFlightMb = 0;
        for (ActiveSmelteryMelt m : activeSmelteryMelts.values()) {
            if (m.waveMelting && smelteryPos.equals(m.smelteryPos)) {
                inFlightMb += m.currentWaveItems * m.expectedPerItemMb;
            }
        }

        ActiveSmelteryMelt existingPrimary = activeSmelteryMelts.get(primary.stageIndex);
        if (existingPrimary == null || !existingPrimary.waveMelting) {
            String pf = primary.recipe.primaryOutput.getSmelteryFluidName();
            String pAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, primary);
            // [FIX-032]：若炉内存在会与当前待熔金属发生意外合金反应的历史残留液体（如 48 mB molten.zinc），
            // 自动通过 Seared Drain + 空通用流体单元（UFC）定向抽空冲突残液，保留有用流体（如 tin.molten）！
            String conflictResidual = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.findConflictingResidualFluidInSmeltery(
                    allSmelteryFluids, pf, pAllowed);
            if (conflictResidual != null) {
                if (inFlightMb > 0) {
                    return;
                }
                tryDispatchSmelteryResidualDrain(mc, primary, smelteryPos, smTe, conflictResidual);
                return;
            }

            int alreadyPrimary = existingPrimary != null ? existingPrimary.itemsLoadedTotal : 0;
            int remPrimary = Math.max(0, primary.batches - alreadyPrimary);
            int perItemPrimaryMb = Math.max(1, primary.recipe.primaryOutputCount);
            int fitPrimary = SmelteryMeltGuardPolicy.computeMaxFitItemsForSmelteryTank(
                    curTotalLiquid, inFlightMb, perItemPrimaryMb, maxLiquid, remPrimary);
            if (fitPrimary <= 0 && remPrimary > 0) {
                // FIX-015：小型冶炼炉（如 1x1x1 容量 1440 mB）炉缸余量不足以熔化下一件原料（如第 2 份 1000 mB 玻璃粉）时，
                // 立即流式触发下游浇铸台/浇铸盆先放出已熔好的批次以腾空炉缸，杜绝塞入 waitingSlots 卡死 6000 tick！
                if (tryDispatchStreamingCastDrain(mc, primary, smelteryPos, smTe)) {
                    return;
                }
                // 若无可流式浇铸的下游，但在途无熔化且炉内存在非后续所需的无用溢出流体，则尝试通过排液口自动抽空腾容
                if (inFlightMb <= 0) {
                    String unneededOverflow = findUnneededSmelteryOverflowFluid(smelteryPos, smTe, pf, pAllowed);
                    if (unneededOverflow != null) {
                        if (tryDispatchSmelteryResidualDrain(mc, primary, smelteryPos, smTe, unneededOverflow)) {
                            return;
                        }
                        if (state == State.FAILED) return;
                    }
                }
                // 炉缸彻底满死且既无流式浇铸又无冗余流体可排时，立即报错终止而非装入炉格空等超时
                if (inFlightMb <= 0 && SmelteryMeltGuardPolicy.isTankCapacityDeadlocked(
                        curTotalLiquid, perItemPrimaryMb, maxLiquid, 0)) {
                    failureReason = "Smeltery @" + smelteryPos + " tank capacity full ("
                            + curTotalLiquid + " + " + perItemPrimaryMb + " > " + maxLiquid
                            + " mB; drain residual fluid or add another Seared Brick wall layer)";
                    GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
                    state = State.FAILED;
                }
                return;
            }
            batchStages.add(primary);
            if (pf != null) {
                String pfLower = pf.toLowerCase(java.util.Locale.ROOT);
                claimedFluids.add(pfLower);
                allSmelteryFluids.add(pfLower);
                batchStageFluids.add(pfLower);
                batchAllowedAlloys.add(pAllowed);
            }
        }

        // 仅当指向同一冶炼炉的其他就绪熔化工序不会发生意外合金反应时，才将其合并进同波次！
        for (int i = 0; i < plan.stages.size(); i++) {
            if (i == primary.stageIndex || completedStages[i] || runningStages.containsKey(i)) continue;
            ActiveSmelteryMelt existing = activeSmelteryMelts.get(i);
            if (existing != null && existing.waveMelting) continue;
            ProductionPlan.PlannedStage cand = plan.stages.get(i);
            if (cand.recipe.kind != com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT) continue;
            // FIX-018：按候选熔化工序下游浇铸台实际绑定的冶炼炉地址校验同炉亲和度，避免多冶炼炉基地跨炉混投
            BlockPos3 candSmeltery = SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(plan, cand);
            if (cand.station == null || !smelteryPos.equals(candSmeltery != null ? candSmeltery : cand.station.pos)) continue;
            if (!areDependenciesComplete(cand)) continue;
            String cf = cand.recipe.primaryOutput.getSmelteryFluidName();
            if (cf == null || claimedFluids.contains(cf.toLowerCase(java.util.Locale.ROOT))) continue;
            if (existing == null && !hasInputsPhysicallyAvailable(totalAvail, cand)) continue;
            String candAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, cand);
            if (!SmelteryMeltGuardPolicy.canCoBatchMeltStage(
                    allSmelteryFluids, batchStageFluids, batchAllowedAlloys, cf, candAllowed)) {
                continue;
            }
            batchStages.add(cand);
            String cfLower = cf.toLowerCase(java.util.Locale.ROOT);
            claimedFluids.add(cfLower);
            allSmelteryFluids.add(cfLower);
            batchStageFluids.add(cfLower);
            batchAllowedAlloys.add(candAllowed);
        }

        // 跑一趟箱子一次性取齐所有并行熔化工序缺失的固体金属原料！
        Map<ItemKey, Integer> combinedNeed = new LinkedHashMap<>();
        for (ProductionPlan.PlannedStage s : batchStages) {
            ActiveSmelteryMelt ex = activeSmelteryMelts.get(s.stageIndex);
            int alreadyLoaded = ex != null ? ex.itemsLoadedTotal : 0;
            int remainingBatches = Math.max(1, s.batches - alreadyLoaded);
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getKey().isSmelteryFluid() || req.getValue() <= 0) continue;
                int perBatch = Math.max(1, req.getValue() / Math.max(1, s.batches));
                combinedNeed.merge(req.getKey(), perBatch * remainingBatches, Integer::sum);
            }
        }
        // 按流式多波次模式（streamableMachineOrCollect = true）估算本轮合并投炉所需的输入槽位上限
        int neededFetchSlots = estimateInputSlotsNeeded(mc, combinedNeed, true);
        int minFree = Math.max(4, neededFetchSlots + 2);
        StorageDepositAction deposit = createStorageDepositIfNeeded(mc, primary, combinedNeed, minFree);
        if (deposit != null) {
            deposit.withNextTargetHint(smelteryPos);
            startStep(deposit, -1, false, false, deposit.getChestPos());
            return;
        }
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : combinedNeed.entrySet()) {
            int have = countMatching(playerInv, e.getKey());
            if (have < e.getValue()) {
                deficits.put(e.getKey(), e.getValue() - have);
            }
        }
        StorageFetchAction fetch = buildBatchFetchFromDeficits(mc, playerInv, deficits, primary.stageIndex);
        if (fetch != null) {
            fetch.withNextTargetHint(smelteryPos);
            stickyFetchStageIdx = primary.stageIndex;
            startStep(fetch, -1, false, false, fetch.getChestPos());
            return;
        }
        if (stickyFetchStageIdx == primary.stageIndex) {
            stickyFetchStageIdx = -1;
        }

        List<com.gtnhrts.execution.actions.TinkersSmelteryAction.MeltLoadSpec> specs = new ArrayList<>();
        // 逐个工序扣减本波次预留炉缸容量（reservedWaveMb），确保合并装填总熔出量绝不超过 maxLiquid
        int reservedWaveMb = inFlightMb;
        for (ProductionPlan.PlannedStage s : batchStages) {
            ActiveSmelteryMelt ex = activeSmelteryMelts.get(s.stageIndex);
            int alreadyLoaded = ex != null ? ex.itemsLoadedTotal : 0;
            int rem = s.batches - alreadyLoaded;
            if (rem > 0) {
                int perItemMb = Math.max(1, s.recipe.primaryOutputCount);
                int fit = SmelteryMeltGuardPolicy.computeMaxFitItemsForSmelteryTank(
                        curTotalLiquid, reservedWaveMb, perItemMb, maxLiquid, rem);
                if (fit <= 0) continue;
                reservedWaveMb += fit * perItemMb;
                String sAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, s);
                specs.add(new com.gtnhrts.execution.actions.TinkersSmelteryAction.MeltLoadSpec(s, alreadyLoaded, sAllowed, fit));
            }
        }
        if (specs.isEmpty()) {
            return;
        }
        com.gtnhrts.execution.actions.TinkersSmelteryAction loader =
                com.gtnhrts.execution.actions.TinkersSmelteryAction.createParallelMeltLoader(primary, specs)
                        .withNextTargetHint(resolvePostStageTargetHint(mc, primary));
        startStep(loader, primary.stageIndex, true, false, smelteryPos);
    }

    /**
     * FIX-015：当小型匠魂冶炼炉炉缸余量不足以继续熔化下一件原料时，
     * 查找消费当前熔融金属且模具等非熔化前置均已就绪的下游浇铸台/浇铸盆工序，先行流式分批放出部分成品以腾出炉缸空间。
     */
    private boolean tryDispatchStreamingCastDrain(Minecraft mc,
                                                  ProductionPlan.PlannedStage meltStage,
                                                  BlockPos3 smelteryPos,
                                                  TileEntity smTe) {
        if (meltStage == null || smelteryPos == null || smTe == null) return false;
        String fluidName = meltStage.recipe.primaryOutput != null
                ? meltStage.recipe.primaryOutput.getSmelteryFluidName() : null;
        if (fluidName == null || fluidName.isEmpty()) return false;
        int curFluidMb = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFluidAmount(smTe, fluidName);
        if (curFluidMb <= 0) return false;

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage cs = plan.stages.get(i);
            com.gtnhrts.recipe.RecipeStep.Kind k = cs.recipe.kind;
            if (k != com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE
                    && k != com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_BASIN) {
                continue;
            }
            int castPerBatchMb = 0;
            for (com.gtnhrts.recipe.IngredientSpec sp : cs.recipe.inputs) {
                if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                ItemKey first = sp.alternatives.get(0);
                if (first.isSmelteryFluid() && fluidName.equalsIgnoreCase(first.getSmelteryFluidName())) {
                    castPerBatchMb = sp.count;
                    break;
                }
            }
            if (castPerBatchMb <= 0 || curFluidMb < castPerBatchMb) continue;

            // 校验除该流体的 TIC_SMELTERY_MELT 上游外，其余前置（如制作模具/牺牲样件）均已就绪！
            boolean otherDepsComplete = true;
            for (int depIdx : cs.dependsOn) {
                if (depIdx == meltStage.stageIndex) continue;
                if (depIdx >= 0 && depIdx < completedStages.length && !completedStages[depIdx]) {
                    ProductionPlan.PlannedStage depStage = plan.stages.get(depIdx);
                    boolean sameFluidMelt = depStage.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT
                            && depStage.recipe.primaryOutput != null
                            && fluidName.equalsIgnoreCase(depStage.recipe.primaryOutput.getSmelteryFluidName());
                    if (!sameFluidMelt) {
                        otherDepsComplete = false;
                        break;
                    }
                }
            }
            if (!otherDepsComplete) continue;

            int alreadyPoured = streamingCastBatchesDone.getOrDefault(i, 0);
            int remCastBatches = cs.batches - alreadyPoured;
            int sliceBatches = SmelteryMeltGuardPolicy.computeStreamingCastSliceBatches(
                    curFluidMb, castPerBatchMb, remCastBatches);
            if (sliceBatches <= 0) continue;

            WorldStation liveCastStation = findFreeCompatibleStation(cs, feet);
            if (liveCastStation == null) continue;
            if (liveCastStation.getLinkedSmelteryPos() != null
                    && !smelteryPos.equals(liveCastStation.getLinkedSmelteryPos())) {
                continue;
            }
            ProductionPlan.PlannedStage boundCs = rebindStageStation(cs, liveCastStation);

            int neededFetchSlots = estimateInputSlotsNeeded(mc, boundCs.consumedInputs);
            int minFree = computeMinFreeSlotsForPendingStage(boundCs, neededFetchSlots);
            StorageDepositAction deposit = createStorageDepositIfNeeded(mc, boundCs, boundCs.consumedInputs, minFree);
            if (deposit != null) {
                deposit.withNextTargetHint(liveCastStation.pos);
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return true;
            }
            StorageFetchAction fetch = createStorageFetchIfNeeded(mc, boundCs);
            if (fetch != null) {
                fetch.withNextTargetHint(liveCastStation.pos);
                startStep(fetch, -1, false, false, fetch.getChestPos());
                return true;
            }

            boolean retrieveCastEnd = (alreadyPoured + sliceBatches) >= boundCs.batches;
            GtnhRtsMod.LOG.info("[SmelteryCast] Streaming {} batch(es) of {} ({}/{}) to free Smeltery@{} tank capacity",
                    sliceBatches, boundCs.recipe.primaryOutput.displayName,
                    alreadyPoured + sliceBatches, boundCs.batches, smelteryPos);
            com.gtnhrts.execution.actions.TinkersSmelteryAction castAct =
                    com.gtnhrts.execution.actions.TinkersSmelteryAction.createStreamingCastSlice(
                                    boundCs, sliceBatches, retrieveCastEnd)
                            .withNextTargetHint(smelteryPos);
            startStep(castAct, i, false, false, castAct.getCurrentHighlightPos());
            return true;
        }
        return false;
    }

    /**
     * 查找当前冶炼炉内既不属于主熔化/目标合金流体、也不被后续任何未完成工序需要的冗余溢出流体名。
     */
    private String findUnneededSmelteryOverflowFluid(BlockPos3 smelteryPos,
                                                     TileEntity smTe,
                                                     String primaryFluid,
                                                     String primaryAllowedAlloy) {
        if (smelteryPos == null || smTe == null) return null;
        Set<String> needed = new HashSet<>();
        if (primaryFluid != null && !primaryFluid.isEmpty()) {
            needed.add(primaryFluid.toLowerCase(java.util.Locale.ROOT));
        }
        if (primaryAllowedAlloy != null && !primaryAllowedAlloy.isEmpty()) {
            needed.add(primaryAllowedAlloy.toLowerCase(java.util.Locale.ROOT));
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getKey() != null && req.getKey().isSmelteryFluid() && req.getValue() != null && req.getValue() > 0) {
                    needed.add(req.getKey().getSmelteryFluidName().toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        for (net.minecraftforge.fluids.FluidStack fs : com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFluids(smTe)) {
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                String fn = fs.getFluid().getName().toLowerCase(java.util.Locale.ROOT);
                if (!needed.contains(fn)) {
                    return fn;
                }
            }
        }
        return null;
    }

    /**
     * [FIX-032]：当冶炼炉内残留会引发意外合金反应的冲突液体或占满容量的无用流体时，
     * 自动定位关联排液口（{@code Seared Drain}）并准备空通用流体单元（UFC）派发定向排液动作。
     */
    private boolean tryDispatchSmelteryResidualDrain(Minecraft mc,
                                                     ProductionPlan.PlannedStage primary,
                                                     BlockPos3 smelteryPos,
                                                     TileEntity smTe,
                                                     String residualFluid) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || smelteryPos == null
                || residualFluid == null || residualFluid.isEmpty()) {
            return false;
        }
        BlockPos3 drainPos = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.findLinkedSmelteryDrainPos(
                mc.theWorld, smelteryPos, StationRegistry.get().getStations());
        if (drainPos == null) {
            failureReason = RtsI18n.zhEn(
                    "冶炼炉 @" + smelteryPos + " 残留不兼容流体 " + residualFluid + "，且未找到关联排液口（Seared Drain），请先排空炉缸",
                    "Smeltery @" + smelteryPos + " holds incompatible residual fluid " + residualFluid
                            + " and has no linked Seared Drain to auto-clear it");
            GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
            state = State.FAILED;
            return false;
        }

        int residualMb = Math.max(1, com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFluidAmount(smTe, residualFluid));
        int cellsNeeded = Math.min(4, Math.max(1, (residualMb + 999) / 1000));
        ItemKey ufcKey = ItemKeyAdapter.getUniversalFluidCellKey();

        Map<ItemKey, Integer> keepMap = new LinkedHashMap<>(primary != null ? primary.consumedInputs : Collections.emptyMap());
        keepMap.put(ufcKey, cellsNeeded);
        StorageDepositAction deposit = createStorageDepositIfNeeded(mc, primary, keepMap, 3);
        if (deposit != null) {
            deposit.withNextTargetHint(drainPos);
            startStep(deposit, -1, false, false, deposit.getChestPos());
            return true;
        }

        int invEmptyUfc = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
        if (invEmptyUfc <= 0) {
            Map<ItemKey, Integer> playerInv = collectUnreservedPlayerInventoryStock(mc);
            StorageFetchAction fetchUfc = buildBatchFetchFromDeficits(
                    mc, playerInv, Collections.singletonMap(ufcKey, cellsNeeded),
                    primary != null ? primary.stageIndex : -1);
            if (fetchUfc != null) {
                fetchUfc.withNextTargetHint(drainPos);
                startStep(fetchUfc, -1, false, false, fetchUfc.getChestPos());
                return true;
            }
            IExecutionStep recycle = createUnneededFluidRecycleStep(
                    mc, InputOverrideHandler.getPlayerFeet(mc.thePlayer));
            if (recycle != null) {
                BlockPos3 rPos = recycle instanceof FluidDisposeAction
                        ? ((FluidDisposeAction) recycle).getTargetPos()
                        : (recycle instanceof StorageFetchAction ? ((StorageFetchAction) recycle).getChestPos() : null);
                startStep(recycle, -1, false, false, rPos);
                return true;
            }
            failureReason = RtsI18n.zhEn(
                    "冶炼炉 @" + smelteryPos + " 残留不兼容流体 " + residualFluid
                            + "（" + residualMb + " mB），且基地内无空通用流体单元（Universal Fluid Cell）可供自动抽空，请先排空炉缸或补充空通用流体单元",
                    "Smeltery @" + smelteryPos + " holds incompatible residual fluid " + residualFluid
                            + " (" + residualMb + " mB) and no empty Universal Fluid Cell is available to auto-drain it");
            GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
            state = State.FAILED;
            return false;
        }

        GtnhRtsMod.LOG.info("[ParallelJob] Auto-draining {} mB incompatible residual {} from Smeltery@{} via Seared Drain@{}",
                residualMb, residualFluid, smelteryPos, drainPos);
        com.gtnhrts.execution.actions.TinkersSmelteryAction drainAct =
                com.gtnhrts.execution.actions.TinkersSmelteryAction.createResidualDrainAction(
                                smelteryPos, drainPos, residualFluid)
                        .withNextTargetHint(smelteryPos);
        startStep(drainAct, -1, false, false, drainAct.getCurrentHighlightPos());
        return true;
    }

    private static ProductionPlan.PlannedStage rebindStageStation(ProductionPlan.PlannedStage stage, WorldStation newStation) {
        if (stage == null || newStation == null || stage.station == newStation) return stage;
        if (stage.station != null && stage.station.pos.equals(newStation.pos)
                && stage.station.type == newStation.type) {
            return stage;
        }
        return new ProductionPlan.PlannedStage(
                stage.stageIndex, stage.recipe, newStation, stage.batches,
                stage.expectedOutputCount, stage.consumedInputs, stage.requiredTools, stage.dependsOn);
    }

    private static boolean exceedsSingleblockLoadCapacity(ProductionPlan.PlannedStage stage, WorldStation assigned) {
        if (stage == null) return false;
        int distinctSolids = stage.requiredTools.size();
        for (Map.Entry<ItemKey, Integer> e : stage.consumedInputs.entrySet()) {
            ItemKey k = e.getKey();
            int qty = e.getValue() != null ? e.getValue() : 0;
            if (k == null || qty <= 0 || k.isSmelteryFluid()) continue;
            if (k.isFluid()) {
                if (qty > 16000) return true;
            } else {
                distinctSolids++;
                int maxStack = Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(k));
                if (qty > maxStack) return true;
            }
        }
        if (assigned != null && assigned.type == StationType.GT_SINGLEBLOCK
                && distinctSolids > assigned.getItemInputSlots()) {
            return true;
        }
        return false;
    }

    private double findNearestParallelizableWorkDist(Minecraft mc, BlockPos3 fromPos, int excludeStageIdx) {
        double nearest = Double.POSITIVE_INFINITY;
        for (ActiveMachineRun r : runningStages.values()) {
            if (r.stage.stageIndex == excludeStageIdx) continue;
            if (r.isReadyForVisit(mc, jobTick) || r.estimateRemainingTicks(jobTick) <= 25L) {
                double d = computeCollectDistanceBlocks(r, fromPos);
                if (d < nearest) nearest = d;
            }
        }
        if (runningStages.size() + 1 < MAX_CONCURRENT_MACHINES) {
            Map<ItemKey, Integer> totalAvail = collectUnreservedAvailableStock(mc);
            for (int i = 0; i < plan.stages.size(); i++) {
                if (i == excludeStageIdx || completedStages[i]
                        || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) {
                    continue;
                }
                ProductionPlan.PlannedStage s = plan.stages.get(i);
                // 纯 2x2 随身合成不依赖外部机器读秒，因此离开一台高速机器
                // 稍后再回来重开其 GUI 并不能节省任何并行机器时间！
                if (s.station == null && s.recipe.isCraftingRecipe()) continue;
                if (!areDependenciesComplete(s) || isAnyToolLocked(s.requiredTools)) continue;
                if (!hasInputsPhysicallyAvailable(totalAvail, s)) continue;
                WorldStation ws = s.station != null ? findFreeCompatibleStation(s, fromPos) : null;
                if (s.station != null && ws == null) continue;
                if (ws != null) {
                    double d = fromPos != null ? Math.sqrt(ws.pos.distSq(fromPos)) : 0.0D;
                    if (d < nearest) nearest = d;
                }
            }
        }
        return nearest;
    }

    private static boolean hasSpaceForCraftOutput(Minecraft mc, ProductionPlan.PlannedStage stage, int emptySlots) {
        ItemKey output = stage.recipe.primaryOutput;
        ItemStack sample = ItemKeyAdapter.toStack(output);
        if (sample == null) return false;
        long space = (long) emptySlots * sample.getMaxStackSize();
        for (ItemStack stack : mc.thePlayer.inventory.mainInventory) {
            if (space >= stage.expectedOutputCount) return true;
            if (stack != null && stack.isItemEqual(sample) && ItemStack.areItemStackTagsEqual(sample, stack)) {
                space += Math.max(0, stack.getMaxStackSize() - stack.stackSize);
            }
        }
        return space >= stage.expectedOutputCount;
    }

    private void continueOffloadForFetch(Minecraft mc) {
        if (offloadForFetchStage >= 0 && offloadForFetchStage < plan.stages.size()) {
            ProductionPlan.PlannedStage stage = plan.stages.get(offloadForFetchStage);
            ActiveMachineRun run = runningStages.get(offloadForFetchStage);
            Map<ItemKey, Integer> keep = run == null ? stage.consumedInputs : run.getRemainingTopUpDeficits();
            StorageDepositAction deposit = createStorageDepositIfNeeded(mc, stage, keep,
                    Math.max(4, countFreeMainInvSlots(mc) + 1));
            if (deposit != null) {
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return;
            }
        }
        pauseForFetchSpace(mc);
    }

    private void pauseForFetchSpace(Minecraft mc) {
        pauseByUser(mc);
        TaskManager.sendChat(net.minecraft.util.EnumChatFormatting.YELLOW + RtsI18n.zhEn(
                "背包空间不足，已暂停并保留进度。请腾出背包空格或提供可存入的箱子，再点继续。",
                "Inventory cannot fit the next inputs. Free inventory space or provide writable storage, then resume."));
    }

    private void launchPendingStage(Minecraft mc, ProductionPlan.PlannedStage readyToStart, BlockPos3 feet) {
        if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT
                && readyToStart.station != null) {
            // FIX-018：将熔化工序精准路由至其下游浇铸站点所绑定的同一座冶炼炉
            BlockPos3 targetSmeltery = SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(plan, readyToStart);
            launchParallelSmelteryMelts(mc, readyToStart, targetSmeltery != null ? targetSmeltery : readyToStart.station.pos);
            return;
        }
        // 将非机器工序（CRAFTING_STATION、CAULDRON、WATER_SOURCE、TIC_*）动态重绑定至离玩家最近的可用站点！
        if (!readyToStart.recipe.isMachineRecipe()) {
            WorldStation liveStation = findFreeCompatibleStation(readyToStart, feet);
            if (readyToStart.station != null && liveStation == null) {
                if (stickyFetchStageIdx == readyToStart.stageIndex) stickyFetchStageIdx = -1;
                return;
            }
            readyToStart = rebindStageStation(readyToStart, liveStation);
        }

        int neededFetchSlots = estimateInputSlotsNeeded(
                mc, readyToStart.consumedInputs, readyToStart.recipe.isMachineRecipe());
        int minFree = computeMinFreeSlotsForPendingStage(readyToStart, neededFetchSlots);
        // FIX-034：若玩家随身已集齐首波可流式启动的机器输入且本轮无需再取物，跳过多余卸货直接前往机器装填
        Map<ItemKey, Integer> pendingLiveInv = collectUnreservedPlayerInventoryStock(mc);
        int pendingFreeSlots = countFreeMainInvSlots(mc);
        boolean carryingReadyInitialWave = pendingFreeSlots >= FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH
                && canStreamCarriedWaveNow(mc, pendingLiveInv, readyToStart, null);
        StorageFetchAction fetch = createStorageFetchIfNeeded(mc, readyToStart);
        boolean readyToCraft = fetch == null && readyToStart.recipe.isCraftingRecipe()
                && readyToStart.recipe.extraOutputs.isEmpty() && ProductionPlanner.bucketSlotsPerBatch(readyToStart.recipe) == 0
                && hasAllRequiredInputsAndToolsInInventory(pendingLiveInv, readyToStart)
                && hasSpaceForCraftOutput(mc, readyToStart, pendingFreeSlots);
        if (!(readyToCraft || (carryingReadyInitialWave && fetch == null)) || bucketSlotGrowth(readyToStart) > 0) {
            StorageDepositAction deposit = createStorageDepositIfNeeded(mc, readyToStart, readyToStart.consumedInputs, minFree);
            if (deposit != null) {
                startStep(deposit, -1, false, false, deposit.getChestPos());
                return;
            }
            fetch = createStorageFetchIfNeeded(mc, readyToStart);
        }
        if (fetch != null) {
            stickyFetchStageIdx = readyToStart.stageIndex;
            startStep(fetch, -1, false, false, fetch.getChestPos());
            return;
        }
        if (stickyFetchStageIdx == readyToStart.stageIndex) {
            stickyFetchStageIdx = -1;
        }

        // [FIX-035 / BUG-035]：当 deposit == null 且 fetch == null 时，严格核验玩家背包内是否已真实持有启动当前工序所需的物料
        // （机器工序至少持有 >=1 批完整输入与全部工具，非机器工序持有完整输入与工具）；严禁在背包与箱子双满（freeSlots == 0）时
        // 穿过 fetch == null 空手跑去打开机器误报 "Missing input in inventory"！
        Map<ItemKey, Integer> postFetchLiveInv = collectUnreservedPlayerInventoryStock(mc);
        int postFetchFreeSlots = countFreeMainInvSlots(mc);
        boolean readyWithCarriedInputs = readyToStart.recipe.isMachineRecipe()
                ? canStreamCarriedWaveNow(mc, postFetchLiveInv, readyToStart, null)
                : hasAllRequiredInputsAndToolsInInventory(postFetchLiveInv, readyToStart);
        int bucketGrowth = bucketSlotGrowth(readyToStart);
        if (bucketGrowth > 0 && (postFetchFreeSlots < bucketGrowth + FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH
                || !surplusBucketSlots(mc, readyToStart, readyToStart.consumedInputs).isEmpty())) {
            if (jobTick - lastDepositZeroTick < 100L) return;
            pauseByUser(mc);
            TaskManager.sendChat(net.minecraft.util.EnumChatFormatting.YELLOW + RtsI18n.zhEn(
                    "桶没有足够的摆放空间，已保留合成进度。请腾出背包或仓库空间后继续。",
                    "Not enough room for filled buckets. Free inventory or storage space and resume."));
            return;
        }
        if (!readyWithCarriedInputs) {
            closeOpenCraftingStationIfAny(mc);
            if (capacityBlockedStage == readyToStart.stageIndex || StorageFullGuardPolicy.shouldAbortForFullInventoryAndStorage(
                    false, false, false, postFetchFreeSlots)) {
                offloadForFetchStage = readyToStart.stageIndex;
                continueOffloadForFetch(mc);
                return;
            } else {
                failureReason = RtsI18n.zhEn(
                        "无法从附近存储容器提取工序所需原料（请检查箱子库存与背包空间）：" + readyToStart,
                        "Could not fetch required inputs from nearby storage for stage: " + readyToStart);
            }
            GtnhRtsMod.LOG.error("[ParallelJob] {}", failureReason);
            state = State.FAILED;
            return;
        }

        BlockPos3 postStageHint = resolvePostStageTargetHint(mc, readyToStart);
        if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.NASA_T1_WORKBENCH) {
            if (readyToStart.station == null || readyToStart.station.type != StationType.NASA_T1_WORKBENCH) {
                state = State.FAILED;
                failureReason = "Tier 1 NASA workbench not available";
                return;
            }
            closeOpenCraftingStationIfAny(mc);
            startStep(new com.gtnhrts.execution.actions.NasaWorkbenchAction(readyToStart, postStageHint),
                    readyToStart.stageIndex, false, false, readyToStart.station.pos);
            return;
        }

        if (readyToStart.recipe.isTinkersRecipe()) {
            // Bug #9：只要仍有必需材料缺失，绝不白跑去打开部件加工台（Part Builder）或模具桌（Stencil Table）！
            Map<ItemKey, Integer> liveInv = collectUnreservedPlayerInventoryStock(mc);
            for (Map.Entry<ItemKey, Integer> req : readyToStart.consumedInputs.entrySet()) {
                if (req.getKey() == null || req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
                int have = countMatching(liveInv, req.getKey());
                if (have < req.getValue()) {
                    closeOpenCraftingStationIfAny(mc);
                    failureReason = "Missing Part Builder material in inventory: " + req.getKey().displayName
                            + " (need " + req.getValue() + ", have " + have + ")";
                    GtnhRtsMod.LOG.warn("[ParallelJob] Aborting Tinkers stage before opening station: {}", failureReason);
                    state = State.FAILED;
                    return;
                }
            }
            com.gtnhrts.execution.actions.TinkersCraftAction tic =
                    new com.gtnhrts.execution.actions.TinkersCraftAction(readyToStart)
                            .withNextTargetHint(postStageHint);
            startStep(tic, readyToStart.stageIndex, false, false,
                    tic.getStation() != null ? tic.getStation().pos : null);
            return;
        }
        if (readyToStart.recipe.isTinkersSmelteryRecipe()) {
            // FIX-015：若该浇铸工序此前已通过流式泄放提前浇铸了部分或全部批次，则直接结项或仅补浇剩余尾批（并在尾批结束时取回模具）
            if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE
                    || readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_BASIN) {
                int alreadyPoured = streamingCastBatchesDone.getOrDefault(readyToStart.stageIndex, 0);
                if (alreadyPoured >= readyToStart.batches) {
                    markStageCompleted(readyToStart.stageIndex);
                    if (completedCount >= plan.stages.size()) {
                        closeOpenCraftingStationIfAny(mc);
                        highlightedTarget = null;
                        state = State.COMPLETED;
                    }
                    return;
                }
                if (alreadyPoured > 0) {
                    com.gtnhrts.execution.actions.TinkersSmelteryAction remCast =
                            com.gtnhrts.execution.actions.TinkersSmelteryAction.createStreamingCastSlice(
                                            readyToStart, readyToStart.batches - alreadyPoured, true)
                                    .withNextTargetHint(postStageHint);
                    startStep(remCast, readyToStart.stageIndex, false, false, remCast.getCurrentHighlightPos());
                    return;
                }
            }
            String allowedAlloy = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, readyToStart);
            com.gtnhrts.execution.actions.TinkersSmelteryAction sm =
                    new com.gtnhrts.execution.actions.TinkersSmelteryAction(readyToStart)
                            .withAllowedAlloyOutput(allowedAlloy)
                            .withNextTargetHint(postStageHint);
            startStep(sm, readyToStart.stageIndex, false, false, sm.getCurrentHighlightPos());
            return;
        }
        if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.CAULDRON_WASH) {
            com.gtnhrts.execution.actions.CauldronWashAction wash =
                    new com.gtnhrts.execution.actions.CauldronWashAction(readyToStart);
            startStep(wash, readyToStart.stageIndex, false, false,
                    wash.getStation() != null ? wash.getStation().pos : null);
            return;
        }
        if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.WATER_FILL) {
            com.gtnhrts.execution.actions.WaterFillAction wf =
                    new com.gtnhrts.execution.actions.WaterFillAction(readyToStart);
            startStep(wf, readyToStart.stageIndex, false, false,
                    wf.getStation() != null ? wf.getStation().pos : null);
            return;
        }
        if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.CHISEL) {
            com.gtnhrts.execution.actions.ChiselCraftAction chisel =
                    new com.gtnhrts.execution.actions.ChiselCraftAction(readyToStart);
            startStep(chisel, readyToStart.stageIndex, false, false, null);
            return;
        }
        if (readyToStart.recipe.isProductionLineRecipe()) {
            String mid = readyToStart.recipe.machineId;
            com.gtnhrts.lines.ProductionLine line = null;
            for (com.gtnhrts.lines.ProductionLine cand : com.gtnhrts.lines.ProductionLineStore.get().getAllLines()) {
                if (cand.enabled && cand.virtualStationMachineId().equals(mid)) {
                    line = cand;
                    break;
                }
            }
            if (line == null) {
                failureReason = "Production line not found for " + mid;
                state = State.FAILED;
                return;
            }
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, readyToStart.station, jobTick);
            run.boundLine = line;
            runningStages.put(readyToStart.stageIndex, run);
            GtnhRtsMod.LOG.info("[ParallelJob] Dispatching {} line '{}' ({}): {}",
                    line.mode, line.name, runningStages.size(), readyToStart);
            com.gtnhrts.execution.actions.ProductionLineAction pla =
                    new com.gtnhrts.execution.actions.ProductionLineAction(
                            run, line, com.gtnhrts.execution.actions.ProductionLineAction.Mode.LOAD_ONLY)
                            .withNextTargetHint(postStageHint);
            startStep(pla, readyToStart.stageIndex, true, false, pla.getCurrentHighlightPos());
            return;
        }
        if (!readyToStart.recipe.isMachineRecipe()) {
            boolean reuseOpen = openCraftingStationPos != null
                    && readyToStart.station != null
                    && openCraftingStationPos.equals(readyToStart.station.pos)
                    && HeadlessContainerHelper.getOpenServerContainer(mc) != null;
            boolean keepOpenNext = hasImmediateNextCraftAtSameStation(mc, readyToStart);
            CraftStationAction craft = new CraftStationAction(readyToStart, reuseOpen, keepOpenNext)
                    .withNextTargetHint(keepOpenNext ? null : postStageHint);
            if (!reuseOpen) {
                closeOpenCraftingStationIfAny(mc);
            }
            openCraftingStationPos = (keepOpenNext && readyToStart.station != null) ? readyToStart.station.pos : null;
            startStep(craft, readyToStart.stageIndex, false, false,
                    craft.getStation() != null ? craft.getStation().pos : null);
            return;
        }

        WorldStation assigned = findFreeCompatibleStation(readyToStart, feet);
        if (assigned == null) {
            // 若原绑定机器当前正被其他并行阶段占用且基地无其他物理兼容空闲机器，安全放弃本轮派发等待机器释放，绝不强行抢占（FIX-042）
            if (readyToStart.station != null && isStationOccupied(readyToStart.station.pos)) {
                return;
            }
            // [FIX-072 / BUG-045]：若原计划机器在运行期已被加入黑名单或落出当前闭世界白名单，绝不强行派发至该禁用站点！
            if (readyToStart.station != null && !isStationRuntimePermitted(readyToStart.station, feet)) {
                failureReason = com.gtnhrts.client.RtsI18n.zhEn(
                        "目标工作站已被黑名单/白名单禁用且无可用替代机器: ",
                        "Assigned station is blocked by blacklist/whitelist and no compatible alternative is available: ")
                        + readyToStart.station.displayName + " @" + readyToStart.station.pos;
                state = State.FAILED;
                return;
            }
            assigned = readyToStart.station;
        }
        BlockPos3 postMachineHint = peekNextReadyPendingStationPos(
                mc, assigned != null ? assigned.pos : feet, readyToStart.stageIndex);
        if (postMachineHint == null) {
            postMachineHint = postStageHint;
        }
        // 模式 1（单机显式 I/O 代理产线）：若分配的机器绑定了显式代理产线，
        // 始终通过其 INPUT_PORT / OUTPUT_PORT 配合客户端 VirtualMachineShadow 进行路由！
        com.gtnhrts.lines.ProductionLine singleProxy = assigned != null
                ? com.gtnhrts.lines.ProductionLineStore.get().findSingleMachineProxy(assigned.pos)
                : null;
        if (singleProxy != null) {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            run.boundLine = singleProxy;
            runningStages.put(readyToStart.stageIndex, run);
            GtnhRtsMod.LOG.info("[ParallelJob] Dispatching SINGLE_MACHINE_PROXY '{}' on {}@{}: {}",
                    singleProxy.name, assigned.displayName, assigned.pos, readyToStart);
            com.gtnhrts.execution.actions.ProductionLineAction pla =
                    new com.gtnhrts.execution.actions.ProductionLineAction(
                            run, singleProxy, com.gtnhrts.execution.actions.ProductionLineAction.Mode.LOAD_ONLY)
                            .withNextTargetHint(postMachineHint);
            startStep(pla, readyToStart.stageIndex, true, false, pla.getCurrentHighlightPos());
            return;
        }
        boolean isMultiblock = assigned != null && assigned.type == StationType.GT_MULTIBLOCK;
        boolean producesHotUnprotected = HotItemSafetyHelper.stageProducesHotItem(readyToStart)
                && !HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        int estTicksOnAssigned = assigned != null
                ? WorldStation.estimateDurationTicksOn(
                        assigned, readyToStart.recipe.durationTicks, readyToStart.recipe.minTier, readyToStart.batches)
                : readyToStart.estimatedDurationTicks();
        boolean isChanced = readyToStart.recipe.outputChance < 10000;
        // FIX-034：若因不可堆叠流体桶槽位封顶导致当前随身仅携带部分波次原料，强制视同超出单次装填容量（走 LOAD_ONLY 立即返程续取下一波）
        boolean partialStreamingWave = !hasAllRequiredInputsInInventory(
                collectUnreservedPlayerInventoryStock(mc), readyToStart);
        boolean exceedsSingleLoad = exceedsSingleblockLoadCapacity(readyToStart, assigned) || partialStreamingWave;
        double nearestAltDist = findNearestParallelizableWorkDist(
                mc, assigned != null ? assigned.pos : feet, readyToStart.stageIndex);
        boolean hasAltWork = Double.isFinite(nearestAltDist);
        boolean runAsync = TravelAwareDispatchPolicy.shouldRunAsync(
                isMultiblock, producesHotUnprotected, isChanced, exceedsSingleLoad,
                estTicksOnAssigned, hasAltWork, nearestAltDist);

        if (assigned != null && assigned.type == StationType.GT_SINGLEBLOCK) {
            String outTankFluid = MachineProcessAction.getActualOutputTankFluid(readyToStart.recipe);
            if (outTankFluid != null) {
                stationLastOutputFluid.put(assigned.pos, outTankFluid);
            }
        }

        if (runAsync) {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            runningStages.put(readyToStart.stageIndex, run);
            GtnhRtsMod.LOG.info("[ParallelJob] Dispatching ASYNC ({} concurrent) on {}@{}: {}",
                    runningStages.size(), assigned != null ? assigned.displayName : "?",
                    assigned != null ? assigned.pos : "?", readyToStart);
            Map<ItemKey, Integer> prot = computePlayerInventorySolidReservationsExcludingStage(readyToStart.stageIndex);
            if (isMultiblock) {
                MultiblockProcessAction mb = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.LOAD_ONLY, prot);
                startStep(mb, readyToStart.stageIndex, true, false, mb.getCurrentHighlightPos());
            } else {
                MachineProcessAction mp = new MachineProcessAction(run, MachineProcessAction.Mode.LOAD_ONLY, true, prot)
                        .withNextTargetHint(postMachineHint);
                startStep(mp, readyToStart.stageIndex, true, false, mp.getStation().pos);
            }
        } else {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            Map<ItemKey, Integer> prot = computePlayerInventorySolidReservationsExcludingStage(readyToStart.stageIndex);
            MachineProcessAction mp = new MachineProcessAction(run, MachineProcessAction.Mode.FULL, false, prot)
                    .withNextTargetHint(postStageHint);
            startStep(mp, readyToStart.stageIndex, false, false, mp.getStation().pos);
        }
    }

    private boolean isBootstrapStage(ProductionPlan.PlannedStage s) {
        return s != null && plan.fluidCellBootstrapStageIndex >= 0
                && s.stageIndex <= plan.fluidCellBootstrapStageIndex;
    }

    private boolean isHighPriorityParallelStage(ProductionPlan.PlannedStage s) {
        if (s == null || !s.recipe.isMachineRecipe()) return false;
        if (s.station != null && s.station.type == StationType.GT_MULTIBLOCK) return true;
        return s.estimatedDurationTicks() >= 160 || plan.getCriticalPathTicks(s.stageIndex) >= 400;
    }

    private ActiveMachineRun findRunningHotTopUpStage(ItemKey hotKey) {
        if (hotKey == null) return null;
        for (ActiveMachineRun run : runningStages.values()) {
            if (!run.hasRemainingInputsToLoad()) continue;
            for (Map.Entry<ItemKey, Integer> e : run.getRemainingTopUpDeficits().entrySet()) {
                if (e.getValue() > 0 && HotItemSafetyHelper.hotItemMatchesInput(hotKey, e.getKey())) {
                    return run;
                }
            }
        }
        return null;
    }

    private ProductionPlan.PlannedStage findReadyHotConsumerStage(Minecraft mc, BlockPos3 feet, ItemKey hotKey) {
        if (hotKey == null) return null;
        Map<ItemKey, Integer> playerInv = collectUnreservedPlayerInventoryStock(mc);
        Map<ItemKey, Integer> totalAvail = collectUnreservedAvailableStock(mc);
        boolean heatProtected = HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        ProductionPlan.PlannedStage best = null;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            boolean consumesThisHot = false;
            for (ItemKey in : s.consumedInputs.keySet()) {
                if (HotItemSafetyHelper.hotItemMatchesInput(hotKey, in)) {
                    consumesThisHot = true;
                    break;
                }
            }
            if (!consumesThisHot) continue;
            if (!areDependenciesComplete(s)) continue;
            WorldStation free = s.station != null ? findFreeCompatibleStation(s, feet) : null;
            if (s.station != null && free == null) continue;
            if (!hasInputsPhysicallyAvailable(totalAvail, s)) continue;
            // Batch Fix #44：无隔热防护时，绝不将随身高温物品直接交给仍需绕路去仓储/AE2 补拿普通输入或工具的消费工序——
            // 必须先把高温物品安全卸入缓冲容器！
            if (!heatProtected && !hasAllNonHotInputsInInventory(playerInv, s)) {
                continue;
            }
            if (best == null || HotItemSafetyHelper.isVacuumFreezerStage(s)) {
                best = s;
                if (HotItemSafetyHelper.isVacuumFreezerStage(s)) break;
            }
        }
        return best;
    }

    /** 校验玩家背包快照 {@code playerInv} 是否已备齐工序 {@code s} 的全部固体/流体消耗输入（已抵扣目标机器常备输入槽实量）及必需工具。 */
    private boolean hasAllRequiredInputsInInventory(Map<ItemKey, Integer> playerInv, ProductionPlan.PlannedStage s) {
        if (s == null) return true;
        for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
            ItemKey k = e.getKey();
            int rawNeed = e.getValue() != null ? e.getValue() : 0;
            if (k == null || rawNeed <= 0 || k.isSmelteryFluid()) continue;
            int need = computeNetRequiredAmountAfterStandingTank(s, k, rawNeed);
            if (need <= 0) continue;
            if (k.isFluid()) {
                int haveFluid = countFluidEquivalentInInventory(playerInv, k.getFluidName());
                if (haveFluid < need) return false;
            } else if (countMatching(playerInv, k) < need) {
                return false;
            }
        }
        for (ItemKey tool : s.requiredTools) {
            if (tool != null && countMatching(playerInv, tool) < 1) {
                return false;
            }
        }
        return true;
    }

    /**
     * 统计玩家背包快照中等效持有的目标流体总毫桶数：
     * 当快照已由库存采集器生成显式虚拟流体键（{@code fluid:<name>}，已扣除实体预留单元）时直接汇总虚拟流体键，避免对实体容器重复双计；
     * 仅在未含任何虚拟流体键的纯合成测试映射表下回退按实体容器名称折算（FIX-040）。
     */
    private static int countFluidEquivalentInInventory(Map<ItemKey, Integer> playerInv, String fluidName) {
        if (playerInv == null || fluidName == null || fluidName.isEmpty()) return 0;
        int explicitFluidTotal = 0;
        boolean sawAnyExplicitFluidKey = false;
        for (Map.Entry<ItemKey, Integer> e : playerInv.entrySet()) {
            ItemKey k = e.getKey();
            int cnt = e.getValue() != null ? e.getValue() : 0;
            if (k == null) continue;
            if (k.isFluid()) {
                sawAnyExplicitFluidKey = true;
                if (cnt > 0 && fluidName.equalsIgnoreCase(k.getFluidName())) {
                    explicitFluidTotal += cnt;
                }
            }
        }
        if (sawAnyExplicitFluidKey) {
            return explicitFluidTotal;
        }
        // 若输入快照是由 collectUnreservedPlayerInventoryStock 生成，可能因所有容器均被实体预留而移除了 fluid:<name> 键；
        // 仅当快照中完全不存在受管理流体标记时才作为纯物品映射做容器折算。
        int containerFallback = 0;
        for (Map.Entry<ItemKey, Integer> e : playerInv.entrySet()) {
            ItemKey k = e.getKey();
            int cnt = e.getValue() != null ? e.getValue() : 0;
            if (k == null || cnt <= 0 || k.isFluid()) continue;
            String contained = FluidContainerReservationPolicy.resolveHeadlessContainedFluidName(k);
            if (contained != null && fluidName.equalsIgnoreCase(contained)) {
                containerFallback += cnt * 1000;
            }
        }
        return containerFallback;
    }

    /**
     * FIX-020：判断背包中的高温/深冷危险物品 {@code hotKey} 是否正由当前粘滞分批取物工序或活动步骤作为刚需输入/工具占用，
     * 防止跨箱取齐热锭途中被防烫伤逻辑反复卸回箱子造成死循环。
     */
    private boolean isHotItemReservedByActiveFetchStage(ItemKey hotKey) {
        if (hotKey == null) return false;
        int[] candidateIdxs = new int[]{stickyFetchStageIdx, activeStepStageIdx};
        for (int idx : candidateIdxs) {
            if (idx < 0 || idx >= plan.stages.size() || completedStages[idx] || runningStages.containsKey(idx)) {
                continue;
            }
            ProductionPlan.PlannedStage s = plan.stages.get(idx);
            if (!areDependenciesComplete(s)) continue;
            for (ItemKey in : s.consumedInputs.keySet()) {
                if (HotItemSafetyHelper.hotItemMatchesInput(hotKey, in)) {
                    return true;
                }
            }
            for (ItemKey tool : s.requiredTools) {
                if (HotItemSafetyHelper.hotItemMatchesInput(hotKey, tool)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasAllNonHotInputsInInventory(Map<ItemKey, Integer> playerInv, ProductionPlan.PlannedStage s) {
        if (s == null) return true;
        for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
            if (e.getKey() == null || e.getValue() <= 0 || e.getKey().isSmelteryFluid()) continue;
            if (HotItemSafetyHelper.isHotKey(e.getKey())) continue;
            int need = computeNetRequiredAmountAfterStandingTank(s, e.getKey(), e.getValue());
            if (need <= 0) continue;
            if (countMatching(playerInv, e.getKey()) < need) {
                return false;
            }
        }
        for (ItemKey tool : s.requiredTools) {
            if (tool != null && !HotItemSafetyHelper.isHotKey(tool) && countMatching(playerInv, tool) < 1) {
                return false;
            }
        }
        return true;
    }

    /**
     * Batch Fix #44：在从 {@code hotProducer} 收取高温产物之前，先检查其直接下游消费工序是否仍需从仓储
     * 提取任何非高温输入或工具。若是，则优先提取这些非高温物料（或为其腾出背包空间），
     * 让高温物品留在产出机器内部直到真正上机合成的那一刻！
     */
    private IExecutionStep createDownstreamNonHotPrepStep(Minecraft mc, ActiveMachineRun hotProducer) {
        if (hotProducer == null || hotProducer.stage == null) return null;
        int prodIdx = hotProducer.stage.stageIndex;
        ItemKey hotOut = hotProducer.stage.recipe.primaryOutput;
        BlockPos3 hotCollectHint = resolveCollectTargetPos(hotProducer);
        Map<ItemKey, Integer> playerInv = collectUnreservedPlayerInventoryStock(mc);
        Map<ItemKey, Integer> totalAvail = collectUnreservedAvailableStock(mc);
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage consumer = plan.stages.get(i);
            boolean consumesHot = consumer.dependsOn.contains(prodIdx);
            if (!consumesHot) {
                for (ItemKey in : consumer.consumedInputs.keySet()) {
                    if (HotItemSafetyHelper.hotItemMatchesInput(hotOut, in)) {
                        consumesHot = true;
                        break;
                    }
                }
            }
            if (!consumesHot) continue;
            // 仅当除 hotProducer 以外的所有其他前置依赖均已完成时才提前备料
            boolean otherDepsDone = true;
            for (int dep : consumer.dependsOn) {
                if (dep != prodIdx && dep >= 0 && dep < completedStages.length && !completedStages[dep]) {
                    otherDepsDone = false;
                    break;
                }
            }
            if (!otherDepsDone) continue;
            Map<ItemKey, Integer> missingNonHot = new LinkedHashMap<>();
            for (Map.Entry<ItemKey, Integer> e : consumer.consumedInputs.entrySet()) {
                ItemKey k = e.getKey();
                if (k == null || e.getValue() <= 0 || k.isSmelteryFluid() || HotItemSafetyHelper.isHotKey(k)) continue;
                int netNeed = computeNetRequiredAmountAfterStandingTank(consumer, k, e.getValue());
                if (netNeed <= 0) continue;
                int have = countMatching(playerInv, k);
                if (have < netNeed && countMatching(totalAvail, k) > have) {
                    missingNonHot.put(k, netNeed - have);
                }
            }
            for (ItemKey tool : consumer.requiredTools) {
                if (tool == null || HotItemSafetyHelper.isHotKey(tool)) continue;
                if (countMatching(playerInv, tool) < 1 && countMatching(totalAvail, tool) >= 1) {
                    missingNonHot.putIfAbsent(tool, 1);
                }
            }
            if (missingNonHot.isEmpty()) continue;
            int minFree = Math.max(4, estimateInputSlotsNeeded(mc, missingNonHot) + 2);
            StorageDepositAction dep = createStorageDepositIfNeeded(mc, consumer, missingNonHot, minFree);
            if (dep != null) {
                if (hotCollectHint != null && !WorldStation.isZeroWalkVirtualStorage(hotCollectHint)) {
                    dep.withNextTargetHint(hotCollectHint);
                }
                GtnhRtsMod.LOG.info("[AntiScald] Freeing slots to pre-fetch non-hot inputs for {} before collecting hot {}",
                        consumer, hotOut.displayName);
                return dep;
            }
            StorageFetchAction fetch = buildBatchFetchFromDeficits(mc, playerInv, missingNonHot, consumer.stageIndex);
            if (fetch != null) {
                if (hotCollectHint != null && !WorldStation.isZeroWalkVirtualStorage(hotCollectHint)) {
                    fetch.withNextTargetHint(hotCollectHint);
                }
                GtnhRtsMod.LOG.info("[AntiScald] Pre-fetching {} non-hot input(s) for {} BEFORE draining/collecting hot {} from {}",
                        missingNonHot.size(), consumer, hotOut.displayName, hotProducer.stage);
                return fetch;
            }
        }
        return null;
    }

    private StorageDepositAction createHotItemOffloadStep(Minecraft mc) {
        List<WorldStation> storages = StationRegistry.get().getStationsOfType(StationType.STORAGE);
        if (storages.isEmpty()) return null;
        BlockPos3 bestChest = null;
        double bestDist = Double.MAX_VALUE;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        for (WorldStation s : storages) {
            if (WorldStation.isVirtualBackpackPos(s.pos)) continue;
            if (fullDepositChests.contains(s.pos)) continue;
            if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicDeposit(s.pos)) continue;
            boolean isWireless = StationRegistry.AE2_WIRELESS_POS.equals(s.pos);
            if (isWireless) {
                if (!snap.containsKey(s.pos)) continue;
            } else {
                TileEntity te = mc.theWorld.getTileEntity(s.pos.x, s.pos.y, s.pos.z);
                if (com.gtnhrts.compat.UnifiedStorageBridge.isRestrictedNonDepositTile(te)) continue;
                if (StationRegistry.get().getKnownFreeSlots(s.pos) == 0) continue;
            }
            double d = StationRegistry.effectiveStorageDistSq(s.pos, feet);
            if (d < bestDist) {
                bestDist = d;
                bestChest = s.pos;
            }
        }
        if (bestChest == null) return null;
        return createHotItemOffloadStepAtChest(mc, bestChest, Collections.emptySet());
    }

    /** 创建紧急防烫伤卸货步骤，同时显式豁免当前分批取物工序正在凑齐的保留危险物品集 {@code heldForActiveStage}（FIX-020）。 */
    private StorageDepositAction createHotItemOffloadStep(Minecraft mc, Set<ItemKey> heldForActiveStage) {
        StorageDepositAction base = createHotItemOffloadStep(mc);
        if (base == null) return null;
        return createHotItemOffloadStepAtChest(mc, base.getChestPos(), heldForActiveStage);
    }

    /** 在指定安全箱处构建仅卸载无防护且未被活动工序占用的危险源的卸货动作（关闭工具去重以免顺带卸掉在用工具）。 */
    private StorageDepositAction createHotItemOffloadStepAtChest(Minecraft mc, BlockPos3 bestChest, Set<ItemKey> heldForActiveStage) {
        // 保护背包中每一件非高温物品、已受玩家护甲/药水保护的物品、以及当前就绪工序正在分批凑齐的刚需物品！
        Set<ItemKey> keepProtected = new HashSet<>();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            ItemKey k = ItemKeyAdapter.fromStack(st);
            if (k == null) continue;
            boolean unprotectedHazard = HotItemSafetyHelper.isHotItem(st)
                    && !HotItemSafetyHelper.isPlayerProtectedAgainst(mc.thePlayer, st);
            boolean heldByActive = false;
            if (heldForActiveStage != null) {
                for (ItemKey held : heldForActiveStage) {
                    if (held != null && (held.matches(k) || k.matches(held))) {
                        heldByActive = true;
                        break;
                    }
                }
            }
            if (!unprotectedHazard || heldByActive) {
                keepProtected.add(k);
            }
        }
        return new StorageDepositAction(bestChest, keepProtected, 36).withDeduplicateKeptTools(false);
    }

    private void monitorSuspendedFurnaces(Minecraft mc) {
        if (userPaused || !furnaceSuspended) return;
        if (runningStages.isEmpty()) {
            resumeFromPause();
            return;
        }
        // 每 10 tick（0.5 秒）轮询一次燃烧中的熔炉是否完成或预估耗时是否已满，全程不锁定玩家输入控制
        if ((jobTick % 10L) != 0L) return;
        boolean anyStillWorking = false;
        long maxRemTicks = 0L;
        for (ActiveMachineRun r : runningStages.values()) {
            if (r == null) continue;
            if (r.isWorkingInWorld(mc) || r.isProductionLineRun()) {
                anyStillWorking = true;
            }
            long rem = r.estimateRemainingTicks(jobTick);
            if (rem > maxRemTicks) {
                maxRemTicks = rem;
            }
        }
        if (maxRemTicks <= 0L) {
            furnaceOvertimeSuspendedTicks += 10;
        } else {
            furnaceOvertimeSuspendedTicks = 0;
        }
        // FIX-009：一旦所有熔炉均已停火完工，或预估烧制耗时归零后超时满阈值，无需等待人工按键即自动唤醒继续收集产物
        if (FurnaceSuspendPolicy.shouldAutoResumeSuspendedFurnace(
                userPaused, furnaceSuspended, anyStillWorking, maxRemTicks, furnaceOvertimeSuspendedTicks)) {
            resumeFromPause();
            String msg = RtsI18n.zhEn(
                    "熔炉/机器烧制就绪，已自动继续收集产物",
                    "Furnace/machine smelting ready; auto-resuming collection");
            try {
                if (mc != null && mc.thePlayer != null) {
                    mc.thePlayer.playSound("random.orb", 0.55F, 1.25F);
                }
            } catch (Throwable ignored) {}
            com.gtnhrts.ui.island.MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("烧制继续", "Smelting Resumed"),
                    msg,
                    "ok");
            com.gtnhrts.ui.screen.Builder3DHud.postGlobalToast(msg);
            TaskManager.sendChat(net.minecraft.util.EnumChatFormatting.GREEN + "[GTNH-RTS] " + msg);
            GtnhRtsMod.LOG.info("[ParallelJob] Auto-resumed suspended furnace run(s) (anyStillWorking={}, maxRemTicks={}, overtimeTicks={})",
                    anyStillWorking, maxRemTicks, furnaceOvertimeSuspendedTicks);
        }
    }

    private int estimateInputSlotsNeeded(Minecraft mc, Map<ItemKey, Integer> reqs) {
        return estimateInputSlotsNeeded(mc, reqs, false);
    }

    /**
     * 结合存储容器内真实容器规格（如不可堆叠水陶桶 vs 64 堆叠流体单元）估算本轮缺口所需的背包输入槽位数（FIX-034），
     * 并对可流式分波次装填的机器工序施加单波次槽位上限封顶。
     */
    private int estimateInputSlotsNeeded(Minecraft mc, Map<ItemKey, Integer> reqs, boolean streamableMachineOrCollect) {
        if (reqs == null || reqs.isEmpty()) return 0;
        Map<ItemKey, Integer> inv = collectUnreservedPlayerInventoryStock(mc);
        int slots = 0;
        for (Map.Entry<ItemKey, Integer> e : reqs.entrySet()) {
            if (e.getKey().isSmelteryFluid()) continue;
            int deficit = e.getValue() - countMatching(inv, e.getKey());
            if (deficit <= 0) continue;
            // FIX-034：按仓储内真实流体容器堆叠上限（如水陶桶为 1、单元为 64）与单件毫桶容量计算槽位数并做单波次封顶
            int[] spec = resolveStoredContainerSpec(mc, null, null, e.getKey());
            int maxStack = Math.max(1, spec[0]);
            int unit = e.getKey().isFluid() ? Math.max(1, spec[1]) : 1;
            int items = (deficit + unit - 1) / unit;
            slots += Math.max(1, (items + maxStack - 1) / maxStack);
        }
        return FetchCapacityPolicy.clampSingleWaveSlotEstimate(slots, streamableMachineOrCollect);
    }

    private void startStep(IExecutionStep step, int stageIdx, boolean isLoad, boolean isCollect, BlockPos3 highlight) {
        if (step instanceof StorageFetchAction) {
            BlockPos3 cpos = ((StorageFetchAction) step).getChestPos();
            if (cpos != null) currentSweepVisitedChests.add(cpos);
            if (currentSweepStops <= 0) currentSweepStops = 1;
        } else {
            currentSweepVisitedChests.clear();
            currentSweepStops = 0;
        }
        if (openCraftingStationPos != null) {
            boolean reusing = (step instanceof CraftStationAction)
                    && ((CraftStationAction) step).isReusingAlreadyOpen()
                    && ((CraftStationAction) step).getStation() != null
                    && openCraftingStationPos.equals(((CraftStationAction) step).getStation().pos);
            if (!reusing) {
                closeOpenCraftingStationIfAny(Minecraft.getMinecraft());
            }
        }
        this.activeStep = step;
        this.activeStepStageIdx = stageIdx;
        this.activeStepIsLoad = isLoad;
        this.activeStepIsCollect = isCollect;
        this.highlightedTarget = highlight;
    }

    private void closeOpenCraftingStationIfAny(Minecraft mc) {
        if (openCraftingStationPos != null) {
            openCraftingStationPos = null;
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
    }

    /**
     * 纯 Java 推演 {@code current} 工序完成后的预期背包库存：必须先扣除 {@code current.consumedInputs}，
     * 再计入 {@code current} 产出的成品，严防共用原料被重复计数！
     */
    public static Map<ItemKey, Integer> computeProjectedInventoryAfterStage(
            Map<ItemKey, Integer> currentInv,
            ProductionPlan.PlannedStage current) {
        Map<ItemKey, Integer> projected = new LinkedHashMap<>();
        if (currentInv != null) {
            for (Map.Entry<ItemKey, Integer> e : currentInv.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                    projected.put(e.getKey(), e.getValue());
                }
            }
        }
        if (current == null) return projected;

        // 1. 首先扣除当前工序消耗的输入原料 consumedInputs！
        for (Map.Entry<ItemKey, Integer> consumed : current.consumedInputs.entrySet()) {
            ItemKey reqKey = consumed.getKey();
            int remToDeduct = consumed.getValue() != null ? consumed.getValue() : 0;
            if (reqKey == null || remToDeduct <= 0 || reqKey.isSmelteryFluid()) continue;
            for (Map.Entry<ItemKey, Integer> invEntry : projected.entrySet()) {
                if (remToDeduct <= 0) break;
                int have = invEntry.getValue();
                if (have <= 0) continue;
                if (invEntry.getKey().matches(reqKey) || reqKey.matches(invEntry.getKey())) {
                    int take = Math.min(have, remToDeduct);
                    invEntry.setValue(have - take);
                    remToDeduct -= take;
                }
            }
        }

        // 2. 再计入当前工序完成后获得的主产物与额外非流体副产物
        if (current.recipe.primaryOutput != null
                && !current.recipe.primaryOutput.isFluid()
                && !current.recipe.primaryOutput.isSmelteryFluid()
                && current.expectedOutputCount > 0) {
            projected.merge(current.recipe.primaryOutput, current.expectedOutputCount, Integer::sum);
        }
        for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : current.recipe.extraOutputs) {
            if (ex != null && ex.item != null && ex.count > 0
                    && !ex.item.isFluid() && !ex.item.isSmelteryFluid()) {
                projected.merge(ex.item, ex.count * Math.max(1, current.batches), Integer::sum);
            }
        }
        projected.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= 0);
        return projected;
    }

    /**
     * 纯 Java 检查：保持 {@code current.station} 窗口不关，是否能让 {@code plan} 中的至少一道后续合成工序
     * 直接利用 {@code current} 完成后的玩家背包库存立即执行。
     */
    public static boolean canChainNextCraftOnOpenStation(ProductionPlan plan,
                                                         boolean[] completedStages,
                                                         Set<Integer> runningStageIndices,
                                                         ProductionPlan.PlannedStage current,
                                                         Map<ItemKey, Integer> livePlayerInv) {
        if (plan == null || current == null || current.station == null) return false;
        if (current.station.type != StationType.CRAFTING_STATION) return false;
        Map<ItemKey, Integer> projectedInv = computeProjectedInventoryAfterStage(livePlayerInv, current);
        for (int i = 0; i < plan.stages.size(); i++) {
            if (i == current.stageIndex) continue;
            if (completedStages != null && i < completedStages.length && completedStages[i]) continue;
            if (runningStageIndices != null && runningStageIndices.contains(i)) continue;
            ProductionPlan.PlannedStage next = plan.stages.get(i);
            if (next.recipe.isMachineRecipe() || next.recipe.isTinkersRecipe()
                    || next.recipe.isTinkersSmelteryRecipe() || next.recipe.isProductionLineRecipe()
                    || !next.recipe.isCraftingRecipe()) {
                continue;
            }
            if (!current.station.supportsMachine(next.recipe.machineId, next.recipe.minTier,
                    next.recipe.requiredHeat, next.recipe.requiresCleanroom)) {
                continue;
            }
            boolean depsOk = true;
            for (int dep : next.dependsOn) {
                if (dep == current.stageIndex) continue;
                if (dep < 0 || completedStages == null || dep >= completedStages.length || !completedStages[dep]) {
                    depsOk = false;
                    break;
                }
            }
            if (!depsOk) continue;
            boolean invReady = true;
            for (Map.Entry<ItemKey, Integer> req : next.consumedInputs.entrySet()) {
                if (req.getKey() == null || req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
                if (countMatching(projectedInv, req.getKey()) < req.getValue()) {
                    invReady = false;
                    break;
                }
            }
            if (!invReady) continue;
            for (ItemKey tool : next.requiredTools) {
                if (tool != null && countMatching(projectedInv, tool) < 1) {
                    invReady = false;
                    break;
                }
            }
            if (invReady) return true;
        }
        return false;
    }

    private boolean hasImmediateNextCraftAtSameStation(Minecraft mc, ProductionPlan.PlannedStage current) {
        if (current == null || current.station == null) return false;
        Map<ItemKey, Integer> liveInv = collectUnreservedPlayerInventoryStock(mc);
        return canChainNextCraftOnOpenStation(plan, completedStages, runningStages.keySet(), current, liveInv);
    }

    /**
     * 纯可测策略（FIX-031b / BUG-031b）：根除 {@code pickBestReadyCollect} 环形 EBF-UFC 收集死锁：
     * <ol>
     *   <li>凡属 UFC 启动前置链工序（{@code isBootstrapStage}，如 {@code #2 [工业高炉 -> 12x 钢锭]} 供给 {@code #3 -> #4} 造单元）
     *       或主产物为固体的工序（{@code !primaryOutputIsFluid}），<b>一律无条件允许前往收取</b>，绝不被 {@code ufcPending} 反锁；</li>
     *   <li>主产物为流体的工序：只要现有兼容排液容器数 {@code >= cellsNeededToFinish}（例如 {@code 576L molten.glass} 仅需 {@code 1} 个 UFC），
     *       即使 {@code ufcPending == true} 也立即放行排空；整千毫桶流体输出同时计入标准空单元（{@code IC2:itemCellEmpty}）；</li>
     *   <li>当所有在途机器均已停机且无动作派发满 {@code 40} tick（{@code forceUnblockIdleDeadlock}）时，强制解除软性等待，彻底杜绝静默冻结。</li>
     * </ol>
     */
    public static final class CollectEligibilityPolicy {
        private CollectEligibilityPolicy() {}

        /** 判断涉液运行态机器当前是否具备前往访问（补料、收取固体或按现有空单元排液）的资格。 */
        public static boolean canVisitForCollect(boolean needsTopUp,
                                                 boolean isBootstrapStage,
                                                 boolean primaryOutputIsFluid,
                                                 int remainingPrimaryFluidMb,
                                                 int totalEmptyUfc,
                                                 int totalEmptyStdCells,
                                                 boolean isOutputThousandMultiple,
                                                 boolean ufcBootstrapPending,
                                                 boolean forceUnblockIdleDeadlock) {
            if (needsTopUp || isBootstrapStage || !primaryOutputIsFluid || forceUnblockIdleDeadlock) {
                return true;
            }
            int effectiveEmpty = Math.max(0, totalEmptyUfc)
                    + (isOutputThousandMultiple ? Math.max(0, totalEmptyStdCells) : 0);
            if (effectiveEmpty <= 0) {
                return false;
            }
            int cellsNeededToFinish = Math.max(1, (Math.max(1, remainingPrimaryFluidMb) + 999) / 1000);
            if (effectiveEmpty >= cellsNeededToFinish) {
                return true;
            }
            return !ufcBootstrapPending;
        }
    }

    /**
     * 纯可测策略（FIX-040 / BUG-040）：实体物品预留满流体单元与通用流体需求（{@code fluid:<name>}）隔离守卫。
     * <p>当生产计划中的未完成工序或最终目标将某种满流体容器（例如 {@code IC2:itemCellEmpty@1} 水单元、{@code 30xxx} 格雷化学单元或水桶）
     * 作为<b>实体固体物品</b>显式预留时，严禁将其内部包含的流体虚报进通用 {@code fluid:<name>} 可用库存，
     * 并严禁单方块/多方块机器或箱子取料将其当作普通通用流体容器倾倒排空，彻底根除前道产出的实体水单元被旁路电解工序偷倒耗尽的问题。</p>
     */
    public static final class FluidContainerReservationPolicy {
        private FluidContainerReservationPolicy() {}

        /**
         * 计算最终产物 {@code plan.target} 在当前时刻需从现存背包/箱子实体库存中额外锁定的数量：
         * 扣除尚未完工的计划内生产阶段即将产出的目标余量，严格满足质量守恒而绝不重复双重预留。
         */
        public static int computeEffectiveTargetSolidReservation(int targetCount, int remainingPlannedTargetOutput) {
            return Math.max(0, Math.max(0, targetCount) - Math.max(0, remainingPlannedTargetOutput));
        }

        /**
         * 核算当前时刻真正需要从<b>现有背包与存储箱库存</b>中锁定的净实体固体物品预留量（FIX-037 / FIX-040）：
         * <p>用全部未完成消耗性固体需求（含最终固体目标 {@code plan.target} 与各未完成阶段的待投固体配料）减去尚未产出的计划内未来固体产量
         * {@code futurePlannedSolidOutput}，并与非消耗工具/催化剂硬保留额 {@code toolSolidHold} 取上界。
         * 这样既能保证前道刚造出（{@code completedStages == true}）或原本就由规划器分配给固体工序的现成满流体单元分毫不失，
         * 又绝不会把将由后序装罐阶段新造出的那批单元提前叠加锁到箱内仅有的旧单元上而阻塞合法的通用流体取用。</p>
         */
        public static Map<ItemKey, Integer> computeNetExistingSolidReservations(
                Map<ItemKey, Integer> consumedSolidDemand,
                Map<ItemKey, Integer> futurePlannedSolidOutput,
                Map<ItemKey, Integer> toolSolidHold) {
            Map<ItemKey, Integer> net = new LinkedHashMap<>();
            Map<ItemKey, Integer> remFutureOut = futurePlannedSolidOutput != null
                    ? new LinkedHashMap<>(futurePlannedSolidOutput)
                    : Collections.emptyMap();
            if (consumedSolidDemand != null) {
                for (Map.Entry<ItemKey, Integer> e : consumedSolidDemand.entrySet()) {
                    ItemKey dk = e.getKey();
                    int demand = e.getValue() != null ? e.getValue() : 0;
                    if (dk == null || demand <= 0 || dk.isFluid() || dk.isSmelteryFluid()) {
                        continue;
                    }
                    int coveredByFuture = remFutureOut.isEmpty()
                            ? 0
                            : consumeMatchingReservation(remFutureOut, dk, demand);
                    int netNeed = Math.max(0, demand - coveredByFuture);
                    if (netNeed > 0) {
                        net.merge(dk, netNeed, Integer::sum);
                    }
                }
            }
            if (toolSolidHold != null) {
                for (Map.Entry<ItemKey, Integer> e : toolSolidHold.entrySet()) {
                    ItemKey tk = e.getKey();
                    int hold = e.getValue() != null ? e.getValue() : 0;
                    if (tk != null && hold > 0 && !tk.isFluid() && !tk.isSmelteryFluid()) {
                        net.merge(tk, hold, Math::max);
                    }
                }
            }
            return net;
        }

        /** 统计实体预留表 {@code reservedSolidItems} 中与候选容器键 {@code candidateSolidKey} 匹配的预留总件数。 */
        public static int countMatchingSolidReservation(Map<ItemKey, Integer> reservedSolidItems,
                                                        ItemKey candidateSolidKey) {
            if (reservedSolidItems == null || reservedSolidItems.isEmpty()
                    || candidateSolidKey == null || candidateSolidKey.isFluid() || candidateSolidKey.isSmelteryFluid()) {
                return 0;
            }
            int sum = 0;
            for (Map.Entry<ItemKey, Integer> e : reservedSolidItems.entrySet()) {
                ItemKey rk = e.getKey();
                int cnt = e.getValue() != null ? e.getValue() : 0;
                if (rk == null || cnt <= 0 || rk.isFluid() || rk.isSmelteryFluid()) continue;
                if (candidateSolidKey.matches(rk) || rk.matches(candidateSolidKey)) {
                    sum += cnt;
                }
            }
            return sum;
        }

        /**
         * 从剩余待抵扣的实体预留账本 {@code remainingReservations} 中核销最多 {@code stackCount} 件匹配容器，
         * 返回本次实际被实体预留锁定（禁止折算或倾倒为通用流体）的件数。
         */
        public static int consumeMatchingReservation(Map<ItemKey, Integer> remainingReservations,
                                                     ItemKey candidateSolidKey,
                                                     int stackCount) {
            if (remainingReservations == null || remainingReservations.isEmpty()
                    || candidateSolidKey == null || candidateSolidKey.isFluid() || candidateSolidKey.isSmelteryFluid()
                    || stackCount <= 0) {
                return 0;
            }
            int remToMatch = stackCount;
            int consumed = 0;
            for (Map.Entry<ItemKey, Integer> e : remainingReservations.entrySet()) {
                if (remToMatch <= 0) break;
                ItemKey rk = e.getKey();
                int availRes = e.getValue() != null ? e.getValue() : 0;
                if (rk == null || availRes <= 0 || rk.isFluid() || rk.isSmelteryFluid()) continue;
                if (candidateSolidKey.matches(rk) || rk.matches(candidateSolidKey)) {
                    int take = Math.min(availRes, remToMatch);
                    e.setValue(availRes - take);
                    remToMatch -= take;
                    consumed += take;
                }
            }
            return consumed;
        }

        /**
         * 计算单个槽位（堆叠数 {@code slotStackSize}）在扣除全局实体预留定额 {@code reservedSolidCount} 后，
         * 最多允许作为通用流体容器倾倒或提取的自由件数。
         */
        public static int computeMaxPourableFromSlot(int slotStackSize,
                                                     int totalMatchingInInventory,
                                                     int reservedSolidCount) {
            if (slotStackSize <= 0 || totalMatchingInInventory <= 0) return 0;
            int unreservedGlobal = Math.max(0, totalMatchingInInventory - Math.max(0, reservedSolidCount));
            return Math.max(0, Math.min(slotStackSize, unreservedGlobal));
        }

        /**
         * 根据槽位实际堆叠数与允许倾倒上限 {@code maxPourableInSlot} 计算安全点击方案 {@code [batchAllFlag, burstClicks]}：
         * 一旦该叠物品中混有受实体预留保护的份额（{@code maxPourableInSlot < slotStackSize}），强制禁用整叠 {@code batchAll}，
         * 并将连续点击次数严格封顶在自由余量以内，确保受保护的实体水单元/化学单元分毫不损。
         */
        public static int[] computePourClickPlan(int slotStackSize,
                                                 int maxPourableInSlot,
                                                 int perContainerMb,
                                                 int needMb) {
            int safeAllowed = Math.max(0, Math.min(Math.max(0, slotStackSize), Math.max(0, maxPourableInSlot)));
            if (safeAllowed <= 0 || needMb <= 0) {
                return new int[]{0, 0};
            }
            int unitMb = Math.max(1, perContainerMb);
            boolean canBatchAll = (safeAllowed == slotStackSize)
                    && (slotStackSize == 1 || (long) needMb >= (long) unitMb * (long) slotStackSize);
            int burstClicks = canBatchAll
                    ? 1
                    : Math.min(16, Math.min(safeAllowed, Math.max(1, (needMb + unitMb - 1) / unitMb)));
            return new int[]{canBatchAll ? 1 : 0, burstClicks};
        }

        /**
         * 无头环境下根据常见流体容器 {@link ItemKey} 推断其内部流体名称（兼容 {@code #fluid=} 后缀、IC2 水/岩浆单元与原版/陶制水桶）。
         */
        public static String resolveHeadlessContainedFluidName(ItemKey key) {
            if (key == null || key.isFluid() || key.isSmelteryFluid()) return null;
            String fromTag = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key);
            if (fromTag != null && !fromTag.isEmpty()) return fromTag;
            String reg = key.registryId;
            if (reg == null) return null;
            if ("IC2:itemCellEmpty".equals(reg)) {
                if (key.meta == 1) return "water";
                if (key.meta == 2) return "lava";
            } else if ("minecraft:water_bucket".equals(reg) || "IguanaTweaksTConstruct:clayBucketWater".equals(reg)) {
                return "water";
            } else if ("minecraft:lava_bucket".equals(reg) || "IguanaTweaksTConstruct:clayBucketLava".equals(reg)) {
                return "lava";
            }
            return HotItemSafetyHelper.extractContainedFluidName(key);
        }

        /**
         * 双端兼容地解析离散流体容器或带 {@code #fluid=} 后缀容器的内部流体名称与单件容量（毫桶）。
         */
        public static ItemKeyAdapter.ContainedFluidInfo resolveContainedFluidInfoHeadlessSafe(ItemKey key) {
            if (key == null || key.isFluid() || key.isSmelteryFluid()) return null;
            ItemKeyAdapter.ContainedFluidInfo discrete = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(key);
            if (discrete != null && discrete.fluidName != null && !discrete.fluidName.isEmpty() && discrete.amountMb > 0) {
                return discrete;
            }
            String fn = resolveHeadlessContainedFluidName(key);
            if (fn != null && !fn.isEmpty()) {
                return new ItemKeyAdapter.ContainedFluidInfo(fn, 1000);
            }
            return null;
        }

        /**
         * 纯无头库存修正：保留所有实体物品数量不变，仅从虚拟 {@code fluid:<name>} 条目中扣除已被 {@code reservedSolidItems}
         * 锁定的实体满容器对应的真实流体毫桶数（FIX-040 / FIX-044）。
         */
        public static Map<ItemKey, Integer> adjustStockFluidForReservedContainers(
                Map<ItemKey, Integer> rawStock,
                Map<ItemKey, Integer> reservedSolidItems) {
            Map<ItemKey, Integer> out = new LinkedHashMap<>();
            if (rawStock == null || rawStock.isEmpty()) return out;
            out.putAll(rawStock);
            if (reservedSolidItems == null || reservedSolidItems.isEmpty()) return out;

            Map<ItemKey, Integer> remReserve = new LinkedHashMap<>(reservedSolidItems);
            for (Map.Entry<ItemKey, Integer> e : rawStock.entrySet()) {
                ItemKey k = e.getKey();
                int cnt = e.getValue() != null ? e.getValue() : 0;
                if (k == null || cnt <= 0 || k.isFluid() || k.isSmelteryFluid()) continue;
                int locked = consumeMatchingReservation(remReserve, k, cnt);
                if (locked <= 0) continue;
                ItemKeyAdapter.ContainedFluidInfo info = resolveContainedFluidInfoHeadlessSafe(k);
                if (info == null || info.fluidName == null || info.fluidName.isEmpty()) continue;
                deductVirtualFluidMb(out, info.fluidName, (long) locked * (long) info.amountMb);
            }
            return out;
        }

        /**
         * [FIX-044 / BUG-044]：跨多箱/背包实体预留守恒分摊——扣除已在其他安全位置 {@code elsewhereSolidStock}
         * 存有并足以兜底的匹配实体物品数量后，计算当前目标位置（特定单个箱子或玩家随身背包）自身必须保留的最低净实体锁定额：
         * {@code localReserved = max(0, globalReserved - elsewhereMatchingStock)}。
         */
        public static Map<ItemKey, Integer> computeLocalSolidReservationsAfterElsewhereStock(
                Map<ItemKey, Integer> globalSolidReservations,
                Map<ItemKey, Integer> elsewhereSolidStock) {
            Map<ItemKey, Integer> rem = new LinkedHashMap<>();
            if (globalSolidReservations == null || globalSolidReservations.isEmpty()) {
                return rem;
            }
            for (Map.Entry<ItemKey, Integer> e : globalSolidReservations.entrySet()) {
                ItemKey k = e.getKey();
                int v = e.getValue() != null ? e.getValue() : 0;
                if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                    rem.put(k, v);
                }
            }
            if (rem.isEmpty() || elsewhereSolidStock == null || elsewhereSolidStock.isEmpty()) {
                return rem;
            }
            for (Map.Entry<ItemKey, Integer> e : elsewhereSolidStock.entrySet()) {
                ItemKey ek = e.getKey();
                int cnt = e.getValue() != null ? e.getValue() : 0;
                if (ek == null || cnt <= 0 || ek.isFluid() || ek.isSmelteryFluid()) continue;
                consumeMatchingReservation(rem, ek, cnt);
            }
            rem.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= 0);
            return rem;
        }

        /** 汇总除 {@code excludedStoragePos} 以外的所有其他可读存储容器中的实体固体物品总量（{@code excludedStoragePos == null} 时汇总全部存储箱）。 */
        public static Map<ItemKey, Integer> collectAllOtherStoragesSolidStock(
                Map<BlockPos3, Map<ItemKey, Integer>> allStorageSnapshots,
                BlockPos3 excludedStoragePos) {
            Map<ItemKey, Integer> out = new LinkedHashMap<>();
            if (allStorageSnapshots == null || allStorageSnapshots.isEmpty()) {
                return out;
            }
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : allStorageSnapshots.entrySet()) {
                BlockPos3 pos = se.getKey();
                if (pos == null || (excludedStoragePos != null && pos.equals(excludedStoragePos))) {
                    continue;
                }
                Map<ItemKey, Integer> map = se.getValue();
                if (map == null || map.isEmpty()) continue;
                for (Map.Entry<ItemKey, Integer> ie : map.entrySet()) {
                    ItemKey k = ie.getKey();
                    int cnt = ie.getValue() != null ? ie.getValue() : 0;
                    if (k != null && cnt > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                        out.merge(k, cnt, Integer::sum);
                    }
                }
            }
            return out;
        }

        /**
         * 计算从指定单个箱子 {@code targetChestPos} 提取通用流体时，该箱内部真正必须原地保留的实体固体定额（已扣除其他箱子的匹配实体存量，FIX-044）。
         */
        public static Map<ItemKey, Integer> computeLocalChestSolidReservations(
                Map<BlockPos3, Map<ItemKey, Integer>> allStorageSnapshots,
                BlockPos3 targetChestPos,
                Map<ItemKey, Integer> globalSolidReservations) {
            if (globalSolidReservations == null || globalSolidReservations.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<ItemKey, Integer> otherStoragesSolid = collectAllOtherStoragesSolidStock(
                    allStorageSnapshots, targetChestPos);
            return computeLocalSolidReservationsAfterElsewhereStock(globalSolidReservations, otherStoragesSolid);
        }

        /**
         * 为每个可读存储容器构建扣除本箱净实体预留流体并剔除已开箱确认零余量键（{@code exhaustedStoragesForKey}）后的真实可提取库存视图（FIX-044）。
         */
        public static Map<BlockPos3, Map<ItemKey, Integer>> buildUnreservedPerStorageSnapshots(
                Map<BlockPos3, Map<ItemKey, Integer>> rawStorageSnapshots,
                Map<ItemKey, Integer> globalSolidReservations,
                Map<ItemKey, Set<BlockPos3>> exhaustedStoragesForKey) {
            Map<BlockPos3, Map<ItemKey, Integer>> result = new LinkedHashMap<>();
            if (rawStorageSnapshots == null || rawStorageSnapshots.isEmpty()) {
                return result;
            }
            boolean hasRes = globalSolidReservations != null && !globalSolidReservations.isEmpty();
            boolean hasExh = exhaustedStoragesForKey != null && !exhaustedStoragesForKey.isEmpty();
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : rawStorageSnapshots.entrySet()) {
                BlockPos3 pos = se.getKey();
                Map<ItemKey, Integer> raw = se.getValue();
                if (pos == null || raw == null || raw.isEmpty()) continue;
                Map<ItemKey, Integer> adj;
                if (hasRes) {
                    Map<ItemKey, Integer> localRes = computeLocalChestSolidReservations(
                            rawStorageSnapshots, pos, globalSolidReservations);
                    adj = adjustStockFluidForReservedContainers(raw, localRes);
                } else {
                    adj = new LinkedHashMap<>(raw);
                }
                if (hasExh && !adj.isEmpty()) {
                    for (Map.Entry<ItemKey, Set<BlockPos3>> exEntry : exhaustedStoragesForKey.entrySet()) {
                        ItemKey exKey = exEntry.getKey();
                        Set<BlockPos3> exSet = exEntry.getValue();
                        if (exKey == null || exSet == null || !exSet.contains(pos)) continue;
                        adj.entrySet().removeIf(ie -> ie.getKey() != null
                                && (ie.getKey().matches(exKey) || exKey.matches(ie.getKey())));
                    }
                }
                if (!adj.isEmpty()) {
                    result.put(pos, adj);
                }
            }
            return result;
        }

        /**
         * 在已扣除实体预留流体与零进展耗尽标记的每箱库存视图 {@code unreservedStorageSnapshots} 上挑选最佳批量取物箱子（FIX-044）。
         */
        public static BlockPos3 selectBestUnreservedStorageForBatch(
                Map<BlockPos3, Map<ItemKey, Integer>> unreservedStorageSnapshots,
                Map<ItemKey, Integer> mandatoryDeficits,
                Set<ItemKey> upcomingKeys,
                BlockPos3 origin,
                Set<BlockPos3> excludedChests) {
            if (unreservedStorageSnapshots == null || unreservedStorageSnapshots.isEmpty()
                    || mandatoryDeficits == null || mandatoryDeficits.isEmpty()) {
                return null;
            }
            List<StationRegistry.StorageSelector.FetchCandidate> scored = new ArrayList<>();
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : unreservedStorageSnapshots.entrySet()) {
                BlockPos3 cPos = se.getKey();
                Map<ItemKey, Integer> cStock = se.getValue();
                if (cPos == null || cStock == null || cStock.isEmpty()) continue;
                if (excludedChests != null && excludedChests.contains(cPos)) continue;
                int matches = 0;
                boolean satisfiesAllMatched = true;
                int totalQty = 0;
                for (Map.Entry<ItemKey, Integer> req : mandatoryDeficits.entrySet()) {
                    ItemKey rk = req.getKey();
                    int need = req.getValue() != null ? req.getValue() : 0;
                    if (rk == null || need <= 0) continue;
                    int avail = countMatching(cStock, rk);
                    if (avail > 0) {
                        matches++;
                        totalQty += Math.min(avail, Math.max(1, need));
                        if (avail < need) {
                            satisfiesAllMatched = false;
                        }
                    }
                }
                if (matches <= 0) continue;
                int upMatches = 0;
                if (upcomingKeys != null && !upcomingKeys.isEmpty()) {
                    for (ItemKey uk : upcomingKeys) {
                        if (uk != null && countMatching(cStock, uk) > 0) {
                            upMatches++;
                        }
                    }
                }
                scored.add(new StationRegistry.StorageSelector.FetchCandidate(
                        cPos, matches, upMatches, satisfiesAllMatched, totalQty));
            }
            return StationRegistry.StorageSelector.selectBestFetch(scored, origin);
        }

        /** 从库存映射表的虚拟流体键 {@code fluid:<fluidName>} 中安全扣减 {@code deductMb} 毫桶。 */
        public static void deductVirtualFluidMb(Map<ItemKey, Integer> stockMap, String fluidName, long deductMb) {
            if (stockMap == null || fluidName == null || fluidName.isEmpty() || deductMb <= 0L) return;
            long rem = deductMb;
            java.util.Iterator<Map.Entry<ItemKey, Integer>> it = stockMap.entrySet().iterator();
            while (it.hasNext() && rem > 0L) {
                Map.Entry<ItemKey, Integer> entry = it.next();
                ItemKey k = entry.getKey();
                int cur = entry.getValue() != null ? entry.getValue() : 0;
                if (k != null && k.isFluid() && cur > 0 && fluidName.equalsIgnoreCase(k.getFluidName())) {
                    int sub = (int) Math.min(cur, rem);
                    int next = cur - sub;
                    rem -= sub;
                    if (next <= 0) {
                        it.remove();
                    } else {
                        entry.setValue(next);
                    }
                }
            }
        }
    }

    private ActiveMachineRun pickBestReadyCollect(Minecraft mc, BlockPos3 feet) {
        boolean ufcPending = plan.fluidCellBootstrapStageIndex >= 0
                && !completedStages[plan.fluidCellBootstrapStageIndex];
        int totalEmptyUfc = countTotalEmptyUniversalCells(mc);
        int totalEmptyStdCells = countTotalEmptyStandardCells(mc);
        boolean forceUnblockIdle = idleFinishedRunningTicks >= 40;
        ActiveMachineRun best = null;
        double bestScore = Double.MAX_VALUE;
        for (ActiveMachineRun run : runningStages.values()) {
            if (run.chancedShortfall) continue;
            if (!run.isReadyForVisit(mc, jobTick)) continue;
            // 防烫伤门控：若该运行实例产出高温热锭且玩家缺乏隔热防护，
            // 仅当下游真空冷冻机或非抽屉普通箱子处于空闲可立即接收状态时才允许前往收取！
            if (HotItemSafetyHelper.stageProducesHotItem(run.stage)
                    && !HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer)
                    && !hasImmediateHotDestination(mc, feet, run.stage.recipe.primaryOutput)) {
                continue;
            }
            boolean needsTopUp = run.hasRemainingInputsToLoad();
            boolean producesFluid = run.stage.recipe.producesFluid();
            boolean isBoot = isBootstrapStage(run.stage);
            boolean primaryIsFluid = run.stage.recipe.primaryOutput != null && run.stage.recipe.primaryOutput.isFluid();
            int remPrimaryFluidMb = primaryIsFluid ? Math.max(1, run.stage.expectedOutputCount - run.collectedOutput) : 0;
            boolean outThousandMult = isStageOutputFluidThousandMultiple(run.stage.recipe);
            // FIX-031b：由 CollectEligibilityPolicy 统一裁决涉液工序收取资格，破除 EBF 造钢与 UFC 启动制作之间的环形等待死锁
            if (producesFluid && !CollectEligibilityPolicy.canVisitForCollect(
                    needsTopUp, isBoot, primaryIsFluid, remPrimaryFluidMb,
                    totalEmptyUfc, totalEmptyStdCells, outThousandMult, ufcPending, forceUnblockIdle)) {
                continue;
            }
            boolean finished = run.isProductionLineRun() || !run.isWorkingInWorld(mc);
            double dist = computeCollectDistanceBlocks(run, feet);
            if (!Double.isFinite(dist)) dist = 0.0;

            // 通用流体单元（UFC）银行家算法优先级评分：
            // 1. UFC 初始制作启动工序（-1000）
            // 2. 倾倒剩余输入/流体并释放空单元的补料访问（-500）
            // 3. 固体产出工序（无需消耗 UFC，且能立即腾出机器！）（-400）
            // 4. 已部分排液、且可在当前 totalEmptyUfc 数量内彻底排完收尾的流体工序（-350）
            // 5. 可一次性排完、且完成后能立即解锁就绪下游消费工序或释放紧缺站点的流体工序（-300）
            // 6. 其他可一次性排完的流体工序（所需空单元越少越优先！）（-150 + cells*5）
            // 7. 所需空单元超过 totalEmptyUfc 的大流体工序（+600 + cells*10 -> 作为最后兜底，绝不饿死小批量或能回笼空单元的工序！）
            double score;
            if (isBoot) {
                score = -1000.0;
            } else if (needsTopUp) {
                score = -500.0;
            } else if (!producesFluid) {
                score = -400.0;
            } else {
                int remMb = Math.max(1, run.stage.expectedOutputCount - run.collectedOutput);
                int cellsToFinish = (remMb + 999) / 1000;
                if (cellsToFinish <= totalEmptyUfc) {
                    if (run.collectedOutput > 0) {
                        score = -350.0 + cellsToFinish * 3.0;
                    } else if (wouldCompletionUnblockReadyConsumer(run.stage.stageIndex, run.assignedStation)) {
                        score = -300.0 + cellsToFinish * 4.0;
                    } else {
                        score = -150.0 + cellsToFinish * 5.0;
                    }
                } else {
                    score = 600.0 + cellsToFinish * 10.0;
                }
            }
            score += (finished ? 0.0 : 120.0) + dist;
            if (score < bestScore) {
                bestScore = score;
                best = run;
            }
        }
        return best;
    }

    private boolean hasImmediateHotDestination(Minecraft mc, BlockPos3 feet, ItemKey hotOutput) {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (ItemKey k : s.consumedInputs.keySet()) {
                if (HotItemSafetyHelper.hotItemMatchesInput(hotOutput, k)) {
                    if (s.station == null || findFreeCompatibleStation(s, feet) != null) return true;
                }
            }
        }
        return createHotItemOffloadStep(mc) != null;
    }

    /**
     * 银行家算法辅助判断：完成 {@code stageIdx}（并释放 {@code freedStation}）后，
     * 是否能立即解锁某道下游工序（尤其是消费流体后可回笼空 UFC 的下游工序！）。
     */
    private boolean wouldCompletionUnblockReadyConsumer(int stageIdx, WorldStation freedStation) {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            // 情形 1：其余前置依赖均已完成的直接下游依赖工序
            if (s.dependsOn.contains(stageIdx)) {
                boolean allOthersDone = true;
                for (int dep : s.dependsOn) {
                    if (dep != stageIdx && dep >= 0 && dep < completedStages.length && !completedStages[dep]) {
                        allOthersDone = false;
                        break;
                    }
                }
                if (allOthersDone) {
                    return true;
                }
            }
            // 情形 2：所有前置依赖均已完成、正排队等待 freedStation 空出的流体消费工序（如忙碌的 LCR / 蒸馏室！）
            if (freedStation != null && stageConsumesFluid(s) && areDependenciesComplete(s)
                    && StationSelectionPolicy.canPeerStationExecuteStage(freedStation, s)) {
                return true;
            }
        }
        return false;
    }

    private static boolean stageConsumesFluid(ProductionPlan.PlannedStage s) {
        if (s == null) return false;
        for (ItemKey k : s.consumedInputs.keySet()) {
            if (k.isFluid()) return true;
        }
        return false;
    }

    private static boolean stageConsumesSolidItem(ProductionPlan.PlannedStage s) {
        if (s == null) return false;
        for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
            if (!e.getKey().isFluid() && e.getValue() > 0) return true;
        }
        return false;
    }

    private static int countTotalEmptyUniversalCells(Minecraft mc) {
        int inInv = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
        ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
        int inChests = 0;
        for (Map<ItemKey, Integer> chest : StationRegistry.get().getStorageContentsSnapshot().values()) {
            inChests += countMatching(chest, ufc);
        }
        return inInv + inChests;
    }

    /** 统计玩家主背包与所有可读仓储快照中的标准空单元（{@code IC2:itemCellEmpty}）总数，供整千毫桶流体产物排液评估使用。 */
    private static int countTotalEmptyStandardCells(Minecraft mc) {
        ItemKey std = ItemKey.of("IC2:itemCellEmpty", 0, "Empty Cell");
        int inInv = 0;
        if (mc != null && mc.thePlayer != null) {
            for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
                if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, std)) {
                    inInv += st.stackSize;
                }
            }
        }
        int inChests = 0;
        for (Map<ItemKey, Integer> chest : StationRegistry.get().getStorageContentsSnapshot().values()) {
            inChests += countMatching(chest, std);
        }
        return inInv + inChests;
    }

    private ProductionPlan.PlannedStage pickBestReadyPendingStage(Minecraft mc, BlockPos3 feet, boolean machinesOnly) {
        Map<ItemKey, Integer> playerInv = collectUnreservedPlayerInventoryStock(mc);
        Map<ItemKey, Integer> totalAvail = collectUnreservedAvailableStock(mc);
        int totalEmptyUfc = countTotalEmptyUniversalCells(mc);
        boolean useBucketsFirst = hasBucketWaveInHand(playerInv);
        int bestBucketPriority = Integer.MAX_VALUE;
        boolean lowOnEmptyCells = totalEmptyUfc < 24;
        boolean veryLowOnEmptyCells = totalEmptyUfc < 16;

        // Bug #58：刷新实时蒸汽 / EU 电力预算并累加当前运行中机器的总功耗，
        // 确保并发派发绝不会透支锅炉或发电机功率而引发断电跳车重启！
        com.gtnhrts.world.GtMachineInspector.PowerBudget powerBudget = StationRegistry.get().getLastPowerBudget();
        if (!runningStages.isEmpty() && mc.theWorld != null) {
            powerBudget = com.gtnhrts.world.GtMachineInspector.inspectPowerBudget(
                    mc.theWorld, feet, com.gtnhrts.RtsConfig.stationScanRadius);
        }
        int runningSteamLt = 0;
        long runningEuT = 0L;
        for (ActiveMachineRun run : runningStages.values()) {
            if (run.assignedStation == null || run.stage == null) continue;
            runningSteamLt += com.gtnhrts.world.GtMachineInspector.estimateSteamDemandLt(run.assignedStation);
            int tierEu = run.stage.recipe.minTier > 0 ? (8 << (2 * Math.min(run.stage.recipe.minTier, 6))) : 0;
            runningEuT += com.gtnhrts.world.GtMachineInspector.estimateElectricDemandEuT(run.assignedStation, tierEu);
        }

        ProductionPlan.PlannedStage best = null;
        double bestScore = Double.MAX_VALUE;

        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (machinesOnly && !s.recipe.isMachineRecipe()) continue;
            if (!areDependenciesComplete(s)) continue;
            WorldStation freeStation = (s.station != null || (openCraftingStationPos != null && s.recipe.isCraftingRecipe()))
                    ? findFreeCompatibleStation(s, feet)
                    : null;
            if (s.station != null && freeStation == null) continue;
            if (freeStation != null && s.recipe.isMachineRecipe() && powerBudget != null) {
                int candSteamLt = com.gtnhrts.world.GtMachineInspector.estimateSteamDemandLt(freeStation);
                int candTierEu = s.recipe.minTier > 0 ? (8 << (2 * Math.min(s.recipe.minTier, 6))) : 0;
                long candEuT = com.gtnhrts.world.GtMachineInspector.estimateElectricDemandEuT(freeStation, candTierEu);
                if (!com.gtnhrts.world.GtMachineInspector.canDispatchWithinPowerBudget(
                        runningSteamLt, candSteamLt, powerBudget.activeSteamGenLt, powerBudget.ratedSteamGenLt,
                        runningEuT, candEuT, powerBudget.ratedEuGenPerTick, powerBudget.totalStoredEu)) {
                    continue;
                }
                if (candSteamLt > 0 && runningSteamLt > 0 && freeStation.type == StationType.GT_SINGLEBLOCK) {
                    int liveBuf = com.gtnhrts.world.GtMachineInspector.readLiveSteamBufferLt(mc.theWorld, freeStation.pos);
                    if (liveBuf >= 0 && liveBuf < 12000) {
                        continue;
                    }
                }
            }
            if (s.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT && s.station != null) {
                // FIX-018 & FIX-032：解析下游浇铸站点绑定的目标冶炼炉，且仅当存在独立（非自身下游）工序即将消耗冲突液体时才暂缓投炉；
                // 若属无人认领的历史冲突残液则直接放行，交由 launchParallelSmelteryMelts 自动派发排液口抽空
                BlockPos3 targetSmeltery = SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(plan, s);
                BlockPos3 smPos = targetSmeltery != null ? targetSmeltery : s.station.pos;
                TileEntity smTe = mc.theWorld.getTileEntity(smPos.x, smPos.y, smPos.z);
                int cap = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryBlockCapacity(smTe);
                if (countCurrentlyMeltingItemsOn(smPos) >= cap) continue;
                String sFluid = s.recipe.primaryOutput.getSmelteryFluidName();
                String sAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, s);
                Set<String> curSmelteryFluids = new HashSet<>();
                for (net.minecraftforge.fluids.FluidStack fs : com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFluids(smTe)) {
                    if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                        curSmelteryFluids.add(fs.getFluid().getName().toLowerCase(java.util.Locale.ROOT));
                    }
                }
                // 收集同一冶炼炉上仍在加热熔化中的波次流体，仅在存在独立（非当前工序自身下游）冲突工作时才暂缓派发（FIX-032）
                Set<String> activeWaveFluids = new HashSet<>();
                for (ActiveSmelteryMelt am : activeSmelteryMelts.values()) {
                    if (am.waveMelting && smPos.equals(am.smelteryPos) && am.fluidName != null) {
                        String mf = am.fluidName.toLowerCase(java.util.Locale.ROOT);
                        curSmelteryFluids.add(mf);
                        activeWaveFluids.add(mf);
                    }
                }
                if (com.gtnhrts.compat.tinkers.TinkersRecipeBridge.wouldFluidsReactInSmeltery(curSmelteryFluids, sFluid, sAllowed)
                        && SmelteryMeltGuardPolicy.hasIndependentBlockingSmelteryWork(
                                plan, completedStages, activeWaveFluids, curSmelteryFluids, smPos, s.stageIndex, sFluid, sAllowed)) {
                    continue;
                }
            }
            if (isAnyToolLocked(s.requiredTools)) continue;
            if (!hasInputsPhysicallyAvailable(totalAvail, s)) continue;

            boolean isBoot = isBootstrapStage(s);
            boolean isMb = freeStation != null && freeStation.type == StationType.GT_MULTIBLOCK;
            boolean isSmelteryMelt = s.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT;
            boolean alreadyInHand = hasInputsPhysicallyAvailable(playerInv, s);
            boolean isSticky = (stickyFetchStageIdx >= 0 && i == stickyFetchStageIdx);
            boolean usesOpenCraft = openCraftingStationPos != null && freeStation != null
                    && openCraftingStationPos.equals(freeStation.pos) && alreadyInHand;
            boolean consumesFluid = stageConsumesFluid(s);
            boolean pureFluidProducer = s.recipe.producesFluid() && !consumesFluid;
            int estTicks = freeStation != null
                    ? WorldStation.estimateDurationTicksOn(freeStation, s.recipe.durationTicks, s.recipe.minTier, s.batches)
                    : s.estimatedDurationTicks();
            int cpTicks = plan.getCriticalPathTicks(s.stageIndex);
            double dist = (freeStation != null && !usesOpenCraft) ? Math.sqrt(freeStation.pos.distSq(feet)) : 0.0;

            // 关键路径优先评分 + 粘性多箱连续取物与已打开工作站连续复用：
            double criticalPathBonus = Math.min(1400.0, cpTicks * 0.25 + estTicks * 0.35);
            double score = (isBoot ? -1600.0 : 0.0)
                    - criticalPathBonus
                    + (usesOpenCraft ? -1800.0 : 0.0)
                    + (isSticky ? -550.0 : 0.0)
                    + (consumesFluid ? (lowOnEmptyCells ? -900.0 : -300.0) : 0.0)
                    + (veryLowOnEmptyCells && pureFluidProducer && cpTicks < 600 ? 250.0 : 0.0)
                    + (isMb ? -1000.0 : 0.0)
                    + (isSmelteryMelt ? -450.0 : 0.0)
                    + (alreadyInHand ? -220.0 : 0.0)
                    + i * 0.25
                    + dist * 1.2;
            int bucketPriority = 0;
            if (useBucketsFirst) {
                int growth = bucketSlotGrowth(s);
                if (growth < 0 && alreadyInHand) bucketPriority = -1;
                else if (growth > 0) bucketPriority = 1;
            }
            if (bucketPriority < bestBucketPriority || (bucketPriority == bestBucketPriority && score < bestScore)) {
                bestBucketPriority = bucketPriority;
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private boolean hasOtherPendingSmelteryWorkOn(BlockPos3 smelteryPos, int excludeStageIdx) {
        if (smelteryPos == null) return false;
        for (Map.Entry<Integer, ActiveSmelteryMelt> e : activeSmelteryMelts.entrySet()) {
            if (e.getKey() != excludeStageIdx && smelteryPos.equals(e.getValue().smelteryPos)) {
                return true;
            }
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (i == excludeStageIdx || completedStages[i]) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (s.station == null) continue;
            com.gtnhrts.recipe.RecipeStep.Kind k = s.recipe.kind;
            if ((k == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY
                    || k == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT)
                    && smelteryPos.equals(s.station.pos)) {
                return true;
            }
            if ((k == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE
                    || k == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_BASIN)
                    && smelteryPos.equals(s.station.getLinkedSmelteryPos())) {
                return true;
            }
        }
        return false;
    }

    private Set<BlockPos3> collectOccupiedStationPositions() {
        if (runningStages.isEmpty()) return Collections.emptySet();
        Set<BlockPos3> occupied = new HashSet<>(runningStages.size());
        for (ActiveMachineRun r : runningStages.values()) {
            if (r.assignedStation != null && r.assignedStation.pos != null) {
                occupied.add(r.assignedStation.pos);
            }
        }
        return occupied;
    }

    private BlockPos3 findImmediateDownstreamStationPos(ProductionPlan.PlannedStage s) {
        if (s == null) return null;
        for (int i = s.stageIndex + 1; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage cand = plan.stages.get(i);
            if (cand.dependsOn.contains(s.stageIndex) && cand.station != null) {
                return cand.station.pos;
            }
        }
        return null;
    }

    /**
     * 相对于玩家实时脚下坐标 {@code feet}，在 {@link StationRegistry} 中动态查找任何空闲的兼容站点，
     * 同时覆盖非机器站点（{@code CRAFTING_STATION}、{@code CAULDRON}、{@code WATER_SOURCE}、{@code TIC_*}）
     * 与并行机器阵列（工业高炉 EBF、LCR、卷板机、线材轧机、合金炉、打粉机等）！
     */
    /** [FIX-072]：运行期校验候选工作站是否同时通过机器黑名单与闭世界白名单准入。 */
    private static boolean isStationRuntimePermitted(WorldStation ws, BlockPos3 feet) {
        if (ws == null || ws.pos == null) return false;
        if (com.gtnhrts.world.PassiveBlacklistStore.get().isBlacklisted(ws.pos)) return false;
        return com.gtnhrts.world.StorageAccessConfig.get().isStationPermitted(ws.pos, feet);
    }

    private WorldStation findFreeCompatibleStation(ProductionPlan.PlannedStage s, BlockPos3 feet) {
        if (s == null) return null;
        if (!s.recipe.isMachineRecipe()) {
            BlockPos3 activeOpenCraft = (openCraftingStationPos != null
                    && HeadlessContainerHelper.getOpenServerContainer(Minecraft.getMinecraft()) != null)
                    ? openCraftingStationPos
                    : null;
            return StationSelectionPolicy.selectNearestNonMachineStation(
                    StationRegistry.get().getStations(), s, feet, activeOpenCraft, collectOccupiedStationPositions());
        }
        if (s.station == null) return null;

        String wantTankFluid = MachineProcessAction.getActualOutputTankFluid(s.recipe);
        String wantInFluid = firstStageConsumedFluidName(s);
        net.minecraft.world.World liveWorld = Minecraft.getMinecraft() != null ? Minecraft.getMinecraft().theWorld : null;
        int maxCompatibleRank = isStationRuntimePermitted(s.station, feet) ? s.station.getMachineSpeedRank() : 0;
        int topRankTotalCount = 0;
        List<WorldStation> allStations = StationRegistry.get().getStations();
        for (WorldStation stAll : allStations) {
            if (!isStationRuntimePermitted(stAll, feet)) continue;
            if (!StationSelectionPolicy.canPeerStationExecuteStage(stAll, s)) continue;
            int r = stAll.getMachineSpeedRank();
            if (r > maxCompatibleRank) {
                maxCompatibleRank = r;
                topRankTotalCount = 1;
            } else if (r == maxCompatibleRank) {
                topRankTotalCount++;
            }
        }
        boolean retireLowerTiers = (topRankTotalCount >= com.gtnhrts.recipe.ProductionPlanner.ENOUGH_TOP_TIER_PEERS)
                || (maxCompatibleRank >= 100);
        int minAllowedRank = retireLowerTiers ? maxCompatibleRank : Math.min(s.station.getMachineSpeedRank(), 10);
        BlockPos3 downstreamPos = findImmediateDownstreamStationPos(s);

        WorldStation best = null;
        double bestScore = Double.MAX_VALUE;
        for (WorldStation cand : allStations) {
            if (isStationOccupied(cand.pos) || !isStationRuntimePermitted(cand, feet)) continue;
            // FIX-042：运行期动态挑选空闲并行机器时，严格执行包含 primaryOutputSlotIndex < getItemOutputSlots() 在内的全量物理容量校验，
            // 严禁在 HV 通用研磨机忙碌时将黄石榴石/荧石等副产物研磨阶段转派给单输出槽 LV/MV 研磨机或蒸汽研磨机多方块！
            if (!StationSelectionPolicy.canPeerStationExecuteStage(cand, s)) {
                continue;
            }
            // 一旦基地内已有通电/蒸汽动力机器则淘汰原版熔炉；一旦同型最高等级机器达到 >=4 台则淘汰低等级旧机器！
            if (cand.getMachineSpeedRank() < minAllowedRank) continue;
            boolean sameType = cand.type == s.station.type;
            boolean circuitMatch = s.recipe.requiredCircuit >= 0 && cand.configuredCircuit == s.recipe.requiredCircuit;
            double tankAffinity = 0.0;
            if (cand.type == StationType.GT_SINGLEBLOCK && wantTankFluid != null) {
                String prevFluid = stationLastOutputFluid.get(cand.pos);
                if (prevFluid == null || prevFluid.equalsIgnoreCase(wantTankFluid)) {
                    tankAffinity = -200.0;
                } else {
                    // 强烈规避向装有不同残留流体的机器派发任务（如氢气 vs 氯气），防止流体交叉污染！
                    tankAffinity = 800.0;
                }
            }
            if (cand.type == StationType.GT_SINGLEBLOCK && liveWorld != null) {
                String curInFluid = com.gtnhrts.world.GtMachineInspector.getSingleblockInputFluidName(liveWorld, cand.pos);
                if (curInFluid != null && !curInFluid.isEmpty()) {
                    if (wantInFluid != null && curInFluid.equalsIgnoreCase(wantInFluid)) {
                        // 优先命中输入槽已由管道注入或留存同名工艺流体的空闲机器（FIX-059）
                        tankAffinity -= 220.0;
                    } else if (wantInFluid != null) {
                        // 强烈规避抢占已接有其他常备工艺流体的单方块机器，保护管道供水工位
                        tankAffinity += 800.0;
                    }
                }
            }
            double dist = feet != null ? Math.sqrt(cand.pos.distSq(feet)) : 0.0;
            double downstreamTieBreak = downstreamPos != null ? 0.12 * Math.sqrt(cand.pos.distSq(downstreamPos)) : 0.0;
            // 只要高等级/高速机器空闲就强烈优先选用，同时在设备升级过渡期允许空闲的低等级动力机器协同分担！
            double score = -cand.getMachineSpeedRank() * 25.0
                    + (sameType ? 0.0 : 50.0)
                    + (circuitMatch ? -20.0 : 0.0)
                    + tankAffinity
                    - cand.tier * 5.0
                    + dist
                    + downstreamTieBreak;
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        return best;
    }

    private boolean hasOtherWorkAvailable(Minecraft mc, int excludeStageIdx) {
        for (ActiveMachineRun r : runningStages.values()) {
            if (r.stage.stageIndex != excludeStageIdx && r.isReadyForVisit(mc, jobTick)) {
                return true;
            }
        }
        if (runningStages.size() < MAX_CONCURRENT_MACHINES) {
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            ProductionPlan.PlannedStage p = pickBestReadyPendingStage(mc, feet, false);
            return p != null && p.stageIndex != excludeStageIdx;
        }
        return false;
    }

    private boolean areDependenciesComplete(ProductionPlan.PlannedStage s) {
        for (int dep : s.dependsOn) {
            if (dep >= 0 && dep < completedStages.length && !completedStages[dep]) {
                return false;
            }
        }
        return true;
    }

    private boolean isStationOccupied(BlockPos3 pos) {
        if (pos == null) return false;
        for (ActiveMachineRun r : runningStages.values()) {
            if (r.assignedStation != null && pos.equals(r.assignedStation.pos)) {
                return true;
            }
        }
        return false;
    }

    private boolean isAnyToolLocked(List<ItemKey> tools) {
        for (ItemKey t : tools) {
            for (ActiveMachineRun r : runningStages.values()) {
                if (r.locksTool(t)) return true;
            }
        }
        return false;
    }

    /** 提取工序首个消耗性流体输入的流体注册名（用于单方块输入槽亲和度选机，无流体输入则返回 null）。 */
    private static String firstStageConsumedFluidName(ProductionPlan.PlannedStage s) {
        if (s == null) return null;
        for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
            if (e.getKey() != null && e.getKey().isFluid() && e.getValue() != null && e.getValue() > 0) {
                return e.getKey().getFluidName();
            }
        }
        return null;
    }

    /**
     * 按当前作业 tick 计算所有待启动单方块工序从其目标空闲机器输入槽可抵扣的常备流体额度（FIX-059）：
     * 优先保障粘性取料与已就绪工序，按具体机器坐标扣减实量，绝不跨多阶段重复分配同一储槽，也绝不读取正被占用的机器。
     */
    private Map<Integer, Map<String, Integer>> getStandingInputFluidCredits() {
        if (cachedStandingCreditsTick == jobTick && cachedStandingFluidCredits != null) {
            return cachedStandingFluidCredits;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            cachedStandingCreditsTick = jobTick;
            cachedStandingFluidCredits = Collections.emptyMap();
            return cachedStandingFluidCredits;
        }
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        List<Integer> orderedStages = new ArrayList<>(plan.stages.size());
        Set<Integer> seenStages = new HashSet<>();
        if (stickyFetchStageIdx >= 0 && stickyFetchStageIdx < plan.stages.size()
                && !completedStages[stickyFetchStageIdx]
                && !runningStages.containsKey(stickyFetchStageIdx)) {
            orderedStages.add(stickyFetchStageIdx);
            seenStages.add(stickyFetchStageIdx);
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i) || seenStages.contains(i)) continue;
            if (areDependenciesComplete(plan.stages.get(i))) {
                orderedStages.add(i);
                seenStages.add(i);
            }
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i) || seenStages.contains(i)) continue;
            orderedStages.add(i);
            seenStages.add(i);
        }

        Map<BlockPos3, Map<String, Integer>> availableByStationFluid = new LinkedHashMap<>();
        Set<BlockPos3> probedStations = new HashSet<>();
        Set<BlockPos3> taintedConflictStations = new HashSet<>();
        Map<Integer, Map<String, Integer>> creditsByStage = new LinkedHashMap<>();

        for (int idx : orderedStages) {
            ProductionPlan.PlannedStage s = plan.stages.get(idx);
            if (!s.recipe.isMachineRecipe() || s.station == null || !stageConsumesFluid(s)) continue;
            WorldStation ws = findFreeCompatibleStation(s, feet);
            if (ws == null || ws.pos == null || ws.type != StationType.GT_SINGLEBLOCK || isStationOccupied(ws.pos)) {
                continue;
            }
            if (com.gtnhrts.lines.ProductionLineStore.get().findSingleMachineProxy(ws.pos) != null) {
                continue;
            }
            if (probedStations.add(ws.pos)) {
                String liveFluid = com.gtnhrts.world.GtMachineInspector.getSingleblockInputFluidName(mc.theWorld, ws.pos);
                if (liveFluid != null && !liveFluid.isEmpty()) {
                    int liveMb = com.gtnhrts.world.GtMachineInspector.getSingleblockInputFluidAmount(mc.theWorld, ws.pos, liveFluid);
                    if (liveMb > 0) {
                        Map<String, Integer> tankMap = new LinkedHashMap<>();
                        tankMap.put(liveFluid.trim().toLowerCase(java.util.Locale.ROOT), liveMb);
                        availableByStationFluid.put(ws.pos, tankMap);
                    }
                }
            }
            Map<String, Integer> stageFluidNeeds = new LinkedHashMap<>();
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getKey() != null && req.getKey().isFluid() && req.getValue() != null && req.getValue() > 0) {
                    String fn = req.getKey().getFluidName();
                    if (fn != null && !fn.isEmpty()) {
                        stageFluidNeeds.merge(fn.trim().toLowerCase(java.util.Locale.ROOT), req.getValue(), Integer::sum);
                    }
                }
            }
            Map<String, Integer> stageCredits = PipedInputFluidPolicy.allocateStageCreditsForStation(
                    availableByStationFluid, taintedConflictStations, ws.pos, stageFluidNeeds);
            if (!stageCredits.isEmpty()) {
                creditsByStage.put(idx, stageCredits);
            }
        }
        cachedStandingCreditsTick = jobTick;
        cachedStandingFluidCredits = creditsByStage.isEmpty() ? Collections.emptyMap() : creditsByStage;
        return cachedStandingFluidCredits;
    }

    /** 计算待启动工序 {@code stage} 在抵扣其目标单方块机器输入槽常备同种流体后的真实净需取料量（FIX-059）。 */
    private int computeNetRequiredAmountAfterStandingTank(ProductionPlan.PlannedStage stage, ItemKey key, int rawNeed) {
        if (rawNeed <= 0 || stage == null || key == null || !key.isFluid()) {
            return Math.max(0, rawNeed);
        }
        if (stage.stageIndex < 0 || stage.stageIndex >= completedStages.length
                || completedStages[stage.stageIndex] || runningStages.containsKey(stage.stageIndex)) {
            return rawNeed;
        }
        String fn = key.getFluidName();
        if (fn == null || fn.isEmpty()) return rawNeed;
        Map<String, Integer> stageCredits = getStandingInputFluidCredits().get(stage.stageIndex);
        if (stageCredits == null || stageCredits.isEmpty()) return rawNeed;
        int credit = stageCredits.getOrDefault(fn.trim().toLowerCase(java.util.Locale.ROOT), 0);
        return Math.max(0, rawNeed - Math.max(0, credit));
    }

    private boolean hasInputsPhysicallyAvailable(Map<ItemKey, Integer> totalAvail, ProductionPlan.PlannedStage s) {
        // 匠魂冶炼炉内的合金会在两种熔融金属进入炉缸的瞬间自动混合生成；
        // 一旦目标合金流体已存在于冶炼炉中，立即放行合金校验工序！
        if (s.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY
                && countMatching(totalAvail, s.recipe.primaryOutput) >= s.expectedOutputCount) {
            return true;
        }
        for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
            if (req.getValue() <= 0) continue;
            int netNeed = computeNetRequiredAmountAfterStandingTank(s, req.getKey(), req.getValue());
            if (netNeed <= 0) continue;
            if (countMatching(totalAvail, req.getKey()) < netNeed) {
                return false;
            }
        }
        for (ItemKey tool : s.requiredTools) {
            if (countMatching(totalAvail, tool) < 1) {
                return false;
            }
        }
        return true;
    }

    public void cancel(Minecraft mc) {
        if (activeStep != null) {
            activeStep.cancel(mc);
            activeStep = null;
        }
        closeOpenCraftingStationIfAny(mc);
        runningStages.clear();
        activeSmelteryMelts.clear();
        currentSweepVisitedChests.clear();
        exhaustedStoragesForKey.clear();
        currentSweepStops = 0;
        stickyFetchStageIdx = -1;
        highlightedTarget = null;
        if (state == State.RUNNING) {
            state = State.CANCELED;
        }
    }

    /**
     * 纯可测策略（FIX-030 / BUG-030）：
     * <ol>
     *   <li><b>取存保护对称性（Reservation Symmetry）</b>：{@code StorageFetch} 为当前工序或并行运行中涉液工序提取的每一类空排液容器
     *       （{@code IC2:itemFluidCell}、{@code IC2:itemCellEmpty}、{@code minecraft:bucket}、{@code clayBucketFired}）
     *       必须同步加入 {@code StorageDeposit} 的 {@code immediateKeep} 保护集，彻底根除“刚取出 21 个铁桶/单元下一 tick 立即被当杂物卸回箱子”的 1.5s 死循环；</li>
     *   <li><b>不可堆叠满桶安全上限（Filled Bucket Slot Cap）</b>：装满流体后的铁桶/粘土桶 {@code maxStackSize = 1}（21 桶将瞬间撑爆 21 个背包槽位），
     *       且水银/氟/氯等格雷科技流体根本不存在对应的铁桶容器！严格校验目标流体可被铁桶盛装，并将铁桶排液兜底上限封顶在 {@code 0..2} 个。</li>
     * </ol>
     */
    public static final class EmptyDrainContainerPolicy {
        /** 缺少流体单元而回退使用满桶不可堆叠的铁桶/粘土桶排液时的单次安全数量上限。 */
        public static final int MAX_SAFE_BUCKET_DRAIN_FALLBACK = 2;

        private EmptyDrainContainerPolicy() {}

        /** 计算在保证背包留有周转余量且目标流体确实支持桶装的前提下，单趟允许兜底提取的空铁桶/粘土桶上限。 */
        public static int computeSafeBucketDrainCap(int remainingCellNeed,
                                                    int freeMainInvSlots,
                                                    boolean bucketCanAcceptStageFluid) {
            if (!bucketCanAcceptStageFluid || remainingCellNeed <= 0) {
                return 0;
            }
            int safeByFreeSlots = Math.max(0, freeMainInvSlots - 3);
            return Math.min(MAX_SAFE_BUCKET_DRAIN_FALLBACK, Math.min(remainingCellNeed, safeByFreeSlots));
        }

        /** 生成与当前及并行涉液工序提取策略严格对称的空排液容器保护键集合，防止刚取出的空单元/空桶被下一 tick 误当杂物卸回箱子。 */
        public static Set<ItemKey> computeProtectedDrainContainerKeys(boolean hasFluidWork,
                                                                      ItemKey ufcKey,
                                                                      boolean allowStandardCells,
                                                                      boolean allowBuckets) {
            if (!hasFluidWork) {
                return Collections.emptySet();
            }
            Set<ItemKey> keep = new java.util.LinkedHashSet<>(4);
            keep.add(ufcKey != null ? ufcKey : ItemKey.of("IC2:itemFluidCell", 0, "Universal Fluid Cell"));
            if (allowStandardCells) {
                keep.add(ItemKey.of("IC2:itemCellEmpty", 0, "Empty Cell"));
            }
            if (allowBuckets) {
                keep.add(ItemKey.of("minecraft:bucket", 0, "Bucket"));
                keep.add(ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket"));
            }
            return keep;
        }
    }

    /** 装水、拌混凝土、做砖共用桶位。输入桶可以在工作台上腾出自己的格子。 */
    static int bucketSlotGrowth(ProductionPlan.PlannedStage stage) {
        int outputs = stage.recipe.primaryOutput.isWaterOrConcreteBucket() ? stage.expectedOutputCount : 0;
        for (com.gtnhrts.recipe.RecipeStep.ItemAmount extra : stage.recipe.extraOutputs) {
            if (extra.item.isWaterOrConcreteBucket()) outputs += extra.count * stage.batches;
        }
        int inputs = 0;
        for (Map.Entry<ItemKey, Integer> input : stage.consumedInputs.entrySet()) {
            if (input.getKey().isWaterOrConcreteBucket()) inputs += input.getValue();
        }
        return outputs - inputs;
    }

    private Map<Integer, ItemKey> surplusBucketSlots(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                     Map<ItemKey, Integer> keepInputs) {
        if (stage == null) return Collections.emptyMap();
        Map<ItemKey, Integer> needed = new LinkedHashMap<>();
        int untypedWater = 0;
        if (keepInputs != null) {
            for (Map.Entry<ItemKey, Integer> input : keepInputs.entrySet()) {
                ItemKey key = input.getKey();
                if (key.isWaterOrConcreteBucket()) needed.put(key, input.getValue());
                if ("water".equals(key.getFluidName())) {
                    int water = waterCarryRequirement(stage, key, input.getValue(), null);
                    untypedWater = (int) ((water + 999L) / 1000);
                }
            }
        }
        int keepLimit = Math.max(0, ProductionPlanner.BUCKETS_PER_WAVE - Math.max(0, bucketSlotGrowth(stage)));
        Map<Integer, ItemKey> bucketSlots = new LinkedHashMap<>();
        ItemStack[] items = mc.thePlayer.inventory.mainInventory;
        for (int slot = 0; slot < items.length; slot++) {
            ItemStack st = items[slot];
            if (st == null || st.stackSize <= 0 || st.getMaxStackSize() != 1) continue;
            ItemKey key = ItemKeyAdapter.fromStack(st);
            if (key != null && key.isWaterOrConcreteBucket()) bucketSlots.put(slot, key);
        }
        return selectSurplusBuckets(bucketSlots, needed, untypedWater, keepLimit);
    }

    static Map<Integer, ItemKey> selectSurplusBuckets(Map<Integer, ItemKey> bucketSlots, Map<ItemKey, Integer> inputs,
                                                      int untypedWater, int keepLimit) {
        Map<Integer, ItemKey> excess = new LinkedHashMap<>();
        Map<ItemKey, Integer> needed = new LinkedHashMap<>(inputs);
        int kept = 0;
        for (Map.Entry<Integer, ItemKey> entry : bucketSlots.entrySet()) {
            int slot = entry.getKey();
            ItemKey key = entry.getValue();
            int required = needed.getOrDefault(key, 0);
            if (required > 0) needed.put(key, required - 1);
            else if (key.isFilledWaterBucket() && untypedWater > 0) untypedWater--;
            else if (slot >= 9) {
                excess.put(slot, key);
                continue;
            }
            kept++;
        }
        java.util.Iterator<Integer> optionalSlots = excess.keySet().iterator();
        while (kept < keepLimit && optionalSlots.hasNext()) {
            optionalSlots.next();
            optionalSlots.remove();
            kept++;
        }
        return excess;
    }

    private StorageDepositAction createStorageDepositIfNeeded(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                              Map<ItemKey, Integer> keepInputs, int minFreeSlots) {
        int freeSlots = countFreeMainInvSlots(mc);
        if (offloadForFetchStage < 0 && jobTick - lastDepositZeroTick < 100L) return null;
        Map<Integer, ItemKey> surplusBuckets = surplusBucketSlots(mc, stage, keepInputs);
        if (freeSlots >= minFreeSlots && surplusBuckets.isEmpty()) return null;

        List<WorldStation> storages = StationRegistry.get().getStationsOfType(StationType.STORAGE);
        if (storages.isEmpty()) return null;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();

        // Batch Fix #41 + FIX-030 取存保护对称性：始终保护 plan.target、当前工序输入/工具，以及当前工序与所有并行运行中涉液机器所需的空排液容器！
        Set<ItemKey> immediateKeep = new HashSet<>();
        if (keepInputs != null) immediateKeep.addAll(keepInputs.keySet());
        if (stage != null) immediateKeep.addAll(stage.requiredTools);
        immediateKeep.addAll(collectProtectedEmptyDrainContainerKeys(stage, false));
        // 收料已实测无空位时，先前收好的成品也可以归仓；当前投料和工具仍在保留名单内。
        boolean storingFinishedOutput = offloadForFetchStage >= 0
                && (craftAfterDeposit != null || runningStages.containsKey(offloadForFetchStage));
        if (!storingFinishedOutput && plan.target != null
                && (HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer)
                        || !HotItemSafetyHelper.isHotKey(plan.target))) {
            immediateKeep.add(plan.target);
        }

        List<StationRegistry.StorageSelector.DepositCandidate> depositCandidates = new ArrayList<>();
        List<StationRegistry.StorageSelector.DepositCandidate> partialMergeCandidates = new ArrayList<>();
        for (WorldStation s : storages) {
            if (WorldStation.isVirtualBackpackPos(s.pos)) continue;
            if (fullDepositChests.contains(s.pos)) continue;
            if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicDeposit(s.pos)) continue;
            boolean isWireless = StationRegistry.AE2_WIRELESS_POS.equals(s.pos);
            if (isWireless) {
                if (!snap.containsKey(s.pos)) continue;
            } else {
                // 常规背包满溢卸货时，跳过受限容器 / 单物品抽屉 / 样板专用容器 / AE2 ME 驱动器以及漏斗/熔炉/机器自动化缓存箱（FIX-074）！
                TileEntity te = mc.theWorld.getTileEntity(s.pos.x, s.pos.y, s.pos.z);
                if (com.gtnhrts.compat.UnifiedStorageBridge.isRestrictedNonDepositTile(te)
                        || StationRegistry.get().isAutomationBufferStorage(mc.theWorld, s.pos)) {
                    continue;
                }
            }
            int affinity = isWireless ? 0 : StationRegistry.countMatchingDepositableTypes(
                    mc.thePlayer.inventory, snap.get(s.pos), immediateKeep);
            int knownFree = isWireless ? 9999 : StationRegistry.get().getKnownFreeSlots(s.pos);
            if (knownFree == 0) {
                // FIX-035：即便箱子空槽为 0（如 54/54 满箱），只要箱内已有同类未满组堆叠能完整吞并玩家背包杂物格，即纳入半组合并候选箱
                int mergeSlots = countMergeablePlayerSlotsIntoFullChest(mc, snap.get(s.pos), immediateKeep);
                if (mergeSlots > 0) {
                    partialMergeCandidates.add(new StationRegistry.StorageSelector.DepositCandidate(s.pos, mergeSlots, affinity));
                }
                continue;
            }
            int estFree = knownFree > 0 ? knownFree : Math.max(1, 27 - (snap.containsKey(s.pos) ? snap.get(s.pos).size() : 0));
            depositCandidates.add(new StationRegistry.StorageSelector.DepositCandidate(s.pos, estFree, affinity));
        }
        int neededToFree = Math.max(surplusBuckets.size(), Math.max(4, minFreeSlots - freeSlots + 2));
        BlockPos3 bestChest = StationRegistry.StorageSelector.selectBestDeposit(depositCandidates, feet, neededToFree);
        // FIX-035：当所有箱子均无完整空槽时，回退选用可通过未满组同类堆叠吞并玩家杂物槽的满箱候选
        if (bestChest != null && !surplusBuckets.isEmpty()) {
            return new StorageDepositAction(bestChest, Collections.emptySet(), 36)
                    .onlySurplusBucketSlots(surplusBuckets);
        }
        if (freeSlots >= minFreeSlots) return null;
        if (bestChest == null && !partialMergeCandidates.isEmpty()) {
            bestChest = StationRegistry.StorageSelector.selectBestDeposit(partialMergeCandidates, feet, 1);
        }
        if (bestChest == null) return null;

        Set<ItemKey> allUpcomingKeep = new HashSet<>(immediateKeep);
        allUpcomingKeep.addAll(collectProtectedEmptyDrainContainerKeys(stage, true));
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> e : ps.consumedInputs.entrySet()) {
                if (e.getValue() > 0) allUpcomingKeep.add(e.getKey());
            }
            allUpcomingKeep.addAll(ps.requiredTools);
        }

        int junkSlots = 0;
        // 同步追踪仅保留首组空通用流体单元及去重后单件工具时的可立即驱逐槽位数（FIX-010 / FIX-030）
        int immediateEvictableSlots = 0;
        boolean keptOneEmptyPartialCell = false;
        Set<String> seenSingleTools = new HashSet<>();
        ItemStack[] inventory = mc.thePlayer.inventory.mainInventory;
        for (int slot = 0; slot < inventory.length; slot++) {
            if (TaskManager.isReservedProductionHotbarSlot(slot)) continue;
            ItemStack st = inventory[slot];
            if (st == null || st.stackSize <= 0) continue;
            if (com.gtnhrts.compat.UnifiedStorageBridge.isKeepUtilityItem(st)) continue;
            boolean emptyPartialCell = !(st.getItem() instanceof net.minecraft.item.ItemBlock)
                    && !ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                    && ItemKeyAdapter.isEmptyFluidContainer(st)
                    && ItemKeyAdapter.isPartialFluidContainer(st);
            boolean isFluidCont = emptyPartialCell || ItemKeyAdapter.getContainedFluid(st) != null;
            boolean needed = false;
            for (ItemKey k : allUpcomingKeep) {
                if (ItemKeyAdapter.stackMatches(st, k)) {
                    needed = true;
                    break;
                }
            }
            if (!needed && !emptyPartialCell) junkSlots++;

            // 统计即便在仅保护当前工序刚需（immediateKeep）时仍可被卸载腾槽的格数（含报废工具与多余同类单件工具）
            boolean neededImmediate = false;
            for (ItemKey k : immediateKeep) {
                if (ItemKeyAdapter.stackMatches(st, k)) {
                    neededImmediate = true;
                    break;
                }
            }
            if (!neededImmediate && emptyPartialCell && !keptOneEmptyPartialCell) {
                keptOneEmptyPartialCell = true;
                neededImmediate = true;
            }
            boolean brokenOrDupTool = false;
            if (!isFluidCont && com.gtnhrts.baritone.world.ToolSet1710.isUnusableForCrafting(st)) {
                brokenOrDupTool = true;
            } else if (neededImmediate) {
                ItemKey ik = ItemKeyAdapter.fromStack(st);
                if (ik != null && StorageDepositAction.EvictionPolicy.isReusableSingleToolId(
                        ik.registryId, st.getMaxStackSize(),
                        st.isItemStackDamageable() && !com.gtnhrts.baritone.world.ToolSet1710.isNonShatteringGaugeItem(st),
                        isFluidCont)) {
                    String toolSig = ik.registryId + "@" + ik.meta;
                    if (!seenSingleTools.add(toolSig)) {
                        brokenOrDupTool = true;
                    }
                }
            }
            if (!neededImmediate || brokenOrDupTool) {
                immediateEvictableSlots++;
            }
        }
        if (immediateEvictableSlots <= 0) {
            if (stage != null && stage.recipe.isCraftingRecipe() && keepInputs == stage.consumedInputs) {
                Set<ItemKey> protectedItems = new HashSet<>(stage.requiredTools);
                protectedItems.addAll(collectProtectedEmptyDrainContainerKeys(stage, false));
                if (!storingFinishedOutput && plan.target != null) protectedItems.add(plan.target);
                for (int slot = 9; slot < inventory.length; slot++) {
                    ItemStack inventorySlotForCheck = inventory[slot];
                    if (StorageDepositAction.isSurplusSolidSlot(inventory, slot, keepInputs)
                            && protectedItems.stream().noneMatch(key -> ItemKeyAdapter.stackMatches(inventorySlotForCheck, key))) {
                        return new StorageDepositAction(bestChest, protectedItems, minFreeSlots)
                                .onlySurplusSolidInputs(keepInputs);
                    }
                }
            }
            return null;
        }

        BlockPos3 postDepositHint = stage != null ? resolvePostFetchTargetHint(stage.stageIndex, bestChest) : null;
        if (freeSlots + junkSlots >= minFreeSlots) {
            int targetFree = StorageFullGuardPolicy.depositTarget(freeSlots, junkSlots, minFreeSlots);
            return new StorageDepositAction(bestChest, allUpcomingKeep, targetFree, postDepositHint);
        }
        return new StorageDepositAction(bestChest, immediateKeep, StorageFullGuardPolicy.depositTarget(freeSlots, immediateEvictableSlots, minFreeSlots), postDepositHint);
    }

    private static int countFreeMainInvSlots(Minecraft mc) {
        int freeSlots = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) freeSlots++;
        }
        return freeSlots;
    }

    /**
     * 为运行中工序构建单趟流式补料的目标携带量清单（FIX-047）：
     * 对多方块大批量固体输入按输入总线数量限流为每轮 2 组/总线（128 件），避免一次性拉取 7~10 组矿粉挤占收锭与装排液空单元的背包空位。
     */
    private static Map<ItemKey, Integer> buildCappedTopUpDeficitsForRun(ActiveMachineRun run) {
        if (run == null) return Collections.emptyMap();
        Map<ItemKey, Integer> raw = run.getRemainingTopUpDeficits();
        if (raw.isEmpty() || !run.isMultiblock()) {
            return raw;
        }
        int inputBusCount = (run.assignedStation != null && run.assignedStation.inputBuses != null)
                ? Math.max(1, run.assignedStation.inputBuses.size()) : 1;
        int batches = (run.stage != null) ? Math.max(1, run.stage.batches) : 1;
        Map<ItemKey, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : raw.entrySet()) {
            ItemKey k = e.getKey();
            int rem = e.getValue() != null ? e.getValue() : 0;
            if (k == null || rem <= 0) continue;
            if (k.isFluid() || k.isSmelteryFluid()) {
                out.put(k, rem);
            } else {
                int totalForStage = (run.stage != null && run.stage.consumedInputs != null)
                        ? run.stage.consumedInputs.getOrDefault(k, rem) : rem;
                int singleBatchMin = Math.max(1, (totalForStage + batches - 1) / batches);
                int capped = MultiblockProcessAction.MultiblockTopUpCollectPolicy
                        .computeMultiblockTopUpTargetCarryPerSolidKey(rem, inputBusCount, singleBatchMin);
                if (capped > 0) {
                    out.put(k, capped);
                }
            }
        }
        return out;
    }

    private static int waterCarryRequirement(ProductionPlan.PlannedStage stage, ItemKey key,
                                      int remaining, ActiveMachineRun run) {
        if (!stage.recipe.isMachineRecipe() || !"water".equals(key.getFluidName())) return remaining;
        // 先按本轮扣除已携带的水，再挑箱子；同一基地可同时用桶和单元储水。
        return Math.min(remaining, Math.max(1000 * ProductionPlanner.BUCKETS_PER_WAVE,
                computeSingleBatchMinForKey(stage, run, key, 1000)));
    }

    private StorageFetchAction createStorageFetchForCollect(Minecraft mc, ActiveMachineRun run) {
        Map<ItemKey, Integer> inv = collectUnreservedPlayerInventoryStock(mc);
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> req : buildCappedTopUpDeficitsForRun(run).entrySet()) {
            int have = countMatching(inv, req.getKey());
            int needed = waterCarryRequirement(run.stage, req.getKey(), req.getValue(), run);
            if (have < needed) {
                deficits.put(req.getKey(), needed - have);
            }
        }
        boolean needsResidualReclaimCell = false;
        for (Map.Entry<ItemKey, Integer> e : run.stage.consumedInputs.entrySet()) {
            if (e.getKey().isFluid() && e.getValue() > 0 && (e.getValue() % 1000 != 0)) {
                String fn = e.getKey().getFluidName();
                if (!"water".equalsIgnoreCase(fn) && !"oil".equalsIgnoreCase(fn) && !"oil_heavy".equalsIgnoreCase(fn)) {
                    needsResidualReclaimCell = true;
                    break;
                }
            }
        }
        boolean stalledMultiblockWithOutputHatches = run.isMultiblock()
                && run.emptyCollectVisits >= 1
                && run.assignedStation != null
                && !run.assignedStation.outputHatches.isEmpty();
        // 若为焦炉桶装杂酚油配方，在前往收取焦炭/杂酚油前自动按剩余桶数补取空铁桶或粘土桶
        if (com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.isCokeOvenBucketRecipeId(run.stage.recipe.recipeId)) {
            int remBuckets = Math.max(0, run.stage.expectedOutputCount - run.collectedOutput);
            if (remBuckets > 0) {
                for (Map.Entry<ItemKey, Integer> e : run.stage.consumedInputs.entrySet()) {
                    ItemStack probe = ItemKeyAdapter.toStack(e.getKey());
                    if (probe != null && ItemKeyAdapter.isEmptyFluidContainer(probe)) {
                        int wantEmpty = Math.min(16, remBuckets);
                        int haveEmpty = countMatching(inv, e.getKey());
                        if (haveEmpty < wantEmpty) {
                            deficits.putIfAbsent(e.getKey(), wantEmpty - haveEmpty);
                        }
                    }
                }
            }
        }
        if (run.stage.recipe.producesFluid() || needsResidualReclaimCell || stalledMultiblockWithOutputHatches) {
            // FIX-030：综合主流体与副产物流体剩余总量计算所需排液容器数，并按 UFC -> 标准空单元 -> 安全限额空桶分层补齐缺口
            int byproductPerBatchMb = computeStageByproductFluidPerBatchMb(run.stage.recipe);
            long remFluidMb = MachineProcessAction.OutputFluidWaitPolicy.computeRemainingStageOutputFluidMb(
                    run.stage.recipe.primaryOutput.isFluid(),
                    run.stage.expectedOutputCount,
                    run.collectedOutput,
                    run.stage.batches,
                    byproductPerBatchMb);
            int wantCells = run.stage.recipe.producesFluid()
                    ? Math.max(2, Math.min(32, (int) ((remFluidMb + 999L) / 1000L) + 1))
                    : 2;
            boolean allowStandardCells = !needsResidualReclaimCell
                    && run.stage.recipe.producesFluid()
                    && isStageOutputFluidThousandMultiple(run.stage.recipe);
            boolean allowBuckets = allowStandardCells
                    && !stageConsumesFluid(run.stage)
                    && canAnyBucketAcceptStageOutputFluids(run.stage.recipe);
            addEmptyFluidContainerDeficits(mc, deficits, wantCells, allowStandardCells, allowBuckets);
        }
        if (run.stage.station != null && run.stage.station.type == StationType.VANILLA_FURNACE
                && !run.isWorkingInWorld(mc)) {
            int remItems = run.stage.expectedOutputCount - run.collectedOutput;
            int remBatches = remItems <= 0 ? 0 : 1 + (remItems - 1) / run.stage.recipe.primaryOutputCount;
            addVanillaFurnaceFuelDeficits(mc, deficits, run.assignedStation, remBatches, run.stage, run.remainingItemsToLoad);
        }
        StorageFetchAction fetch = buildBatchFetchFromDeficits(mc, inv, deficits, run.stage.stageIndex);
        if (fetch != null) {
            BlockPos3 collectPos = resolveCollectTargetPos(run);
            if (collectPos != null && !WorldStation.isZeroWalkVirtualStorage(collectPos)) {
                fetch.withNextTargetHint(collectPos);
            }
        }
        return fetch;
    }

    private StorageFetchAction createStorageFetchIfNeeded(Minecraft mc, ProductionPlan.PlannedStage stage) {
        Map<ItemKey, Integer> inv = collectUnreservedPlayerInventoryStock(mc);
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();

        boolean consumesUncoveredFluid = false;
        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            if (req.getKey().isSmelteryFluid()) continue;
            int netReq = computeNetRequiredAmountAfterStandingTank(stage, req.getKey(), req.getValue());
            if (netReq <= 0) continue;
            if (req.getKey().isFluid()) {
                consumesUncoveredFluid = true;
            }
            netReq = waterCarryRequirement(stage, req.getKey(), netReq, null);
            int have = countMatching(inv, req.getKey());
            if (have < netReq) {
                deficits.put(req.getKey(), netReq - have);
            }
        }
        for (ItemKey tool : stage.requiredTools) {
            if (countMatching(inv, tool) < 1) {
                deficits.putIfAbsent(tool, 1);
            }
        }

        // 若工序产出流体，或存在尚未被机器常备输入槽全额覆盖的流体输入，才预备空流体容器（FIX-059）
        if (stage.recipe.producesFluid() || consumesUncoveredFluid) {
            // FIX-030：启动涉液工序前综合主产物与副产物流体总量预备空排液容器（整千毫桶纯产出允许使用标准空单元或安全限额空桶）
            int byproductPerBatchMb = computeStageByproductFluidPerBatchMb(stage.recipe);
            long totalFluidMb = MachineProcessAction.OutputFluidWaitPolicy.computeRemainingStageOutputFluidMb(
                    stage.recipe.primaryOutput.isFluid(),
                    stage.expectedOutputCount,
                    0,
                    stage.batches,
                    byproductPerBatchMb);
            int wantCells = stage.recipe.producesFluid()
                    ? Math.max(2, Math.min(32, (int) ((totalFluidMb + 999L) / 1000L)))
                    : 2;
            boolean allowStandardCells = !consumesUncoveredFluid
                    && stage.recipe.producesFluid()
                    && isStageOutputFluidThousandMultiple(stage.recipe);
            boolean allowBuckets = allowStandardCells && canAnyBucketAcceptStageOutputFluids(stage.recipe);
            addEmptyFluidContainerDeficits(mc, deficits, wantCells, allowStandardCells, allowBuckets);
        }

        // Bug #96a / 用户偏好：派发需要维护检修的 GT 多方块机器时，严格优先提取可重复使用的
        // GT 维护工具箱 / IC2 工具箱；仅当仓储中没有工具箱时才回退提取胶带（Duct Tape）！
        if (stage.station != null && stage.station.type == StationType.GT_MULTIBLOCK && mc.theWorld != null) {
            BlockPos3 maintPos = stage.station.getMaintenanceHatchPos();
            if (maintPos != null
                    && com.gtnhrts.world.GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, stage.station.pos, maintPos)
                    && com.gtnhrts.execution.actions.MultiblockProcessAction.findDuctTapeOrToolboxSlot(mc) < 0) {
                ItemKey gtToolbox = ItemKey.of("gregtech:gt.Item_Toolbox", ItemKey.WILDCARD_META, "GT Maintenance Toolbox");
                ItemKey ic2Toolbox = ItemKey.of("IC2:itemToolbox", ItemKey.WILDCARD_META, "IC2 Toolbox");
                ItemKey ductTape = ItemKey.of("gregtech:gt.metaitem.01", 32764, "Duct Tape");
                if (!StationRegistry.get().findStoragesContaining(gtToolbox).isEmpty()) {
                    deficits.putIfAbsent(gtToolbox, 1);
                } else if (!StationRegistry.get().findStoragesContaining(ic2Toolbox).isEmpty()) {
                    deficits.putIfAbsent(ic2Toolbox, 1);
                } else if (!StationRegistry.get().findStoragesContaining(ductTape).isEmpty()) {
                    deficits.putIfAbsent(ductTape, 1);
                }
            }
            // Bug #122：若多方块机器处于停机状态（红灯，例如更换仓室/线圈后），且玩家的软锤
            // 被收纳在工具箱内或已卸回仓储，则自动从仓储提取一把软锤（Soft Mallet）！
            if (com.gtnhrts.world.GtMachineInspector.isMultiblockWorkDisabled(mc.theWorld, stage.station.pos)
                    && com.gtnhrts.execution.actions.MultiblockProcessAction.findSoftMalletSlot(mc) < 0) {
                ItemKey softMallet = ItemKey.of("gregtech:gt.metatool.01", 14, "Soft Mallet");
                if (!StationRegistry.get().findStoragesContaining(softMallet).isEmpty()) {
                    deficits.putIfAbsent(softMallet, 1);
                }
            }
        }

        // Bug #86：炼药锅洗矿每格水位最多可清洗 64 个物品（需水量按 (stage.batches + 63) / 64 计算）！
        if (stage.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.CAULDRON_WASH
                && stage.station != null && mc.theWorld != null) {
            int waterLvl = mc.theWorld.getBlockMetadata(stage.station.pos.x, stage.station.pos.y, stage.station.pos.z);
            int neededWaterLevels = computeNeededCauldronWaterLevels(stage.batches);
            if ((waterLvl <= 0 || neededWaterLevels > waterLvl)
                    && !com.gtnhrts.execution.actions.CauldronWashAction.hasAnyBucketInInv(mc)) {
                ItemKey waterBucket = ItemKey.of("minecraft:water_bucket", 0, "Water Bucket");
                ItemKey clayWaterBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketWater", 0, "Clay Water Bucket");
                ItemKey emptyBucket = ItemKey.of("minecraft:bucket", 0, "Bucket");
                ItemKey emptyClayBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket");
                if (!StationRegistry.get().findStoragesContaining(waterBucket).isEmpty()) {
                    deficits.putIfAbsent(waterBucket, 1);
                } else if (!StationRegistry.get().findStoragesContaining(clayWaterBucket).isEmpty()) {
                    deficits.putIfAbsent(clayWaterBucket, 1);
                } else if (!StationRegistry.get().findStoragesContaining(emptyBucket).isEmpty()) {
                    deficits.putIfAbsent(emptyBucket, 1);
                } else if (!StationRegistry.get().findStoragesContaining(emptyClayBucket).isEmpty()) {
                    deficits.putIfAbsent(emptyClayBucket, 1);
                }
            }
        }

        // 原版熔炉燃料补充（焦煤 / 煤炭 / 烈焰棒 -> 原木 -> 木板，严格遵循 GTNH 燃烧热值换算！）
        if (stage.station != null && stage.station.type == StationType.VANILLA_FURNACE) {
            addVanillaFurnaceFuelDeficits(mc, deficits, stage.station, stage.batches, stage, stage.consumedInputs);
        }

        return buildBatchFetchFromDeficits(mc, inv, deficits, stage.stageIndex);
    }

    private void addVanillaFurnaceFuelDeficits(Minecraft mc, Map<ItemKey, Integer> deficits,
                                               WorldStation furnaceStation, int remainingSmelts,
                                               ProductionPlan.PlannedStage stage, Map<ItemKey, Integer> pendingInputs) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || furnaceStation == null || remainingSmelts <= 0) {
            return;
        }
        int activeBurnTicks = 0;
        int loadedCount = 0;
        int loadedBurnPerItem = 0;
        TileEntity te = mc.theWorld.getTileEntity(furnaceStation.pos.x, furnaceStation.pos.y, furnaceStation.pos.z);
        if (te instanceof TileEntityFurnace) {
            TileEntityFurnace fur = (TileEntityFurnace) te;
            activeBurnTicks = fur.furnaceBurnTime;
            ItemStack slot1 = fur.getStackInSlot(1);
            if (slot1 != null && slot1.stackSize > 0) {
                loadedCount = slot1.stackSize;
                loadedBurnPerItem = TileEntityFurnace.getItemBurnTime(slot1);
            }
        }
        int deficitBurn = MachineProcessAction.FurnaceFuelLogic.computeDeficitBurnTicks(
                remainingSmelts, stage.recipe.durationTicks, activeBurnTicks, loadedCount, loadedBurnPerItem);
        if (deficitBurn <= 0) {
            return;
        }
        // 和实际投炉使用相同的本地预留口径。箱内已有的原木可以承担后续造纸需求。
        Map<ItemKey, Integer> carryReserve = computePlayerInventorySolidReservationsExcludingStage(stage.stageIndex);
        pendingInputs.forEach((key, count) -> carryReserve.merge(key, count, Integer::sum));
        Map<ItemKey, Integer> remainingCarried = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        int remBurn = deficitBurn;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0 || !MachineProcessAction.isSafeFurnaceFuelStack(st)) continue;
            ItemKey key = ItemKeyAdapter.fromStack(st);
            int heldBack = FluidContainerReservationPolicy.consumeMatchingReservation(carryReserve, key, st.stackSize);
            int usable = st.stackSize - heldBack;
            remainingCarried.computeIfPresent(key, (k, n) -> Math.max(0, n - usable));
            long usableTicks = (long) usable * TileEntityFurnace.getItemBurnTime(st);
            remBurn = (int) Math.max(0L, remBurn - usableTicks);
            if (remBurn == 0) return;
        }
        ItemKey[] candidates = new ItemKey[]{
                ItemKey.of("Railcraft:fuel.coke", 0, "Coal Coke"),
                ItemKey.of("gregtech:gt.metaitem.01", 32539, "Coal Coke"),
                ItemKey.of("minecraft:coal", ItemKey.WILDCARD_META, "Coal"),
                ItemKey.of("minecraft:blaze_rod", 0, "Blaze Rod"),
                ItemKey.of("minecraft:log", ItemKey.WILDCARD_META, "Wood"),
                ItemKey.of("minecraft:log2", ItemKey.WILDCARD_META, "Wood"),
                ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META, "Planks")
        };
        Map<ItemKey, Integer> storageStock = FluidContainerReservationPolicy.collectAllOtherStoragesSolidStock(
                StationRegistry.get().getStorageContentsSnapshot(), null);
        Map<ItemKey, Integer> globalReserve = computeNetSolidReservationsExcludingStage(stage.stageIndex);
        pendingInputs.forEach((key, count) -> globalReserve.merge(key, count, Integer::sum));
        Map<ItemKey, Integer> storageReserve = FluidContainerReservationPolicy.computeLocalSolidReservationsAfterElsewhereStock(
                globalReserve, remainingCarried);
        for (ItemKey candidate : candidates) {
            for (Map.Entry<ItemKey, Integer> entry : storageStock.entrySet()) {
                ItemKey key = entry.getKey();
                if (!key.matches(candidate)) continue;
                ItemStack sample = ItemKeyAdapter.toStack(key);
                if (!MachineProcessAction.isSafeFurnaceFuelStack(sample)) continue;
                int burnPer = TileEntityFurnace.getItemBurnTime(sample);
                int reserved = FluidContainerReservationPolicy.consumeMatchingReservation(storageReserve, key, entry.getValue());
                int count = Math.min(entry.getValue() - reserved, 1 + (remBurn - 1) / burnPer);
                if (count <= 0) continue;
                deficits.merge(key, count, Integer::sum);
                remBurn = (int) Math.max(0L, remBurn - (long) count * burnPer);
                if (remBurn == 0) return;
            }
        }
    }

    /**
     * 智能单趟箱子批量预取器：
     * 挑选能覆盖当前工序最多缺失物料的箱子，并在保证至少留出 {@value #MIN_FREE_SLOTS_AFTER_PREFETCH} 个空闲背包槽位的前提下，
     * 顺带捎上同一个箱子里存放的其他就绪/后续工序所需的原料与工具，让玩家跑一趟就能一扫而空！
     */
    private StorageFetchAction buildBatchFetchFromDeficits(Minecraft mc, Map<ItemKey, Integer> inv,
                                                           Map<ItemKey, Integer> mandatoryDeficits,
                                                           int primaryStageIdx) {
        capacityBlockedStage = -1;
        if (mandatoryDeficits.isEmpty()) return null;

        // Batch Fix #44（零滞留防烫伤）：当玩家缺乏隔热防护时，绝不在同一趟取物中混取高温物品/熔融流体单元与普通物料——
        // 必须先把所有非高温物料全部拿齐，仅在最后一步紧挨着装机前再去提取高温物品！
        // （紧接上一行：确保高温物品出箱后零停留直奔机器）
        boolean heatProtected = HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        mandatoryDeficits = HotItemSafetyHelper.filterDeferredHotDeficits(mandatoryDeficits, heatProtected);
        boolean fetchingHotFinalStep = !heatProtected && HotItemSafetyHelper.containsAnyHotKey(mandatoryDeficits);

        Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap = StationRegistry.get().getStorageContentsSnapshot();
        Map<ItemKey, Integer> globalSolidReserve = computeReservedSolidItemCounts();
        Map<BlockPos3, Map<ItemKey, Integer>> chestSnap = FluidContainerReservationPolicy
                .buildUnreservedPerStorageSnapshots(rawChestSnap, globalSolidReserve, exhaustedStoragesForKey);
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);

        // 1. 相对于玩家实时脚下位置，在已剔除本箱净实体预留流体与零进展耗尽箱子的真实可取快照上选择最近存储容器（FIX-044），
        //    并在平局决胜时综合考量后续工序输入、必需工具与通用流体单元（UFC）覆盖数！
        Set<ItemKey> allUpcomingKeys = collectAllUpcomingMissingKeys(mc, inv);
        BlockPos3 chosenChest = FluidContainerReservationPolicy.selectBestUnreservedStorageForBatch(
                chestSnap, mandatoryDeficits, allUpcomingKeys, feet, currentSweepVisitedChests);
        if (chosenChest == null && !currentSweepVisitedChests.isEmpty()) {
            chosenChest = FluidContainerReservationPolicy.selectBestUnreservedStorageForBatch(
                    chestSnap, mandatoryDeficits, allUpcomingKeys, feet, Collections.emptySet());
        }
        if (chosenChest == null) return null;

        // [FIX-069]：若选定的取液目标为 GT 超级缸或独立世界储罐（ExtraUtilities 铁桶 / BuildCraft 流体储罐），
        // 且玩家随身尚未持有兼容的空流体单元或空桶，则优先从存有空容器的仓储中预取空容器后再前往储罐取液！
        if (!WorldStation.isZeroWalkVirtualStorage(chosenChest) && mc.theWorld != null) {
            TileEntity chosenTe = mc.theWorld.getTileEntity(chosenChest.x, chosenChest.y, chosenChest.z);
            boolean isDigitalTank = com.gtnhrts.compat.UnifiedStorageBridge.isGtDigitalTank(chosenTe);
            boolean isStandaloneTank = com.gtnhrts.compat.UnifiedStorageBridge.isStandaloneFluidTank(chosenTe);
            if (isDigitalTank || isStandaloneTank) {
                net.minecraftforge.fluids.FluidStack tankFluid = isStandaloneTank
                        ? com.gtnhrts.compat.UnifiedStorageBridge.readStandaloneFluidTank(chosenTe)
                        : com.gtnhrts.compat.UnifiedStorageBridge.readGtDigitalTank(chosenTe);
                int tankFluidNeedMb = 0;
                for (Map.Entry<ItemKey, Integer> de : mandatoryDeficits.entrySet()) {
                    ItemKey key = de.getKey();
                    if (key == null || !key.isFluid() || de.getValue() == null || de.getValue() <= 0) continue;
                    if (tankFluid == null) {
                        int stock = countMatching(chestSnap.getOrDefault(chosenChest, Collections.emptyMap()), key);
                        if (stock > 0) tankFluid = ItemKeyAdapter.toFluidStack(key, stock);
                    }
                    if (tankFluid == null || !tankFluid.getFluid().getName().equalsIgnoreCase(key.getFluidName())) continue;
                    tankFluidNeedMb = de.getValue();
                    break;
                }
                if (tankFluidNeedMb > 0 && !hasCompatibleEmptyFluidContainerInPlayerInv(mc, tankFluid, isStandaloneTank)) {
                    StorageFetchAction emptyPreFetch = tryBuildEmptyContainerPreFetchForTank(
                            chestSnap, rawChestSnap, globalSolidReserve, feet, chosenChest,
                            tankFluidNeedMb, tankFluid, isStandaloneTank);
                    if (emptyPreFetch != null) {
                        return emptyPreFetch.forStage(primaryStageIdx);
                    }
                }
            }
        }

        BlockPos3 postFetchHint = resolvePostFetchTargetHint(primaryStageIdx, chosenChest);
        Map<ItemKey, Integer> chestStock = chestSnap.get(chosenChest);
        ProductionPlan.PlannedStage primaryStage = (primaryStageIdx >= 0 && primaryStageIdx < plan.stages.size())
                ? plan.stages.get(primaryStageIdx)
                : null;
        ActiveMachineRun activeRun = primaryStageIdx >= 0 ? runningStages.get(primaryStageIdx) : null;

        // 2. [FIX-034]：以 chosenChest 中现存的当前工序刚需缺口为起点，按真实容器 maxStackSize（如 clayBucketWater@0 为 1）
        //    与当前空闲背包槽位构建单趟取物清单，杜绝一次性请求 16 个不可堆叠陶桶塞爆 12 格空闲槽位！
        Map<ItemKey, Integer> batchList = new LinkedHashMap<>();
        int freeSlots = countFreeMainInvSlots(mc);
        int estimatedUsedSlots = 0;
        // 预先统计当前背包尚未凑齐首波最低 1 批用量的刚需项数量，为其预留保底槽位（otherUnmetReserve），防止单一大量原料独占全部空槽
        int unmetFirstBatchCount = 0;
        Set<ItemKey> unmetFirstBatchKeys = new HashSet<>();
        for (Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            int[] spec = resolveStoredContainerSpec(mc, chosenChest, chestStock, e.getKey());
            int perUnit = e.getKey().isFluid() ? Math.max(1, spec[1]) : 1;
            int minBatch = computeSingleBatchMinForKey(primaryStage, activeRun, e.getKey(), perUnit);
            if (countMatching(inv, e.getKey()) < minBatch) {
                unmetFirstBatchKeys.add(e.getKey());
                unmetFirstBatchCount++;
            }
        }
        int slotCappedZeroCount = 0;
        int matchedInChestCount = 0;
        for (Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            ItemKey reqKey = e.getKey();
            int availInChest = (chestStock == null || chestStock.isEmpty())
                    ? e.getValue()
                    : countMatching(chestStock, reqKey);
            if (availInChest <= 0) continue;
            matchedInChestCount++;
            int rawWant = Math.min(e.getValue(), availInChest);
            int[] spec = resolveStoredContainerSpec(mc, chosenChest, chestStock, reqKey);
            int maxStack = Math.max(1, spec[0]);
            int unit = reqKey.isFluid() ? Math.max(1, spec[1]) : 1;
            ItemStack proto = resolveStoredContainerPrototype(mc, chosenChest, chestStock, reqKey);
            int mergeSpace = countMergeableContainerSpaceInPlayerInv(mc, reqKey, proto, maxStack);
            int alreadyCarried = countMatching(inv, reqKey);
            int singleBatchMin = computeSingleBatchMinForKey(primaryStage, activeRun, reqKey, unit);
            boolean selfUnmet = unmetFirstBatchKeys.contains(reqKey);
            int otherUnmetReserve = Math.max(0, unmetFirstBatchCount - (selfUnmet ? 1 : 0));
            int effectiveFree = Math.max(0, freeSlots - estimatedUsedSlots - otherUnmetReserve);
            int take = FetchCapacityPolicy.computeMaxFetchAmountForTrip(
                    rawWant, effectiveFree, maxStack, unit, mergeSpace, alreadyCarried, singleBatchMin);
            if (take <= 0) {
                slotCappedZeroCount++;
                continue;
            }
            batchList.put(reqKey, take);
            if (selfUnmet && (alreadyCarried + take) >= singleBatchMin) {
                unmetFirstBatchKeys.remove(reqKey);
                unmetFirstBatchCount = Math.max(0, unmetFirstBatchCount - 1);
            }
            int items = (take + unit - 1) / unit;
            int nonMergedItems = Math.max(0, items - mergeSpace);
            int newSlots = nonMergedItems > 0 ? Math.max(1, (nonMergedItems + maxStack - 1) / maxStack) : 0;
            estimatedUsedSlots += newSlots;
        }
        if (batchList.isEmpty()) {
            // 若因槽位封顶导致本轮取量为 0，但玩家随身已满足首波流式投料条件，直接返回 null 放行去机器装填当前波次
            if (slotCappedZeroCount > 0 && unmetFirstBatchCount == 0
                    && canStreamCarriedWaveNow(mc, inv, primaryStage, activeRun)) {
                return null;
            }
            if (matchedInChestCount > 0 && slotCappedZeroCount == matchedInChestCount) capacityBlockedStage = primaryStageIdx;
            return null;
        }

        // 3. 从同一个箱子 / AE2 / 背包执行多物品智能批量预取（固体上限提升至 Math.min(256, demand)）：
        //    （若当前是最后一步提取高温危险物品，则跳过顺带预取，确保携带高温物品直奔真空冷冻机/目标机器！）
        Map<ItemKey, Integer> localChestSolidReserve = FluidContainerReservationPolicy
                .computeLocalChestSolidReservations(rawChestSnap, chosenChest, globalSolidReserve);
        if (fetchingHotFinalStep) {
            return new StorageFetchAction(chosenChest, batchList, postFetchHint).forStage(primaryStageIdx)
                    .withReservedSolidItems(localChestSolidReserve);
        }
        int minFreeAfterFetch = Math.max(
                MIN_FREE_SLOTS_AFTER_PREFETCH,
                computeMinFreeSlotsForPendingStage(primaryStage, 0));
        int extraSlotBudget = Math.max(0, freeSlots - minFreeAfterFetch - estimatedUsedSlots);
        // 传入当前选定容器坐标 chosenChest，以便顺路预取精确识别储物抽屉或箱内真实流体容器堆叠上限（FIX-034）
        if (primaryStage == null || !primaryStage.recipe.isCraftingRecipe() || coversCurrentDeficits(batchList, mandatoryDeficits)) {
            populatePiggybackPreFetch(mc, chosenChest, inv, chestStock, primaryStageIdx, batchList, extraSlotBudget);
        }

        if (batchList.size() > mandatoryDeficits.size()
                || totalMapValues(batchList) > totalMapValues(mandatoryDeficits)) {
            GtnhRtsMod.LOG.info("[ParallelJob] Single-trip chest batch pre-fetch @{} (freeSlots={}, items={}): {}",
                    chosenChest, freeSlots, batchList.size(), batchList);
        }
        return new StorageFetchAction(chosenChest, batchList, postFetchHint).forStage(primaryStageIdx)
                .withReservedSolidItems(localChestSolidReserve);
    }

    /**
     * [FIX-069]：检查玩家主背包是否已持有可用于从目标独立流体储罐或 GT 超级缸取液的兼容空流体容器。
     * 使用与实际取液相同的储罐交互和目标液体判断。
     */
    private static boolean hasCompatibleEmptyFluidContainerInPlayerInv(Minecraft mc,
            net.minecraftforge.fluids.FluidStack fluid, boolean standaloneTank) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return false;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (TankContainerFill.check(st, fluid, standaloneTank) != TankContainerFill.UNAVAILABLE) return true;
        }
        return false;
    }

    /**
     * [FIX-069]：当玩家前往独立流体储罐或 GT 超级缸取液但随身缺少兼容空容器时，
     * 从存有空流体单元或空桶的最近仓储中先行预取空容器，并把 {@code nextTargetHint} 指向该储罐以实现无缝折返取液。
     */
    private static StorageFetchAction tryBuildEmptyContainerPreFetchForTank(
            Map<BlockPos3, Map<ItemKey, Integer>> chestSnap,
            Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap,
            Map<ItemKey, Integer> globalSolidReserve,
            BlockPos3 playerFeet,
            BlockPos3 tankPos,
            int tankFluidNeedMb,
            net.minecraftforge.fluids.FluidStack fluid, boolean standaloneTank) {
        if (chestSnap == null || chestSnap.isEmpty() || tankFluidNeedMb <= 0) return null;
        BlockPos3 bestChest = null;
        ItemKey bestEmptyKey = null;
        int bestTake = 0;
        boolean bestStackable = false;
        double bestDistSq = Double.MAX_VALUE;

        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> ce : chestSnap.entrySet()) {
            BlockPos3 cPos = ce.getKey();
            Map<ItemKey, Integer> stock = ce.getValue();
            if (cPos == null || cPos.equals(tankPos) || stock == null || stock.isEmpty()) continue;
            double distSq = WorldStation.effectiveStorageDistSq(cPos, playerFeet);
            for (Map.Entry<ItemKey, Integer> se : stock.entrySet()) {
                ItemKey ck = se.getKey();
                int avail = se.getValue() != null ? se.getValue() : 0;
                if (ck == null || avail <= 0 || ck.isFluid() || ck.isSmelteryFluid()) continue;
                ItemStack probe = ItemKeyAdapter.toStack(ck);
                if (probe == null || probe.getItem() == null) continue;
                if (TankContainerFill.check(probe, fluid, standaloneTank) == TankContainerFill.UNAVAILABLE) continue;
                boolean stackable = probe.getMaxStackSize() > 1;
                int want = stackable
                        ? Math.min(avail, Math.min(16, 1 + (tankFluidNeedMb - 1) / 1000))
                        : 1;
                boolean better = (bestChest == null)
                        || (stackable && !bestStackable)
                        || (stackable == bestStackable && distSq < bestDistSq - 1.0E-6D);
                if (better) {
                    bestChest = cPos;
                    bestEmptyKey = ck;
                    bestTake = want;
                    bestStackable = stackable;
                    bestDistSq = distSq;
                }
            }
        }
        if (bestChest == null || bestEmptyKey == null || bestTake <= 0) {
            return null;
        }
        Map<ItemKey, Integer> localReserve = FluidContainerReservationPolicy
                .computeLocalChestSolidReservations(rawChestSnap, bestChest, globalSolidReserve);
        return new StorageFetchAction(bestChest, Collections.singletonMap(bestEmptyKey, bestTake), tankPos)
                .withReservedSolidItems(localReserve);
    }

    private BlockPos3 resolvePostFetchTargetHint(int stageIdx, BlockPos3 currentChest) {
        if (stageIdx >= 0 && stageIdx < plan.stages.size()) {
            ProductionPlan.PlannedStage s = plan.stages.get(stageIdx);
            WorldStation ws = s.station != null ? findFreeCompatibleStation(s, currentChest) : null;
            if (ws != null && ws.pos != null && !WorldStation.isZeroWalkVirtualStorage(ws.pos)) {
                return ws.pos;
            }
        }
        return null;
    }

    private Set<ItemKey> collectAllUpcomingMissingKeys(Minecraft mc, Map<ItemKey, Integer> inv) {
        Set<ItemKey> allUpcomingKeys = new HashSet<>();
        boolean anyUncoveredFluidWork = false;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            if (ps.recipe.producesFluid()) {
                anyUncoveredFluidWork = true;
            }
            for (Map.Entry<ItemKey, Integer> r : ps.consumedInputs.entrySet()) {
                if (r.getValue() <= 0 || r.getKey().isSmelteryFluid()) continue;
                int netReq = computeNetRequiredAmountAfterStandingTank(ps, r.getKey(), r.getValue());
                if (netReq <= 0) continue;
                if (r.getKey().isFluid()) {
                    anyUncoveredFluidWork = true;
                }
                if (!HotItemSafetyHelper.isHotKey(r.getKey()) && countMatching(inv, r.getKey()) < netReq) {
                    allUpcomingKeys.add(r.getKey());
                }
            }
            for (ItemKey tool : ps.requiredTools) {
                if (tool != null && !HotItemSafetyHelper.isHotKey(tool) && countMatching(inv, tool) < 1) {
                    allUpcomingKeys.add(tool);
                }
            }
        }
        if (anyUncoveredFluidWork && FluidGuiHelper.countEmptyFluidContainersInInventory(mc) < 16) {
            allUpcomingKeys.add(ItemKeyAdapter.getUniversalFluidCellKey());
        }
        allUpcomingKeys.removeIf(ProductionJob::fetchOnlyForCurrentStage);
        return allUpcomingKeys;
    }

    /**
     * 解析目标存储位置中实际存放的 {@code key} 对应物品或流体容器的 {@code [maxStackSize, perContainerAmount]} 规格（FIX-034）：
     * 优先读取储物抽屉原型或箱子快照中库存总量最大的真实流体容器（如堆叠上限为 1 的水陶桶 vs 64 的流体单元）。
     */
    private int[] resolveStoredContainerSpec(Minecraft mc,
                                             BlockPos3 storagePos,
                                             Map<ItemKey, Integer> chestStock,
                                             ItemKey key) {
        if (key == null) return new int[]{64, 1};
        if (key.isFluid()) {
            String wantFluid = key.getFluidName();
            if (storagePos != null && mc != null && mc.theWorld != null && !WorldStation.isZeroWalkVirtualStorage(storagePos)) {
                TileEntity te = mc.theWorld.getTileEntity(storagePos.x, storagePos.y, storagePos.z);
                if (com.gtnhrts.compat.StorageDrawerBridge.isStorageDrawer(te)) {
                    com.gtnhrts.compat.StorageDrawerBridge.SlotMatch match =
                            com.gtnhrts.compat.StorageDrawerBridge.findMatchingSlot(te, key);
                    if (match != null && match.prototype != null) {
                        net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(match.prototype);
                        int perUnit = (fs != null && fs.amount > 0) ? fs.amount : 1000;
                        return new int[]{Math.max(1, match.prototype.getMaxStackSize()), perUnit};
                    }
                }
            }
            if (chestStock != null && !chestStock.isEmpty()) {
                int bestStack = -1;
                int bestUnit = 1000;
                long bestTotalMb = -1L;
                for (Map.Entry<ItemKey, Integer> ce : chestStock.entrySet()) {
                    ItemKey ck = ce.getKey();
                    int cnt = ce.getValue() != null ? ce.getValue() : 0;
                    if (ck == null || cnt <= 0 || ck.isFluid() || ck.isSmelteryFluid()) continue;
                    ItemStack probe = ItemKeyAdapter.toStack(ck);
                    if (probe == null) continue;
                    net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(probe);
                    if (fs != null && fs.getFluid() != null && fs.amount > 0
                            && fs.getFluid().getName().equalsIgnoreCase(wantFluid)) {
                        int ms = Math.max(1, probe.getMaxStackSize());
                        long totalMb = (long) cnt * (long) fs.amount;
                        if (totalMb > bestTotalMb || (totalMb == bestTotalMb && (bestStack < 0 || ms < bestStack))) {
                            bestTotalMb = totalMb;
                            bestStack = ms;
                            bestUnit = fs.amount;
                        }
                    }
                }
                if (bestStack > 0) {
                    return new int[]{bestStack, bestUnit};
                }
            }
            if (storagePos == null && chestStock == null) {
                BlockPos3 bestPos = null;
                Map<ItemKey, Integer> bestMap = null;
                int bestAvail = 0;
                for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> se : StationRegistry.get().getStorageContentsSnapshot().entrySet()) {
                    int av = countMatching(se.getValue(), key);
                    if (av > bestAvail) {
                        bestAvail = av;
                        bestPos = se.getKey();
                        bestMap = se.getValue();
                    }
                }
                if (bestPos != null && bestMap != null) {
                    return resolveStoredContainerSpec(mc, bestPos, bestMap, key);
                }
            }
            return new int[]{64, 1000};
        }
        if (storagePos != null && mc != null && mc.theWorld != null && !WorldStation.isZeroWalkVirtualStorage(storagePos)) {
            TileEntity te = mc.theWorld.getTileEntity(storagePos.x, storagePos.y, storagePos.z);
            if (com.gtnhrts.compat.StorageDrawerBridge.isStorageDrawer(te)) {
                com.gtnhrts.compat.StorageDrawerBridge.SlotMatch match =
                        com.gtnhrts.compat.StorageDrawerBridge.findMatchingSlot(te, key);
                if (match != null && match.prototype != null) {
                    return new int[]{Math.max(1, match.prototype.getMaxStackSize()), 1};
                }
            }
        }
        return new int[]{Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(key)), 1};
    }

    /** 解析目标存储容器内与 {@code key} 匹配的实际物品/流体容器原型栈，供玩家背包半组合并空间精确比对 NBT 与 Meta 使用。 */
    private ItemStack resolveStoredContainerPrototype(Minecraft mc,
                                                      BlockPos3 storagePos,
                                                      Map<ItemKey, Integer> chestStock,
                                                      ItemKey key) {
        if (key == null) return null;
        if (storagePos != null && mc != null && mc.theWorld != null && !WorldStation.isZeroWalkVirtualStorage(storagePos)) {
            TileEntity te = mc.theWorld.getTileEntity(storagePos.x, storagePos.y, storagePos.z);
            if (com.gtnhrts.compat.StorageDrawerBridge.isStorageDrawer(te)) {
                com.gtnhrts.compat.StorageDrawerBridge.SlotMatch match =
                        com.gtnhrts.compat.StorageDrawerBridge.findMatchingSlot(te, key);
                if (match != null && match.prototype != null) {
                    return match.prototype;
                }
            }
        }
        if (key.isFluid()) {
            if (chestStock != null && !chestStock.isEmpty()) {
                String wantFluid = key.getFluidName();
                ItemStack bestProto = null;
                long bestTotalMb = -1L;
                for (Map.Entry<ItemKey, Integer> ce : chestStock.entrySet()) {
                    ItemKey ck = ce.getKey();
                    int cnt = ce.getValue() != null ? ce.getValue() : 0;
                    if (ck == null || cnt <= 0 || ck.isFluid() || ck.isSmelteryFluid()) continue;
                    ItemStack probe = ItemKeyAdapter.toStack(ck);
                    if (probe == null) continue;
                    net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(probe);
                    if (fs != null && fs.getFluid() != null && fs.amount > 0
                            && fs.getFluid().getName().equalsIgnoreCase(wantFluid)) {
                        long totalMb = (long) cnt * (long) fs.amount;
                        if (totalMb > bestTotalMb) {
                            bestTotalMb = totalMb;
                            bestProto = probe;
                        }
                    }
                }
                return bestProto;
            }
            return null;
        }
        return ItemKeyAdapter.toStack(key);
    }

    /** 统计玩家主背包内现有同类未满组堆叠在不新占空槽的前提下还能合并容纳多少件 {@code key}。 */
    private static int countMergeableContainerSpaceInPlayerInv(Minecraft mc,
                                                               ItemKey key,
                                                               ItemStack exactPrototype,
                                                               int expectedMaxStack) {
        if (expectedMaxStack <= 1 || mc == null || mc.thePlayer == null || key == null) {
            return 0;
        }
        int mergeSpace = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0 || st.getMaxStackSize() <= st.stackSize) continue;
            if (exactPrototype != null) {
                if (st.isItemEqual(exactPrototype) && ItemStack.areItemStackTagsEqual(st, exactPrototype)) {
                    mergeSpace += (st.getMaxStackSize() - st.stackSize);
                }
            } else if (!key.isFluid() && ItemKeyAdapter.stackMatches(st, key)) {
                mergeSpace += (st.getMaxStackSize() - st.stackSize);
            }
        }
        return mergeSpace;
    }

    /** 计算启动单批工序（或补料波次）针对输入项 {@code key} 所需的最低单批物料/毫桶门槛。 */
    private static int computeSingleBatchMinForKey(ProductionPlan.PlannedStage stage,
                                                   ActiveMachineRun activeRun,
                                                   ItemKey key,
                                                   int perContainerAmount) {
        int safeUnit = key != null && key.isFluid() ? Math.max(1, perContainerAmount) : 1;
        if (activeRun != null || stage == null || key == null) {
            return safeUnit;
        }
        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            if (req.getKey() != null && req.getValue() != null && req.getValue() > 0
                    && (req.getKey().matches(key) || key.matches(req.getKey()))) {
                int batches = Math.max(1, stage.batches);
                int perBatch = Math.max(1, (req.getValue() + batches - 1) / batches);
                return Math.min(req.getValue(), perBatch);
            }
        }
        return safeUnit;
    }

    /** 判断玩家背包快照中是否已携带有运行中机器 {@code run} 尚待补充装填的任意剩余输入物料。 */
    private static boolean hasCarriedTopUpPayloadForRun(Map<ItemKey, Integer> inv, ActiveMachineRun run) {
        if (inv == null || run == null) return false;
        for (Map.Entry<ItemKey, Integer> req : run.getRemainingTopUpDeficits().entrySet()) {
            if (req.getKey() != null && req.getValue() != null && req.getValue() > 0
                    && countMatching(inv, req.getKey()) > 0) {
                return true;
            }
        }
        return false;
    }

    /** 判断当前随身背包物料是否足以对运行中机器或待启动机器/冶炼炉工序立刻发起一轮流式装填或收料访问（FIX-034）。 */
    private boolean canStreamCarriedWaveNow(Minecraft mc,
                                            Map<ItemKey, Integer> inv,
                                            ProductionPlan.PlannedStage primaryStage,
                                            ActiveMachineRun activeRun) {
        if (inv == null) return false;
        if (activeRun != null) {
            return hasCarriedTopUpPayloadForRun(inv, activeRun)
                    || activeRun.isReadyToCollectNow(mc, jobTick);
        }
        if (primaryStage == null) return false;
        boolean streamable = primaryStage.recipe.isMachineRecipe()
                || primaryStage.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT;
        if (!streamable) {
            return false;
        }
        boolean allToolsCarried = true;
        for (ItemKey tool : primaryStage.requiredTools) {
            if (tool != null && countMatching(inv, tool) < 1) {
                allToolsCarried = false;
                break;
            }
        }
        if (!allToolsCarried) {
            return false;
        }
        boolean atLeastOneBatchCarried = true;
        int batches = Math.max(1, primaryStage.batches);
        for (Map.Entry<ItemKey, Integer> req : primaryStage.consumedInputs.entrySet()) {
            ItemKey k = req.getKey();
            int rawTotalNeed = req.getValue() != null ? req.getValue() : 0;
            if (k == null || rawTotalNeed <= 0 || k.isSmelteryFluid()) continue;
            int totalNeed = computeNetRequiredAmountAfterStandingTank(primaryStage, k, rawTotalNeed);
            if (totalNeed <= 0) continue;
            int minBatch = Math.min(totalNeed, Math.max(1, (rawTotalNeed + batches - 1) / batches));
            if (countMatching(inv, k) < minBatch) {
                atLeastOneBatchCarried = false;
                break;
            }
        }
        return FetchCapacityPolicy.canStreamPartialWaveToMachine(true, allToolsCarried, atLeastOneBatchCarried, true);
    }

    /** 严格校验玩家背包快照是否同时备齐待启动非流式工序 {@code stage} 的全部消耗原料与必需工具（FIX-035）。 */
    private boolean hasAllRequiredInputsAndToolsInInventory(Map<ItemKey, Integer> playerInv,
                                                            ProductionPlan.PlannedStage stage) {
        if (stage == null) return true;
        if (!hasAllRequiredInputsInInventory(playerInv, stage)) {
            return false;
        }
        for (ItemKey tool : stage.requiredTools) {
            if (tool != null && countMatching(playerInv, tool) < 1) {
                return false;
            }
        }
        return true;
    }

    /**
     * FIX-035：统计当目标箱子已无空槽（{@code knownFree == 0}）时，玩家背包中有多少格非保护可堆叠杂物
     * 能够完整合并进该箱子现有的未满组同类堆叠槽位，从而真实腾出玩家背包空槽。
     */
    private static int countMergeablePlayerSlotsIntoFullChest(Minecraft mc,
                                                              Map<ItemKey, Integer> chestStock,
                                                              Set<ItemKey> immediateKeep) {
        if (mc == null || mc.thePlayer == null || chestStock == null || chestStock.isEmpty()) {
            return 0;
        }
        Map<ItemKey, Integer> remainingPartialRoom = new LinkedHashMap<>();
        int mergeableSlots = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            int maxStack = st.getMaxStackSize();
            if (maxStack <= 1 || st.isItemStackDamageable() || st.hasTagCompound()) continue;
            if (com.gtnhrts.compat.UnifiedStorageBridge.isKeepUtilityItem(st)) continue;
            if (ItemKeyAdapter.isEmptyFluidContainer(st) || ItemKeyAdapter.getContainedFluid(st) != null) continue;
            boolean protectedImmediate = false;
            if (immediateKeep != null) {
                for (ItemKey k : immediateKeep) {
                    if (ItemKeyAdapter.stackMatches(st, k)) {
                        protectedImmediate = true;
                        break;
                    }
                }
            }
            if (protectedImmediate) continue;
            ItemKey stKey = ItemKeyAdapter.fromStack(st);
            if (stKey == null || stKey.isFluid() || stKey.isSmelteryFluid()) continue;
            Integer room = remainingPartialRoom.get(stKey);
            if (room == null) {
                int chestCnt = chestStock.getOrDefault(stKey, 0);
                room = StorageFullGuardPolicy.computePartialStackMergeRoom(chestCnt, maxStack);
                remainingPartialRoom.put(stKey, room);
            }
            if (room >= st.stackSize) {
                mergeableSlots++;
                remainingPartialRoom.put(stKey, room - st.stackSize);
            }
        }
        return mergeableSlots;
    }

    private static boolean fetchOnlyForCurrentStage(ItemKey key) {
        return key.isWaterOrConcreteBucket() || "water".equals(key.getFluidName())
                || "minecraft:bucket".equals(key.registryId)
                || "IguanaTweaksTConstruct:clayBucketFired".equals(key.registryId);
    }

    private int populatePiggybackPreFetch(Minecraft mc,
                                          BlockPos3 storagePos,
                                          Map<ItemKey, Integer> inv,
                                          Map<ItemKey, Integer> chestStock,
                                          int primaryStageIdx,
                                          Map<ItemKey, Integer> batchList,
                                          int extraSlotBudget) {
        if (chestStock == null || chestStock.isEmpty()) return extraSlotBudget;
        Map<ItemKey, Integer> nearReadyNeed = new LinkedHashMap<>();
        accumulateUpcomingDemand(nearReadyNeed, chestStock, primaryStageIdx, true);

        Map<ItemKey, Integer> futureNeed = new LinkedHashMap<>();
        accumulateUpcomingDemand(futureNeed, chestStock, primaryStageIdx, false);

        Map<ItemKey, Integer> sameKeyFutureNeed = new LinkedHashMap<>();
        accumulateUpcomingDemandForExistingKeys(sameKeyFutureNeed, batchList.keySet(), chestStock);

        // 阶段 A：合并已在取物清单中的物料的后续工序额外需求（固体上限 Math.min(256, actualUpcomingDemand)）
        for (Map.Entry<ItemKey, Integer> up : sameKeyFutureNeed.entrySet()) {
            ItemKey key = up.getKey();
            if (fetchOnlyForCurrentStage(key) || HotItemSafetyHelper.isHotKey(key)) continue;
            int availInChest = countMatching(chestStock, key);
            int alreadyHave = countMatching(inv, key);
            int alreadyPlanned = batchList.getOrDefault(key, 0);
            // FIX-034：顺路预取同样按箱内真实流体容器堆叠上限与单件容量计算槽位占用
            int[] spec = resolveStoredContainerSpec(mc, storagePos, chestStock, key);
            int maxStack = Math.max(1, spec[0]);
            int unit = key.isFluid() ? Math.max(1, spec[1]) : 1;
            int cappedTotal = ShoppingSweepPolicy.computePreFetchQuantity(
                    alreadyHave, alreadyPlanned, up.getValue(), availInChest, maxStack, key.isFluid(), unit, extraSlotBudget);
            if (cappedTotal > alreadyPlanned) {
                int slotsBefore = Math.max(1, ((alreadyPlanned + unit - 1) / unit + maxStack - 1) / maxStack);
                int slotsAfter = Math.max(1, ((cappedTotal + unit - 1) / unit + maxStack - 1) / maxStack);
                int extraSlots = Math.max(0, slotsAfter - slotsBefore);
                batchList.put(key, cappedTotal);
                extraSlotBudget = Math.max(0, extraSlotBudget - extraSlots);
            }
        }

        // 阶段 B1 + B2：顺带预取同一存储容器内的其他后续工序输入原料、工具以及空通用流体单元（UFC）
        if (extraSlotBudget > 0) {
            ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
            if (countMatching(chestStock, ufc) > 0 && anyUpcomingFluidStages()) {
                int haveUfc = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
                if (haveUfc < 16) {
                    nearReadyNeed.merge(ufc, 16 - haveUfc, Integer::sum);
                }
            }
            List<Map<ItemKey, Integer>> demandPasses = java.util.Arrays.asList(nearReadyNeed, futureNeed);
            for (Map<ItemKey, Integer> passMap : demandPasses) {
                for (Map.Entry<ItemKey, Integer> up : passMap.entrySet()) {
                    if (extraSlotBudget <= 0) break;
                    ItemKey key = up.getKey();
                    if (fetchOnlyForCurrentStage(key) || HotItemSafetyHelper.isHotKey(key)) continue;
                    int availInChest = countMatching(chestStock, key);
                    if (availInChest <= 0) continue;
                    int alreadyHave = countMatching(inv, key);
                    int alreadyPlanned = batchList.getOrDefault(key, 0);
                    // FIX-034：远期顺路预取按真实容器堆叠上限与单件容量折算槽位预算
                    int[] spec = resolveStoredContainerSpec(mc, storagePos, chestStock, key);
                    int maxStack = Math.max(1, spec[0]);
                    int unit = key.isFluid() ? Math.max(1, spec[1]) : 1;
                    int cappedTotal = ShoppingSweepPolicy.computePreFetchQuantity(
                            alreadyHave, alreadyPlanned, up.getValue(), availInChest, maxStack, key.isFluid(), unit, extraSlotBudget);
                    if (cappedTotal <= alreadyPlanned) continue;

                    int itemsBefore = alreadyPlanned > 0 ? (alreadyPlanned + unit - 1) / unit : 0;
                    int itemsAfter = (cappedTotal + unit - 1) / unit;
                    int slotsBefore = itemsBefore > 0 ? Math.max(1, (itemsBefore + maxStack - 1) / maxStack) : 0;
                    int slotsAfter = Math.max(1, (itemsAfter + maxStack - 1) / maxStack);
                    int extraSlotsNeeded = Math.max(0, slotsAfter - slotsBefore);
                    batchList.put(key, cappedTotal);
                    extraSlotBudget = Math.max(0, extraSlotBudget - extraSlotsNeeded);
                }
            }
        }
        return extraSlotBudget;
    }

    /**
     * 多箱串联扫货（Multi-Chest Chained Shopping Sweep）：
     * 在一次 {@link StorageFetchAction} 刚结束、尚未跑出 30+ 格前往机器房之前，
     * 检查玩家实时脚下 {@code feet} 周围 {@code 14} 格内（或零走位虚拟存储）是否还有其他未访问的可读存储容器
     * 存有剩余刚需缺口或后续工序输入/工具/UFC，在仓储区内一趟最多串联 {@value ShoppingSweepPolicy#MAX_SWEEP_STOPS} 站！
     */
    private StorageFetchAction tryCreateChainedSweepFetch(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return null;
        if (userPaused || furnaceSuspended || pauseNewDispatches) return null;
        int freeSlots = countFreeMainInvSlots(mc);
        boolean heatProtected = HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        boolean carryingUnprotectedHot = !heatProtected && !HotItemSafetyHelper.findAllHotItemsInInventory(mc).isEmpty();
        if (!ShoppingSweepPolicy.canContinueSweep(currentSweepStops, freeSlots, carryingUnprotectedHot)) {
            return null;
        }

        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<ItemKey, Integer> inv = collectUnreservedPlayerInventoryStock(mc);
        Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap = StationRegistry.get().getStorageContentsSnapshot();
        if (rawChestSnap.isEmpty()) return null;
        Map<ItemKey, Integer> globalSolidReserve = computeReservedSolidItemCounts();
        Map<BlockPos3, Map<ItemKey, Integer>> chestSnap = FluidContainerReservationPolicy
                .buildUnreservedPerStorageSnapshots(rawChestSnap, globalSolidReserve, exhaustedStoragesForKey);
        if (chestSnap.isEmpty()) return null;

        // 1. 收集 stickyFetchStageIdx（或任何已就绪待办工序）剩余的刚需物料缺口
        Map<ItemKey, Integer> mandatoryDeficits = new LinkedHashMap<>();
        int refStageIdx = stickyFetchStageIdx;
        if (refStageIdx >= 0 && refStageIdx < plan.stages.size()
                && !completedStages[refStageIdx]
                && !runningStages.containsKey(refStageIdx)
                && areDependenciesComplete(plan.stages.get(refStageIdx))) {
            ProductionPlan.PlannedStage current = plan.stages.get(refStageIdx);
            collectStageNonHotDeficits(mc, inv, current, mandatoryDeficits);
            if (current.recipe.isCraftingRecipe() && hasAllRequiredInputsAndToolsInInventory(inv, current)) return null;
        }
        if (mandatoryDeficits.isEmpty()) {
            for (int i = 0; i < plan.stages.size(); i++) {
                if (completedStages[i] || runningStages.containsKey(i) || activeSmelteryMelts.containsKey(i)) continue;
                ProductionPlan.PlannedStage s = plan.stages.get(i);
                if (!areDependenciesComplete(s)) continue;
                if (s.station != null && findFreeCompatibleStation(s, feet) == null) continue;
                collectStageNonHotDeficits(mc, inv, s, mandatoryDeficits);
                if (!mandatoryDeficits.isEmpty() && refStageIdx < 0) {
                    refStageIdx = i;
                }
            }
        }

        // 2. 汇总所有未完成工序的后续缺失物料键总量（输入原料 + 工具 + UFC）
        mandatoryDeficits.keySet().removeIf(ProductionJob::fetchOnlyForCurrentStage);
        Set<ItemKey> upcomingKeys = collectAllUpcomingMissingKeys(mc, inv);
        if (mandatoryDeficits.isEmpty() && upcomingKeys.isEmpty()) {
            return null;
        }

        // 3. 对 14m 内的所有未访问可读存储（及零走位虚拟存储）打分排序，依次尝试直至构建出非空预取批次
        Set<BlockPos3> triedInLoop = new HashSet<>(currentSweepVisitedChests);
        for (int attempt = 0; attempt < 4; attempt++) {
            List<StationRegistry.StorageSelector.FetchCandidate> candidates = new ArrayList<>();
            for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> entry : chestSnap.entrySet()) {
                BlockPos3 cPos = entry.getKey();
                Map<ItemKey, Integer> cStock = entry.getValue();
                if (cPos == null || cStock == null || cStock.isEmpty() || triedInLoop.contains(cPos)) continue;
                if (!ShoppingSweepPolicy.isWithinSweepRange(feet, cPos)) continue;

                int mandMatches = 0;
                boolean satisfiesAllMand = true;
                int availQty = 0;
                for (Map.Entry<ItemKey, Integer> req : mandatoryDeficits.entrySet()) {
                    int avail = countMatching(cStock, req.getKey());
                    if (avail > 0) {
                        mandMatches++;
                        availQty += Math.min(avail, Math.max(1, req.getValue()));
                        if (avail < req.getValue()) satisfiesAllMand = false;
                    }
                }
                int upMatches = 0;
                for (ItemKey uk : upcomingKeys) {
                    if (mandatoryDeficits.containsKey(uk)) continue;
                    int avail = countMatching(cStock, uk);
                    if (avail > 0) {
                        upMatches++;
                        availQty += Math.min(avail, 64);
                    }
                }
                if (mandMatches > 0 || upMatches > 0) {
                    candidates.add(new StationRegistry.StorageSelector.FetchCandidate(
                            cPos, mandMatches, upMatches, mandMatches > 0 && satisfiesAllMand, availQty));
                }
            }

            BlockPos3 nextChest = ShoppingSweepPolicy.selectNextSweepChest(
                    candidates, feet, triedInLoop, currentSweepStops, freeSlots, carryingUnprotectedHot);
            if (nextChest == null) return null;
            triedInLoop.add(nextChest);

            Map<ItemKey, Integer> chestStock = chestSnap.get(nextChest);
            if (chestStock == null || chestStock.isEmpty()) continue;

            Map<ItemKey, Integer> batchList = new LinkedHashMap<>();
            int estimatedUsedSlots = 0;
            for (Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
                if (e.getValue() <= 0 || HotItemSafetyHelper.isHotKey(e.getKey())) continue;
                ItemKey reqKey = e.getKey();
                int availInChest = countMatching(chestStock, reqKey);
                if (availInChest <= 0) continue;
                int rawTake = Math.min(e.getValue(), availInChest);
                // FIX-034：多箱连扫时按该箱真实容器堆叠上限与单件容量限制提取数量，确保不突破预留空槽底线
                int[] spec = resolveStoredContainerSpec(mc, nextChest, chestStock, reqKey);
                int maxStack = Math.max(1, spec[0]);
                int unit = reqKey.isFluid() ? Math.max(1, spec[1]) : 1;
                int availSweepSlots = Math.max(0, freeSlots - estimatedUsedSlots - MIN_FREE_SLOTS_AFTER_PREFETCH);
                if (availSweepSlots <= 0) continue;
                int take = Math.min(rawTake, availSweepSlots * maxStack * unit);
                if (take <= 0) continue;
                int items = (take + unit - 1) / unit;
                int slotsNeeded = Math.max(1, (items + maxStack - 1) / maxStack);
                if (freeSlots - (estimatedUsedSlots + slotsNeeded) < MIN_FREE_SLOTS_AFTER_PREFETCH) continue;
                batchList.put(reqKey, take);
                estimatedUsedSlots += slotsNeeded;
            }
            int extraSlotBudget = Math.max(0, freeSlots - MIN_FREE_SLOTS_AFTER_PREFETCH - estimatedUsedSlots);
            if (coversCurrentDeficits(batchList, mandatoryDeficits)) {
                populatePiggybackPreFetch(mc, nextChest, inv, chestStock, refStageIdx, batchList, extraSlotBudget);
            }

            if (!batchList.isEmpty()) {
                GtnhRtsMod.LOG.info("[ParallelJob] Chained storage sweep stop #{}/{} @{} (freeSlots={}, items={}): {}",
                        currentSweepStops + 1, ShoppingSweepPolicy.MAX_SWEEP_STOPS, nextChest, freeSlots, batchList.size(), batchList);
                currentSweepVisitedChests.addAll(triedInLoop);
                BlockPos3 hintAfterSweep = ShoppingSweepPolicy.selectNextSweepChest(
                        candidates, nextChest, triedInLoop, currentSweepStops + 1,
                        Math.max(0, freeSlots - estimatedUsedSlots), carryingUnprotectedHot);
                if (hintAfterSweep == null || WorldStation.isZeroWalkVirtualStorage(hintAfterSweep)) {
                    hintAfterSweep = resolvePostFetchTargetHint(refStageIdx, nextChest);
                }
                Map<ItemKey, Integer> localSweepReserve = FluidContainerReservationPolicy
                        .computeLocalChestSolidReservations(rawChestSnap, nextChest, globalSolidReserve);
                return new StorageFetchAction(nextChest, batchList, hintAfterSweep).forStage(refStageIdx)
                        .withReservedSolidItems(localSweepReserve);
            }
        }
        return null;
    }

    private static boolean coversCurrentDeficits(Map<ItemKey, Integer> pickup, Map<ItemKey, Integer> required) {
        for (Map.Entry<ItemKey, Integer> input : required.entrySet()) {
            if (pickup.getOrDefault(input.getKey(), 0) < input.getValue()) return false;
        }
        return true;
    }

    private void collectStageNonHotDeficits(Minecraft mc,
                                            Map<ItemKey, Integer> inv,
                                            ProductionPlan.PlannedStage stage,
                                            Map<ItemKey, Integer> deficitsOut) {
        boolean consumesUncoveredFluid = false;
        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            if (req.getKey() == null || req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
            int netReq = computeNetRequiredAmountAfterStandingTank(stage, req.getKey(), req.getValue());
            if (netReq <= 0) continue;
            if (req.getKey().isFluid()) {
                consumesUncoveredFluid = true;
            }
            if (HotItemSafetyHelper.isHotKey(req.getKey())) continue;
            int have = countMatching(inv, req.getKey());
            int need = netReq - have;
            if (need > deficitsOut.getOrDefault(req.getKey(), 0)) {
                deficitsOut.put(req.getKey(), need);
            }
        }
        for (ItemKey tool : stage.requiredTools) {
            if (tool == null || HotItemSafetyHelper.isHotKey(tool)) continue;
            if (countMatching(inv, tool) < 1) {
                deficitsOut.putIfAbsent(tool, 1);
            }
        }
        if (stage.recipe.producesFluid() || consumesUncoveredFluid) {
            // FIX-030 & FIX-059：多箱连扫汇总涉液工序缺口时同步计入副产物流体排液容器需求（若流体输入已由常备槽全额满足则不强求空单元）
            int byproductPerBatchMb = computeStageByproductFluidPerBatchMb(stage.recipe);
            long totalFluidMb = MachineProcessAction.OutputFluidWaitPolicy.computeRemainingStageOutputFluidMb(
                    stage.recipe.primaryOutput.isFluid(),
                    stage.expectedOutputCount,
                    0,
                    stage.batches,
                    byproductPerBatchMb);
            int wantCells = stage.recipe.producesFluid()
                    ? Math.max(2, Math.min(32, (int) ((totalFluidMb + 999L) / 1000L)))
                    : 2;
            boolean allowStandardCells = !consumesUncoveredFluid
                    && stage.recipe.producesFluid()
                    && isStageOutputFluidThousandMultiple(stage.recipe);
            boolean allowBuckets = allowStandardCells && canAnyBucketAcceptStageOutputFluids(stage.recipe);
            addEmptyFluidContainerDeficits(mc, deficitsOut, wantCells, allowStandardCells, allowBuckets);
        }
    }

    /** 计算配方单批次产出的所有副产物流体（{@code extraOutputs}）总毫桶数。 */
    private static int computeStageByproductFluidPerBatchMb(com.gtnhrts.recipe.RecipeStep recipe) {
        if (recipe == null || recipe.extraOutputs == null) return 0;
        int sum = 0;
        for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : recipe.extraOutputs) {
            if (ex != null && ex.item != null && ex.item.isFluid() && ex.count > 0) {
                sum += ex.count;
            }
        }
        return sum;
    }

    /** 判断配方产出的主流体与全部副产物流体单批产量是否均为 {@code 1000 mB} 的整数倍（决定能否使用标准空单元或空桶排液）。 */
    private static boolean isStageOutputFluidThousandMultiple(com.gtnhrts.recipe.RecipeStep recipe) {
        if (recipe == null) return false;
        if (recipe.primaryOutput != null && recipe.primaryOutput.isFluid()) {
            if (recipe.primaryOutputCount <= 0 || (recipe.primaryOutputCount % 1000 != 0)) {
                return false;
            }
        }
        if (recipe.extraOutputs != null) {
            for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : recipe.extraOutputs) {
                if (ex != null && ex.item != null && ex.item.isFluid() && ex.count > 0) {
                    if (ex.count % 1000 != 0) {
                        return false;
                    }
                }
            }
        }
        return recipe.producesFluid();
    }

    /** 统计所有可读仓储站点中当前已记录的指定物品 {@code wanted} 库存总数。 */
    private static int countTotalStoredInReadableStorages(ItemKey wanted) {
        if (wanted == null) return 0;
        int total = 0;
        for (BlockPos3 pos : StationRegistry.get().findStoragesContaining(wanted)) {
            total += Math.max(0, StationRegistry.get().getStoredCountIn(pos, wanted));
        }
        return total;
    }

    /**
     * 按“通用流体单元（UFC） -> 标准空单元（{@code IC2:itemCellEmpty}） -> 安全封顶限额内的铁桶/粘土桶”优先级分层补充空排液容器缺口（FIX-030）。
     */
    private static void addEmptyFluidContainerDeficits(Minecraft mc, Map<ItemKey, Integer> deficits,
                                                       int wantCells, boolean allowStandardCells,
                                                       boolean allowStandardBuckets) {
        int emptyPartial = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
        if (emptyPartial >= wantCells) {
            return;
        }
        int remainingNeed = wantCells - emptyPartial;
        ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
        int ufcInStorage = countTotalStoredInReadableStorages(ufc);
        if (ufcInStorage > 0) {
            int pullUfc = Math.min(remainingNeed, ufcInStorage);
            deficits.putIfAbsent(ufc, pullUfc);
            remainingNeed -= pullUfc;
            if (remainingNeed <= 0) {
                return;
            }
        }
        if (allowStandardCells) {
            ItemKey stdEmptyCell = ItemKey.of("IC2:itemCellEmpty", 0, "Empty Cell");
            int haveStdInInv = 0;
            if (mc != null && mc.thePlayer != null) {
                for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
                    if (st != null && st.stackSize > 0 && ItemKeyAdapter.stackMatches(st, stdEmptyCell)) {
                        haveStdInInv += st.stackSize;
                    }
                }
            }
            remainingNeed = Math.max(0, remainingNeed - haveStdInInv);
            if (remainingNeed <= 0) {
                return;
            }
            int stdInStorage = countTotalStoredInReadableStorages(stdEmptyCell);
            if (stdInStorage > 0) {
                int pullStd = Math.min(remainingNeed, stdInStorage);
                deficits.putIfAbsent(stdEmptyCell, pullStd);
                remainingNeed -= pullStd;
                if (remainingNeed <= 0) {
                    return;
                }
            }
        }
        if (!allowStandardBuckets) {
            return;
        }
        int freeSlots = countFreeMainInvSlots(mc);
        int emptyAny = FluidGuiHelper.countEmptyBucketOrFluidContainersInInventory(mc);
        if (emptyAny >= wantCells) {
            return;
        }
        int rawNeed = Math.min(remainingNeed, wantCells - emptyAny);
        int need = EmptyDrainContainerPolicy.computeSafeBucketDrainCap(rawNeed, freeSlots, true);
        if (need <= 0) {
            return;
        }
        ItemKey ironBucket = ItemKey.of("minecraft:bucket", 0, "Bucket");
        ItemKey clayBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket");
        if (!StationRegistry.get().findStoragesContaining(ironBucket).isEmpty()) {
            deficits.putIfAbsent(ironBucket, need);
        } else if (!StationRegistry.get().findStoragesContaining(clayBucket).isEmpty()) {
            deficits.putIfAbsent(clayBucket, need);
        }
    }

    /**
     * 汇总目标工序、所有并行运行中机器以及（可选）全部未完成工序所需的空排液容器保护键集合，保证取存保护严格对称（FIX-030）。
     */
    private Set<ItemKey> collectProtectedEmptyDrainContainerKeys(ProductionPlan.PlannedStage targetStage,
                                                                 boolean includeAllUpcomingStages) {
        boolean hasFluidWork = false;
        boolean allowStdCells = false;
        boolean allowBuckets = false;
        if (targetStage != null && (targetStage.recipe.producesFluid() || stageConsumesFluid(targetStage))) {
            hasFluidWork = true;
            if (targetStage.recipe.producesFluid() && isStageOutputFluidThousandMultiple(targetStage.recipe)) {
                allowStdCells = true;
                if (!stageConsumesFluid(targetStage) && canAnyBucketAcceptStageOutputFluids(targetStage.recipe)) {
                    allowBuckets = true;
                }
            }
        }
        for (ActiveMachineRun run : runningStages.values()) {
            if (run == null || run.stage == null) continue;
            if (run.stage.recipe.producesFluid() || stageConsumesFluid(run.stage)) {
                hasFluidWork = true;
                if (run.stage.recipe.producesFluid() && isStageOutputFluidThousandMultiple(run.stage.recipe)) {
                    allowStdCells = true;
                    if (!stageConsumesFluid(run.stage) && canAnyBucketAcceptStageOutputFluids(run.stage.recipe)) {
                        allowBuckets = true;
                    }
                }
            }
        }
        if (includeAllUpcomingStages) {
            for (int i = 0; i < plan.stages.size(); i++) {
                if (completedStages[i]) continue;
                ProductionPlan.PlannedStage ps = plan.stages.get(i);
                if (ps.recipe.producesFluid() || stageConsumesFluid(ps)) {
                    hasFluidWork = true;
                    if (ps.recipe.producesFluid() && isStageOutputFluidThousandMultiple(ps.recipe)) {
                        allowStdCells = true;
                        if (!stageConsumesFluid(ps) && canAnyBucketAcceptStageOutputFluids(ps.recipe)) {
                            allowBuckets = true;
                        }
                    }
                }
            }
        }
        return EmptyDrainContainerPolicy.computeProtectedDrainContainerKeys(
                hasFluidWork, ItemKeyAdapter.getUniversalFluidCellKey(), allowStdCells, allowBuckets);
    }

    /** 校验原版空铁桶或烧制粘土桶是否至少能合法盛装该配方产出的某一种整桶流体（排除水银、氟气等无桶装形态的 GT 化工流体）。 */
    private static boolean canAnyBucketAcceptStageOutputFluids(com.gtnhrts.recipe.RecipeStep recipe) {
        if (recipe == null) return false;
        ItemStack ironProbe = ItemKeyAdapter.toStack(ItemKey.of("minecraft:bucket", 0, "Bucket"));
        ItemStack clayProbe = ItemKeyAdapter.toStack(ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket"));
        if (ironProbe == null && clayProbe == null) {
            return false;
        }
        if (recipe.primaryOutput != null && recipe.primaryOutput.isFluid()) {
            if (canEitherBucketFillFluidName(ironProbe, clayProbe, recipe.primaryOutput.getFluidName())) {
                return true;
            }
        }
        if (recipe.extraOutputs != null) {
            for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : recipe.extraOutputs) {
                if (ex != null && ex.item != null && ex.item.isFluid() && ex.count >= 1000) {
                    if (canEitherBucketFillFluidName(ironProbe, clayProbe, ex.item.getFluidName())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 检测原版空铁桶或烧制粘土桶原型是否支持装填 {@code 1000 mB} 的指定注册名流体。 */
    private static boolean canEitherBucketFillFluidName(ItemStack ironProbe, ItemStack clayProbe, String fluidName) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        net.minecraftforge.fluids.Fluid fl = net.minecraftforge.fluids.FluidRegistry.getFluid(fluidName);
        if (fl == null) return false;
        net.minecraftforge.fluids.FluidStack fs = new net.minecraftforge.fluids.FluidStack(fl, 1000);
        return (ironProbe != null && FluidGuiHelper.canContainerAcceptFluid(ironProbe, fs))
                || (clayProbe != null && FluidGuiHelper.canContainerAcceptFluid(clayProbe, fs));
    }

    private void accumulateUpcomingDemandForExistingKeys(Map<ItemKey, Integer> out, Set<ItemKey> existingKeys,
                                                         Map<ItemKey, Integer> chestStock) {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getValue() <= 0) continue;
                int netReq = computeNetRequiredAmountAfterStandingTank(s, req.getKey(), req.getValue());
                if (netReq <= 0) continue;
                for (ItemKey ek : existingKeys) {
                    if (req.getKey().matches(ek) && countMatching(chestStock, ek) > 0) {
                        out.merge(ek, netReq, Integer::sum);
                        break;
                    }
                }
            }
        }
    }

    private void accumulateUpcomingDemand(Map<ItemKey, Integer> out, Map<ItemKey, Integer> chestStock,
                                          int primaryStageIdx, boolean readyOrRunningDepsOnly) {
        int stagesAdded = 0;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            boolean nearReady = true;
            for (int dep : s.dependsOn) {
                if (dep >= 0 && dep < completedStages.length
                        && !completedStages[dep] && !runningStages.containsKey(dep)) {
                    nearReady = false;
                    break;
                }
            }
            if (readyOrRunningDepsOnly != nearReady) continue;
            if (!readyOrRunningDepsOnly && stagesAdded >= 30) break;

            boolean matchedAny = false;
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
                int netReq = computeNetRequiredAmountAfterStandingTank(s, req.getKey(), req.getValue());
                if (netReq <= 0) continue;
                if (countMatching(chestStock, req.getKey()) > 0) {
                    out.merge(req.getKey(), netReq, Integer::sum);
                    matchedAny = true;
                }
            }
            for (ItemKey tool : s.requiredTools) {
                if (countMatching(chestStock, tool) > 0) {
                    out.putIfAbsent(tool, 1);
                    matchedAny = true;
                }
            }
            if (matchedAny && i != primaryStageIdx) {
                stagesAdded++;
            }
        }
    }

    private boolean anyUpcomingFluidStages() {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            if (ps.recipe.producesFluid() || stageConsumesFluid(ps)) return true;
        }
        return false;
    }

    private static int totalMapValues(Map<ItemKey, Integer> m) {
        int sum = 0;
        for (int v : m.values()) sum += v;
        return sum;
    }

    private Map<ItemKey, Integer> computeProtectedIngredients() {
        return computeProtectedIngredientsExcludingStage(-1);
    }

    /**
     * 汇总除指定执行中阶段 {@code excludeStageIdx} 外所有未完成阶段及最终目标仍需保留的原料与工具定额（FIX-040）：
     * 对已启动的运行中机器仅计入尚未装入机器的剩余待投固体/流体/催化剂，对最终固体目标扣除未完工阶段即将产出的份额。
     */
    private Map<ItemKey, Integer> computeProtectedIngredientsExcludingStage(int excludeStageIdx) {
        Map<ItemKey, Integer> reserved = new LinkedHashMap<>();
        if (plan.target != null && plan.targetCount > 0) {
            if (!plan.target.isFluid() && !plan.target.isSmelteryFluid()) {
                int remPlannedOut = 0;
                for (int i = 0; i < plan.stages.size(); i++) {
                    if (completedStages[i]) continue;
                    ProductionPlan.PlannedStage s = plan.stages.get(i);
                    ItemKey out = s.recipe.primaryOutput;
                    if (out != null && (out.matches(plan.target) || plan.target.matches(out))) {
                        ActiveMachineRun run = runningStages.get(i);
                        int alreadyCollected = run != null ? Math.max(0, run.collectedOutput) : 0;
                        remPlannedOut += Math.max(0, s.expectedOutputCount - alreadyCollected);
                    }
                }
                int targetHold = FluidContainerReservationPolicy.computeEffectiveTargetSolidReservation(
                        plan.targetCount, remPlannedOut);
                if (targetHold > 0) {
                    reserved.merge(plan.target, targetHold, Integer::sum);
                }
            } else {
                reserved.merge(plan.target, plan.targetCount, Integer::sum);
            }
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (i == excludeStageIdx || completedStages[i]) continue;
            ActiveMachineRun run = runningStages.get(i);
            if (run != null) {
                for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        reserved.merge(e.getKey(), e.getValue(), Integer::sum);
                    }
                }
                for (Map.Entry<ItemKey, Integer> e : run.remainingFluidsToLoad.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        reserved.merge(e.getKey(), e.getValue(), Integer::sum);
                    }
                }
                for (ItemKey cat : run.catalystsToLoad) {
                    if (cat != null) {
                        reserved.merge(cat, 1, Integer::sum);
                    }
                }
            } else {
                ProductionPlan.PlannedStage s = plan.stages.get(i);
                for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                        reserved.merge(e.getKey(), e.getValue(), Integer::sum);
                    }
                }
                for (ItemKey tool : s.requiredTools) {
                    if (tool != null) {
                        reserved.merge(tool, 1, Integer::sum);
                    }
                }
            }
        }
        return reserved;
    }

    /** 提取当前全作业范围内所有需从现有库存作为「实体固体物品」锁定的净预留映射表（不含虚拟流体键，FIX-037 / FIX-040）。 */
    private Map<ItemKey, Integer> computeReservedSolidItemCounts() {
        return computeNetSolidReservationsExcludingStage(-1);
    }

    /**
     * 计算除 {@code excludeStageIdx} 外所有未完成阶段及最终固体目标对现有实体库存的净固体锁定额度（FIX-037 / FIX-040）：
     * 扣除尚未完工的计划内阶段即将产出的未来固体产量，使已产出/已从初始库存分配的实体满流体单元受到 100% 保护，同时不虚锁尚未造出的在途单元。
     */
    private Map<ItemKey, Integer> computeNetSolidReservationsExcludingStage(int excludeStageIdx) {
        Map<ItemKey, Integer> consumedSolidDemand = new LinkedHashMap<>();
        Map<ItemKey, Integer> toolSolidHold = new LinkedHashMap<>();
        Map<ItemKey, Integer> futurePlannedSolidOutput = new LinkedHashMap<>();

        if (plan.target != null && plan.targetCount > 0
                && !plan.target.isFluid() && !plan.target.isSmelteryFluid()) {
            consumedSolidDemand.merge(plan.target, plan.targetCount, Integer::sum);
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            ActiveMachineRun run = runningStages.get(i);

            ItemKey out = s.recipe.primaryOutput;
            if (out != null && !out.isFluid() && !out.isSmelteryFluid()) {
                int alreadyCollected = run != null ? Math.max(0, run.collectedOutput) : 0;
                int remOut = Math.max(0, s.expectedOutputCount - alreadyCollected);
                if (remOut > 0) {
                    futurePlannedSolidOutput.merge(out, remOut, Integer::sum);
                }
            }
            if (run == null && s.recipe.outputChance >= 10000 && s.recipe.extraOutputs != null) {
                int safeBatches = Math.max(1, s.batches);
                for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                    if (ex != null && ex.item != null && ex.count > 0
                            && !ex.item.isFluid() && !ex.item.isSmelteryFluid()) {
                        futurePlannedSolidOutput.merge(ex.item, ex.count * safeBatches, Integer::sum);
                    }
                }
            }

            if (i == excludeStageIdx) continue;
            if (run != null) {
                for (Map.Entry<ItemKey, Integer> e : run.remainingItemsToLoad.entrySet()) {
                    ItemKey k = e.getKey();
                    int v = e.getValue() != null ? e.getValue() : 0;
                    if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                        consumedSolidDemand.merge(k, v, Integer::sum);
                    }
                }
                for (ItemKey cat : run.catalystsToLoad) {
                    if (cat != null && !cat.isFluid() && !cat.isSmelteryFluid()) {
                        toolSolidHold.merge(cat, 1, Integer::sum);
                    }
                }
            } else {
                for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
                    ItemKey k = e.getKey();
                    int v = e.getValue() != null ? e.getValue() : 0;
                    if (k != null && v > 0 && !k.isFluid() && !k.isSmelteryFluid()) {
                        consumedSolidDemand.merge(k, v, Integer::sum);
                    }
                }
                for (ItemKey tool : s.requiredTools) {
                    if (tool != null && !tool.isFluid() && !tool.isSmelteryFluid()) {
                        toolSolidHold.merge(tool, 1, Integer::sum);
                    }
                }
            }
        }
        return FluidContainerReservationPolicy.computeNetExistingSolidReservations(
                consumedSolidDemand, futurePlannedSolidOutput, toolSolidHold);
    }

    /**
     * 计算扣除周边可读存储箱中已安全在库的匹配实体物品存量后，玩家随身背包内自身仍必须锁定的最低净实体预留定额（FIX-044）：
     * <ul>
     *   <li>当基地存储箱内已留存足额的实体满流体单元（如 64 个氧单元 >= 62 个实体预留）时，玩家为工业高炉取出的 12 个多余氧单元在随身背包中的锁定额为 0，可自由倾倒；</li>
     *   <li>当实体预留单元正由前道工序刚造入玩家背包、存储箱内尚无兜底存量（如 FIX-040 中的 3 个水单元）时，随身背包全额锁定这 3 个水单元，严防被旁路流体工序误倒。</li>
     * </ul>
     */
    private Map<ItemKey, Integer> computePlayerInventorySolidReservationsExcludingStage(int excludeStageIdx) {
        Map<ItemKey, Integer> globalRes = computeNetSolidReservationsExcludingStage(excludeStageIdx);
        if (globalRes.isEmpty()) {
            return globalRes;
        }
        Map<BlockPos3, Map<ItemKey, Integer>> rawChestSnap = StationRegistry.get().getStorageContentsSnapshot();
        Map<ItemKey, Integer> allChestSolid = FluidContainerReservationPolicy
                .collectAllOtherStoragesSolidStock(rawChestSnap, null);
        return FluidContainerReservationPolicy
                .computeLocalSolidReservationsAfterElsewhereStock(globalRes, allChestSolid);
    }

    /**
     * 采集玩家背包实时库存快照，并从虚拟 {@code fluid:<name>} 总量中精确剔除当前必须由玩家随身背包承担锁定的实体满流体单元/水桶（FIX-040 / FIX-044），
     * 既防止前道随身实体水单元被误算为自由流体，又允许在存储箱已留足实体定额时正常识别刚取出的多余流体单元。
     */
    private Map<ItemKey, Integer> collectUnreservedPlayerInventoryStock(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return new LinkedHashMap<>();
        Map<ItemKey, Integer> inv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> remSolidReserve = computePlayerInventorySolidReservationsExcludingStage(-1);
        if (!remSolidReserve.isEmpty() && mc.thePlayer.inventory != null) {
            for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
                if (st == null || st.stackSize <= 0) continue;
                if (com.gtnhrts.baritone.world.ToolSet1710.isUnusableForCrafting(st)) continue;
                net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
                if (fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
                ItemKey key = ItemKeyAdapter.fromStack(st);
                int locked = FluidContainerReservationPolicy.consumeMatchingReservation(remSolidReserve, key, st.stackSize);
                if (locked > 0) {
                    FluidContainerReservationPolicy.deductVirtualFluidMb(
                            inv, fs.getFluid().getName(), (long) locked * (long) fs.amount);
                }
            }
        }
        return inv;
    }

    /**
     * 采集「玩家背包 + 周边存储容器」全局可用库存快照，并从虚拟 {@code fluid:<name>} 中扣除实体预留满流体容器对应的毫桶数（FIX-040）。
     */
    private Map<ItemKey, Integer> collectUnreservedAvailableStock(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return new LinkedHashMap<>();
        Map<ItemKey, Integer> rawTotal = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        Map<ItemKey, Integer> remSolidReserve = computeReservedSolidItemCounts();
        if (remSolidReserve.isEmpty()) return rawTotal;
        Map<ItemKey, Integer> out = new LinkedHashMap<>(rawTotal);
        for (Map.Entry<ItemKey, Integer> e : rawTotal.entrySet()) {
            ItemKey k = e.getKey();
            int cnt = e.getValue() != null ? e.getValue() : 0;
            if (k == null || cnt <= 0 || k.isFluid() || k.isSmelteryFluid()) continue;
            int locked = FluidContainerReservationPolicy.consumeMatchingReservation(remSolidReserve, k, cnt);
            if (locked <= 0) continue;
            String fn = null;
            int perMb = 1000;
            ItemStack probe = ItemKeyAdapter.toStack(k);
            if (probe != null) {
                net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(probe);
                if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                    fn = fs.getFluid().getName();
                    perMb = fs.amount;
                }
            }
            if (fn == null || fn.isEmpty()) {
                fn = FluidContainerReservationPolicy.resolveHeadlessContainedFluidName(k);
            }
            if (fn != null && !fn.isEmpty()) {
                FluidContainerReservationPolicy.deductVirtualFluidMb(out, fn, (long) locked * (long) perMb);
            }
        }
        return out;
    }

    /** 查找基地已注册工作站中距离玩家脚下 {@code feet} 最近的流体垃圾桶站点。 */
    private static WorldStation findNearestFluidTrash(BlockPos3 feet) {
        List<WorldStation> trashes = StationRegistry.get().getStationsOfType(StationType.FLUID_TRASH);
        if (trashes.isEmpty()) return null;
        WorldStation trash = trashes.get(0);
        double bestDist = feet != null ? trash.pos.distSq(feet) : 0.0D;
        for (int i = 1; i < trashes.size(); i++) {
            double d = feet != null ? trashes.get(i).pos.distSq(feet) : 0.0D;
            if (d < bestDist) {
                bestDist = d;
                trash = trashes.get(i);
            }
        }
        return trash;
    }

    /** 检查玩家主背包中是否持有装有指定流体（{@code fluidNameLower}）的可部分装填流体单元（如 UFC）。 */
    private static boolean hasPartialFluidCellInInvFor(Minecraft mc, String fluidNameLower) {
        if (mc == null || mc.thePlayer == null || fluidNameLower == null) return false;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0
                    || ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                    || !ItemKeyAdapter.isPartialFluidContainer(st)) {
                continue;
            }
            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs != null && fs.getFluid() != null && fs.amount > 0
                    && fluidNameLower.equalsIgnoreCase(fs.getFluid().getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 当空通用流体单元（UFC）低于 16 个且基地内存在流体垃圾桶时，
     * 查找装有无用副产物流体（剩余规划需求为 0，如氢气/水银/氟气）的满 UFC，
     * 必要时从箱子取出（空单元紧缺 {@code < 8} 时单件即触发，低血量自动跳过无防护伤害源）并倾倒进流体垃圾桶排空回笼空 UFC！
     */
    private IExecutionStep createUnneededFluidRecycleStep(Minecraft mc, BlockPos3 feet) {
        WorldStation trash = findNearestFluidTrash(feet);
        if (trash == null) return null;

        int totalEmptyUfc = countTotalEmptyUniversalCells(mc);
        int minRecycleBatch = totalEmptyUfc < 8 ? 1 : 4;
        boolean criticalHealth = mc.thePlayer != null && mc.thePlayer.getHealth() <= 6.0F;
        boolean heatProtected = mc.thePlayer != null && HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        boolean frostProtected = mc.thePlayer != null && HotItemSafetyHelper.isPlayerFrostProtected(mc.thePlayer);
        Map<ItemKey, Integer> protectedMap = computeProtectedIngredients();

        // 1. 优先检查玩家自身背包中是否已有装有无用副产物流体的满 UFC
        Map<String, Integer> invUnneededCounts = new LinkedHashMap<>();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0
                    || ItemKeyAdapter.isDedicatedFluidComponentStack(st)
                    || !ItemKeyAdapter.isPartialFluidContainer(st)) {
                continue;
            }
            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
            String fn = fs.getFluid().getName().toLowerCase(java.util.Locale.ROOT);
            if (!undisposableFluids.contains(fn) && isUnneededDisposableByproduct(fn, protectedMap)) {
                invUnneededCounts.merge(fn, st.stackSize, Integer::sum);
            }
        }
        for (Map.Entry<String, Integer> e : invUnneededCounts.entrySet()) {
            if (e.getValue() >= minRecycleBatch) {
                return new FluidDisposeAction(trash, e.getKey());
            }
        }

        // 2. 否则在箱子中查找装有无用副产物流体的满 UFC（低血量绝不主动提取真实伤害流体以防与 AntiScald 冲突！）
        if (countFreeMainInvSlots(mc) < 2) return null;
        BlockPos3 bestRecyclePos = null;
        ItemKey bestRecycleKey = null;
        String bestRecycleFluid = null;
        int bestRecycleCount = 0;
        double bestRecycleScore = Double.MAX_VALUE;
        for (Map.Entry<BlockPos3, Map<ItemKey, Integer>> ce : StationRegistry.get().getStorageContentsSnapshot().entrySet()) {
            double score = com.gtnhrts.execution.actions.ChestIndexAction.Routing.travelScore(feet, ce.getKey());
            if (score >= bestRecycleScore) continue;
            for (Map.Entry<ItemKey, Integer> ie : ce.getValue().entrySet()) {
                // 空 UFC 紧缺时放宽单次回收起步门槛，并在玩家低血量且缺乏对应隔热/防冻保护时跳过危险流体单元（FIX-020）
                if (ie.getValue() < minRecycleBatch) continue;
                ItemKey k = ie.getKey();
                if (ItemKeyAdapter.isDedicatedFluidComponentKey(k.registryId, k.meta, 1000)) continue;
                int idx = k.registryId.indexOf("#fluid=");
                if (idx <= 0) continue;
                String fn = k.registryId.substring(idx + "#fluid=".length()).toLowerCase(java.util.Locale.ROOT);
                if (criticalHealth && HotItemSafetyHelper.isHotKey(k)) {
                    boolean prot = HotItemSafetyHelper.isCryogenicKey(k) ? frostProtected : heatProtected;
                    if (!prot) continue;
                }
                if (!undisposableFluids.contains(fn) && isUnneededDisposableByproduct(fn, protectedMap)) {
                    bestRecycleScore = score;
                    bestRecyclePos = ce.getKey();
                    bestRecycleKey = k;
                    bestRecycleFluid = fn;
                    bestRecycleCount = Math.min(32, ie.getValue());
                    break;
                }
            }
        }
        if (bestRecyclePos != null && bestRecycleKey != null) {
            Map<ItemKey, Integer> toFetch = Collections.singletonMap(bestRecycleKey, bestRecycleCount);
            GtnhRtsMod.LOG.info("[ParallelJob] Fetching {}x unneeded {} cell(s) from nearest chest@{} to recycle at Fluid Trash Can",
                    bestRecycleCount, bestRecycleFluid, bestRecyclePos);
            return new StorageFetchAction(bestRecyclePos, toFetch, trash.pos);
        }
        return null;
    }

    private static boolean isUnneededDisposableByproduct(String fluidName, Map<ItemKey, Integer> protectedMap) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        if ("water".equalsIgnoreCase(fluidName) || "oil".equalsIgnoreCase(fluidName)) return false;
        ItemKey fk = ItemKey.fluid(fluidName, fluidName);
        return countMatching(protectedMap, fk) <= 0;
    }

    private static int countMatching(Map<ItemKey, Integer> map, ItemKey pattern) {
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey().matches(pattern)) sum += e.getValue();
        }
        return sum;
    }

    /**
     * 可无头测试的纯 Java 停滞工序友好诊断信息格式化器
     * （将底层的 {@code NO_FREE_STATION} / {@code MISS_IN} 调试标记转换为易读的本地化提示文本）。
     */
    public static String formatFriendlyStallMessage(String targetDisplayName,
                                                    String stationDisplayName,
                                                    List<String> missingInputs,
                                                    List<String> missingTools,
                                                    List<String> lockedTools,
                                                    boolean noFreeStation,
                                                    boolean underpowered) {
        List<String> parts = new ArrayList<>();
        String itemSep = RtsI18n.zhEn("、", ", ");
        if (missingInputs != null && !missingInputs.isEmpty()) {
            parts.add(RtsI18n.zhEn("缺少材料 ", "Missing materials: ") + String.join(itemSep, missingInputs));
        }
        if (missingTools != null && !missingTools.isEmpty()) {
            parts.add(RtsI18n.zhEn("缺少工具/模具 ", "Missing tools/molds: ") + String.join(itemSep, missingTools));
        }
        if (lockedTools != null && !lockedTools.isEmpty()) {
            parts.add(RtsI18n.zhEn("工具/模具占用中 ", "Tools/molds busy: ") + String.join(itemSep, lockedTools));
        }
        if (underpowered) {
            String st = (stationDisplayName != null && !stationDisplayName.isEmpty())
                    ? stationDisplayName : RtsI18n.zhEn("机器", "Machine");
            parts.add(RtsI18n.zhEn("蒸汽或电力供应不足（" + st + "）", "Insufficient steam or power (" + st + ")"));
        } else if (noFreeStation) {
            String st = (stationDisplayName != null && !stationDisplayName.isEmpty())
                    ? stationDisplayName : RtsI18n.zhEn("工作站", "Station");
            parts.add(RtsI18n.zhEn("无可用机器/工作站（" + st + "）", "No available machine/station (" + st + ")"));
        }
        if (parts.isEmpty()) {
            return RtsI18n.zhEn("调度受阻：前置工序尚未就绪或所需机器不可用",
                    "Dispatch stalled: upstream stage not ready or required machine unavailable");
        }
        String stageName = (targetDisplayName != null && !targetDisplayName.isEmpty())
                ? targetDisplayName : RtsI18n.zhEn("当前工序", "Current Stage");
        return RtsI18n.zhEn(
                "调度受阻（工序「" + stageName + "」）：" + String.join("；", parts),
                "Dispatch stalled (stage '" + stageName + "'): " + String.join("; ", parts));
    }

    private void diagnoseAndFailIdleStall(Minecraft mc) {
        Map<ItemKey, Integer> totalAvail = collectUnreservedAvailableStock(mc);
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        com.gtnhrts.world.GtMachineInspector.PowerBudget powerBudget = StationRegistry.get().getLastPowerBudget();
        String friendlyFirst = null;
        int logged = 0;
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            if (!areDependenciesComplete(s)) continue;
            StringBuilder diag = new StringBuilder();
            diag.append(s).append(" -> ");

            List<String> missingIn = new ArrayList<>();
            List<String> missingTools = new ArrayList<>();
            List<String> lockedTools = new ArrayList<>();
            String smelteryConflictDetail = null;
            boolean noFree = false;
            boolean underpowered = false;

            // FIX-018 & FIX-032：专项诊断匠魂冶炼炉固体炉格满载与残留反应性冲突流体导致的投炉阻塞原因
            if (s.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT && s.station != null && mc.theWorld != null) {
                BlockPos3 targetSm = SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(plan, s);
                BlockPos3 smPos = targetSm != null ? targetSm : s.station.pos;
                TileEntity smTe = mc.theWorld.getTileEntity(smPos.x, smPos.y, smPos.z);
                int cap = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryBlockCapacity(smTe);
                int meltingNow = countCurrentlyMeltingItemsOn(smPos);
                if (meltingNow >= cap) {
                    diag.append("SMELTERY_SLOTS_FULL(").append(meltingNow).append("/").append(cap).append(") ");
                    smelteryConflictDetail = RtsI18n.zhEn(
                            "冶炼炉炉格已满（" + meltingNow + "/" + cap + "）",
                            "Smeltery solid slots full (" + meltingNow + "/" + cap + ")");
                }
                String sFluid = s.recipe.primaryOutput != null ? s.recipe.primaryOutput.getSmelteryFluidName() : null;
                String sAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, s);
                Set<String> curSmFluids = new HashSet<>();
                for (net.minecraftforge.fluids.FluidStack fs : com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFluids(smTe)) {
                    if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                        curSmFluids.add(fs.getFluid().getName().toLowerCase(java.util.Locale.ROOT));
                    }
                }
                String badAlloy = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.findReactingAlloyInSmeltery(
                        curSmFluids, sFluid, sAllowed);
                if (badAlloy != null) {
                    String conflictFl = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.findConflictingResidualFluidInSmeltery(
                            curSmFluids, sFluid, sAllowed);
                    diag.append("SMELTERY_REACTIVE_FLUID[conflict=").append(conflictFl)
                            .append(", with=").append(sFluid).append(" -> ").append(badAlloy).append("] ");
                    smelteryConflictDetail = RtsI18n.zhEn(
                            "冶炼炉残留冲突流体 " + conflictFl + "（会与 " + sFluid + " 意外反应生成 " + badAlloy + "）",
                            "Smeltery holds reactive residual fluid " + conflictFl
                                    + " (would react with " + sFluid + " into " + badAlloy + ")");
                }
            }

            WorldStation free = s.station != null ? findFreeCompatibleStation(s, feet) : null;
            if (s.station != null && free == null) {
                noFree = true;
                diag.append("NO_FREE_STATION(").append(s.station.displayName).append(") ");
            } else if (free != null && s.recipe.isMachineRecipe() && powerBudget != null) {
                int candSteamLt = com.gtnhrts.world.GtMachineInspector.estimateSteamDemandLt(free);
                int candTierEu = s.recipe.minTier > 0 ? (8 << (2 * Math.min(s.recipe.minTier, 6))) : 0;
                long candEuT = com.gtnhrts.world.GtMachineInspector.estimateElectricDemandEuT(free, candTierEu);
                if (!com.gtnhrts.world.GtMachineInspector.canDispatchWithinPowerBudget(
                        0, candSteamLt, powerBudget.activeSteamGenLt, powerBudget.ratedSteamGenLt,
                        0L, candEuT, powerBudget.ratedEuGenPerTick, powerBudget.totalStoredEu)
                        || free.isUnderpowered()) {
                    underpowered = true;
                    diag.append("UNDERPOWERED(").append(free.displayName).append(") ");
                }
            }
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                int netReq = computeNetRequiredAmountAfterStandingTank(s, req.getKey(), req.getValue());
                if (netReq <= 0) continue;
                int have = countMatching(totalAvail, req.getKey());
                if (have < netReq) {
                    String unit = req.getKey().isFluid() ? "L" : "";
                    missingIn.add(req.getKey().displayName + " (" + have + unit + "/" + netReq + unit + ")");
                    diag.append("MISS_IN[").append(req.getKey().displayName)
                            .append(" (").append(req.getKey().canonicalKey()).append("): have=")
                            .append(have).append("/need=").append(netReq).append("] ");
                }
            }
            for (ItemKey tool : s.requiredTools) {
                int have = countMatching(totalAvail, tool);
                if (have < 1) {
                    missingTools.add(tool.displayName);
                    diag.append("MISS_TOOL[").append(tool.displayName)
                            .append(" (").append(tool.canonicalKey()).append(")] ");
                } else if (isAnyToolLocked(Collections.singletonList(tool))) {
                    lockedTools.add(tool.displayName);
                    diag.append("LOCKED_TOOL[").append(tool.displayName).append("] ");
                }
            }
            GtnhRtsMod.LOG.error("[ParallelJob] IDLE STALL blocked stage: {}", diag);
            if (friendlyFirst == null) {
                String stName = s.station != null ? s.station.displayName : RtsI18n.machineName(s.recipe.machineId);
                // 若原料与工具均齐备而仅因冶炼炉炉格满载或残留反应性流体受阻，直接向玩家展示精确的冶炼炉冲突提示
                if (smelteryConflictDetail != null && missingIn.isEmpty() && missingTools.isEmpty()
                        && lockedTools.isEmpty() && !noFree && !underpowered) {
                    friendlyFirst = RtsI18n.zhEn(
                            "调度受阻（工序「" + s.recipe.primaryOutput.displayName + "」）：" + smelteryConflictDetail,
                            "Dispatch stalled (stage '" + s.recipe.primaryOutput.displayName + "'): " + smelteryConflictDetail);
                } else {
                    friendlyFirst = formatFriendlyStallMessage(
                            s.recipe.primaryOutput.displayName, stName,
                            missingIn, missingTools, lockedTools, noFree, underpowered);
                }
            }
            if (++logged >= 8) break;
        }
        failureReason = friendlyFirst != null
                ? friendlyFirst
                : formatFriendlyStallMessage(null, null, null, null, null, false, false);
        highlightedTarget = null;
        state = State.FAILED;
    }
}
