package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0 路径修复：跨阶段预取需求口径（站点燃料/共享维护工具/运行中 top-up）、跨箱放宽门、
 * 燃料预留边界与热物品/水桶安全回归的纯逻辑单测。
 */
class UpcomingDemandPlannerTest {
    private static final ItemKey IRON_ORE = ItemKey.of("test:iron_ore");
    private static final ItemKey IRON_INGOT = ItemKey.of("test:iron_ingot");
    /** 木炭：minecraft:coal 的 meta=1，与原版炉候选 minecraft:coal 通配匹配。 */
    private static final ItemKey COAL = ItemKey.of("minecraft:coal", 1, "Charcoal");
    private static final ItemKey PLANKS = ItemKey.of("minecraft:planks", 0, "Planks");
    private static final ItemKey HOT_INGOT = ItemKey.of("gregtech:gt.metaitem.01", 12000);
    private static final ItemKey WATER_BUCKET = ItemKey.of("minecraft:water_bucket", 0, "Water Bucket");
    private static final ItemKey TOOLBOX = ItemKey.of("gregtech:gt.Item_Toolbox", ItemKey.WILDCARD_META,
            "GT Maintenance Toolbox");

    private static final int COAL_BURN_TICKS = 1600;
    private static final int PLANK_BURN_TICKS = 300;

