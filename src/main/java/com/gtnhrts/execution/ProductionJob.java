package com.gtnhrts.execution;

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
import com.gtnhrts.recipe.ProductionPlan;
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
    private final Map<Integer, ActiveMachineRun> runningStages = new LinkedHashMap<>();
    /** 当前正在匠魂冶炼炉槽内并行熔化中的异步多物品熔炼任务列表。 */
    private final Map<Integer, ActiveSmelteryMelt> activeSmelteryMelts = new LinkedHashMap<>();
    private final Set<BlockPos3> fullDepositChests = new HashSet<>();

    private static final class ActiveSmelteryMelt {
        final ProductionPlan.PlannedStage stage;
        final BlockPos3 smelteryPos;
        final String fluidName;
        final int expectedPerItemMb;
        int itemsLoadedTotal;
        int currentWaveItems;
        int fluidBeforeWave;
        int totalLiquidBeforeWave;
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
    private int consecutiveZeroFetchTicks;
    private int stickyFetchStageIdx = -1;
    private final Set<BlockPos3> currentSweepVisitedChests = new HashSet<>();
    private int currentSweepStops;
    private BlockPos3 openCraftingStationPos;
    private State state = State.RUNNING;
    private String failureReason = "";

    /**
     * 可无头测试的纯 Java 状态机：处理 Bug #15（熔炉后台挂起、烧制完成提醒与 F6 暂停/恢复切换）。
     */
    public static final class FurnaceSuspendPolicy {
        public static final int MIN_SUSPEND_REMAINING_TICKS = 60;
        public static final int IDLE_WAIT_CONFIRM_TICKS = 5;

        private FurnaceSuspendPolicy() {}

        public static boolean shouldAutoSuspendForFurnace(boolean hasActiveStep,
                                                          boolean hasRunningFurnaceOrSmelter,
                                                          long maxRemainingTicks,
                                                          int idleWaitTicks) {
            return !hasActiveStep && hasRunningFurnaceOrSmelter
                    && maxRemainingTicks >= MIN_SUSPEND_REMAINING_TICKS
                    && idleWaitTicks >= IDLE_WAIT_CONFIRM_TICKS;
        }

        public static boolean isCookingComplete(boolean hasAnyStillWorking) {
            return !hasAnyStillWorking;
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
            int safePlanned = Math.max(0, alreadyPlanned);
            int remainingDemand = Math.max(0, totalUpcomingDemand - Math.max(0, alreadyHave));
            int demandCap = isFluid
                    ? Math.min(16000, remainingDemand)
                    : Math.min(MAX_SOLID_PREFETCH_CAP, remainingDemand);
            int desired = Math.min(Math.max(0, availInChest), Math.max(safePlanned, demandCap));
            if (desired <= safePlanned) return safePlanned;

            int unit = isFluid ? 1000 : 1;
            int safeStack = isFluid ? 64 : Math.max(1, maxStackSize);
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
    }

    public static boolean shouldPromoteIncompleteInlineMachineRun(ActiveMachineRun run) {
        return run != null && !run.isComplete();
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
        return baseMin;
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
        if (activeStep != null) {
            activeStep.cancel(mc);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = false;
            activeStepIsCollect = false;
        }
        currentSweepVisitedChests.clear();
        currentSweepStops = 0;
        stickyFetchStageIdx = -1;
        closeOpenCraftingStationIfAny(mc);
        highlightedTarget = null;
        try {
            com.gtnhrts.baritone.BaritoneEngine.get().cancel();
        } catch (Throwable ignored) {}
    }

    /** 从 F6 用户手动暂停或熔炉烧制后台自动挂起状态恢复运行（Bug #15）。 */
    public void resumeFromPause() {
        userPaused = false;
        furnaceSuspended = false;
        furnaceReadyNotified = false;
        furnaceWaitIdleTicks = 0;
        consecutiveZeroFetchTicks = 0;
        currentSweepVisitedChests.clear();
        currentSweepStops = 0;
    }

    public ProductionJob(ProductionPlan plan) {
        this.plan = plan;
        this.completedStages = new boolean[plan.stages.size()];
        if (!plan.success) {
            this.state = State.FAILED;
            this.failureReason = plan.summary;
        } else if (plan.stages.isEmpty()) {
            this.state = State.COMPLETED;
        }
    }

    public ProductionPlan getPlan() {
        return plan;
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
            // Bug #15：处于用户暂停（F6）或等待熔炉烧制自动挂起期间，仅保留轻量级后台状态监控，
            // 绝不移动玩家、点击容器或锁定玩家视角！
            if (userPaused || furnaceSuspended) {
                monitorSuspendedFurnaces(mc);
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
                    // Bug #15：当仅剩慢速熔炉烧制需要等待时自动挂起，让玩家自由活动，
                    // 并在烧制完成时通知玩家按 [F6] 继续！
                    if (anyFurnaceOrSmelter && anyStillWorking && !anyFluidOutputStage) {
                        furnaceWaitIdleTicks++;
                        if (FurnaceSuspendPolicy.shouldAutoSuspendForFurnace(
                                false, true, maxRemainingTicks, furnaceWaitIdleTicks)) {
                            furnaceSuspended = true;
                            furnaceReadyNotified = false;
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
                    if (anyFluidOutputStage && !anyStillWorking && countTotalEmptyUniversalCells(mc) <= 0) {
                        idleFinishedRunningTicks++;
                        if (idleFinishedRunningTicks >= 300) {
                            closeOpenCraftingStationIfAny(mc);
                            failureReason = "Deadlocked with 0 empty fluid cells while " + runningStages.size()
                                    + " finished fluid stage(s) wait to drain (tip: add more Universal Fluid Cells or a Fluid Trash Can)";
                            GtnhRtsMod.LOG.error("[ParallelJob] ZERO-CELL DEADLOCK: {}", failureReason);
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
        if (st == IExecutionStep.Status.DONE) {
            onActiveStepDone(mc);
        } else if (st == IExecutionStep.Status.FAILED) {
            failureReason = activeStep.getFailureReason();
            GtnhRtsMod.LOG.error("[ParallelJob] Active step FAILED (stageIdx={}): {}", activeStepStageIdx, failureReason);
            activeStep.cancel(mc);
            closeOpenCraftingStationIfAny(mc);
            activeStep = null;
            activeStepStageIdx = -1;
            activeStepIsLoad = false;
            activeStepIsCollect = false;
            highlightedTarget = null;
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
            int expectedDelta = melt.currentWaveItems * melt.expectedPerItemMb;

            boolean fluidReached = curFluid >= melt.fluidBeforeWave + expectedDelta;
            boolean hasUnmelted = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.hasSmelteryUnmeltedItems(te);
            boolean anyFluidChanged = (curFluid != melt.fluidBeforeWave)
                    || (curTotal != melt.totalLiquidBeforeWave)
                    || smelteryFluidMapChanged(te, melt.fluidsSnapshotBefore);

            if (elapsed >= 15 && (fluidReached || (!hasUnmelted && anyFluidChanged))) {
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

    private static boolean smelteryFluidMapChanged(TileEntity te, Map<String, Integer> before) {
        Map<String, Integer> now = new LinkedHashMap<>();
        for (net.minecraftforge.fluids.FluidStack fs : com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFluids(te)) {
            if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                now.merge(fs.getFluid().getName().toLowerCase(java.util.Locale.ROOT), fs.amount, Integer::sum);
            }
        }
        return !now.equals(before);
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
            if (fetchDone.getChestPos() != null) {
                currentSweepVisitedChests.add(fetchDone.getChestPos());
            }
            if (fetchDone.getTotalFetchedCount() > 0) {
                fullDepositChests.remove(fetchDone.getChestPos());
                consecutiveZeroFetchTicks = 0;
            } else {
                consecutiveZeroFetchTicks++;
                if (consecutiveZeroFetchTicks >= 2) {
                    stickyFetchStageIdx = -1;
                }
            }
            // 多箱连扫：在横跨基地跑向机器房之前，立即串联顺路打开附近（<= 14m 或零走位虚拟存储）
            // 存有剩余必取缺口或后续工序输入/工具/通用流体单元（UFC）的可读箱子与抽屉！
            StorageFetchAction chainedSweep = tryCreateChainedSweepFetch(mc);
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
            if (dep.getDepositedCount() == 0) {
                // Bug #8：若因背包所有槽位均受保护（depositAttempts == 0）导致本次卸货转移了 0 个物品，
                // 立即暂停卸货流程，防止挨个循环打开基地里的所有箱子！
                if (dep.getDepositAttempts() == 0) {
                    lastDepositZeroTick = jobTick;
                    GtnhRtsMod.LOG.info("[ParallelJob] Deposit to chest@{} had 0 depositable non-protected items -> pausing deposits",
                            dep.getChestPos());
                } else if (StationRegistry.get().getKnownFreeSlots(dep.getChestPos()) == 0
                        || countFreeMainInvSlots(mc) < 10) {
                    fullDepositChests.add(dep.getChestPos());
                    GtnhRtsMod.LOG.info("[ParallelJob] Marking chest@{} full/read-only for deposits (attempts={})",
                            dep.getChestPos(), dep.getDepositAttempts());
                } else {
                    lastDepositZeroTick = jobTick;
                    GtnhRtsMod.LOG.info("[ParallelJob] Deposit to chest@{} moved 0 items -> pausing deposits for 5s", dep.getChestPos());
                }
            }
            return;
        }

        if (finished instanceof com.gtnhrts.execution.actions.TinkersSmelteryAction) {
            com.gtnhrts.execution.actions.TinkersSmelteryAction sm =
                    (com.gtnhrts.execution.actions.TinkersSmelteryAction) finished;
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
                    melt.totalLiquidBeforeWave = totalBefore;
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

    private void markStageCompleted(int idx) {
        runningStages.remove(idx);
        if (stickyFetchStageIdx == idx) {
            stickyFetchStageIdx = -1;
        }
        if (idx >= 0 && idx < completedStages.length && !completedStages[idx]) {
            completedStages[idx] = true;
            completedCount++;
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
                Map<ItemKey, Integer> avail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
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

    private ProductionPlan.PlannedStage findReadyInHandCraftForOpenStation(Minecraft mc, BlockPos3 feet) {
        if (openCraftingStationPos == null || HeadlessContainerHelper.getOpenServerContainer(mc) == null) {
            return null;
        }
        if (isStationOccupied(openCraftingStationPos)) {
            return null;
        }
        WorldStation openStation = StationRegistry.get().getStationAt(openCraftingStationPos);
        Map<ItemKey, Integer> playerInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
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
                return s;
            }
        }
        return null;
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
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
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
        int minFreeForCollect = computeMinFreeSlotsForCollect(
                estimateInputSlotsNeeded(mc, readyToCollect.getRemainingTopUpDeficits()),
                readyToCollect.catalystsLoaded.size());
        StorageDepositAction deposit = createStorageDepositIfNeeded(mc, s, readyToCollect.getRemainingTopUpDeficits(), minFreeForCollect);
        if (deposit != null) {
            if (collectPos != null && !WorldStation.isZeroWalkVirtualStorage(collectPos)) {
                deposit.withNextTargetHint(collectPos);
            }
            startStep(deposit, -1, false, false, deposit.getChestPos());
            return;
        }
        StorageFetchAction topUpFetch = createStorageFetchForCollect(mc, readyToCollect);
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
            MultiblockProcessAction mb = new MultiblockProcessAction(readyToCollect, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP);
            startStep(mb, s.stageIndex, false, true, mb.getCurrentHighlightPos());
        } else {
            Map<ItemKey, Integer> prot = computeProtectedIngredients();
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

        // 优先级 -2（防热锭 / 防烫伤与防冻伤紧急保护）：
        // 若玩家缺乏防护且当前背包内持有高温热锭（如热坎塔尔/热钛/热钨锭）
        // 或熔融/深冷流体单元（如熔融锡单元），立即将其装入就绪的真空冷冻机 /
        // 待补料运行机器 / 热锭消费机器，或紧急卸入安全箱子！
        if (!HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer)) {
            List<ItemKey> carriedHots = HotItemSafetyHelper.findAllHotItemsInInventory(mc);
            if (!carriedHots.isEmpty()) {
                for (ItemKey carriedHot : carriedHots) {
                    ActiveMachineRun hotTopUp = findRunningHotTopUpStage(carriedHot);
                    if (hotTopUp != null) {
                        GtnhRtsMod.LOG.info("[AntiScald] Immediately topping up hot {} into running {}",
                                carriedHot.displayName, hotTopUp.stage);
                        if (hotTopUp.isMultiblock()) {
                            MultiblockProcessAction mb = new MultiblockProcessAction(hotTopUp, MultiblockProcessAction.Mode.COLLECT_OR_TOPUP);
                            startStep(mb, hotTopUp.stage.stageIndex, false, true, mb.getCurrentHighlightPos());
                        } else {
                            Map<ItemKey, Integer> prot = computeProtectedIngredients();
                            MachineProcessAction mp = new MachineProcessAction(hotTopUp, MachineProcessAction.Mode.COLLECT_OR_TOPUP, false, prot)
                                    .withNextTargetHint(resolvePostCollectTargetHint(mc, hotTopUp));
                            startStep(mp, hotTopUp.stage.stageIndex, false, true, mp.getStation().pos);
                        }
                        return;
                    }
                }
                for (ItemKey carriedHot : carriedHots) {
                    ProductionPlan.PlannedStage hotConsumer = findReadyHotConsumerStage(mc, feet, carriedHot);
                    if (hotConsumer != null) {
                        GtnhRtsMod.LOG.info("[AntiScald] Immediately handing off hot {} to {}",
                                carriedHot.displayName, hotConsumer);
                        launchPendingStage(mc, hotConsumer, feet);
                        return;
                    }
                }
                ItemKey firstHot = carriedHots.get(0);
                StorageDepositAction emergencyStash = createHotItemOffloadStep(mc);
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

        // 优先级 -1：若 UFC 启动制作已完成，但空通用流体单元紧缺（< 16）且基地内存在流体垃圾桶，
        // 将 >=4 个装着无用副产物流体（剩余规划需求为 0，如氢气）的满单元排空回收为空 UFC！
        boolean ufcBootstrapDone = plan.fluidCellBootstrapStageIndex < 0
                || completedStages[plan.fluidCellBootstrapStageIndex];
        if (!pauseNewDispatches && ufcBootstrapDone && countTotalEmptyUniversalCells(mc) < 16) {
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
            Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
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
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        Map<ItemKey, Integer> playerInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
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

        // 首先加入主熔化工序
        ActiveSmelteryMelt existingPrimary = activeSmelteryMelts.get(primary.stageIndex);
        if (existingPrimary == null || !existingPrimary.waveMelting) {
            batchStages.add(primary);
            String pf = primary.recipe.primaryOutput.getSmelteryFluidName();
            String pAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, primary);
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
            if (cand.station == null || !smelteryPos.equals(cand.station.pos)) continue;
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
        int neededFetchSlots = estimateInputSlotsNeeded(mc, combinedNeed);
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
        for (ProductionPlan.PlannedStage s : batchStages) {
            ActiveSmelteryMelt ex = activeSmelteryMelts.get(s.stageIndex);
            int alreadyLoaded = ex != null ? ex.itemsLoadedTotal : 0;
            if (alreadyLoaded < s.batches) {
                String sAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, s);
                specs.add(new com.gtnhrts.execution.actions.TinkersSmelteryAction.MeltLoadSpec(s, alreadyLoaded, sAllowed));
            }
        }
        com.gtnhrts.execution.actions.TinkersSmelteryAction loader =
                com.gtnhrts.execution.actions.TinkersSmelteryAction.createParallelMeltLoader(primary, specs)
                        .withNextTargetHint(resolvePostStageTargetHint(mc, primary));
        startStep(loader, primary.stageIndex, true, false, smelteryPos);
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
            Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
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

    private void launchPendingStage(Minecraft mc, ProductionPlan.PlannedStage readyToStart, BlockPos3 feet) {
        if (readyToStart.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT
                && readyToStart.station != null) {
            launchParallelSmelteryMelts(mc, readyToStart, readyToStart.station.pos);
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

        int neededFetchSlots = estimateInputSlotsNeeded(mc, readyToStart.consumedInputs);
        int minFree = computeMinFreeSlotsForPendingStage(readyToStart, neededFetchSlots);
        StorageDepositAction deposit = createStorageDepositIfNeeded(mc, readyToStart, readyToStart.consumedInputs, minFree);
        if (deposit != null) {
            startStep(deposit, -1, false, false, deposit.getChestPos());
            return;
        }
        StorageFetchAction fetch = createStorageFetchIfNeeded(mc, readyToStart);
        if (fetch != null) {
            stickyFetchStageIdx = readyToStart.stageIndex;
            startStep(fetch, -1, false, false, fetch.getChestPos());
            return;
        }
        if (stickyFetchStageIdx == readyToStart.stageIndex) {
            stickyFetchStageIdx = -1;
        }

        BlockPos3 postStageHint = resolvePostStageTargetHint(mc, readyToStart);

        if (readyToStart.recipe.isTinkersRecipe()) {
            // Bug #9：只要仍有必需材料缺失，绝不白跑去打开部件加工台（Part Builder）或模具桌（Stencil Table）！
            Map<ItemKey, Integer> liveInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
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
        if (assigned == null) assigned = readyToStart.station;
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
        boolean exceedsSingleLoad = exceedsSingleblockLoadCapacity(readyToStart, assigned);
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
            if (isMultiblock) {
                MultiblockProcessAction mb = new MultiblockProcessAction(run, MultiblockProcessAction.Mode.LOAD_ONLY);
                startStep(mb, readyToStart.stageIndex, true, false, mb.getCurrentHighlightPos());
            } else {
                Map<ItemKey, Integer> prot = computeProtectedIngredients();
                MachineProcessAction mp = new MachineProcessAction(run, MachineProcessAction.Mode.LOAD_ONLY, true, prot)
                        .withNextTargetHint(postMachineHint);
                startStep(mp, readyToStart.stageIndex, true, false, mp.getStation().pos);
            }
        } else {
            ActiveMachineRun run = new ActiveMachineRun(readyToStart, assigned, jobTick);
            Map<ItemKey, Integer> prot = computeProtectedIngredients();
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
        Map<ItemKey, Integer> playerInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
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

    private boolean hasAllNonHotInputsInInventory(Map<ItemKey, Integer> playerInv, ProductionPlan.PlannedStage s) {
        if (s == null) return true;
        for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
            if (e.getKey() == null || e.getValue() <= 0 || e.getKey().isSmelteryFluid()) continue;
            if (HotItemSafetyHelper.isHotKey(e.getKey())) continue;
            if (countMatching(playerInv, e.getKey()) < e.getValue()) {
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
        Map<ItemKey, Integer> playerInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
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
                int have = countMatching(playerInv, k);
                if (have < e.getValue() && countMatching(totalAvail, k) > have) {
                    missingNonHot.put(k, e.getValue() - have);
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
        // 保护背包中每一件非高温物品，确保 StorageDepositAction 只把高温热锭卸进箱子！
        Set<ItemKey> keepAllNonHot = new HashSet<>();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && st.stackSize > 0 && !HotItemSafetyHelper.isHotItem(st)) {
                ItemKey k = ItemKeyAdapter.fromStack(st);
                if (k != null) keepAllNonHot.add(k);
            }
        }
        return new StorageDepositAction(bestChest, keepAllNonHot, 36);
    }

    private void monitorSuspendedFurnaces(Minecraft mc) {
        if (!furnaceSuspended || furnaceReadyNotified || runningStages.isEmpty()) return;
        // 每 10 tick（0.5 秒）轮询一次燃烧中的熔炉是否完成，全程不锁定玩家输入控制
        if ((jobTick % 10L) != 0L) return;
        boolean anyStillWorking = false;
        for (ActiveMachineRun r : runningStages.values()) {
            if (r == null) continue;
            if (r.isWorkingInWorld(mc) || r.isProductionLineRun()) {
                anyStillWorking = true;
                break;
            }
        }
        if (FurnaceSuspendPolicy.isCookingComplete(anyStillWorking)) {
            furnaceReadyNotified = true;
            String keyLbl = safeStopKeyLabel();
            String msg = RtsI18n.zhEn(
                    "熔炉/机器已烧制完成！按 [" + keyLbl + "] 继续收集并完成任务",
                    "Furnace/machine smelting complete! Press [" + keyLbl + "] to collect & finish");
            try {
                if (mc != null && mc.thePlayer != null) {
                    mc.thePlayer.playSound("random.orb", 0.55F, 1.25F);
                }
            } catch (Throwable ignored) {}
            com.gtnhrts.ui.island.MuoniumIslandBridge.publishNotice(
                    RtsI18n.zhEn("烧制完成", "Smelting Complete"),
                    RtsI18n.zhEn("按 [" + keyLbl + "] 继续任务", "Press [" + keyLbl + "] to resume"),
                    "ok");
            com.gtnhrts.ui.screen.Builder3DHud.postGlobalToast(msg);
            TaskManager.sendChat(net.minecraft.util.EnumChatFormatting.GREEN + "[GTNH-RTS] " + msg);
        }
    }

    private int estimateInputSlotsNeeded(Minecraft mc, Map<ItemKey, Integer> reqs) {
        if (reqs == null || reqs.isEmpty()) return 0;
        Map<ItemKey, Integer> inv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        int slots = 0;
        for (Map.Entry<ItemKey, Integer> e : reqs.entrySet()) {
            if (e.getKey().isSmelteryFluid()) continue;
            int deficit = e.getValue() - countMatching(inv, e.getKey());
            if (deficit <= 0) continue;
            int unit = e.getKey().isFluid() ? 1000 : 1;
            int items = (deficit + unit - 1) / unit;
            // Bug #8：必须使用物品真实的 maxStackSize（如装水陶桶为 1、空桶为 16、普通方块为 64）！
            int maxStack = e.getKey().isFluid() ? 64 : Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(e.getKey()));
            slots += Math.max(1, (items + maxStack - 1) / maxStack);
        }
        return slots;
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
        Map<ItemKey, Integer> liveInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        return canChainNextCraftOnOpenStation(plan, completedStages, runningStages.keySet(), current, liveInv);
    }

    private ActiveMachineRun pickBestReadyCollect(Minecraft mc, BlockPos3 feet) {
        boolean ufcPending = plan.fluidCellBootstrapStageIndex >= 0
                && !completedStages[plan.fluidCellBootstrapStageIndex];
        int totalEmptyUfc = countTotalEmptyUniversalCells(mc);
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
            // 若当前手上与仓储中一个空通用流体单元（UFC）都没有，暂不前往抽取流体产物
            // （但仍允许前往执行倾倒流体输入并释放空单元的补料访问！）
            if (producesFluid && !needsTopUp && (totalEmptyUfc <= 0 || (ufcPending && totalEmptyUfc < 2))) {
                continue;
            }
            boolean finished = run.isProductionLineRun() || !run.isWorkingInWorld(mc);
            double dist = computeCollectDistanceBlocks(run, feet);
            if (!Double.isFinite(dist)) dist = 0.0;
            boolean isBoot = isBootstrapStage(run.stage);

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
                    && freedStation.supportsMachine(s.recipe.machineId, s.recipe.minTier, s.recipe.requiredHeat, s.recipe.requiresCleanroom)) {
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

    private ProductionPlan.PlannedStage pickBestReadyPendingStage(Minecraft mc, BlockPos3 feet, boolean machinesOnly) {
        Map<ItemKey, Integer> playerInv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        int totalEmptyUfc = countTotalEmptyUniversalCells(mc);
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
                TileEntity smTe = mc.theWorld.getTileEntity(s.station.pos.x, s.station.pos.y, s.station.pos.z);
                int cap = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryBlockCapacity(smTe);
                if (countCurrentlyMeltingItemsOn(s.station.pos) >= cap) continue;
                String sFluid = s.recipe.primaryOutput.getSmelteryFluidName();
                String sAllowed = SmelteryMeltGuardPolicy.resolveAllowedAlloyForMelt(plan, completedStages, s);
                Set<String> curSmelteryFluids = new HashSet<>();
                for (net.minecraftforge.fluids.FluidStack fs : com.gtnhrts.compat.tinkers.TinkersRecipeBridge.getSmelteryFluids(smTe)) {
                    if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                        curSmelteryFluids.add(fs.getFluid().getName().toLowerCase(java.util.Locale.ROOT));
                    }
                }
                for (ActiveSmelteryMelt am : activeSmelteryMelts.values()) {
                    if (am.waveMelting && s.station.pos.equals(am.smelteryPos) && am.fluidName != null) {
                        curSmelteryFluids.add(am.fluidName.toLowerCase(java.util.Locale.ROOT));
                    }
                }
                if (com.gtnhrts.compat.tinkers.TinkersRecipeBridge.wouldFluidsReactInSmeltery(curSmelteryFluids, sFluid, sAllowed)
                        && hasOtherPendingSmelteryWorkOn(s.station.pos, s.stageIndex)) {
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
            if (score < bestScore) {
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
        int fluidIn = 0;
        for (ItemKey k : s.consumedInputs.keySet()) {
            if (k.isFluid()) fluidIn++;
        }
        int fluidOut;
        if (s.recipe.actualFluidOutputSlots >= 0) {
            fluidOut = s.recipe.actualFluidOutputSlots;
        } else {
            fluidOut = s.recipe.primaryOutput.isFluid() ? 1 : 0;
            for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
                if (ex.item.isFluid()) fluidOut++;
            }
        }
        int itemIn = s.consumedInputs.size() - fluidIn + s.requiredTools.size();
        int itemOut = (!s.recipe.primaryOutput.isFluid() ? 1 : 0);
        for (com.gtnhrts.recipe.RecipeStep.ItemAmount ex : s.recipe.extraOutputs) {
            if (!ex.item.isFluid()) itemOut++;
        }

        String wantTankFluid = MachineProcessAction.getActualOutputTankFluid(s.recipe);
        int maxCompatibleRank = s.station.getMachineSpeedRank();
        int topRankTotalCount = 0;
        List<WorldStation> allStations = StationRegistry.get().getStations();
        for (WorldStation stAll : allStations) {
            if (!stAll.supportsMachine(s.recipe.machineId, s.recipe.minTier, s.recipe.requiredHeat, s.recipe.requiresCleanroom)) continue;
            if (!stAll.supportsCircuit(s.recipe.requiredCircuit)) continue;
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
            if (isStationOccupied(cand.pos)) continue;
            if (!cand.supportsMachine(s.recipe.machineId, s.recipe.minTier, s.recipe.requiredHeat, s.recipe.requiresCleanroom)) {
                continue;
            }
            if (!cand.supportsCircuit(s.recipe.requiredCircuit)) continue;
            // 一旦基地内已有通电/蒸汽动力机器则淘汰原版熔炉；一旦同型最高等级机器达到 >=4 台则淘汰低等级旧机器！
            if (cand.getMachineSpeedRank() < minAllowedRank) continue;
            if (cand.type == StationType.GT_SINGLEBLOCK) {
                if (fluidIn > 1 || fluidOut > 1) continue;
            } else if (cand.type == StationType.GT_MULTIBLOCK) {
                if (fluidIn > cand.inputHatches.size() || fluidOut > cand.outputHatches.size()) continue;
                if (itemIn > 0 && cand.inputBuses.isEmpty()) continue;
                if (itemOut > 0 && cand.outputBuses.isEmpty()) continue;
            }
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

    private static boolean hasInputsPhysicallyAvailable(Map<ItemKey, Integer> totalAvail, ProductionPlan.PlannedStage s) {
        // 匠魂冶炼炉内的合金会在两种熔融金属进入炉缸的瞬间自动混合生成；
        // 一旦目标合金流体已存在于冶炼炉中，立即放行合金校验工序！
        if (s.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY
                && countMatching(totalAvail, s.recipe.primaryOutput) >= s.expectedOutputCount) {
            return true;
        }
        for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
            if (req.getValue() <= 0) continue;
            if (countMatching(totalAvail, req.getKey()) < req.getValue()) {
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
        currentSweepStops = 0;
        stickyFetchStageIdx = -1;
        highlightedTarget = null;
        if (state == State.RUNNING) {
            state = State.CANCELED;
        }
    }

    private StorageDepositAction createStorageDepositIfNeeded(Minecraft mc, ProductionPlan.PlannedStage stage,
                                                              Map<ItemKey, Integer> keepInputs, int minFreeSlots) {
        int freeSlots = countFreeMainInvSlots(mc);
        if (freeSlots >= minFreeSlots) return null;
        if (jobTick - lastDepositZeroTick < 100L) return null;

        List<WorldStation> storages = StationRegistry.get().getStationsOfType(StationType.STORAGE);
        if (storages.isEmpty()) return null;
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        Map<BlockPos3, Map<ItemKey, Integer>> snap = StationRegistry.get().getStorageContentsSnapshot();
        List<StationRegistry.StorageSelector.DepositCandidate> depositCandidates = new ArrayList<>();
        for (WorldStation s : storages) {
            if (WorldStation.isVirtualBackpackPos(s.pos)) continue;
            if (fullDepositChests.contains(s.pos)) continue;
            if (com.gtnhrts.lines.ProductionLineStore.get().isBlockedFromPublicDeposit(s.pos)) continue;
            boolean isWireless = StationRegistry.AE2_WIRELESS_POS.equals(s.pos);
            if (isWireless) {
                if (!snap.containsKey(s.pos)) continue;
            } else {
                // 常规背包满溢卸货时，跳过受限容器 / 单物品抽屉 / 样板专用容器 / AE2 ME 驱动器！
                TileEntity te = mc.theWorld.getTileEntity(s.pos.x, s.pos.y, s.pos.z);
                if (com.gtnhrts.compat.UnifiedStorageBridge.isRestrictedNonDepositTile(te)) {
                    continue;
                }
            }
            int knownFree = isWireless ? 9999 : StationRegistry.get().getKnownFreeSlots(s.pos);
            if (knownFree == 0) {
                fullDepositChests.add(s.pos);
                continue;
            }
            int estFree = knownFree > 0 ? knownFree : Math.max(1, 27 - (snap.containsKey(s.pos) ? snap.get(s.pos).size() : 0));
            depositCandidates.add(new StationRegistry.StorageSelector.DepositCandidate(s.pos, estFree));
        }
        int neededToFree = Math.max(4, minFreeSlots - freeSlots + 2);
        BlockPos3 bestChest = StationRegistry.StorageSelector.selectBestDeposit(depositCandidates, feet, neededToFree);
        if (bestChest == null) return null;

        // Batch Fix #41 + 最终目标保护：始终保护 plan.target 与当前工序输入/工具；
        // 且只要单靠卸载杂物/副产物就足以腾出所需槽位，就一并保护所有后续工序的输入原料！
        Set<ItemKey> immediateKeep = new HashSet<>();
        if (keepInputs != null) immediateKeep.addAll(keepInputs.keySet());
        if (stage != null) immediateKeep.addAll(stage.requiredTools);
        if (plan.target != null
                && (HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer)
                        || !HotItemSafetyHelper.isHotKey(plan.target))) {
            immediateKeep.add(plan.target);
        }

        Set<ItemKey> allUpcomingKeep = new HashSet<>(immediateKeep);
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> e : ps.consumedInputs.entrySet()) {
                if (e.getValue() > 0) allUpcomingKeep.add(e.getKey());
            }
            allUpcomingKeep.addAll(ps.requiredTools);
        }

        int junkSlots = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) continue;
            if (com.gtnhrts.compat.UnifiedStorageBridge.isKeepUtilityItem(st)) continue;
            if (ItemKeyAdapter.isEmptyFluidContainer(st) && ItemKeyAdapter.isPartialFluidContainer(st)) continue;
            boolean needed = false;
            for (ItemKey k : allUpcomingKeep) {
                if (ItemKeyAdapter.stackMatches(st, k)) {
                    needed = true;
                    break;
                }
            }
            if (!needed) junkSlots++;
        }

        BlockPos3 postDepositHint = stage != null ? resolvePostFetchTargetHint(stage.stageIndex, bestChest) : null;
        if (freeSlots + junkSlots >= minFreeSlots) {
            int targetFree = Math.min(28, Math.max(minFreeSlots + 2, freeSlots + junkSlots));
            return new StorageDepositAction(bestChest, allUpcomingKeep, targetFree, postDepositHint);
        }
        return new StorageDepositAction(bestChest, immediateKeep, Math.min(28, minFreeSlots + 2), postDepositHint);
    }

    private static int countFreeMainInvSlots(Minecraft mc) {
        int freeSlots = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0) freeSlots++;
        }
        return freeSlots;
    }

    private StorageFetchAction createStorageFetchForCollect(Minecraft mc, ActiveMachineRun run) {
        Map<ItemKey, Integer> inv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> req : run.getRemainingTopUpDeficits().entrySet()) {
            int have = countMatching(inv, req.getKey());
            if (have < req.getValue()) {
                deficits.put(req.getKey(), req.getValue() - have);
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
        if (run.stage.recipe.producesFluid() || needsResidualReclaimCell) {
            int emptyCells = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
            int remOut = Math.max(0, run.stage.expectedOutputCount - run.collectedOutput);
            int wantCells = run.stage.recipe.producesFluid()
                    ? Math.max(2, Math.min(24, (remOut + 999) / 1000 + 1))
                    : 2;
            if (emptyCells < wantCells) {
                ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
                if (!StationRegistry.get().findStoragesContaining(ufc).isEmpty()) {
                    deficits.putIfAbsent(ufc, wantCells - emptyCells);
                }
            }
        }
        if (run.stage.station != null && run.stage.station.type == StationType.VANILLA_FURNACE
                && !run.isWorkingInWorld(mc)) {
            int remItems = run.stage.expectedOutputCount - run.collectedOutput;
            int remBatches = remItems <= 0 ? 0 : 1 + (remItems - 1) / run.stage.recipe.primaryOutputCount;
            addVanillaFurnaceFuelDeficits(mc, deficits, run.assignedStation, remBatches, run.stage.recipe.durationTicks);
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
        Map<ItemKey, Integer> inv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> deficits = new LinkedHashMap<>();

        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            if (req.getKey().isSmelteryFluid()) continue;
            int have = countMatching(inv, req.getKey());
            if (have < req.getValue()) {
                deficits.put(req.getKey(), req.getValue() - have);
            }
        }
        for (ItemKey tool : stage.requiredTools) {
            if (countMatching(inv, tool) < 1) {
                deficits.putIfAbsent(tool, 1);
            }
        }

        // 若工序产出或消耗流体，确保玩家随身携带空流体容器（用于抽取流体产物及清理残留流体槽）
        boolean consumesFluid = false;
        for (ItemKey k : stage.consumedInputs.keySet()) {
            if (k.isFluid()) {
                consumesFluid = true;
                break;
            }
        }
        if (stage.recipe.producesFluid() || consumesFluid) {
            int emptyCells = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
            int wantCells = stage.recipe.producesFluid()
                    ? Math.max(2, Math.min(20, (stage.expectedOutputCount + 999) / 1000))
                    : 2;
            if (emptyCells < wantCells) {
                ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
                if (!StationRegistry.get().findStoragesContaining(ufc).isEmpty()) {
                    deficits.putIfAbsent(ufc, wantCells - emptyCells);
                }
            }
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
            addVanillaFurnaceFuelDeficits(mc, deficits, stage.station, stage.batches, stage.recipe.durationTicks);
        }

        return buildBatchFetchFromDeficits(mc, inv, deficits, stage.stageIndex);
    }

    private void addVanillaFurnaceFuelDeficits(Minecraft mc, Map<ItemKey, Integer> deficits,
                                               WorldStation furnaceStation, int remainingSmelts, int ticksPerBatch) {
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
                remainingSmelts, ticksPerBatch, activeBurnTicks, loadedCount, loadedBurnPerItem);
        if (deficitBurn <= 0) {
            return;
        }
        Map<ItemKey, Integer> prot = computeProtectedIngredients();
        int carriedBurn = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0 || !TileEntityFurnace.isItemFuel(st)) continue;
            if (!MachineProcessAction.isSafeFurnaceFuelStack(st)) continue;
            int burn = TileEntityFurnace.getItemBurnTime(st);
            if (burn <= 0) continue;
            ItemKey k = ItemKeyAdapter.fromStack(st);
            int reserved = 0;
            if (k != null) {
                for (Map.Entry<ItemKey, Integer> e : prot.entrySet()) {
                    if (k.matches(e.getKey()) || e.getKey().matches(k)) {
                        reserved += e.getValue();
                    }
                }
            }
            int freeCount = Math.max(0, st.stackSize - reserved);
            carriedBurn += freeCount * burn;
        }
        int remBurn = Math.max(0, deficitBurn - carriedBurn);
        if (remBurn <= 0) {
            return;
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
        int[] fallbackBurn = new int[]{3200, 3200, 1600, 2400, 300, 300, 75};
        Map<ItemKey, Integer> invStock = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<ItemKey, Integer> storageStock = new LinkedHashMap<>();
        for (Map<ItemKey, Integer> chestMap : StationRegistry.get().getStorageContentsSnapshot().values()) {
            if (chestMap == null) continue;
            for (Map.Entry<ItemKey, Integer> ce : chestMap.entrySet()) {
                if (ce.getKey() != null && ce.getValue() != null && ce.getValue() > 0) {
                    storageStock.merge(ce.getKey(), ce.getValue(), Integer::sum);
                }
            }
        }
        for (int i = 0; i < candidates.length && remBurn > 0; i++) {
            ItemKey key = candidates[i];
            int stored = countMatching(storageStock, key);
            if (stored <= 0) continue;
            int reservedInv = 0;
            for (Map.Entry<ItemKey, Integer> e : prot.entrySet()) {
                if (key.matches(e.getKey()) || e.getKey().matches(key)) {
                    reservedInv += e.getValue();
                }
            }
            int availStored = Math.max(0, stored - Math.max(0, reservedInv - countMatching(invStock, key)));
            if (availStored <= 0) continue;
            int burnPer = fallbackBurn[i];
            ItemStack sample = ItemKeyAdapter.toStack(key);
            if (sample != null) {
                if (sample.getItemDamage() == ItemKey.WILDCARD_META) {
                    sample = new ItemStack(sample.getItem(), 1, 0);
                }
                int liveBurn = TileEntityFurnace.getItemBurnTime(sample);
                if (liveBurn > 0) burnPer = liveBurn;
            }
            int needCount = Math.min(availStored, (remBurn + burnPer - 1) / burnPer);
            if (needCount > 0) {
                deficits.merge(key, needCount, Integer::sum);
                remBurn = Math.max(0, remBurn - needCount * burnPer);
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
        if (mandatoryDeficits.isEmpty()) return null;

        // Batch Fix #44（零滞留防烫伤）：当玩家缺乏隔热防护时，绝不在同一趟取物中混取高温物品/熔融流体单元与普通物料——
        // 必须先把所有非高温物料全部拿齐，仅在最后一步紧挨着装机前再去提取高温物品！
        // （紧接上一行：确保高温物品出箱后零停留直奔机器）
        boolean heatProtected = HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer);
        mandatoryDeficits = HotItemSafetyHelper.filterDeferredHotDeficits(mandatoryDeficits, heatProtected);
        boolean fetchingHotFinalStep = !heatProtected && HotItemSafetyHelper.containsAnyHotKey(mandatoryDeficits);

        Map<BlockPos3, Map<ItemKey, Integer>> chestSnap = StationRegistry.get().getStorageContentsSnapshot();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);

        // 1. 相对于玩家实时脚下位置选择最近的存储容器（AE2 无线终端与随身背包视为距离 0），
        //    并在平局决胜时综合考量后续工序输入、必需工具与通用流体单元（UFC）覆盖数！
        Set<ItemKey> allUpcomingKeys = collectAllUpcomingMissingKeys(mc, inv);
        BlockPos3 chosenChest = StationRegistry.get().findBestStorageForBatch(
                mandatoryDeficits, allUpcomingKeys, feet, currentSweepVisitedChests);
        if (chosenChest == null && !currentSweepVisitedChests.isEmpty()) {
            chosenChest = StationRegistry.get().findBestStorageForBatch(
                    mandatoryDeficits, allUpcomingKeys, feet, Collections.emptySet());
        }
        if (chosenChest == null) return null;

        BlockPos3 postFetchHint = resolvePostFetchTargetHint(primaryStageIdx, chosenChest);
        Map<ItemKey, Integer> chestStock = chestSnap.get(chosenChest);
        if (chestStock == null || chestStock.isEmpty()) {
            return new StorageFetchAction(chosenChest, mandatoryDeficits, postFetchHint);
        }

        // 2. 以 chosenChest 中现存的当前工序刚需缺口为起点，构建单趟取物清单
        Map<ItemKey, Integer> batchList = new LinkedHashMap<>();
        int freeSlots = countFreeMainInvSlots(mc);
        int estimatedUsedSlots = 0;
        for (Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
            if (e.getValue() <= 0) continue;
            int availInChest = countMatching(chestStock, e.getKey());
            if (availInChest <= 0) continue;
            int take = Math.min(e.getValue(), availInChest);
            batchList.put(e.getKey(), take);
            int unit = e.getKey().isFluid() ? 1000 : 1;
            int items = (take + unit - 1) / unit;
            int maxStack = e.getKey().isFluid() ? 64 : Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(e.getKey()));
            estimatedUsedSlots += Math.max(1, (items + maxStack - 1) / maxStack);
        }
        if (batchList.isEmpty()) {
            return new StorageFetchAction(chosenChest, mandatoryDeficits, postFetchHint);
        }

        // 3. 从同一个箱子 / AE2 / 背包执行多物品智能批量预取（固体上限提升至 Math.min(256, demand)）：
        //    （若当前是最后一步提取高温危险物品，则跳过顺带预取，确保携带高温物品直奔真空冷冻机/目标机器！）
        if (fetchingHotFinalStep) {
            return new StorageFetchAction(chosenChest, batchList, postFetchHint);
        }
        ProductionPlan.PlannedStage primaryStage = (primaryStageIdx >= 0 && primaryStageIdx < plan.stages.size())
                ? plan.stages.get(primaryStageIdx)
                : null;
        int minFreeAfterFetch = Math.max(
                MIN_FREE_SLOTS_AFTER_PREFETCH,
                computeMinFreeSlotsForPendingStage(primaryStage, 0));
        int extraSlotBudget = Math.max(0, freeSlots - minFreeAfterFetch - estimatedUsedSlots);
        populatePiggybackPreFetch(mc, inv, chestStock, primaryStageIdx, batchList, extraSlotBudget);

        if (batchList.size() > mandatoryDeficits.size()
                || totalMapValues(batchList) > totalMapValues(mandatoryDeficits)) {
            GtnhRtsMod.LOG.info("[ParallelJob] Single-trip chest batch pre-fetch @{} (freeSlots={}, items={}): {}",
                    chosenChest, freeSlots, batchList.size(), batchList);
        }
        return new StorageFetchAction(chosenChest, batchList, postFetchHint);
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
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage ps = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> r : ps.consumedInputs.entrySet()) {
                if (r.getValue() > 0 && !r.getKey().isSmelteryFluid()
                        && !HotItemSafetyHelper.isHotKey(r.getKey())
                        && countMatching(inv, r.getKey()) < r.getValue()) {
                    allUpcomingKeys.add(r.getKey());
                }
            }
            for (ItemKey tool : ps.requiredTools) {
                if (tool != null && !HotItemSafetyHelper.isHotKey(tool) && countMatching(inv, tool) < 1) {
                    allUpcomingKeys.add(tool);
                }
            }
        }
        if (anyUpcomingFluidStages() && FluidGuiHelper.countEmptyFluidContainersInInventory(mc) < 16) {
            allUpcomingKeys.add(ItemKeyAdapter.getUniversalFluidCellKey());
        }
        return allUpcomingKeys;
    }

    private int populatePiggybackPreFetch(Minecraft mc,
                                          Map<ItemKey, Integer> inv,
                                          Map<ItemKey, Integer> chestStock,
                                          int primaryStageIdx,
                                          Map<ItemKey, Integer> batchList,
                                          int extraSlotBudget) {
        Map<ItemKey, Integer> nearReadyNeed = new LinkedHashMap<>();
        accumulateUpcomingDemand(nearReadyNeed, chestStock, primaryStageIdx, true);

        Map<ItemKey, Integer> futureNeed = new LinkedHashMap<>();
        accumulateUpcomingDemand(futureNeed, chestStock, primaryStageIdx, false);

        Map<ItemKey, Integer> sameKeyFutureNeed = new LinkedHashMap<>();
        accumulateUpcomingDemandForExistingKeys(sameKeyFutureNeed, batchList.keySet(), chestStock);

        // 阶段 A：合并已在取物清单中的物料的后续工序额外需求（固体上限 Math.min(256, actualUpcomingDemand)）
        for (Map.Entry<ItemKey, Integer> up : sameKeyFutureNeed.entrySet()) {
            ItemKey key = up.getKey();
            if (HotItemSafetyHelper.isHotKey(key)) continue;
            int availInChest = countMatching(chestStock, key);
            int alreadyHave = countMatching(inv, key);
            int alreadyPlanned = batchList.getOrDefault(key, 0);
            int maxStack = key.isFluid() ? 64 : Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(key));
            int cappedTotal = ShoppingSweepPolicy.computePreFetchQuantity(
                    alreadyHave, alreadyPlanned, up.getValue(), availInChest, maxStack, key.isFluid(), extraSlotBudget);
            if (cappedTotal > alreadyPlanned) {
                int unit = key.isFluid() ? 1000 : 1;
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
                    if (HotItemSafetyHelper.isHotKey(key)) continue;
                    int availInChest = countMatching(chestStock, key);
                    if (availInChest <= 0) continue;
                    int alreadyHave = countMatching(inv, key);
                    int alreadyPlanned = batchList.getOrDefault(key, 0);
                    int maxStack = key.isFluid() ? 64 : Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(key));
                    int cappedTotal = ShoppingSweepPolicy.computePreFetchQuantity(
                            alreadyHave, alreadyPlanned, up.getValue(), availInChest, maxStack, key.isFluid(), extraSlotBudget);
                    if (cappedTotal <= alreadyPlanned) continue;

                    int unit = key.isFluid() ? 1000 : 1;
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
        Map<ItemKey, Integer> inv = StationRegistry.get().collectPlayerInventoryStock(mc.thePlayer);
        Map<BlockPos3, Map<ItemKey, Integer>> chestSnap = StationRegistry.get().getStorageContentsSnapshot();
        if (chestSnap.isEmpty()) return null;

        // 1. 收集 stickyFetchStageIdx（或任何已就绪待办工序）剩余的刚需物料缺口
        Map<ItemKey, Integer> mandatoryDeficits = new LinkedHashMap<>();
        int refStageIdx = stickyFetchStageIdx;
        if (refStageIdx >= 0 && refStageIdx < plan.stages.size()
                && !completedStages[refStageIdx]
                && !runningStages.containsKey(refStageIdx)
                && areDependenciesComplete(plan.stages.get(refStageIdx))) {
            collectStageNonHotDeficits(mc, inv, plan.stages.get(refStageIdx), mandatoryDeficits);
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
                int availInChest = countMatching(chestStock, e.getKey());
                if (availInChest <= 0) continue;
                int take = Math.min(e.getValue(), availInChest);
                int unit = e.getKey().isFluid() ? 1000 : 1;
                int items = (take + unit - 1) / unit;
                int maxStack = e.getKey().isFluid() ? 64 : Math.max(1, com.gtnhrts.recipe.ProductionPlanner.estimateMaxStackSize(e.getKey()));
                int slotsNeeded = Math.max(1, (items + maxStack - 1) / maxStack);
                if (freeSlots - (estimatedUsedSlots + slotsNeeded) < MIN_FREE_SLOTS_AFTER_PREFETCH) continue;
                batchList.put(e.getKey(), take);
                estimatedUsedSlots += slotsNeeded;
            }
            int extraSlotBudget = Math.max(0, freeSlots - MIN_FREE_SLOTS_AFTER_PREFETCH - estimatedUsedSlots);
            populatePiggybackPreFetch(mc, inv, chestStock, refStageIdx, batchList, extraSlotBudget);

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
                return new StorageFetchAction(nextChest, batchList, hintAfterSweep);
            }
        }
        return null;
    }

    private void collectStageNonHotDeficits(Minecraft mc,
                                            Map<ItemKey, Integer> inv,
                                            ProductionPlan.PlannedStage stage,
                                            Map<ItemKey, Integer> deficitsOut) {
        for (Map.Entry<ItemKey, Integer> req : stage.consumedInputs.entrySet()) {
            if (req.getKey() == null || req.getValue() <= 0 || req.getKey().isSmelteryFluid()) continue;
            if (HotItemSafetyHelper.isHotKey(req.getKey())) continue;
            int have = countMatching(inv, req.getKey());
            int need = req.getValue() - have;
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
        if (stage.recipe.producesFluid() || stageConsumesFluid(stage)) {
            int emptyCells = FluidGuiHelper.countEmptyFluidContainersInInventory(mc);
            int wantCells = stage.recipe.producesFluid()
                    ? Math.max(2, Math.min(20, (stage.expectedOutputCount + 999) / 1000))
                    : 2;
            if (emptyCells < wantCells) {
                ItemKey ufc = ItemKeyAdapter.getUniversalFluidCellKey();
                if (!StationRegistry.get().findStoragesContaining(ufc).isEmpty()) {
                    deficitsOut.putIfAbsent(ufc, wantCells - emptyCells);
                }
            }
        }
    }

    private void accumulateUpcomingDemandForExistingKeys(Map<ItemKey, Integer> out, Set<ItemKey> existingKeys,
                                                         Map<ItemKey, Integer> chestStock) {
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i] || runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                if (req.getValue() <= 0) continue;
                for (ItemKey ek : existingKeys) {
                    if (req.getKey().matches(ek) && countMatching(chestStock, ek) > 0) {
                        out.merge(ek, req.getValue(), Integer::sum);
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
                if (countMatching(chestStock, req.getKey()) > 0) {
                    out.merge(req.getKey(), req.getValue(), Integer::sum);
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
        Map<ItemKey, Integer> reserved = new LinkedHashMap<>();
        if (plan.target != null && plan.targetCount > 0) {
            reserved.merge(plan.target, plan.targetCount, Integer::sum);
        }
        for (int i = 0; i < plan.stages.size(); i++) {
            if (completedStages[i]) continue;
            ProductionPlan.PlannedStage s = plan.stages.get(i);
            for (Map.Entry<ItemKey, Integer> e : s.consumedInputs.entrySet()) {
                reserved.merge(e.getKey(), e.getValue(), Integer::sum);
            }
            for (ItemKey tool : s.requiredTools) {
                reserved.merge(tool, 1, Integer::sum);
            }
        }
        return reserved;
    }

    /**
     * 当空通用流体单元（UFC）低于 16 个且基地内存在流体垃圾桶时，
     * 查找装有无用副产物流体（剩余规划需求为 0，如氢气）的满 UFC，
     * 必要时从箱子取出并倾倒进流体垃圾桶排空，从而回笼空 UFC！
     */
    private IExecutionStep createUnneededFluidRecycleStep(Minecraft mc, BlockPos3 feet) {
        List<WorldStation> trashes = StationRegistry.get().getStationsOfType(StationType.FLUID_TRASH);
        if (trashes.isEmpty()) return null;
        WorldStation trash = trashes.get(0);
        double bestDist = trash.pos.distSq(feet);
        for (int i = 1; i < trashes.size(); i++) {
            double d = trashes.get(i).pos.distSq(feet);
            if (d < bestDist) {
                bestDist = d;
                trash = trashes.get(i);
            }
        }

        Map<ItemKey, Integer> protectedMap = computeProtectedIngredients();

        // 1. 优先检查玩家自身背包中是否已有 >= 4 个装有无用副产物流体的满 UFC
        Map<String, Integer> invUnneededCounts = new LinkedHashMap<>();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st == null || st.stackSize <= 0 || !ItemKeyAdapter.isPartialFluidContainer(st)) continue;
            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(st);
            if (fs == null || fs.getFluid() == null || fs.amount <= 0) continue;
            String fn = fs.getFluid().getName().toLowerCase();
            if (!undisposableFluids.contains(fn) && isUnneededDisposableByproduct(fn, protectedMap)) {
                invUnneededCounts.merge(fn, st.stackSize, Integer::sum);
            }
        }
        for (Map.Entry<String, Integer> e : invUnneededCounts.entrySet()) {
            if (e.getValue() >= 4) {
                return new FluidDisposeAction(trash, e.getKey());
            }
        }

        // 2. 否则在箱子中查找 >= 4 个装有无用副产物流体的满 UFC（严格优先选取距玩家实时脚下最近的箱子！）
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
                if (ie.getValue() < 4) continue;
                ItemKey k = ie.getKey();
                int idx = k.registryId.indexOf("#fluid=");
                if (idx <= 0) continue;
                String fn = k.registryId.substring(idx + "#fluid=".length()).toLowerCase();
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
        Map<ItemKey, Integer> totalAvail = StationRegistry.get().collectAvailableStock(mc.thePlayer);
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
            boolean noFree = false;
            boolean underpowered = false;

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
                int have = countMatching(totalAvail, req.getKey());
                if (have < req.getValue()) {
                    String unit = req.getKey().isFluid() ? "L" : "";
                    missingIn.add(req.getKey().displayName + " (" + have + unit + "/" + req.getValue() + unit + ")");
                    diag.append("MISS_IN[").append(req.getKey().displayName)
                            .append(" (").append(req.getKey().canonicalKey()).append("): have=")
                            .append(have).append("/need=").append(req.getValue()).append("] ");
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
                friendlyFirst = formatFriendlyStallMessage(
                        s.recipe.primaryOutput.displayName, stName,
                        missingIn, missingTools, lockedTools, noFree, underpowered);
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
