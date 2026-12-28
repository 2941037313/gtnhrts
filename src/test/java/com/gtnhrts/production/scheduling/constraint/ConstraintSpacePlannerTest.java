package com.gtnhrts.production.scheduling.constraint;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.scheduling.DispatchIntent;
import com.gtnhrts.production.scheduling.HeuristicJobScheduler;
import com.gtnhrts.production.scheduling.SchedulingSnapshot;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 纯 Java 统一约束状态空间规划器（{@link ConstraintSpacePlanner}）与 5 组标准硬约束的单元测试及端到端闭环完工验证。
 */
class ConstraintSpacePlannerTest {

    private static final ItemKey IRON_NUGGET = ItemKey.of("minecraft:gold_nugget");
    private static final ItemKey WROUGHT_INGOT = ItemKey.of("gregtech:gt.metaitem.01:11304");
    private static final ItemKey WROUGHT_PLATE = ItemKey.of("gregtech:gt.metaitem.01:17304");
    private static final ItemKey COPPER_PLATE = ItemKey.of("gregtech:gt.metaitem.01:17035");
    private static final ItemKey HAMMER_TOOL = ItemKey.of("gregtech:gt.metatool.01:12");
    private static final ItemKey BOILER = ItemKey.of("gregtech:gt.blockmachines:100");

    @Test
    void standardConstraintsEnforceDependencyCapacityTimingInventoryAndBagBudget() {
        RecipeStep smelt = new RecipeStep(
                "smelt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 100,
                List.of(IngredientSpec.consumed(IRON_NUGGET, 4)), List.of(), false,
                WROUGHT_INGOT, 1, List.of());
        RecipeStep craft = new RecipeStep(
                "craft", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(IngredientSpec.consumed(WROUGHT_INGOT, 2), IngredientSpec.consumed(COPPER_PLATE, 2)),
                List.of(), false, BOILER, 1, List.of());

        BlockPos3 furnacePos = new BlockPos3(5, 64, 0);
        BlockPos3 tablePos = new BlockPos3(2, 64, 0);
        BlockPos3 chestPos = new BlockPos3(0, 64, 0);
        WorldStation furnace = WorldStation.vanillaFurnace(furnacePos);
        WorldStation table = WorldStation.craftingStation(tablePos, "Crafting Table");

        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(
                0, smelt, furnace, 2, 2, Map.of(IRON_NUGGET, 8), List.of());
        ProductionPlan.PlannedStage s1 = new ProductionPlan.PlannedStage(
                1, craft, table, 1, 1, Map.of(WROUGHT_INGOT, 2, COPPER_PLATE, 2), List.of(), Set.of(0));
        ProductionPlan plan = ProductionPlan.ok(BOILER, 1, List.of(s0, s1), Map.of(), Map.of(), null);

        PlanningState state = new PlanningState(
                0L, chestPos, 4,
                Map.of(IRON_NUGGET, 8, WROUGHT_INGOT, 2, COPPER_PLATE, 2),
                Map.of(chestPos, Map.of(COPPER_PLATE, 128, WROUGHT_INGOT, 10)),
                Set.of(), Map.of(), 0);
        SchedulingSnapshot snap = new SchedulingSnapshot(
                plan, 0L, chestPos, 4, 0, 1, false, false, 0, 0, null, -1, -1, null, true,
                state.bagStock, state.bagStock, state.chestStocks,
                List.of(), toSnapshot(plan, state).pendingStages());

        // 1. DEPENDENCY：前置 0 未完成，严禁直接合成 1
        assertFalse(StandardConstraints.DEPENDENCY.isSatisfied(
                state, new PlannedAction.CraftAtStation(1, table, false), snap));
        assertTrue(StandardConstraints.DEPENDENCY.isSatisfied(
                state, new PlannedAction.LoadMachine(0, furnace), snap));

        // 2. MACHINE_CAPACITY：并发上限=1，投料启动 0 后，不能在同台机器或超上限再开机
        PlanningState afterLoad = state.apply(new PlannedAction.LoadMachine(0, furnace), snap);
        assertFalse(StandardConstraints.MACHINE_CAPACITY.isSatisfied(
                afterLoad, new PlannedAction.LoadMachine(0, furnace), snap));

        // 3. MACHINE_TIMING：未到点严禁收货，到点后放行
        assertFalse(StandardConstraints.MACHINE_TIMING.isSatisfied(
                afterLoad, new PlannedAction.CollectMachine(0, furnace, false, false, false), snap));
        PlanningState atDue = afterLoad.advanceTimeTo(afterLoad.nextMachineDueTick());
        assertTrue(StandardConstraints.MACHINE_TIMING.isSatisfied(
                atDue, new PlannedAction.CollectMachine(0, furnace, false, false, false), snap));

        // 4. INVENTORY_AND_STOCK：闲时备料严禁从箱子误拿未完成工序 0 正在生产的在途产物 WROUGHT_INGOT
        assertFalse(StandardConstraints.INVENTORY_AND_STOCK.isSatisfied(
                afterLoad, new PlannedAction.FetchFromChest(chestPos, Map.of(WROUGHT_INGOT, 2), 1, true), snap));

        // 5. BAG_SLOT_BUDGET：当前空槽仅 4 格，闲时备料要求留 6 格安全槽，必须拒绝
        assertFalse(StandardConstraints.BAG_SLOT_BUDGET.isSatisfied(
                afterLoad, new PlannedAction.FetchFromChest(chestPos, Map.of(COPPER_PLATE, 64), 1, true), snap));
    }

