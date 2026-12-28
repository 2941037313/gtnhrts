package com.gtnhrts.production.scheduling;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 调度器（{@link IJobScheduler}）输出的唯一标准派工意图契约。
 *
 * <p>总共收敛为 7 种确定性“标准工单”，不含任何执行动作实例、容器句柄或网络发包逻辑。
 * 外层执行协调器收到工单后：
 * <ol>
 *   <li>将 {@link #trace()} 交给 {@code ProductionRecorder} 记录；</li>
 *   <li>按工单类型装配对应的 {@code IExecutionStep} 交由交互与导航底座执行。</li>
 * </ol>
 */
public sealed interface DispatchIntent {

    DecisionTrace trace();

    enum VisitMode {
        /** 初次装填启动空闲机器。 */
        LOAD,
        /** 运行中或停火机器补充下一波原料/燃料/流体。 */
        REFILL,
        /** 输出槽即将塞满（如蒸汽单方块 64 上限），提前掏空避免机器堵死停工。 */
        PRE_EMPTY,
        /** 机器完工（或到点核验）收取产物并视情况释放站点。 */
        COLLECT
    }

    enum DepositMode {
        /** 常规背包空格不足腾槽。 */
        OVERFLOW,
        /** 高温/低温危险物品紧急归仓。 */
        THERMAL_SAFETY,
        /** 多余流体桶或固体余料专项归仓。 */
        SURPLUS_RETURN
    }

    /** 款式 1：前往指定仓储容器取货（天然支持跨多道工序合批取料、整单拿齐熔炉燃料、以及闲时提前备料）。 */
    record FetchSupplies(
            BlockPos3 storagePos,
            Map<ItemKey, Integer> itemsToTake,
            int primaryStageIndex,
            boolean prepareAhead,
            BlockPos3 nextTargetHint,
            DecisionTrace trace
    ) implements DispatchIntent {
        public FetchSupplies {
            Objects.requireNonNull(storagePos, "storagePos");
            itemsToTake = itemsToTake == null || itemsToTake.isEmpty()
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(itemsToTake));
            Objects.requireNonNull(trace, "trace");
        }
    }

    /** 款式 2：前往某台机器执行投料、续料、防满槽预掏空或完工收货。 */
    record VisitMachine(
            int stageIndex,
            WorldStation machine,
            VisitMode mode,
            BlockPos3 nextTargetHint,
            DecisionTrace trace
    ) implements DispatchIntent {
        public VisitMachine {
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(trace, "trace");
        }
    }

    /** 款式 3：执行工作台 / AE2 合成终端 / 玩家背包 2x2 合成工序。 */
    record CraftStage(
            int stageIndex,
            WorldStation station,
            boolean reuseOpenWindow,
            BlockPos3 nextTargetHint,
            DecisionTrace trace
    ) implements DispatchIntent {
        public CraftStage {
            Objects.requireNonNull(trace, "trace");
        }
    }

    /** 款式 4：前往箱子卸货腾出背包空格（或紧急卸下烫手物品）。 */
    record DepositBag(
            BlockPos3 storagePos,
            Set<ItemKey> keepItems,
            int targetFreeSlots,
            DepositMode mode,
            DecisionTrace trace
    ) implements DispatchIntent {
        public DepositBag {
            Objects.requireNonNull(storagePos, "storagePos");
            keepItems = keepItems == null || keepItems.isEmpty()
                    ? Set.of()
                    : Collections.unmodifiableSet(new LinkedHashSet<>(keepItems));
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(trace, "trace");
        }
    }

    /** 款式 5：空通用流体单元不足时，前往储罐或液体销毁器回笼空单元。 */
    record RecycleCells(
            BlockPos3 targetPos,
            String fluidName,
            DecisionTrace trace
    ) implements DispatchIntent {
        public RecycleCells {
            fluidName = fluidName == null ? "" : fluidName;
            Objects.requireNonNull(trace, "trace");
        }
    }

    /** 款式 6：所有机器都在加工、且下游可提前准备的静态物料已备妥 -> 等待至下次唤醒 Tick（可选候命站位）。 */
    record WaitIdle(
            long wakeUpJobTick,
            BlockPos3 standbyPos,
            String waitReason,
            DecisionTrace trace
    ) implements DispatchIntent {
        public WaitIdle {
            waitReason = waitReason == null ? "" : waitReason;
            Objects.requireNonNull(trace, "trace");
        }
    }

    /** 款式 7：确认死锁或关键工作站不可用 -> 明确报错终止。 */
    record AbortBlocked(
            String failureReason,
            DecisionTrace trace
    ) implements DispatchIntent {
        public AbortBlocked {
            failureReason = failureReason == null ? "" : failureReason;
            Objects.requireNonNull(trace, "trace");
        }
    }
}
