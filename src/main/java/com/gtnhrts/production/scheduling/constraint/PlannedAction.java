package com.gtnhrts.production.scheduling.constraint;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.scheduling.DecisionTrace;
import com.gtnhrts.production.scheduling.DispatchIntent;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 约束状态空间规划器使用的 5 种统一原子动作契约（纯 Java 零副作用）。
 *
 * <p>规划搜索出的任意合法动作都可以无损翻译为标准 {@link DispatchIntent} 交给执行层落地。
 */
public sealed interface PlannedAction {

    int stageIndex();

    String ruleTag();

    DispatchIntent toDispatchIntent(BlockPos3 nextTargetHint, DecisionTrace trace);

    /** 动作 1：前往指定箱子取货（天然覆盖单工序缺料、同箱顺手拼单以及闲时提前备下游静态料）。 */
    record FetchFromChest(
            BlockPos3 chestPos,
            Map<ItemKey, Integer> itemsToTake,
            int primaryStageIndex,
            boolean prepareAhead
    ) implements PlannedAction {
        public FetchFromChest {
            Objects.requireNonNull(chestPos, "chestPos");
            itemsToTake = itemsToTake == null || itemsToTake.isEmpty()
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(itemsToTake));
        }

        @Override
        public int stageIndex() {
            return primaryStageIndex;
        }

        @Override
        public String ruleTag() {
            return prepareAhead ? "CONSTRAINT_PREPARE_AHEAD" : "CONSTRAINT_FETCH";
        }

        @Override
        public DispatchIntent toDispatchIntent(BlockPos3 nextTargetHint, DecisionTrace trace) {
            return new DispatchIntent.FetchSupplies(
                    chestPos, itemsToTake, primaryStageIndex, prepareAhead, nextTargetHint, trace);
        }
    }

    /** 动作 2：向空闲工作站投料启动加工工序。 */
    record LoadMachine(
            int stageIndex,
            WorldStation station
    ) implements PlannedAction {
        @Override
        public String ruleTag() {
            return "CONSTRAINT_LOAD";
        }

        @Override
        public DispatchIntent toDispatchIntent(BlockPos3 nextTargetHint, DecisionTrace trace) {
            return new DispatchIntent.VisitMachine(
                    stageIndex, station, DispatchIntent.VisitMode.LOAD, nextTargetHint, trace);
        }
    }

    /** 动作 3：前往运行中机器执行完工收货、续料或 64 格满槽预掏空。 */
    record CollectMachine(
            int stageIndex,
            WorldStation station,
            boolean preEmpty,
            boolean refill,
            boolean releaseOutput
    ) implements PlannedAction {
        @Override
        public String ruleTag() {
            if (preEmpty) return "PRE_EMPTY_OUTPUT";
            if (releaseOutput) return "RELEASE_OUTPUT";
            return refill ? "CONSTRAINT_REFILL" : "CONSTRAINT_COLLECT";
        }

        @Override
        public DispatchIntent toDispatchIntent(BlockPos3 nextTargetHint, DecisionTrace trace) {
            DispatchIntent.VisitMode mode = preEmpty
                    ? DispatchIntent.VisitMode.PRE_EMPTY
                    : (refill ? DispatchIntent.VisitMode.REFILL : DispatchIntent.VisitMode.COLLECT);
            return new DispatchIntent.VisitMachine(stageIndex, station, mode, nextTargetHint, trace);
        }
    }

    /** 动作 4：在工作台 / 背包 2x2 执行即时合成工序。 */
    record CraftAtStation(
            int stageIndex,
            WorldStation station,
            boolean reuseOpenGrid
    ) implements PlannedAction {
        @Override
        public String ruleTag() {
            return reuseOpenGrid ? "REUSE_OPEN_GRID" : "CONSTRAINT_CRAFT";
        }

        @Override
        public DispatchIntent toDispatchIntent(BlockPos3 nextTargetHint, DecisionTrace trace) {
            return new DispatchIntent.CraftStage(stageIndex, station, reuseOpenGrid, nextTargetHint, trace);
        }
    }

    /** 动作 5：背包空槽吃紧时主动前往安全可写箱卸下非订单杂物/多余容器，为后续多箱取料或机器收货腾出空位。 */
    record DepositToChest(
            BlockPos3 chestPos,
            int targetFreeSlots,
            int expectedFreedSlots
    ) implements PlannedAction {
        public DepositToChest {
            Objects.requireNonNull(chestPos, "chestPos");
            targetFreeSlots = Math.max(1, targetFreeSlots);
            expectedFreedSlots = Math.max(0, expectedFreedSlots);
        }

        @Override
        public int stageIndex() {
            return -1;
        }

        @Override
        public String ruleTag() {
            return "CONSTRAINT_DEPOSIT";
        }

        @Override
        public DispatchIntent toDispatchIntent(BlockPos3 nextTargetHint, DecisionTrace trace) {
            return new DispatchIntent.DepositBag(
                    chestPos, Set.of(), targetFreeSlots, DispatchIntent.DepositMode.OVERFLOW, trace);
        }
    }
}