    @Test
    void plannerCompletesMultiMachineOrderEndToEndIncludingBatchFetchPreEmptyAndIdlePrepareAhead() {
        // 完整端到端订单闭环仿真（将熔炉视为自动补燃的单输入单输出机器）：
        // Stage 0：熔炉 A 烧 32 个锻铁粒 -> 32 锻铁锭
        // Stage 1：熔炉 B 并行烧 32 个锻铁粒 -> 32 锻铁锭
        // Stage 2：青铜蒸汽锻造锤（单方块 64 槽上限！）加工 48 批 * 2 = 96 块锻铁板（必然触发 64 槽 PRE_EMPTY 预掏空）
        // Stage 3：工作台用 96 锻铁板 + 16 铜板（箱内静态料）+ 锤子（箱内工具）合成最终成品
        RecipeStep smelt = new RecipeStep(
                "smelt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 40,
                List.of(IngredientSpec.consumed(IRON_NUGGET, 1)), List.of(), false,
                WROUGHT_INGOT, 1, List.of());
        RecipeStep hammer = new RecipeStep(
                "hammer", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer", 1, -1, 16,
                List.of(IngredientSpec.consumed(WROUGHT_INGOT, 1)), List.of(), false,
                WROUGHT_PLATE, 2, List.of());
        RecipeStep craft = new RecipeStep(
                "craft_boiler", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(
                        IngredientSpec.consumed(WROUGHT_PLATE, 96),
                        IngredientSpec.consumed(COPPER_PLATE, 16),
                        IngredientSpec.nonConsumedCatalyst(HAMMER_TOOL)),
                List.of(), false, BOILER, 1, List.of());

        BlockPos3 chestPos = new BlockPos3(0, 64, 0);
        BlockPos3 f0Pos = new BlockPos3(6, 64, 0);
        BlockPos3 f1Pos = new BlockPos3(8, 64, 0);
        BlockPos3 hammerPos = new BlockPos3(10, 64, 0);
        BlockPos3 tablePos = new BlockPos3(4, 64, 0);

        WorldStation f0 = WorldStation.vanillaFurnace(f0Pos);
        WorldStation f1 = WorldStation.vanillaFurnace(f1Pos);
        WorldStation hammerWs = WorldStation.gtMachine(hammerPos, "gt.recipe.hammer", "Bronze Forge Hammer", 1, 102, -1)
                .withExtraTag("gt:steam_bronze");
        WorldStation tableWs = WorldStation.craftingStation(tablePos, "Crafting Table");

        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(
                0, smelt, f0, 32, 32, Map.of(IRON_NUGGET, 32), List.of());
        ProductionPlan.PlannedStage s1 = new ProductionPlan.PlannedStage(
                1, smelt, f1, 32, 32, Map.of(IRON_NUGGET, 32), List.of());
        ProductionPlan.PlannedStage s2 = new ProductionPlan.PlannedStage(
                2, hammer, hammerWs, 48, 96, Map.of(WROUGHT_INGOT, 48), List.of(), Set.of(0, 1));
        ProductionPlan.PlannedStage s3 = new ProductionPlan.PlannedStage(
                3, craft, tableWs, 1, 1, Map.of(WROUGHT_PLATE, 96, COPPER_PLATE, 16),
                List.of(HAMMER_TOOL), Set.of(2));

        ProductionPlan plan = ProductionPlan.ok(BOILER, 1, List.of(s0, s1, s2, s3), Map.of(), Map.of(), null);

        // 初始状态：玩家空手站在箱子旁，所有静态原料都在箱子里
        PlanningState simState = new PlanningState(
                0L,
                chestPos,
                24,
                Map.of(),
                Map.of(chestPos, Map.of(IRON_NUGGET, 64, COPPER_PLATE, 16, HAMMER_TOOL, 1)),
                Set.of(),
                Map.of(),
                0);

        ConstraintSpacePlanner planner = new ConstraintSpacePlanner();
        List<String> executedRules = new ArrayList<>();
        boolean sawBatchFetch = false;
        boolean sawPreEmpty = false;
        int maxConcurrentRunning = 0;

        for (int step = 0; step < 40 && simState.completedStages.size() < plan.stages.size(); step++) {
            SchedulingSnapshot snap = toSnapshot(plan, simState);
            DispatchIntent intent = planner.decide(snap);
            executedRules.add(intent.trace().selectedRule().isEmpty()
                    ? intent.getClass().getSimpleName()
                    : intent.trace().selectedRule());

            if (intent instanceof DispatchIntent.FetchSupplies fetch) {
                if (fetch.itemsToTake().size() >= 2) sawBatchFetch = true;
                simState = simState.apply(new PlannedAction.FetchFromChest(
                        fetch.storagePos(), fetch.itemsToTake(), fetch.primaryStageIndex(), fetch.prepareAhead()), snap);
            } else if (intent instanceof DispatchIntent.VisitMachine visit) {
                if (visit.mode() == DispatchIntent.VisitMode.LOAD) {
                    simState = simState.apply(new PlannedAction.LoadMachine(visit.stageIndex(), visit.machine()), snap);
                } else {
                    boolean preEmpty = visit.mode() == DispatchIntent.VisitMode.PRE_EMPTY;
                    if (preEmpty) sawPreEmpty = true;
                    simState = simState.apply(new PlannedAction.CollectMachine(
                            visit.stageIndex(), visit.machine(), preEmpty,
                            visit.mode() == DispatchIntent.VisitMode.REFILL, preEmpty), snap);
                }
            } else if (intent instanceof DispatchIntent.CraftStage craftIntent) {
                simState = simState.apply(new PlannedAction.CraftAtStation(
                        craftIntent.stageIndex(), craftIntent.station(), craftIntent.reuseOpenWindow()), snap);
            } else if (intent instanceof DispatchIntent.WaitIdle wait) {
                assertTrue(wait.wakeUpJobTick() > simState.currentTick, "等待必须向前推进时间");
                simState = simState.advanceTimeTo(wait.wakeUpJobTick());
            } else {
                fail("Unexpected intent during simulation: " + intent);
            }
            maxConcurrentRunning = Math.max(maxConcurrentRunning, simState.runningMachines.size());
        }

        assertEquals(plan.stages.size(), simState.completedStages.size(),
                "纯 Java 约束规划器必须在有限步内完成整单，轨迹=" + executedRules);
        assertEquals(1, PlanningState.countMatching(simState.bagStock, BOILER), "最终成品必须进入背包");
        assertTrue(maxConcurrentRunning >= 2, "两台熔炉应实现并行启动，轨迹=" + executedRules);
        assertTrue(sawBatchFetch, "同一箱子内多工序静态料应自动合批取走，轨迹=" + executedRules);
        assertTrue(sawPreEmpty, "锻造锤 96 个产出超过 64 单槽上限，应自动触发 PRE_EMPTY 预掏空，轨迹=" + executedRules);
    }

