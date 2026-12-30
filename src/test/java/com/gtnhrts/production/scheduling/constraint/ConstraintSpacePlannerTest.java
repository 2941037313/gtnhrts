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
            DispatchIntent intent = planner.propose(snap, Long.MAX_VALUE);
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
                customRules, 4, 3);

        PlanningState state = new PlanningState(
                0L, new BlockPos3(0, 64, 0), 20, Map.of(IRON_NUGGET, 8), Map.of(), Set.of(), Map.of(), 0);
        DispatchIntent intent = planner.propose(toSnapshot(plan, state), Long.MAX_VALUE);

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
            DispatchIntent intent = planner.propose(snap, Long.MAX_VALUE);
            if (step == 0) {
                var route = assertInstanceOf(DispatchIntent.FetchSupplies.class, new HeuristicJobScheduler().decide(snap));
                assertEquals(chestA, route.storagePos(), "先顺路取近箱，不能被远箱物料种类多吸引");
                assertEquals(Map.of(WROUGHT_PLATE, 4), route.itemsToTake());
            }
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

    @Test
    void plannerNativelyReusesOpenCraftingGridAndYieldsToLongBottleneckMachine() {
        RecipeStep craftA = new RecipeStep(
                "craft_open", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(IngredientSpec.consumed(WROUGHT_PLATE, 2)), List.of(), false,
                COPPER_PLATE, 1, List.of());
        RecipeStep craftB = new RecipeStep(
                "craft_far", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(IngredientSpec.consumed(IRON_NUGGET, 2)), List.of(), false,
                WROUGHT_INGOT, 1, List.of());
        RecipeStep longSmelt = new RecipeStep(
                "long_smelt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 2000,
                List.of(IngredientSpec.consumed(IRON_NUGGET, 2)), List.of(), false,
                BOILER, 1, List.of());

        BlockPos3 openTablePos = new BlockPos3(0, 64, 0);
        BlockPos3 farTablePos = new BlockPos3(14, 64, 0);
        BlockPos3 furnacePos = new BlockPos3(10, 64, 0);
        WorldStation openTable = WorldStation.craftingStation(openTablePos, "Open Table");
        WorldStation farTable = WorldStation.craftingStation(farTablePos, "Far Table");
        WorldStation furnace = WorldStation.vanillaFurnace(furnacePos);

        ConstraintSpacePlanner planner = new ConstraintSpacePlanner();

        // 场景 A：工作台已打开且有手头就绪合成 vs 远处另一张工作台的同类合成 -> 必须零走位复用已开工作台
        ProductionPlan.PlannedStage sOpen = new ProductionPlan.PlannedStage(
                0, craftA, openTable, 1, 1, Map.of(WROUGHT_PLATE, 2), List.of());
        ProductionPlan.PlannedStage sFar = new ProductionPlan.PlannedStage(
                1, craftB, farTable, 1, 1, Map.of(IRON_NUGGET, 2), List.of());
        ProductionPlan planTwoCrafts = ProductionPlan.ok(BOILER, 1, List.of(sOpen, sFar), Map.of(), Map.of(), null);

        PlanningState stateOpen = new PlanningState(
                0L, openTablePos, 20, Map.of(WROUGHT_PLATE, 2, IRON_NUGGET, 2), Map.of(),
                Set.of(), Map.of(), 0, openTablePos, 0);
        DispatchIntent intentA = planner.propose(toSnapshot(planTwoCrafts, stateOpen, null), Long.MAX_VALUE);
        DispatchIntent.CraftStage craftIntent = assertInstanceOf(DispatchIntent.CraftStage.class, intentA);
        assertEquals(0, craftIntent.stageIndex());
        assertTrue(craftIntent.reuseOpenWindow(), "应标记复用已打开工作台窗口");
        assertEquals("REUSE_OPEN_GRID", craftIntent.trace().selectedRule());

        // 场景 B：工作台已打开有短合成 vs 2000t 长瓶颈熔炉就绪 -> 为最小化全局 makespan，应先开机再回来合成
        ProductionPlan.PlannedStage sLong = new ProductionPlan.PlannedStage(
                1, longSmelt, furnace, 1, 1, Map.of(IRON_NUGGET, 2), List.of());
        ProductionPlan planWithBottleneck = ProductionPlan.ok(BOILER, 1, List.of(sOpen, sLong), Map.of(), Map.of(), null);

        DispatchIntent intentB = planner.propose(toSnapshot(planWithBottleneck, stateOpen, null), Long.MAX_VALUE);
        DispatchIntent.VisitMachine loadIntent = assertInstanceOf(DispatchIntent.VisitMachine.class, intentB);
        assertEquals(1, loadIntent.stageIndex(), "面对 2000t 瓶颈机时应让路先启动瓶颈机以缩短总完工时间");
        assertEquals(DispatchIntent.VisitMode.LOAD, loadIntent.mode());
        assertEquals("CONSTRAINT_LOAD", loadIntent.trace().selectedRule());
    }

    @Test
    void plannerNativelyPlansDepositToChestBeforeTightFetchAndFullBagCollect() {
        RecipeStep craft = new RecipeStep(
                "craft_multi_slot", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(
                        IngredientSpec.consumed(WROUGHT_PLATE, 4),
                        IngredientSpec.consumed(COPPER_PLATE, 4),
                        IngredientSpec.nonConsumedCatalyst(HAMMER_TOOL)),
                List.of(), false, BOILER, 1, List.of());

        BlockPos3 depositChest = new BlockPos3(3, 64, 0);
        BlockPos3 supplyChest = new BlockPos3(8, 64, 0);
        BlockPos3 tablePos = new BlockPos3(10, 64, 0);
        WorldStation table = WorldStation.craftingStation(tablePos, "Crafting Table");

        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(
                0, craft, table, 1, 1, Map.of(WROUGHT_PLATE, 4, COPPER_PLATE, 4), List.of(HAMMER_TOOL));
        ProductionPlan plan = ProductionPlan.ok(BOILER, 1, List.of(s0), Map.of(), Map.of(), null);

        ConstraintSpacePlanner planner = new ConstraintSpacePlanner();

        // 场景 A：背包仅剩 1 空槽、但有 6 格可卸杂物，取货需占 3 槽（触发 BAG_SLOT_BUDGET 拦截）
        // 规划器应连贯规划：DepositBag (CONSTRAINT_DEPOSIT) -> FetchSupplies (CONSTRAINT_FETCH) -> CraftStage (CONSTRAINT_CRAFT)
        PlanningState sim = new PlanningState(
                0L, new BlockPos3(0, 64, 0), 1, Map.of(),
                Map.of(supplyChest, Map.of(WROUGHT_PLATE, 4, COPPER_PLATE, 4, HAMMER_TOOL, 1)),
                Set.of(), Map.of(), 0, null, 6);

        List<String> rules = new ArrayList<>();
        for (int step = 0; step < 6 && sim.completedStages.isEmpty(); step++) {
            SchedulingSnapshot snap = toSnapshot(plan, sim, depositChest);
            DispatchIntent intent = planner.propose(snap, Long.MAX_VALUE);
            rules.add(intent.trace().selectedRule());
            if (step == 0) {
                var first = assertInstanceOf(DispatchIntent.DepositBag.class, new HeuristicJobScheduler().decide(snap));
                assertEquals(depositChest, first.storagePos());
                assertEquals(7, first.targetFreeSlots());
            }
            if (intent instanceof DispatchIntent.DepositBag dep) {
                assertEquals(depositChest, dep.storagePos());
                assertEquals(7, dep.targetFreeSlots());
                sim = sim.apply(new PlannedAction.DepositToChest(
                        dep.storagePos(), dep.targetFreeSlots(),
                        Math.max(1, dep.targetFreeSlots() - sim.freeBagSlots)), snap);
            } else if (intent instanceof DispatchIntent.FetchSupplies fetch) {
                sim = sim.apply(new PlannedAction.FetchFromChest(
                        fetch.storagePos(), fetch.itemsToTake(), fetch.primaryStageIndex(), fetch.prepareAhead()), snap);
            } else if (intent instanceof DispatchIntent.CraftStage craftIntent) {
                sim = sim.apply(new PlannedAction.CraftAtStation(
                        craftIntent.stageIndex(), craftIntent.station(), craftIntent.reuseOpenWindow()), snap);
            } else {
                fail("Unexpected intent: " + intent);
            }
        }
        assertEquals(List.of("CONSTRAINT_DEPOSIT", "CONSTRAINT_FETCH", "CONSTRAINT_CRAFT"), rules);
        assertEquals(1, PlanningState.countMatching(sim.bagStock, BOILER));

        // 场景 B：空槽充足（6 空槽，取 3 槽后仍剩 3 >= 1）时，绝不应多此一举先卸货
        PlanningState spacious = new PlanningState(
                0L, new BlockPos3(0, 64, 0), 6, Map.of(),
                Map.of(supplyChest, Map.of(WROUGHT_PLATE, 4, COPPER_PLATE, 4, HAMMER_TOOL, 1)),
                Set.of(), Map.of(), 0, null, 4);
        DispatchIntent directFetch = planner.propose(toSnapshot(plan, spacious, depositChest), Long.MAX_VALUE);
        assertInstanceOf(DispatchIntent.FetchSupplies.class, directFetch, "空槽足够时不应无谓插入卸货动作");
        assertEquals("CONSTRAINT_FETCH", directFetch.trace().selectedRule());

        // 场景 C：0 空槽且运行中机器已完工待收，存在可卸杂物箱 -> 先卸货腾槽再收货
        RecipeStep smelt = new RecipeStep(
                "smelt_done", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 40,
                List.of(IngredientSpec.consumed(IRON_NUGGET, 2)), List.of(), false,
                WROUGHT_INGOT, 2, List.of());
        WorldStation furnace = WorldStation.vanillaFurnace(new BlockPos3(6, 64, 0));
        ProductionPlan.PlannedStage sSmelt = new ProductionPlan.PlannedStage(
                0, smelt, furnace, 1, 2, Map.of(IRON_NUGGET, 2), List.of());
        ProductionPlan smeltPlan = ProductionPlan.ok(WROUGHT_INGOT, 2, List.of(sSmelt), Map.of(), Map.of(), null);
        PlanningState.ActiveMachine doneRun = new PlanningState.ActiveMachine(
                0, furnace, furnace.pos, 0L, false, false, true, 0, 2);
        PlanningState fullBagState = new PlanningState(
                100L, new BlockPos3(0, 64, 0), 0, Map.of(), Map.of(),
                Set.of(), Map.of(0, doneRun), 1, null, 5);
        SchedulingSnapshot fullSnap = toSnapshot(smeltPlan, fullBagState, depositChest);
        DispatchIntent firstStep = planner.propose(fullSnap, Long.MAX_VALUE);
        DispatchIntent.DepositBag depBeforeCollect = assertInstanceOf(DispatchIntent.DepositBag.class, firstStep);
        assertEquals("CONSTRAINT_DEPOSIT", depBeforeCollect.trace().selectedRule());
        PlanningState afterDep = fullBagState.apply(new PlannedAction.DepositToChest(
                depBeforeCollect.storagePos(), depBeforeCollect.targetFreeSlots(), 5), fullSnap);
        DispatchIntent secondStep = planner.propose(toSnapshot(smeltPlan, afterDep, depositChest), Long.MAX_VALUE);
        DispatchIntent.VisitMachine collectStep = assertInstanceOf(DispatchIntent.VisitMachine.class, secondStep);
        assertEquals(DispatchIntent.VisitMode.COLLECT, collectStep.mode());

        // 背包已满但同类堆栈还能装两锭，不必绕去仓库。
        var merge = new PlanningState(100L, tablePos, 0, Map.of(WROUGHT_INGOT, 62), Map.of(),
                Set.of(), Map.of(0, doneRun), 1, null, 5);
        var mergeSnap = toSnapshot(smeltPlan, merge, depositChest);
        var collect = new PlannedAction.CollectMachine(0, furnace, false, false, false);
        assertTrue(StandardConstraints.BAG_SLOT_BUDGET.isSatisfied(merge, collect, mergeSnap));
        assertEquals(64, merge.apply(collect, mergeSnap).bagStock.get(WROUGHT_INGOT));
    }

    @Test
    void plannerNeverHallucinatesOccupiedStageAsCompletedWhenOmittedFromPendingViews() {
        // 复现真实游戏内 LV 机器外壳同机竞争事故：
        // Stage 0（15 钢锭 -> 10 钢板）与 Stage 1（3 铸铁锭 -> 2 铸铁板）共用同一台蒸汽锻造锤；
        // Stage 2（8 钢板 + 扳手 -> LV 机械方块，dependsOn={0}）；
        // Stage 3（LV 机器外壳，dependsOn={0,1,2}）。
        // 当 Stage 1 正在占用锻造锤时，Stage 0 因 NO_STATION 未出现在 pendingStages 中，
        // 规划器必须依据权威 completedStageIndices={} 识别 Stage 0 尚未完成，绝不可误判为已完成而强行合成 Stage 2！
        ItemKey steelIngot = ItemKey.of("gregtech:gt.metaitem.01:11305");
        ItemKey steelPlate = ItemKey.of("gregtech:gt.metaitem.01:17305");
        ItemKey wrench = ItemKey.of("gregtech:gt.metatool.01:16");
        ItemKey lvCasing = ItemKey.of("gregtech:gt.blockcasings:1");
        ItemKey tinCable = ItemKey.of("gregtech:gt.blockmachines:1246");
        ItemKey lvHull = ItemKey.of("gregtech:gt.blockmachines:11");

        BlockPos3 hammerPos = new BlockPos3(-488, 63, -1017);
        BlockPos3 tablePos = new BlockPos3(-495, 63, -1021);
        BlockPos3 chestPos = new BlockPos3(-495, 65, -1022);
        WorldStation hammerWs = WorldStation.gtMachine(hammerPos, "gt.recipe.hammer", "Bronze Forge Hammer", 1, 102, -1)
                .withExtraTag("gt:steam_bronze");
        WorldStation tableWs = WorldStation.craftingStation(tablePos, "Crafting Table");

        RecipeStep rSteelPlate = new RecipeStep(
                "hammer_steel", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer", 1, -1, 56,
                List.of(IngredientSpec.consumed(steelIngot, 3)), List.of(), false, steelPlate, 2, List.of());
        RecipeStep rWroughtPlate = new RecipeStep(
                "hammer_wrought", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer", 1, -1, 56,
                List.of(IngredientSpec.consumed(WROUGHT_INGOT, 3)), List.of(), false, WROUGHT_PLATE, 2, List.of());
        RecipeStep rLvCasing = new RecipeStep(
                "craft_casing", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(IngredientSpec.consumed(steelPlate, 8), IngredientSpec.nonConsumedCatalyst(wrench)),
                List.of(), false, lvCasing, 1, List.of());
        RecipeStep rLvHull = new RecipeStep(
                "craft_hull", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(
                        IngredientSpec.consumed(WROUGHT_PLATE, 2),
                        IngredientSpec.consumed(steelPlate, 1),
                        IngredientSpec.consumed(tinCable, 2),
                        IngredientSpec.consumed(lvCasing, 1)),
                List.of(), false, lvHull, 1, List.of());

        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(
                0, rSteelPlate, hammerWs, 5, 10, Map.of(steelIngot, 15), List.of());
        ProductionPlan.PlannedStage s1 = new ProductionPlan.PlannedStage(
                1, rWroughtPlate, hammerWs, 1, 2, Map.of(WROUGHT_INGOT, 3), List.of());
        ProductionPlan.PlannedStage s2 = new ProductionPlan.PlannedStage(
                2, rLvCasing, tableWs, 1, 1, Map.of(steelPlate, 8), List.of(wrench), Set.of(0));
        ProductionPlan.PlannedStage s3 = new ProductionPlan.PlannedStage(
                3, rLvHull, tableWs, 1, 1, Map.of(WROUGHT_PLATE, 2, steelPlate, 1, tinCable, 2, lvCasing, 1),
                List.of(), Set.of(0, 1, 2));
        ProductionPlan plan = ProductionPlan.ok(lvHull, 1, List.of(s0, s1, s2, s3), Map.of(), Map.of(), null);

        // 构造 Tick 53 现场快照：Stage 1 运行中，Stage 0 因 NO_STATION 缺席 pendingStages，
        // 仅有 Stage 2 / Stage 3 的闲时备料视图（dependenciesComplete=false），权威已完成集明确为空 Set.of()！
        SchedulingSnapshot.RunningMachineView run1 = new SchedulingSnapshot.RunningMachineView(
                1, s1, hammerWs, hammerPos, true, false, false, false, false, false,
                false, false, 1, 165L, 165L, 0L, false, false, 0, 0.0D);
        SchedulingSnapshot.PendingStageView pv2 = new SchedulingSnapshot.PendingStageView(
                2, s2, false, false, null, 1, false, false, false, false, "",
                Map.of(steelPlate, 8, wrench, 1), 20L, 31L, 0L, 0, 0, false, 1, 0.0D, false);
        SchedulingSnapshot.PendingStageView pv3 = new SchedulingSnapshot.PendingStageView(
                3, s3, false, false, null, 1, false, false, false, false, "",
                Map.of(WROUGHT_PLATE, 2, steelPlate, 1, tinCable, 2, lvCasing, 1), 20L, 30L, 0L, 0, 0, false, 2, 0.0D, false);

        Map<BlockPos3, Map<ItemKey, Integer>> chests = Map.of(
                chestPos, Map.of(steelIngot, 195, wrench, 3, tinCable, 15));
        SchedulingSnapshot tick53Snap = new SchedulingSnapshot(
                plan, 53L, new BlockPos3(-492, 63, -1019), 14, 1, 32, false, false, 0, 0,
                null, -1, -1, null, true, Map.of(), Map.of(), chests,
                List.of(run1), List.of(pv2, pv3), null, 0, Set.of());

        PlanningState parsedState = PlanningState.fromSnapshot(tick53Snap);
        assertTrue(parsedState.completedStages.isEmpty(),
                "权威 completedStageIndices 为空时，绝不可把缺席 pendingStages 的 Stage 0 误判为已完成");
        assertFalse(StandardConstraints.DEPENDENCY.isSatisfied(
                        parsedState, new PlannedAction.CraftAtStation(2, tableWs, false), tick53Snap),
                "Stage 0 未完成，DEPENDENCY 必须严格拦下 Stage 2");

        ConstraintSpacePlanner planner = new ConstraintSpacePlanner();

        DispatchIntent intent = planner.propose(tick53Snap, Long.MAX_VALUE);
        assertNotNull(intent);
        var actual = new HeuristicJobScheduler().decide(tick53Snap);
        assertFalse(actual instanceof DispatchIntent.CraftStage);
        if (actual instanceof DispatchIntent.FetchSupplies fetch) {
            assertTrue(fetch.prepareAhead());
            assertFalse(fetch.itemsToTake().containsKey(steelPlate));
        }
        assertFalse(intent instanceof DispatchIntent.CraftStage,
                "Stage 0 尚未锻打钢板，绝不能提前派发 CraftStage，实际=" + intent);
        if (intent instanceof DispatchIntent.FetchSupplies fetch) {
            assertFalse(fetch.itemsToTake().containsKey(steelPlate), "绝不能去箱子里取尚未产出的钢板");
            assertTrue(fetch.primaryStageIndex() == 0 || fetch.prepareAhead(),
                    "在锻造锤空档只允许提前备 Stage 0 钢锭或下游静态非在途料，实际=" + fetch);
        }

        // 若钢锭/工具/锡线全已在包，则必须老实等待 Stage 1 锻造锤完工，绝不偷跑 Stage 2
        SchedulingSnapshot allStaticInBagSnap = new SchedulingSnapshot(
                plan, 53L, new BlockPos3(-492, 63, -1019), 14, 1, 32, false, false, 0, 0,
                null, -1, -1, null, true,
                Map.of(steelIngot, 15, wrench, 1, tinCable, 2),
                Map.of(steelIngot, 15, wrench, 1, tinCable, 2),
                Map.of(), List.of(run1), List.of(pv2, pv3), null, 0, Set.of());
        DispatchIntent waitIntent = planner.propose(allStaticInBagSnap, Long.MAX_VALUE);
        DispatchIntent.WaitIdle wait = assertInstanceOf(DispatchIntent.WaitIdle.class, waitIntent,
                "静态料已齐且锻造锤被 Stage 1 占用时，应精准等待 Stage 1 到期收货");
        assertEquals(165L, wait.wakeUpJobTick());
    }

    @Test void productionRouteHonorsFirstLoadLimitBeforeAndAfterChangingChestStock() {
        var station = WorldStation.gtMachine(new BlockPos3(10, 64, 0), "gt.recipe.hammer", "Press", 2, 1, -1);
        var recipe = new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer", 2, -1, 120,
                List.of(IngredientSpec.consumed(WROUGHT_INGOT, 1)), List.of(), false, WROUGHT_PLATE, 1, List.of());
        var stage = new ProductionPlan.PlannedStage(0, recipe, station, 128, 128,
                Map.of(WROUGHT_INGOT, 128), List.of());
        var plan = ProductionPlan.ok(WROUGHT_PLATE, 128, List.of(stage), Map.of(), Map.of(), null);
        var near = new BlockPos3(2, 64, 0);
        var far = new BlockPos3(8, 64, 0);
        var first = Map.of(WROUGHT_INGOT, 32);
        var finished = new PlanningState.ActiveMachine(0, station, station.pos, 10L, false, false, true, 0, 128);
        var collectState = new PlanningState(10L, station.pos, 1, Map.of(), Map.of(),
                Set.of(), Map.of(0, finished), 1, null, 4);
        var collectSnap = toSnapshot(plan, collectState, near);
        assertFalse(StandardConstraints.BAG_SLOT_BUDGET.isSatisfied(collectState,
                new PlannedAction.CollectMachine(0, station, false, false, false), collectSnap),
                "一格无法装下两组锭，应先预留第二格");
        var scheduler = new HeuristicJobScheduler();
        for (var chests : List.of(Map.of(near, Map.of(WROUGHT_INGOT, 128), far, Map.of(WROUGHT_INGOT, 128)),
                Map.of(far, Map.of(WROUGHT_INGOT, 64)))) {
            var state = new PlanningState(0L, new BlockPos3(0, 64, 0), 12, Map.of(), chests,
                    Set.of(), Map.of(), 0);
            var original = toSnapshot(plan, state);
            var ready = original.pending(0).withDeficits(first);
            var snap = new SchedulingSnapshot(plan, 0, state.playerPos, 12, 0, 8, false, false, 0, 0, null, -1, -1,
                    null, false, Map.of(), Map.of(WROUGHT_INGOT, 128), chests, List.of(), List.of(ready), null, 0, Set.of());
            var fetch = assertInstanceOf(DispatchIntent.FetchSupplies.class, scheduler.decide(snap));
            assertTrue(chests.containsKey(fetch.storagePos()));
            assertEquals(first, fetch.itemsToTake());
            assertFalse(fetch.prepareAhead());
        }
    }

    private static SchedulingSnapshot toSnapshot(ProductionPlan plan, PlanningState state) {
        return toSnapshot(plan, state, null);
    }

    private static SchedulingSnapshot toSnapshot(ProductionPlan plan, PlanningState state, BlockPos3 depositChestPos) {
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
            boolean openCandidate = state.openCraftingPos != null && s.recipe.isCraftingRecipe()
                    && depsDone && inBag && s.station != null && state.openCraftingPos.equals(s.station.pos);
            pending.add(new SchedulingSnapshot.PendingStageView(
                    s.stageIndex, s, depsDone, true, s.station, 1, inBag, false, true, false, "",
                    missing, s.recipe.durationTicks, plan.getCriticalPathTicks(s.stageIndex),
                    s.runsIndependently() ? s.recipe.durationTicks : 0L,
                    0, 0, false, plan.dependencyLayer(s.stageIndex), 0.0D, openCandidate));
        }

        return new SchedulingSnapshot(
                plan, state.currentTick, state.playerPos, state.freeBagSlots, state.runningMachineCount,
                8, false, false, 0, 0, state.openCraftingPos, -1, -1, null, true,
                state.bagStock, state.bagStock, state.chestStocks, running, pending,
                depositChestPos, state.depositableBagSlots, state.completedStages);
    }
}
