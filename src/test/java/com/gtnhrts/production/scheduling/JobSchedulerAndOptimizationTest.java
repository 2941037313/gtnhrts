package com.gtnhrts.production.scheduling;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 纯决策调度层（{@code com.gtnhrts.production.scheduling}）全链路单元测试：
 * <ol>
 *   <li>蒸汽锻造锤确定性节拍与 64 输出槽满溢预掏空（{@link MachineTimingModel}）；</li>
 *   <li>机器加工期提前备齐下游静态非在途原料并朝最快完工机器候命（{@link SupplyBatchPlanner#planIdlePrepareAhead}）；</li>
 *   <li>{@link HeuristicJobScheduler} 主调度闭环核心优先级（{@code PRE_EMPTY_OUTPUT}、{@code REFILL_PRIORITY}、
 *       {@code CRITICAL_PATH}、{@code REUSE_OPEN_GRID}、{@code CONTINUE_FETCH}、{@code PARALLEL_START}、
 *       {@code SMELTERY_TOP_UP}、{@code PREPARE_AHEAD} 与 {@code WaitIdle}）。</li>
 * </ol>
 */
class JobSchedulerAndOptimizationTest {

    private static final ItemKey IRON_NUGGET = ItemKey.of("minecraft:gold_nugget");
    private static final ItemKey WROUGHT_INGOT = ItemKey.of("gregtech:gt.metaitem.01:11304");
    private static final ItemKey WROUGHT_PLATE = ItemKey.of("gregtech:gt.metaitem.01:17304");
    private static final ItemKey COPPER_PLATE = ItemKey.of("gregtech:gt.metaitem.01:17035");
    private static final ItemKey HAMMER_TOOL = ItemKey.of("gregtech:gt.metatool.01:12");
    private static final ItemKey WRENCH_TOOL = ItemKey.of("gregtech:gt.metatool.01:16");
    private static final ItemKey BOILER = ItemKey.of("gregtech:gt.blockmachines:100");

    @Test
    void steamForgeHammerIsDeterministicAndPreEmptiesBefore64SlotChoke() {
        assertTrue(MachineTimingModel.isDeterministicSteamMachine(
                "gt.recipe.hammer", false, false, true, false, false));
        assertTrue(MachineTimingModel.isDeterministicSteamMachine(
                "gt.recipe.alloy_smelter", false, false, false, true, false));
        assertFalse(MachineTimingModel.isDeterministicSteamMachine(
                "gt.recipe.hammer", true, false, true, false, false),
                "产出流体的配方不应走固体蒸汽节拍");
        assertFalse(MachineTimingModel.isDeterministicSteamMachine(
                "gt.recipe.hammer", false, false, false, false, false),
                "电力机器不应走蒸汽机无轮询节拍");

        // 锻铁 3->2 配方（primaryOutputCount = 2），一次塞入 128 批（总产出 256 个 > 64 单槽上限）：
        // 单槽最多容纳 64 / 2 = 32 批；每批青铜锻造锤 32 tick -> 32 * 32 = 1024 tick 满槽。
        // 应在 visitTick(100) + 1024 - 12 = 1112 tick 提前触发 PRE_EMPTY，消除满 64 堵死与 15s 盲轮询。
        MachineTimingModel.WaveSchedule saturating = MachineTimingModel.computeSteamWaveSchedule(
                100L, 128, 0, 2, true, 1, 32);
        assertTrue(saturating.willSaturateOutputSlot());
        assertEquals(32, saturating.waveBatches());
        assertEquals(1124L, saturating.waveEndTick());
        assertEquals(1112L, saturating.activeDeadlineTick());

        // 末波仅剩 20 批（总产出 40 个 <= 64 单槽上限）：不会满槽堵死，死线保持 waveEnd + 60 兜底
        MachineTimingModel.WaveSchedule finalWave = MachineTimingModel.computeSteamWaveSchedule(
                2000L, 128, 216, 2, true, 1, 32);
        assertFalse(finalWave.willSaturateOutputSlot());
        assertEquals(20, finalWave.waveBatches());
        assertEquals(2000L + 20L * 32L, finalWave.waveEndTick());
        assertEquals(2000L + 20L * 32L + 60L, finalWave.activeDeadlineTick());
    }

    @Test
    void idlePrepareAheadFetchesStaticDownstreamSuppliesExcludesInFlightOutputsAndStandbysNearSoonestMachine() {
        RecipeStep smeltStep = new RecipeStep(
                "smelt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                List.of(IngredientSpec.consumed(IRON_NUGGET, 9)), List.of(), false,
                WROUGHT_INGOT, 1, List.of());
        RecipeStep hammerStep = new RecipeStep(
                "hammer", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer", 1, -1, 32,
                List.of(IngredientSpec.consumed(WROUGHT_INGOT, 3)), List.of(), false,
                WROUGHT_PLATE, 2, List.of());
        RecipeStep craftBoiler = new RecipeStep(
                "craft_boiler", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(
                        IngredientSpec.consumed(WROUGHT_PLATE, 4),
                        IngredientSpec.consumed(COPPER_PLATE, 6),
                        IngredientSpec.nonConsumedCatalyst(HAMMER_TOOL),
                        IngredientSpec.nonConsumedCatalyst(WRENCH_TOOL)),
                List.of(), false,
                BOILER, 1, List.of());

        BlockPos3 furnacePos = new BlockPos3(20, 64, 0);
        BlockPos3 hammerPos = new BlockPos3(8, 64, 4);
        BlockPos3 tablePos = new BlockPos3(4, 64, 4);
        BlockPos3 chestPos = new BlockPos3(2, 64, 0);

        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(
                0, smeltStep, WorldStation.vanillaFurnace(furnacePos), 6, 6,
                Map.of(IRON_NUGGET, 54), List.of());
        ProductionPlan.PlannedStage s1 = new ProductionPlan.PlannedStage(
                1, hammerStep, WorldStation.gtMachine(hammerPos, "gt.recipe.hammer", "Bronze Forge Hammer", 1, 102, -1),
                2, 4, Map.of(WROUGHT_INGOT, 6), List.of(), Set.of(0));
        ProductionPlan.PlannedStage s2 = new ProductionPlan.PlannedStage(
                2, craftBoiler, WorldStation.craftingStation(tablePos, "Crafting Table"),
                1, 1, Map.of(WROUGHT_PLATE, 4, COPPER_PLATE, 6),
                List.of(HAMMER_TOOL, WRENCH_TOOL), Set.of(1));

        ProductionPlan plan = ProductionPlan.ok(BOILER, 1, List.of(s0, s1, s2), Map.of(), Map.of(), null);

        SchedulingSnapshot.RunningMachineView runFurnace = new SchedulingSnapshot.RunningMachineView(
                0, s0, s0.station, furnacePos, true, false, false, false, false, false,
                false, false, 1, 420L, 420L, 0L, false, false, 0, 10.0);
        SchedulingSnapshot.RunningMachineView runHammer = new SchedulingSnapshot.RunningMachineView(
                1, s1, s1.station, hammerPos, true, false, false, false, false, false,
                false, false, 1, 150L, 150L, 0L, false, false, 0, 5.0);

        SchedulingSnapshot.PendingStageView downstreamPending = new SchedulingSnapshot.PendingStageView(
                2, s2, false, true, s2.station, 1, false, false, false, false, "",
                Map.of(WROUGHT_PLATE, 4, COPPER_PLATE, 6, HAMMER_TOOL, 1, WRENCH_TOOL, 1),
                20L, 20L, 0L, 0, 0, true, 2, 3.0, false);

        SchedulingSnapshot snapshot = new SchedulingSnapshot(
                plan,
                100L,
                new BlockPos3(0, 64, 0),
                18,
                2,
                8,
                false,
                false,
                0,
                0,
                null,
                -1,
                -1,
                null,
                true,
                Map.of(),
                Map.of(COPPER_PLATE, 12, HAMMER_TOOL, 1, WRENCH_TOOL, 1, WROUGHT_PLATE, 10),
                Map.of(chestPos, Map.of(COPPER_PLATE, 12, HAMMER_TOOL, 1, WRENCH_TOOL, 1, WROUGHT_PLATE, 10)),
                List.of(runFurnace, runHammer),
                List.of(downstreamPending));

        IJobScheduler scheduler = new HeuristicJobScheduler();
        DispatchIntent intent = scheduler.decide(snapshot);

        DispatchIntent.FetchSupplies fetch = assertInstanceOf(DispatchIntent.FetchSupplies.class, intent);
        assertTrue(fetch.prepareAhead(), "机器全忙窗口应产出 prepareAhead=true 的提前备料工单");
        assertEquals(chestPos, fetch.storagePos());
        assertEquals(2, fetch.primaryStageIndex());
        assertEquals(hammerPos, fetch.nextTargetHint(), "取完料后应朝最快完工的锻造锤坐标候命");
        assertEquals("PREPARE_AHEAD", fetch.trace().selectedRule());

        assertEquals(6, fetch.itemsToTake().get(COPPER_PLATE));
        assertEquals(1, fetch.itemsToTake().get(HAMMER_TOOL));
        assertEquals(1, fetch.itemsToTake().get(WRENCH_TOOL));
        assertFalse(fetch.itemsToTake().containsKey(WROUGHT_PLATE), "严禁提前去箱子误拿上游正在烧制的在途半成品");
    }

    @Test
    void heuristicSchedulerPrioritizesPreEmptyAndFallsBackToExactWakeWaitIdle() {
        RecipeStep hammerStep = new RecipeStep(
                "hammer", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer", 1, -1, 32,
                List.of(IngredientSpec.consumed(WROUGHT_INGOT, 3)), List.of(), false,
                WROUGHT_PLATE, 2, List.of());
        BlockPos3 hammerPos = new BlockPos3(6, 64, 0);
        WorldStation hammer = WorldStation.gtMachine(hammerPos, "gt.recipe.hammer", "Bronze Forge Hammer", 1, 102, -1);
        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(
                0, hammerStep, hammer, 64, 128, Map.of(WROUGHT_INGOT, 192), List.of());
        ProductionPlan plan = ProductionPlan.ok(WROUGHT_PLATE, 128, List.of(s0), Map.of(), Map.of(), null);

        SchedulingSnapshot.RunningMachineView duePreEmpty = new SchedulingSnapshot.RunningMachineView(
                0, s0, hammer, hammerPos, true, false, true, true, true, true,
                false, false, 1, 1112L, 2148L, 0L, false, false, 0, 1.0);
        SchedulingSnapshot snapPreEmpty = new SchedulingSnapshot(
                plan, 1112L, new BlockPos3(0, 64, 0), 20, 1, 8, false, false, 0, 0, null, -1, -1, null, false,
                Map.of(), Map.of(), Map.of(), List.of(duePreEmpty), List.of());

        IJobScheduler scheduler = new HeuristicJobScheduler();
        DispatchIntent preEmptyIntent = scheduler.decide(snapPreEmpty);
        DispatchIntent.VisitMachine visit = assertInstanceOf(DispatchIntent.VisitMachine.class, preEmptyIntent);
        assertEquals(DispatchIntent.VisitMode.PRE_EMPTY, visit.mode());
        assertEquals("PRE_EMPTY_OUTPUT", visit.trace().selectedRule());

        SchedulingSnapshot.RunningMachineView stillRunning = new SchedulingSnapshot.RunningMachineView(
                0, s0, hammer, hammerPos, true, false, false, false, false, false,
                false, false, 1, 2148L, 2148L, 0L, false, false, 64, 1.0);
        SchedulingSnapshot snapWait = new SchedulingSnapshot(
                plan, 1130L, hammerPos, 19, 1, 8, false, false, 0, 0, null, -1, -1, null, false,
                Map.of(), Map.of(), Map.of(), List.of(stillRunning), List.of());

        DispatchIntent waitIntent = scheduler.decide(snapWait);
        DispatchIntent.WaitIdle wait = assertInstanceOf(DispatchIntent.WaitIdle.class, waitIntent);
        assertEquals(2148L, wait.wakeUpJobTick());
        assertEquals(hammerPos, wait.standbyPos());
        assertEquals("WAITING_MACHINES", wait.waitReason());
    }

    @Test
    void heuristicSchedulerHonorsCriticalPathOpenGridStickyFetchAndSmelteryTopUp() {
        RecipeStep hammerStep = new RecipeStep(
                "hammer", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer", 1, -1, 300,
                List.of(IngredientSpec.consumed(WROUGHT_INGOT, 3)), List.of(), false,
                WROUGHT_PLATE, 2, List.of());
        RecipeStep craftStep = new RecipeStep(
                "craft_plate", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 20,
                List.of(IngredientSpec.consumed(WROUGHT_INGOT, 2)), List.of(), false,
                COPPER_PLATE, 1, List.of());
        BlockPos3 hammerPos = new BlockPos3(15, 64, 0);
        BlockPos3 tablePos = new BlockPos3(3, 64, 0);
        WorldStation hammer = WorldStation.gtMachine(hammerPos, "gt.recipe.hammer", "Forge Hammer", 1, 102, -1);
        WorldStation table = WorldStation.craftingStation(tablePos, "Crafting Table");

        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(
                0, hammerStep, hammer, 4, 8, Map.of(WROUGHT_INGOT, 12), List.of());
        ProductionPlan.PlannedStage s1 = new ProductionPlan.PlannedStage(
                1, craftStep, table, 1, 1, Map.of(WROUGHT_INGOT, 2), List.of());
        ProductionPlan plan = ProductionPlan.ok(BOILER, 1, List.of(s0, s1), Map.of(), Map.of(), null);

        IJobScheduler scheduler = new HeuristicJobScheduler();

        // 1. CRITICAL_PATH 优先于普通已开工作台复用
        SchedulingSnapshot.PendingStageView longMachine = new SchedulingSnapshot.PendingStageView(
                0, s0, true, true, hammer, 1, true, false, true, false, "",
                Map.of(), 1200L, 1200L, 1200L, 0, 0, false, 0, -500.0, false);
        SchedulingSnapshot.PendingStageView openGridCraft = new SchedulingSnapshot.PendingStageView(
                1, s1, true, true, table, 1, true, false, true, false, "",
                Map.of(), 20L, 0L, 0L, 0, 0, false, -1, -1800.0, true);
        SchedulingSnapshot snapCritical = new SchedulingSnapshot(
                plan, 10L, tablePos, 20, 0, 8, false, false, 0, 0, tablePos, -1, -1, null, false,
                Map.of(), Map.of(), Map.of(), List.of(), List.of(longMachine, openGridCraft));

        var busy = new SchedulingSnapshot(
                plan, 10L, tablePos, 20, 0, 8, false, false, 0, 0, null, -1, -1, null, true,
                Map.of(WROUGHT_INGOT, 12), Map.of(), Map.of(), List.of(), List.of(longMachine),
                null, 0, java.util.Set.of(), new SchedulingSnapshot.QueueContext(
                        Map.of(WROUGHT_INGOT, 12), Map.of(WROUGHT_INGOT, 12), true, 8, java.util.Set.of(WROUGHT_INGOT)), Map.of());
        assertEquals(8, busy.runningMachineCount());
        assertFalse(busy.allowPrepareAhead());
        assertTrue(busy.inFlightOrFutureStageOutputs(java.util.Set.of()).contains(WROUGHT_INGOT));
        assertInstanceOf(DispatchIntent.WaitIdle.class, scheduler.decide(busy));
        assertInstanceOf(DispatchIntent.WaitIdle.class,
                new com.gtnhrts.production.scheduling.constraint.ConstraintSpacePlanner().decide(busy));

        DispatchIntent criticalIntent = scheduler.decide(snapCritical);
        DispatchIntent.VisitMachine loadMachine = assertInstanceOf(DispatchIntent.VisitMachine.class, criticalIntent);
        assertEquals(0, loadMachine.stageIndex());
        assertEquals(DispatchIntent.VisitMode.LOAD, loadMachine.mode());
        assertEquals("CRITICAL_PATH", loadMachine.trace().selectedRule());

        // 2. 若已开工作台工序释放桶位（bucketSlotGrowth < 0），优先 REUSE_OPEN_GRID 腾格
        SchedulingSnapshot.PendingStageView bucketFreeingOpenCraft = new SchedulingSnapshot.PendingStageView(
                1, s1, true, true, table, 1, true, false, true, false, "",
                Map.of(), 20L, 0L, 0L, -1, -2, false, -1, -1800.0, true);
        SchedulingSnapshot snapOpenGrid = new SchedulingSnapshot(
                plan, 10L, tablePos, 20, 0, 8, false, false, 0, 0, tablePos, -1, -1, null, false,
                Map.of(), Map.of(), Map.of(), List.of(), List.of(longMachine, bucketFreeingOpenCraft));
        DispatchIntent reuseIntent = scheduler.decide(snapOpenGrid);
        DispatchIntent.CraftStage craftIntent = assertInstanceOf(DispatchIntent.CraftStage.class, reuseIntent);
        assertEquals(1, craftIntent.stageIndex());
        assertTrue(craftIntent.reuseOpenWindow());
        assertEquals("REUSE_OPEN_GRID", craftIntent.trace().selectedRule());

        // 3. CONTINUE_FETCH 锁定粘性取物工序，防止被其他并行工序半路截胡
        SchedulingSnapshot snapSticky = new SchedulingSnapshot(
                plan, 10L, new BlockPos3(0, 64, 0), 20, 0, 8, false, false, 0, 0, null, 1, -1, null, false,
                Map.of(), Map.of(), Map.of(), List.of(), List.of(longMachine, openGridCraft));
        DispatchIntent stickyIntent = scheduler.decide(snapSticky);
        DispatchIntent.CraftStage stickyCraft = assertInstanceOf(DispatchIntent.CraftStage.class, stickyIntent);
        assertEquals(1, stickyCraft.stageIndex());
        assertEquals("CONTINUE_FETCH", stickyCraft.trace().selectedRule());

        // 4. SMELTERY_TOP_UP 在无其他到期机器时补投下一波匠魂冶炼炉原料
        BlockPos3 smelteryPos = new BlockPos3(12, 64, 12);
        SchedulingSnapshot snapSmeltery = new SchedulingSnapshot(
                plan, 50L, new BlockPos3(0, 64, 0), 20, 0, 8, false, false, 0, 0, null, -1, 0, smelteryPos, false,
                Map.of(), Map.of(), Map.of(), List.of(), List.of());
        DispatchIntent smelteryIntent = scheduler.decide(snapSmeltery);
        DispatchIntent.VisitMachine smelteryTopUp = assertInstanceOf(DispatchIntent.VisitMachine.class, smelteryIntent);
        assertEquals(0, smelteryTopUp.stageIndex());
        assertEquals(DispatchIntent.VisitMode.REFILL, smelteryTopUp.mode());
        assertEquals(smelteryPos, smelteryTopUp.nextTargetHint());
        assertEquals("SMELTERY_TOP_UP", smelteryTopUp.trace().selectedRule());
    }
}