    @Test
    void customDeclarativeConstraintCanBePluggedInCleanly() {
        RecipeStep smelt = new RecipeStep(
                "smelt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 40,
                List.of(IngredientSpec.consumed(IRON_NUGGET, 1)), List.of(), false,
                WROUGHT_INGOT, 1, List.of());
        BlockPos3 f0Pos = new BlockPos3(4, 64, 0);
        BlockPos3 f1Pos = new BlockPos3(8, 64, 0);
        WorldStation f0 = WorldStation.vanillaFurnace(f0Pos);
        WorldStation f1 = WorldStation.vanillaFurnace(f1Pos);

        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(0, smelt, f0, 4, 4, Map.of(IRON_NUGGET, 4), List.of());
        ProductionPlan.PlannedStage s1 = new ProductionPlan.PlannedStage(1, smelt, f1, 4, 4, Map.of(IRON_NUGGET, 4), List.of());
        ProductionPlan plan = ProductionPlan.ok(WROUGHT_INGOT, 8, List.of(s0, s1), Map.of(), Map.of(), null);

        // 自定义第 6 条约束：临时禁止往 f0Pos 投料
        SchedulingConstraint forbidF0 = new SchedulingConstraint() {
            @Override
            public String name() {
                return "FORBID_F0";
            }

            @Override
            public boolean isSatisfied(PlanningState state, PlannedAction action, SchedulingSnapshot snapshot) {
                return !(action instanceof PlannedAction.LoadMachine load
                        && load.station() != null && f0Pos.equals(load.station().pos));
            }
        };

        List<SchedulingConstraint> customRules = new ArrayList<>(StandardConstraints.defaults());
        customRules.add(forbidF0);
        ConstraintSpacePlanner planner = new ConstraintSpacePlanner(
                customRules, new HeuristicJobScheduler(), 4, 3);

        PlanningState state = new PlanningState(
                0L, new BlockPos3(0, 64, 0), 20, Map.of(IRON_NUGGET, 8), Map.of(), Set.of(), Map.of(), 0);
        DispatchIntent intent = planner.decide(toSnapshot(plan, state));

        DispatchIntent.VisitMachine load = assertInstanceOf(DispatchIntent.VisitMachine.class, intent);
        assertEquals(1, load.stageIndex(), "自定义约束禁止 f0 后，规划器必须自动转向合法的 f1");
        assertEquals(f1Pos, load.machine().pos);
    }

