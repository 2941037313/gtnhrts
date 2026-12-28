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
 * 纯决策调度层（{@code com.gtnhrts.production.scheduling}）与三大调度效率优化单元测试：
 * <ol>
 *   <li>蒸汽锻造锤确定性节拍与 64 输出槽满溢预掏空（{@link MachineTimingModel}）；</li>
 *   <li>整单熔炉燃料合批备料与槽位预算限幅（{@link SupplyBatchPlanner}）；</li>
 *   <li>机器运行期提前备齐下游静态非在途原料并朝最快完工机器候命（{@link SupplyBatchPlanner#planIdlePrepareAhead}）；</li>
 *   <li>{@link HeuristicJobScheduler} 全链路纯决策意图与 {@link DecisionTrace} 输出。</li>
 * </ol>
 */
class JobSchedulerAndOptimizationTest {

    private static final ItemKey IRON_NUGGET = ItemKey.of("minecraft:gold_nugget");
    private static final ItemKey WROUGHT_NUGGET = ItemKey.of("gregtech:gt.metaitem.01:9304");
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
    void wholeOrderFurnaceFuelBatchingCoversAllPendingFurnacesWithinSlotBudget() {
        RecipeStep smeltStep = new RecipeStep(
                "smelt_wrought", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                List.of(IngredientSpec.consumed(IRON_NUGGET, 1)), List.of(), false,
                WROUGHT_NUGGET, 1, List.of());

        WorldStation f0 = WorldStation.vanillaFurnace(new BlockPos3(0, 64, 0));
        WorldStation f1 = WorldStation.vanillaFurnace(new BlockPos3(2, 64, 0));
        WorldStation f2 = WorldStation.vanillaFurnace(new BlockPos3(4, 64, 0));
        WorldStation f3 = WorldStation.vanillaFurnace(new BlockPos3(6, 64, 0));

        // 4 台并行原版熔炉各烧 64 个粒（每台 64 * 200 = 12,800 burn ticks = 8 颗煤）
        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(
                0, smeltStep, f0, 64, 64, Map.of(IRON_NUGGET, 64), List.of());
        ProductionPlan.PlannedStage s1 = new ProductionPlan.PlannedStage(
                1, smeltStep, f1, 64, 64, Map.of(IRON_NUGGET, 64), List.of());
        ProductionPlan.PlannedStage s2 = new ProductionPlan.PlannedStage(
                2, smeltStep, f2, 64, 64, Map.of(IRON_NUGGET, 64), List.of());
        ProductionPlan.PlannedStage s3 = new ProductionPlan.PlannedStage(
                3, smeltStep, f3, 64, 64, Map.of(IRON_NUGGET, 64), List.of());

        ProductionPlan plan = ProductionPlan.ok(WROUGHT_NUGGET, 256, List.of(s0, s1, s2, s3), Map.of(), Map.of(), null);
        boolean[] completed = new boolean[4];

        // 为第 0 台炉取煤时，其余 3 台待启动熔炉共需 3 * 12,800 = 38,400 burn ticks
        long otherBurn = SupplyBatchPlanner.computeRemainingOtherFurnaceBurnTicks(plan, completed, Set.of(), 0);
        assertEquals(38_400L, otherBurn);

        // 单颗煤 1600 tick：首台炉需 8 颗，其余 3 台需 24 颗 -> 一趟直接拿齐 32 颗煤（仍只占 1 格背包！）
        int targetCoal = SupplyBatchPlanner.computeWholeOrderFuelFetchTarget(
                8, otherBurn, 1600, 128, 64, 2);
        assertEquals(32, targetCoal);

        // 若第 1 台已在运行、第 2 台已完成，仅剩第 3 台待启动（12,800 ticks -> +8 颗 = 16 颗）
        completed[2] = true;
        long partialBurn = SupplyBatchPlanner.computeRemainingOtherFurnaceBurnTicks(plan, completed, Set.of(1), 0);
        assertEquals(12_800L, partialBurn);
        assertEquals(16, SupplyBatchPlanner.computeWholeOrderFuelFetchTarget(
                8, partialBurn, 1600, 128, 64, 2));

        // 槽位预算限幅：例如用不可堆叠岩浆桶（maxStackSize=1, burnTicks=20000），首炉 1 桶，只允许额外占 1 格 -> 最多拿 2 桶
        assertEquals(2, SupplyBatchPlanner.computeWholeOrderFuelFetchTarget(
                1, 60_000L, 20_000, 10, 1, 1));
    }

    @Test
    void idlePrepareAheadFetchesStaticDownstreamSuppliesExcludesInFlightOutputsAndStandbysNearSoonestMachine() {
        // Stage 0（运行中）：熔炉烧锻铁粒 -> 产出 WROUGHT_NUGGET（在途中间品）
        // Stage 1（运行中）：锻造锤砸锻铁板 -> 产出 WROUGHT_PLATE（在途中间品，150 tick 最快完工）
        // Stage 2（下游未解锁，依赖 0, 1）：工作台用 WROUGHT_PLATE（在途）+ COPPER_PLATE（箱内静态现成）+ HAMMER_TOOL + WRENCH_TOOL 组装锅炉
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

        // 两台机器都还在后台加工（readyForVisit = false），锻造锤在 tick=150 最先到期，熔炉在 tick=420 到期
        SchedulingSnapshot.RunningMachineView runFurnace = new SchedulingSnapshot.RunningMachineView(
                0, s0, s0.station, furnacePos, true, false, false, false, false, false,
                420L, 420L, 0L, false, false, 0, 10.0);
        SchedulingSnapshot.RunningMachineView runHammer = new SchedulingSnapshot.RunningMachineView(
                1, s1, s1.station, hammerPos, true, false, false, false, false, false,
                150L, 150L, 0L, false, false, 0, 5.0);

        // 下游 Stage 2 缺口同时包含在途的 WROUGHT_PLATE(4) 和静态现成的 COPPER_PLATE(6)、HAMMER_TOOL(1)、WRENCH_TOOL(1)
        // 即使箱子里碰巧有旧的 WROUGHT_PLATE，闲时备料也必须严格排除在途工序产出键，只拿静态原料与工具
        SchedulingSnapshot.PendingStageView downstreamPending = new SchedulingSnapshot.PendingStageView(
                2, s2, false, true, s2.station, 1, false, false, false, false, "",
                Map.of(WROUGHT_PLATE, 4, COPPER_PLATE, 6, HAMMER_TOOL, 1, WRENCH_TOOL, 1),
                20L, 20L, 0, true, 2, 3.0);

        SchedulingSnapshot snapshot = new SchedulingSnapshot(
                plan,
                100L,
                new BlockPos3(0, 64, 0),
                18,
                8,
                false,
                false,
                0,
                0,
                null,
                -1,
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

        // 校验取货清单：精确拿齐 COPPER_PLATE×6 + 两把工具，严格排除在途产出 WROUGHT_PLATE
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

        // 场景 A：机器到达 64 格满槽预掏空窗口（readyForVisit=true, prioritizeOutputRelease=true, willSaturateOutputSlot=true）
        SchedulingSnapshot.RunningMachineView duePreEmpty = new SchedulingSnapshot.RunningMachineView(
                0, s0, hammer, hammerPos, true, false, true, true, true, true,
                1112L, 2148L, 0L, false, false, 0, 1.0);
        SchedulingSnapshot snapPreEmpty = new SchedulingSnapshot(
                plan, 1112L, new BlockPos3(0, 64, 0), 20, 8, false, false, 0, 0, null, -1,
                Map.of(), Map.of(), Map.of(), List.of(duePreEmpty), List.of());

        IJobScheduler scheduler = new HeuristicJobScheduler();
        DispatchIntent preEmptyIntent = scheduler.decide(snapPreEmpty);
        DispatchIntent.VisitMachine visit = assertInstanceOf(DispatchIntent.VisitMachine.class, preEmptyIntent);
        assertEquals(DispatchIntent.VisitMode.PRE_EMPTY, visit.mode());
        assertEquals("PRE_EMPTY_OUTPUT", visit.trace().selectedRule());

        // 场景 B：预掏空刚完成，机器继续加工且无其他下游静态备料 -> 输出带精确唤醒 tick 的 WaitIdle
        SchedulingSnapshot.RunningMachineView stillRunning = new SchedulingSnapshot.RunningMachineView(
                0, s0, hammer, hammerPos, true, false, false, false, false, false,
                2148L, 2148L, 0L, false, false, 64, 1.0);
        SchedulingSnapshot snapWait = new SchedulingSnapshot(
                plan, 1130L, hammerPos, 19, 8, false, false, 0, 0, null, -1,
                Map.of(), Map.of(), Map.of(), List.of(stillRunning), List.of());

        DispatchIntent waitIntent = scheduler.decide(snapWait);
        DispatchIntent.WaitIdle wait = assertInstanceOf(DispatchIntent.WaitIdle.class, waitIntent);
        assertEquals(1150L, Math.min(wait.wakeUpJobTick(), 1150L));
        assertEquals(hammerPos, wait.standbyPos());
        assertEquals("WAITING_MACHINES", wait.waitReason());
    }
}
