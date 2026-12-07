package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.execution.actions.CraftStationAction;
import com.gtnhrts.execution.actions.MultiblockProcessAction;
import com.gtnhrts.execution.actions.StorageDepositAction;
import com.gtnhrts.execution.actions.StorageFetchAction;
import com.gtnhrts.execution.gui.GuiClickDriver;
import com.gtnhrts.nei.NeiCraftingOverlayHelper;
import com.gtnhrts.recipe.IRecipeSource;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证合成可靠性、GUI 快速连点下的 NBT/工具保护、NEI 一对一与有序坐标匹配及偏移量恢复、
 * 2x2 随身零寻路合成规划、基于距离感知的 3x3 选台与并行分片、多输入仓常驻打开与最近邻路由、
 * 以及存储取物预算与腾空优先级的纯 Java 无头单元测试。
 */
class CraftReliabilityFixesTest {

    static class BaseMockOverlayHandler {
        protected int offsetx = 5;
        protected int offsety = 11;
    }

    static final class SubMockTinkersOverlayHandler extends BaseMockOverlayHandler {
        int getOx() {
            return offsetx;
        }

        int getOy() {
            return offsety;
        }
    }

    @Test
    void guiClickDriverFastBurstStopsBeforeNbtDamageableOrUnstackablePickup() {
        // 敏感物品分类器验证
        assertFalse(GuiClickDriver.CooldownPolicy.isSensitiveItem(false, false, 64));
        assertTrue(GuiClickDriver.CooldownPolicy.isSensitiveItem(true, false, 1), "Damageable GT tools are sensitive");
        assertTrue(GuiClickDriver.CooldownPolicy.isSensitiveItem(false, true, 64), "NBT-tagged IC2 items are sensitive");
        assertTrue(GuiClickDriver.CooldownPolicy.isSensitiveItem(false, false, 1), "Unstackable items are sensitive");

        // 普通可堆叠物品的合成格填充点击可安全突发连点至上限 MAX_FAST_CRAFT_BURST (24)
        assertTrue(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 1, 24, true, GuiClickDriver.MODE_PICKUP, 10, true, false));
        assertTrue(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 23, 24, true, GuiClickDriver.MODE_PICKUP, 3, false, false));
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 24, 24, true, GuiClickDriver.MODE_PICKUP, 3, false, false));

        // 关键保护：遇到队列中即将拾取 GT 工具 / IC2 电池 / 不可堆叠物品时，必须提前终止突发连点！
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 4, 24, true, GuiClickDriver.MODE_PICKUP, 15, true, true),
                "Fast burst must stop before picking up an NBT/damageable/unstackable item!");

        // 若首步已触碰敏感物品、光标正拿着敏感物品、点击模式非 PICKUP 或为丢弃操作(-999)，同样禁止突发连点
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, true, false, 1, 24, true, GuiClickDriver.MODE_PICKUP, 2, false, false));
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, true, 1, 24, true, GuiClickDriver.MODE_PICKUP, 2, false, false));
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 1, 24, true, GuiClickDriver.MODE_SHIFT_CLICK, 0, true, false));
        assertFalse(GuiClickDriver.CooldownPolicy.canContinueFastBurst(
                true, false, false, 1, 24, true, GuiClickDriver.MODE_PICKUP, -999, false, false));

        // 延后到独立 tick 执行的敏感物品拾取完成后，需施加 4 tick 的 IC2 S32 同步恢复冷却
        assertEquals(4, GuiClickDriver.CooldownPolicy.computePostClickCooldown(1, true, true, true));
        assertEquals(0, GuiClickDriver.CooldownPolicy.computePostClickCooldown(1, true, true, false));
    }

    @Test
    void craftStationBatchSafetyCapsByToolDurabilityAndPlayerOutputSlots() {
        // 1. 产物槽容量计算（尤其是机器/工具/桶等 maxStackSize == 1 的不可堆叠物品！）
        assertEquals(3, CraftStationAction.BatchSafetyPolicy.computeMaxOutputBatchesFitInPlayerSlots(3, 0, 1, 1),
                "Unstackable output (maxStackSize=1) with 3 empty slots fits at most 3 batches");
        assertEquals(6, CraftStationAction.BatchSafetyPolicy.computeMaxOutputBatchesFitInPlayerSlots(1, 8, 16, 4),
                "16-stack output with 1 empty slot + 8 mergeable items fits (16+8)/4 = 6 batches");
        assertEquals(32, CraftStationAction.BatchSafetyPolicy.computeMaxOutputBatchesFitInPlayerSlots(2, 0, 64, 4),
                "64-stack x4 output with 2 empty slots fits 128/4 = 32 batches");

        // 2. NEI / 直接填料前的安全批次上限：同时受工具剩余耐久与玩家背包剩余输出空间双重约束
        assertEquals(3, CraftStationAction.BatchSafetyPolicy.computeSafeBatchCap(32, 3, 40, false),
                "GT tool with 3 safe craft uses must cap NEI/direct transfer to 3 so shift-click never shatters it");
        assertEquals(2, CraftStationAction.BatchSafetyPolicy.computeSafeBatchCap(10, 20, 2, false),
                "Unstackable output with 2 empty player slots must cap NEI/direct transfer to 2");
        assertEquals(1, CraftStationAction.BatchSafetyPolicy.computeSafeBatchCap(4, 10, 0, true),
                "0 currently empty slots still allows 1 batch when moving ingredients into the grid empties a player slot");
        assertEquals(0, CraftStationAction.BatchSafetyPolicy.computeSafeBatchCap(4, 10, 0, false),
                "Completely full inventory that frees 0 slots on grid fill must return 0 instead of overflowing");

        // 3. 产物收取校验：当 gainedItems == 0 且成品仍滞留在 0 号合成输出槽时，绝不能递增 batchesCompleted！
        assertEquals(0, CraftStationAction.BatchSafetyPolicy.resolveCompletedBatches(0, 1, true),
                "Must NOT count batch as completed when gainedItems == 0 while result stack remains in craftResultSlot!");
        assertEquals(4, CraftStationAction.BatchSafetyPolicy.resolveCompletedBatches(16, 4, false));
        assertEquals(1, CraftStationAction.BatchSafetyPolicy.resolveCompletedBatches(0, 1, false));
    }

    @Test
    void neiOverlayMatcherEnforcesOneToOneAndShapedCoordinatesAndRestoresOffsets() {
        ItemKey plank = ItemKey.of("minecraft:planks", 0, "Oak Planks");
        ItemKey copper = ItemKey.of("gt:ingotCopper", 0, "Copper Ingot");

        // 1. 一对一槽位匹配（`usedPs`）：配方 [铜, 木板, 木板, 木板] 必须拒绝匹配 [铜, 铜, 铜, 木板]！
        List<IngredientSpec> oneCopperThreePlanks = Arrays.asList(
                IngredientSpec.consumed(copper, 1),
                IngredientSpec.consumed(plank, 1),
                null,
                IngredientSpec.consumed(plank, 1),
                IngredientSpec.consumed(plank, 1));
        List<List<ItemKey>> wrongThreeCopperOnePlank = Arrays.asList(
                Collections.singletonList(copper),
                Collections.singletonList(copper),
                Collections.singletonList(copper),
                Collections.singletonList(plank));
        int[] rx4 = {25, 43, 25, 43};
        int[] ry4 = {6, 6, 24, 24};
        assertEquals(-1, NeiCraftingOverlayHelper.OverlayMatchPolicy.scorePositionedIngredients(
                oneCopperThreePlanks, wrongThreeCopperOnePlank, rx4, ry4, true),
                "1-to-1 usedPs tracking must reject recipe with wrong ingredient multiplicities");

        // 2. 有序坐标加分：横向半砖 [(0,0),(0,1),(0,2)] 的匹配得分必须高于竖向排列 [(0,0),(1,0),(2,0)]！
        List<IngredientSpec> horizontalRow = Arrays.asList(
                IngredientSpec.consumed(plank, 1),
                IngredientSpec.consumed(plank, 1),
                IngredientSpec.consumed(plank, 1),
                null, null, null, null, null, null);
        List<List<ItemKey>> threePlanksPs = Arrays.asList(
                Collections.singletonList(plank),
                Collections.singletonList(plank),
                Collections.singletonList(plank));
        int verticalScore = NeiCraftingOverlayHelper.OverlayMatchPolicy.scorePositionedIngredients(
                horizontalRow, threePlanksPs, new int[]{25, 25, 25}, new int[]{6, 24, 42}, true);
        int horizontalScore = NeiCraftingOverlayHelper.OverlayMatchPolicy.scorePositionedIngredients(
                horizontalRow, threePlanksPs, new int[]{25, 43, 61}, new int[]{6, 6, 6}, true);
        assertTrue(verticalScore > 0);
        assertTrue(horizontalScore > verticalScore,
                "Exact shaped grid coordinates must outscore transposed/rotated recipe with identical multiset");

        // 3. 跨类继承链受保护字段查找与 finally 块偏移量可靠恢复
        SubMockTinkersOverlayHandler sharedHandler = new SubMockTinkersOverlayHandler();
        assertEquals(5, sharedHandler.getOx());
        assertEquals(11, sharedHandler.getOy());
        NeiCraftingOverlayHelper.OverlayMatchPolicy.OffsetSnapshot snap =
                NeiCraftingOverlayHelper.OverlayMatchPolicy.applyOffsets(sharedHandler, 121, 11);
        assertNotNull(snap, "Must locate protected offsetx/offsety on superclass via getDeclaredField");
        try {
            assertEquals(121, sharedHandler.getOx());
            assertEquals(11, sharedHandler.getOy());
        } finally {
            snap.restore();
        }
        assertEquals(5, sharedHandler.getOx(), "Shared NEI handler offsetx must be restored in finally");
        assertEquals(11, sharedHandler.getOy(), "Shared NEI handler offsety must be restored in finally");
    }

    @Test
    void plannerUsesZeroWalkInv2x2UnlessNearbyAndCapsTinkers3x3Distance() {
        ItemKey oakLog = ItemKey.of("minecraft:log", 0, "Oak Log");
        ItemKey oakPlank = ItemKey.of("minecraft:planks", 0, "Oak Planks");
        ItemKey chest = ItemKey.of("minecraft:chest", 0, "Chest");

        RecipeStep plank2x2 = new RecipeStep(
                "craft:plank_2x2", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(oakLog, 1)),
                Collections.emptyList(), false, oakPlank, 4, Collections.emptyList());
        RecipeStep chest3x3 = new RecipeStep(
                "craft:chest_3x3", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(oakPlank, 8)),
                Collections.emptyList(), true, chest, 1, Collections.emptyList());

        IRecipeSource src = target -> {
            if (oakPlank.matches(target)) return Collections.singletonList(plank2x2);
            if (chest.matches(target)) return Collections.singletonList(chest3x3);
            return Collections.emptyList();
        };
        Map<ItemKey, Integer> stock = Collections.singletonMap(oakLog, 4);
        BlockPos3 playerOrigin = new BlockPos3(0, 64, 0);

        // 1. 2x2 合成且最近工作站远在 45m 外 -> 必须保持零寻路随身合成 INV2X2（station == null）！
        WorldStation farStation = WorldStation.tinkersCraftingStation(new BlockPos3(45, 64, 0));
        ProductionPlan far2x2Plan = ProductionPlanner.plan(
                oakPlank, 8, true, stock, Collections.singletonList(farStation),
                src, Collections.emptyMap(), null, playerOrigin);
        assertTrue(far2x2Plan.success);
        assertNull(far2x2Plan.stages.get(0).station,
                "CRAFTING_2X2 must use zero-walk INV2X2 (station == null) when Crafting Station is > 4 blocks away");

        // 2. 2x2 合成且身旁 2m（<= 4m）就有匠魂工作站 -> 允许就近借用该工作站！
        WorldStation adjacentStation = WorldStation.tinkersCraftingStation(new BlockPos3(2, 64, 0));
        ProductionPlan near2x2Plan = ProductionPlanner.plan(
                oakPlank, 8, true, stock, Collections.singletonList(adjacentStation),
                src, Collections.emptyMap(), null, playerOrigin);
        assertTrue(near2x2Plan.success);
        assertEquals(adjacentStation.pos, near2x2Plan.stages.get(0).station.pos);

        // 3. origin == null 的 2x2 合成（模拟无头测试环境） -> 安全返回 null 且不抛 NPE
        ProductionPlan headless2x2Plan = ProductionPlanner.plan(
                oakPlank, 8, stock, Collections.singletonList(WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Table")), src);
        assertTrue(headless2x2Plan.success);
        assertNull(headless2x2Plan.stages.get(0).station);

        // 4. 3x3 合成：远在 35m 外的匠魂工作站绝不能抢走身旁 3m 处原版工作台的优先级！
        WorldStation nearVanilla = WorldStation.craftingStation(new BlockPos3(3, 64, 0), "Vanilla Table");
        WorldStation farTinkers = WorldStation.tinkersCraftingStation(new BlockPos3(35, 64, 0));
        ProductionPlan chestFarTc = ProductionPlanner.plan(
                chest, 1, true, stock, Arrays.asList(farTinkers, nearVanilla),
                src, Collections.emptyMap(), null, playerOrigin);
        assertTrue(chestFarTc.success);
        ProductionPlan.PlannedStage chestStage1 = chestFarTc.stages.get(chestFarTc.stages.size() - 1);
        assertEquals(nearVanilla.pos, chestStage1.station.pos,
                "35m Tinkers' Crafting Station must NOT override 3m Vanilla Crafting Table (delta 32m > 10m)");

        // 5. 3x3 合成：距离差在 <= 10m 以内的本地匠魂工作站（9m 对比 3m，差值 6m）应优先胜出！
        WorldStation localTinkers = WorldStation.tinkersCraftingStation(new BlockPos3(9, 64, 0));
        ProductionPlan chestLocalTc = ProductionPlanner.plan(
                chest, 1, true, stock, Arrays.asList(nearVanilla, localTinkers),
                src, Collections.emptyMap(), null, playerOrigin);
        assertTrue(chestLocalTc.success);
        ProductionPlan.PlannedStage chestStage2 = chestLocalTc.stages.get(chestLocalTc.stages.size() - 1);
        assertEquals(localTinkers.pos, chestStage2.station.pos,
                "Tinkers' Crafting Station within <= 10m distance difference should be preferred");
    }

    @Test
    void plannerParallelPeerShardingSkipsDistantFurnaceForShortStages() {
        ItemKey ironOre = ItemKey.of("minecraft:iron_ore", 0, "Iron Ore");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        RecipeStep smelt = new RecipeStep(
                "smelt:iron", RecipeStep.Kind.SMELTING, "vanilla:furnace",
                0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(ironOre, 1)),
                Collections.emptyList(), false, ironIngot, 1, Collections.emptyList());
        IRecipeSource src = t -> ironIngot.matches(t) ? Collections.singletonList(smelt) : Collections.emptyList();

        WorldStation primaryFurnace = WorldStation.vanillaFurnace(new BlockPos3(0, 64, 0));
        WorldStation adjacentFurnace = WorldStation.vanillaFurnace(new BlockPos3(2, 64, 0));
        WorldStation forgottenFarFurnace = WorldStation.vanillaFurnace(new BlockPos3(85, 64, 0));
        List<WorldStation> furnaces = Arrays.asList(primaryFurnace, adjacentFurnace, forgottenFarFurnace);

        // 短耗时阶段：4 锭 * 200t = 800 tick (< 1600t) -> 仅在本地熔炉（0 号和 2 号）间分片，跳过 85m 外的远端熔炉！
        ProductionPlan shortPlan = ProductionPlanner.plan(
                ironIngot, 4, Collections.singletonMap(ironOre, 64), furnaces, src);
        assertTrue(shortPlan.success);
        assertEquals(2, shortPlan.stages.size(), "800t stage must shard across the 2 local furnaces and skip the 85m furnace");
        for (ProductionPlan.PlannedStage st : shortPlan.stages) {
            assertNotEquals(forgottenFarFurnace.pos, st.station.pos);
        }

        // 大批量长耗时阶段：12 锭 * 200t = 2400 tick (>= 1600t) -> 允许远端熔炉加入并行分片！
        ProductionPlan longPlan = ProductionPlanner.plan(
                ironIngot, 12, Collections.singletonMap(ironOre, 64), furnaces, src);
        assertTrue(longPlan.success);
        assertEquals(3, longPlan.stages.size(), "Long >=1600t bulk stage may shard across all 3 furnaces");
    }

    @Test
    void multiblockHatchPolicyStaysOpenOnMultiInputHatchAndOrdersNearestNeighbor() {
        BlockPos3 quadHatch = new BlockPos3(10, 65, 10);
        List<BlockPos3> singleMultiHatch = Collections.singletonList(quadHatch);

        // 四重 / 九重多输入仓（size == 1）：连续注入第 1..3 种流体期间保持界面常开，无需反复关窗！
        assertTrue(MultiblockProcessAction.HatchOrderPolicy.shouldStayOpenForNextFluid(
                quadHatch, singleMultiHatch, 1, 4, 0));
        assertTrue(MultiblockProcessAction.HatchOrderPolicy.shouldStayOpenForNextFluid(
                quadHatch, singleMultiHatch, 3, 4, 0));
        assertFalse(MultiblockProcessAction.HatchOrderPolicy.shouldStayOpenForNextFluid(
                quadHatch, singleMultiHatch, 4, 4, 0), "Must close once all queued fluids have been poured");

        // 多个独立的单流体输入仓：注完当前仓后需关闭 GUI 走向 2 号输入仓
        BlockPos3 secondHatch = new BlockPos3(12, 65, 10);
        assertFalse(MultiblockProcessAction.HatchOrderPolicy.shouldStayOpenForNextFluid(
                quadHatch, Arrays.asList(quadHatch, secondHatch), 1, 2, 0));

        // 基于玩家实时脚下坐标与 nextTargetHint 提示的输入仓最近邻排序
        BlockPos3 feet = new BlockPos3(0, 64, 0);
        BlockPos3 hFar = new BlockPos3(10, 64, 0);
        BlockPos3 hNear = new BlockPos3(2, 64, 0);
        BlockPos3 hMid = new BlockPos3(5, 64, 0);
        List<BlockPos3> ordered = MultiblockProcessAction.HatchOrderPolicy.orderNearestNeighbor(
                Arrays.asList(hFar, hNear, hMid), feet);
        assertEquals(Arrays.asList(hNear, hMid, hFar), ordered,
                "Multiblock hatches must be visited in greedy nearest-neighbor order from player feet");
        assertEquals(hMid, MultiblockProcessAction.HatchOrderPolicy.resolveNextHint(ordered, 0, Collections.emptyList()));
        assertEquals(quadHatch, MultiblockProcessAction.HatchOrderPolicy.resolveNextHint(ordered, 2, singleMultiHatch));
    }

    @Test
    void storageFetchConstructorContract256CapAndDepositTieredEviction() {
        BlockPos3 chest = new BlockPos3(4, 64, 4);
        BlockPos3 nextChest = new BlockPos3(6, 64, 4);
        ItemKey iron = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");

        StorageFetchAction twoArg = new StorageFetchAction(chest, Collections.singletonMap(iron, 16));
        assertEquals(chest, twoArg.getChestPos());
        assertNull(twoArg.getNextTargetHint());

        StorageFetchAction threeArg = new StorageFetchAction(chest, Collections.singletonMap(iron, 16), nextChest);
        assertEquals(nextChest, threeArg.getNextTargetHint());
        BlockPos3 machineHint = new BlockPos3(12, 64, 0);
        threeArg.setNextTargetHint(machineHint);
        assertEquals(machineHint, threeArg.getNextTargetHint());

        // 单次取物包预算提升至 256（由 64 上调，防止 AE2 / 抽屉多物品批量取料中途提前关窗）
        assertEquals(256, StorageFetchAction.MAX_WITHDRAW_PACKETS_PER_VISIT);
        assertTrue(StorageFetchAction.WithdrawCapPolicy.canSendNextWithdraw(64));
        assertTrue(StorageFetchAction.WithdrawCapPolicy.canSendNextWithdraw(255));
        assertFalse(StorageFetchAction.WithdrawCapPolicy.canSendNextWithdraw(256));

        // StorageDepositAction 分级腾空优先级：普通可堆叠杂物 < 快捷栏杂物 < 流体单元 < 桶 < 工具 < 受保护物品
        int mainClutter = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 64, false, false, false);
        int hotbarClutter = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 64, false, false, true);
        int stackableFluidCells = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 64, false, true, false);
        int singleFluidBucket = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 1, false, true, false);
        int singleTool = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 1, true, false, false);
        int protectedSlot = StorageDepositAction.EvictionPolicy.scoreCandidate(true, false, true, 64, false, false, false);

        assertTrue(mainClutter < hotbarClutter);
        assertTrue(hotbarClutter < stackableFluidCells);
        assertTrue(stackableFluidCells < singleFluidBucket);
        assertTrue(singleFluidBucket < singleTool,
                "Stackable clutter and fluid containers must be evicted strictly BEFORE single-item tools!");
        assertEquals(Integer.MAX_VALUE, protectedSlot);
    }
}