    @Test
    void containerSafetyConstraintPreventsZeroEmptyBucketConcreteDeadlock() {
        ItemKey emptyBucket = ItemKey.of("minecraft:bucket");
        ItemKey waterBucket = ItemKey.of("minecraft:water_bucket");
        ItemKey concreteBucket = ItemKey.of("dreamcraft:dreamcraft_Concrete_bucket");

        RecipeStep fillWater = new RecipeStep(
                "fill_water", RecipeStep.Kind.WATER_FILL, "storage:chest", 0, -1, 16,
                List.of(IngredientSpec.consumed(emptyBucket, 1)), List.of(), false,
                waterBucket, 1, List.of());
        RecipeStep craftConcrete = new RecipeStep(
                "craft_concrete", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(IngredientSpec.consumed(emptyBucket, 1), IngredientSpec.consumed(waterBucket, 1)),
                List.of(), false, concreteBucket, 1,
                List.of(new RecipeStep.ItemAmount(emptyBucket, 1)));

        WorldStation tank = WorldStation.storage(new BlockPos3(2, 64, 0), "Water Tank");
        WorldStation table = WorldStation.craftingStation(new BlockPos3(4, 64, 0), "Crafting Table");
        ProductionPlan.PlannedStage sFill = new ProductionPlan.PlannedStage(
                0, fillWater, tank, 1, 1, Map.of(emptyBucket, 1), List.of());
        ProductionPlan.PlannedStage sConcrete = new ProductionPlan.PlannedStage(
                1, craftConcrete, table, 1, 1, Map.of(emptyBucket, 1, waterBucket, 1), List.of());
        ProductionPlan plan = ProductionPlan.ok(concreteBucket, 1, List.of(sFill, sConcrete), Map.of(), Map.of(), null);

        // 仅剩 1 空桶 + 1 水桶时，若把最后 1 个空桶也灌成水桶就会变成“0 空 2 水”导致混凝土工序死锁
        PlanningState tightState = new PlanningState(
                0L, new BlockPos3(0, 64, 0), 20,
                Map.of(emptyBucket, 1, waterBucket, 1), Map.of(), Set.of(), Map.of(), 0);
        SchedulingSnapshot snapTight = toSnapshot(plan, tightState);
        assertFalse(StandardConstraints.CONTAINER_SAFETY.isSatisfied(
                        tightState, new PlannedAction.LoadMachine(0, tank), snapTight),
                "严禁把最后一个空桶灌满水导致同时需要空桶+水桶的下游工序死锁");

        // 有 2 空桶 + 1 水桶时，灌满 1 个后仍保留 1 个空桶，安全放行
        PlanningState safeState = new PlanningState(
                0L, new BlockPos3(0, 64, 0), 20,
                Map.of(emptyBucket, 2, waterBucket, 1), Map.of(), Set.of(), Map.of(), 0);
        assertTrue(StandardConstraints.CONTAINER_SAFETY.isSatisfied(
                safeState, new PlannedAction.LoadMachine(0, tank), toSnapshot(plan, safeState)));
    }