    private static PlannedStage smeltStage(int index, int batches) {
        RecipeStep recipe = new RecipeStep("smelt-" + index, RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(IRON_ORE, 1)), Collections.emptyList(),
                false, IRON_INGOT, 1, Collections.emptyList());
        WorldStation furnace = WorldStation.vanillaFurnace(new BlockPos3(index, 4, 0));
        return new PlannedStage(index, recipe, furnace, batches, batches,
                Collections.singletonMap(IRON_ORE, batches), Collections.emptyList());
    }

    private static List<PlannedStage> smeltStages(int... batches) {
        List<PlannedStage> stages = new ArrayList<>();
        for (int i = 0; i < batches.length; i++) {
            stages.add(smeltStage(i, batches[i]));
        }
        return stages;
    }

    private static List<Integer> burnTicks(List<PlannedStage> stages) {
        List<Integer> out = new ArrayList<>();
        for (PlannedStage stage : stages) {
            out.add(StageSupplies.upcomingFurnaceBurnTicks(stage));
        }
        return out;
    }

    private static Map<Integer, Map<ItemKey, Integer>> perStageHold(StageSupplies.UpcomingFuelPlan plan) {
        Map<Integer, Map<ItemKey, Integer>> hold = new LinkedHashMap<>();
        for (int i = 0; i < plan.perStage.size(); i++) {
            hold.put(i, plan.perStage.get(i));
        }
        return hold;
    }

    /** 5 台同配方兄弟熔炉（4+3+3+3+3 批）的首开预取必须一次算足 5 个煤，而不是当前 stage 的 1 个。 */
    @Test
    void fiveSiblingFurnacesPrefetchFullCoalNeed() {
        List<PlannedStage> stages = smeltStages(4, 3, 3, 3, 3);
        List<Integer> burns = burnTicks(stages);
        assertEquals(List.of(800, 600, 600, 600, 600), burns);

        StageSupplies.UpcomingFuelPlan plan = StageSupplies.planUpcomingFurnaceFuel(
                burns, Collections.emptyList(),
                List.of(new StageSupplies.FuelStack(COAL, 64, COAL_BURN_TICKS)));
        assertEquals(5, plan.prefetchDemand.get(COAL).intValue(), "5 台炉的总煤需求应为 5 而不是 1");
        assertEquals(5, plan.perStage.size());
        for (Map<ItemKey, Integer> need : plan.perStage) {
            assertEquals(1, need.get(COAL).intValue());
        }

        Map<ItemKey, Integer> chest = new LinkedHashMap<>();
        chest.put(COAL, 64);
        chest.put(IRON_ORE, 16);
        UpcomingDemandPlanner.DemandContext ctx = new UpcomingDemandPlanner.DemandContext(
                stages, new boolean[5], Collections.emptyMap(), (stage, key, raw) -> raw,
                plan.prefetchDemand, Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), chest);
        Map<ItemKey, Integer> ready = UpcomingDemandPlanner.accumulateUpcomingDemand(ctx, 0, true);
        assertEquals(5, ready.get(COAL).intValue());
        assertEquals(16, ready.get(IRON_ORE).intValue());

        // 煤已在本箱的取物清单里（当前 stage mandatory=1）时，既有键扩展同样要补足未来 4 台炉的需求。
        Map<ItemKey, Integer> existing = UpcomingDemandPlanner.accumulateUpcomingDemandForExistingKeys(
                ctx, Set.of(COAL));
        assertEquals(Collections.singletonMap(COAL, 5), existing);

        // 燃料总量只在就绪 pass 并入一次，future pass 不能重复累加。
        Map<ItemKey, Integer> future = UpcomingDemandPlanner.accumulateUpcomingDemand(ctx, 0, false);
        assertFalse(future.containsKey(COAL));
    }

    /** 跨箱：当前 stage 的缺口没被本箱覆盖时，仍要把本箱可供的未来燃料顺路预取；空 batchList 不产生 fetch。 */
    @Test
    void crossChestStillPiggybacksFutureFuelWhenCurrentDeficitsAreUncovered() {
        List<PlannedStage> stages = smeltStages(4, 3, 3, 3, 3);
        StageSupplies.UpcomingFuelPlan plan = StageSupplies.planUpcomingFurnaceFuel(
                burnTicks(stages), Collections.emptyList(),
                List.of(new StageSupplies.FuelStack(COAL, 64, COAL_BURN_TICKS)));

        Map<ItemKey, Integer> batchList = new LinkedHashMap<>();
        batchList.put(COAL, 1);
        assertTrue(UpcomingDemandPlanner.shouldPiggybackPreFetch(batchList),
                "本箱只拿到当前 stage 的部分物料时仍允许预取本箱内的未来需求");
        assertFalse(UpcomingDemandPlanner.shouldPiggybackPreFetch(new LinkedHashMap<>()),
                "空 batchList 不应返回无意义 fetch");

        // 当前箱只有煤、没有当前 stage 尚缺的铁矿石：不能因为 coversCurrentDeficits=false 就放弃煤。
        UpcomingDemandPlanner.DemandContext ctx = new UpcomingDemandPlanner.DemandContext(
                stages, new boolean[5], Collections.emptyMap(), (stage, key, raw) -> raw,
                plan.prefetchDemand, Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), Collections.singletonMap(COAL, 64));
        Map<ItemKey, Integer> ready = UpcomingDemandPlanner.accumulateUpcomingDemand(ctx, 0, true);
        assertEquals(5, ready.get(COAL).intValue());
        assertFalse(ready.containsKey(IRON_ORE), "当前箱没有的当前缺口不能被算作已覆盖");
        Map<ItemKey, Integer> sameKey = UpcomingDemandPlanner.accumulateUpcomingDemandForExistingKeys(
                ctx, Set.of(COAL));
        assertEquals(5, sameKey.get(COAL).intValue());
    }

    /** 依赖链上的远期熔炉（尚未就绪）也要算入 future pass 的燃料，且不与就绪 pass 重复累加。 */
    @Test
    void futureDependentFurnaceFuelIsCountedOnceInFuturePass() {
        PlannedStage first = smeltStage(0, 4);
        RecipeStep recipe1 = new RecipeStep("smelt-1", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(IRON_ORE, 1)), Collections.emptyList(),
                false, IRON_INGOT, 1, Collections.emptyList());
        PlannedStage dependent = new PlannedStage(1, recipe1, WorldStation.vanillaFurnace(new BlockPos3(1, 4, 0)),
                3, 3, Collections.singletonMap(IRON_ORE, 3), Collections.emptyList(), Set.of(0));
        List<PlannedStage> stages = List.of(first, dependent);
        StageSupplies.UpcomingFuelPlan plan = StageSupplies.planUpcomingFurnaceFuel(
                burnTicks(stages), Collections.emptyList(),
                List.of(new StageSupplies.FuelStack(COAL, 64, COAL_BURN_TICKS)));
        assertEquals(2, plan.prefetchDemand.get(COAL).intValue());

        Map<ItemKey, Integer> chest = new LinkedHashMap<>();
        chest.put(COAL, 64);
        chest.put(IRON_ORE, 16);
        // stage0 就绪、stage1 依赖 stage0（尚未就绪）：按 ProductionJob 的拆分口径，各占一个 pass。
        Map<ItemKey, Integer> nearReadyFuel = new LinkedHashMap<>();
        nearReadyFuel.put(COAL, plan.perStage.get(0).get(COAL));
        Map<ItemKey, Integer> futureFuel = new LinkedHashMap<>();
        futureFuel.put(COAL, plan.perStage.get(1).get(COAL));
        UpcomingDemandPlanner.DemandContext ctx = new UpcomingDemandPlanner.DemandContext(
                stages, new boolean[2], Collections.emptyMap(), (stage, key, raw) -> raw,
                nearReadyFuel, futureFuel, Collections.emptyMap(), Collections.emptyMap(), chest);

        Map<ItemKey, Integer> ready = UpcomingDemandPlanner.accumulateUpcomingDemand(ctx, 0, true);
        assertEquals(1, ready.get(COAL).intValue(), "就绪 pass 只算 stage0 的 1 个煤");
        assertEquals(4, ready.get(IRON_ORE).intValue());
        Map<ItemKey, Integer> future = UpcomingDemandPlanner.accumulateUpcomingDemand(ctx, 0, false);
        assertEquals(1, future.get(COAL).intValue(), "future pass 只算尚未就绪的 stage1 的 1 个煤");
        assertEquals(3, future.get(IRON_ORE).intValue());
        Map<ItemKey, Integer> existing = UpcomingDemandPlanner.accumulateUpcomingDemandForExistingKeys(
                ctx, Set.of(COAL, IRON_ORE));
        assertEquals(2, existing.get(COAL).intValue());
        assertEquals(7, existing.get(IRON_ORE).intValue());
    }

    /** 运行中机器的剩余 top-up（按 topUpRequirements 限流口径）并入预取，且不重复计它的整段 consumedInputs。 */
    @Test
    void runningTopUpRemainderIsMergedWithoutDoubleCountingItsConsumedInputs() {
        PlannedStage runningStage = smeltStage(0, 4);
        PlannedStage nextStage = smeltStage(1, 3);
        ActiveMachineRun run = new ActiveMachineRun(runningStage, 0);
        run.remainingItemsToLoad.put(IRON_ORE, 2);
        run.remainingItemsToLoad.put(HOT_INGOT, 1);
        Map<Integer, ActiveMachineRun> running = new LinkedHashMap<>();
        running.put(0, run);
        Map<Integer, Map<ItemKey, Integer>> topUps = new LinkedHashMap<>();
        topUps.put(0, StageSupplies.topUpRequirements(run));
        assertEquals(2, topUps.get(0).get(IRON_ORE).intValue());

        Map<ItemKey, Integer> chest = new LinkedHashMap<>();
        chest.put(IRON_ORE, 64);
        chest.put(HOT_INGOT, 8);
        UpcomingDemandPlanner.DemandContext ctx = new UpcomingDemandPlanner.DemandContext(
                List.of(runningStage, nextStage), new boolean[2], running, (stage, key, raw) -> raw,
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(), topUps, chest);
        Map<ItemKey, Integer> ready = UpcomingDemandPlanner.accumulateUpcomingDemand(ctx, 1, true);
        // 运行中 stage 的整段 consumedInputs(4) 不重复计入；只并入剩余 top-up(2) + 未启动 stage 的需求(3)。
        assertEquals(5, ready.get(IRON_ORE).intValue());
        assertFalse(ready.containsKey(HOT_INGOT), "热物品不能提前预取，即使 running top-up 需要它");

        Map<ItemKey, Integer> sameKey = UpcomingDemandPlanner.accumulateUpcomingDemandForExistingKeys(
                ctx, Set.of(IRON_ORE));
        assertEquals(5, sameKey.get(IRON_ORE).intValue());
    }

    /** 站点燃料纳入 JobReservations：排除当前 stage 时只预留别的 stage，当前 stage 已取/将取的燃料不被自锁。 */
    @Test
    void fuelReservationsExcludeCurrentStageAndNeverSelfLockItsOwnFuel() {
        List<PlannedStage> stages = smeltStages(4, 3, 3, 3, 3);
        StageSupplies.UpcomingFuelPlan plan = StageSupplies.planUpcomingFurnaceFuel(
                burnTicks(stages), Collections.emptyList(),
                List.of(new StageSupplies.FuelStack(COAL, 64, COAL_BURN_TICKS)));
        ProductionPlan productionPlan = ProductionPlan.ok(IRON_INGOT, 16, stages, Map.of(), Map.of(), null);
        boolean[] completed = new boolean[5];
        Map<Integer, ActiveMachineRun> running = new LinkedHashMap<>();
        JobReservations reservations = new JobReservations(productionPlan, completed, running, perStageHold(plan));

        assertEquals(5, reservations.solidReservationsExcluding(-1).get(COAL).intValue());
        Map<ItemKey, Integer> others = reservations.solidReservationsExcluding(0);
        assertEquals(4, others.get(COAL).intValue(), "排除当前 stage 后只预留其余 4 台炉的煤");
        assertEquals(12, others.get(IRON_ORE).intValue());
        assertEquals(5, reservations.protectedIngredients().get(COAL).intValue());

        // stage 0 进入运行后，它自己的燃料预留不再生效（已经不是“未来燃料”），也不会被当成别处预留扣掉。
        ActiveMachineRun run0 = new ActiveMachineRun(stages.get(0), 0);
        running.put(0, run0);
        assertEquals(4, reservations.solidReservationsExcluding(-1).get(COAL).intValue());
        assertEquals(4, reservations.solidReservationsExcluding(0).get(COAL).intValue());

        // 其余阶段全部完成后，当前 stage 的燃料不再被任何“别处预留”扣掉。
        completed[1] = completed[2] = completed[3] = completed[4] = true;
        assertFalse(reservations.solidReservationsExcluding(0).containsKey(COAL));
    }

    /** 无隔热时热物品一律不提前预取；水/空桶保持仅当前 stage 取用；共享维护工具多 stage 只算 1 件。 */
    @Test
    void hotItemsWaterBucketsAndSharedToolsFollowSafetyPolicy() {
        assertFalse(UpcomingDemandPlanner.piggybackEligibleKey(HOT_INGOT));
        assertFalse(UpcomingDemandPlanner.piggybackEligibleKey(WATER_BUCKET));
        assertTrue(UpcomingDemandPlanner.piggybackEligibleKey(COAL));
        assertTrue(UpcomingDemandPlanner.piggybackEligibleKey(IRON_INGOT));

        RecipeStep recipe = new RecipeStep("mixed", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                List.of(IngredientSpec.consumed(IRON_INGOT, 1), IngredientSpec.consumed(HOT_INGOT, 1),
                        IngredientSpec.consumed(WATER_BUCKET, 1)),
                Collections.emptyList(), false, IRON_ORE, 1, Collections.emptyList());
        Map<ItemKey, Integer> inputs = new LinkedHashMap<>();
        inputs.put(IRON_INGOT, 1);
        inputs.put(HOT_INGOT, 1);
        inputs.put(WATER_BUCKET, 1);
        PlannedStage stage = new PlannedStage(0, recipe, null, 1, 1, inputs, Collections.emptyList());
        PlannedStage sibling = smeltStage(1, 1);

        Map<ItemKey, Integer> chest = new LinkedHashMap<>();
        chest.put(IRON_INGOT, 8);
        chest.put(HOT_INGOT, 8);
        chest.put(WATER_BUCKET, 8);
        chest.put(COAL, 8);
        chest.put(TOOLBOX, 1);
        Map<ItemKey, Integer> topUp = new LinkedHashMap<>();
        topUp.put(HOT_INGOT, 1);
        topUp.put(COAL, 1);
        Map<Integer, Map<ItemKey, Integer>> shared = new LinkedHashMap<>();
        shared.put(1, Collections.singletonMap(TOOLBOX, 1));
        shared.put(2, Collections.singletonMap(TOOLBOX, 1));
        Map<Integer, Map<ItemKey, Integer>> topUps = new LinkedHashMap<>();
        topUps.put(0, topUp);

        UpcomingDemandPlanner.DemandContext ctx = new UpcomingDemandPlanner.DemandContext(
                List.of(stage, sibling, sibling), new boolean[3], Collections.emptyMap(),
                (s, key, raw) -> raw, Collections.singletonMap(COAL, 2), Collections.emptyMap(),
                shared, topUps, chest);
        Map<ItemKey, Integer> demand = UpcomingDemandPlanner.accumulateUpcomingDemand(ctx, 0, true);
        assertEquals(1, demand.get(IRON_INGOT).intValue());
        assertFalse(demand.containsKey(HOT_INGOT), "无隔热时热物品不能提前预取");
        assertFalse(demand.containsKey(WATER_BUCKET), "水桶保持只服务当前 stage");
        assertEquals(3, demand.get(COAL).intValue(), "燃料 2 + 运行中 top-up 1 应合并");
        assertEquals(1, demand.get(TOOLBOX).intValue(), "可复用维护工具箱多 stage 不能重复相加");

        Map<ItemKey, Integer> existing = UpcomingDemandPlanner.accumulateUpcomingDemandForExistingKeys(
                ctx, Set.of(HOT_INGOT, WATER_BUCKET, IRON_INGOT, COAL, TOOLBOX));
        assertFalse(existing.containsKey(HOT_INGOT));
        assertFalse(existing.containsKey(WATER_BUCKET));
        assertEquals(1, existing.get(IRON_INGOT).intValue());
        assertEquals(3, existing.get(COAL).intValue());
        assertEquals(1, existing.get(TOOLBOX).intValue());
    }

    /** 随身燃料先按实际逐炉装载件数抵扣，避免把 1 个煤当成可覆盖多台炉的 1600 tick 余燃；不够的部分才从箱里取。 */
    @Test
    void carriedFuelOffsetsOnlyTheFuelActuallyConsumedPerStage() {
        List<Integer> burns = List.of(800, 600, 600, 600, 600);
        StageSupplies.UpcomingFuelPlan withCarry = StageSupplies.planUpcomingFurnaceFuel(
                burns, List.of(new StageSupplies.FuelStack(COAL, 3, COAL_BURN_TICKS)),
                List.of(new StageSupplies.FuelStack(COAL, 64, COAL_BURN_TICKS)));
        assertEquals(5, withCarry.prefetchDemand.get(COAL).intValue());
        for (Map<ItemKey, Integer> need : withCarry.perStage) {
            assertEquals(1, need.get(COAL).intValue());
        }
        int toFetchWithCarry = ProductionJob.ShoppingSweepPolicy.computePreFetchQuantity(
                3, 0, withCarry.prefetchDemand.get(COAL), 64, 64, false, 1, 10);
        assertEquals(2, toFetchWithCarry, "随身 3 个煤只覆盖 3 台炉，仍需从箱里取 2 个");

        StageSupplies.UpcomingFuelPlan fullyCarried = StageSupplies.planUpcomingFurnaceFuel(
                burns, List.of(new StageSupplies.FuelStack(COAL, 5, COAL_BURN_TICKS)),
                List.of(new StageSupplies.FuelStack(COAL, 64, COAL_BURN_TICKS)));
        assertEquals(5, fullyCarried.prefetchDemand.get(COAL).intValue());
        assertEquals(0, ProductionJob.ShoppingSweepPolicy.computePreFetchQuantity(
                5, 0, fullyCarried.prefetchDemand.get(COAL), 64, 64, false, 1, 10),
                "随身 5 个煤已够 5 台炉，不应再开箱取煤");

        // 木板每块只烧 300 tick：每台炉仍按 ceil(燃烧tick/300) 独立取料，不能按总 tick 向上取整。
        StageSupplies.UpcomingFuelPlan plankPlan = StageSupplies.planUpcomingFurnaceFuel(
                burns, List.of(new StageSupplies.FuelStack(PLANKS, 5, PLANK_BURN_TICKS)),
                List.of(new StageSupplies.FuelStack(PLANKS, 64, PLANK_BURN_TICKS)));
        assertEquals(11, plankPlan.prefetchDemand.get(PLANKS).intValue());
        assertEquals(3, plankPlan.perStage.get(0).get(PLANKS).intValue());
        assertEquals(2, plankPlan.perStage.get(1).get(PLANKS).intValue());
        assertEquals(2, plankPlan.perStage.get(2).get(PLANKS).intValue());
        assertEquals(6, ProductionJob.ShoppingSweepPolicy.computePreFetchQuantity(
                5, 0, plankPlan.prefetchDemand.get(PLANKS), 64, 64, false, 1, 10),
                "5 块随身木板先用完，剩余 6 块需从箱里取");
    }
}