    @Test
    void plannerPlansMultiChestFetchSequenceNativelyAndPicksShortestPathOrder() {
        // 玩家站在 (0,64,0)，箱子 A 在 (3,64,0) 存有锻铁板，箱子 B 在 (12,64,0) 存有铜板与锤子，工作台在 (14,64,0)
        // 最短路径应先拿近处箱 A，再顺路拿远处箱 B，最后直达工作台合成（无需粘性锁或外部连扫）
        RecipeStep craft = new RecipeStep(
                "craft_multi_chest", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(
                        IngredientSpec.consumed(WROUGHT_PLATE, 4),
                        IngredientSpec.consumed(COPPER_PLATE, 6),
                        IngredientSpec.nonConsumedCatalyst(HAMMER_TOOL)),
                List.of(), false, BOILER, 1, List.of());

        BlockPos3 chestA = new BlockPos3(3, 64, 0);
        BlockPos3 chestB = new BlockPos3(12, 64, 0);
        BlockPos3 tablePos = new BlockPos3(14, 64, 0);
        WorldStation table = WorldStation.craftingStation(tablePos, "Crafting Table");

        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(
                0, craft, table, 1, 1, Map.of(WROUGHT_PLATE, 4, COPPER_PLATE, 6), List.of(HAMMER_TOOL));
        ProductionPlan plan = ProductionPlan.ok(BOILER, 1, List.of(s0), Map.of(), Map.of(), null);

        PlanningState sim = new PlanningState(
                0L, new BlockPos3(0, 64, 0), 20, Map.of(),
                Map.of(
                        chestA, Map.of(WROUGHT_PLATE, 16),
                        chestB, Map.of(COPPER_PLATE, 16, HAMMER_TOOL, 1)),
                Set.of(), Map.of(), 0);

        ConstraintSpacePlanner planner = new ConstraintSpacePlanner();
        List<BlockPos3> visitedChests = new ArrayList<>();
        boolean crafted = false;

        for (int step = 0; step < 6 && sim.completedStages.isEmpty(); step++) {
            SchedulingSnapshot snap = toSnapshot(plan, sim);
            DispatchIntent intent = planner.decide(snap);
            if (intent instanceof DispatchIntent.FetchSupplies fetch) {
                assertEquals("CONSTRAINT_FETCH", fetch.trace().selectedRule());
                visitedChests.add(fetch.storagePos());
                sim = sim.apply(new PlannedAction.FetchFromChest(
                        fetch.storagePos(), fetch.itemsToTake(), fetch.primaryStageIndex(), fetch.prepareAhead()), snap);
            } else if (intent instanceof DispatchIntent.CraftStage craftIntent) {
                assertEquals("CONSTRAINT_CRAFT", craftIntent.trace().selectedRule());
                sim = sim.apply(new PlannedAction.CraftAtStation(
                        craftIntent.stageIndex(), craftIntent.station(), craftIntent.reuseOpenWindow()), snap);
                crafted = true;
            } else {
                fail("Unexpected intent: " + intent);
            }
        }

        assertTrue(crafted, "规划器应依次完成两只箱子取料并直接合成");
        assertEquals(List.of(chestA, chestB), visitedChests, "应优先顺路访问近处箱 A 再访问工作台旁的箱 B");
        assertEquals(1, PlanningState.countMatching(sim.bagStock, BOILER));
    }

    private static SchedulingSnapshot toSnapshot(ProductionPlan plan, PlanningState state) {
        List<SchedulingSnapshot.RunningMachineView> running = new ArrayList<>();
        for (PlanningState.ActiveMachine m : state.runningMachines.values()) {
            boolean due = m.isDueAt(state.currentTick);
            ProductionPlan.PlannedStage stage = plan.stages.get(m.stageIndex());
            running.add(new SchedulingSnapshot.RunningMachineView(
                    m.stageIndex(), stage, m.station(), m.pos(),
                    !due, m.complete(), due, due, due && m.willSaturateOutputSlot(),
                    m.willSaturateOutputSlot(), false, false, due ? 0 : 1,
                    m.readyTick(), m.readyTick(), 0L, false, m.needsTopUp(), m.collectedOutput(), 0.0D));
        }

        List<SchedulingSnapshot.PendingStageView> pending = new ArrayList<>();
        for (ProductionPlan.PlannedStage s : plan.stages) {
            if (state.completedStages.contains(s.stageIndex) || state.runningMachines.containsKey(s.stageIndex)) continue;
            boolean depsDone = true;
            for (int dep : s.dependsOn) {
                if (!state.completedStages.contains(dep)) {
                    depsDone = false;
                    break;
                }
            }
            boolean inBag = true;
            Map<ItemKey, Integer> missing = new LinkedHashMap<>();
            for (var req : s.consumedInputs.entrySet()) {
                int have = PlanningState.countMatching(state.bagStock, req.getKey());
                if (have < req.getValue()) {
                    inBag = false;
                    missing.put(req.getKey(), req.getValue() - have);
                }
            }
            for (ItemKey tool : s.requiredTools) {
                if (PlanningState.countMatching(state.bagStock, tool) < 1) {
                    inBag = false;
                    missing.putIfAbsent(tool, 1);
                }
            }
            pending.add(new SchedulingSnapshot.PendingStageView(
                    s.stageIndex, s, depsDone, true, s.station, 1, inBag, false, true, false, "",
                    missing, s.recipe.durationTicks, plan.getCriticalPathTicks(s.stageIndex),
                    s.runsIndependently() ? s.recipe.durationTicks : 0L,
                    0, 0, false, plan.dependencyLayer(s.stageIndex), 0.0D, false));
        }

        return new SchedulingSnapshot(
                plan, state.currentTick, state.playerPos, state.freeBagSlots, state.runningMachineCount,
                8, false, false, 0, 0, null, -1, -1, null, true,
                state.bagStock, state.bagStock, state.chestStocks, running, pending);
    }
}
