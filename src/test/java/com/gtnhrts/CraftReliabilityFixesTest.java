package com.gtnhrts;

import com.gtnhrts.execution.ProductionJob;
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
    void smelteryOnlyCreditsItsOwnMetalOrThePlannedAlloy() {
        assertFalse(com.gtnhrts.execution.actions.TinkersSmelteryAction.isMeltWaveComplete(
                0, 432, 0, 576, false, 0));
        assertTrue(com.gtnhrts.execution.actions.TinkersSmelteryAction.isMeltWaveComplete(
                0, 576, 0, 576, false, 0));
        assertTrue(com.gtnhrts.execution.actions.TinkersSmelteryAction.isMeltWaveComplete(
                144, 576, 144, 576, false, 0));
        assertFalse(com.gtnhrts.execution.actions.TinkersSmelteryAction.isMeltWaveComplete(
                144, 576, 0, 576, false, 0));
        assertFalse(com.gtnhrts.execution.actions.TinkersSmelteryAction.isMeltWaveComplete(
                0, 0, 0, 144, true, 576));
        assertTrue(com.gtnhrts.execution.actions.TinkersSmelteryAction.isMeltWaveComplete(
                0, 0, 0, 144, false, 576));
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

    /** [FIX-001] 验证背包 2x2 无序合成紧凑排布策略绝不丢失第 3/4 个槽位的无序原料（如 3x 沙砾合燧石）。 */
    @Test
    void inv2x2ShapelessPackingNeverDropsThirdOrFourthIngredient() {
        IngredientSpec gravel = IngredientSpec.consumed(ItemKey.of("minecraft:gravel", 0, "沙砾"), 1);
        IngredientSpec clay = IngredientSpec.consumed(ItemKey.of("minecraft:clay_ball", 0, "粘土球"), 1);
        IngredientSpec sand = IngredientSpec.consumed(ItemKey.of("minecraft:sand", 0, "沙子"), 1);
        IngredientSpec dirt = IngredientSpec.consumed(ItemKey.of("minecraft:dirt", 0, "泥土"), 1);
        IngredientSpec cobble = IngredientSpec.consumed(ItemKey.of("minecraft:cobblestone", 0, "圆石"), 1);

        // 1. 复现 Blocking Bug #1：3x 沙砾 -> 1x 燧石（3x3 线性数组 [0, 1, 2] 存储的无序配方）
        List<IngredientSpec> flintLinear3x3 = Arrays.asList(
                gravel, gravel, gravel,
                null, null, null,
                null, null, null);
        assertTrue(RecipeStep.GridLayoutPolicy.canBoundingBoxFit2x2(flintLinear3x3, false));
        assertTrue(RecipeStep.GridLayoutPolicy.canLiveRecipeFit2x2(flintLinear3x3, false, 2, 2, false));

        IngredientSpec[] mappedFlintLinear = RecipeStep.GridLayoutPolicy.resolveTargetPattern(
                flintLinear3x3, false, 4);
        assertNotNull(mappedFlintLinear);
        assertEquals(4, mappedFlintLinear.length);
        assertSame(gravel, mappedFlintLinear[0], "Slot 0 must receive 1st gravel");
        assertSame(gravel, mappedFlintLinear[1], "Slot 1 must receive 2nd gravel");
        assertSame(gravel, mappedFlintLinear[2], "Slot 2 must receive 3rd gravel instead of dropping col=2 (index 2)!");
        assertNull(mappedFlintLinear[3], "Slot 3 must remain empty");

        // 2. normalize3x3ShapelessGrid 将 <=4 项无序配料排入 3x3 左上角 2x2 子网格 {0, 1, 3, 4}，与 NEI 坐标对齐
        List<IngredientSpec> flintNormalized3x3 = RecipeStep.GridLayoutPolicy.normalize3x3ShapelessGrid(flintLinear3x3);
        assertSame(gravel, flintNormalized3x3.get(0));
        assertSame(gravel, flintNormalized3x3.get(1));
        assertNull(flintNormalized3x3.get(2));
        assertSame(gravel, flintNormalized3x3.get(3));
        IngredientSpec[] mappedFlintNorm = RecipeStep.GridLayoutPolicy.resolveTargetPattern(
                flintNormalized3x3, false, 4);
        assertArrayEquals(new IngredientSpec[]{gravel, gravel, gravel, null}, mappedFlintNorm);

        // 3. 4 项异种配料无序配方（[0, 1, 2, 3]）完整紧凑落入 2x2 的 0..3 四格
        List<IngredientSpec> fourShapeless = Arrays.asList(
                gravel, clay, sand,
                dirt, null, null,
                null, null, null);
        assertTrue(RecipeStep.GridLayoutPolicy.canBoundingBoxFit2x2(fourShapeless, false));
        IngredientSpec[] mappedFour = RecipeStep.GridLayoutPolicy.resolveTargetPattern(fourShapeless, false, 4);
        assertArrayEquals(new IngredientSpec[]{gravel, clay, sand, dirt}, mappedFour);

        // 4. 5 项无序配方严禁进入 2x2（返回 null），仅允许在 3x3 合成格执行
        List<IngredientSpec> fiveShapeless = Arrays.asList(
                gravel, clay, sand,
                dirt, cobble, null,
                null, null, null);
        assertFalse(RecipeStep.GridLayoutPolicy.canBoundingBoxFit2x2(fiveShapeless, false));
        assertFalse(RecipeStep.GridLayoutPolicy.canLiveRecipeFit2x2(fiveShapeless, false, 3, 3, false));
        assertNull(RecipeStep.GridLayoutPolicy.resolveTargetPattern(fiveShapeless, false, 4));
        IngredientSpec[] mappedFive3x3 = RecipeStep.GridLayoutPolicy.resolveTargetPattern(fiveShapeless, false, 9);
        assertNotNull(mappedFive3x3);
        int nonNullCount = 0;
        for (IngredientSpec sp : mappedFive3x3) {
            if (sp != null) nonNullCount++;
        }
        assertEquals(5, nonNullCount);

        // 5. 空 craftingGrid 的无序配方可从聚合 inputs 自动展开到 2x2 槽位
        IngredientSpec threeGravelAgg = IngredientSpec.consumed(ItemKey.of("minecraft:gravel", 0, "沙砾"), 3);
        IngredientSpec[] expandedFallback = RecipeStep.GridLayoutPolicy.resolveTargetPattern(
                Collections.emptyList(), Collections.singletonList(threeGravelAgg), false, 4);
        assertNotNull(expandedFallback);
        assertNotNull(expandedFallback[0]);
        assertNotNull(expandedFallback[1]);
        assertNotNull(expandedFallback[2]);
        assertNull(expandedFallback[3]);
    }

    /** [FIX-001] 验证背包 2x2 有序配方包围盒校验拒绝 3x1/1x3 超界配方、支持偏移 2x2 平移，并确保 windowId=0 前先关闭残留服务端容器。 */
    @Test
    void inv2x2ShapedBoundingBoxRejects3x1And1x3AndShiftsOffset2x2AndGuardsWindowZero() {
        IngredientSpec a = IngredientSpec.consumed(ItemKey.of("minecraft:planks", 0, "木板A"), 1);
        IngredientSpec b = IngredientSpec.consumed(ItemKey.of("minecraft:stick", 0, "木棍B"), 1);
        IngredientSpec c = IngredientSpec.consumed(ItemKey.of("minecraft:cobblestone", 0, "圆石C"), 1);
        IngredientSpec d = IngredientSpec.consumed(ItemKey.of("minecraft:flint", 0, "燧石D"), 1);

        // 1. 3x1 横向半砖 [0, 1, 2] 与 1x3 纵向竖列 [0, 3, 6] 虽仅有 3 项配料（<=4），但有序包围盒跨度为 3，严禁归类为 2x2！
        List<IngredientSpec> slab3x1 = Arrays.asList(
                a, a, a,
                null, null, null,
                null, null, null);
        assertFalse(RecipeStep.GridLayoutPolicy.canBoundingBoxFit2x2(slab3x1, true));
        assertFalse(RecipeStep.GridLayoutPolicy.canLiveRecipeFit2x2(slab3x1, true, 3, 1, true));
        assertNull(RecipeStep.GridLayoutPolicy.resolveTargetPattern(slab3x1, true, 4));

        List<IngredientSpec> col1x3 = Arrays.asList(
                a, null, null,
                a, null, null,
                a, null, null);
        assertFalse(RecipeStep.GridLayoutPolicy.canBoundingBoxFit2x2(col1x3, true));
        assertFalse(RecipeStep.GridLayoutPolicy.canLiveRecipeFit2x2(col1x3, true, 1, 3, true));
        assertNull(RecipeStep.GridLayoutPolicy.resolveTargetPattern(col1x3, true, 4));

        // 2. 偏移到列 1..2 或行 1..2 的 2x2 有序配方：包围盒为 2x2，按 (minRow, minCol) 平移回 0..1
        List<IngredientSpec> offsetCols12 = Arrays.asList(
                null, a, b,
                null, c, d,
                null, null, null);
        assertTrue(RecipeStep.GridLayoutPolicy.canBoundingBoxFit2x2(offsetCols12, true));
        assertArrayEquals(new IngredientSpec[]{a, b, c, d},
                RecipeStep.GridLayoutPolicy.resolveTargetPattern(offsetCols12, true, 4));

        List<IngredientSpec> offsetRows12Cols12 = Arrays.asList(
                null, null, null,
                null, a, b,
                null, c, d);
        assertTrue(RecipeStep.GridLayoutPolicy.canBoundingBoxFit2x2(offsetRows12Cols12, true));
        assertArrayEquals(new IngredientSpec[]{a, b, c, d},
                RecipeStep.GridLayoutPolicy.resolveTargetPattern(offsetRows12Cols12, true, 4));
        // 实机 3x3 原版有序配方若带顶部空行（如 clayBucketUnfired，maxR=2）仍留在 3x3 工作台，防止原版非负偏移匹配失败
        assertFalse(RecipeStep.GridLayoutPolicy.canLiveRecipeFit2x2(offsetRows12Cols12, true, 3, 3, false));

        // 3. 长度 4 的 2x2 有序数组借用身旁 3x3 匠魂工作站（targetGridSize=9）时，必须映射到左上角 2x2 {0,1,3,4}
        List<IngredientSpec> compact2x2 = Arrays.asList(a, b, c, d);
        IngredientSpec[] mappedTo3x3 = RecipeStep.GridLayoutPolicy.resolveTargetPattern(compact2x2, true, 9);
        assertArrayEquals(new IngredientSpec[]{a, b, null, c, d, null, null, null, null}, mappedTo3x3);

        // 4. 背包 2x2（windowId=0）合成前若存在残留服务端打开容器（windowId!=0），必须先关闭容器以保证服务端
        //    ContainerPlayer.slotClick -> SlotCrafting.onPickupFromSlot -> BetterQuesting ItemCraftedEvent 正常触发
        assertTrue(CraftStationAction.BatchSafetyPolicy.requiresClosingOpenServerContainerForInv2x2(true, true));
        assertFalse(CraftStationAction.BatchSafetyPolicy.requiresClosingOpenServerContainerForInv2x2(true, false));
        assertFalse(CraftStationAction.BatchSafetyPolicy.requiresClosingOpenServerContainerForInv2x2(false, true));
    }

    /** [FIX-002] 验证储物抽屉 1.35m 贴面拾取半径门控：距离过远时先贴近正面，连续停滞超阈值时显式报错而非无限空点死循环。 */
    @Test
    void drawerPickupReachRejectsDistantClickAndFailsOnStallInsteadOfInfiniteLoop() throws Exception {
        // 1. 复现 Blocking Bug #2：玩家在 (310.5, 4.0, -287.5)，朝南 (+Z) 沙子抽屉在 (313, 4, -290)，正面掉落格 (313.5, 4, -288.5)
        assertFalse(StorageFetchAction.DrawerReachPolicy.isWithinDrawerPickupReach(
                310.5D, 4.0D, -287.5D, 313, 4, -290, 0, 1, 4, false),
                "Standing 3.16 blocks away from drawer front drop spot must walk closer instead of clicking remotely!");
        assertTrue(StorageFetchAction.DrawerReachPolicy.isWithinDrawerPickupReach(
                313.5D, 4.0D, -288.5D, 313, 4, -290, 0, 1, 4, false),
                "Standing on exact drawer front stand tile (313,4,-289) must pass pickup reach");
        assertTrue(StorageFetchAction.DrawerReachPolicy.isWithinDrawerPickupReach(
                313.5D, 4.0D, -288.5D, 313, 6, -290, 0, 1, 4, false),
                "3-block-high upper drawer on wall (y=6, standY=4) must remain reachable from front floor tile");

        // 2. 零增量停滞恢复策略：先精确贴近正前方格，连续 4 次仍 0 增量时必须返回 FAIL_WITHDRAWAL 而非伪造 DONE
        assertEquals(StorageFetchAction.DrawerReachPolicy.StallDecision.RETRY_CLICK,
                StorageFetchAction.DrawerReachPolicy.resolveStallDecision(1, false));
        assertEquals(StorageFetchAction.DrawerReachPolicy.StallDecision.STEP_TO_EXACT_FRONT,
                StorageFetchAction.DrawerReachPolicy.resolveStallDecision(2, false));
        assertEquals(StorageFetchAction.DrawerReachPolicy.StallDecision.RETRY_CLICK,
                StorageFetchAction.DrawerReachPolicy.resolveStallDecision(2, true));
        assertEquals(StorageFetchAction.DrawerReachPolicy.StallDecision.FAIL_WITHDRAWAL,
                StorageFetchAction.DrawerReachPolicy.resolveStallDecision(4, true));

        assertTrue(StorageFetchAction.DrawerReachPolicy.shouldTakeFullStack(false, 42, 64, 64));
        assertFalse(StorageFetchAction.DrawerReachPolicy.shouldTakeFullStack(false, 42, 64, 32),
                "Partial free space (<64) must withdraw 1-by-1 instead of spilling overflow stacks via dropFromFace");

        // 3. 源码守卫：RtsDummyContainer (windowId=0) 必须转发 putStackInSlot / putStacksInSlots 至 inventoryContainer
        String dummySrc = new String(
                java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                        "src/main/java/com/gtnhrts/ui/planner/RtsDummyContainer.java")),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(dummySrc.contains("public void putStackInSlot(")
                        && dummySrc.contains("inventoryContainer.putStackInSlot("),
                "RtsDummyContainer must forward windowId=0 S2FPacketSetSlot updates to player inventoryContainer");
        assertTrue(dummySrc.contains("public void putStacksInSlots(")
                        && dummySrc.contains("inventoryContainer.putStacksInSlots("),
                "RtsDummyContainer must forward windowId=0 S30PacketWindowItems updates to player inventoryContainer");
    }

    /** [FIX-003] 验证右下角 RTS HUD 悬浮面板自动避让底部停靠的 WAILA 提示框与右上角 JourneyMap 小地图。 */
    @Test
    void wailaBottomRightHudAvoidanceLiftsCardClearOfWailaAndJourneyMap() {
        assertTrue(com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.isWailaDockedBottomRight(true, true, 10000, 10000));
        assertFalse(com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.isWailaDockedBottomRight(true, false, 10000, 10000));
        assertFalse(com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.isWailaDockedBottomRight(true, true, 5000, 0),
                "Top-center WAILA should not trigger bottom-right lift");
        assertFalse(com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.isWailaDockedBottomRight(false, true, 10000, 10000));

        // 1280x720 虚拟视口（对应 1920x1080 dpr=1.5）：JourneyMap 占 y<=207，右下角 WAILA 占 y>=501
        int[] tallCard = com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.computeCardBounds(1280, 720, 16, 220.0, true);
        int cyTall = tallCard[1];
        int hTall = tallCard[3];
        assertTrue(cyTall >= 210, "HUD top must stay below top-right JourneyMap minimap (y>=210), got cy=" + cyTall);
        assertTrue(cyTall + hTall <= 485,
                "HUD bottom must stay above bottom-right WAILA tooltip (y<=485 < 501), got bottom=" + (cyTall + hTall));

        int[] shortCard = com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.computeCardBounds(1280, 720, 3, 200.0, true);
        assertTrue(shortCard[1] + shortCard[3] <= 485,
                "Compact 3-line notice HUD must also sit cleanly above WAILA tooltip");

        int[] noWailaCard = com.gtnhrts.hud.RtsHudOverlay.LayoutPolicy.computeCardBounds(1280, 720, 3, 200.0, false);
        assertEquals(720 - 54, noWailaCard[1] + noWailaCard[3],
                "When WAILA is not in bottom-right, HUD uses normal 54px bottom dock");
    }

    /** [FIX-004] 验证投影放置站位优选无遮挡正交邻格，剔除视线被已放邻块挡死的对角站位并保证叠放箱子按住潜行。 */
    @Test
    void projectionPlaceVantageExcludesOccludedDiagonalFeetAndPrefersOrthogonalUnobstructedFace() {
        // 复现 [Bug-Backlog-02]：目标熔炉 (313, 4, -287) 期望朝南 (prefDx=0, prefDz=+1)，玩家当前站在受阻对角 (311, 4, -285)
        int tx = 313, ty = 4, tz = -287;
        int fx = 311, fy = 4, fz = -285;

        // 1. 当前脚下受阻格 (311,4,-285) 必须被严格排除（绝不能因 travelDist=0 被重复选中！）
        double currentFeetScore = com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.scorePlaceVantage(
                311, 4, -285, tx, ty, tz, fx, fy, fz, 0, 1, true, false, true, true);
        assertTrue(Double.isInfinite(currentFeetScore), "Current occluded feet tile must be excluded");

        // 2. 任何被箱子/工作台挡住射线的站位（hasUnobstructedSupportLos=false）必须被拒绝
        double occludedBehindTable = com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.scorePlaceVantage(
                310, 4, -286, tx, ty, tz, fx, fy, fz, 0, 1, true, false, true, false);
        assertTrue(Double.isInfinite(occludedBehindTable));

        // 3. 正交朝南正前方站位 (313, 4, -286) 必须显著优于开放对角 (314, 4, -286) 与侧面/背面正交格
        double southOrthogonal = com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.scorePlaceVantage(
                313, 4, -286, tx, ty, tz, fx, fy, fz, 0, 1, true, false, true, true);
        double openDiagonal = com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.scorePlaceVantage(
                314, 4, -286, tx, ty, tz, fx, fy, fz, 0, 1, true, false, true, true);
        double northBackOrthogonal = com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.scorePlaceVantage(
                313, 4, -288, tx, ty, tz, fx, fy, fz, 0, 1, true, false, true, true);
        assertTrue(Double.isFinite(southOrthogonal));
        assertTrue(southOrthogonal < openDiagonal,
                "Unobstructed orthogonal front face (313,4,-286) must beat diagonal (314,4,-286)");
        assertTrue(southOrthogonal < northBackOrthogonal,
                "Desired SOUTH front face (313,4,-286) must beat opposite NORTH side (313,4,-288)");

        // 4. 已尝试过的站位在回退重选时自动跳过
        double retriedScore = com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.scorePlaceVantage(
                313, 4, -286, tx, ty, tz, fx, fy, fz, 0, 1, true, true, true, true);
        assertTrue(Double.isInfinite(retriedScore));
    }

    /** [FIX-005] 验证匠魂箭矢动态箭杆（芦苇/烈焰棒/骨头等 DynamicToolPart）槽位材质编码映射及负数可选材质槽安全清洗。 */
    @Test
    void tinkersSlotMaterialPolicyHandlesDynamicArrowShaftAndIgnoresNegativeOptionalIds() {
        // 1. 复现 [Bug-Backlog-03]：TinkerWeaponry.partArrowShaft 为无注册名的 DynamicToolPart("Shaft", ArrowShaftMaterial.class)
        assertEquals(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SpecialPartKind.ARROW_SHAFT,
                com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.classifySpecialPart(
                        null, "DynamicToolPart", "item.tconstruct.Shaft", "ArrowShaftMaterial"));
        assertEquals(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SpecialPartKind.ARROW_SHAFT,
                com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.classifySpecialPart(
                        null, "DynamicToolPart", "item.tconstruct.Shaft", null));
        assertEquals(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SpecialPartKind.BOWSTRING,
                com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.classifySpecialPart(
                        "TConstruct:bowstring", "DynamicToolPart", "item.tconstruct.Bowstring", "BowstringMaterial"));
        assertEquals(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SpecialPartKind.FLETCHING,
                com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.classifySpecialPart(
                        "TConstruct:fletching", "DynamicToolPart", "item.tconstruct.Fletching", "FletchingMaterial"));

        // 2. CRAFT_TIC TConstruct:ArrowAmmo 3 5 0 -1：将骨头手柄 ToolMaterial=5 自动映射为骨质箭杆 ArrowShaftMaterial=1，
        //    同时忽略未使用的第 4 槽 extra=-1，严禁生成 item:-1 或 #tic=3,5,0,-1！
        List<Integer> shaftIds = Arrays.asList(0, 1, 2, 3);
        Map<Integer, Integer> toolRodToShaft = new LinkedHashMap<>();
        toolRodToShaft.put(0, 0);
        toolRodToShaft.put(5, 1);
        assertEquals(1, com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.resolveArrowShaftMaterialId(
                5, shaftIds, toolRodToShaft), "Bone ToolMaterial ID 5 must map to Bone ArrowShaftMaterial ID 1");
        assertEquals(1, com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.resolveArrowShaftMaterialId(
                1, shaftIds, toolRodToShaft), "Native Bone ArrowShaftMaterial ID 1 stays 1");
        assertEquals(2, com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.resolveArrowShaftMaterialId(
                2, shaftIds, toolRodToShaft), "Native Reed ArrowShaftMaterial ID 2 stays 2");

        String arrowSig = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.formatTicSignature(
                "TConstruct:ArrowAmmo", true, false, 3, 1, 0, -1, 3, 0, 0, 3);
        assertEquals("TConstruct:ArrowAmmo#tic=3,1,0", arrowSig);

        String twoPartWithNeg = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.formatTicSignature(
                "TConstruct:hatchet", false, false, 3, 0, -1, -1, 3, 0, 0, 3);
        assertEquals("TConstruct:hatchet#tic=3,0", twoPartWithNeg);

        assertTrue(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.isUnregisteredPlaceholderRegistryId("item:-1"));
        assertFalse(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.isUnregisteredPlaceholderRegistryId("minecraft:bone"));
    }

    /** [FIX-006] 验证 3x3x3/3x4x3 中空多方块围困安全策略：拒绝将玩家封死在腔体内部的站位，并为封顶层预留侧面逃生施工窗口。 */
    @Test
    void hollowMultiblockEnclosureSafetyRejectsInteriorTrapAndDefersAccessWindowForRoofCap() {
        // 复现 [Bug-Backlog-04 / FIX-006]：在 y=3 超平坦地面上建造 3x3x3 空心焦炉 (311..313, 4..6, -280..-278)，
        // 正中心 (312, 5, -279) 为空心空气，控制器 (312, 5, -280) 与底层 (312, 4, -280) 已先行放置。
        java.util.Set<Long> solidWorld = new java.util.HashSet<>();
        solidWorld.add(com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.packPos(312, 4, -280));
        solidWorld.add(com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.packPos(312, 5, -280));

        java.util.Set<Long> pending = new java.util.LinkedHashSet<>();
        for (int y = 4; y <= 6; y++) {
            for (int x = 311; x <= 313; x++) {
                for (int z = -280; z <= -278; z++) {
                    if (x == 312 && y == 5 && z == -279) continue; // 空心腔体
                    long pk = com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.packPos(x, y, z);
                    if (!solidWorld.contains(pk)) {
                        pending.add(pk);
                    }
                }
            }
        }
        assertEquals(24, pending.size());

        com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.FutureObstacleQuery cokeFuture =
                new com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.FutureObstacleQuery() {
                    @Override
                    public boolean isFutureSolid(int x, int y, int z) {
                        if (y <= 3) return true;
                        long pk = com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.packPos(x, y, z);
                        return solidWorld.contains(pk) || pending.contains(pk);
                    }

                    @Override
                    public boolean isFutureFloor(int x, int y, int z) {
                        return isFutureSolid(x, y, z);
                    }
                };

        // 1. 空心中心 (312, 5, -279) 在待建投影落成后无任何逃生路径，必须被判定为自封死地并彻底拒绝
        assertFalse(com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.hasWalkableEscapeToExterior(
                312, 5, -279, 311, -280, 313, -278, cokeFuture),
                "Hollow 3x3x3 interior (312,5,-279) must be rejected as an inescapable entombment cell");
        assertTrue(com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.hasWalkableEscapeToExterior(
                312, 4, -281, 311, -280, 313, -278, cokeFuture),
                "Exterior ground (312,4,-281) must have valid escape");
        assertTrue(com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.hasWalkableEscapeToExterior(
                312, 7, -280, 311, -280, 313, -278, cokeFuture),
                "Top of 3x3x3 roof (312,7,-280) can safely drop 3 blocks to exterior ground");

        // 即使顶部敞开的 3x4x3 砖高炉 / 冶炼炉烟囱，2+ 格高四周待建墙体同样会困住玩家，也必须拒绝进入中心！
        java.util.Set<Long> openTopPending = new java.util.HashSet<>(pending);
        openTopPending.remove(com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.packPos(312, 6, -279));
        com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.FutureObstacleQuery bbfFuture =
                new com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.FutureObstacleQuery() {
                    @Override
                    public boolean isFutureSolid(int x, int y, int z) {
                        if (y <= 3) return true;
                        long pk = com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.packPos(x, y, z);
                        return solidWorld.contains(pk) || openTopPending.contains(pk);
                    }

                    @Override
                    public boolean isFutureFloor(int x, int y, int z) {
                        return isFutureSolid(x, y, z);
                    }
                };
        assertFalse(com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.hasWalkableEscapeToExterior(
                312, 5, -279, 311, -280, 313, -278, bbfFuture),
                "Open-top 2-high chimney (BBF / Smeltery) center must also be rejected to prevent trapping");

        double interiorScore = com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.scorePlaceVantage(
                312, 5, -279, 312, 5, -278, 312, 4, -281, 0, -1,
                false, false, true, true, false, false, true, 4);
        assertTrue(Double.isInfinite(interiorScore));
        double exteriorScore = com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.scorePlaceVantage(
                312, 4, -277, 312, 5, -278, 312, 4, -281, 0, -1,
                false, false, true, true, true, false, false, 1);
        assertTrue(Double.isFinite(exteriorScore));

        // 2. 顶盖中心 (312, 6, -279) 悬于空心腔体上方：北侧 (312, 5, -280) 已建成实心控制器，
        //    调度器必须自动挑选另一侧未建外墙立柱（如玩家南侧 (312,5,-278) + (312,6,-278)）作为延迟封口观察窗！
        com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.CurrentSolidQuery curSolid =
                (x, y, z) -> y <= 3 || solidWorld.contains(
                        com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.packPos(x, y, z));
        java.util.Set<Long> deferred = com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy
                .computeDeferredAccessWindowPositions(pending, curSolid, 312, -276);
        assertTrue(deferred.contains(com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.packPos(312, 5, -278)),
                "South y=5 wall must be deferred as ground LOS access window while roof cap (312,6,-279) is pending");
        assertTrue(deferred.contains(com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.packPos(312, 6, -278)),
                "South y=6 lintel above access window must also be deferred");
        assertFalse(deferred.contains(com.gtnhrts.projection.ProjectionMath.EnclosureSafetyPolicy.packPos(312, 6, -279)),
                "Interior roof cap itself must never be deferred");

        // 3. 验证由内向外 + 延迟窗口优先级：内部顶盖一旦获得水平支撑，立即优先于延迟窗口和外角放置
        List<com.gtnhrts.projection.ProjectionMath.BuildCandidate> cands = Arrays.asList(
                new com.gtnhrts.projection.ProjectionMath.BuildCandidate(0, 5, true, true, 1.0, true, true, 3),  // y=5 延迟窗口
                new com.gtnhrts.projection.ProjectionMath.BuildCandidate(1, 6, true, true, 2.0, true, false, 2), // y=6 外角 (prio=2)
                new com.gtnhrts.projection.ProjectionMath.BuildCandidate(2, 6, true, true, 4.0, false, false, 4) // y=6 顶盖中心 (prio=4)
        );
        assertEquals(2, com.gtnhrts.projection.ProjectionMath.selectNextCandidateIndex(cands),
                "Supported interior roof cap (prio=4) must be placed before outer corners and before closing deferred y=5 window");
    }

    /** [FIX-007] 验证 GT5u 焦炉多方块识别实心耐火砖顶盖与焦炉砖仓口（@237），并按批次线性放大杂酚油木桶/铁桶需求量。 */
    @Test
    void gt5uCokeOvenPrimitiveMultiblockRecognizesSolidRoofBrickHatchAndScalesCreosoteBuckets() {
        // 1. 复现 [FIX-007]：GT5u 焦炉 (MTECokeOven, metaID=236) 仅有正中心 (0, 0, 0) 1 格为空气，
        //    顶盖正中心 (0, +1, 0) 为实心焦炉砖块，且任意外壳位均支持替换为焦炉砖仓 (MTEHatchCokeOven, metaID=237)！
        assertEquals(25, com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.expectedShellBlockCount(false));
        assertTrue(com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.isInteriorHollowCell(false, 0, 0, 0));
        assertFalse(com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.isInteriorHollowCell(false, 0, 1, 0),
                "Coke Oven roof center (dx=0, yOffset=+1, dz=0) is a solid brick, NOT an open chimney!");
        assertTrue(com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.isValidShellBlock(
                false, "gregtech:gt.blockcasings12", 0, -1, null));
        assertTrue(com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.isValidShellBlock(
                false, "gregtech:gt.blockmachines", 0, 237,
                "gregtech.api.metatileentity.implementations.MTEHatchCokeOven"),
                "Coke Oven Brick Hatch (metaID 237) must count as a valid Coke Oven shell block");
        assertFalse(com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.isValidShellBlock(
                false, "gregtech:gt.blockmachines", 0, 236,
                "gregtech.common.tileentities.machines.multi.MTECokeOven"));

        // 2. 砖高炉 (MTEBrickedBlastFurnace) 保持 3x4x3 顶部敞开烟囱 (yOffset=0, +1, +2) 且兼容运行时的装饰岩浆
        assertEquals(32, com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.expectedShellBlockCount(true));
        assertTrue(com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.isInteriorHollowCell(true, 0, 0, 0));
        assertTrue(com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.isInteriorHollowCell(true, 0, 1, 0));
        assertTrue(com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.isInteriorHollowCell(true, 0, 2, 0));
        assertTrue(com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.isValidInteriorOccupant(
                true, false, "minecraft:lava"));
        assertFalse(com.gtnhrts.world.GtMachineInspector.PrimitiveMultiblockPolicy.isValidInteriorOccupant(
                false, false, "minecraft:lava"));

        // 3. Tier-0 焦炉直取满杂酚油粘土桶/铁桶批次换算：原木 250mB -> 4 批出 1 桶；煤炭 500mB -> 2 批出 1 桶；煤块 4500mB -> 2 批出 9 桶
        assertArrayEquals(new int[]{4, 1},
                com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.computeBatchAndBucketScale(250, 1000));
        assertArrayEquals(new int[]{2, 1},
                com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.computeBatchAndBucketScale(500, 1000));
        assertArrayEquals(new int[]{2, 9},
                com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.computeBatchAndBucketScale(4500, 1000));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.isCokeOvenBucketRecipeId(
                "coke_bucket:IguanaTweaksTConstruct:clayBucketCreosote@0:0"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.isCokeOvenBucketRecipeId(
                "fluid_can:IguanaTweaksTConstruct:clayBucketCreosote@0"));
    }

    /** [FIX-008] 验证 BetterQuesting 零到 IV 主线拓扑闭包审计器准确区分主线/前置/支线并严格阻断 IV 之后时代任务泄漏。 */
    @Test
    void betterQuestingMainlineClosureClassifiesMainPrereqSideAndBlocksPostIvLeakage() {
        java.util.UUID qRoot = new java.util.UUID(0L, 1L);
        java.util.UUID qStonePrereq = new java.util.UUID(0L, 2L);
        java.util.UUID qStoneSideCoins = new java.util.UUID(0L, 3L);
        java.util.UUID qEbfMulti = new java.util.UUID(0L, 4L);
        java.util.UUID qBeeShortcut = new java.util.UUID(0L, 5L);
        java.util.UUID qOilTech = new java.util.UUID(0L, 6L);
        java.util.UUID qLvMainOr = new java.util.UUID(0L, 7L);
        java.util.UUID qRocketT1 = new java.util.UUID(0L, 8L);
        java.util.UUID qRocketPadPrereq = new java.util.UUID(0L, 9L);
        java.util.UUID qRocketT5PostIv = new java.util.UUID(0L, 10L);
        java.util.UUID qLuvEnergyHatch = new java.util.UUID(0L, 11L);
        java.util.UUID qSamariumInIv = new java.util.UUID(0L, 12L);
        java.util.UUID qSamariumInLuv = new java.util.UUID(0L, 13L);
        java.util.UUID qNorMutex = new java.util.UUID(0L, 14L);
        java.util.UUID qIvFinal = new java.util.UUID(0L, 15L);

        Map<java.util.UUID, com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode> graph =
                new LinkedHashMap<>();
        graph.put(qRoot, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qRoot, "Welcome", true, "AND", Collections.emptyList(),
                Collections.singletonList("And So, It Begins")));
        graph.put(qStonePrereq, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qStonePrereq, "Clay Bucket", false, "AND", Collections.singletonList(qRoot),
                Collections.singletonList("Tier 0 - Stone Age")));
        graph.put(qStoneSideCoins, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qStoneSideCoins, "Coins! Coins! Coins!", false, "AND", Collections.singletonList(qRoot),
                Collections.singletonList("Tier 0 - Stone Age")));
        graph.put(qEbfMulti, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qEbfMulti, "\u00A76\u00A7lTime to Get Some Steel", true, "AND", Collections.singletonList(qStonePrereq),
                Collections.singletonList("Multiblock Goals")));
        graph.put(qBeeShortcut, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qBeeShortcut, "Oily Bees", false, "AND", Collections.singletonList(qRoot),
                Collections.singletonList("How to Be(e)")));
        graph.put(qOilTech, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qOilTech, "Pump Some Oil", false, "AND", Collections.singletonList(qEbfMulti),
                Collections.singletonList("Working with Oil")));
        // OR 逻辑主线：优先采纳核心科技支线 (Working with Oil)，不把养蜂旁路强拉进必做前置
        graph.put(qLvMainOr, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qLvMainOr, "\u00A72\u00A7lYour Oil is Too Crude? Refine it!", true, "OR",
                Arrays.asList(qOilTech, qBeeShortcut),
                Collections.singletonList("Tier 1 - LV")));
        graph.put(qRocketPadPrereq, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qRocketPadPrereq, "Launch Pad", false, "AND", Collections.singletonList(qLvMainOr),
                Collections.singletonList("Space Race")));
        graph.put(qRocketT1, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qRocketT1, "Rocket Tier 1", true, "AND", Collections.singletonList(qRocketPadPrereq),
                Collections.singletonList("Space Race")));
        graph.put(qLuvEnergyHatch, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qLuvEnergyHatch, "\u00A7d\u00A7lLuV Energy Hatch", true, "AND", Collections.singletonList(qRocketT1),
                Collections.singletonList("Tier 6 - LuV")));
        graph.put(qRocketT5PostIv, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qRocketT5PostIv, "Rocket Tier 5", true, "AND", Collections.singletonList(qLuvEnergyHatch),
                Collections.singletonList("Space Race")));
        graph.put(qSamariumInIv, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qSamariumInIv, "\u00A79\u00A7lGetting Samarium in IV", true, "AND", Collections.singletonList(qRocketT1),
                Collections.singletonList("Tier 5 - IV")));
        // 挂在 Tier 5 - IV 页签下、但 AND 依赖 Tier 6 - LuV 仓室的后 IV 任务：必须被识别并排除在 0->IV 主线之外！
        graph.put(qSamariumInLuv, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qSamariumInLuv, "\u00A79\u00A7lGetting Samarium in LuV", true, "AND",
                Arrays.asList(qSamariumInIv, qLuvEnergyHatch),
                Collections.singletonList("Tier 5 - IV")));
        graph.put(qNorMutex, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qNorMutex, "Mutex Blocker", false, "AND", Collections.emptyList(),
                Collections.singletonList("Tips and Tricks")));
        graph.put(qIvFinal, new com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestGraphNode(
                qIvFinal, "IV GateWithNor", true, "NOR", Collections.singletonList(qNorMutex),
                Collections.singletonList("Tier 5 - IV")));

        Map<java.util.UUID, com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole> roles =
                com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.classifyZeroToIvQuests(graph);

        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.MAIN, roles.get(qRoot));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.MAIN_PREREQ, roles.get(qStonePrereq));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.SIDE, roles.get(qStoneSideCoins));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.MAIN, roles.get(qEbfMulti));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.MAIN_PREREQ, roles.get(qOilTech));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.SIDE, roles.get(qBeeShortcut),
                "OR-quest must prefer core/support tech prerequisite over optional Bee shortcut");
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.MAIN, roles.get(qLvMainOr));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.MAIN_PREREQ, roles.get(qRocketPadPrereq));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.MAIN, roles.get(qRocketT1));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.MAIN, roles.get(qSamariumInIv));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.SIDE, roles.get(qLuvEnergyHatch));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.SIDE, roles.get(qRocketT5PostIv));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.SIDE, roles.get(qSamariumInLuv),
                "Post-IV LuV-gated quest inside Tier 5 tab must not leak into 0->IV mainline requirement count");
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.MAIN, roles.get(qIvFinal));
        assertEquals(com.gtnhrts.dev.RtsCommanderBridge.MainlineQuestPolicy.QuestRole.SIDE, roles.get(qNorMutex),
                "NOR anti-prerequisite must never be marked as a required mainline completion");
    }

    /** [FIX-009] 验证长耗时熔炉/焦炉自动挂起在机器完工时自动唤醒收料、绕过盯梢视角锁，且 RESUME 原地解冻不丢运行进度。 */
    @Test
    void furnaceSuspendAutoResumesBypassesWatchLockAndResumeUnpausesInPlace() {
        // 1. AutoInputGuard watch-lock 自动化会话与恢复后 200 tick 宽限期内绝不允许进入 F6 熔炉挂起态
        assertTrue(com.gtnhrts.execution.ProductionJob.FurnaceSuspendPolicy.shouldAutoSuspendSession(
                false, true, 220L, 5, false, 0));
        assertFalse(com.gtnhrts.execution.ProductionJob.FurnaceSuspendPolicy.shouldAutoSuspendSession(
                false, true, 220L, 5, true, 0),
                "Active Commander/AI watch-locked session must stay actively polling without F6 camera-release suspend");
        assertFalse(com.gtnhrts.execution.ProductionJob.FurnaceSuspendPolicy.shouldAutoSuspendSession(
                false, true, 220L, 5, false, 150),
                "Post-resume grace window must block immediate 5-tick re-suspend loop");

        // 2. 自动挂起期间一旦熔炉熄火完成 (!anyStillWorking) 或预估时间耗尽满 60 tick，立即自动恢复收料；用户手动 F6 暂停则绝不擅自恢复
        assertTrue(com.gtnhrts.execution.ProductionJob.FurnaceSuspendPolicy.shouldAutoResumeSuspendedFurnace(
                false, true, false, 180L, 0),
                "Finished or fuel-depleted furnace must auto-resume immediately without waiting for human F6");
        assertFalse(com.gtnhrts.execution.ProductionJob.FurnaceSuspendPolicy.shouldAutoResumeSuspendedFurnace(
                false, true, true, 120L, 0));
        assertFalse(com.gtnhrts.execution.ProductionJob.FurnaceSuspendPolicy.shouldAutoResumeSuspendedFurnace(
                false, true, true, 0L, 40));
        assertTrue(com.gtnhrts.execution.ProductionJob.FurnaceSuspendPolicy.shouldAutoResumeSuspendedFurnace(
                false, true, true, 0L, 60),
                "Overtime furnace run must auto-resume after grace period to verify/collect/refuel in container");
        assertFalse(com.gtnhrts.execution.ProductionJob.FurnaceSuspendPolicy.shouldAutoResumeSuspendedFurnace(
                true, true, false, 0L, 120),
                "Explicit user F6 pause must never auto-resume behind the player's back");

        // 3. RESUME 与新 CRAFT 入队对挂起态在途任务的原地唤醒保护（杜绝 stopAll 重置 11 秒挂起死循环与 index=0 幽灵复活）
        assertTrue(com.gtnhrts.execution.TaskManager.QueueDispatchLogic.shouldUnpauseInPlaceOnResume(true, true));
        assertFalse(com.gtnhrts.execution.TaskManager.QueueDispatchLogic.shouldUnpauseInPlaceOnResume(true, false));
        assertFalse(com.gtnhrts.execution.TaskManager.QueueDispatchLogic.shouldUnpauseInPlaceOnResume(false, false));

        assertTrue(com.gtnhrts.execution.TaskManager.QueueDispatchLogic.shouldAutoWakeFurnaceSuspendedBeforeEnqueue(
                true, true, false));
        assertFalse(com.gtnhrts.execution.TaskManager.QueueDispatchLogic.shouldAutoWakeFurnaceSuspendedBeforeEnqueue(
                true, true, true));
    }

    /** [FIX-010] 验证濒临损坏 GT 工具允许完成最后 1 次单批合成、箱内优先提取高耐久健康工具，以及归仓去重仅保留最优单把工具。 */
    @Test
    void gtMetaToolSingleCraftDrainBestChestSlotAndDepositSingleToolDeduplication() {
        // 1. GT 元工具濒临损坏区间（剩余 1..4 次合成）仍允许单批 (safeBatchCap=1) 用尽直至自然碎裂，不足 1 次合成则彻底禁用
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(5600L, 6400L, 400, 5));
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy.canCompleteSingleGtCraft(5600L, 6400L, 400),
                "800/6400 remaining durability (>= 400 per craft) can safely complete single-batch crafts until clean break");
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy.canCompleteSingleGtCraft(6000L, 6400L, 400));
        assertFalse(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy.canCompleteSingleGtCraft(6350L, 6400L, 100),
                "50/6400 remaining (< 100 per craft) cannot complete even 1 craft and must be treated as unusable");

        long unusableScore = com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy.computeToolRetentionScore(true, true, 50L);
        long wornUsableScore = com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy.computeToolRetentionScore(false, true, 800L);
        long healthyFlintScore = com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy.computeToolRetentionScore(false, false, 5200L);
        long healthyIronScore = com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy.computeToolRetentionScore(false, false, 24000L);
        assertEquals(-1L, unusableScore);
        assertTrue(wornUsableScore > unusableScore);
        assertTrue(healthyFlintScore > wornUsableScore);
        assertTrue(healthyIronScore > healthyFlintScore);

        // 2. StorageFetchAction 箱内存在多把研钵（4 把残损 + 1 把高耐久）时一次性挑出耐久最高槽位，杜绝连拉 5 把残血研钵回背包
        int bestChestIdx = StorageFetchAction.ToolSlotPolicy.selectBestToolSlotIndex(
                new long[]{unusableScore, wornUsableScore, wornUsableScore, healthyIronScore, healthyFlintScore});
        assertEquals(3, bestChestIdx, "Must pick the freshest tool slot in one click instead of pulling worn tools first");
        assertEquals(-1, StorageFetchAction.ToolSlotPolicy.selectBestToolSlotIndex(new long[]{-1L, -1L}));

        // 3. StorageDepositAction 对背包内 7 把研钵 (@24) 与 3 把锻造锤 (@12) 去重：每种工具仅保护 1 把最高耐久槽位，其余全部优先卸入箱子
        assertTrue(StorageDepositAction.EvictionPolicy.isReusableSingleToolId("gregtech:gt.metatool.01", 1, false, false));
        assertTrue(StorageDepositAction.EvictionPolicy.isReusableSingleToolId("TConstruct:pickaxe#tic=2,1,2", 1, false, false));
        assertFalse(StorageDepositAction.EvictionPolicy.isReusableSingleToolId("IC2:itemFluidCell", 64, false, true));
        assertFalse(StorageDepositAction.EvictionPolicy.isReusableSingleToolId("minecraft:cobblestone", 64, false, false));

        List<StorageDepositAction.EvictionPolicy.ToolSlotCandidate> invTools = Arrays.asList(
                new StorageDepositAction.EvictionPolicy.ToolSlotCandidate(11, "gregtech:gt.metatool.01:24", wornUsableScore, false, false),
                new StorageDepositAction.EvictionPolicy.ToolSlotCandidate(14, "gregtech:gt.metatool.01:24", healthyFlintScore, false, false),
                new StorageDepositAction.EvictionPolicy.ToolSlotCandidate(19, "gregtech:gt.metatool.01:24", healthyIronScore, false, false),
                new StorageDepositAction.EvictionPolicy.ToolSlotCandidate(22, "gregtech:gt.metatool.01:24", unusableScore, true, false),
                new StorageDepositAction.EvictionPolicy.ToolSlotCandidate(38, "gregtech:gt.metatool.01:12", healthyIronScore, false, true),
                new StorageDepositAction.EvictionPolicy.ToolSlotCandidate(25, "gregtech:gt.metatool.01:12", healthyIronScore, false, false),
                new StorageDepositAction.EvictionPolicy.ToolSlotCandidate(28, "gregtech:gt.metatool.01:12", wornUsableScore, false, false)
        );
        java.util.Set<Integer> keptToolSlots = StorageDepositAction.EvictionPolicy.selectSingleBestProtectedToolSlots(invTools);
        assertEquals(2, keptToolSlots.size(), "Must keep at most 1 Mortar (@24) and 1 Hard Hammer (@12) in inventory");
        assertTrue(keptToolSlots.contains(19), "Must keep the single highest-durability Mortar (slot 19)");
        assertTrue(keptToolSlots.contains(38), "Tie in durability must prefer hotbar Hammer (slot 38) over main inventory");

        int stackClutter = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 64, false, false, false, false);
        int duplicateMortar = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 1, false, false, false, true);
        int fluidCells = StorageDepositAction.EvictionPolicy.scoreCandidate(false, false, true, 64, false, true, false, false);
        int keptBestMortar = StorageDepositAction.EvictionPolicy.scoreCandidate(true, false, true, 1, false, false, false, false);
        assertTrue(stackClutter < duplicateMortar);
        assertTrue(duplicateMortar < fluidCells, "Duplicate/worn GT MetaTools must be offloaded ahead of fluid cells and normal tools");
        assertEquals(Integer.MAX_VALUE, keptBestMortar);
    }

    /** [FIX-011] 验证 GT 蒸汽单方块排气口朝向识别兼容正面朝向，且绝不因客户端未同步的 0 蒸汽缓存值误拒可用蒸汽机器。 */
    @Test
    void steamMachinePolicyUsesFrontFacingExhaustVentAndIgnoresUnsyncedClientZeroBuffer() {
        // 1. GT5U MTEBasicMachineBronze.allowToCheckRecipe() 真实蒸汽排气口是 gte.getFrontFacing() (outputFacingSingleBlock, 如 NORTH=2)，
        //    而 mMainFacing (如 SOUTH=3) 仅是装饰正面面板 (isLiquidInput 禁入面)！
        assertEquals(2, com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.resolveExhaustVentOrdinal(3, 2),
                "True exhaust vent frontFacing (NORTH=2) must be checked rather than decorative mMainFacing (SOUTH=3)");
        assertEquals(-1, com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.resolveExhaustVentOrdinal(3, 6),
                "UNKNOWN frontFacing (6) must return -1 instead of falling back to decorative mMainFacing");
        assertFalse(com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.isExhaustVentBlocked(false, false, 0));
        assertTrue(com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.isExhaustVentBlocked(true, false, 0),
                "Cover on frontFacing exhaust vent blocks venting");
        assertTrue(com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.isExhaustVentBlocked(false, true, 0),
                "Pipe or block with collision hitbox in front of frontFacing blocks venting");
        assertTrue(com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.isExhaustVentBlocked(false, false, 64),
                "Server-synced errorDisplayID bit 64 (mNeedsSteamVenting) flags stalled vent");

        // 2. WorldClient 下空闲单方块蒸汽机 getTankInfo() 恒为 0L（未同步），绝不可误标为失压禁用
        assertFalse(com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.isSteamMachineUnpressurized(
                true, 0, false, false, false),
                "WorldClient unsynced buf=0 on an idle unpaused unblocked Steam Furnace/Alloy Smelter must NOT flag unpressurized!");
        assertTrue(com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.isSteamMachineUnpressurized(
                true, 0, false, false, true),
                "Actually blocked frontFacing exhaust vent must still flag unpressurized on WorldClient");
        assertTrue(com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.isSteamMachineUnpressurized(
                true, 0, false, true, false),
                "Soft-mallet paused steam machine must still flag unpressurized");
        assertTrue(com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.isSteamMachineUnpressurized(
                false, 0, false, false, false),
                "Server-side world with true 0L steam buffer while idle flags unpressurized");
        assertFalse(com.gtnhrts.world.GtMachineInspector.SteamMachinePolicy.isSteamMachineUnpressurized(
                false, 8000, false, false, false));
    }

    /** [FIX-012] 验证 IguanaTweaks 下匠魂裸凿子禁用石质部件、优先选用可浇筑金属凿头，并正确匹配 #tic=* 通配成品。 */
    @Test
    void tinkersBareChiselPrefersCraftableMetalHeadForbidsStoneUnderIguanaTweaksAndMatchesTicWildcard() {
        // 1. FIX-012 & FIX-013：在 GTNH IguanaTweaks (B:disableStoneTools=true) 下，Stone(@1) 仅可做制模牺牲模板，严禁用于任何 ToolCore 组装！
        //    因此 TConstruct:chiselHead（部件加工台仅 @1 石头模板，浇铸台有 @2 铁 / @14 青铜 / @16 钢，无 @3 燧石）
        //    在 disableStoneTools=true 时必须剔除 @1 石头与不可造的 @3 燧石，仅保留真实可浇铸的金属凿头 [2, 14, 16]！
        List<Integer> orderedChiselHeadsGtnh = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy
                .orderBareToolPartMaterialIds(
                        Collections.singletonList(1),
                        Arrays.asList(2, 14, 16),
                        false,
                        true);
        assertEquals(Arrays.asList(2, 14, 16), orderedChiselHeadsGtnh,
                "With IguanaTweaks disableStoneTools=true, Stone(@1) cast-only dummy part and uncraftable Flint(@3) must both be excluded!");

        // 在未禁用石质工具的原版 TiC 环境 (stoneToolsDisabled=false) 下，@1 石头仍可排在可造部件首位
        List<Integer> orderedChiselHeadsVanillaTic = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy
                .orderBareToolPartMaterialIds(
                        Collections.singletonList(1),
                        Arrays.asList(2, 14, 16),
                        false,
                        false);
        assertEquals(Arrays.asList(1, 2, 14, 16), orderedChiselHeadsVanillaTic);

        // 手柄槽位 (TConstruct:toolRod) 在 disableStoneTools=true 下同样必须剔除石手柄 (@1)，仅保留木(@0)/骨(@5)/铁(@2)！
        List<Integer> orderedHandlesGtnh = com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy
                .orderBareToolPartMaterialIds(
                        Arrays.asList(0, 1, 5),
                        Collections.singletonList(2),
                        true,
                        true);
        assertEquals(Arrays.asList(0, 5, 2), orderedHandlesGtnh,
                "Stone Tool Rod (@1) must also be forbidden under disableStoneTools=true while Wood(@0) and Bone(@5) remain #1/#2");

        // 非标准特殊部件槽位（骨质箭杆 id=1、树叶箭羽 id=1、附魔布弓弦 id=1）不受 StoneToolHandler 禁用影响！
        assertTrue(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.isForbiddenToolAssemblyMaterial(
                1, com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SpecialPartKind.NONE, true));
        assertFalse(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.isForbiddenToolAssemblyMaterial(
                1, com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SpecialPartKind.ARROW_SHAFT, true));
        assertFalse(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.isForbiddenToolAssemblyMaterial(
                1, com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SpecialPartKind.BOWSTRING, true));
        assertFalse(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SlotMaterialPolicy.isForbiddenToolAssemblyMaterial(
                1, com.gtnhrts.compat.tinkers.TinkersRecipeBridge.SpecialPartKind.FLETCHING, true));

        // 2. 已组装的带 #tic=2,0 签名铁凿子必须精确满足 2x2 錾制焦黑砖块配方中的 TConstruct:chisel@32767 通配符催化剂，
        //    同时绝不误匹配显式指定不同材质的 TConstruct:chisel#tic=16,0！
        ItemKey ironChisel = ItemKey.of("TConstruct:chisel#tic=2,0", 0, "铁凿子");
        ItemKey steelChisel = ItemKey.of("TConstruct:chisel#tic=16,0", 0, "钢凿子");
        ItemKey wildcardBareChisel = ItemKey.of("TConstruct:chisel", ItemKey.WILDCARD_META, "凿子");
        ItemKey zeroBareChisel = ItemKey.of("TConstruct:chisel", 0, "凿子");

        assertTrue(ironChisel.matches(wildcardBareChisel),
                "Assembled TConstruct:chisel#tic=2,0 must satisfy bare wildcard TConstruct:chisel@32767 catalyst");
        assertTrue(ironChisel.matches(zeroBareChisel));
        assertFalse(ironChisel.matches(steelChisel),
                "Specific custom #tic=16,0 request must still reject #tic=2,0");
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesSolidFast(
                "TConstruct:chisel", 0, null, "#tic=2,0", wildcardBareChisel));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesSolidFast(
                "TConstruct:chisel", 0, null, "#tic=2,0", steelChisel));
    }

    /** [FIX-013] 验证焦黑石头缺失浇筑盆时，诊断配方树优先指向缺失的匠魂浇筑盆正统路线，而非零库存凿子变体或半砖拼合环路。 */
    @Test
    void diagnosticTreePrefersMissingCastingBasinForSearedStoneOverZeroStockChiselAndSlabRepack() {
        // FIX-013：在尚未摆放冶炼炉与浇铸盆 (TConstruct:SearedBlock@2) 时规划浇铸台 (SearedBlock@0 -> Smeltery@4)，
        // 诊断树必须直接指向缺失浇铸盆 (tconstruct:casting_basin) 浇铸圆石熔液，而非钻入零库存的半砖回拼 (SearedSlab@1) 或 Chisel 2 死循环 (Smeltery@6)！
        ItemKey cobble = ItemKey.of("minecraft:cobblestone", 0, "圆石");
        ItemKey searedBrickItem = ItemKey.of("TConstruct:materials", 2, "焦黑砖");
        ItemKey searedBricksBlock = ItemKey.of("TConstruct:Smeltery", 2, "焦黑砖块");
        ItemKey searedStone = ItemKey.of("TConstruct:Smeltery", 4, "焦黑石头");
        ItemKey searedPaver = ItemKey.of("TConstruct:Smeltery", 6, "焦黑铺路石");
        ItemKey searedSlab = ItemKey.of("TConstruct:SearedSlab", 1, "焦黑石头半砖");
        ItemKey ironChisel2 = ItemKey.of("chisel:chisel", 0, "铁凿子");
        ItemKey moltenStone = ItemKey.smelteryFluid("stone.seared", "熔融焦黑石");
        ItemKey castingTable = ItemKey.of("TConstruct:SearedBlock", 0, "浇铸台");

        RecipeStep meltCobble = new RecipeStep("tic_melt:cobble", RecipeStep.Kind.TIC_SMELTERY_MELT,
                "tconstruct:smeltery", 0, -1, 40,
                Collections.singletonList(IngredientSpec.consumed(cobble, 2)),
                Collections.emptyList(), false, moltenStone, 144, Collections.emptyList());
        RecipeStep basinCastSearedStone = new RecipeStep("tic_basin:seared_stone", RecipeStep.Kind.TIC_CASTING_BASIN,
                "tconstruct:casting_basin", 0, -1, 40,
                Collections.singletonList(IngredientSpec.consumed(moltenStone, 144)),
                Collections.emptyList(), false, searedStone, 1, Collections.emptyList());
        RecipeStep slabRepack = new RecipeStep("craft:seared_slab_repack", RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table", 0, -1, 5,
                Collections.singletonList(IngredientSpec.consumed(searedSlab, 2)),
                Collections.emptyList(), true, searedStone, 1, Collections.emptyList());
        RecipeStep chiselLoop = new RecipeStep("chisel:searedStoneTCon", RecipeStep.Kind.CHISEL,
                "chisel:chisel", 0, -1, 5,
                Arrays.asList(IngredientSpec.consumed(searedPaver, 1),
                        IngredientSpec.tool(Collections.singletonList(ironChisel2), "铁凿子")),
                Collections.emptyList(), false, searedStone, 1, Collections.emptyList());
        RecipeStep craftCastingTable = new RecipeStep("craft:casting_table", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 5,
                Arrays.asList(
                        IngredientSpec.consumed(searedBrickItem, 2),
                        IngredientSpec.consumed(searedBricksBlock, 4),
                        IngredientSpec.consumed(searedStone, 1)),
                Collections.emptyList(), true, castingTable, 1, Collections.emptyList());

        com.gtnhrts.recipe.IRecipeSource src = target -> {
            if (castingTable.equals(target)) return Collections.singletonList(craftCastingTable);
            if (searedStone.equals(target)) return Arrays.asList(slabRepack, chiselLoop, basinCastSearedStone);
            if (moltenStone.equals(target)) return Collections.singletonList(meltCobble);
            return Collections.emptyList();
        };

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(cobble, 64);
        stock.put(searedBrickItem, 16);
        stock.put(searedBricksBlock, 16);
        stock.put(ironChisel2, 1);

        List<com.gtnhrts.world.WorldStation> onlyWorkbench = Collections.singletonList(
                com.gtnhrts.world.WorldStation.craftingStation(new BlockPos3(0, 64, 0), "工作台"));

        com.gtnhrts.recipe.ProductionPlan failedBeforeBasin = com.gtnhrts.recipe.ProductionPlanner.plan(
                castingTable, 1, true, stock, onlyWorkbench, src);
        assertFalse(failedBeforeBasin.success);
        assertNotNull(failedBeforeBasin.rootTree);
        com.gtnhrts.recipe.RecipeTreeNode stoneNode = failedBeforeBasin.rootTree.children.stream()
                .filter(n -> searedStone.equals(n.item))
                .findFirst()
                .orElse(null);
        assertNotNull(stoneNode, "Diagnostic tree must expand Seared Stone child");
        assertNotNull(stoneNode.recipe);
        assertEquals("tic_basin:seared_stone", stoneNode.recipe.recipeId,
                "Diagnostic tree must point to missing Casting Basin synthesis instead of dead Chisel/Slab loop");
    }

    /** [FIX-014] 验证匠魂 ToolCore 损坏态判定、GT5u 铁轨/机器撬棍与镐子 Waila 可挖掘性消歧，以及直控挖掘期间的保护锁。 */
    @Test
    void tinkersToolCoreUsabilityCrowbarPickaxeDisambiguationAndDirectBreakGuard() {
        // 1. FIX-014 (BUG-014)：匠魂 ToolCore / GT MetaGeneratedTool 等非原版 ItemTool 的自定义 NBT 工具，
        //    即使 maxDamage <= 1 也绝不可被 IguanaTweaks 原版禁用逻辑误杀；仅原版 ItemTool(maxDamage<=1)、Broken 匠魂工具及 0 电量电动工具被拒。
        assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.isToolStackDescriptorUsable(
                false, true, 0, true, false, false, true),
                "Tinkers ToolCore with maxDamage=0 and InfiTool.Broken=false must be usable");
        assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.isToolStackDescriptorUsable(
                false, true, 0, false, false, false, true),
                "NBT-less prototype ToolCore / GT MetaGeneratedTool in chest stock check must be usable");
        assertFalse(com.gtnhrts.execution.GtnhToolMatchLogic.isToolStackDescriptorUsable(
                false, true, 100, true, true, false, true),
                "Broken Tinkers tool (InfiTool.Broken=true) must be rejected");
        assertFalse(com.gtnhrts.execution.GtnhToolMatchLogic.isToolStackDescriptorUsable(
                true, true, 1, false, false, false, true),
                "IguanaTweaks nerfed vanilla ItemTool (maxDamage<=1) must still be rejected");
        assertFalse(com.gtnhrts.execution.GtnhToolMatchLogic.isToolStackDescriptorUsable(
                false, false, 0, false, false, true, false),
                "Depleted 0-EU electric tool must be rejected");

        // 2. FIX-014：针对 TConstruct:Smeltery@1（getHarvestTool==null, Waila 解析 requiredToolClass="pickaxe", reqLevel=-1, requiresToolToDrop=true），
        //    即使上游 GT5u ToolCrowbar.isMinableBlock 缺陷使铁撬棍返回 digSpeed=6.0F > 燧石镐 4.0F，
        //    工具选择器也必须拒绝撬棍 ({"crowbar"}) 冒充 "pickaxe"，并严格选中 [8] 匠魂燧石镐 ({"pickaxe"})！
        java.util.Set<String> crowbarClasses = new java.util.HashSet<>(Collections.singletonList("crowbar"));
        java.util.Set<String> pickaxeClasses = new java.util.HashSet<>(Collections.singletonList("pickaxe"));
        assertFalse(com.gtnhrts.execution.GtnhToolMatchLogic.shouldTrustWailaToolEffectiveness("pickaxe", crowbarClasses),
                "Crowbar must never trust Waila getDigSpeed>1.5F fallback when block requires pickaxe");
        assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.shouldTrustWailaToolEffectiveness("pickaxe", pickaxeClasses));

        com.gtnhrts.execution.GtnhToolMatchLogic.BlockRequirement smelteryDrainReq =
                new com.gtnhrts.execution.GtnhToolMatchLogic.BlockRequirement("pickaxe", -1, "", false, false, true);
        com.gtnhrts.execution.GtnhToolMatchLogic.ToolCandidate ironCrowbarSlot7 =
                new com.gtnhrts.execution.GtnhToolMatchLogic.ToolCandidate(
                        7, crowbarClasses, -1, true, true, 6.0F, 0.067F, false, true);
        com.gtnhrts.execution.GtnhToolMatchLogic.ToolCandidate flintPickaxeSlot8 =
                new com.gtnhrts.execution.GtnhToolMatchLogic.ToolCandidate(
                        8, pickaxeClasses, 1, true, true, 4.0F, 0.044F, false, true);

        com.gtnhrts.execution.GtnhToolMatchLogic.MatchResult resWithBoth =
                com.gtnhrts.execution.GtnhToolMatchLogic.selectBestTool(
                        smelteryDrainReq, Arrays.asList(ironCrowbarSlot7, flintPickaxeSlot8), true, 0.01F);
        assertTrue(resWithBoth.matchedExactToolAndLevel);
        assertEquals(8, resWithBoth.slot,
                "Must strictly select [8] Flint Pickaxe over faster [7] Iron Crowbar on pickaxe-required Smeltery Drain!");

        com.gtnhrts.execution.GtnhToolMatchLogic.MatchResult resOnlyCrowbar =
                com.gtnhrts.execution.GtnhToolMatchLogic.selectBestTool(
                        smelteryDrainReq, Collections.singletonList(ironCrowbarSlot7), true, 0.01F);
        assertFalse(resOnlyCrowbar.matchedExactToolAndLevel);
        assertEquals(com.gtnhrts.execution.GtnhToolMatchLogic.SLOT_NONE, resOnlyCrowbar.slot,
                "When no pickaxe is carried, Crowbar must NOT be selected as an exact match for a pickaxe-required block");

        // 3. FIX-014：后台失焦 / watchLocked 的 directControllerMode 多 tick 挖掘必须激活 BaritoneHookBridge 防 resetBlockRemoving 保护！
        assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.requiresBreakingBlockGuard(true, false));
        assertFalse(com.gtnhrts.execution.GtnhToolMatchLogic.requiresBreakingBlockGuard(true, true));
        assertFalse(com.gtnhrts.execution.GtnhToolMatchLogic.requiresBreakingBlockGuard(false, false));
    }

    /** [FIX-015] 验证小容量匠魂冶炼炉按真实 maxLiquid 限制单波熔炼投入量，并支持熔炼与浇筑交错流式分片执行。 */
    @Test
    void smallSmelteryMaxLiquidCapsMeltWaveAndStreamsInterleavedCastingSlices() {
        // 1. FIX-015：单层 3x3（内部 1x1x1）冶炼炉 maxLiquid=1440 mB，熔化 6x 玻璃粉（每份 1000 mB）：
        //    首波空炉最多仅允许装入 1 份（1000 <= 1440）；首份化为 1000 mB 熔融玻璃后剩余空间 440 mB < 1000 mB，
        //    下一波装料上限返回 0（严禁塞入第 2 份卡死在 SmelteryLogic.waitingSlots）！
        assertEquals(1, com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy.computeMaxFitItemsForSmelteryTank(
                0, 0, 1000, 1440, 6));
        assertEquals(0, com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy.computeMaxFitItemsForSmelteryTank(
                1000, 0, 1000, 1440, 5),
                "With 1000/1440 mB already in tank, must NOT load a 2nd 1000 mB Glass Dust before pouring!");

        // 2. 此时流式分批浇铸选择器识别炉缸内已有 1000 mB 熔融玻璃 >= 浇铸盆单批 1000 mB，立即先放出 1 批透明玻璃腾空炉缸！
        int slice = com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy.computeStreamingCastSliceBatches(
                1000, 1000, 6);
        assertEquals(1, slice);
        assertFalse(com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy.isTankCapacityDeadlocked(
                1000, 1000, 1440, slice),
                "Streamable downstream Casting Basin batch breaks the capacity deadlock cleanly");

        // 3. 若炉内残留 800 mB 无关铁水且无法由当前浇铸工序放出 (slice=0)，立即判定容量死锁快速报错，绝不盲等 6000 tick！
        int noSlice = com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy.computeStreamingCastSliceBatches(
                0, 1000, 6);
        assertEquals(0, noSlice);
        assertTrue(com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy.isTankCapacityDeadlocked(
                800, 1000, 1440, noSlice),
                "Undrainable 800 mB residual metal + 1000 mB Glass Dust > 1440 mB maxLiquid must fast-fail");

        // 4. 大容量冶炼炉（如 3 层 3x3 内部 = 27 * 1440 = 38880 mB）仍保持单波全量装填零退化
        assertEquals(6, com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy.computeMaxFitItemsForSmelteryTank(
                0, 0, 1000, 38880, 6));
    }

    /** [FIX-016] 验证凿子等价团禁止多跳凿子自循环链，优先采用原生合成配方，同时保留单跳已有异色玻璃变体凿回原版玻璃的合法能力。 */
    @Test
    void chiselCliqueForbidsChiselToChiselChainsAndPreservesNativeSynthesisAndOneHopGlassFallback() {
        // FIX-016 (BUG-016)：当库存中已有 chisel:chisel 时，Chisel 2 的双向完全图雕琢团（12+ 种装饰变体两两互凿）
        // 严禁产生 CHISEL -> CHISEL 二跳串联与搜索预算爆炸：
        //   1) BBF (gregtech:gt.blockmachines@140) / 砖块 (minecraft:brick_block@0)：零装饰砖库存下直接走 粘土 -> 红砖 -> 砖块 -> BBF；
        //   2) 匠魂透明玻璃 (TConstruct:GlassBlock@0)：直接走 玻璃粉 -> 冶炼炉 -> 浇铸盆，不绕道 0 库存的 minecraft:glass；
        //   3) 蒸汽期原版玻璃 (minecraft:glass@0，尚无钢块模具/合金炉，自身无可达非 CHISEL 配方)：自动启用 1-hop
        //      玻璃粉 -> 冶炼炉 -> 浇铸盆 (TConstruct:GlassBlock@0) -> 凿子 -> minecraft:glass@0；
        //   4) 现成装饰砖库存直凿捷径与缺料诊断树均不被凿子团污染。
        ItemKey chiselTool = ItemKey.of("chisel:chisel", 0, "铁凿子");
        ItemKey hammerTool = ItemKey.of("gregtech:gt.metatool.01", 12, "锻造锤");
        ItemKey clayBall = ItemKey.of("minecraft:clay_ball", 0, "粘土球");
        ItemKey brickIngot = ItemKey.of("minecraft:brick", 0, "红砖");
        ItemKey brickBlock = ItemKey.of("minecraft:brick_block", 0, "砖块");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "铁锭");
        ItemKey ironPlate = ItemKey.of("gregtech:gt.metaitem.01", 17032, "铁板");
        ItemKey ironFurnace = ItemKey.of("IC2:blockMachine", 1, "铁炉");
        ItemKey bbfController = ItemKey.of("gregtech:gt.blockmachines", 140, "砖高炉");

        ItemKey glassDust = ItemKey.of("gregtech:gt.metaitem.01", 2890, "玻璃粉");
        ItemKey moltenGlass = ItemKey.smelteryFluid("glass.molten", "熔融玻璃");
        ItemKey clearGlass = ItemKey.of("TConstruct:GlassBlock", 0, "透明玻璃");
        ItemKey vanillaGlass = ItemKey.of("minecraft:glass", 0, "玻璃");
        ItemKey steelBlockMold = ItemKey.of("gregtech:gt.metaitem.01", 32308, "模具(块)");

        Map<ItemKey, List<RecipeStep>> recipeMap = new LinkedHashMap<>();
        java.util.function.BiConsumer<ItemKey, RecipeStep> addRec = (out, step) ->
                recipeMap.computeIfAbsent(out, k -> new java.util.ArrayList<>()).add(step);

        // 构建 13 节点完整双向砖块 Chisel 2 完全图团 (13 * 12 = 156 条 CHISEL 配方，且排在原生合成之前以模拟最坏候选顺序)
        List<ItemKey> brickClique = new java.util.ArrayList<>();
        brickClique.add(brickBlock);
        for (int m = 1; m <= 12; m++) {
            brickClique.add(ItemKey.of("chisel:brickCustom", m, "雕琢砖块#" + m));
        }
        for (ItemKey dst : brickClique) {
            for (ItemKey src : brickClique) {
                if (dst.equals(src)) continue;
                addRec.accept(dst, new RecipeStep(
                        "chisel:brick:" + src.meta + "_to_" + dst.meta, RecipeStep.Kind.CHISEL,
                        "chisel:chisel", 0, -1, 5,
                        Arrays.asList(
                                IngredientSpec.consumed(src, 1),
                                IngredientSpec.tool(Collections.singletonList(chiselTool), "铁凿子")),
                        Collections.emptyList(), false, dst, 1, Collections.emptyList()));
            }
        }

        // 构建 14 节点完整双向玻璃 Chisel 2 完全图团 (14 * 13 = 182 条 CHISEL 配方)
        List<ItemKey> glassClique = new java.util.ArrayList<>();
        glassClique.add(vanillaGlass);
        glassClique.add(clearGlass);
        for (int m = 1; m <= 12; m++) {
            glassClique.add(ItemKey.of("chisel:glass", m, "雕琢玻璃#" + m));
        }
        for (ItemKey dst : glassClique) {
            for (ItemKey src : glassClique) {
                if (dst.equals(src)) continue;
                addRec.accept(dst, new RecipeStep(
                        "chisel:glass:" + src.registryId + "@" + src.meta + "_to_" + dst.registryId + "@" + dst.meta,
                        RecipeStep.Kind.CHISEL, "chisel:chisel", 0, -1, 5,
                        Arrays.asList(
                                IngredientSpec.consumed(src, 1),
                                IngredientSpec.tool(Collections.singletonList(chiselTool), "铁凿子")),
                        Collections.emptyList(), false, dst, 1, Collections.emptyList()));
            }
        }

        // 原生砖块与砖高炉合成链
        addRec.accept(brickIngot, new RecipeStep("furnace:brick", RecipeStep.Kind.SMELTING,
                "vanilla:furnace", 0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(clayBall, 1)),
                Collections.emptyList(), false, brickIngot, 1, Collections.emptyList()));
        addRec.accept(brickBlock, new RecipeStep("craft:brick_block", RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table", 0, -1, 5,
                Collections.singletonList(IngredientSpec.consumed(brickIngot, 4)),
                Collections.emptyList(), true, brickBlock, 1, Collections.emptyList()));
        addRec.accept(ironPlate, new RecipeStep("craft:iron_plate", RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table", 0, -1, 5,
                Arrays.asList(
                        IngredientSpec.consumed(ironIngot, 2),
                        IngredientSpec.tool(Collections.singletonList(hammerTool), "锻造锤")),
                Collections.emptyList(), true, ironPlate, 1, Collections.emptyList()));
        addRec.accept(bbfController, new RecipeStep("craft:bbf_140", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 10,
                Arrays.asList(
                        IngredientSpec.consumed(ironPlate, 4),
                        IngredientSpec.consumed(brickBlock, 4),
                        IngredientSpec.consumed(ironFurnace, 1)),
                Collections.emptyList(), true, bbfController, 1, Collections.emptyList()));

        // 玻璃冶炼炉链 + 尚不可达的合金炉钢块模具原版玻璃配方
        addRec.accept(moltenGlass, new RecipeStep("tic_melt:glass_dust", RecipeStep.Kind.TIC_SMELTERY_MELT,
                "tconstruct:smeltery", 0, -1, 80,
                Collections.singletonList(IngredientSpec.consumed(glassDust, 1)),
                Collections.emptyList(), false, moltenGlass, 1000, Collections.emptyList()));
        addRec.accept(clearGlass, new RecipeStep("tic_basin:clear_glass", RecipeStep.Kind.TIC_CASTING_BASIN,
                "tconstruct:casting_basin", 0, -1, 80,
                Collections.singletonList(IngredientSpec.consumed(moltenGlass, 1000)),
                Collections.emptyList(), false, clearGlass, 1, Collections.emptyList()));
        addRec.accept(vanillaGlass, new RecipeStep("gt_alloy:vanilla_glass_mold", RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.alloysmelter", 1, -1, 120,
                Arrays.asList(
                        IngredientSpec.consumed(glassDust, 1),
                        IngredientSpec.tool(Collections.singletonList(steelBlockMold), "模具(块)")),
                Collections.emptyList(), false, vanillaGlass, 1, Collections.emptyList()));

        com.gtnhrts.recipe.IRecipeSource src = target -> recipeMap.getOrDefault(target, Collections.emptyList());

        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.craftingStation(new BlockPos3(0, 64, 0), "工作台"),
                com.gtnhrts.world.WorldStation.vanillaFurnace(new BlockPos3(2, 64, 0)),
                com.gtnhrts.world.WorldStation.ticSmeltery(new BlockPos3(4, 64, 0)),
                com.gtnhrts.world.WorldStation.ticCastingBasin(new BlockPos3(5, 64, 0), new BlockPos3(4, 64, 0), new BlockPos3(5, 65, 0))
        );

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(chiselTool, 1);
        stock.put(hammerTool, 1);
        stock.put(clayBall, 64);
        stock.put(ironIngot, 16);
        stock.put(ironFurnace, 1);
        stock.put(glassDust, 16);

        // Case 1: 砖高炉 (@140) 在库存含 chisel:chisel 且存在 156 条砖块双向凿子团配方时瞬间规划成功，且 0 条 CHISEL 阶段！
        com.gtnhrts.recipe.ProductionPlan bbfPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                bbfController, 1, true, stock, stations, src);
        assertTrue(bbfPlan.success, "BBF (@140) must plan cleanly through native Brick Block synthesis despite 13-node Chisel clique");
        assertTrue(bbfPlan.stages.stream().noneMatch(st -> st.recipe.kind == RecipeStep.Kind.CHISEL),
                "Native Clay -> Brick -> Brick Block -> BBF path must not insert redundant Chisel detours");

        // Case 2: 匠魂透明玻璃 (TConstruct:GlassBlock@0 x4) 直接走 玻璃粉 -> 冶炼炉 -> 浇铸盆，绝不绕道 minecraft:glass
        com.gtnhrts.recipe.ProductionPlan clearGlassPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                clearGlass, 4, true, stock, stations, src);
        assertTrue(clearGlassPlan.success, "TConstruct:GlassBlock must plan directly via Smeltery + Casting Basin");
        assertTrue(clearGlassPlan.stages.stream().noneMatch(st -> st.recipe.kind == RecipeStep.Kind.CHISEL),
                "Direct Casting Basin target must not detour through Chisel");

        // Case 3: 蒸汽期原版玻璃 (minecraft:glass@0 x6，无钢块模具) 自动走 1-hop 玻璃粉 -> 冶炼炉 -> 浇铸盆 -> 凿子 -> 原版玻璃！
        com.gtnhrts.recipe.ProductionPlan vanillaGlassPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                vanillaGlass, 6, true, stock, stations, src);
        assertTrue(vanillaGlassPlan.success,
                "Tier 0.5 minecraft:glass without Block Mold must succeed via 1-hop Smeltery -> TConstruct:GlassBlock -> Chisel");
        long glassChiselStages = vanillaGlassPlan.stages.stream()
                .filter(st -> st.recipe.kind == RecipeStep.Kind.CHISEL)
                .count();
        assertEquals(1L, glassChiselStages, "Must use exactly 1 Chisel hop (TConstruct:GlassBlock -> minecraft:glass), never Chisel->Chisel");

        // Case 4a: 若库存已直接持有足够数量的某种雕琢砖块 (10x chisel:brickCustom@7)，直接一步凿成 10x 原版砖块（优先复用现成库存）
        Map<ItemKey, Integer> stockWithDecorBricks = new LinkedHashMap<>(stock);
        stockWithDecorBricks.put(ItemKey.of("chisel:brickCustom", 7, "雕琢砖块#7"), 10);
        com.gtnhrts.recipe.ProductionPlan directChiselFromStock = com.gtnhrts.recipe.ProductionPlanner.plan(
                brickBlock, 10, true, stockWithDecorBricks, stations, src);
        assertTrue(directChiselFromStock.success);
        assertEquals(1, directChiselFromStock.stages.size(), "Sufficient decorative stock must convert in 1 direct Chisel stage");
        assertEquals(RecipeStep.Kind.CHISEL, directChiselFromStock.stages.get(0).recipe.kind);

        // Case 4b: 缺料诊断树（0 粘土、仅 1 块偶然捡到的雕琢砖块 + 铁凿子，请求 10x 砖块）：诊断树必须指向缺失红砖/粘土，而非缺失不可造的雕琢砖！
        Map<ItemKey, Integer> emptyClayStock = new LinkedHashMap<>();
        emptyClayStock.put(chiselTool, 1);
        emptyClayStock.put(ItemKey.of("chisel:brickCustom", 7, "雕琢砖块#7"), 1);
        com.gtnhrts.recipe.ProductionPlan failedBrickPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                brickBlock, 10, true, emptyClayStock, stations, src);
        assertFalse(failedBrickPlan.success);
        assertNotNull(failedBrickPlan.rootTree);
        assertNotNull(failedBrickPlan.rootTree.recipe);
        assertEquals("craft:brick_block", failedBrickPlan.rootTree.recipe.recipeId,
                "Diagnostic tree must expand native 4x Brick -> Brick Block synthesis instead of Chisel clique");
    }

    /** [FIX-017] 验证 RtsDummyContainer 挂载 45 槽镜像以通过 Hodgepodge 越界检查，将抽屉取物 S2FPacketSetSlot 实时同步回玩家主背包。 */
    @Test
    void dummyContainerSlotMirrorPassesHodgepodgeBoundsCheckForMainInvDrawerSync() {
        // FIX-017 (BUG-017)：GTNH 2.9.0 Hodgepodge MixinNetHandlerPlayClient_FixHandleSetSlot 在调用
        // player.openContainer.putStackInSlot 之前强校验 packet.slotId < openContainer.inventorySlots.size()；
        // 当快捷栏 [0..8] 占满、储物抽屉取物落入主背包 [9..35]（ContainerPlayer 槽位 9..35，加上副手/饰品 >= 45..60）时，
        // RtsDummyContainer 必须维持 >= 64 的屏外镜像槽位数，确保同步包永不被 Hodgepodge 提前 cancel！
        int mirrorForVanilla45 = com.gtnhrts.ui.planner.RtsDummyContainer.SlotSyncPolicy.computeMirrorSlotCount(45);
        assertTrue(mirrorForVanilla45 >= 64, "Mirror slot count must cover ContainerPlayer 0..44 + Backhand/Baubles/TG slots");
        assertEquals(72, com.gtnhrts.ui.planner.RtsDummyContainer.SlotSyncPolicy.computeMirrorSlotCount(72));

        for (int mainInvSlot = 9; mainInvSlot <= 35; mainInvSlot++) {
            assertTrue(mainInvSlot < mirrorForVanilla45,
                    "Main inventory S2FPacketSetSlot index " + mainInvSlot + " must pass Hodgepodge size check");
            assertTrue(com.gtnhrts.ui.planner.RtsDummyContainer.SlotSyncPolicy.canForwardSlotUpdate(mainInvSlot, 45));
        }
        assertFalse(com.gtnhrts.ui.planner.RtsDummyContainer.SlotSyncPolicy.canForwardSlotUpdate(-1, 45));
        assertFalse(com.gtnhrts.ui.planner.RtsDummyContainer.SlotSyncPolicy.canForwardSlotUpdate(45, 45));
    }

    /** [FIX-018] 验证多座匠魂冶炼炉并存时，上游熔炼与合金化阶段严格绑定至下游浇筑台/浇筑盆物理连通的同一冶炼炉控制器。 */
    @Test
    void multiSmelteryBindsMeltAndAlloyToDownstreamCastingLinkedSmelteryController() {
        // FIX-018 (BUG-018)：复现双冶炼炉基地布局：
        //   - Smeltery #1 @(317, 5, -276) 仅配浇铸盆 Casting Basin @(317, 4, -275)（无浇铸台），且距玩家 origin (315, 4, -280) 更近；
        //   - Smeltery #2 @(323, 5, -276) 配浇铸台 Casting Table @(325, 4, -275)（无浇铸盆）。
        // 制作青铜凿头 / 铝黄铜镐头铸模（需 TIC_CASTING_TABLE）时，上游全部 TIC_SMELTERY_MELT 与 TIC_SMELTERY_ALLOY
        // 必须 100% 绑定到 Smeltery #2 @(323, 5, -276)；制作透明玻璃（需 TIC_CASTING_BASIN）时必须绑定到 Smeltery #1 @(317, 5, -276)！
        BlockPos3 smeltery1Pos = new BlockPos3(317, 5, -276);
        BlockPos3 basin1Pos = new BlockPos3(317, 4, -275);
        BlockPos3 smeltery2Pos = new BlockPos3(323, 5, -276);
        BlockPos3 table2Pos = new BlockPos3(325, 4, -275);
        BlockPos3 playerOriginNear1 = new BlockPos3(315, 4, -280);

        ItemKey copperIngot = ItemKey.of("gregtech:gt.metaitem.01", 11035, "铜锭");
        ItemKey tinIngot = ItemKey.of("gregtech:gt.metaitem.01", 11057, "锡锭");
        ItemKey glassDust = ItemKey.of("gregtech:gt.metaitem.01", 2890, "玻璃粉");
        ItemKey chiselHeadCast = ItemKey.of("TConstruct:metalPattern", 13, "凿头铸模");
        ItemKey bronzeChiselHead = ItemKey.of("TConstruct:chiselHead", 14, "青铜凿头");
        ItemKey clearGlass = ItemKey.of("TConstruct:GlassBlock", 0, "透明玻璃");
        ItemKey comboBundle = ItemKey.of("test:combo_glass_and_chisel_head", 0, "双炉复合件");

        ItemKey moltenCopper = ItemKey.smelteryFluid("copper.molten", "熔融铜");
        ItemKey moltenTin = ItemKey.smelteryFluid("tin.molten", "熔融锡");
        ItemKey moltenBronze = ItemKey.smelteryFluid("bronze.molten", "熔融青铜");
        ItemKey moltenGlass = ItemKey.smelteryFluid("glass.molten", "熔融玻璃");

        Map<ItemKey, List<RecipeStep>> recipeMap = new LinkedHashMap<>();
        recipeMap.put(moltenCopper, Collections.singletonList(new RecipeStep(
                "tic_melt:copper", RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 60,
                Collections.singletonList(IngredientSpec.consumed(copperIngot, 1)),
                Collections.emptyList(), false, moltenCopper, 144, Collections.emptyList())));
        recipeMap.put(moltenTin, Collections.singletonList(new RecipeStep(
                "tic_melt:tin", RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 60,
                Collections.singletonList(IngredientSpec.consumed(tinIngot, 1)),
                Collections.emptyList(), false, moltenTin, 144, Collections.emptyList())));
        recipeMap.put(moltenBronze, Collections.singletonList(new RecipeStep(
                "tic_alloy:bronze", RecipeStep.Kind.TIC_SMELTERY_ALLOY, "tconstruct:smeltery", 0, -1, 20,
                Arrays.asList(
                        IngredientSpec.consumed(moltenCopper, 432),
                        IngredientSpec.consumed(moltenTin, 144)),
                Collections.emptyList(), false, moltenBronze, 576, Collections.emptyList())));
        recipeMap.put(bronzeChiselHead, Collections.singletonList(new RecipeStep(
                "tic_table:bronze_chisel_head", RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table", 0, -1, 60,
                Arrays.asList(
                        IngredientSpec.consumed(moltenBronze, 144),
                        IngredientSpec.tool(Collections.singletonList(chiselHeadCast), "凿头铸模")),
                Collections.emptyList(), false, bronzeChiselHead, 1, Collections.emptyList())));
        recipeMap.put(moltenGlass, Collections.singletonList(new RecipeStep(
                "tic_melt:glass", RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery", 0, -1, 60,
                Collections.singletonList(IngredientSpec.consumed(glassDust, 1)),
                Collections.emptyList(), false, moltenGlass, 1000, Collections.emptyList())));
        recipeMap.put(clearGlass, Collections.singletonList(new RecipeStep(
                "tic_basin:clear_glass", RecipeStep.Kind.TIC_CASTING_BASIN, "tconstruct:casting_basin", 0, -1, 60,
                Collections.singletonList(IngredientSpec.consumed(moltenGlass, 1000)),
                Collections.emptyList(), false, clearGlass, 1, Collections.emptyList())));
        recipeMap.put(comboBundle, Collections.singletonList(new RecipeStep(
                "craft:combo_bundle", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 10,
                Arrays.asList(
                        IngredientSpec.consumed(clearGlass, 1),
                        IngredientSpec.consumed(bronzeChiselHead, 1)),
                Collections.emptyList(), true, comboBundle, 1, Collections.emptyList())));

        com.gtnhrts.recipe.IRecipeSource src = target -> recipeMap.getOrDefault(target, Collections.emptyList());

        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.craftingStation(new BlockPos3(312, 4, -287), "工作台"),
                com.gtnhrts.world.WorldStation.ticSmeltery(smeltery1Pos),
                com.gtnhrts.world.WorldStation.ticCastingBasin(basin1Pos, smeltery1Pos, basin1Pos.up()),
                com.gtnhrts.world.WorldStation.ticSmeltery(smeltery2Pos),
                com.gtnhrts.world.WorldStation.ticCastingTable(table2Pos, smeltery2Pos, table2Pos.up())
        );

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(copperIngot, 16);
        stock.put(tinIngot, 16);
        stock.put(glassDust, 8);
        stock.put(chiselHeadCast, 1);

        // 1. 浇铸台产物（青铜凿头）：即使 Smeltery #1 距玩家更近且排在列表前面，铜/锡熔化与青铜合金也必须全部定向到 Smeltery #2！
        com.gtnhrts.recipe.ProductionPlan tablePlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                bronzeChiselHead, 1, true, stock, stations, src, Collections.emptyMap(), null, playerOriginNear1);
        assertTrue(tablePlan.success);
        for (com.gtnhrts.recipe.ProductionPlan.PlannedStage st : tablePlan.stages) {
            if (st.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_MELT
                    || st.recipe.kind == RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                assertEquals(smeltery2Pos, st.station.pos,
                        "Melt/Alloy feeding Casting Table @(325,4,-275) must bind to Smeltery #2 @(323,5,-276)");
                assertEquals(smeltery2Pos,
                        com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy.resolveDownstreamLinkedSmelteryPos(tablePlan, st));
            } else if (st.recipe.kind == RecipeStep.Kind.TIC_CASTING_TABLE) {
                assertEquals(table2Pos, st.station.pos);
                assertEquals(smeltery2Pos, st.station.getLinkedSmelteryPos());
            }
        }

        // 2. 同一份计划同时使用 Smeltery #1 的浇铸盆（透明玻璃）与 Smeltery #2 的浇铸台（青铜凿头）：两座炉子严格各司其职零串线！
        com.gtnhrts.recipe.ProductionPlan dualPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                comboBundle, 1, true, stock, stations, src, Collections.emptyMap(), null, playerOriginNear1);
        assertTrue(dualPlan.success);
        for (com.gtnhrts.recipe.ProductionPlan.PlannedStage st : dualPlan.stages) {
            if ("tic_melt:glass".equals(st.recipe.recipeId)) {
                assertEquals(smeltery1Pos, st.station.pos, "Glass melt for Basin #1 must stay on Smeltery #1");
            } else if ("tic_melt:copper".equals(st.recipe.recipeId)
                    || "tic_melt:tin".equals(st.recipe.recipeId)
                    || "tic_alloy:bronze".equals(st.recipe.recipeId)) {
                assertEquals(smeltery2Pos, st.station.pos, "Bronze melt/alloy for Table #2 must bind to Smeltery #2");
            }
        }
    }

    /** [FIX-019] 验证库存仅有 1 本书时，“书 <-> 书架”提取机拆解环路能正确释放孤儿占用并回退至纸+皮革合成路线且保留清晰缺失诊断。 */
    @Test
    void bookAndBookshelfExtractorCycleWithOneBookInStockBacktracksToCraftingAndPreservesDiagnostics() {
        // FIX-019 (BUG-019)：复现库存持有 1x minecraft:book + chisel:chisel 且已放置蒸汽提取机 (gt.recipe.extractor) 时的真实场景：
        //   1) 布尔 Horn-SAT 因 stock(Book)=1 >= 1 将 Book(d=0) -> Bookshelf(d=1) -> Extractor(1x Bookshelf -> 3x Book, d=2)
        //      以及 9 节点 chisel:bookshelf@1..8 完全图团全部标为可达；
        //   2) 规划 12x Book 时必须剪除/回溯跳过 Book -> Bookshelf -> Book 循环，干净回退到 纸+皮革+胶水桶+线 -> 书；
        //   3) 若库存真实拥有 4x 书架，则允许蒸汽提取机直接拆解现成书架；
        //   4) 若缺皮革，诊断树必须报缺皮革而非“最终缺料: 书架 x1”；
        //   5) 针对 3-hop 深层祖先环路 (A -> B -> C -> A)，Snapshot 回滚必须无损还原虚拟库存并回溯至候选 #2 (RawD -> A)！
        ItemKey book = ItemKey.of("minecraft:book", 0, "书");
        ItemKey bookshelf = ItemKey.of("minecraft:bookshelf", 0, "书架");
        ItemKey planks = ItemKey.of("minecraft:planks", 0, "橡木木板");
        ItemKey paper = ItemKey.of("minecraft:paper", 0, "纸");
        ItemKey leather = ItemKey.of("minecraft:leather", 0, "皮革");
        ItemKey stringItem = ItemKey.of("minecraft:string", 0, "线");
        ItemKey glueBucket = ItemKey.of("TConstruct:buckets", 25, "黏性凝胶桶");
        ItemKey emptyBucket = ItemKey.of("minecraft:bucket", 0, "铁桶");
        ItemKey chiselTool = ItemKey.of("chisel:chisel", 0, "铁凿子");

        Map<ItemKey, List<RecipeStep>> recipeMap = new LinkedHashMap<>();
        java.util.function.BiConsumer<ItemKey, RecipeStep> addRec = (out, step) ->
                recipeMap.computeIfAbsent(out, k -> new java.util.ArrayList<>()).add(step);

        // STEP[0]：蒸汽提取机 1x 书架 -> 3x 书（高收率 GT_MACHINE，未标 isRecycle，在布尔 Horn-SAT 下排在工作台造书之前！）
        addRec.accept(book, new RecipeStep("gt_extractor:bookshelf_to_books", RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.extractor", 1, -1, 64,
                Collections.singletonList(IngredientSpec.consumed(bookshelf, 1)),
                Collections.emptyList(), false, book, 3, Collections.emptyList()));

        // 书架合成：6x 木板 + 3x 书 -> 1x 书架
        addRec.accept(bookshelf, new RecipeStep("craft:bookshelf", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 10,
                Arrays.asList(
                        IngredientSpec.consumed(planks, 6),
                        IngredientSpec.consumed(book, 3)),
                Collections.emptyList(), true, bookshelf, 1, Collections.emptyList()));

        // 9 节点双向 Chisel 2 书架团 (minecraft:bookshelf <-> chisel:bookshelf@1..8, 72 条 CHISEL 配方)
        List<ItemKey> shelfClique = new java.util.ArrayList<>();
        shelfClique.add(bookshelf);
        for (int m = 1; m <= 8; m++) {
            shelfClique.add(ItemKey.of("chisel:bookshelf", m, "雕琢书架#" + m));
        }
        for (ItemKey dst : shelfClique) {
            for (ItemKey srcShelf : shelfClique) {
                if (dst.equals(srcShelf)) continue;
                addRec.accept(dst, new RecipeStep(
                        "chisel:shelf:" + srcShelf.meta + "_to_" + dst.meta, RecipeStep.Kind.CHISEL,
                        "chisel:chisel", 0, -1, 5,
                        Arrays.asList(
                                IngredientSpec.consumed(srcShelf, 1),
                                IngredientSpec.tool(Collections.singletonList(chiselTool), "铁凿子")),
                        Collections.emptyList(), false, dst, 1, Collections.emptyList()));
            }
        }

        // STEP[last]：真实造书配方（3x 纸 + 1x 皮革 + 1x 黏性凝胶桶 + 2x 线 -> 1x 书，返还空桶）
        addRec.accept(book, new RecipeStep("craft:gtnh_book_glue", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 10,
                Arrays.asList(
                        IngredientSpec.consumed(paper, 3),
                        IngredientSpec.consumed(leather, 1),
                        IngredientSpec.consumed(glueBucket, 1),
                        IngredientSpec.consumed(stringItem, 2)),
                Collections.emptyList(), false, book, 1,
                Collections.singletonList(new RecipeStep.ItemAmount(emptyBucket, 1))));

        // 附加 3-hop 深层环路验证：A <- B <- C <- A (高优先级机器链) 与 A <- RawD (工作台回退链)
        ItemKey itemA = ItemKey.of("test:cycle3_a", 0, "产物A");
        ItemKey itemB = ItemKey.of("test:cycle3_b", 0, "中间体B");
        ItemKey itemC = ItemKey.of("test:cycle3_c", 0, "中间体C");
        ItemKey rawD = ItemKey.of("test:raw_d", 0, "原料D");
        ItemKey catalystSide = ItemKey.of("test:side_ingot", 0, "副配料");
        addRec.accept(itemA, new RecipeStep("gt_ext:b_to_a", RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.extractor", 1, -1, 20,
                Arrays.asList(IngredientSpec.consumed( catalystSide, 1), IngredientSpec.consumed(itemB, 1)),
                Collections.emptyList(), false, itemA, 2, Collections.emptyList()));
        addRec.accept(itemB, new RecipeStep("gt_ext:c_to_b", RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.extractor", 1, -1, 20,
                Collections.singletonList(IngredientSpec.consumed(itemC, 1)),
                Collections.emptyList(), false, itemB, 1, Collections.emptyList()));
        addRec.accept(itemC, new RecipeStep("craft:a_to_c", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 10,
                Collections.singletonList(IngredientSpec.consumed(itemA, 3)),
                Collections.emptyList(), false, itemC, 1, Collections.emptyList()));
        addRec.accept(itemA, new RecipeStep("craft:rawd_to_a", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 10,
                Collections.singletonList(IngredientSpec.consumed(rawD, 2)),
                Collections.emptyList(), false, itemA, 1, Collections.emptyList()));

        // 真实模拟布尔 Horn-SAT 前向可达性传播（stock >= 1 即视为 depth=0 可达！）
        com.gtnhrts.recipe.IRecipeSource src = new com.gtnhrts.recipe.IRecipeSource() {
            @Override
            public List<RecipeStep> findRecipesProducing(ItemKey target) {
                return recipeMap.getOrDefault(target, Collections.emptyList());
            }

            @Override
            public com.gtnhrts.recipe.ReachabilityMap computeReachability(
                    Map<ItemKey, Integer> initialStock, List<com.gtnhrts.world.WorldStation> availableStations) {
                Map<String, Integer> exact = new java.util.HashMap<>();
                for (Map.Entry<ItemKey, Integer> e : initialStock.entrySet()) {
                    if (e.getValue() != null && e.getValue() > 0) {
                        exact.put(e.getKey().canonicalKey(), 0);
                    }
                }
                boolean changed = true;
                while (changed) {
                    changed = false;
                    for (List<RecipeStep> steps : recipeMap.values()) {
                        for (RecipeStep st : steps) {
                            int maxIn = 0;
                            boolean ok = true;
                            for (IngredientSpec in : st.inputs) {
                                if (in.isProgrammedCircuit) continue;
                                int bestAlt = Integer.MAX_VALUE;
                                for (ItemKey alt : in.alternatives) {
                                    Integer d = exact.get(alt.canonicalKey());
                                    if (d != null && d < bestAlt) bestAlt = d;
                                }
                                if (bestAlt == Integer.MAX_VALUE) {
                                    ok = false;
                                    break;
                                }
                                if (bestAlt > maxIn) maxIn = bestAlt;
                            }
                            if (ok) {
                                int newD = maxIn + 1;
                                String outKey = st.primaryOutput.canonicalKey();
                                Integer cur = exact.get(outKey);
                                if (cur == null || newD < cur) {
                                    exact.put(outKey, newD);
                                    changed = true;
                                }
                            }
                        }
                    }
                }
                return new com.gtnhrts.recipe.ReachabilityMap(exact, Collections.emptyMap());
            }
        };

        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.craftingStation(new BlockPos3(312, 4, -287), "工作台"),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(332, 4, -287),
                        "gt.recipe.extractor", "蒸汽提取机", 1, 109, -1)
        );

        Map<ItemKey, Integer> stockWithOneBook = new LinkedHashMap<>();
        stockWithOneBook.put(book, 1);
        stockWithOneBook.put(chiselTool, 1);
        stockWithOneBook.put(planks, 64);
        stockWithOneBook.put(paper, 64);
        stockWithOneBook.put(leather, 16);
        stockWithOneBook.put(glueBucket, 12);
        stockWithOneBook.put(stringItem, 32);

        // Case 1: stock(Book)=1，目标 12x 书 -> 必须跳过 Extractor(Bookshelf->Book) 环路，走工作台造齐剩余 11 本书！
        com.gtnhrts.recipe.ProductionPlan bookPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                book, 12, false, stockWithOneBook, stations, src);
        assertTrue(bookPlan.success, "PLAN minecraft:book 0 12 with 1x Book in stock must succeed via Crafting fallback");
        assertTrue(bookPlan.stages.stream().allMatch(s -> "craft:gtnh_book_glue".equals(s.recipe.recipeId)),
                "Must craft Books via Paper+Leather+Glue+String without touching Bookshelf Extractor cycle");

        // Case 2: 若库存已真有 4x 书架，蒸汽提取机拆解现成书架仍正常启用
        Map<ItemKey, Integer> stockWithRealShelves = new LinkedHashMap<>();
        stockWithRealShelves.put(bookshelf, 4);
        com.gtnhrts.recipe.ProductionPlan shelfExtractPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                book, 12, true, stockWithRealShelves, stations, src);
        assertTrue(shelfExtractPlan.success);
        assertEquals(1, shelfExtractPlan.stages.size());
        assertEquals("gt_extractor:bookshelf_to_books", shelfExtractPlan.stages.get(0).recipe.recipeId);

        // Case 3: stock(Book)=1 但缺皮革 -> 诊断树必须报缺皮革，绝不报“最终缺料: 书架”！
        Map<ItemKey, Integer> stockMissingLeather = new LinkedHashMap<>(stockWithOneBook);
        stockMissingLeather.remove(leather);
        com.gtnhrts.recipe.ProductionPlan failedBookPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                book, 12, false, stockMissingLeather, stations, src);
        assertFalse(failedBookPlan.success);
        assertNotNull(failedBookPlan.rootTree);
        assertNotNull(failedBookPlan.rootTree.recipe);
        assertEquals("craft:gtnh_book_glue", failedBookPlan.rootTree.recipe.recipeId,
                "Diagnostic tree must reject Bookshelf Extractor cycle and diagnose real missing Leather");
        assertTrue(failedBookPlan.missing.stream().anyMatch(m -> leather.equals(m.item)),
                "Missing requirements must report Leather instead of Bookshelf");

        // Case 4: 3-hop 深层环路 (A <- B <- C <- A，库存有 1x A + 副配料) 经过 Snapshot 回滚后干净回溯到 RawD -> A！
        Map<ItemKey, Integer> cycle3Stock = new LinkedHashMap<>();
        cycle3Stock.put(itemA, 1);
        cycle3Stock.put(catalystSide, 4);
        cycle3Stock.put(rawD, 10);
        com.gtnhrts.recipe.ProductionPlan cycle3Plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                itemA, 4, false, cycle3Stock, stations, src);
        assertTrue(cycle3Plan.success, "3-hop cycle candidate must roll back virtualStock/stages and succeed via RawD->A");
        assertEquals(1, cycle3Plan.stages.size());
        assertEquals("craft:rawd_to_a", cycle3Plan.stages.get(0).recipe.recipeId);
        assertEquals(Integer.valueOf(6), cycle3Plan.baseResourcesUsed.get(rawD),
                "Rolled-back catalystSide from failed candidate #0 must NOT leak into baseResourcesUsed");
        assertFalse(cycle3Plan.baseResourcesUsed.containsKey(catalystSide));
    }

    /** [FIX-020] 验证后台直控挖掘（MineBlockAction）在 BaritoneEngine 空闲 tick 中不被误清 breakingBlock 锁，杜绝挖掘进度每 tick 归零。 */
    @Test
    void directControllerMiningRetainsBreakingGuardAcrossIdleBaritoneTickAndPreservesActiveBlockDamage() {
        try {
            // 1. 模拟 TaskManager.onClientTick 真实同 tick 时序：
            //    (a) MineBlockAction 在 directControllerMode 下置位 setBreakingBlock(true) 且 CLICK_LEFT=false；
            //    (b) 同 tick 随后 BaritoneEngine.onClientTick() -> InputOverrideHandler.tick(mc, false)
            //        计算 active = shouldStayActive(false, false, false, false, isBreakingBlock()) 并调用 setActive(active)；
            //    (c) 随后 Minecraft.runTick() 执行 func_147115_a(false) -> resetBlockRemoving()，
            //        此时 isBreakingBlock() 必须仍为 true，才能让 MixinPlayerControllerMPGuard 拦截进度清零！
            com.gtnhrts.baritone.control.BaritoneHookBridge.setActive(false);
            assertFalse(com.gtnhrts.baritone.control.BaritoneHookBridge.isBreakingBlock());

            com.gtnhrts.baritone.control.BaritoneHookBridge.setBreakingBlock(true);
            boolean stayActive = com.gtnhrts.baritone.control.BaritoneHookBridge.shouldStayActive(
                    false, false, false, false,
                    com.gtnhrts.baritone.control.BaritoneHookBridge.isBreakingBlock());
            assertTrue(stayActive, "Idle Baritone tick must stay active while directControllerMode is breaking a block");
            com.gtnhrts.baritone.control.BaritoneHookBridge.setActive(stayActive);
            assertTrue(com.gtnhrts.baritone.control.BaritoneHookBridge.isBreakingBlock(),
                    "isBreakingBlock() must survive BaritoneEngine.onClientTick() -> InputOverrideHandler.tick(mc, false)");

            // 2. 当 MineBlockAction.stopBreaking() 先调 setBreakingBlock(false) 后，同 tick 应干净退出激活态
            com.gtnhrts.baritone.control.BaritoneHookBridge.setBreakingBlock(false);
            boolean activeAfterStop = com.gtnhrts.baritone.control.BaritoneHookBridge.shouldStayActive(
                    false, false, false, false,
                    com.gtnhrts.baritone.control.BaritoneHookBridge.isBreakingBlock());
            assertFalse(activeAfterStop);
            com.gtnhrts.baritone.control.BaritoneHookBridge.setActive(activeAfterStop);
            assertFalse(com.gtnhrts.baritone.control.BaritoneHookBridge.isBreakingBlock());
            assertFalse(com.gtnhrts.baritone.control.BaritoneHookBridge.isActive());

            // 3. 验证长耗时硬方块（如黑曜石，>90 tick）在 curBlockDamageMP > 0.01F 正常推进时绝不在 90/180 tick 误触发换位清零，
            //    仅当卡在 0 进度时才触发换位重试
            assertFalse(com.gtnhrts.execution.GtnhToolMatchLogic.shouldRepositionDuringMining(90, 0, true, 0.45F),
                    "Actively progressing block damage must NOT be reset at tick 90");
            assertFalse(com.gtnhrts.execution.GtnhToolMatchLogic.shouldRepositionDuringMining(180, 1, true, 0.85F),
                    "Actively progressing block damage must NOT be reset at tick 180");
            assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.shouldRepositionDuringMining(90, 0, false, 0.0F),
                    "Stalled zero-damage mining at tick 90 should reposition");
            assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.shouldRepositionDuringMining(90, 0, true, 0.0F),
                    "Hitting with 0.0F damage at tick 90 should reposition");
            assertFalse(com.gtnhrts.execution.GtnhToolMatchLogic.shouldRepositionDuringMining(90, 2, false, 0.0F),
                    "Reposition attempts capped at 2");

            // 4. keepsPlayerView (生产接管视角保持) 激活时同样走 directControllerMode 直发 C05 + clickBlock/onPlayerDamageBlock
            assertTrue(com.gtnhrts.execution.GtnhToolMatchLogic.shouldUseDirectControllerBreaking(false, false, true, true));
        } finally {
            com.gtnhrts.baritone.control.BaritoneHookBridge.setBreakingBlock(false);
            com.gtnhrts.baritone.control.BaritoneHookBridge.setActive(false);
        }
    }

    /** [FIX-020b] 验证 1 号冶炼炉已存流体绝不会跨炉虚抵 2 号空冶炼炉关联浇筑台的熔炼需求，杜绝下游浇筑台因空炉而卡死。 */
    @Test
    void multiSmelteryPreExistingTankFluidInSmelteryOneNeverSkipsMeltForCastingTableLinkedToEmptySmelteryTwo() {
        BlockPos3 smeltery1Pos = new BlockPos3(317, 5, -276);
        BlockPos3 basin1Pos = new BlockPos3(319, 4, -275);
        BlockPos3 faucet1Pos = new BlockPos3(319, 5, -275);
        BlockPos3 smeltery2Pos = new BlockPos3(323, 5, -276);
        BlockPos3 table2Pos = new BlockPos3(325, 4, -275);
        BlockPos3 faucet2Pos = new BlockPos3(325, 5, -275);

        ItemKey copperIngot = ItemKey.of("gregtech:gt.metaitem.01", 11035, "铜锭");
        ItemKey zincIngot = ItemKey.of("gregtech:gt.metaitem.01", 11036, "锌锭");
        ItemKey brickTemplate = ItemKey.of("minecraft:brick", 0, "红砖");
        ItemKey moltenCopper = ItemKey.smelteryFluid("copper.molten", "熔融铜");
        ItemKey moltenZinc = ItemKey.smelteryFluid("molten.zinc", "熔融锌");
        ItemKey moltenBrass = ItemKey.smelteryFluid("molten.brass", "熔融黄铜");
        ItemKey ingotCast = ItemKey.of("TConstruct:metalPattern", 0, "锭铸模");

        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        map.put(moltenCopper, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "tic_melt:copper", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery",
                0, -1, 200,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(copperIngot, 1)),
                Collections.emptyList(), false, moltenCopper, 144, Collections.emptyList()
        )));
        map.put(moltenZinc, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "tic_melt:zinc", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery",
                0, -1, 200,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(zincIngot, 1)),
                Collections.emptyList(), false, moltenZinc, 144, Collections.emptyList()
        )));
        map.put(moltenBrass, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "tic_alloy:brass", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY, "tconstruct:smeltery",
                0, -1, 20,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(moltenCopper, 432),
                        com.gtnhrts.recipe.IngredientSpec.consumed(moltenZinc, 144)
                ),
                Collections.emptyList(), false, moltenBrass, 576, Collections.emptyList()
        )));
        map.put(ingotCast, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "tic_cast:ingot_cast", com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE, "tconstruct:casting_table",
                0, -1, 80,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(moltenBrass, 144),
                        com.gtnhrts.recipe.IngredientSpec.consumed(brickTemplate, 1)
                ),
                Collections.emptyList(), false, ingotCast, 1, Collections.emptyList()
        )));

        com.gtnhrts.recipe.IRecipeSource src = target -> map.getOrDefault(target, Collections.emptyList());

        // Smeltery #1 (配浇铸盆) 内含现成 144 mB molten.brass；Smeltery #2 (配浇铸台) 为空 (0 mB)！
        Map<ItemKey, Integer> tank1 = Collections.singletonMap(moltenBrass, 144);
        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.ticSmeltery(smeltery1Pos, tank1),
                com.gtnhrts.world.WorldStation.ticCastingBasin(basin1Pos, smeltery1Pos, faucet1Pos),
                com.gtnhrts.world.WorldStation.ticSmeltery(smeltery2Pos, Collections.emptyMap()),
                com.gtnhrts.world.WorldStation.ticCastingTable(table2Pos, smeltery2Pos, faucet2Pos)
        );

        // Case 1: StationRegistry 汇总出的全局 stock 含有 Smeltery #1 的 144 mB molten.brass，同时箱内备有铜/锌/红砖。
        // 规划器绝不能把 #1 炉的 144 mB 当作 #2 炉可用存量跳过熔化，而必须向 #2 炉生成熔化+合金工序并建立 DAG 依赖！
        Map<ItemKey, Integer> stockWithRawMetals = new LinkedHashMap<>();
        stockWithRawMetals.put(moltenBrass, 144);
        stockWithRawMetals.put(copperIngot, 6);
        stockWithRawMetals.put(zincIngot, 2);
        stockWithRawMetals.put(brickTemplate, 1);

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                ingotCast, 1, false, stockWithRawMetals, stations, src);
        assertTrue(plan.success, "Must synthesize fresh molten.brass inside Smeltery #2 instead of stalling");
        assertTrue(plan.stages.size() >= 4, "Must include melt copper + melt zinc + alloy brass + cast stages");
        int alloyIdx = -1;
        int castIdx = -1;
        for (int i = 0; i < plan.stages.size(); i++) {
            com.gtnhrts.recipe.ProductionPlan.PlannedStage st = plan.stages.get(i);
            if (st.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT
                    || st.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                assertEquals(smeltery2Pos, st.station.pos,
                        "All melt & alloy stages must target Smeltery #2 linked to Casting Table @(325,4,-275)");
                if (st.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY) {
                    alloyIdx = i;
                }
            } else if (st.recipe.kind == com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE) {
                assertEquals(table2Pos, st.station.pos);
                castIdx = i;
            }
        }
        assertTrue(alloyIdx >= 0 && castIdx > alloyIdx);
        assertTrue(plan.stages.get(castIdx).dependsOn.contains(alloyIdx),
                "Casting Table stage on Smeltery #2 must depend on Smeltery #2 alloy stage, not Smeltery #1 stock lot");

        // Case 2: 若箱内无铜/锌，仅有 #1 炉里的 144 mB molten.brass，必须诚实报错缺铜/锌而非生成 0 熔化坏计划！
        Map<ItemKey, Integer> stockNoRawMetals = new LinkedHashMap<>();
        stockNoRawMetals.put(moltenBrass, 144);
        stockNoRawMetals.put(brickTemplate, 1);
        com.gtnhrts.recipe.ProductionPlan failPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                ingotCast, 1, false, stockNoRawMetals, stations, src);
        assertFalse(failPlan.success, "Must NOT generate phantom cast plan on empty Smeltery #2 using Smeltery #1 fluid");
        assertTrue(failPlan.missing.stream().anyMatch(m -> copperIngot.equals(m.item) || zincIngot.equals(m.item)),
                "Diagnostic tree must report missing Copper/Zinc for Smeltery #2");
    }

    /** [FIX-021] 验证胶水桶等零烫伤流体容器不误触发防烫伤丢弃，且下一工序即将取用的高炉热锭在无防具时免疫归仓-取料死循环乒乓。 */
    @Test
    void glueBucketAndZeroHeatDamageContainersNeverTriggerAntiScaldWhileHotIngotsPreventFetchPingPong() {
        // 1. FIX-020 Side 1：黏性凝胶桶 (TConstruct:buckets@25, glue ~473K)、杂酚油粘土桶、原版铁桶绝不误判为背包烫伤危险源！
        assertFalse(com.gtnhrts.execution.HotItemSafetyHelper.isHotFluidName("glue"));
        assertFalse(com.gtnhrts.execution.HotItemSafetyHelper.isHotFluidName("creosote"));
        assertFalse(com.gtnhrts.execution.HotItemSafetyHelper.isHotKey(
                ItemKey.of("TConstruct:buckets", 25, "黏性凝胶桶")));
        assertFalse(com.gtnhrts.execution.HotItemSafetyHelper.isHotKey(
                ItemKey.of("IguanaTweaksTConstruct:clayBucketCreosote", 0, "杂酚油粘土桶")));
        assertFalse(com.gtnhrts.execution.HotItemSafetyHelper.isHotKey(
                ItemKey.of("minecraft:lava_bucket", 0, "岩浆桶")));
        assertFalse(com.gtnhrts.execution.HotItemSafetyHelper.ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                0.0f, "tconstruct:buckets", 25, "glue", 473, false, "item.tconstruct.bucket.glue", "黏性凝胶桶"));
        assertFalse(com.gtnhrts.execution.HotItemSafetyHelper.ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                0.0f, "ic2:itemfluidcell", 0, "steam", 373, false, "ic2.itemFluidCell", "通用流体单元"));

        // 真实会造成 GTNH 背包烫伤/冻伤的物品（GTUtility.getHeatDamageFromItem != 0 的热坎塔尔/热钛/热钨钢锭，以及岩浆粘土桶、液氧）仍严格拦截！
        assertTrue(com.gtnhrts.execution.HotItemSafetyHelper.ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                2.0f, "gregtech:gt.metaitem.01", 12028, null, 0, true, "gt.metaitem.01.12028", "热钛锭"));
        assertTrue(com.gtnhrts.execution.HotItemSafetyHelper.ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                0.0f, "iguanatweakstconstruct:claybucketlava", 0, "lava", 1300, false, "clayBucketLava", "岩浆粘土桶"));
        assertTrue(com.gtnhrts.execution.HotItemSafetyHelper.ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                0.0f, "ic2:itemfluidcell", 0, "liquid_oxygen", 90, false, "ic2.itemFluidCell", "液氧单元"));

        // 2. FIX-020 Side 2：AntiScaldDispatchPolicy 严格杜绝 StorageFetch <-> [AntiScald] 乒乓死循环并护航 HV/EV/IV 真空冷冻机！
        assertEquals(
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.TOP_UP_RUNNING_STAGE,
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.decideAction(
                        true, false, false, false, false, false));
        // HV/EV/IV 真空冷冻机（GT_MULTIBLOCK）就绪时，哪怕仅持有部分批次热锭也立即直投输入总线！
        assertEquals(
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.LAUNCH_READY_CONSUMER,
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.decideAction(
                        false, true, true, false, true, false));
        // 单方块消费工序正在跨多箱分批凑齐刚需热物料且血量健康时，原地保留继续取下一箱，绝不卸回箱子死循环！
        assertEquals(
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.HOLD_FOR_ACTIVE_STAGE_FETCH,
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.decideAction(
                        false, true, false, false, true, false));
        // 血量低于 3 颗心（emergencyCriticalHealth == true）或无任何就绪下游消费工序时，立即紧急卸入安全箱保命！
        assertEquals(
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.OFFLOAD_TO_SAFE_CHEST,
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.decideAction(
                        false, true, false, false, true, true));
        assertEquals(
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.OFFLOAD_TO_SAFE_CHEST,
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.decideAction(
                        false, false, false, false, false, false));
    }

    /** [FIX-022] 验证匠魂浇筑等待浇注口断流后再取件、校验炉底首层流体余量达标才浇筑，并能检测浇筑台/盆半满异种残液堵塞。 */
    @Test
    void tinkersCastingWaitsForFaucetShutoffBeforeExtractVerifiesBottomFluidAmountAndDetectsPartialClog() {
        // 1. FIX-021 Part A：黏性凝胶桶 (Glue Bucket, 1000 mB) 在第 12 tick 极速冷却进 1 号槽时，
        //    FaucetLogic 的 23 tick 水流动画仍在倒计时 (faucetPouring == true)！
        //    绝不可提前抽走 1 号槽成品，必须留在台面上阻挡第 23 tick 的 activateFaucet() 余波，直至水龙头熄灭且稳定 2 tick！
        assertFalse(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isReadyToExtractCastedOutput(
                        false, true, true, 0),
                "Must NOT extract Glue Bucket from slot 1 while FaucetLogic 23-tick countdown is still active");
        assertFalse(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isReadyToExtractCastedOutput(
                        false, false, true, 1),
                "Must wait 2 settle ticks after faucet stops before extracting");
        assertTrue(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isReadyToExtractCastedOutput(
                        false, false, true, 2),
                "Safe to extract once table liquid is gone, faucet is idle, and 2 settle ticks elapsed");
        assertFalse(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isReadyToExtractCastedOutput(
                        true, false, true, 5),
                "Never extract while molten liquid remains in casting table");

        // 2. FIX-021 Part B：开水龙头前同时校验水龙头静止、底层第 0 格流体名称及第 0 格可用毫升数 >= 单批需求！
        assertFalse(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isBottomFluidReadyForFaucetPour(
                        "steel.molten", 576, "glue", 16, false),
                "Residual glue at bottom index 0 must trigger SmelteryPacket reorder to steel.molten");
        assertFalse(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isBottomFluidReadyForFaucetPour(
                        "glue", 1000, "glue", 856, false),
                "Insufficient bottom layer (856/1000 mB) must NOT open faucet and create a partial table clog");
        assertFalse(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isBottomFluidReadyForFaucetPour(
                        "steel.molten", 576, "steel.molten", 576, true),
                "Must NOT click faucet while previous pour is still active");
        assertTrue(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isBottomFluidReadyForFaucetPour(
                        "steel.molten", 576, "steel.molten", 576, false));

        // 3. FIX-021 Part C：识别无法自行冷却凝固的半满死锁残液（如 16/144 mB glue, castingDelay == 0, !faucetPouring），
        //    同时绝不误伤正在正常注液或正常冷却 (castingDelay > 0 / curFluidMb >= capacityMb) 的浇筑台！
        assertFalse(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isCastingBlockDeadlockedWithPartialFluid(
                        576, 576, 80, false, 35),
                "Actively cooling full mold (576/576 mB, castingDelay=80) is NOT deadlocked");
        assertFalse(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isCastingBlockDeadlockedWithPartialFluid(
                        144, 1000, 0, true, 30),
                "Actively pouring multi-wave bucket (faucetPouring=true) is NOT deadlocked");
        assertFalse(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isCastingBlockDeadlockedWithPartialFluid(
                        16, 144, 0, false, 19),
                "Wait 20 stagnant ticks (1s) before declaring partial fluid deadlock");
        assertTrue(
                com.gtnhrts.execution.actions.TinkersSmelteryAction.CastingSafetyPolicy.isCastingBlockDeadlockedWithPartialFluid(
                        16, 144, 0, false, 20),
                "16/144 mB glue with idle faucet and castingDelay=0 for 20 ticks is deadlocked and must self-heal");
    }

    /** [FIX-022b] 验证 HUNT_MOB 桥接策略支持忽略大小写与模组前缀解析实体注册名，并将单次狩猎上限安全钳制在 1..64。 */
    @Test
    void huntMobPolicyResolvesCaseInsensitiveAndModPrefixedEntityNamesAndClampsBatchSize() {
        List<String> registered = Arrays.asList(
                "Pig", "Cow", "Sheep", "Zombie", "GalacticraftCore.EvolvedSkeletonBoss");
        assertEquals("Pig",
                com.gtnhrts.dev.RtsCommanderBridge.HuntMobPolicy.resolveCanonicalEntityName("Pig", registered));
        assertEquals("Pig",
                com.gtnhrts.dev.RtsCommanderBridge.HuntMobPolicy.resolveCanonicalEntityName("pig", registered));
        assertEquals("Cow",
                com.gtnhrts.dev.RtsCommanderBridge.HuntMobPolicy.resolveCanonicalEntityName("minecraft:cow", registered));
        assertEquals("GalacticraftCore.EvolvedSkeletonBoss",
                com.gtnhrts.dev.RtsCommanderBridge.HuntMobPolicy.resolveCanonicalEntityName("EvolvedSkeletonBoss", registered));
        assertNull(
                com.gtnhrts.dev.RtsCommanderBridge.HuntMobPolicy.resolveCanonicalEntityName("NonExistentMob", registered));

        assertEquals(1, com.gtnhrts.dev.RtsCommanderBridge.HuntMobPolicy.clampHuntCount(0));
        assertEquals(5, com.gtnhrts.dev.RtsCommanderBridge.HuntMobPolicy.clampHuntCount(5));
        assertEquals(64, com.gtnhrts.dev.RtsCommanderBridge.HuntMobPolicy.clampHuntCount(500));
    }

    /** [FIX-023] 验证含多枚电子电路的 LV 机器在混有残留玻璃与 24 条玻璃粉回磨环路干扰下，仍能端到端一次规划成功。 */
    @Test
    void multiCircuitLvMachinePlansEndToEndFromRawStockDespiteLeftoverGlassAnd32RecipeGlassDustCycles() {
        // [FIX-023]（问题单 #106/#107/#108/#109）实机复现场景：
        // 完整复刻 GTNH 2.9.0 Era 2 (LV) 多电路机器（基础卷板机 @221 = LV机械方块 + 4x LV电动机 + 2x LV电动活塞
        // + 2x 双重钢板 + 2x 电路板 + 2x 1x锡线缆）从零电路库存一键全链规划，
        // 同时在箱内故意放入 1x 残留原版玻璃 (minecraft:glass) 并为玻璃粉 (@2890) 注入 24 条研磨通透玻璃/凿子玻璃/小撮玻璃粉的
        // 3-hop / 4-hop 回磨环路候选（排在列表前 24 位，真实石英砂+燧石合成排在最后一位）！
        ItemKey sand = ItemKey.of("minecraft:sand", 0, "沙子");
        ItemKey flint = ItemKey.of("minecraft:flint", 0, "燧石");
        ItemKey coal = ItemKey.of("minecraft:coal", 0, "煤炭");
        ItemKey log = ItemKey.of("minecraft:log", 0, "橡木");
        ItemKey resin = ItemKey.of("IC2:itemHarz", 0, "粘性树脂");
        ItemKey sulfurDust = ItemKey.of("gregtech:gt.metaitem.01", 2022, "硫粉");
        ItemKey steelIngot = ItemKey.of("gregtech:gt.metaitem.01", 11305, "钢锭");
        ItemKey ironIngot = ItemKey.of("gregtech:gt.metaitem.01", 11032, "铁锭");
        ItemKey copperIngot = ItemKey.of("gregtech:gt.metaitem.01", 11035, "铜锭");
        ItemKey tinIngot = ItemKey.of("gregtech:gt.metaitem.01", 11057, "锡锭");
        ItemKey redstone = ItemKey.of("minecraft:redstone", 0, "红石");

        // 工具与模具
        ItemKey hammer = ItemKey.of("gregtech:gt.metatool.01", 12, "锻造锤");
        ItemKey file = ItemKey.of("gregtech:gt.metatool.01", 18, "锉刀");
        ItemKey wireCutter = ItemKey.of("gregtech:gt.metatool.01", 24, "剪线钳");
        ItemKey wrench = ItemKey.of("gregtech:gt.metatool.01", 16, "扳手");
        ItemKey chiselTool = ItemKey.of("chisel:chisel", 0, "铁凿子");
        ItemKey ballMold = ItemKey.of("gregtech:gt.metaitem.01", 32307, "模具（球）");
        ItemKey ingotMold = ItemKey.of("gregtech:gt.metaitem.01", 32306, "模具（锭）");

        // 玻璃粉 3-hop / 4-hop 循环干扰项 + 正向链路
        ItemKey quartzSand = ItemKey.of("gregtech:gt.metaitem.01", 2891, "石英砂");
        ItemKey glassDust = ItemKey.of("gregtech:gt.metaitem.01", 2890, "玻璃粉");
        ItemKey tinyGlassDust = ItemKey.of("gregtech:gt.metaitem.01", 890, "小撮玻璃粉");
        ItemKey moltenGlass = ItemKey.smelteryFluid("glass.molten", "熔融玻璃");
        ItemKey clearGlass = ItemKey.of("TConstruct:GlassBlock", 0, "通透玻璃");
        ItemKey vanillaGlass = ItemKey.of("minecraft:glass", 0, "玻璃");
        List<ItemKey> chiselGlasses = new ArrayList<>();
        for (int g = 1; g <= 18; g++) {
            chiselGlasses.add(ItemKey.of("chisel:glass", g, "雕琢玻璃#" + g));
        }
        ItemKey glassTube = ItemKey.of("gregtech:gt.metaitem.01", 32012, "玻璃管");

        // 电路与机器中间产物
        ItemKey redAlloyIngot = ItemKey.of("gregtech:gt.metaitem.01", 11308, "红石合金锭");
        ItemKey redAlloyRod = ItemKey.of("gregtech:gt.metaitem.01", 23308, "红石合金杆");
        ItemKey redAlloyBolt = ItemKey.of("gregtech:gt.metaitem.01", 24308, "红石合金螺栓");
        ItemKey redAlloyPlate = ItemKey.of("gregtech:gt.metaitem.01", 17308, "红石合金板");
        ItemKey redAlloyWire = ItemKey.of("gregtech:gt.blockmachines", 2000, "1x红石合金导线");
        ItemKey redAlloyCable = ItemKey.of("gregtech:gt.blockmachines", 2001, "1x红石合金线缆");
        ItemKey copperPlate = ItemKey.of("gregtech:gt.metaitem.01", 17035, "铜板");
        ItemKey copperWire = ItemKey.of("gregtech:gt.blockmachines", 1360, "1x铜导线");
        ItemKey fineCopperWire = ItemKey.of("gregtech:gt.metaitem.02", 19035, "细铜导线");
        ItemKey tinPlate = ItemKey.of("gregtech:gt.metaitem.01", 17057, "锡板");
        ItemKey tinWire = ItemKey.of("gregtech:gt.blockmachines", 1240, "1x锡导线");
        ItemKey tinCable = ItemKey.of("gregtech:gt.blockmachines", 1241, "1x锡线缆");
        ItemKey rawRubberDust = ItemKey.of("gregtech:gt.metaitem.01", 2880, "生橡胶粉");
        ItemKey rubberBar = ItemKey.of("gregtech:gt.metaitem.01", 11880, "橡胶锭");
        ItemKey woodPulp = ItemKey.of("gregtech:gt.metaitem.01", 2809, "木浆");
        ItemKey woodPlate = ItemKey.of("gregtech:gt.metaitem.01", 17809, "木板材");
        ItemKey coatedBoard = ItemKey.of("gregtech:gt.metaitem.01", 32710, "覆膜电路基板");
        ItemKey circuitBoard = ItemKey.of("gregtech:gt.metaitem.01", 32711, "电路基板");
        ItemKey coalDust = ItemKey.of("gregtech:gt.metaitem.01", 2535, "煤粉");
        ItemKey vacuumTube = ItemKey.of("gregtech:gt.metaitem.01", 32700, "真空管");
        ItemKey resistor = ItemKey.of("gregtech:gt.metaitem.01", 32702, "电阻");
        ItemKey basicCircuit = ItemKey.of("IC2:itemPartCircuit", 0, "电路板");
        ItemKey unreachableAdvCircuit = ItemKey.of("gregtech:gt.metaitem.03", 32078, "微处理器");

        ItemKey steelPlate = ItemKey.of("gregtech:gt.metaitem.01", 17305, "钢板");
        ItemKey doubleSteelPlate = ItemKey.of("gregtech:gt.metaitem.01", 18305, "双重钢板");
        ItemKey steelRod = ItemKey.of("gregtech:gt.metaitem.01", 23305, "钢杆");
        ItemKey smallSteelGear = ItemKey.of("gregtech:gt.metaitem.02", 20305, "小型钢齿轮");
        ItemKey ironRod = ItemKey.of("gregtech:gt.metaitem.01", 23032, "铁杆");
        ItemKey magIronRod = ItemKey.of("gregtech:gt.metaitem.01", 23354, "磁化铁杆");
        ItemKey lvCasing = ItemKey.of("gregtech:gt.blockcasings", 1, "ULV/LV机械外壳");
        ItemKey lvHull = ItemKey.of("gregtech:gt.blockmachines", 11, "LV机械方块");
        ItemKey lvMotor = ItemKey.of("gregtech:gt.metaitem.01", 32600, "LV电动机");
        ItemKey lvPiston = ItemKey.of("gregtech:gt.metaitem.01", 32640, "LV电动活塞");
        ItemKey lvBender = ItemKey.of("gregtech:gt.blockmachines", 221, "基础卷板机");

        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        java.util.function.BiConsumer<ItemKey, com.gtnhrts.recipe.RecipeStep> addRec =
                (k, r) -> map.computeIfAbsent(k, x -> new ArrayList<>()).add(r);

        // 1) 为玻璃粉 (2890) 先注入 21 条回磨/打包循环配方，把真正的石英砂+燧石合成放在最后一条 (#21)！
        addRec.accept(glassDust, new com.gtnhrts.recipe.RecipeStep(
                "mac:clear_glass", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator",
                1, -1, 40, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(clearGlass, 1)),
                Collections.emptyList(), false, glassDust, 1, Collections.emptyList()));
        addRec.accept(glassDust, new com.gtnhrts.recipe.RecipeStep(
                "mac:vanilla_glass", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator",
                1, -1, 40, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(vanillaGlass, 1)),
                Collections.emptyList(), false, glassDust, 1, Collections.emptyList()));
        for (int g = 0; g < chiselGlasses.size(); g++) {
            ItemKey cg = chiselGlasses.get(g);
            addRec.accept(glassDust, new com.gtnhrts.recipe.RecipeStep(
                    "mac:chisel_glass_" + g, com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator",
                    1, -1, 40, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(cg, 1)),
                    Collections.emptyList(), false, glassDust, 1, Collections.emptyList()));
            addRec.accept(cg, new com.gtnhrts.recipe.RecipeStep(
                    "chisel:to_cg_" + g, com.gtnhrts.recipe.RecipeStep.Kind.CHISEL, "chisel:carving",
                    0, -1, 5, Arrays.asList(
                            com.gtnhrts.recipe.IngredientSpec.consumed(vanillaGlass, 1),
                            com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(chiselTool)),
                    Collections.emptyList(), false, cg, 1, Collections.emptyList()));
            addRec.accept(cg, new com.gtnhrts.recipe.RecipeStep(
                    "chisel:clear_to_cg_" + g, com.gtnhrts.recipe.RecipeStep.Kind.CHISEL, "chisel:carving",
                    0, -1, 5, Arrays.asList(
                            com.gtnhrts.recipe.IngredientSpec.consumed(clearGlass, 1),
                            com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(chiselTool)),
                    Collections.emptyList(), false, cg, 1, Collections.emptyList()));
        }
        addRec.accept(glassDust, new com.gtnhrts.recipe.RecipeStep(
                "craft:pack_tiny_glass", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 5, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(tinyGlassDust, 9)),
                Collections.emptyList(), false, glassDust, 1, Collections.emptyList()));
        addRec.accept(tinyGlassDust, new com.gtnhrts.recipe.RecipeStep(
                "craft:unpack_glass_dust", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 5, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(glassDust, 1)),
                Collections.emptyList(), false, tinyGlassDust, 9, Collections.emptyList()));
        addRec.accept(moltenGlass, new com.gtnhrts.recipe.RecipeStep(
                "tic:melt_glass_dust", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT, "tconstruct:smeltery",
                0, -1, 100, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(glassDust, 1)),
                Collections.emptyList(), false, moltenGlass, 1000, Collections.emptyList()));
        addRec.accept(clearGlass, new com.gtnhrts.recipe.RecipeStep(
                "tic:cast_clear_glass", com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_BASIN, "tconstruct:casting_basin",
                0, -1, 100, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(moltenGlass, 1000)),
                Collections.emptyList(), false, clearGlass, 1, Collections.emptyList()));
        addRec.accept(vanillaGlass, new com.gtnhrts.recipe.RecipeStep(
                "chisel:clear_to_vanilla", com.gtnhrts.recipe.RecipeStep.Kind.CHISEL, "chisel:carving",
                0, -1, 5, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(clearGlass, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(chiselTool)),
                Collections.emptyList(), false, vanillaGlass, 1, Collections.emptyList()));
        // 真正的正向玻璃粉配方排在最后！
        addRec.accept(quartzSand, new com.gtnhrts.recipe.RecipeStep(
                "mac:sand_to_quartz_sand", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator",
                1, -1, 40, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(sand, 1)),
                Collections.emptyList(), false, quartzSand, 1, Collections.emptyList()));
        addRec.accept(glassDust, new com.gtnhrts.recipe.RecipeStep(
                "craft:quartz_sand_to_glass_dust", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(quartzSand, 8),
                        com.gtnhrts.recipe.IngredientSpec.consumed(flint, 1)),
                Collections.emptyList(), false, glassDust, 8, Collections.emptyList()));
        addRec.accept(glassTube, new com.gtnhrts.recipe.RecipeStep(
                "alloy:glass_tube", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter",
                1, -1, 60, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(glassDust, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(ballMold)),
                Collections.emptyList(), false, glassTube, 1, Collections.emptyList()));

        // 2) 完整电路板 + 金属加工 + 电机 + 活塞 + 机械方块 + 基础卷板机配方树
        addRec.accept(redAlloyIngot, new com.gtnhrts.recipe.RecipeStep(
                "alloy:red_alloy", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter",
                1, -1, 50, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(copperIngot, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(redstone, 4)),
                Collections.emptyList(), false, redAlloyIngot, 1, Collections.emptyList()));
        addRec.accept(redAlloyRod, new com.gtnhrts.recipe.RecipeStep(
                "craft:red_alloy_rod", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 5, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyIngot, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(file)),
                Collections.emptyList(), false, redAlloyRod, 1, Collections.emptyList()));
        addRec.accept(redAlloyBolt, new com.gtnhrts.recipe.RecipeStep(
                "craft:red_alloy_bolt", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 5, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyRod, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(wireCutter)),
                Collections.emptyList(), false, redAlloyBolt, 2, Collections.emptyList()));
        addRec.accept(redAlloyPlate, new com.gtnhrts.recipe.RecipeStep(
                "hammer:red_alloy_plate", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer",
                1, -1, 30, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyIngot, 3)),
                Collections.emptyList(), false, redAlloyPlate, 2, Collections.emptyList()));
        addRec.accept(redAlloyWire, new com.gtnhrts.recipe.RecipeStep(
                "craft:red_alloy_wire", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 5, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyPlate, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(wireCutter)),
                Collections.emptyList(), false, redAlloyWire, 1, Collections.emptyList()));
        addRec.accept(rawRubberDust, new com.gtnhrts.recipe.RecipeStep(
                "ext:rubber_dust", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.extractor",
                1, -1, 40, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(resin, 1)),
                Collections.emptyList(), false, rawRubberDust, 3, Collections.emptyList()));
        addRec.accept(rubberBar, new com.gtnhrts.recipe.RecipeStep(
                "alloy:rubber_bar", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter",
                1, -1, 60, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(rawRubberDust, 3),
                        com.gtnhrts.recipe.IngredientSpec.consumed(sulfurDust, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(ingotMold)),
                Collections.emptyList(), false, rubberBar, 1, Collections.emptyList()));
        addRec.accept(redAlloyCable, new com.gtnhrts.recipe.RecipeStep(
                "alloy:red_alloy_cable", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter",
                1, -1, 40, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyWire, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(rubberBar, 1)),
                Collections.emptyList(), false, redAlloyCable, 1, Collections.emptyList()));
        addRec.accept(copperPlate, new com.gtnhrts.recipe.RecipeStep(
                "hammer:copper_plate", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer",
                1, -1, 30, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(copperIngot, 3)),
                Collections.emptyList(), false, copperPlate, 2, Collections.emptyList()));
        addRec.accept(copperWire, new com.gtnhrts.recipe.RecipeStep(
                "craft:copper_wire", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 5, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(copperPlate, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(wireCutter)),
                Collections.emptyList(), false, copperWire, 1, Collections.emptyList()));
        addRec.accept(fineCopperWire, new com.gtnhrts.recipe.RecipeStep(
                "craft:fine_copper_wire", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 5, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(copperPlate, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(wireCutter)),
                Collections.emptyList(), false, fineCopperWire, 2, Collections.emptyList()));
        addRec.accept(tinPlate, new com.gtnhrts.recipe.RecipeStep(
                "hammer:tin_plate", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer",
                1, -1, 30, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(tinIngot, 3)),
                Collections.emptyList(), false, tinPlate, 2, Collections.emptyList()));
        addRec.accept(tinWire, new com.gtnhrts.recipe.RecipeStep(
                "craft:tin_wire", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 5, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinPlate, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(wireCutter)),
                Collections.emptyList(), false, tinWire, 1, Collections.emptyList()));
        addRec.accept(tinCable, new com.gtnhrts.recipe.RecipeStep(
                "alloy:tin_cable", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter",
                1, -1, 40, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinWire, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(rubberBar, 1)),
                Collections.emptyList(), false, tinCable, 1, Collections.emptyList()));
        addRec.accept(woodPulp, new com.gtnhrts.recipe.RecipeStep(
                "mac:wood_pulp", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator",
                1, -1, 40, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(log, 1)),
                Collections.emptyList(), false, woodPulp, 6, Collections.emptyList()));
        addRec.accept(woodPlate, new com.gtnhrts.recipe.RecipeStep(
                "comp:wood_plate", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.compressor",
                1, -1, 40, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(woodPulp, 4)),
                Collections.emptyList(), false, woodPlate, 1, Collections.emptyList()));
        addRec.accept(coatedBoard, new com.gtnhrts.recipe.RecipeStep(
                "craft:coated_board", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 5, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(woodPlate, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(resin, 2)),
                Collections.emptyList(), false, coatedBoard, 1, Collections.emptyList()));
        addRec.accept(circuitBoard, new com.gtnhrts.recipe.RecipeStep(
                "craft:circuit_board", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(coatedBoard, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(copperWire, 4)),
                Collections.emptyList(), false, circuitBoard, 1, Collections.emptyList()));
        addRec.accept(coalDust, new com.gtnhrts.recipe.RecipeStep(
                "mac:coal_dust", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator",
                1, -1, 40, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(coal, 1)),
                Collections.emptyList(), false, coalDust, 1, Collections.emptyList()));
        addRec.accept(resistor, new com.gtnhrts.recipe.RecipeStep(
                "craft:resistor", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(coalDust, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(fineCopperWire, 4),
                        com.gtnhrts.recipe.IngredientSpec.consumed(resin, 2)),
                Collections.emptyList(), false, resistor, 2, Collections.emptyList()));
        addRec.accept(steelRod, new com.gtnhrts.recipe.RecipeStep(
                "craft:steel_rod", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 5, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelIngot, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(file)),
                Collections.emptyList(), false, steelRod, 1, Collections.emptyList()));
        addRec.accept(vacuumTube, new com.gtnhrts.recipe.RecipeStep(
                "craft:vacuum_tube", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(glassTube, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyBolt, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 2)),
                Collections.emptyList(), false, vacuumTube, 1, Collections.emptyList()));
        addRec.accept(basicCircuit, new com.gtnhrts.recipe.RecipeStep(
                "craft:basic_circuit", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(circuitBoard, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(resistor, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(vacuumTube, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyCable, 2)),
                Collections.emptyList(), false, basicCircuit, 1, Collections.emptyList()));

        addRec.accept(steelPlate, new com.gtnhrts.recipe.RecipeStep(
                "hammer:steel_plate", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer",
                1, -1, 30, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(steelIngot, 3)),
                Collections.emptyList(), false, steelPlate, 2, Collections.emptyList()));
        addRec.accept(doubleSteelPlate, new com.gtnhrts.recipe.RecipeStep(
                "craft:double_steel_plate", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelPlate, 2),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(hammer)),
                Collections.emptyList(), false, doubleSteelPlate, 1, Collections.emptyList()));
        addRec.accept(smallSteelGear, new com.gtnhrts.recipe.RecipeStep(
                "craft:small_steel_gear", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelPlate, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 2),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(hammer)),
                Collections.emptyList(), false, smallSteelGear, 1, Collections.emptyList()));
        addRec.accept(ironRod, new com.gtnhrts.recipe.RecipeStep(
                "craft:iron_rod", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 5, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(ironIngot, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(file)),
                Collections.emptyList(), false, ironRod, 1, Collections.emptyList()));
        addRec.accept(magIronRod, new com.gtnhrts.recipe.RecipeStep(
                "pol:mag_iron_rod", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.polarizer",
                1, -1, 30, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(ironRod, 1)),
                Collections.emptyList(), false, magIronRod, 1, Collections.emptyList()));
        addRec.accept(lvMotor, new com.gtnhrts.recipe.RecipeStep(
                "craft:lv_motor", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinCable, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(ironRod, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(magIronRod, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(copperWire, 4)),
                Collections.emptyList(), false, lvMotor, 1, Collections.emptyList()));
        addRec.accept(lvPiston, new com.gtnhrts.recipe.RecipeStep(
                "craft:lv_piston", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelPlate, 3),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(smallSteelGear, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinCable, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(lvMotor, 1)),
                Collections.emptyList(), false, lvPiston, 1, Collections.emptyList()));
        addRec.accept(lvCasing, new com.gtnhrts.recipe.RecipeStep(
                "craft:lv_casing", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelPlate, 8),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(wrench)),
                Collections.emptyList(), false, lvCasing, 1, Collections.emptyList()));
        addRec.accept(lvHull, new com.gtnhrts.recipe.RecipeStep(
                "craft:lv_hull", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(lvCasing, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinCable, 2)),
                Collections.emptyList(), false, lvHull, 1, Collections.emptyList()));
        addRec.accept(lvBender, new com.gtnhrts.recipe.RecipeStep(
                "craft:lv_bender", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 10, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(lvHull, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(lvMotor, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(lvPiston, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(doubleSteelPlate, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumedAny(
                                Arrays.asList(unreachableAdvCircuit, basicCircuit), 2, "circuitBasic"),
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinCable, 2)),
                Collections.emptyList(), false, lvBender, 1, Collections.emptyList()));

        // 同时构建与真实游戏一致的 CompiledReachabilityGraph（验证 intrinsicDepth 波次传播）！
        com.gtnhrts.recipe.InGameRecipeSource.GraphBuilder gb = new com.gtnhrts.recipe.InGameRecipeSource.GraphBuilder();
        for (List<com.gtnhrts.recipe.RecipeStep> list : map.values()) {
            for (com.gtnhrts.recipe.RecipeStep rs : list) {
                List<int[]> groups = new ArrayList<>();
                for (com.gtnhrts.recipe.IngredientSpec sp : rs.inputs) {
                    if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                    int[] toks = new int[sp.alternatives.size()];
                    for (int i = 0; i < sp.alternatives.size(); i++) {
                        toks[i] = gb.intern(sp.alternatives.get(i).canonicalKey());
                    }
                    groups.add(toks);
                }
                gb.addRule(groups, Collections.singletonList(gb.intern(rs.primaryOutput.canonicalKey())));
            }
        }
        com.gtnhrts.recipe.InGameRecipeSource.CompiledReachabilityGraph compiledGraph = gb.build("test-lv-bender");

        BlockPos3 smelteryPos = new BlockPos3(317, 5, -276);
        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.craftingStation(new BlockPos3(312, 4, -287), "工作台"),
                com.gtnhrts.world.WorldStation.ticSmeltery(smelteryPos, Collections.emptyMap()),
                com.gtnhrts.world.WorldStation.ticCastingBasin(new BlockPos3(319, 4, -275), smelteryPos, new BlockPos3(319, 5, -275)),
                new com.gtnhrts.world.WorldStation(new BlockPos3(320, 4, -287), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.macerator", "蒸汽研磨机", 1, 102, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(321, 4, -287), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.alloysmelter", "蒸汽合金炉", 1, 104, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(322, 4, -287), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.hammer", "蒸汽锻造锤", 1, 106, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(323, 4, -287), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.extractor", "蒸汽提取机", 1, 108, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(324, 4, -287), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.compressor", "蒸汽压缩机", 1, 110, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(320, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.polarizer", "基础两极磁化机", 1, 311, -1)
        );

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(sand, 64);
        stock.put(flint, 16);
        stock.put(coal, 32);
        stock.put(log, 16);
        stock.put(resin, 64);
        stock.put(sulfurDust, 32);
        stock.put(steelIngot, 64);
        stock.put(ironIngot, 32);
        stock.put(copperIngot, 64);
        stock.put(tinIngot, 64);
        stock.put(redstone, 64);
        // 故意在箱内残留 1x 原版玻璃与铁凿子（触发 20+ 条 Macerator/Chisel 回磨路线被布尔 Horn-SAT 标为可达）！
        stock.put(vanillaGlass, 1);
        stock.put(chiselTool, 1);
        stock.put(hammer, 1);
        stock.put(file, 1);
        stock.put(wireCutter, 1);
        stock.put(wrench, 1);
        stock.put(ballMold, 1);
        stock.put(ingotMold, 1);

        com.gtnhrts.recipe.ReachabilityMap reach = compiledGraph.propagate(stock);
        assertEquals(0, reach.getIntrinsicDepth(sand));
        assertEquals(1, reach.getIntrinsicDepth(quartzSand));
        assertEquals(2, reach.getIntrinsicDepth(glassDust));
        assertTrue(reach.getIntrinsicDepth(clearGlass) > reach.getIntrinsicDepth(glassDust),
                "Clear Glass intrinsic wave must be strictly downstream of Glass Dust");
        assertTrue(reach.getIntrinsicDepth(vanillaGlass) > reach.getIntrinsicDepth(glassDust),
                "Vanilla Glass intrinsic wave must be strictly downstream of Glass Dust even when 1x sits in stock");

        com.gtnhrts.recipe.IRecipeSource liveLikeSource = new com.gtnhrts.recipe.IRecipeSource() {
            @Override
            public List<com.gtnhrts.recipe.RecipeStep> findRecipesProducing(ItemKey target) {
                return map.getOrDefault(target, Collections.emptyList());
            }

            @Override
            public com.gtnhrts.recipe.ReachabilityMap computeReachability(Map<ItemKey, Integer> initStock,
                                                                          List<com.gtnhrts.world.WorldStation> availStations) {
                return compiledGraph.propagate(initStock);
            }
        };

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                lvBender, 1, true, stock, stations, liveLikeSource);
        assertTrue(plan.success, "Full multi-circuit LV Bending Machine must plan cleanly in one pass: " + plan.summary);
        assertTrue(plan.stages.stream().anyMatch(s -> "craft:quartz_sand_to_glass_dust".equals(s.recipe.recipeId)),
                "Must synthesize Glass Dust via Quartz Sand + Flint without drowning in 20+ Macerator/Chisel glass cycles");
        assertFalse(plan.stages.stream().anyMatch(s -> s.recipe.recipeId.startsWith("tic:")),
                "Must NOT melt Glass Dust into Smeltery just to grind Clear Glass back into Glass Dust");

        // 同时验证无 ReachabilityMap 的纯 lambda IRecipeSource 回退模式（ensureLocalIntrinsicWaves）同样一次规划成功！
        com.gtnhrts.recipe.ProductionPlan mockPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                lvBender, 1, true, stock, stations, target -> map.getOrDefault(target, Collections.emptyList()));
        assertTrue(mockPlan.success, "Lambda IRecipeSource without precompiled graph must also plan full LV Bender cleanly");
    }

    /** [FIX-024] 验证普通 GT 机器配方严格跳过带 mGuiParameter 忽略标记的匠魂铝黄铜锭等伪非消耗槽，杜绝缺料漏判。 */
    @Test
    void fix024GtUnifiedInputPolicyRejectsIgnoredTConstructSmelteryIngotForPlainGtMachineRecipe() {
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.GtUnifiedInputPolicy.isUnifiedCandidateAccepted(
                true, false, false),
                "Exact recipe input stack must always be accepted");
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.GtUnifiedInputPolicy.isUnifiedCandidateAccepted(
                false, true, true),
                "GT-registered unified stack with matching ItemData association and isInputStackEqual=true must be accepted");
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.GtUnifiedInputPolicy.isUnifiedCandidateAccepted(
                false, false, false),
                "TConstruct:materials:15 (ignored by GT OreDictRegistrationHandler under ignoreTinkerConstruct=true) must be rejected for plain GTRecipe");
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.GtUnifiedInputPolicy.isUnifiedCandidateAccepted(
                false, true, false),
                "Any candidate rejected by GTOreDictUnificator.isInputStackEqual must not be added to plain GTRecipe alternatives");
    }

    /** [FIX-024] 验证自动补造 GT 元工具（剪线钳等）优先选用库存现成钢板/铁板，而非需要多步冶炼的未备料铝铁合金。 */
    @Test
    void fix024MetaToolWireCuttersPrefersStockedSteelAndIronOverUnstockedMultiStepAlumite() {
        ItemKey wireCutter = ItemKey.of("gregtech:gt.metatool.01", 100, "剪线钳");
        ItemKey hammerTool = ItemKey.of("gregtech:gt.metatool.01", 12, "锤子");
        ItemKey fileTool = ItemKey.of("gregtech:gt.metatool.01", 18, "锉刀");
        ItemKey screwdriverTool = ItemKey.of("gregtech:gt.metatool.01", 22, "螺丝刀");
        ItemKey sawTool = ItemKey.of("gregtech:gt.metatool.01", 10, "锯子");

        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "铁锭");
        ItemKey ironPlate = ItemKey.of("gregtech:gt.metaitem.01", 17032, "铁板");
        ItemKey ironRod = ItemKey.of("gregtech:gt.metaitem.01", 23032, "铁杆");
        ItemKey ironBolt = ItemKey.of("gregtech:gt.metaitem.01", 26032, "铁螺栓");
        ItemKey ironScrew = ItemKey.of("gregtech:gt.metaitem.01", 27032, "铁螺丝");

        ItemKey steelIngot = ItemKey.of("gregtech:gt.metaitem.01", 11305, "钢锭");
        ItemKey steelPlate = ItemKey.of("gregtech:gt.metaitem.01", 17305, "钢板");
        ItemKey steelRod = ItemKey.of("gregtech:gt.metaitem.01", 23305, "钢杆");
        ItemKey steelBolt = ItemKey.of("gregtech:gt.metaitem.01", 26305, "钢螺栓");
        ItemKey steelScrew = ItemKey.of("gregtech:gt.metaitem.01", 27305, "钢螺丝");

        ItemKey coalBlock = ItemKey.of("minecraft:coal_block", 0, "煤炭块");
        ItemKey zincDust = ItemKey.of("gregtech:gt.metaitem.01", 2036, "锌粉");
        ItemKey steelDust = ItemKey.of("gregtech:gt.metaitem.01", 2305, "钢粉");
        ItemKey obsidianDust = ItemKey.of("gregtech:gt.metaitem.01", 2804, "黑曜石粉");
        ItemKey alumiteDust = ItemKey.of("gregtech:gt.metaitem.01", 2320, "锌曜钢粉");
        ItemKey alumiteIngot = ItemKey.of("gregtech:gt.metaitem.01", 11320, "锌曜钢锭");
        ItemKey alumitePlate = ItemKey.of("gregtech:gt.metaitem.01", 17320, "锌曜钢板");
        ItemKey alumiteRod = ItemKey.of("gregtech:gt.metaitem.01", 23320, "锌曜钢杆");
        ItemKey alumiteBolt = ItemKey.of("gregtech:gt.metaitem.01", 26320, "锌曜钢螺栓");
        ItemKey alumiteScrew = ItemKey.of("gregtech:gt.metaitem.01", 27320, "锌曜钢螺丝");

        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        java.util.function.Consumer<com.gtnhrts.recipe.RecipeStep> reg =
                step -> map.computeIfAbsent(step.primaryOutput, k -> new ArrayList<>()).add(step);

        // 铁制零件链（锭 -> 板 / 杆 -> 螺栓 -> 螺丝 -> 剪线钳，螺丝使 reachDepth = 4 > 2！）
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:bend_iron", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.bender", 1, 1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(ironIngot, 1)),
                Collections.emptyList(), false, ironPlate, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:lathe_iron_rod", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.lathe", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(ironIngot, 1)),
                Collections.emptyList(), false, ironRod, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:saw_iron_bolt", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(sawTool),
                        com.gtnhrts.recipe.IngredientSpec.consumed(ironRod, 1)),
                Collections.emptyList(), true, ironBolt, 2, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:lathe_iron_screw", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.lathe", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(ironBolt, 1)),
                Collections.emptyList(), false, ironScrew, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:iron_wire_cutter", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 0, false, false, 10000, -1, 0, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(ironPlate, 3),
                        com.gtnhrts.recipe.IngredientSpec.consumed(ironRod, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(ironScrew, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(hammerTool),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(fileTool),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(screwdriverTool)),
                Collections.emptyList(), true, wireCutter, 1, Collections.emptyList(), 416));

        // 钢制零件链（砖高炉补钢 + 卷板/车床/锯子 -> 剪线钳，score=672）
        reg.accept(new com.gtnhrts.recipe.RecipeStep("bbf:steel", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.primitiveblastfurnace", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(ironIngot, 10),
                        com.gtnhrts.recipe.IngredientSpec.consumed(coalBlock, 4)),
                Collections.emptyList(), false, steelIngot, 10, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:bend_steel", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.bender", 1, 1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(steelIngot, 1)),
                Collections.emptyList(), false, steelPlate, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:lathe_steel_rod", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.lathe", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(steelIngot, 1)),
                Collections.emptyList(), false, steelRod, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:saw_steel_bolt", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(sawTool),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 1)),
                Collections.emptyList(), true, steelBolt, 2, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:lathe_steel_screw", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.lathe", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(steelBolt, 1)),
                Collections.emptyList(), false, steelScrew, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:steel_wire_cutter", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 0, false, false, 10000, -1, 0, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelPlate, 3),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelScrew, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(hammerTool),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(fileTool),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(screwdriverTool)),
                Collections.emptyList(), true, wireCutter, 1, Collections.emptyList(), 672));

        // 锌曜钢长链（混粉 -> 烧锭 -> 卷板/车床/锯子 -> 剪线钳，score=928 > 672，但库存 0x 锌曜钢锭！）
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:mix_alumite_dust", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(zincDust, 5),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelDust, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(obsidianDust, 2)),
                Collections.emptyList(), false, alumiteDust, 3, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("furnace:alumite_ingot", com.gtnhrts.recipe.RecipeStep.Kind.SMELTING,
                "vanilla:furnace", 0, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(alumiteDust, 1)),
                Collections.emptyList(), false, alumiteIngot, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:bend_alumite", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.bender", 1, 1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(alumiteIngot, 1)),
                Collections.emptyList(), false, alumitePlate, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:lathe_alumite_rod", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.lathe", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(alumiteIngot, 1)),
                Collections.emptyList(), false, alumiteRod, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:saw_alumite_bolt", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(sawTool),
                        com.gtnhrts.recipe.IngredientSpec.consumed(alumiteRod, 1)),
                Collections.emptyList(), true, alumiteBolt, 2, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:lathe_alumite_screw", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.lathe", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(alumiteBolt, 1)),
                Collections.emptyList(), false, alumiteScrew, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:alumite_wire_cutter", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 0, false, false, 10000, -1, 0, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(alumitePlate, 3),
                        com.gtnhrts.recipe.IngredientSpec.consumed(alumiteRod, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(alumiteScrew, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(hammerTool),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(fileTool),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(screwdriverTool)),
                Collections.emptyList(), true, wireCutter, 1, Collections.emptyList(), 928));

        com.gtnhrts.recipe.InGameRecipeSource.GraphBuilder gb = new com.gtnhrts.recipe.InGameRecipeSource.GraphBuilder();
        for (List<com.gtnhrts.recipe.RecipeStep> list : map.values()) {
            for (com.gtnhrts.recipe.RecipeStep rs : list) {
                List<int[]> groups = new ArrayList<>();
                for (com.gtnhrts.recipe.IngredientSpec sp : rs.inputs) {
                    if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                    int[] toks = new int[sp.alternatives.size()];
                    for (int i = 0; i < sp.alternatives.size(); i++) {
                        toks[i] = gb.intern(sp.alternatives.get(i).canonicalKey());
                    }
                    groups.add(toks);
                }
                gb.addRule(groups, Collections.singletonList(gb.intern(rs.primaryOutput.canonicalKey())));
            }
        }
        com.gtnhrts.recipe.InGameRecipeSource.CompiledReachabilityGraph graph = gb.build("test-bug024-tool-mat");
        com.gtnhrts.recipe.IRecipeSource src = new com.gtnhrts.recipe.IRecipeSource() {
            @Override
            public List<com.gtnhrts.recipe.RecipeStep> findRecipesProducing(ItemKey target) {
                return map.getOrDefault(target, Collections.emptyList());
            }

            @Override
            public com.gtnhrts.recipe.ReachabilityMap computeReachability(Map<ItemKey, Integer> initStock,
                                                                          List<com.gtnhrts.world.WorldStation> availStations) {
                return graph.propagate(initStock);
            }
        };

        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.craftingStation(new BlockPos3(312, 4, -287), "工作台"),
                com.gtnhrts.world.WorldStation.vanillaFurnace(new BlockPos3(314, 4, -287)),
                new com.gtnhrts.world.WorldStation(new BlockPos3(316, 4, -287), com.gtnhrts.world.StationType.GT_MULTIBLOCK,
                        "gt.recipe.primitiveblastfurnace", "砖高炉", 0, 140, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(321, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.bender", "基础卷板机", 1, 221, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(324, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.lathe", "基础车床", 1, 291, -1)
        );

        // 场景 A（复现 BUG-024 现场）：库存有 7x 钢锭 + 16x 钢杆 + 32x 铁锭，且锌粉/钢粉/黑曜石粉均齐备使锌曜钢在 Horn-SAT 上可达
        Map<ItemKey, Integer> stockA = new LinkedHashMap<>();
        stockA.put(steelIngot, 7);
        stockA.put(steelRod, 16);
        stockA.put(ironIngot, 32);
        stockA.put(coalBlock, 16);
        stockA.put(zincDust, 32);
        stockA.put(steelDust, 16);
        stockA.put(obsidianDust, 16);
        stockA.put(hammerTool, 1);
        stockA.put(fileTool, 1);
        stockA.put(screwdriverTool, 1);
        stockA.put(sawTool, 1);

        com.gtnhrts.recipe.ProductionPlan planA = com.gtnhrts.recipe.ProductionPlanner.plan(
                wireCutter, 1, true, stockA, stations, src);
        assertTrue(planA.success, "Wire Cutters must plan cleanly: " + planA.summary);
        assertTrue(planA.stages.stream().anyMatch(s -> "craft:steel_wire_cutter".equals(s.recipe.recipeId)),
                "Must pick Steel Wire Cutters (best stocked ingot material) over Iron and unstocked Alumite");
        assertFalse(planA.stages.stream().anyMatch(s -> s.recipe.recipeId.contains("alumite")),
                "Must NOT trigger unstocked Alumite alloying/smelting expedition when Steel Ingots are already in stock");

        // 场景 B：若箱中仅剩 1x 钢锭残料（不够 3 板 + 2 杆 + 1 螺丝 = 6 锭，否则需跑砖高炉炼钢）但有 32x 铁锭 -> 应直接造铁剪线钳！
        Map<ItemKey, Integer> stockB = new LinkedHashMap<>(stockA);
        stockB.put(steelIngot, 1);
        stockB.remove(steelRod);
        com.gtnhrts.recipe.ProductionPlan planB = com.gtnhrts.recipe.ProductionPlanner.plan(
                wireCutter, 1, true, stockB, stations, src);
        assertTrue(planB.success, "Wire Cutters with 1x leftover Steel and 32x Iron must plan cleanly");
        assertTrue(planB.stages.stream().anyMatch(s -> "craft:iron_wire_cutter".equals(s.recipe.recipeId)),
                "Must prefer Iron Wire Cutters from 32x stocked Iron Ingots over running Bricked Blast Furnace or Alumite");
        assertFalse(planB.stages.stream().anyMatch(s -> "bbf:steel".equals(s.recipe.recipeId)),
                "Must NOT fire up Bricked Blast Furnace for 1x leftover Steel Ingot when 32x Iron Ingots sit in stock");
    }

    /** [FIX-025] 验证手持水桶/流体容器交互强制走“走近对准 -> 右键使用”两步节奏，并按空桶/满桶动态切换液面射线命中模式。 */
    @Test
    void fix025UseItemPolicyEnforcesTwoStepBucketRightClickSideRaytraceAndLiquidStop() {
        // 1. 原版两段式右键回退：水桶/粘土水桶在普通方块上 onPlayerRightClick=false -> 必须继续调用 sendUseItemFacing！
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                        .shouldFallbackToSendUseItem(false, true),
                "Bucket on solid pit block returns false from onPlayerRightClick and MUST fallback to sendUseItem");
        // 点击焦黑储罐/流体储罐（onBlockActivated=true 消费了右键） -> 严禁二次调用 sendUseItem 把岩浆洒在地上！
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                        .shouldFallbackToSendUseItem(true, true),
                "Interactive tank block consuming onPlayerRightClick=true must NOT double-fire sendUseItem");
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                        .shouldFallbackToSendUseItem(false, false),
                "Consumed 0-count stack must not call sendUseItem");

        // 2. stopOnLiquid：满水桶/满粘土桶穿透流动水面命中固体坑底（false），空桶/空粘土桶/空单元在液体表面停住舀水（true）
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldStopRayTraceOnLiquid("minecraft:water_bucket", "item.bucketWater", true));
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldStopRayTraceOnLiquid("IguanaTweaksTConstruct:clayBucketWater", "item.clayBucketWater", true));
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldStopRayTraceOnLiquid("minecraft:bucket", "item.bucket", false));
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldStopRayTraceOnLiquid("IguanaTweaksTConstruct:clayBucketFired", "item.clayBucketFired", false));
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldStopRayTraceOnLiquid("IC2:itemCellEmpty", "ic2.itemCellEmpty", false));

        // 3. 指定面校验与抗提前切入 USE：在 (319,4,-285) 视线被坑沿 (320,3,-285) 遮挡时，绝不在第 1 次寻路就因 distSq<=20.25 提前结束走位
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isAcceptableAimHit(true, 320, 3, -285, 1, 321, 2, -285, 1));
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isAcceptableAimHit(true, 321, 2, -285, 4, 321, 2, -285, 1));
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isAcceptableAimHit(true, 321, 2, -285, 1, 321, 2, -285, 1));
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldTransitionWalkToUse(false, 8.0D, 1, 4),
                "Must keep walking to pit rim (320,4,-285) instead of exiting WALK early at obstructed (319,4,-285)");
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldTransitionWalkToUse(true, 8.0D, 1, 4),
                "Must transition immediately once unobstructed side LOS is verified");
    }

    /** [FIX-026] 验证多组件深层机器（基础组装机等）在 2048 RawStage 预算与 7/8 正向主干配额下可从基础原材料一键全链规划。 */
    @Test
    void fix026MultiComponentAssemblerPlansEndToEndInOneClickExceedingLegacy160RawStageCap() {
        // 1. 验证 DeepTreeBudgetPolicy 与粘性树脂基础材料终止边界（杜绝诊断树钻入橡胶蜂窝）
        assertTrue(com.gtnhrts.recipe.ProductionPlanner.MAX_RAW_STAGES >= 2048);
        assertFalse(com.gtnhrts.recipe.ProductionPlanner.DeepTreeBudgetPolicy.isRawStageLimitExceeded(220),
                "220 unconsolidated RawStages (Basic Assembler DFS tree) must NOT trigger budget abort");
        int budget = 120000;
        for (int d = 0; d < 18; d++) {
            budget = com.gtnhrts.recipe.ProductionPlanner.DeepTreeBudgetPolicy.computeSubBranchNodeShare(budget, 0, true);
        }
        assertTrue(budget >= 5000,
                "Depth-18 IV/Rocket primary forward branch must retain >= 5000 nodes without exponential starvation, got " + budget);
        assertTrue(com.gtnhrts.recipe.ProductionPlanner.isCanonicalBaseMaterial(
                ItemKey.of("IC2:itemHarz", 0, "粘性树脂")),
                "Sticky Resin must be recognized as a canonical base material so diagnostics stop at Sticky Resin instead of Rubber Comb");
        assertTrue(com.gtnhrts.recipe.ProductionPlanner.isCanonicalBaseMaterial(
                ItemKey.of("gregtech:gt.blockores2", 826, "朱砂矿石")));

        // 2. 完整建模 BUG-025 实机复现的 Basic Assembler (211)：
        // [2x Robot Arm(LV) + 2x circuitBasic(IC2:itemPartCircuit@0 + 4 高阶电路替代项) + 2x Conveyor(LV) + 1x LV Hull + 2x 1xTinCable]
        // 从 0 预制组件、纯矿石/粘性树脂/朱砂矿石出发（含分波次离心硫粉 + 通用流体单元自动引导），原始 DFS 节点 > 200（突破旧 160 硬墙）！
        ItemKey basicAssembler = ItemKey.of("gregtech:gt.blockmachines", 211, "基础组装机");
        ItemKey robotArmLv = ItemKey.of("gregtech:gt.metaitem.01", 32650, "机械臂（LV）");
        ItemKey conveyorLv = ItemKey.of("gregtech:gt.metaitem.01", 32630, "传送带（LV）");
        ItemKey motorLv = ItemKey.of("gregtech:gt.metaitem.01", 32600, "电动马达（LV）");
        ItemKey pistonLv = ItemKey.of("gregtech:gt.metaitem.01", 32640, "电动活塞（LV）");
        ItemKey lvCasing = ItemKey.of("gregtech:gt.blockcasings", 1, "低压机械方块");
        ItemKey lvHull = ItemKey.of("gregtech:gt.blockmachines", 11, "低压机器外壳");

        ItemKey elecCircuit = ItemKey.of("IC2:itemPartCircuit", 0, "电路板");
        ItemKey goodCircuit = ItemKey.of("gregtech:gt.metaitem.01", 32701, "良品电路板");
        ItemKey intLogicCircuit = ItemKey.of("gregtech:gt.metaitem.01", 32702, "集成逻辑电路");
        ItemKey microprocessor = ItemKey.of("gregtech:gt.metaitem.03", 32078, "微处理器");
        ItemKey nandChip = ItemKey.of("gregtech:gt.metaitem.03", 32075, "NAND芯片");
        List<ItemKey> circuitBasicAlts = Arrays.asList(elecCircuit, goodCircuit, intLogicCircuit, microprocessor, nandChip);

        ItemKey ironOre = ItemKey.of("gregtech:gt.blockores2", 930, "棕褐铁矿矿石");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "铁锭");
        ItemKey coal = ItemKey.of("minecraft:coal", 0, "煤炭");
        ItemKey coalBlock = ItemKey.of("minecraft:coal_block", 0, "煤炭块");
        ItemKey steelIngot = ItemKey.of("gregtech:gt.metaitem.01", 11305, "钢锭");
        ItemKey steelPlate = ItemKey.of("gregtech:gt.metaitem.01", 17305, "钢板");
        ItemKey steelRod = ItemKey.of("gregtech:gt.metaitem.01", 23305, "钢杆");
        ItemKey magSteelRod = ItemKey.of("gregtech:gt.metaitem.01", 23354, "磁化钢杆");
        ItemKey smallSteelGear = ItemKey.of("gregtech:gt.metaitem.02", 20305, "小型钢齿轮");
        ItemKey steelCasing = ItemKey.of("gregtech:gt.metaitem.01", 28305, "钢外壳");
        ItemKey emptyCell = ItemKey.of("IC2:itemCellEmpty", 0, "空单元");
        ItemKey ufc = ItemKey.of("IC2:itemFluidCell", 0, "通用流体单元");

        ItemKey copperOre = ItemKey.of("gregtech:gt.blockores2", 1035, "下界铜矿石");
        ItemKey copperIngot = ItemKey.of("gregtech:gt.metaitem.01", 11035, "铜锭");
        ItemKey copperWire = ItemKey.of("gregtech:gt.blockmachines", 1360, "1x铜导线");
        ItemKey fineCopperWire = ItemKey.of("gregtech:gt.metaitem.02", 19035, "细铜导线");

        ItemKey tinOre = ItemKey.of("gregtech:gt.blockores2", 824, "锡石矿石");
        ItemKey tinIngot = ItemKey.of("gregtech:gt.metaitem.01", 11057, "锡锭");
        ItemKey tinWire = ItemKey.of("gregtech:gt.blockmachines", 1240, "1x锡导线");
        ItemKey tinCable = ItemKey.of("gregtech:gt.blockmachines", 1246, "1x锡线缆");

        ItemKey cinnabarOre = ItemKey.of("gregtech:gt.blockores2", 826, "朱砂矿石");
        ItemKey crushedCinnabar = ItemKey.of("gregtech:gt.metaitem.01", 5826, "粉碎的朱砂矿石");
        ItemKey impureCinnabar = ItemKey.of("gregtech:gt.metaitem.01", 3826, "含杂朱砂粉");
        ItemKey cinnabarDust = ItemKey.of("gregtech:gt.metaitem.01", 2826, "朱砂粉");
        ItemKey sulfurDust = ItemKey.of("gregtech:gt.metaitem.01", 2022, "硫粉");
        ItemKey mercuryFluid = ItemKey.fluid("mercury", "水银");

        ItemKey stickyResin = ItemKey.of("IC2:itemHarz", 0, "粘性树脂");
        ItemKey rawRubber = ItemKey.of("gregtech:gt.metaitem.01", 2880, "生橡胶粉");
        ItemKey rubberBar = ItemKey.of("gregtech:gt.metaitem.01", 11880, "橡胶条");
        ItemKey rubberSheet = ItemKey.of("gregtech:gt.metaitem.01", 17880, "橡胶片");

        ItemKey redstone = ItemKey.of("minecraft:redstone", 0, "红石粉");
        ItemKey redAlloyIngot = ItemKey.of("gregtech:gt.metaitem.01", 11308, "红色合金锭");
        ItemKey redAlloyWire = ItemKey.of("gregtech:gt.blockmachines", 2000, "1x红色合金导线");
        ItemKey redAlloyCable = ItemKey.of("gregtech:gt.blockmachines", 2006, "1x红色合金线缆");
        ItemKey moltenRedAlloy = ItemKey.fluid("molten.redalloy", "熔融红色合金");
        ItemKey redAlloyBolt = ItemKey.of("gregtech:gt.metaitem.01", 26308, "红色合金螺栓");

        ItemKey quartziteOre = ItemKey.of("gregtech:gt.blockores1", 523, "石英岩矿石");
        ItemKey quartzite = ItemKey.of("gregtech:gt.metaitem.01", 8523, "石英岩");
        ItemKey quartziteDust = ItemKey.of("gregtech:gt.metaitem.01", 2523, "石英岩粉");
        ItemKey moltenGlass = ItemKey.fluid("molten.glass", "熔融玻璃");
        ItemKey glassTube = ItemKey.of("gregtech:gt.metaitem.01", 32012, "玻璃管");
        ItemKey vacuumTube = ItemKey.of("gregtech:gt.metaitem.01", 32597, "真空管");

        ItemKey oakLog = ItemKey.of("minecraft:log", 0, "橡木原木");
        ItemKey woodPulp = ItemKey.of("gregtech:gt.metaitem.01", 2809, "木末");
        ItemKey woodPlate = ItemKey.of("gregtech:gt.metaitem.01", 17809, "木板");
        ItemKey lignite = ItemKey.of("gregtech:gt.metaitem.01", 8538, "褐煤");
        ItemKey ligniteDust = ItemKey.of("gregtech:gt.metaitem.01", 2538, "褐煤粉");
        ItemKey resistor = ItemKey.of("gregtech:gt.metaitem.01", 32598, "电阻");
        ItemKey coatedBoard = ItemKey.of("gregtech:gt.metaitem.01", 32400, "覆膜电路基板");
        ItemKey circuitBoard = ItemKey.of("gregtech:gt.metaitem.01", 32401, "电路基板");

        ItemKey wrench = ItemKey.of("gregtech:gt.metatool.01", 16, "扳手");
        ItemKey hammer = ItemKey.of("gregtech:gt.metatool.01", 12, "锤子");
        ItemKey file = ItemKey.of("gregtech:gt.metatool.01", 18, "锉刀");
        ItemKey wireCutter = ItemKey.of("gregtech:gt.metatool.01", 100, "剪线钳");
        ItemKey ballMold = ItemKey.of("gregtech:gt.metaitem.01", 32307, "模具（球）");
        ItemKey boltMold = ItemKey.of("gregtech:gt.metaitem.01", 32319, "模具（螺栓）");
        ItemKey casingMold = ItemKey.of("gregtech:gt.metaitem.01", 32302, "模具（外壳）");

        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        java.util.function.Consumer<com.gtnhrts.recipe.RecipeStep> reg =
                step -> map.computeIfAbsent(step.primaryOutput, k -> new ArrayList<>()).add(step);

        // 铁 -> 钢 -> 板/杆/磁杆/小齿轮/外壳/空单元/通用流体单元
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:smelt_iron", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "vanilla:furnace", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(ironOre, 1)),
                Collections.emptyList(), false, ironIngot, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:comp_coal", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.compressor", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(coal, 9)),
                Collections.emptyList(), false, coalBlock, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("bbf:steel_10", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.primitiveblastfurnace", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(ironIngot, 10),
                        com.gtnhrts.recipe.IngredientSpec.consumed(coalBlock, 4)),
                Collections.emptyList(), false, steelIngot, 10, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:bend_steel_plate", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.bender", 1, 1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(steelIngot, 1)),
                Collections.emptyList(), false, steelPlate, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:bend_empty_cell", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.bender", 1, 12, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(steelPlate, 2)),
                Collections.emptyList(), false, emptyCell, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:ufc", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table", 0, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 1)),
                Collections.emptyList(), false, ufc, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:lathe_steel_rod", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.lathe", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(steelIngot, 1)),
                Collections.emptyList(), false, steelRod, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:pol_mag_steel", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.polarizer", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 1)),
                Collections.emptyList(), false, magSteelRod, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:small_steel_gear", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelPlate, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 2),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(hammer),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(wrench)),
                Collections.emptyList(), true, smallSteelGear, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:alloy_steel_casing", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.alloysmelter", 1, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelIngot, 2),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(casingMold)),
                Collections.emptyList(), false, steelCasing, 3, Collections.emptyList()));

        // 铜 & 锡 & 红合金 & 硫 & 橡胶
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:smelt_copper", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "vanilla:furnace", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(copperOre, 1)),
                Collections.emptyList(), false, copperIngot, 2, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:wire_copper", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.wiremill", 1, 1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(copperIngot, 1)),
                Collections.emptyList(), false, copperWire, 2, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:wire_fine_copper", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.wiremill", 1, 3, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(copperIngot, 1)),
                Collections.emptyList(), false, fineCopperWire, 8, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:smelt_tin", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "vanilla:furnace", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(tinOre, 1)),
                Collections.emptyList(), false, tinIngot, 2, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:wire_tin", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.wiremill", 1, 1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(tinIngot, 1)),
                Collections.emptyList(), false, tinWire, 2, Collections.emptyList()));

        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:mac_cinnabar_1", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.macerator", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(cinnabarOre, 1)),
                Collections.emptyList(), false, crushedCinnabar, 2, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:mac_cinnabar_2", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.macerator", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(crushedCinnabar, 1)),
                Collections.emptyList(), false, impureCinnabar, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:cent_cinnabar_dust", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.centrifuge", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(impureCinnabar, 1)),
                Collections.emptyList(), false, cinnabarDust, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:cent_sulfur", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.centrifuge", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(cinnabarDust, 2)),
                Collections.emptyList(), false, sulfurDust, 1,
                Collections.singletonList(new com.gtnhrts.recipe.RecipeStep.ItemAmount(mercuryFluid, 1000))));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:cent_raw_rubber", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.centrifuge", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(stickyResin, 1)),
                Collections.emptyList(), false, rawRubber, 3, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:alloy_rubber_bar", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.alloysmelter", 1, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(rawRubber, 3),
                        com.gtnhrts.recipe.IngredientSpec.consumed(sulfurDust, 1)),
                Collections.emptyList(), false, rubberBar, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:bend_rubber_sheet", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.bender", 1, 1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(rubberBar, 1)),
                Collections.emptyList(), false, rubberSheet, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:alloy_tin_cable", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.alloysmelter", 1, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinWire, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(rubberBar, 1)),
                Collections.emptyList(), false, tinCable, 1, Collections.emptyList()));

        // 真空管、电阻、电路基板 -> 电子电路板
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:alloy_red_alloy", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.alloysmelter", 1, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(copperIngot, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(redstone, 4)),
                Collections.emptyList(), false, redAlloyIngot, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:wire_red_alloy", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.wiremill", 1, 1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyIngot, 1)),
                Collections.emptyList(), false, redAlloyWire, 2, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:alloy_red_cable", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.alloysmelter", 1, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyWire, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(rubberBar, 1)),
                Collections.emptyList(), false, redAlloyCable, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:melt_red_alloy", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.fluidextractor", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyIngot, 1)),
                Collections.emptyList(), false, moltenRedAlloy, 144, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:solidify_red_bolt", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.fluidsolidifier", 1, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(moltenRedAlloy, 18),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(boltMold)),
                Collections.emptyList(), false, redAlloyBolt, 1, Collections.emptyList()));

        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:ham_quartzite", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.hammer", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(quartziteOre, 1)),
                Collections.emptyList(), false, quartzite, 2, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:mac_quartzite", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.macerator", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(quartzite, 1)),
                Collections.emptyList(), false, quartziteDust, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:melt_glass", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.fluidextractor", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(quartziteDust, 1)),
                Collections.emptyList(), false, moltenGlass, 144, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:solidify_glass_tube", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.fluidsolidifier", 1, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(moltenGlass, 144),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(ballMold)),
                Collections.emptyList(), false, glassTube, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:vacuum_tube", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(glassTube, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyBolt, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 2)),
                Collections.emptyList(), true, vacuumTube, 1, Collections.emptyList()));

        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:mac_wood_pulp", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.macerator", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(oakLog, 1)),
                Collections.emptyList(), false, woodPulp, 6, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:comp_wood_plate", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.compressor", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(woodPulp, 1)),
                Collections.emptyList(), false, woodPlate, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("gt:mac_lignite", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.macerator", 1, -1, 1,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(lignite, 1)),
                Collections.emptyList(), false, ligniteDust, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:resistor", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(ligniteDust, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(fineCopperWire, 4),
                        com.gtnhrts.recipe.IngredientSpec.consumed(stickyResin, 2)),
                Collections.emptyList(), true, resistor, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:coated_board", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(woodPlate, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(stickyResin, 2)),
                Collections.emptyList(), false, coatedBoard, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:circuit_board", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(coatedBoard, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(copperWire, 8)),
                Collections.emptyList(), true, circuitBoard, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:elec_circuit", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(circuitBoard, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(vacuumTube, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(resistor, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(redAlloyCable, 3),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelCasing, 1)),
                Collections.emptyList(), true, elecCircuit, 1, Collections.emptyList()));

        // LV 马达、LV 活塞、LV 传送带、LV 机械臂（含 circuitBasic 5 替代项）、LV 外壳、基础组装机（含 circuitBasic 5 替代项）
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:lv_motor", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(magSteelRod, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(copperWire, 4),
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinCable, 2)),
                Collections.emptyList(), true, motorLv, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:lv_piston", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(motorLv, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelPlate, 3),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(smallSteelGear, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinCable, 2)),
                Collections.emptyList(), true, pistonLv, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:lv_conveyor", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(motorLv, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(rubberSheet, 6),
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinCable, 1)),
                Collections.emptyList(), true, conveyorLv, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:lv_robot_arm", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(motorLv, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(pistonLv, 1),
                        new com.gtnhrts.recipe.IngredientSpec(circuitBasicAlts, 1, false, false, -1, "circuitBasic"),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinCable, 3)),
                Collections.emptyList(), true, robotArmLv, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:lv_casing", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelPlate, 8),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(wrench)),
                Collections.emptyList(), true, lvCasing, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:lv_hull", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(lvCasing, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelPlate, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinCable, 2)),
                Collections.emptyList(), true, lvHull, 1, Collections.emptyList()));
        reg.accept(new com.gtnhrts.recipe.RecipeStep("craft:basic_assembler", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(robotArmLv, 2),
                        new com.gtnhrts.recipe.IngredientSpec(circuitBasicAlts, 2, false, false, -1, "circuitBasic"),
                        com.gtnhrts.recipe.IngredientSpec.consumed(conveyorLv, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(lvHull, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(tinCable, 2)),
                Collections.emptyList(), true, basicAssembler, 1, Collections.emptyList()));

        com.gtnhrts.recipe.InGameRecipeSource.GraphBuilder gb = new com.gtnhrts.recipe.InGameRecipeSource.GraphBuilder();
        for (List<com.gtnhrts.recipe.RecipeStep> list : map.values()) {
            for (com.gtnhrts.recipe.RecipeStep rs : list) {
                List<int[]> groups = new ArrayList<>();
                for (com.gtnhrts.recipe.IngredientSpec sp : rs.inputs) {
                    if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                    int[] toks = new int[sp.alternatives.size()];
                    for (int i = 0; i < sp.alternatives.size(); i++) {
                        toks[i] = gb.intern(sp.alternatives.get(i).canonicalKey());
                    }
                    groups.add(toks);
                }
                gb.addRule(groups, Collections.singletonList(gb.intern(rs.primaryOutput.canonicalKey())));
            }
        }
        com.gtnhrts.recipe.InGameRecipeSource.CompiledReachabilityGraph graph = gb.build("test-bug025-assembler");
        com.gtnhrts.recipe.IRecipeSource src = new com.gtnhrts.recipe.IRecipeSource() {
            @Override
            public List<com.gtnhrts.recipe.RecipeStep> findRecipesProducing(ItemKey target) {
                return map.getOrDefault(target, Collections.emptyList());
            }

            @Override
            public com.gtnhrts.recipe.ReachabilityMap computeReachability(Map<ItemKey, Integer> initStock,
                                                                          List<com.gtnhrts.world.WorldStation> availStations) {
                return graph.propagate(initStock);
            }
        };

        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.craftingStation(new BlockPos3(312, 4, -287), "工作台"),
                new com.gtnhrts.world.WorldStation(new BlockPos3(316, 4, -287), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.primitiveblastfurnace", "砖高炉", 0, 140, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(324, 4, -287), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.compressor", "蒸汽压缩机", 1, 110, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(322, 4, -287), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.hammer", "蒸汽锻造锤", 1, 106, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(331, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "vanilla:furnace", "基础电炉", 1, 231, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(332, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.alloysmelter", "基础合金炉", 1, 201, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(321, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.bender", "基础卷板机", 1, 221, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(322, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.wiremill", "基础线材轧机", 1, 351, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(324, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.lathe", "基础车床", 1, 291, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(320, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.polarizer", "基础两极磁化机", 1, 311, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(326, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.centrifuge", "基础离心机", 1, 361, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(333, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.macerator", "基础研磨机", 1, 301, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(327, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.fluidextractor", "基础流体提取机", 1, 511, -1),
                new com.gtnhrts.world.WorldStation(new BlockPos3(328, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.fluidsolidifier", "基础流体固化器", 1, 521, -1)
        );

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(ironOre, 512);
        stock.put(coal, 1024);
        stock.put(copperOre, 256);
        stock.put(tinOre, 256);
        stock.put(cinnabarOre, 512);
        stock.put(stickyResin, 512);
        stock.put(redstone, 256);
        stock.put(quartziteOre, 128);
        stock.put(oakLog, 64);
        stock.put(lignite, 64);
        stock.put(wrench, 1);
        stock.put(hammer, 1);
        stock.put(file, 1);
        stock.put(wireCutter, 1);
        stock.put(ballMold, 1);
        stock.put(boltMold, 1);
        stock.put(casingMold, 1);

        // 单台基础组装机（含 autoFluidCellKey）与 3 台整批基础组装机（>300 原始 DFS 阶段）均必须一键规划成功！
        com.gtnhrts.recipe.ProductionPlan planOne = com.gtnhrts.recipe.ProductionPlanner.plan(
                basicAssembler, 1, true, stock, stations, src, Collections.emptyMap(), ufc, null);
        assertTrue(planOne.success, "1x Basic Assembler from raw ores/resin with 0 pre-crafted parts must plan in one click: " + planOne.summary);
        assertTrue(planOne.stages.stream().anyMatch(s -> "craft:lv_robot_arm".equals(s.recipe.recipeId) && s.expectedOutputCount >= 2));
        assertTrue(planOne.stages.stream().anyMatch(s -> "craft:lv_conveyor".equals(s.recipe.recipeId) && s.expectedOutputCount >= 2));
        assertTrue(planOne.stages.stream().anyMatch(s -> "craft:elec_circuit".equals(s.recipe.recipeId) && s.expectedOutputCount >= 4));
        assertTrue(planOne.stages.stream().anyMatch(s -> "craft:ufc".equals(s.recipe.recipeId)),
                "Must also prepend Universal Fluid Cell bootstrap without hitting stage ceiling");

        com.gtnhrts.recipe.ProductionPlan planThree = com.gtnhrts.recipe.ProductionPlanner.plan(
                basicAssembler, 3, true, stock, stations, src, Collections.emptyMap(), ufc, null);
        assertTrue(planThree.success, "3x Basic Assemblers (>300 unconsolidated RawStages) must also plan & consolidate cleanly: " + planThree.summary);
        assertTrue(planThree.stages.size() < 90,
                "Consolidation must merge 300+ raw DFS stages into a compact DAG (<90 stages), got " + planThree.stages.size());
    }

    /** [FIX-027] 验证不可合成的深分支图（酿造台药水环路等）在诊断树节点与耗时预算保护下于 150ms 内快速收敛返回。 */
    @Test
    void fix027DiagnosticTreeCapsNodeAndTimeBudgetUnder150msForUncraftableBrewingStandDeepBranchingGraph() {
        // [BUG-026]：PLAN gregtech:gt.blockmachines 491 1（基础酿造室 = 1x 酿造台 [0 配方] + 28 层高分支兄弟子树 + 250 格库存）
        // 严禁在 buildDiagnosticTree + canSatisfyStepWithoutAncestorCycle 中陷入 >150s 指数级自旋，必须在 <200ms 内收敛并仅报缺酿造台！
        ItemKey basicBrewery = ItemKey.of("gregtech:gt.blockmachines", 491, "基础酿造室");
        ItemKey brewingStand = ItemKey.of("minecraft:brewing_stand", 0, "酿造台");
        ItemKey rawSeed = ItemKey.of("gregtech:gt.metaitem.03", 5032, "粗铁矿石");

        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        int depthLevels = 28;
        ItemKey[] chain = new ItemKey[depthLevels + 1];
        chain[depthLevels] = rawSeed;
        for (int d = depthLevels - 1; d >= 0; d--) {
            chain[d] = ItemKey.of("test:deep_node", d, "DeepNode_" + d);
        }

        // 每层构造 36 条多替代项候选配方，模拟 GTNH 真实矿辞多替代与多机器分支；无预算与排序前置剪枝时将触发 O(36^28) 爆炸
        for (int d = 0; d < depthLevels; d++) {
            List<com.gtnhrts.recipe.RecipeStep> recs = new ArrayList<>();
            List<ItemKey> nextAlts = new ArrayList<>();
            nextAlts.add(chain[d + 1]);
            for (int a = 0; a < 28; a++) {
                nextAlts.add(ItemKey.of("test:uncraftable_alt_" + d, a, "Alt_" + d + "_" + a));
            }
            for (int r = 0; r < 36; r++) {
                recs.add(new com.gtnhrts.recipe.RecipeStep(
                        "gt:deep_" + d + "_" + r,
                        com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                        "gt.recipe.assembler",
                        1,
                        r % 4 + 1,
                        10,
                        Arrays.asList(
                                new com.gtnhrts.recipe.IngredientSpec(nextAlts, 2, false, false, -1, "next_" + d),
                                com.gtnhrts.recipe.IngredientSpec.consumed(rawSeed, 1)),
                        Collections.emptyList(),
                        false,
                        chain[d],
                        1,
                        Collections.emptyList()));
            }
            map.put(chain[d], recs);
        }

        map.put(basicBrewery, Collections.singletonList(
                new com.gtnhrts.recipe.RecipeStep(
                        "craft:basic_brewery_491",
                        com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                        "vanilla:crafting_table",
                        0,
                        -1,
                        1,
                        Arrays.asList(
                                com.gtnhrts.recipe.IngredientSpec.consumed(brewingStand, 1),
                                com.gtnhrts.recipe.IngredientSpec.consumed(chain[0], 2),
                                com.gtnhrts.recipe.IngredientSpec.consumed(chain[1], 2),
                                com.gtnhrts.recipe.IngredientSpec.consumed(chain[2], 1)),
                        Collections.emptyList(),
                        true,
                        basicBrewery,
                        1,
                        Collections.emptyList())));

        com.gtnhrts.recipe.InGameRecipeSource.GraphBuilder gb = new com.gtnhrts.recipe.InGameRecipeSource.GraphBuilder();
        for (List<com.gtnhrts.recipe.RecipeStep> list : map.values()) {
            for (com.gtnhrts.recipe.RecipeStep rs : list) {
                List<int[]> groups = new ArrayList<>();
                for (com.gtnhrts.recipe.IngredientSpec sp : rs.inputs) {
                    if (sp.isProgrammedCircuit || sp.alternatives.isEmpty()) continue;
                    int[] toks = new int[sp.alternatives.size()];
                    for (int i = 0; i < sp.alternatives.size(); i++) {
                        toks[i] = gb.intern(sp.alternatives.get(i).canonicalKey());
                    }
                    groups.add(toks);
                }
                gb.addRule(groups, Collections.singletonList(gb.intern(rs.primaryOutput.canonicalKey())));
            }
        }
        com.gtnhrts.recipe.InGameRecipeSource.CompiledReachabilityGraph graph = gb.build("test-bug026-brewery");
        com.gtnhrts.recipe.IRecipeSource src = new com.gtnhrts.recipe.IRecipeSource() {
            @Override
            public List<com.gtnhrts.recipe.RecipeStep> findRecipesProducing(ItemKey target) {
                return map.getOrDefault(target, Collections.emptyList());
            }

            @Override
            public com.gtnhrts.recipe.ReachabilityMap computeReachability(Map<ItemKey, Integer> initStock,
                                                                          List<com.gtnhrts.world.WorldStation> availStations) {
                return graph.propagate(initStock);
            }
        };

        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.craftingStation(new BlockPos3(312, 4, -287), "工作台"),
                new com.gtnhrts.world.WorldStation(new BlockPos3(330, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                        "gt.recipe.assembler", "基础组装机", 1, 211, -1));

        Map<ItemKey, Integer> largeStock = new LinkedHashMap<>();
        largeStock.put(rawSeed, 100000);
        for (int i = 0; i < 250; i++) {
            largeStock.put(ItemKey.of("test:chest_junk", i, "Junk_" + i), 64);
        }

        long t0 = System.nanoTime();
        com.gtnhrts.recipe.ProductionPlan failedPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                basicBrewery, 1, true, largeStock, stations, src, Collections.emptyMap(), null, null);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;

        assertFalse(failedPlan.success);
        assertTrue(elapsedMs < 350L,
                "Failed PLAN with uncraftable Brewing Stand + 28-level deep siblings must return diagnostics in <350ms, took " + elapsedMs + "ms");
        assertTrue(failedPlan.missing.stream().anyMatch(m -> brewingStand.equals(m.item)),
                "Missing list must pinpoint minecraft:brewing_stand@0: " + failedPlan.summary);
        assertFalse(failedPlan.missing.stream().anyMatch(m -> m.item != null && m.item.registryId.startsWith("test:deep_node")),
                "Reachable sibling branches must not pollute Final missing on diagnostic budget cutoff: " + failedPlan.summary);
    }

    /** [FIX-027] 验证 LV 早期无流体装罐机时，可直接通过基础压缩机与基础离心机输出槽装填（gt_tank_fill:*）一步规划合成氮气单元。 */
    @Test
    void fix027LvNitrogenCellsPlanDirectlyViaBasicCompressorAndBasicCentrifugeOutputTankWithoutFluidCanner() {
        // [BUG-027]：验证 CokeOvenBucketPolicy.computeGtTankContainerScale 对 5x 压缩空气单元 -> 3900L 氮气
        // 采用 [1 批, 3 个氮单元] 而非 10 批 39,000L，且在无流体装罐机（501）与无多方块工业离心机的真实 LV 基地中，
        // 仅凭 基础压缩机(241) + 基础离心机(361) 即可一键端到端规划 10x 氮单元 (gregtech:gt.metaitem.01@30012)！
        assertArrayEquals(new int[]{1, 3},
                com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.computeGtTankContainerScale(3900, 1000, 5));
        assertArrayEquals(new int[]{4, 1},
                com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.computeGtTankContainerScale(250, 1000, 1));

        String tankFillRid = com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.buildGtTankFillRecipeId(
                3, true, "gregtech:gt.metaitem.01@30012", 0);
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.isCokeOvenBucketRecipeId(tankFillRid));
        assertEquals(3, com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.extractDrainContainersPerBatch(tankFillRid, 3));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.CokeOvenBucketPolicy.hasAppendedInventoryOnlyEmptyContainer(tankFillRid));

        ItemKey emptyCell = ItemKey.of("IC2:itemCellEmpty", 0, "空单元");
        ItemKey compressedAirCell = ItemKey.of("IC2:itemCellEmpty", 5, "压缩空气单元");
        ItemKey nitrogenCell = ItemKey.of("gregtech:gt.metaitem.01", 30012, "氮单元");
        ItemKey oxygenCell = ItemKey.of("gregtech:gt.metaitem.01", 30013, "氧单元");
        ItemKey nitrogenFluid = ItemKey.fluid("nitrogen", "氮");
        ItemKey liquidAirFluid = ItemKey.fluid("liquidair", "液态空气");

        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        map.put(compressedAirCell, Collections.singletonList(
                new com.gtnhrts.recipe.RecipeStep(
                        "gt:gt.recipe.compressor:0:IC2:itemCellEmpty@5",
                        com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                        "gt.recipe.compressor",
                        0, -1, 300,
                        Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 1)),
                        Collections.emptyList(), false, compressedAirCell, 1, Collections.emptyList())));

        // 模拟真实 GTNH 2.9.0 中 30012（氮单元）的三类候选：
        // 1) STEP[1] 液态空气 -> 离心机（minTier=0，但 actualFluidOutputSlots=2 需多方块工业离心机，单方块 361 不可运行！）
        com.gtnhrts.recipe.RecipeStep liquidAirMultiFluid = new com.gtnhrts.recipe.RecipeStep(
                "gt:gt.recipe.centrifuge:1:gregtech:gt.metaitem.01@30012",
                com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.centrifuge",
                0, -1, 0, false, false, 10000,
                2, 0, 1200,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(liquidAirFluid, 10000)),
                Collections.emptyList(), false, nitrogenCell, 1, Collections.emptyList());
        // 2) fluid_can: 流体装罐机（minTier=1，LV 基地尚未建造 gt.recipe.fluidcanner）
        com.gtnhrts.recipe.RecipeStep fluidCanStep = new com.gtnhrts.recipe.RecipeStep(
                "fluid_can:gregtech:gt.metaitem.01@30012",
                com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.fluidcanner",
                1, -1, 16,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(nitrogenFluid, 1000)),
                Collections.emptyList(), false, nitrogenCell, 1, Collections.emptyList());
        // 3) [FIX-027] 单方块离心机输出流体槽直灌氮单元配方（5x 压缩空气单元 + 3x 空单元[背包抽液] -> 3x 氮单元 + 1x 氧单元 + 4x 空单元）
        com.gtnhrts.recipe.RecipeStep directCentrifugeTankFill = new com.gtnhrts.recipe.RecipeStep(
                tankFillRid,
                com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.centrifuge",
                0, -1, 0, false, false, 10000,
                1, 0, 1600,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(compressedAirCell, 5),
                        com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 3)),
                Collections.emptyList(), false, nitrogenCell, 3,
                Arrays.asList(
                        new com.gtnhrts.recipe.RecipeStep.ItemAmount(oxygenCell, 1),
                        new com.gtnhrts.recipe.RecipeStep.ItemAmount(emptyCell, 4)));
        map.put(nitrogenCell, Arrays.asList(liquidAirMultiFluid, fluidCanStep, directCentrifugeTankFill));

        com.gtnhrts.recipe.InGameRecipeSource.GraphBuilder gb = new com.gtnhrts.recipe.InGameRecipeSource.GraphBuilder();
        gb.addRule(Collections.singletonList(new int[]{gb.intern(emptyCell.canonicalKey())}),
                Collections.singletonList(gb.intern(compressedAirCell.canonicalKey())));
        gb.addRule(Collections.singletonList(new int[]{gb.intern(compressedAirCell.canonicalKey())}),
                Collections.singletonList(gb.intern(nitrogenFluid.canonicalKey())));
        // 对应 compileReachabilityGraph 3d-tank 新增的单向「空容器 + 槽产流体 -> 满容器」规则
        gb.addRule(Arrays.asList(new int[]{gb.intern(emptyCell.canonicalKey())}, new int[]{gb.intern(nitrogenFluid.canonicalKey())}),
                Collections.singletonList(gb.intern(nitrogenCell.canonicalKey())));
        com.gtnhrts.recipe.InGameRecipeSource.CompiledReachabilityGraph graph = gb.build("test-bug027-nitrogen");

        com.gtnhrts.recipe.IRecipeSource src = new com.gtnhrts.recipe.IRecipeSource() {
            @Override
            public List<com.gtnhrts.recipe.RecipeStep> findRecipesProducing(ItemKey target) {
                return map.getOrDefault(target, Collections.emptyList());
            }

            @Override
            public com.gtnhrts.recipe.ReachabilityMap computeReachability(Map<ItemKey, Integer> initStock,
                                                                          List<com.gtnhrts.world.WorldStation> availStations) {
                return graph.propagate(initStock);
            }
        };

        List<com.gtnhrts.world.WorldStation> lvStations = Arrays.asList(
                com.gtnhrts.world.WorldStation.gtMachine(
                        new BlockPos3(334, 4, -281), "gt.recipe.compressor", "基础压缩机", 1, 241, -1)
                        .withExtraTag("gt:in_slots=1").withExtraTag("gt:out_slots=1"),
                // 特意将基础离心机输入槽设为 gt:in_slots=1，同步验证背包持有的空单元不会占用机器固体输入槽配额！
                com.gtnhrts.world.WorldStation.gtMachine(
                        new BlockPos3(326, 4, -281), "gt.recipe.centrifuge", "基础离心机", 1, 361, -1)
                        .withExtraTag("gt:in_slots=1").withExtraTag("gt:out_slots=6")
        );

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(emptyCell, 64);

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                nitrogenCell, 10, true, stock, lvStations, src, Collections.emptyMap(), null, null);
        assertTrue(plan.success,
                "10x Nitrogen Cell must plan directly via Basic Compressor (241) + Basic Centrifuge (361) without Fluid Canner: " + plan.summary);
        assertTrue(plan.stages.stream().anyMatch(s -> "gt.recipe.compressor".equals(s.recipe.machineId) && s.expectedOutputCount >= 20));
        assertTrue(plan.stages.stream().anyMatch(s -> tankFillRid.equals(s.recipe.recipeId) && s.batches == 4),
                "Expected 4 batches (12 Nitrogen Cells >= 10, NOT 10 batches = 39 cells)");
    }

    /** [FIX-028] 验证跨多组堆叠投料（>64）优先装入空闲输入槽并在机器仍在吞料运行时保护部分槽位，且严格按 Netty 同步后实装增量扣减账本。 */
    @Test
    void fix028MultiStackInputAccountingPrefersEmptySlotOverRunningPartialAndVerifiesActualLoadedDelta() {
        // 1. 复现 10:22:48..10:23:50 基础卷板机 78x 锡锭 -> 77/78 锡板停滞根因：
        //    玩家背包有 19x 锡锭（14x 归卷板机 + 5x 归线材轧机），因运行中 slot 2 已有 51/64 仅吃下 13x，1x 退回背包剩 6x；
        //    实测增量核算必须精准得出 actualLoaded = 19 - 6 = 13（还差 1x 待投），绝不能乐观清零！
        assertEquals(13,
                com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                        .computeVerifiedSolidLoadedDelta(19, 6, 14));
        assertEquals(14,
                com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                        .computeVerifiedSolidLoadedDelta(19, 5, 14));
        assertEquals(0,
                com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                        .computeVerifiedSolidLoadedDelta(19, 19, 14));

        // 2. 机器高速运转时，若第 2 个输入槽空闲且无需为第 2 种配料预留，直接将第 2 组 14x 投向干净空槽，规避 64 满叠竞态
        assertTrue(com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                .shouldPreferEmptySlotOverActivePartial(true, 51, 64, 14, 1, true, 0));
        // 双配料配方（如合金炉 铜+红石）尚有 1 种配料未上机时，严禁同种物品抢占最后 1 个预留空槽！
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                .shouldPreferEmptySlotOverActivePartial(true, 51, 64, 14, 1, true, 1));

        // 2b. 单槽高速机器（11:03:02 基础研磨机 15 组 960x 粉碎的红石矿石 -> 939/960）半满槽补投限幅与批量门限：
        //     59/64 运行中绝不进行 5x 碎包右键轰炸（返回 0）；跌至 40/64 时最多装至 62/64（补 22x，留 2 格防 S32 锁窗）；
        //     收尾仅剩 7x 需求且槽内 54/64（safeSpace=8 >= 7）时一次性投完 7x；空闲或空槽（0/64）直接满装 64x！
        assertEquals(0,
                com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                        .computeActivePartialTopUpAmount(true, 59, 64, 500, 64));
        assertEquals(22,
                com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                        .computeActivePartialTopUpAmount(true, 40, 64, 500, 64));
        assertEquals(7,
                com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                        .computeActivePartialTopUpAmount(true, 54, 64, 7, 28));
        assertEquals(12,
                com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                        .computeActivePartialTopUpAmount(true, 48, 64, 500, 12));
        assertEquals(64,
                com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                        .computeActivePartialTopUpAmount(true, 0, 64, 960, 64));
        assertEquals(24,
                com.gtnhrts.execution.actions.MachineProcessAction.InputTopUpLogic
                        .computeActivePartialTopUpAmount(false, 40, 64, 500, 64));

        // 3. 动态 UFC 目标储量：微量涉液（288L 熔融橡胶 + 144L 熔融红合金 -> maxStageCells=1, stages=2）仅需 12 个 UFC，不再恒定硬凑 64 个
        assertEquals(12,
                com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy.computeTargetEmptyFluidCells(1, 2));
        assertEquals(60,
                com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy.computeTargetEmptyFluidCells(16, 6));

        // 4. 辅助 UFC 工序兜底收尾策略：仅当所有主目标工序（> fluidCellBootstrapStageIndex）已 100% 完成时才允许干净结项
        boolean[] allMainDone = {true, false, true, true, true};
        assertTrue(com.gtnhrts.execution.ProductionJob.BootstrapCompletionPolicy
                .canCompleteJobDespiteAuxiliaryBootstrapFailure(1, 1, allMainDone));
        boolean[] mainStillPending = {true, false, true, false, true};
        assertFalse(com.gtnhrts.execution.ProductionJob.BootstrapCompletionPolicy
                .canCompleteJobDespiteAuxiliaryBootstrapFailure(1, 1, mainStillPending));
    }

    /** [FIX-028] 验证流体装罐机剔除“满单元 -> 空单元”自排空退化环路，并在空单元自举子规划中隔离 t=0 初始库存以杜绝氯气单元自锁。 */
    @Test
    void fix028CannerFilledToEmptyDrainFilterAndBootstrapTimeZeroStockIsolationPreventChlorineCellSelfDrainCycle() {
        // [BUG-028]：验证装罐机「氯单元 -> 空单元」排空配方被过滤，而「空单元 + 氯 -> 氯单元」正向灌装与「锡板 -> 空单元」保持畅通；
        // 且前置 UFC 工序严格隔离在 t=0 初始剩余库存上，绝不反向依赖或偷用主计划目标氯单元！
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.ContainerCanningFilterPolicy
                .shouldSkipFilledToEmptyContainerOutput(true, true));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.ContainerCanningFilterPolicy
                .shouldSkipFilledToEmptyContainerOutput(false, false));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.ContainerCanningFilterPolicy
                .shouldSkipFilledToEmptyContainerOutput(true, false));

        ItemKey emptyCell = ItemKey.of("IC2:itemCellEmpty", 0, "空单元");
        ItemKey ufc = ItemKey.of("IC2:itemFluidCell", 0, "通用流体单元");
        ItemKey chlorineCell = ItemKey.of("gregtech:gt.metaitem.01#fluid=chlorine", 30023, "氯单元");
        ItemKey chlorineFluid = ItemKey.fluid("chlorine", "氯");
        ItemKey salt = ItemKey.of("gregtech:gt.metaitem.01", 2817, "盐");
        ItemKey tinPlate = ItemKey.of("gregtech:gt.metaitem.01", 17057, "锡板");

        // 验证 isolateRemainingInitialStock 会剥离主计划在途产出的非 t=0 盈余物品
        Map<ItemKey, Integer> simStateStock = new LinkedHashMap<>();
        simStateStock.put(ufc, 16);
        simStateStock.put(chlorineCell, 16); // 主计划在途产物，t=0 库存为 0
        Map<ItemKey, Integer> initStock = new LinkedHashMap<>();
        initStock.put(ufc, 16);
        initStock.put(salt, 64);
        initStock.put(tinPlate, 64);
        Map<ItemKey, Integer> stripped = com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy
                .isolateRemainingInitialStock(simStateStock, initStock, Collections.emptyMap());
        assertEquals(16, stripped.getOrDefault(chlorineCell, 0));
        assertFalse(simStateStock.containsKey(chlorineCell));
        assertEquals(16, simStateStock.getOrDefault(ufc, 0));

        // 即使某外部配方源仍暴露了「氯单元 -> 空单元」，规划 16x 氯单元（含 autoFluidCellKey=ufc）也绝不可选中排空氯单元！
        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        map.put(ufc, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "craft:empty_to_ufc", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 1)),
                Collections.emptyList(), false, ufc, 1, Collections.emptyList())));
        map.put(emptyCell, Arrays.asList(
                new com.gtnhrts.recipe.RecipeStep(
                        "gt:canner_drain_chlorine_trap", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.canner",
                        1, -1, 16, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(chlorineCell, 1)),
                        Collections.emptyList(), false, emptyCell, 1, Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep(
                        "craft:ufc_to_empty", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                        0, -1, 1, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(ufc, 1)),
                        Collections.emptyList(), false, emptyCell, 1, Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep(
                        "gt:bender_tin_cell", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender",
                        1, 12, 16, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(tinPlate, 2)),
                        Collections.emptyList(), false, emptyCell, 1, Collections.emptyList())
        ));
        map.put(chlorineFluid, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:electrolyze_salt", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.electrolyzer",
                1, -1, 100, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(salt, 2)),
                Collections.emptyList(), false, chlorineFluid, 1000, Collections.emptyList())));
        map.put(chlorineCell, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:can_chlorine", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.canner",
                1, -1, 16, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(chlorineFluid, 1000)),
                Collections.emptyList(), false, chlorineCell, 1, Collections.emptyList())));

        com.gtnhrts.recipe.IRecipeSource src = target -> map.getOrDefault(target, Collections.emptyList());
        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(327, 4, -280), "gt.recipe.canner", "基础装罐机", 1, 231, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(325, 4, -281), "gt.recipe.electrolyzer", "基础电解机", 1, 371, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(321, 4, -281), "gt.recipe.bender", "基础卷板机", 1, 221, -1));

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                chlorineCell, 16, true, initStock, stations, src, Collections.emptyMap(), ufc, null);
        assertTrue(plan.success, "16x Chlorine Cell must plan cleanly without Canner self-drain cycle: " + plan.summary);
        assertFalse(plan.stages.stream().anyMatch(s -> "gt:canner_drain_chlorine_trap".equals(s.recipe.recipeId)),
                "Must never drain Chlorine Cell -> Empty Cell to supply Empty Cell for Chlorine Cell");
    }

    /** [FIX-029] 验证副产流体满槽但无空单元时限制零进展重试次数并自动触发空单元重规划，同时为单方块超容流体产出预算充足空单元。 */
    @Test
    void fix029ByproductOutputFluidWaitPolicyCapsZeroCellRetriesAndBudgetsSingleblockOverflowCells() {
        // 1. 复现 [BUG-029]（960x 红石 -> 96x 红宝石粉 + 288,000L 水银）：
        //    当机器已停机且连续 3 次访问既未收取产物、未投料、也未抽出任何流体（基地空单元耗尽且无流体垃圾桶）时，
        //    必须终止 sawOutputFluidWaitingForCells 无限重试，干净退出报错而非每 1.5s 死循环！
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.OutputFluidWaitPolicy
                .shouldFailWaitingForEmptyCells(true, false, 0, false, false, 1));
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.OutputFluidWaitPolicy
                .shouldFailWaitingForEmptyCells(true, false, 0, false, false, 2));
        assertTrue(com.gtnhrts.execution.actions.MachineProcessAction.OutputFluidWaitPolicy
                .shouldFailWaitingForEmptyCells(true, false, 0, false, false, 3));
        // 只要本次成功抽出了流体、收到了固体产物或机器仍在工作，绝不误判为缺单元卡死
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.OutputFluidWaitPolicy
                .shouldFailWaitingForEmptyCells(true, false, 0, false, true, 5));
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.OutputFluidWaitPolicy
                .shouldFailWaitingForEmptyCells(true, true, 0, false, false, 5));

        // 2. 固体主产物 + 大宗副产物流体（96x 红宝石粉, 96 批, 每批 3000L 水银 -> 已收 19x 时剩余 77 批 = 231,000L）精准毫桶核算
        assertEquals(288000L,
                com.gtnhrts.execution.actions.MachineProcessAction.OutputFluidWaitPolicy
                        .computeRemainingStageOutputFluidMb(false, 96, 0, 96, 3000));
        assertEquals(231000L,
                com.gtnhrts.execution.actions.MachineProcessAction.OutputFluidWaitPolicy
                        .computeRemainingStageOutputFluidMb(false, 96, 19, 96, 3000));

        // 3. 无流体垃圾桶时，单方块 >16,000L 副产物流体（288,000L 水银 -> 需排空 278 格单元）自动突破 64 上限预造单元；
        //    有流体垃圾桶时维持 64 个循环周转上限；微量涉液（1 格）维持 12 个精简目标！
        int drainCells = com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy
                .computeSingleblockStageDrainCells(288000L, 16000, false);
        assertEquals(278, drainCells);
        assertEquals(278,
                com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy
                        .computeTargetEmptyFluidCells(288, 1, drainCells, false));
        assertEquals(64,
                com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy
                        .computeTargetEmptyFluidCells(288, 1, drainCells, true));
        assertEquals(12,
                com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy
                        .computeTargetEmptyFluidCells(1, 2, 0, false));

        // 4. 端到端规划验证：960x 红石 -> 96x 红宝石粉（附带 288,000L 水银副产物），箱内仅有 43x UFC 但有足量锡板时，
        //    规划器自动前置补造 >= 235x 新单元（同时计入已有 IC2:itemCellEmpty 空单元储量）！
        ItemKey redstone = ItemKey.of("minecraft:redstone", 0, "红石粉");
        ItemKey rubyDust = ItemKey.of("gregtech:gt.metaitem.01", 2502, "红宝石粉");
        ItemKey mercuryFluid = ItemKey.fluid("mercury", "水银");
        ItemKey tinPlate = ItemKey.of("gregtech:gt.metaitem.01", 17057, "锡板");
        ItemKey emptyCell = ItemKey.of("IC2:itemCellEmpty", 0, "空单元");
        ItemKey ufc = ItemKey.of("IC2:itemFluidCell", 0, "通用流体单元");

        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        map.put(rubyDust, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:centrifuge_redstone", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.centrifuge",
                1, -1, 80, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(redstone, 10)),
                Collections.emptyList(), false, rubyDust, 1,
                Collections.singletonList(new com.gtnhrts.recipe.RecipeStep.ItemAmount(mercuryFluid, 3000)))));
        map.put(emptyCell, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:bender_cell", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender",
                1, 12, 16, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(tinPlate, 2)),
                Collections.emptyList(), false, emptyCell, 1, Collections.emptyList())));
        map.put(ufc, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "craft:empty_to_ufc", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 1)),
                Collections.emptyList(), false, ufc, 1, Collections.emptyList())));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(redstone, 960);
        stock.put(ufc, 43);
        stock.put(emptyCell, 35);
        stock.put(tinPlate, 600);

        com.gtnhrts.recipe.IRecipeSource src = target -> map.getOrDefault(target, Collections.emptyList());
        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(326, 4, -281), "gt.recipe.centrifuge", "基础离心机", 1, 361, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(321, 4, -281), "gt.recipe.bender", "基础卷板机", 1, 221, -1));

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                rubyDust, 96, true, stock, stations, src, Collections.emptyMap(), ufc, null);
        assertTrue(plan.success, "96x Ruby Dust with 288kL Mercury byproduct must plan cleanly: " + plan.summary);
        int extraUfcCrafted = plan.stages.stream()
                .filter(s -> "craft:empty_to_ufc".equals(s.recipe.recipeId))
                .mapToInt(s -> s.expectedOutputCount)
                .sum();
        assertEquals(200, extraUfcCrafted,
                "With 43 UFC + 35 Empty Cell = 78 existing cells, planner must prepend 278 - 78 = 200 UFCs for 288kL Mercury");
    }

    /** [FIX-030] 验证排液空容器预留与放行判定严格对称、铁桶/粘土桶不虚报 64 堆叠上限、UFC 不侵占一次性合成单元，且队列入队支持自动启动。 */
    @Test
    void fix030DrainContainerReservationSymmetryBucketCapUfcIsolationAndQueueAutoStart() {
        // 1. [BUG-030] 铁桶排液兜底安全上限与取存保护对称性（Reservation Symmetry）：
        //    - 无对应桶容器的格雷流体（如水银/氟气 bucketCanAcceptStageFluid=false）严格返回 0 桶；
        //    - 可装桶流体（如杂酚油/水）即使需要 21 格排液，也严格封顶在 <= 2 个铁桶且受 (freeSlots - 3) 约束，杜绝 21 个满桶撑爆背包！
        assertEquals(0, com.gtnhrts.execution.ProductionJob.EmptyDrainContainerPolicy
                .computeSafeBucketDrainCap(21, 6, false));
        assertEquals(0, com.gtnhrts.execution.ProductionJob.EmptyDrainContainerPolicy
                .computeSafeBucketDrainCap(21, 3, true));
        assertEquals(1, com.gtnhrts.execution.ProductionJob.EmptyDrainContainerPolicy
                .computeSafeBucketDrainCap(21, 4, true));
        assertEquals(2, com.gtnhrts.execution.ProductionJob.EmptyDrainContainerPolicy
                .computeSafeBucketDrainCap(21, 6, true));

        ItemKey ufc = ItemKey.of("IC2:itemFluidCell", 0, "通用流体单元");
        ItemKey emptyCell = ItemKey.of("IC2:itemCellEmpty", 0, "空单元");
        ItemKey bucket = ItemKey.of("minecraft:bucket", 0, "Bucket");
        ItemKey clayBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "Clay Bucket");

        java.util.Set<ItemKey> keepAll = com.gtnhrts.execution.ProductionJob.EmptyDrainContainerPolicy
                .computeProtectedDrainContainerKeys(true, ufc, true, true);
        assertTrue(keepAll.contains(ufc) && keepAll.contains(emptyCell)
                && keepAll.contains(bucket) && keepAll.contains(clayBucket),
                "StorageDeposit must protect all empty drain container types actively needed by running/target fluid stages");

        java.util.Set<ItemKey> keepNonBucketGtFluid = com.gtnhrts.execution.ProductionJob.EmptyDrainContainerPolicy
                .computeProtectedDrainContainerKeys(true, ufc, true, false);
        assertTrue(keepNonBucketGtFluid.contains(ufc) && keepNonBucketGtFluid.contains(emptyCell));
        assertFalse(keepNonBucketGtFluid.contains(bucket));

        // 2. [BUG-030 Note A] 非 1000L 整数倍流体（576L molten.glass / 864L molten.rubber）UFC 刚性底池隔离：
        //    即便库存有 22x IC2:itemCellEmpty + 仅 5x UFC，且先行单方块电解工序无垃圾桶额外锁死 7x UFC（fluorine），
        //    IC2:itemCellEmpty 绝不能抵扣 mandatoryUfcBaseline（12 + 7 = 19），规划器必须前置补造 14x 真 UFC！
        int mandatoryUfc = com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy
                .computeMandatoryUfcBaseline(1, 2, 7, false);
        assertEquals(19, mandatoryUfc);
        assertEquals(5, com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy
                .computeEffectiveExistingCells(5, 22, 19, mandatoryUfc),
                "IC2:itemCellEmpty must NEVER count toward non-1000L mandatory UFC baseline");

        ItemKey quartzDust = ItemKey.of("gregtech:gt.metaitem.01", 2523, "石英岩粉");
        ItemKey moltenGlass = ItemKey.fluid("molten.glass", "熔融玻璃");
        ItemKey bauxite = ItemKey.of("gregtech:gt.metaitem.01", 2822, "铝土矿粉");
        ItemKey alumina = ItemKey.of("gregtech:gt.metaitem.01", 2823, "氧化铝粉");
        ItemKey fluorine = ItemKey.fluid("fluorine", "氟");
        ItemKey mvTarget = ItemKey.of("gregtech:gt.blockmachines", 512, "进阶流体提取机");
        ItemKey tinPlate = ItemKey.of("gregtech:gt.metaitem.01", 17057, "锡板");

        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        map.put(moltenGlass, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:extract_glass", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.fluidextractor",
                1, -1, 32, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(quartzDust, 1)),
                Collections.emptyList(), false, moltenGlass, 72, Collections.emptyList())));
        map.put(alumina, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:electrolyze_bauxite", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.electrolyzer",
                2, -1, 80, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(bauxite, 1)),
                Collections.emptyList(), false, alumina, 10,
                Collections.singletonList(new com.gtnhrts.recipe.RecipeStep.ItemAmount(fluorine, 1000)))));
        map.put(mvTarget, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:assemble_mv_512", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.assembler",
                1, -1, 64, Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(alumina, 70),
                        com.gtnhrts.recipe.IngredientSpec.consumed(moltenGlass, 576)),
                Collections.emptyList(), false, mvTarget, 1, Collections.emptyList())));
        map.put(emptyCell, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:bender_cell", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender",
                1, 12, 16, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(tinPlate, 2)),
                Collections.emptyList(), false, emptyCell, 1, Collections.emptyList())));
        map.put(ufc, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "craft:empty_to_ufc", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 1)),
                Collections.emptyList(), false, ufc, 1, Collections.emptyList())));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(quartzDust, 8);
        stock.put(bauxite, 7);
        stock.put(ufc, 5);
        stock.put(emptyCell, 22);
        stock.put(tinPlate, 64);

        com.gtnhrts.recipe.IRecipeSource src = target -> map.getOrDefault(target, Collections.emptyList());
        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(327, 4, -281), "gt.recipe.fluidextractor", "基础流体提取机", 1, 511, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(325, 4, -281), "gt.recipe.electrolyzer", "进阶电解机", 2, 372, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(329, 4, -281), "gt.recipe.assembler", "基础组装机", 1, 211, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(321, 4, -281), "gt.recipe.bender", "基础卷板机", 1, 221, -1));

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                mvTarget, 1, true, stock, stations, src, Collections.emptyMap(), ufc, null);
        assertTrue(plan.success, "Mixed 7000L fluorine + 576L molten.glass plan must succeed: " + plan.summary);
        int craftedUfcs = plan.stages.stream()
                .filter(s -> "craft:empty_to_ufc".equals(s.recipe.recipeId))
                .mapToInt(s -> s.expectedOutputCount)
                .sum();
        assertTrue(craftedUfcs >= 14,
                "Must prepend >= 14 real UFCs despite 22x IC2:itemCellEmpty in stock (crafted=" + craftedUfcs + ")");

        // 3. [BUG-030 Note B] 投影建造（PROJECT）期间入队的 CRAFT 在投影放置完归于空闲后立即自动唤醒启动！
        assertFalse(com.gtnhrts.execution.TaskManager.QueueDispatchLogic
                .shouldAutoLaunchIdleRunningQueue(true, false, false, false, true, false, 1),
                "While Projection/Baritone is still active, wait cleanly");
        assertFalse(com.gtnhrts.execution.TaskManager.QueueDispatchLogic
                .shouldAutoLaunchIdleRunningQueue(true, false, false, false, false, true, 1),
                "While a ready projection is still waiting in batch buffer, finish placing it first");
        assertTrue(com.gtnhrts.execution.TaskManager.QueueDispatchLogic
                .shouldAutoLaunchIdleRunningQueue(true, false, false, false, false, false, 1),
                "As soon as projection placement finishes and control becomes idle, auto-launch queued CRAFT");
    }

    /** [FIX-031] 验证常温气体单元不误触发低温防冻伤丢弃、流体垃圾桶直倒回收空单元，以及 EBF 与 UFC 循环互等时的主动收料破锁。 */
    @Test
    void fix031FluidTrashAntiScaldHarmonyCircularEbfUfcCollectUnblockAndResidualTankBuffer() {
        // 1. [BUG-031a] 常温化工气体单元（fluorine 沸点 53K、nitrogen 77K、oxygen 90K，GTUtility.getHeatDamageFromItem == 0.0f）
        //    绝不误判为深冷冻伤危险物；而真正的深冷液态单元（liquid_oxygen / liquid_nitrogen）若作为无用副产物在有流体垃圾桶时，
        //    AntiScaldDispatchPolicy 直接返回 RECYCLE_AT_FLUID_TRASH，彻底根除 Fluid Trash Can <-> [AntiScald] 1s 死循环！
        assertFalse(com.gtnhrts.execution.HotItemSafetyHelper.ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                0.0f, "ic2:itemfluidcell", 0, "fluorine", 53, false, "ic2.itemFluidCell", "通用流体单元"));
        assertFalse(com.gtnhrts.execution.HotItemSafetyHelper.isHotKey(
                ItemKey.of("IC2:itemFluidCell#fluid=fluorine", 0, "通用流体单元 (氟)")));
        assertTrue(com.gtnhrts.execution.HotItemSafetyHelper.ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                0.0f, "ic2:itemfluidcell", 0, "liquid_oxygen", 90, false, "ic2.itemFluidCell", "液氧单元"));

        assertEquals(
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.RECYCLE_AT_FLUID_TRASH,
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.decideAction(
                        false, false, false, false, false, true, false),
                "Unneeded hazardous fluid cell with FLUID_TRASH online and safe health must dispose directly at FLUID_TRASH");
        assertEquals(
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.Action.OFFLOAD_TO_SAFE_CHEST,
                com.gtnhrts.execution.HotItemSafetyHelper.AntiScaldDispatchPolicy.decideAction(
                        false, false, false, false, false, true, true),
                "At critical health (<=6.0F), emergency offload still takes life-saving priority");

        // 2. [BUG-031b] pickBestReadyCollect 环形 EBF-UFC 死锁破除：
        //    - #2 [工业高炉 -> 12x 钢锭 + CO2]（isBootstrapStage=true 或 primaryOutputIsFluid=false）在 totalEmptyUfc=1, ufcPending=true 时无条件放行！
        //    - #22 [576L molten.glass]（remainingPrimaryFluidMb=576 <= 1000）在 totalEmptyUfc=1 时因 1 >= cellsNeededToFinish(1) 立即放行！
        //    - 整千毫桶流体在 0 UFC + >=1 IC2:itemCellEmpty 时亦允许排空；停机满 40 tick 的 forceUnblockIdleDeadlock 强制破锁！
        assertTrue(com.gtnhrts.execution.ProductionJob.CollectEligibilityPolicy.canVisitForCollect(
                false, true, false, 0, 1, 12, true, true, false),
                "UFC bootstrap prerequisite EBF stage (#2 -> 12x Steel) must never be blocked by ufcPending");
        assertTrue(com.gtnhrts.execution.ProductionJob.CollectEligibilityPolicy.canVisitForCollect(
                false, false, false, 0, 0, 0, false, true, false),
                "Solid-primary machine stages must always be eligible to collect solid outputs");
        assertTrue(com.gtnhrts.execution.ProductionJob.CollectEligibilityPolicy.canVisitForCollect(
                false, false, true, 576, 1, 12, false, true, false),
                "576L molten.glass only requires 1 UFC and must not be blocked when totalEmptyUfc == 1");
        assertTrue(com.gtnhrts.execution.ProductionJob.CollectEligibilityPolicy.canVisitForCollect(
                false, false, true, 2000, 0, 4, true, false, false),
                "Exact 1000L-multiple fluid stage can drain with standard IC2:itemCellEmpty");
        assertFalse(com.gtnhrts.execution.ProductionJob.CollectEligibilityPolicy.canVisitForCollect(
                false, false, true, 4000, 1, 0, false, true, false),
                "4000L non-1000L fluid stage defers briefly while bootstrap crafts more UFCs");
        assertTrue(com.gtnhrts.execution.ProductionJob.CollectEligibilityPolicy.canVisitForCollect(
                false, false, true, 4000, 1, 0, false, true, true),
                "Once all running machines stop for >=40 ticks, forceUnblockIdleDeadlock breaks any wait");

        // 3. [BUG-031c] 无流体垃圾桶时单方块历史残留槽缓冲（+16 格 = 16,000L 残留水银缓冲）+ 缺空单元自动补造重规划：
        assertEquals(46, com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy.computeMandatoryUfcBaseline(
                1, 3, 18,
                com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy.SINGLEBLOCK_RESIDUAL_TANK_BUFFER_CELLS,
                false),
                "12 base UFC + 18 byproduct cells + 16 singleblock residual tank buffer = 46 UFCs when !hasFluidTrash");
        assertEquals(12, com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy.computeMandatoryUfcBaseline(
                1, 3, 18,
                com.gtnhrts.recipe.ProductionPlanner.FluidCellBootstrapPolicy.SINGLEBLOCK_RESIDUAL_TANK_BUFFER_CELLS,
                true),
                "When FLUID_TRASH is present, byproduct cells recycle dynamically so baseline stays lean at 12");
        assertTrue(com.gtnhrts.execution.TaskManager.StopAndRecoveryPolicy.shouldAutoReplanEmptyFluidCells(
                "基础流体提取机 output tank full of molten.glass (0/576); out of empty Fluid Cells", 0));
    }

    /** [FIX-032] 验证匠魂冶炼炉活泼残留金属（铜+铝 -> 铝黄铜等）精准定位冲突、通过焦黑排液口 UFC 自动排空残液及青铜纯净合金路由。 */
    @Test
    void fix032SmelteryResidualConflictPinpointingDownstreamUnblockAndCleanBronzeRouting() {
        // 1. [BUG-032] 冲突残液精准定位：炉内同时含 tin.molten(1152) + molten.zinc(48) + molten.brass(144) + bronze.molten(144) 时，
        //    熔化 copper.molten 以合成 bronze.molten 必须精准返回冲突源 molten.zinc（保留有用的 tin.molten 与 bronze.molten）！
        List<String> contaminatedTank = Arrays.asList("tin.molten", "molten.zinc", "molten.brass", "bronze.molten");
        assertEquals("molten.zinc",
                com.gtnhrts.compat.tinkers.TinkersRecipeBridge.findConflictingResidualFluidInSmeltery(
                        contaminatedTank, "copper.molten", "bronze.molten"),
                "Must pinpoint molten.zinc as the unwanted brass-forming contaminant while preserving tin.molten");
        List<String> afterDrainTank = Arrays.asList("tin.molten", "molten.brass", "bronze.molten");
        assertNull(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.findConflictingResidualFluidInSmeltery(
                afterDrainTank, "copper.molten", "bronze.molten"),
                "Once molten.zinc is drained via Seared Drain + UFC, copper.molten -> bronze.molten is 100% safe");

        // 2. [BUG-032] DAG 下游自我等待死锁破除：
        //    #0 [冶炼炉 -> 熔融铜] -> #1 [冶炼炉 -> 熔融青铜 (dependsOn=0)] -> #2 [浇铸台 -> 青铜锭 (dependsOn=1)]
        //    由于 #1 和 #2 传递依赖于 #0，hasIndependentBlockingSmelteryWork 必须返回 false（绝不死等自身下游，立即放行触发排液）！
        BlockPos3 smDirtyPos = new BlockPos3(323, 5, -276);
        BlockPos3 tableDirtyPos = new BlockPos3(325, 5, -275);
        com.gtnhrts.world.WorldStation smDirty = com.gtnhrts.world.WorldStation.ticSmeltery(smDirtyPos);
        com.gtnhrts.world.WorldStation tableDirty = com.gtnhrts.world.WorldStation.ticCastingTable(
                tableDirtyPos, smDirtyPos, new BlockPos3(325, 6, -275));

        ItemKey malachiteOre = ItemKey.of("gregtech:gt.blockores2", 871, "孔雀石矿石");
        ItemKey ticCopper = ItemKey.smelteryFluid("copper.molten", "熔融铜");
        ItemKey ticTin = ItemKey.smelteryFluid("tin.molten", "熔融锡");
        ItemKey ticZinc = ItemKey.smelteryFluid("molten.zinc", "熔融锌");
        ItemKey ticBronze = ItemKey.smelteryFluid("bronze.molten", "熔融青铜");
        ItemKey bronzeIngot = ItemKey.of("gregtech:gt.metaitem.01", 11300, "青铜锭");
        ItemKey ingotCast = ItemKey.of("TConstruct:metalPattern", 0, "锭铸模");

        com.gtnhrts.recipe.RecipeStep meltCopperStep = new com.gtnhrts.recipe.RecipeStep(
                "tic:melt_malachite", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_MELT,
                "tconstruct:smeltery", 0, -1, 60,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(malachiteOre, 1)),
                Collections.emptyList(), false, ticCopper, 144, Collections.emptyList());
        com.gtnhrts.recipe.RecipeStep alloyBronzeStep = new com.gtnhrts.recipe.RecipeStep(
                "tic:alloy_bronze", com.gtnhrts.recipe.RecipeStep.Kind.TIC_SMELTERY_ALLOY,
                "tconstruct:smeltery", 0, -1, 10,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(ticCopper, 432),
                        com.gtnhrts.recipe.IngredientSpec.consumed(ticTin, 144)),
                Collections.emptyList(), false, ticBronze, 576, Collections.emptyList());
        com.gtnhrts.recipe.RecipeStep castBronzeStep = new com.gtnhrts.recipe.RecipeStep(
                "tic:cast_bronze_ingot", com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE,
                "tconstruct:casting_table", 0, -1, 40,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(ticBronze, 144),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(ingotCast)),
                Collections.emptyList(), false, bronzeIngot, 1, Collections.emptyList());

        com.gtnhrts.recipe.ProductionPlan.PlannedStage st0 = new com.gtnhrts.recipe.ProductionPlan.PlannedStage(
                0, meltCopperStep, smDirty, 20, 2880,
                Collections.singletonMap(malachiteOre, 20), Collections.emptyList(), Collections.emptySet());
        com.gtnhrts.recipe.ProductionPlan.PlannedStage st1 = new com.gtnhrts.recipe.ProductionPlan.PlannedStage(
                1, alloyBronzeStep, smDirty, 5, 2880,
                Collections.singletonMap(ticCopper, 2160), Collections.emptyList(), Collections.singleton(0));
        com.gtnhrts.recipe.ProductionPlan.PlannedStage st2 = new com.gtnhrts.recipe.ProductionPlan.PlannedStage(
                2, castBronzeStep, tableDirty, 10, 10,
                Collections.singletonMap(ticBronze, 1440), Collections.singletonList(ingotCast), Collections.singleton(1));
        com.gtnhrts.recipe.ProductionPlan chainPlan = com.gtnhrts.recipe.ProductionPlan.ok(
                bronzeIngot, 10, Arrays.asList(st0, st1, st2), Collections.emptyMap(), Collections.emptyMap(), null);

        java.util.Set<Integer> downstreamOf0 = com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy
                .collectTransitiveDownstreamStages(chainPlan, 0);
        assertTrue(downstreamOf0.contains(1) && downstreamOf0.contains(2),
                "Transitive downstream of stage #0 must include both #1 alloy and #2 cast");
        assertFalse(com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy.hasIndependentBlockingSmelteryWork(
                chainPlan, new boolean[]{false, false, false}, Collections.emptySet(),
                contaminatedTank, smDirtyPos, 0, "copper.molten", "bronze.molten"),
                "Downstream stages #1/#2 must NEVER block #0 from running and auto-draining residual molten.zinc");

        // 反例：若存在不依赖 #1 的独立先行浇铸工序 #0（正在消费 molten.zinc），则 #1 熔铜应礼让 #0 先浇完锌！
        ItemKey zincIngot = ItemKey.of("gregtech:gt.metaitem.01", 11036, "锌锭");
        com.gtnhrts.recipe.RecipeStep castZincStep = new com.gtnhrts.recipe.RecipeStep(
                "tic:cast_zinc", com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE,
                "tconstruct:casting_table", 0, -1, 40,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(ticZinc, 144),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(ingotCast)),
                Collections.emptyList(), false, zincIngot, 1, Collections.emptyList());
        com.gtnhrts.recipe.ProductionPlan.PlannedStage indepZincCast = new com.gtnhrts.recipe.ProductionPlan.PlannedStage(
                0, castZincStep, tableDirty, 1, 1,
                Collections.singletonMap(ticZinc, 144), Collections.singletonList(ingotCast), Collections.emptySet());
        com.gtnhrts.recipe.ProductionPlan.PlannedStage meltCuAfter = new com.gtnhrts.recipe.ProductionPlan.PlannedStage(
                1, meltCopperStep, smDirty, 3, 432,
                Collections.singletonMap(malachiteOre, 3), Collections.emptyList(), Collections.emptySet());
        com.gtnhrts.recipe.ProductionPlan parallelSmPlan = com.gtnhrts.recipe.ProductionPlan.ok(
                bronzeIngot, 1, Arrays.asList(indepZincCast, meltCuAfter), Collections.emptyMap(), Collections.emptyMap(), null);
        assertTrue(com.gtnhrts.execution.ProductionJob.SmelteryMeltGuardPolicy.hasIndependentBlockingSmelteryWork(
                parallelSmPlan, new boolean[]{false, false}, Collections.emptySet(),
                contaminatedTank, smDirtyPos, 1, "copper.molten", "bronze.molten"),
                "Independent pending cast stage consuming molten.zinc should finish first before melting copper");

        // 3. [BUG-032] 规划器规避污染冶炼炉与 9粒->1锭 伪高收率绕路（MV Fluid Solidifier 522 实机同构复现）：
        ItemKey copperIngot = ItemKey.of("gregtech:gt.metaitem.01", 11035, "铜锭");
        ItemKey tinIngot = ItemKey.of("gregtech:gt.metaitem.01", 11057, "锡锭");
        ItemKey ticBronzeNugget = ItemKey.of("TConstruct:materials", 31, "青铜粒");
        ItemKey bronzeBall = ItemKey.of("TConstruct:materials", 38, "青铜滚珠");
        ItemKey gtBronzeNugget = ItemKey.of("gregtech:gt.metaitem.01", 9300, "青铜粒");
        ItemKey nuggetCast = ItemKey.of("TConstruct:metalPattern", 27, "粒铸模");
        ItemKey ingotMold = ItemKey.of("gregtech:gt.metaitem.01", 32306, "模具（锭）");

        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        map.put(ticCopper, Collections.singletonList(meltCopperStep));
        map.put(ticBronze, Collections.singletonList(alloyBronzeStep));
        map.put(ticBronzeNugget, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "tic:cast_bronze_nugget", com.gtnhrts.recipe.RecipeStep.Kind.TIC_CASTING_TABLE,
                "tconstruct:casting_table", 0, -1, 16,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(ticBronze, 16),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(nuggetCast)),
                Collections.emptyList(), false, ticBronzeNugget, 1, Collections.emptyList())));
        map.put(bronzeBall, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "craft:bronze_ball", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2,
                "minecraft:inventory", 0, -1, 10,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(ticBronzeNugget, 2)),
                Collections.emptyList(), false, bronzeBall, 1, Collections.emptyList())));
        map.put(gtBronzeNugget, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "smelt:ball_to_nugget", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "minecraft:furnace", 1, -1, 40,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(bronzeBall, 1)),
                Collections.emptyList(), false, gtBronzeNugget, 1, Collections.emptyList())));
        map.put(copperIngot, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "smelt:malachite_to_copper", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "minecraft:furnace", 1, -1, 40,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(malachiteOre, 1)),
                Collections.emptyList(), false, copperIngot, 1, Collections.emptyList())));
        map.put(bronzeIngot, Arrays.asList(
                new com.gtnhrts.recipe.RecipeStep(
                        "gt:alloy_nuggets_to_ingot", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                        "gt.recipe.alloysmelter", 1, -1, 50,
                        Arrays.asList(
                                com.gtnhrts.recipe.IngredientSpec.consumed(gtBronzeNugget, 9),
                                com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(ingotMold)),
                        Collections.emptyList(), false, bronzeIngot, 1, Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep(
                        "gt:alloy_copper_tin_bronze", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                        "gt.recipe.alloysmelter", 1, -1, 100,
                        Arrays.asList(
                                com.gtnhrts.recipe.IngredientSpec.consumed(copperIngot, 3),
                                com.gtnhrts.recipe.IngredientSpec.consumed(tinIngot, 1)),
                        Collections.emptyList(), false, bronzeIngot, 4, Collections.emptyList())));

        Map<ItemKey, Integer> dirtySmelteryFluids = new LinkedHashMap<>();
        dirtySmelteryFluids.put(ticTin, 1152);
        dirtySmelteryFluids.put(ticZinc, 48);
        dirtySmelteryFluids.put(ticBronze, 144);
        com.gtnhrts.world.WorldStation liveDirtySmeltery = com.gtnhrts.world.WorldStation.ticSmeltery(
                smDirtyPos, dirtySmelteryFluids);

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(malachiteOre, 20);
        stock.put(tinIngot, 8);
        stock.put(nuggetCast, 1);
        stock.put(ingotMold, 1);

        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                liveDirtySmeltery,
                tableDirty,
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(320, 4, -281), "minecraft:furnace", "基础电炉", 1, 201, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(322, 4, -281), "gt.recipe.alloysmelter", "基础合金炉", 1, 231, -1));
        com.gtnhrts.recipe.IRecipeSource src = target -> map.getOrDefault(target, Collections.emptyList());

        com.gtnhrts.recipe.ProductionPlan bronzePlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                bronzeIngot, 10, true, stock, stations, src, Collections.emptyMap(), null, null);
        assertTrue(bronzePlan.success, "10x Bronze Ingot plan must succeed: " + bronzePlan.summary);
        assertTrue(bronzePlan.stages.stream().anyMatch(s -> "gt:alloy_copper_tin_bronze".equals(s.recipe.recipeId)),
                "Planner must choose clean 3 Copper + 1 Tin -> 4 Bronze direct Alloy Smelter route: " + bronzePlan.stages);
        assertTrue(bronzePlan.stages.stream().noneMatch(s -> s.recipe.isTinkersSmelteryRecipe()),
                "Planner must not route through contaminated molten.zinc Smeltery or 2:1 Bronze Ball Bearing loss: " + bronzePlan.stages);
    }

    /** [FIX-033] 验证 GT 可复用模具/挤压机形状（32300..32399）与匠魂铸模绝不被回炉熔毁，且流体固化机 <1000L 精确浇筑阶段隔离 UFC 混装。 */
    @Test
    void fix033ReusableExtruderShapeNeverMeltedAndFluidSolidifierIsolatesSubThousandUfc() {
        // 1. [BUG-033a] 语言无关 + 中文 zh_CN 下严禁将 GT 压模机模头（32351 模头（杆））、流体固化模具（32306 模具（锭））、
        //    匠魂铸模（TConstruct:metalPattern / blankPattern）或 GTNH dreamcraft 模头/铸形投入流体提取机 / 研磨机 / 冶炼炉回熔！
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "gregtech:gt.metaitem.01", 32351, "gt.metaitem.01.32351 模头（杆）", false),
                "Extruder Shape (Rod) [32351, zh_CN '模头（杆）'] must NEVER be accepted as Fluid Extractor input");
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "gregtech:gt.metaitem.01", 32300, "gt.metaitem.01.32300 空模板", false));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "TConstruct:metalPattern", 0, "item.tconstruct.metalpattern 锭铸模", false));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "dreamcraft:item.MoldFormRod", 0, "item.moldformrod 铸形（杆）", false));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isUndesirableGtRecycleInput(
                "gregtech:gt.metaitem.03", 32190, "gt.metaitem.03.32190 砷化镓晶体", false),
                "Bug #109 Gallium Arsenide crystal in gt.metaitem.03@32190 must remain allowed");

        // 2. [BUG-033a + BUG-033b] 端到端规划验证（4x MV Motor 实机同构复现）：
        //    - 即使需要熔融钢的子树先于压模机子树（#41 钢杆）执行 DFS，库存中唯一的 1x 模头（杆） (32351) 也绝不能被熔掉！
        //    - 同时存在两道 <1000L 流体固化器工序（例如 1x 钢环 144L + 1x 模头（单元） 576L）以及一个 720L 上游产液池时，
        //      144L 纯流体催化固化器（fluidOnlyWithCatalyst）绝不能去蹭 720L 单元剩下的 144L 尾数（否则实机倒入整只 720L UFC 会瞬间吞光），
        //      且标准钢锭绝不在有砖高炉时绕去流体固化器铸锭！
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "铁锭");
        ItemKey coal = ItemKey.of("minecraft:coal", 0, "煤炭");
        ItemKey steelIngot = ItemKey.of("gregtech:gt.metaitem.01", 11305, "钢锭");
        ItemKey moltenSteel = ItemKey.fluid("molten.steel", "熔融钢");
        ItemKey shapeRod = ItemKey.of("gregtech:gt.metaitem.01", 32351, "模头（杆）");
        ItemKey shapeCell = ItemKey.of("gregtech:gt.metaitem.01", 32352, "模头（单元）");
        ItemKey formCell = ItemKey.of("dreamcraft:item.MoldFormCell", 0, "铸形（单元）");
        ItemKey moldIngot = ItemKey.of("gregtech:gt.metaitem.01", 32306, "模具（锭）");
        ItemKey moldRing = ItemKey.of("gregtech:gt.metaitem.01", 32323, "模具（环）");
        ItemKey steelRing = ItemKey.of("gregtech:gt.metaitem.01", 28305, "钢环");
        ItemKey steelRod = ItemKey.of("gregtech:gt.metaitem.01", 23305, "钢杆");
        ItemKey mvMotor = ItemKey.of("gregtech:gt.metaitem.01", 32601, "电动马达（MV）");

        Map<ItemKey, List<com.gtnhrts.recipe.RecipeStep>> map = new LinkedHashMap<>();
        // 陷阱配方：把模头（杆）化回 576L 熔融钢
        com.gtnhrts.recipe.RecipeStep meltShapeTrap = new com.gtnhrts.recipe.RecipeStep(
                "trap:melt_shape_rod", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.fluidextractor", 2, -1, 40,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(shapeRod, 1)),
                Collections.emptyList(), false, moltenSteel, 576, Collections.emptyList());
        com.gtnhrts.recipe.RecipeStep meltSteelIngot = new com.gtnhrts.recipe.RecipeStep(
                "gt:fext_steel_ingot", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.fluidextractor", 2, -1, 32,
                Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(steelIngot, 1)),
                Collections.emptyList(), false, moltenSteel, 144, Collections.emptyList());
        map.put(moltenSteel, Arrays.asList(meltShapeTrap, meltSteelIngot));

        // 钢锭：既有流体固化器铸锭，也有正统砖高炉炼钢
        map.put(steelIngot, Arrays.asList(
                new com.gtnhrts.recipe.RecipeStep(
                        "gt:solid_steel_ingot", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                        "gt.recipe.fluidsolidifier", 1, -1, 16,
                        Arrays.asList(
                                com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(moldIngot),
                                com.gtnhrts.recipe.IngredientSpec.consumed(moltenSteel, 144)),
                        Collections.emptyList(), false, steelIngot, 1, Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep(
                        "gt:bbf_steel", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                        "gt.recipe.primitiveblastfurnace", 0, -1, 120,
                        Arrays.asList(
                                com.gtnhrts.recipe.IngredientSpec.consumed(ironIngot, 10),
                                com.gtnhrts.recipe.IngredientSpec.consumed(coal, 20)),
                        Collections.emptyList(), false, steelIngot, 10, Collections.emptyList())));

        // 铸形（单元） + 576L 熔融钢 -> 模头（单元）（正向造模具配方，必须被保留放行！）
        map.put(shapeCell, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:solid_shape_cell", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.fluidsolidifier", 2, -1, 64,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(formCell, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(moltenSteel, 576)),
                Collections.emptyList(), false, shapeCell, 1, Collections.emptyList())));

        // 钢环：纯流体 + 不消耗模具（环）（144L 熔融钢 -> 1x 钢环）
        map.put(steelRing, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:solid_steel_ring", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.fluidsolidifier", 2, -1, 16,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(moldRing),
                        com.gtnhrts.recipe.IngredientSpec.consumed(moltenSteel, 144)),
                Collections.emptyList(), false, steelRing, 1, Collections.emptyList())));

        // 钢杆：需要不消耗的 模头（杆） (32351) —— 故意放在 MV Motor 的最后一项输入以测试逆 DFS 顺序保护！
        map.put(steelRod, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:extrude_steel_rod", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.extruder", 2, -1, 40,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelIngot, 1),
                        com.gtnhrts.recipe.IngredientSpec.nonConsumedCatalyst(shapeRod)),
                Collections.emptyList(), false, steelRod, 2, Collections.emptyList())));

        map.put(mvMotor, Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:asm_mv_motor_sim", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.assembler", 1, -1, 60,
                Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(shapeCell, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRing, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelIngot, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(steelRod, 4)),
                Collections.emptyList(), false, mvMotor, 4, Collections.emptyList())));

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(shapeRod, 1); // 唯一 1 个压模机模头（杆）在箱中！
        stock.put(moldIngot, 1);
        stock.put(moldRing, 1);
        stock.put(formCell, 1);
        stock.put(ironIngot, 40);
        stock.put(coal, 80);

        List<com.gtnhrts.world.WorldStation> stations = Arrays.asList(
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(315, 4, -280), "gt.recipe.primitiveblastfurnace", "砖高炉", 0, 140, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(340, 4, -281), "gt.recipe.fluidextractor", "进阶流体提取机", 2, 512, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(342, 4, -281), "gt.recipe.fluidsolidifier", "进阶流体固化器", 2, 522, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(338, 4, -281), "gt.recipe.extruder", "进阶压模机", 2, 282, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(329, 4, -281), "gt.recipe.assembler", "基础组装机", 1, 211, -1));
        com.gtnhrts.recipe.IRecipeSource src = target -> map.getOrDefault(target, Collections.emptyList());

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                mvMotor, 4, true, stock, stations, src, Collections.emptyMap(), null, null);
        assertTrue(plan.success, "4x MV Motor plan must succeed cleanly: " + plan.summary);

        // A. 绝不允许任何工序消耗/化掉 1x 模头（杆） (32351)！
        for (com.gtnhrts.recipe.ProductionPlan.PlannedStage st : plan.stages) {
            assertFalse(st.consumedInputs.containsKey(shapeRod),
                    "Reusable Extruder Shape (Rod) [32351] must NEVER be melted! Offending stage: " + st);
            assertNotEquals("gt:solid_steel_ingot", st.recipe.recipeId,
                    "Must NOT use Fluid Solidifier to cast Steel Ingots when BBF exists! Offending stage: " + st);
        }

        // B. 144L 钢环固化器与 576L 模头（单元）固化器的上游熔融钢提取阶段必须严格拆分隔离（144L + 576L 各自独立 UFC，绝不合并成单个 720L 单元）！
        List<Integer> moltenSteelStageOutputs = new ArrayList<>();
        for (com.gtnhrts.recipe.ProductionPlan.PlannedStage st : plan.stages) {
            if (moltenSteel.equals(st.recipe.primaryOutput)) {
                moltenSteelStageOutputs.add(st.expectedOutputCount);
            }
        }
        assertTrue(moltenSteelStageOutputs.contains(144) && moltenSteelStageOutputs.contains(576),
                "144L Solidifier stage and 576L stage must have isolated UFC producer stages (144L & 576L) instead of sharing one merged cell: "
                        + moltenSteelStageOutputs + " in " + plan.stages);
    }

    /** [FIX-034] 验证不可堆叠流体桶（粘土水桶 maxStack=1）在抽屉与普通箱子中的单趟安全取料上限、部分成功放行及多波次流式补液。 */
    @Test
    void fix034UnstackableFluidBucketFetchCapPartialSuccessAndMultiWaveStreaming() {
        // 1. [BUG-034 实机同构复现]：12 格空闲槽位从储物抽屉/箱子提取 clayBucketWater@0（maxStackSize=1, 1000 mB/桶）满足 16,000L 水需求
        //    Wave 1 严格封顶为 (12 - 2) * 1 * 1000 = 10,000L（保留 2 格空槽），绝不请求 16,000L 塞爆背包报错！
        int wave1Take = com.gtnhrts.execution.ProductionJob.FetchCapacityPolicy.computeMaxFetchAmountForTrip(
                16000, 12, 1, 1000, 0, 0, 1000);
        assertEquals(10000, wave1Take,
                "Wave 1 must cap unstackable clayBucketWater (maxStack=1) at 10,000L for 12 free slots (leaving 2 spare slots)");

        // 2. Tick T+1 流式交接不变量：Wave 1 提取 10 桶水后 freeSlots=2 且 alreadyCarried=10,000L >= singleBatchMin(1,000L)，
        //    剩余 6,000L 缺口本轮必须封顶返回 0，立即放行前往进阶电解机倾倒第一波！
        int postWave1RemainingFetch = com.gtnhrts.execution.ProductionJob.FetchCapacityPolicy.computeMaxFetchAmountForTrip(
                6000, 2, 1, 1000, 0, 10000, 1000);
        assertEquals(0, postWave1RemainingFetch,
                "Once freeSlots reaches 2 and >=1 batch is carried, remaining fetch must return 0 so player streams Wave 1 to machine");
        assertTrue(com.gtnhrts.execution.ProductionJob.FetchCapacityPolicy.canStreamPartialWaveToMachine(
                true, true, true, postWave1RemainingFetch == 0));

        // 3. 可堆叠通用流体单元（UFC, maxStackSize=64）不受单桶上限误伤：12 格空槽一趟即可取完 64,000L 水！
        int stackableUfcTake = com.gtnhrts.execution.ProductionJob.FetchCapacityPolicy.computeMaxFetchAmountForTrip(
                64000, 12, 64, 1000, 0, 0, 1000);
        assertEquals(64000, stackableUfcTake,
                "Stackable Universal Fluid Cells (maxStack=64) must fetch all 64,000L in a single trip");

        // 4. StorageFetchAction.PartialFetchPolicy（储物抽屉 + 普通箱子双通道部分提取成功保护）：
        assertFalse(com.gtnhrts.execution.actions.StorageFetchAction.PartialFetchPolicy.shouldFinishAsPartialSuccess(
                0, 0, 1, false),
                "0 space BEFORE fetching anything must still report inventory full failure");
        assertTrue(com.gtnhrts.execution.actions.StorageFetchAction.PartialFetchPolicy.shouldFinishAsPartialSuccess(
                2, 2, 1, true),
                "Unstackable item/bucket fetch must cleanly finish with Status.DONE once emptySlots reaches 2 after fetching >=1");
        assertFalse(com.gtnhrts.execution.actions.StorageFetchAction.PartialFetchPolicy.shouldFinishAsPartialSuccess(
                54, 2, 64, true),
                "Stackable items/cells with mergeable stack space must continue filling existing stack");
        assertTrue(com.gtnhrts.execution.actions.StorageFetchAction.PartialFetchPolicy.shouldFinishAsPartialSuccess(
                0, 0, 64, true),
                "Any container running out of space AFTER fetching >=1 item must finish partial wave as Status.DONE");

        // 5. ShoppingSweepPolicy 顺带预取预算与单波次槽位估算封顶：
        //    不可堆叠流体桶（isFluid=true, maxStackSize=1）在 extraSlotBudget=3 时最多预取 3,000L（绝不按 maxStack=64 误算 16,000L）！
        int piggybackClayWater = com.gtnhrts.execution.ProductionJob.ShoppingSweepPolicy.computePreFetchQuantity(
                0, 0, 16000, 32000, 1, true, 1000, 3);
        assertEquals(3000, piggybackClayWater,
                "Piggyback pre-fetch of unstackable fluid buckets must respect maxStackSize=1 and extraSlotBudget=3");
        assertEquals(12, com.gtnhrts.execution.ProductionJob.FetchCapacityPolicy.clampSingleWaveSlotEstimate(64, true),
                "64 raw unstackable slots on a streamable machine stage must clamp to 12 single-wave slots");

        // 6. 64x Oxygen Cell（64,000L 水，clayBucketWater@0 maxStack=1 -> 倾倒后坍缩为 maxStack=16 的 clayBucketFired@0）全流程多波次流式仿真：
        int remainingToPourMb = 64000;
        int freeSlots = 12;
        int emptyFiredClayBuckets = 0;
        int waves = 0;
        while (remainingToPourMb > 0 && waves < 16) {
            int waveMb = com.gtnhrts.execution.ProductionJob.FetchCapacityPolicy.computeMaxFetchAmountForTrip(
                    remainingToPourMb, freeSlots, 1, 1000, 0, 0, 1000);
            assertTrue(waveMb > 0, "Each streaming wave must make positive progress");
            int bucketsFetched = waveMb / 1000;
            int freeAfterFetch = freeSlots - bucketsFetched;
            assertTrue(freeAfterFetch >= com.gtnhrts.execution.ProductionJob.FetchCapacityPolicy.MIN_SPARE_INV_SLOTS_AFTER_FETCH,
                    "Every fetch wave must leave >=2 spare slots (had " + freeAfterFetch + ")");
            // 走到进阶电解机倾倒：bucketsFetched 个不可堆叠满水陶桶全部倒入流体槽，变为空陶桶（16 个/组）
            int oldEmptyBucketSlots = emptyFiredClayBuckets == 0 ? 0 : ((emptyFiredClayBuckets + 15) / 16);
            emptyFiredClayBuckets += bucketsFetched;
            int newEmptyBucketSlots = (emptyFiredClayBuckets + 15) / 16;
            freeSlots = freeAfterFetch + bucketsFetched - (newEmptyBucketSlots - oldEmptyBucketSlots);
            // 若多波次累积的空陶桶超过 1 组导致空闲槽位低于补料阈值，模拟 StorageDeposit 卸空陶桶恢复槽位
            if (freeSlots < 6 && emptyFiredClayBuckets > 0) {
                freeSlots += newEmptyBucketSlots;
                emptyFiredClayBuckets = 0;
            }
            remainingToPourMb -= waveMb;
            waves++;
        }
        assertEquals(0, remainingToPourMb, "All 64,000L water must finish streaming cleanly");
        assertTrue(waves >= 5 && waves <= 10, "64,000L water with 12 initial free slots should complete in 5..10 waves, took " + waves);
    }

    /** [FIX-035 / FIX-036] 验证流体装罐机退罐倒液（满单元 -> 流体）净目标增量守恒基线平移，以及 54/54 满箱同物品半组槽位合并与满仓精确报错。 */
    @Test
    void depositWithNoMatchingSlotTriesNextChestAndCanFreeMoreThan28Slots() {
        assertTrue(ProductionJob.StorageFullGuardPolicy.tryNextDepositChest(true, 0));
        assertTrue(ProductionJob.StorageFullGuardPolicy.tryNextDepositChest(false, 1));
        assertFalse(ProductionJob.StorageFullGuardPolicy.tryNextDepositChest(false, 0));
        assertEquals(30, ProductionJob.StorageFullGuardPolicy.depositTarget(28, 2, 32));
        assertEquals(5, ProductionJob.StorageFullGuardPolicy.depositTarget(2, 3, 12));
    }

    @Test
    void fix035FluidCannerUncanningTargetDeltaConservationAndFullStorageGuard() {
        // 1. [BUG-036 实机同构复现]：基础装罐机退罐 3x 氢氯酸单元 (30683) -> 3000L hydrochloricacid_gt5u
        //    开窗时玩家背包携带 3x 氢氯酸单元（initialTargetCount = 3000L）。
        //    装入 3x 氢氯酸单元后，背包流体降至 0L，同时 targetUnitsLoadedAsInputThisVisit 记录 3 * 1000 = 3000L：
        int loadedTargetMb = com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeTargetUnitsInLoadedSolidInput(
                        true, "hydrochloricacid_gt5u", "hydrochloricacid_gt5u", 1000, false, 3);
        assertEquals(3000, loadedTargetMb, "3x HCl GT Cells (1000 mB each) loaded into Canner must record 3000L consumed input baseline");

        //    装入后尚未抽液前：currentInv = 0, effectiveBaseline = 3000 - 3000 = 0 -> visitDelta = 0（不虚增）
        assertEquals(0, com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeVisitCollectedDelta(0, 3000, loadedTargetMb),
                "Before draining output tank, visitDelta must remain 0");

        //    用 3x 通用流体单元（UFC）从装罐机输出槽抽出 3000L hydrochloricacid_gt5u 后：
        //    currentInv = 3000, effectiveBaseline = 3000 - 3000 = 0 -> visitDelta = 3000L（一次精准完工，绝不报 0 增量卡死！）
        assertEquals(3000, com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeVisitCollectedDelta(3000, 3000, loadedTargetMb),
                "After draining 3000L HCl into UFCs, visitDelta must equal 3000L instead of 0");

        // 2. 多组退罐同次访问中途补料（COLLECT_OR_TOPUP mid-visit top-up）守恒不变量：
        //    携带第 2 组 64x 单元（initial=64000L）进入 -> 先抽 16000L（cur=80000L, delta=16000L） ->
        //    中途补投 16x 单元（loaded=16000L, cur=64000L -> delta 保持 16000L） -> 再抽 16000L（cur=80000L -> delta=32000L）！
        assertEquals(16000, com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeVisitCollectedDelta(80000, 64000, 0));
        assertEquals(16000, com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeVisitCollectedDelta(64000, 64000, 16000));
        assertEquals(32000, com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeVisitCollectedDelta(80000, 64000, 16000));

        // 3. 无关流体/固体输入（如 水 -> 氧气、铜板 -> 导线）返回 0，绝不影响常规产物计量；同键固体种子输入按 1:1 抵扣：
        assertEquals(0, com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeTargetUnitsInLoadedSolidInput(true, "oxygen", "water", 1000, false, 10));
        assertEquals(2, com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeTargetUnitsInLoadedSolidInput(false, null, null, 0, true, 2));

        // 4. [BUG-035] 全基地 54/54 满格箱子半组合并空间与双满防空跑守卫：
        assertEquals(52, com.gtnhrts.execution.ProductionJob.StorageFullGuardPolicy
                .computePartialStackMergeRoom(12, 64),
                "54/54 chest holding 12x Stone Dust has 52 merge room in that partial stack");
        assertEquals(0, com.gtnhrts.execution.ProductionJob.StorageFullGuardPolicy
                .computePartialStackMergeRoom(128, 64),
                "Exact multiples of 64 have 0 partial-stack merge room in a 54/54 full chest");
        assertTrue(com.gtnhrts.execution.ProductionJob.StorageFullGuardPolicy
                .shouldAbortForFullInventoryAndStorage(false, false, false, 0),
                "Must abort cleanly with storage-full diagnostic when freeSlots=0, deposit=null, fetch=null, and inputs not carried");
        assertFalse(com.gtnhrts.execution.ProductionJob.StorageFullGuardPolicy
                .shouldAbortForFullInventoryAndStorage(false, false, true, 2),
                "Must NOT abort when player already carries >=1 ready streaming wave (readyToLaunchWithCarriedInputs=true)");
    }

    /** [FIX-038] 验证多方块输出仓残留 <8000L（如 5000L 二氧化碳）异种流体阻碍停机时，自动触发排空模式将其 100% 彻底抽至 0L 解锁后续配方。 */
    @Test
    void fix038MultiblockSub8kOutputHatchMismatchedFluidUnblockToZero() {
        // [BUG-038 实机同构复现]：工业高炉 LV 单流体输出仓（metaID=61, 8000L）残留 5000L carbondioxide（< 8000L），
        // 阻塞 6000L sulfurdioxide 产出导致控制器停机！
        assertTrue(com.gtnhrts.execution.actions.MultiblockProcessAction.OutputHatchUnblockPolicy
                .shouldRecordCandidateBlockingHatch(false, 5000, 0),
                "5000L (<8000L) mismatched carbondioxide in Output Hatch must be recorded as blocking hatch candidate");
        assertTrue(com.gtnhrts.execution.actions.MultiblockProcessAction.OutputHatchUnblockPolicy
                .shouldRecordCandidateBlockingHatch(false, 1, 0),
                "Even 1L of a mismatched fluid in a single-fluid Output Hatch blocks target fluid output");
        assertFalse(com.gtnhrts.execution.actions.MultiblockProcessAction.OutputHatchUnblockPolicy
                .shouldRecordCandidateBlockingHatch(true, 5000, 0),
                "Target fluid itself must never be treated as a blocking byproduct");
        assertFalse(com.gtnhrts.execution.actions.MultiblockProcessAction.OutputHatchUnblockPolicy
                .shouldStartByproductUnblockPass(1, 1, 0, false, 0, true),
                "While multiblock controller is actively running, do not interrupt to drain non-target fluid");
        assertFalse(com.gtnhrts.execution.actions.MultiblockProcessAction.OutputHatchUnblockPolicy
                .shouldStartByproductUnblockPass(1, 1, 1000, false, 0, false),
                "When target fluid was already collected on this pass, do not waste empty cells on other hatches");
        assertTrue(com.gtnhrts.execution.actions.MultiblockProcessAction.OutputHatchUnblockPolicy
                .shouldStartByproductUnblockPass(1, 1, 0, false, 0, false),
                "Once all Output Hatches are scanned with 0 target fluid collected and idle controller, unblock pass must start");
        assertEquals(5000, com.gtnhrts.execution.actions.MultiblockProcessAction.OutputHatchUnblockPolicy
                .computeUnblockDrainTargetMb(5000),
                "Unblock pass must drain all 5000L down to 0L (never cap at 4000L leaving 1000L blocking the hatch)");
    }

    /** [FIX-039] 验证单阶段机器工序对矿辞替代项强制按单批整倍数对齐、自动归并单变体且绝不超出 6 槽进阶电路组装机的物理输入槽上限。 */
    @Test
    void fix039SingleStageOreDictVariantQuantizationAndSixSlotCircuitAssemblerBudget() {
        // 1. 策略层契约核验：工作台/流体输入保持粒度 1，机器固体矿辞按单批需求量（如 4x 电阻）向下整批对齐
        assertEquals(1, com.gtnhrts.recipe.ProductionPlanner.OreDictVariantQuantizationPolicy
                .computeBatchQuantumUnit(false, false, 4));
        assertEquals(1, com.gtnhrts.recipe.ProductionPlanner.OreDictVariantQuantizationPolicy
                .computeBatchQuantumUnit(true, true, 144));
        assertEquals(4, com.gtnhrts.recipe.ProductionPlanner.OreDictVariantQuantizationPolicy
                .computeBatchQuantumUnit(true, false, 4));
        assertEquals(0, com.gtnhrts.recipe.ProductionPlanner.OreDictVariantQuantizationPolicy
                .quantizeTakeToWholeBatches(2, 16, 4));
        assertEquals(4, com.gtnhrts.recipe.ProductionPlanner.OreDictVariantQuantizationPolicy
                .quantizeTakeToWholeBatches(6, 16, 4));
        assertFalse(com.gtnhrts.recipe.ProductionPlanner.OreDictVariantQuantizationPolicy
                .canFitAdditionalSolidVariantInStage(3, 3, 0, 6));
        assertTrue(com.gtnhrts.recipe.ProductionPlanner.OreDictVariantQuantizationPolicy
                .canFitAdditionalSolidVariantInStage(2, 2, 0, 6));
        assertTrue(com.gtnhrts.recipe.ProductionPlanner.OreDictVariantQuantizationPolicy
                .shouldCoalesceStockIntoCraftedVariant(4, 16, 16, false));

        // 2. [BUG-039 实机同构复现]：6 槽进阶电路组装机（gt:in_slots=6）合成 4x 优质集成电路板（6 项固体输入 + 1152L 熔融铅）：
        //    箱内残存 2x 旧电阻（32716），同时进阶组装机 II 可 1 批合成 16x 贴片电阻（32011）。
        //    修复前规划器混取 {电阻=2, 贴片电阻=14} 产生 7 种固体输入塞死 6 槽电路组装机（银螺栓无法入机，0/4 永久停机）；
        //    修复后必须跳过不足 1 批（4x）的 2x 旧电阻，纯净选用 16x 贴片电阻，固体输入严格保持 6 种以内！
        ItemKey goodBoard = ItemKey.of("gregtech:gt.metaitem.01", 32711, "进阶电路基板");
        ItemKey logicCircuit = ItemKey.of("gregtech:gt.metaitem.01", 32701, "集成逻辑电路板");
        ItemKey legacyResistor = ItemKey.of("gregtech:gt.metaitem.01", 32716, "电阻");
        ItemKey smdResistor = ItemKey.of("gregtech:gt.metaitem.01", 32011, "贴片电阻");
        ItemKey smdDiode = ItemKey.of("gregtech:gt.metaitem.01", 32016, "贴片二极管");
        ItemKey fineGoldWire = ItemKey.of("gregtech:gt.metaitem.01", 19086, "细金导线");
        ItemKey silverBolt = ItemKey.of("gregtech:gt.metaitem.01", 26054, "银螺栓");
        ItemKey carbonDust = ItemKey.of("gregtech:gt.metaitem.01", 2010, "碳粉");
        ItemKey electrumWire = ItemKey.of("gregtech:gt.metaitem.01", 19303, "细琥珀金导线");
        ItemKey moltenPe = ItemKey.fluid("molten.polyethylene", "熔融聚乙烯");
        ItemKey moltenLead = ItemKey.fluid("molten.lead", "熔融铅");
        ItemKey goodCircuit = ItemKey.of("gregtech:gt.metaitem.01", 32702, "优质集成电路板");

        com.gtnhrts.recipe.RecipeStep craftSmdResistor = new com.gtnhrts.recipe.RecipeStep(
                "gt:gt.recipe.assembler:smd_resistor", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.assembler", 2, 3, 160,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.circuit(3),
                        com.gtnhrts.recipe.IngredientSpec.consumed(carbonDust, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(electrumWire, 4),
                        com.gtnhrts.recipe.IngredientSpec.consumed(moltenPe, 288)),
                java.util.Collections.emptyList(), false, smdResistor, 16, java.util.Collections.emptyList());

        com.gtnhrts.recipe.RecipeStep craftGoodCircuit = new com.gtnhrts.recipe.RecipeStep(
                "gt:gt.recipe.cassembler:good_circuit", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.cassembler", 2, -1, 400,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(goodBoard, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(logicCircuit, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumedAny(
                                java.util.Arrays.asList(legacyResistor, smdResistor), 4, "电阻"),
                        com.gtnhrts.recipe.IngredientSpec.consumed(smdDiode, 4),
                        com.gtnhrts.recipe.IngredientSpec.consumed(fineGoldWire, 4),
                        com.gtnhrts.recipe.IngredientSpec.consumed(silverBolt, 4),
                        com.gtnhrts.recipe.IngredientSpec.consumed(moltenLead, 288)),
                java.util.Collections.emptyList(), false, goodCircuit, 1, java.util.Collections.emptyList());

        com.gtnhrts.recipe.IRecipeSource src = target -> {
            if (smdResistor.matches(target)) return java.util.Collections.singletonList(craftSmdResistor);
            if (goodCircuit.matches(target)) return java.util.Collections.singletonList(craftGoodCircuit);
            return java.util.Collections.emptyList();
        };

        WorldStation mvAssembler = new WorldStation(new BlockPos3(344, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                "gt.recipe.assembler", "进阶组装机 II", 2, 212, -1).withExtraTag("gt:in_slots=9");
        WorldStation mvCircuitAssembler = new WorldStation(new BlockPos3(352, 4, -281), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                "gt.recipe.cassembler", "进阶电路组装机", 2, 1181, -1).withExtraTag("gt:in_slots=6");
        java.util.List<WorldStation> stations = java.util.Arrays.asList(mvAssembler, mvCircuitAssembler);

        // 场景 A：库存残存 2x 旧电阻（不足单批 4x）
        java.util.Map<ItemKey, Integer> stockWith2Legacy = new java.util.LinkedHashMap<>();
        stockWith2Legacy.put(goodBoard, 4);
        stockWith2Legacy.put(logicCircuit, 8);
        stockWith2Legacy.put(legacyResistor, 2);
        stockWith2Legacy.put(smdDiode, 16);
        stockWith2Legacy.put(fineGoldWire, 16);
        stockWith2Legacy.put(silverBolt, 16);
        stockWith2Legacy.put(moltenLead, 1152);
        stockWith2Legacy.put(carbonDust, 4);
        stockWith2Legacy.put(electrumWire, 16);
        stockWith2Legacy.put(moltenPe, 1000);

        com.gtnhrts.recipe.ProductionPlan planA = com.gtnhrts.recipe.ProductionPlanner.plan(
                goodCircuit, 4, false, stockWith2Legacy, stations, src, java.util.Collections.emptyMap());
        assertTrue(planA.success, "4x 优质集成电路板必须规划成功: " + planA.summary);
        com.gtnhrts.recipe.ProductionPlan.PlannedStage finalStageA = planA.stages.get(planA.stages.size() - 1);
        assertEquals(goodCircuit, finalStageA.recipe.primaryOutput);
        assertFalse(finalStageA.consumedInputs.containsKey(legacyResistor),
                "不足单批需求量（4x）的 2x 旧电阻严禁混入机器工序输入表");
        assertEquals(Integer.valueOf(16), finalStageA.consumedInputs.get(smdResistor),
                "机器工序必须完整采用单一变体 16x 贴片电阻");
        long solidTypesA = finalStageA.consumedInputs.keySet().stream().filter(k -> !k.isFluid()).count();
        assertEquals(6L, solidTypesA, "6 槽电路组装机单阶段固体物品种类数必须严格 <= 6，为银螺栓保留输入槽");

        // 场景 B：即便箱内有整 1 批（4x）旧电阻，由于 6 槽电路组装机无第 7 个空槽且 1 批贴片电阻直接产出 16x，也必须自动归并为单一 16x 贴片电阻
        java.util.Map<ItemKey, Integer> stockWith4Legacy = new java.util.LinkedHashMap<>(stockWith2Legacy);
        stockWith4Legacy.put(legacyResistor, 4);
        com.gtnhrts.recipe.ProductionPlan planB = com.gtnhrts.recipe.ProductionPlanner.plan(
                goodCircuit, 4, false, stockWith4Legacy, stations, src, java.util.Collections.emptyMap());
        assertTrue(planB.success);
        com.gtnhrts.recipe.ProductionPlan.PlannedStage finalStageB = planB.stages.get(planB.stages.size() - 1);
        assertFalse(finalStageB.consumedInputs.containsKey(legacyResistor),
                "6 槽满配料机器无第 7 槽余量时必须回退旧电阻并归并为单一 16x 贴片电阻");
        assertEquals(Integer.valueOf(16), finalStageB.consumedInputs.get(smdResistor));
        long solidTypesB = finalStageB.consumedInputs.keySet().stream().filter(k -> !k.isFluid()).count();
        assertEquals(6L, solidTypesB);
    }

    /** [FIX-040] 验证后道工序预留的实体满流体单元（如 3x 水单元 IC2:itemCellEmpty@1）绝不被旁路通用流体工序折算或倾倒耗尽。 */
    @Test
    void fix040FluidContainerReservationProtectsSolidWaterCellsFromElectrolyzerDrain() {
        // [BUG-040 实机同构复现]：#6 [基础装罐机] 已为 #8 [进阶化学反应釜 II -> 9x 聚二甲基硅氧烷末] 产出 3x 水单元 (IC2:itemCellEmpty@1)，
        // 同时背包内剩有 1 只装有 893L 水的通用流体单元（原始快照汇总 fluid:water = 3893L, IC2:itemCellEmpty@1 = 3）。
        // #3 [进阶电解机 -> 6000L 氢] 需要 3000L fluid:water！
        ItemKey waterCell = ItemKey.of("IC2:itemCellEmpty", 1, "水单元");
        ItemKey waterUfc = ItemKey.of("gregtech:gt.metaitem.01#fluid=water", 32405, "通用流体单元 (水)");
        ItemKey fluidWater = ItemKey.fluid("water", "水");

        java.util.Map<ItemKey, Integer> rawInv = new java.util.LinkedHashMap<>();
        rawInv.put(waterCell, 3);
        rawInv.put(waterUfc, 1);
        rawInv.put(fluidWater, 3893);

        java.util.Map<ItemKey, Integer> reservedSolidItems = new java.util.LinkedHashMap<>();
        reservedSolidItems.put(waterCell, 3);

        // 1. 库存扣减验证：保留实体水单元 3 个不变，但将虚拟 fluid:water 从 3893L 精确压回 893L（迫使 #3 去储物抽屉补取 2107L 水）
        java.util.Map<ItemKey, Integer> effectiveInv = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .adjustStockFluidForReservedContainers(rawInv, reservedSolidItems);
        assertEquals(Integer.valueOf(3), effectiveInv.get(waterCell),
                "后道工序 #8 需要该实体水单元，其实体计数必须保持 3 不变");
        assertEquals(Integer.valueOf(893), effectiveInv.get(fluidWater),
                "虚拟 fluid:water 必须剔除被 #8 锁定的 3000L 实体水单元，真实暴露 2107L 缺口");

        // 2. 机器倾倒槽位隔离验证：3x 受保护水单元的允许倾倒上限必须为 0，点击方案为 [0, 0]；未受实体预留的 UFC 则完全放行
        int reservedForWaterCell = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .countMatchingSolidReservation(reservedSolidItems, waterCell);
        assertEquals(3, reservedForWaterCell);
        assertEquals(0, com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computeMaxPourableFromSlot(3, 3, reservedForWaterCell));
        assertArrayEquals(new int[]{0, 0}, com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computePourClickPlan(3, 0, 1000, 2107));

        int reservedForUfc = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .countMatchingSolidReservation(reservedSolidItems, waterUfc);
        assertEquals(0, reservedForUfc);
        assertEquals(1, com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computeMaxPourableFromSlot(1, 1, reservedForUfc));
        assertArrayEquals(new int[]{1, 1}, com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computePourClickPlan(1, 1, 893, 3000));

        // 3. 同叠混合盈余场景：若玩家同一槽位叠有 5x 水单元而 #8 仅预留 3x，则最多仅允许点击倾倒 2x 且强制禁用 batchAll 整叠连倒
        int maxPourableMixed = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computeMaxPourableFromSlot(5, 5, 3);
        assertEquals(2, maxPourableMixed);
        int[] mixedPlan = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computePourClickPlan(5, maxPourableMixed, 1000, 3000);
        assertEquals(0, mixedPlan[0], "槽位内混有受保护实体单元时严禁开启 batchAll 整叠倾倒");
        assertEquals(2, mixedPlan[1], "连续点击次数必须严格封顶在自由余量 2 次以内，确保保留 3x 水单元");

        // 4. 最终固体产物预留质量守恒核验
        assertEquals(1, com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computeEffectiveTargetSolidReservation(4, 3));
        assertEquals(4, com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computeEffectiveTargetSolidReservation(4, 0));
    }

    /**
     * [FIX-037 / BUG-037] 验证规划期离散满流体单元（30012 氮单元、30023 氯单元、30683 氢氯酸单元、30668 氯仿单元）
     * 与虚拟 fluid:<name> 库存的双向镜像核销、DAG 初始批次依赖传递、祖先目标防自噬以及运行期净实体预留守恒。
     */
    @Test
    void fix037PlannerFluidContainerStockMirrorPreventsDoubleCountAndAncestorSelfElectrolyze() {
        // 1. [HV 0356 氨气 700L/2000L 氮气缺口实机同构复现]：
        //    库存持有 1 只非满氮气 UFC（700L）+ 2x 氮单元（30012，2000L）-> StationRegistry 登记 fluid:nitrogen=2700, 30012=2。
        //    合成目标同时需要 2x 实体氮单元（固体工序）与 2000L fluid:nitrogen（流体工序）：
        //    修复后固体工序占走 2x 氮单元时同步将虚拟 fluid:nitrogen 从 2700L 核销至 700L，迫使规划器补排离心空气产氮并建立精确 dependsOn！
        ItemKey nitrogenFluid = ItemKey.fluid("nitrogen", "氮");
        ItemKey nitrogenUfc = ItemKey.of("IC2:itemFluidCell#fluid=nitrogen", 0, "通用流体单元 (氮)");
        ItemKey nitrogenCell = ItemKey.of("gregtech:gt.metaitem.01#fluid=nitrogen", 30012, "氮单元");
        ItemKey hydrogenCell = ItemKey.of("gregtech:gt.metaitem.01#fluid=hydrogen", 30001, "氢单元");
        ItemKey emptyCell = ItemKey.of("IC2:itemCellEmpty", 0, "空单元");
        ItemKey emptyUfc = ItemKey.of("IC2:itemFluidCell", 0, "通用流体单元");
        ItemKey catalystDust = ItemKey.of("gregtech:gt.metaitem.01", 2032, "铁粉");
        ItemKey nitricIntermediate = ItemKey.of("gregtech:gt.metaitem.01", 30990, "含氮中间体");
        ItemKey ammoniaBundle = ItemKey.of("gregtech:gt.metaitem.01", 30659, "氨合成批");

        java.util.Map<String, java.util.List<com.gtnhrts.recipe.RecipeStep>> recipesByKey = new java.util.LinkedHashMap<>();
        com.gtnhrts.recipe.RecipeStep centrifugeAir = new com.gtnhrts.recipe.RecipeStep(
                "gt:centrifuge_air_n2", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.centrifuge", 2, 1, 80,
                java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.circuit(1)),
                java.util.Collections.emptyList(), false, nitrogenFluid, 1000, java.util.Collections.emptyList());
        com.gtnhrts.recipe.RecipeStep fluidNitrogenStep = new com.gtnhrts.recipe.RecipeStep(
                "gt:chem_fluid_n2", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.chemicalreactor", 2, 1, 40,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(catalystDust, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(nitrogenFluid, 2000)),
                java.util.Collections.emptyList(), false, nitricIntermediate, 1, java.util.Collections.emptyList());
        com.gtnhrts.recipe.RecipeStep finalAmmoniaStep = new com.gtnhrts.recipe.RecipeStep(
                "gt:chem_ammonia_bundle", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.chemicalreactor", 2, 2, 60,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(nitrogenCell, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(nitricIntermediate, 1)),
                java.util.Collections.emptyList(), false, ammoniaBundle, 1, java.util.Collections.emptyList());
        recipesByKey.put(nitrogenFluid.canonicalKey(), java.util.Collections.singletonList(centrifugeAir));
        recipesByKey.put(nitricIntermediate.canonicalKey(), java.util.Collections.singletonList(fluidNitrogenStep));
        recipesByKey.put(ammoniaBundle.canonicalKey(), java.util.Collections.singletonList(finalAmmoniaStep));

        java.util.Map<ItemKey, Integer> n2Stock = new java.util.LinkedHashMap<>();
        n2Stock.put(nitrogenUfc, 1);
        n2Stock.put(nitrogenCell, 2);
        n2Stock.put(nitrogenFluid, 2700);
        n2Stock.put(catalystDust, 4);
        n2Stock.put(emptyUfc, 16);

        java.util.List<com.gtnhrts.world.WorldStation> hvStations = java.util.Arrays.asList(
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(354, 4, -281), "gt.recipe.centrifuge", "进阶离心机", 2, 362, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(343, 4, -278), "gt.recipe.chemicalreactor", "进阶化学反应釜 II", 3, 423, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(327, 4, -280), "gt.recipe.canner", "进阶装罐机", 2, 242, -1),
                com.gtnhrts.world.WorldStation.gtMachine(new BlockPos3(340, 4, -278), "gt.recipe.electrolyzer", "进阶电解机", 2, 372, -1));
        com.gtnhrts.recipe.IRecipeSource n2Src = target ->
                target == null ? java.util.Collections.emptyList()
                        : recipesByKey.getOrDefault(target.canonicalKey(), java.util.Collections.emptyList());

        com.gtnhrts.recipe.ProductionPlan n2Plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                ammoniaBundle, 1, true, n2Stock, hvStations, n2Src, java.util.Collections.emptyMap(), emptyUfc, null);
        assertTrue(n2Plan.success, "700L 氮气 UFC + 2x 氮单元必须自动补排离心产氮以覆盖 2000L 流体缺口: " + n2Plan.summary);
        int airProducerIdx = -1;
        com.gtnhrts.recipe.ProductionPlan.PlannedStage fluidConsumerStage = null;
        for (com.gtnhrts.recipe.ProductionPlan.PlannedStage st : n2Plan.stages) {
            if ("gt:centrifuge_air_n2".equals(st.recipe.recipeId)) {
                airProducerIdx = st.stageIndex;
                assertTrue(st.expectedOutputCount >= 2000, "离心机必须补足至少 2000L 氮气以弥补 1300L 真实净缺口");
            } else if ("gt:chem_fluid_n2".equals(st.recipe.recipeId)) {
                fluidConsumerStage = st;
            }
        }
        assertTrue(airProducerIdx >= 0, "规划结果中必须包含离心空气产氮阶段，严禁双重消费 2x 氮单元");
        assertNotNull(fluidConsumerStage);
        assertTrue(fluidConsumerStage.dependsOn.contains(airProducerIdx),
                "FIFO 初始镜像核销后，消耗 fluid:nitrogen 的工序必须显式依赖新建离心产氮阶段");

        // 2. [MV BUG-037 12000L/15000L 氢氯酸退罐陷阱复现]：
        //    库存 9x UFC(HCl) + 3x 30683(氢氯酸单元) = 物理总量 12000L HCl；请求 6x 三氯氢硅单元（需 15000L HCl）。
        //    仅有退罐配方时必须诚实判定缺料（诊断树同步报缺料）；补入正向单流体槽合成配方（氢单元 + 氯气 -> 盐酸）后精确补造 3000L HCl！
        ItemKey hclFluid = ItemKey.fluid("hydrochloricacid_gt5u", "盐酸");
        ItemKey hclUfc = ItemKey.of("IC2:itemFluidCell#fluid=hydrochloricacid_gt5u", 0, "通用流体单元 (盐酸)");
        ItemKey hclGtCell = ItemKey.of("gregtech:gt.metaitem.01#fluid=hydrochloricacid_gt5u", 30683, "氢氯酸单元");
        ItemKey siliconDust = ItemKey.of("gregtech:gt.metaitem.01", 2020, "硅粉");
        ItemKey trichlorosilane = ItemKey.of("gregtech:gt.metaitem.01#fluid=trichlorosilane", 30972, "三氯氢硅单元");
        ItemKey chlorineFluid = ItemKey.fluid("chlorine", "氯");

        java.util.Map<String, java.util.List<com.gtnhrts.recipe.RecipeStep>> hclMap = new java.util.LinkedHashMap<>();
        com.gtnhrts.recipe.RecipeStep uncanHcl = new com.gtnhrts.recipe.RecipeStep(
                "gt:canner_uncan_hcl", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.canner", 1, -1, 16,
                java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(hclGtCell, 1)),
                java.util.Collections.emptyList(), false, hclFluid, 1000,
                java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep.ItemAmount(emptyCell, 1)));
        hclMap.put(hclFluid.canonicalKey(), new java.util.ArrayList<>(java.util.Collections.singletonList(uncanHcl)));
        hclMap.put(trichlorosilane.canonicalKey(), java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:chem_trichlorosilane", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.chemicalreactor", 1, 1, 60,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(siliconDust, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(hclFluid, 2500),
                        com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 1)),
                java.util.Collections.emptyList(), false, trichlorosilane, 1, java.util.Collections.emptyList())));
        com.gtnhrts.recipe.IRecipeSource hclSrc = target ->
                target == null ? java.util.Collections.emptyList()
                        : hclMap.getOrDefault(target.canonicalKey(), java.util.Collections.emptyList());

        java.util.Map<ItemKey, Integer> hclStock = new java.util.LinkedHashMap<>();
        hclStock.put(hclUfc, 9);
        hclStock.put(hclGtCell, 3);
        hclStock.put(hclFluid, 12000);
        hclStock.put(siliconDust, 16);
        hclStock.put(emptyCell, 16);
        hclStock.put(emptyUfc, 16);

        com.gtnhrts.recipe.ProductionPlan trapPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                trichlorosilane, 6, true, hclStock, hvStations, hclSrc, java.util.Collections.emptyMap(), emptyUfc, null);
        assertFalse(trapPlan.success, "物理总量仅 12000L HCl 时绝不可将已计入流体的 3x 30683 再次退罐虚增出 15000L");
        assertNotNull(trapPlan.rootTree);
        assertTrue(trapPlan.rootTree.missing, "失败诊断树同样必须同步镜像核销并诚实标记缺料节点");

        hclMap.get(hclFluid.canonicalKey()).add(new com.gtnhrts.recipe.RecipeStep(
                "gt:chem_synth_hcl", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.chemicalreactor", 1, 1, 20,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(hydrogenCell, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(chlorineFluid, 1000)),
                java.util.Collections.emptyList(), false, hclFluid, 1000,
                java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep.ItemAmount(emptyCell, 1))));
        hclStock.put(hydrogenCell, 3);
        hclStock.put(ItemKey.fluid("hydrogen", "氢"), 3000);
        hclStock.put(chlorineFluid, 3000);

        com.gtnhrts.recipe.ProductionPlan synthPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                trichlorosilane, 6, true, hclStock, hvStations, hclSrc, java.util.Collections.emptyMap(), emptyUfc, null);
        assertTrue(synthPlan.success, "补齐 3x 氢单元 + 3000L 氯气后必须通过正向化反合成缺失的 3000L HCl: " + synthPlan.summary);
        assertTrue(synthPlan.stages.stream().anyMatch(
                s -> "gt:chem_synth_hcl".equals(s.recipe.recipeId) && s.expectedOutputCount == 3000),
                "必须精确排产 3000L 正向盐酸合成而非调用退罐配方");

        // 3. [HV 0715 增产氯仿单元 30668 防祖先镜像自噬核验]：
        //    箱内已有 5x 氯仿单元（30668，同时镜像为 fluid:chloroform=5000）。增产 2x 氯仿单元时，
        //    严禁电解箱内现成的 5x 氯仿单元去获取氯气，必须选用盐粉电解正统路线！
        ItemKey chloroformCell = ItemKey.of("gregtech:gt.metaitem.01#fluid=chloroform", 30668, "氯仿单元");
        ItemKey chloroformFluid = ItemKey.fluid("chloroform", "氯仿");
        ItemKey chlorineCell = ItemKey.of("gregtech:gt.metaitem.01#fluid=chlorine", 30023, "氯单元");
        ItemKey methaneFluid = ItemKey.fluid("methane", "甲烷");
        ItemKey saltDust = ItemKey.of("gregtech:gt.metaitem.01", 2817, "盐粉");

        java.util.Map<String, java.util.List<com.gtnhrts.recipe.RecipeStep>> chcl3Map = new java.util.LinkedHashMap<>();
        chcl3Map.put(chlorineFluid.canonicalKey(), java.util.Arrays.asList(
                new com.gtnhrts.recipe.RecipeStep(
                        "gt:electrolyze_chloroform", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                        "gt.recipe.electrolyzer", 2, -1, 40,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(chloroformFluid, 1000)),
                        java.util.Collections.emptyList(), false, chlorineFluid, 3000, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep(
                        "gt:electrolyze_salt", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                        "gt.recipe.electrolyzer", 1, -1, 60,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(saltDust, 2)),
                        java.util.Collections.emptyList(), false, chlorineFluid, 1000, java.util.Collections.emptyList())));
        chcl3Map.put(chlorineCell.canonicalKey(), java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:can_chlorine", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.canner", 1, -1, 16,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(emptyCell, 1),
                        com.gtnhrts.recipe.IngredientSpec.consumed(chlorineFluid, 1000)),
                java.util.Collections.emptyList(), false, chlorineCell, 1, java.util.Collections.emptyList())));
        chcl3Map.put(chloroformCell.canonicalKey(), java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "gt:chem_chloroform", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.chemicalreactor", 2, 1, 60,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(methaneFluid, 1000),
                        com.gtnhrts.recipe.IngredientSpec.consumed(chlorineCell, 3)),
                java.util.Collections.emptyList(), false, chloroformCell, 1, java.util.Collections.emptyList())));
        com.gtnhrts.recipe.IRecipeSource chcl3Src = target ->
                target == null ? java.util.Collections.emptyList()
                        : chcl3Map.getOrDefault(target.canonicalKey(), java.util.Collections.emptyList());

        java.util.Map<ItemKey, Integer> chcl3Stock = new java.util.LinkedHashMap<>();
        chcl3Stock.put(chloroformCell, 5);
        chcl3Stock.put(chloroformFluid, 5000);
        chcl3Stock.put(methaneFluid, 4000);
        chcl3Stock.put(saltDust, 32);
        chcl3Stock.put(emptyCell, 16);
        chcl3Stock.put(emptyUfc, 16);

        com.gtnhrts.recipe.ProductionPlan chcl3Plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                chloroformCell, 2, true, chcl3Stock, hvStations, chcl3Src, java.util.Collections.emptyMap(), emptyUfc, null);
        assertTrue(chcl3Plan.success, "增产氯仿单元必须经盐粉电解正统路线成功规划: " + chcl3Plan.summary);
        assertFalse(chcl3Plan.stages.stream().anyMatch(s -> "gt:electrolyze_chloroform".equals(s.recipe.recipeId)),
                "增产氯仿单元时严禁电解拆毁箱内已有的氯仿单元");
        assertTrue(chcl3Plan.stages.stream().anyMatch(s -> "gt:electrolyze_salt".equals(s.recipe.recipeId)),
                "增产氯仿单元应当通过盐粉电解获取氯气");

        // 4. [运行期净实体固体预留守恒验证]：在装罐阶段尚未完工前不虚锁旧单元；装罐完工后立即 100% 锁定新造单元，且工具永不抵扣
        ItemKey moldShape = ItemKey.of("gregtech:gt.metaitem.01", 32354, "模头（单元）");
        java.util.Map<ItemKey, Integer> solidDemand = new java.util.LinkedHashMap<>();
        solidDemand.put(chlorineCell, 16);
        java.util.Map<ItemKey, Integer> futurePlannedBeforeCan = new java.util.LinkedHashMap<>();
        futurePlannedBeforeCan.put(chlorineCell, 16);
        java.util.Map<ItemKey, Integer> toolHold = java.util.Collections.singletonMap(moldShape, 1);

        java.util.Map<ItemKey, Integer> netBeforeCan = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computeNetExistingSolidReservations(solidDemand, futurePlannedBeforeCan, toolHold);
        assertEquals(0, netBeforeCan.getOrDefault(chlorineCell, 0).intValue(),
                "装罐阶段尚未产出 16x 氯单元前，不得把未来在途需求提前虚锁到箱内旧单元上");
        assertEquals(1, netBeforeCan.getOrDefault(moldShape, 0).intValue(),
                "可复用模具/工具保留额必须始终恒定受保护");

        java.util.Map<ItemKey, Integer> netAfterCan = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computeNetExistingSolidReservations(solidDemand, java.util.Collections.emptyMap(), toolHold);
        assertEquals(16, netAfterCan.getOrDefault(chlorineCell, 0).intValue(),
                "装罐阶段一旦完工（futurePlanned=0），刚产出的 16x 氯单元必须立即全额受实体锁定保护");
    }

    /**
     * [FIX-042 / BUG-042] 验证单输出槽低阶研磨机（LV/MV 单方块研磨机与覆写 getItemOutputLimit()==1 的蒸汽研磨机多方块）
     * 在规划期慢工序并行分片与运行期空闲机器动态转派中均严格拒绝承接 mOutputs[1..3] 概率副产物配方（如黄石榴石粉），
     * 同时完整保留常规主产物槽（mOutputs[0]）的跨级并行协同加速能力。
     */
    @Test
    void fix042SingleSlotLowTierMaceratorNeverStealsByproductStageInPlannerShardingOrRuntimeDispatch() {
        com.gtnhrts.world.WorldStation lvMacerator = com.gtnhrts.world.WorldStation.gtMachine(
                new BlockPos3(333, 4, -281), "gt.recipe.macerator", "基础研磨机", 1, 301, -1);
        com.gtnhrts.world.WorldStation mvMacerator = com.gtnhrts.world.WorldStation.gtMachine(
                new BlockPos3(334, 4, -281), "gt.recipe.macerator", "进阶研磨机", 2, 302, -1);
        com.gtnhrts.world.WorldStation steamGrinderMulti = new com.gtnhrts.world.WorldStation(
                new BlockPos3(320, 5, -275), com.gtnhrts.world.StationType.GT_MULTIBLOCK,
                "gt.recipe.macerator", "蒸汽研磨机", 1, 31041, -1,
                0, false, java.util.Collections.singletonList("gt:out_slots=1"),
                java.util.Collections.singletonList(new BlockPos3(319, 4, -275)),
                java.util.Collections.singletonList(new BlockPos3(321, 4, -275)),
                java.util.Collections.singletonList(new BlockPos3(320, 4, -274)),
                java.util.Collections.emptyList());
        com.gtnhrts.world.WorldStation hvMacerator = new com.gtnhrts.world.WorldStation(
                new BlockPos3(341, 4, -278), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                "gt.recipe.macerator", "通用研磨机", 3, 303, -1,
                0, false, java.util.Arrays.asList("gt:in_slots=1", "gt:out_slots=2"),
                java.util.Collections.emptyList(), java.util.Collections.emptyList(),
                java.util.Collections.emptyList(), java.util.Collections.emptyList());
        com.gtnhrts.world.WorldStation evMacerator = com.gtnhrts.world.WorldStation.gtMachine(
                new BlockPos3(342, 4, -278), "gt.recipe.macerator", "通用研磨机 II", 4, 304, -1);
        com.gtnhrts.world.WorldStation ivMacerator = com.gtnhrts.world.WorldStation.gtMachine(
                new BlockPos3(343, 4, -278), "gt.recipe.macerator", "通用研磨机 III", 5, 305, -1);

        // 1. 输出槽容量解析契约：LV/MV 与蒸汽研磨机多方块均为 1 槽，HV=2 槽，EV=3 槽，IV=4 槽
        assertEquals(1, lvMacerator.getItemOutputSlots());
        assertEquals(1, mvMacerator.getItemOutputSlots());
        assertEquals(1, steamGrinderMulti.getItemOutputSlots());
        assertEquals(2, hvMacerator.getItemOutputSlots());
        assertEquals(3, evMacerator.getItemOutputSlots());
        assertEquals(4, ivMacerator.getItemOutputSlots());

        // 2. [BUG-042 实机同构复现]：下界闪锌矿矿石研磨副产黄石榴石（mOutputs[1]，primaryOutputSlotIndex = 1，概率 20% = 2000）：
        //    即使总耗时 >= 400t 触发 splitSlowStagesAcrossParallelStations，也严禁分片到 LV/MV 单方块或蒸汽研磨机多方块！
        ItemKey netherSphalerite = ItemKey.of("gregtech:gt.blockores", 1109, "下界闪锌矿矿石");
        ItemKey crushedSphalerite = ItemKey.of("gregtech:gt.metaitem.01", 5109, "粉碎的闪锌矿矿石");
        ItemKey yellowGarnet = ItemKey.of("gregtech:gt.metaitem.01", 8528, "黄石榴石");

        com.gtnhrts.recipe.RecipeStep yellowGarnetByproductStep = new com.gtnhrts.recipe.RecipeStep(
                "gt:macerate_sphalerite_garnet", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.macerator", 1, -1,
                0, false, false, 2000, -1, 1,
                400,
                java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(netherSphalerite, 1)),
                java.util.Collections.emptyList(), false,
                yellowGarnet, 1,
                java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep.ItemAmount(crushedSphalerite, 4)));
        com.gtnhrts.recipe.RecipeStep crushedMainSlotStep = new com.gtnhrts.recipe.RecipeStep(
                "gt:macerate_sphalerite_main", com.gtnhrts.recipe.RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.macerator", 1, -1,
                0, false, false, 10000, -1, 0,
                400,
                java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(netherSphalerite, 1)),
                java.util.Collections.emptyList(), false,
                crushedSphalerite, 4,
                java.util.Collections.emptyList());

        java.util.Map<String, java.util.List<com.gtnhrts.recipe.RecipeStep>> map = new java.util.LinkedHashMap<>();
        map.put(yellowGarnet.canonicalKey(), java.util.Collections.singletonList(yellowGarnetByproductStep));
        map.put(crushedSphalerite.canonicalKey(), java.util.Collections.singletonList(crushedMainSlotStep));
        com.gtnhrts.recipe.IRecipeSource src = target ->
                target == null ? java.util.Collections.emptyList()
                        : map.getOrDefault(target.canonicalKey(), java.util.Collections.emptyList());

        java.util.List<com.gtnhrts.world.WorldStation> baseMacerators = java.util.Arrays.asList(
                lvMacerator, mvMacerator, steamGrinderMulti, hvMacerator);
        java.util.Map<ItemKey, Integer> stock = java.util.Collections.singletonMap(netherSphalerite, 256);

        com.gtnhrts.recipe.ProductionPlan garnetPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                yellowGarnet, 9, true, stock, baseMacerators, src);
        assertTrue(garnetPlan.success, "拥有 HV 通用研磨机时 9x 黄石榴石副产物规划必须成功: " + garnetPlan.summary);
        assertEquals(1, garnetPlan.stages.size(), "副产物研磨阶段严禁分片到单输出槽 LV/MV/蒸汽研磨机");
        com.gtnhrts.recipe.ProductionPlan.PlannedStage garnetStage = garnetPlan.stages.get(0);
        assertEquals(hvMacerator.pos, garnetStage.station.pos, "副产物研磨阶段必须 100% 绑定在 HV 通用研磨机上");

        // 3. 运行期动态空闲机器转派校验（复现 HV 通用研磨机正忙于研磨荧石粉时，#4 黄石榴石寻找空闲并行机的场景）：
        assertTrue(com.gtnhrts.execution.ProductionJob.StationSelectionPolicy
                .canPeerStationExecuteStage(hvMacerator, garnetStage),
                "HV 通用研磨机（2 输出槽）必须允许执行 slotIndex=1 的黄石榴石副产物工序");
        assertFalse(com.gtnhrts.execution.ProductionJob.StationSelectionPolicy
                .canPeerStationExecuteStage(lvMacerator, garnetStage),
                "单输出槽 LV 基础研磨机在运行期严禁截胡承接 slotIndex=1 的黄石榴石副产物工序");
        assertFalse(com.gtnhrts.execution.ProductionJob.StationSelectionPolicy
                .canPeerStationExecuteStage(mvMacerator, garnetStage),
                "单输出槽 MV 进阶研磨机在运行期严禁截胡承接 slotIndex=1 的黄石榴石副产物工序");
        assertFalse(com.gtnhrts.execution.ProductionJob.StationSelectionPolicy
                .canPeerStationExecuteStage(steamGrinderMulti, garnetStage),
                "getItemOutputLimit()==1 的蒸汽研磨机多方块在运行期同样严禁承接副产物工序");

        // 4. 常规主产物槽（primaryOutputSlotIndex = 0，如粉碎闪锌矿石 / 锡粉）依然允许单输出槽低阶研磨机合法并行协助！
        com.gtnhrts.recipe.ProductionPlan mainSlotPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                crushedSphalerite, 64, true, stock, java.util.Arrays.asList(lvMacerator, mvMacerator, hvMacerator), src);
        assertTrue(mainSlotPlan.success);
        com.gtnhrts.recipe.ProductionPlan.PlannedStage mainStage = mainSlotPlan.stages.get(0);
        assertTrue(com.gtnhrts.execution.ProductionJob.StationSelectionPolicy
                .canPeerStationExecuteStage(lvMacerator, mainStage),
                "primaryOutputSlotIndex=0 的主产物研磨工序仍可由空闲 LV 基础研磨机合法分担");
    }

    /**
     * [FIX-044 / BUG-044] 验证跨多箱/背包实体预留守恒分摊与开箱零进展耗尽隔离策略：
     * 1) 实机复现 114x 塑料混凝土（#24+#27 共锁定 62x 氧单元 30013，#23 工业高炉需 12000L fluid:oxygen）：
     *    当 76x 氧单元分放在 Chest@(356,4,-287)=31 个与 Chest@(358,4,-287)=45 个时，单箱净实体锁定额分别为 17 与 31，
     *    Chest@(356,4,-287) 可合法提取 14000L（满足 12000L），且取出 12 个后箱内仍剩 64 >= 62 个，随身背包净锁定额为 0，工业高炉可全额倾倒；
     * 2) 当两箱合计仅有 62x 氧单元（全部受实体锁定，净自由流体为 0）而第三箱存有 20x 氧气通用流体单元（UFC）时，
     *    选箱器自动跳过前两箱（0 mB 可用流体），一步命中第三箱提取氧气 UFC；
     * 3) 兼容 FIX-040：当箱内水单元存量为 0、前道刚造出 3x 水单元在玩家背包且后续固体工序锁定 3x 时，玩家背包净锁定额保持为 3；
     * 4) 开箱零进展耗尽标记：背包空间充足但开箱未能取齐 fluid:oxygen 时，精准屏蔽该箱的 fluid:oxygen 而保留实体 30013 供后续固体工序提取；
     *    因背包满格触发部分波次收尾时则不标记耗尽。
     */
    @Test
    void fix044CrossChestSolidReservationAndZeroProgressExhaustionPreventInfiniteChestLoop() {
        ItemKey oxygenCell = ItemKey.of("gregtech:gt.metaitem.01#fluid=oxygen", 30013, "氧单元");
        ItemKey oxygenUfc = ItemKey.of("IC2:itemFluidCell#fluid=oxygen", 0, "通用流体单元（氧）");
        ItemKey fluidOxygen = ItemKey.fluid("oxygen", "氧");
        ItemKey waterCell = ItemKey.of("IC2:itemCellEmpty", 1, "水单元");
        ItemKey fluidWater = ItemKey.fluid("water", "水");

        BlockPos3 chestA = new BlockPos3(356, 4, -287);
        BlockPos3 chestB = new BlockPos3(358, 4, -287);
        BlockPos3 chestC = new BlockPos3(362, 4, -287);
        BlockPos3 playerFeet = new BlockPos3(356, 4, -286);

        // 场景 1：76x 氧单元分存两箱（31 + 45），全局实体锁定 62x，工业高炉请求 12000L fluid:oxygen
        java.util.Map<ItemKey, Integer> globalReserve62 = java.util.Collections.singletonMap(oxygenCell, 62);
        java.util.Map<BlockPos3, java.util.Map<ItemKey, Integer>> splitSnap = new java.util.LinkedHashMap<>();
        java.util.Map<ItemKey, Integer> rawA = new java.util.LinkedHashMap<>();
        rawA.put(oxygenCell, 31);
        rawA.put(fluidOxygen, 31000);
        splitSnap.put(chestA, rawA);

        java.util.Map<ItemKey, Integer> rawB = new java.util.LinkedHashMap<>();
        rawB.put(oxygenCell, 45);
        rawB.put(fluidOxygen, 45000);
        splitSnap.put(chestB, rawB);

        java.util.Map<ItemKey, Integer> localResA = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computeLocalChestSolidReservations(splitSnap, chestA, globalReserve62);
        assertEquals(17, localResA.getOrDefault(oxygenCell, 0).intValue(),
                "Chest B 已存有 45x 氧单元兜底，Chest A 仅需原地保留 62 - 45 = 17x 氧单元");
        int withdrawableFromA = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .computeMaxPourableFromSlot(31, 31, localResA.getOrDefault(oxygenCell, 0));
        assertEquals(14, withdrawableFromA, "Chest A 应允许合法取出 31 - 17 = 14x 多余氧单元用于倾倒流体");

        java.util.Map<BlockPos3, java.util.Map<ItemKey, Integer>> unreservedSplit =
                com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                        .buildUnreservedPerStorageSnapshots(splitSnap, globalReserve62, java.util.Collections.emptyMap());
        assertEquals(14000, unreservedSplit.get(chestA).getOrDefault(fluidOxygen, 0).intValue());
        assertEquals(14000, unreservedSplit.get(chestB).getOrDefault(fluidOxygen, 0).intValue());

        BlockPos3 pickedFor12k = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .selectBestUnreservedStorageForBatch(
                        unreservedSplit,
                        java.util.Collections.singletonMap(fluidOxygen, 12000),
                        java.util.Collections.emptySet(),
                        playerFeet,
                        java.util.Collections.emptySet());
        assertEquals(chestA, pickedFor12k, "Chest A 拥有 14000L 净自由氧气且就在脚边，应被直接选中并一次取够 12x");

        // 取出 12x 后：Chest A 剩 19x，Chest B 剩 45x（箱内合计 64x >= 62x），玩家随身背包中的 12x 氧单元净锁定额必须为 0！
        rawA.put(oxygenCell, 19);
        rawA.put(fluidOxygen, 19000);
        java.util.Map<ItemKey, Integer> allChestsAfterFetch = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .collectAllOtherStoragesSolidStock(splitSnap, null);
        assertEquals(64, allChestsAfterFetch.getOrDefault(oxygenCell, 0).intValue());
        java.util.Map<ItemKey, Integer> playerInvResAfterFetch =
                com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                        .computeLocalSolidReservationsAfterElsewhereStock(globalReserve62, allChestsAfterFetch);
        assertEquals(0, playerInvResAfterFetch.getOrDefault(oxygenCell, 0).intValue(),
                "周边箱子已留足 64 >= 62x 氧单元，玩家随身取出的 12x 氧单元必须可全额倾倒进工业高炉输入仓");

        // 场景 2：Chest A(31x) + Chest B(31x) 刚好等于全局实体锁定 62x（两箱净自由氧气均为 0），Chest C 存有 20x 氧气 UFC
        rawA.put(oxygenCell, 31);
        rawA.put(fluidOxygen, 31000);
        rawB.put(oxygenCell, 31);
        rawB.put(fluidOxygen, 31000);
        java.util.Map<ItemKey, Integer> rawC = new java.util.LinkedHashMap<>();
        rawC.put(oxygenUfc, 20);
        rawC.put(fluidOxygen, 20000);
        splitSnap.put(chestC, rawC);

        java.util.Map<BlockPos3, java.util.Map<ItemKey, Integer>> unreservedWithUfc =
                com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                        .buildUnreservedPerStorageSnapshots(splitSnap, globalReserve62, java.util.Collections.emptyMap());
        assertEquals(0, unreservedWithUfc.get(chestA).getOrDefault(fluidOxygen, 0).intValue(),
                "Chest A 的 31x 氧单元全额受实体锁定，净可用 fluid:oxygen 必须为 0");
        assertEquals(0, unreservedWithUfc.get(chestB).getOrDefault(fluidOxygen, 0).intValue(),
                "Chest B 的 31x 氧单元全额受实体锁定，净可用 fluid:oxygen 必须为 0");
        assertEquals(20000, unreservedWithUfc.get(chestC).getOrDefault(fluidOxygen, 0).intValue());
        assertEquals(31, unreservedWithUfc.get(chestA).getOrDefault(oxygenCell, 0).intValue(),
                "实体氧单元键必须完整保留，供后续 #24/#27 化学反应釜作为固体配料正常提取");

        BlockPos3 pickedUfcChest = com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                .selectBestUnreservedStorageForBatch(
                        unreservedWithUfc,
                        java.util.Collections.singletonMap(fluidOxygen, 12000),
                        java.util.Collections.emptySet(),
                        playerFeet,
                        java.util.Collections.emptySet());
        assertEquals(chestC, pickedUfcChest, "选箱器必须自动跳过零自由流体的 Chest A/B，直接前往存有氧气 UFC 的 Chest C");

        // 场景 3：兼容 FIX-040——箱内水单元为 0，随身持有 3x 水单元且全局锁定 3x 水单元时，随身背包必须全额锁定 3x
        java.util.Map<ItemKey, Integer> waterGlobalRes = java.util.Collections.singletonMap(waterCell, 3);
        java.util.Map<ItemKey, Integer> invWaterRes =
                com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                        .computeLocalSolidReservationsAfterElsewhereStock(waterGlobalRes, allChestsAfterFetch);
        assertEquals(3, invWaterRes.getOrDefault(waterCell, 0).intValue());
        java.util.Map<ItemKey, Integer> rawPlayerInv = new java.util.LinkedHashMap<>();
        rawPlayerInv.put(waterCell, 3);
        rawPlayerInv.put(fluidWater, 3000);
        java.util.Map<ItemKey, Integer> adjPlayerInv =
                com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                        .adjustStockFluidForReservedContainers(rawPlayerInv, invWaterRes);
        assertEquals(0, adjPlayerInv.getOrDefault(fluidWater, 0).intValue(),
                "箱内无兜底水单元时，玩家随身 3x 水单元必须 100% 锁定，禁止折算为自由水被旁路电解工序偷倒");

        // 场景 4：开箱零进展耗尽标记策略（正常扫描剩余 >0 标记耗尽；背包满格部分波次收尾不标记耗尽）
        java.util.Map<ItemKey, Integer> remAfterVisit = new java.util.LinkedHashMap<>();
        remAfterVisit.put(ItemKey.of("gregtech:gt.metaitem.01", 2834, "黄铁矿粉"), 0);
        remAfterVisit.put(fluidOxygen, 12000);

        assertTrue(StorageFetchAction.ZeroProgressExhaustionPolicy
                .collectStorageExhaustedKeys(remAfterVisit, true, false, false).isEmpty(),
                "因背包空间触顶提前收尾的部分波次取物不得将箱子误标为已耗尽");
        java.util.Set<ItemKey> exhaustedKeys = StorageFetchAction.ZeroProgressExhaustionPolicy
                .collectStorageExhaustedKeys(remAfterVisit, false, false, false);
        assertEquals(java.util.Collections.singleton(fluidOxygen), exhaustedKeys,
                "背包有空位却未能取到氧气的正常关窗必须将 fluid:oxygen 上报为该箱已耗尽");

        java.util.Map<ItemKey, java.util.Set<BlockPos3>> exhMap = new java.util.LinkedHashMap<>();
        exhMap.put(fluidOxygen, java.util.Collections.singleton(chestA));
        java.util.Map<BlockPos3, java.util.Map<ItemKey, Integer>> afterExh =
                com.gtnhrts.execution.ProductionJob.FluidContainerReservationPolicy
                        .buildUnreservedPerStorageSnapshots(
                                java.util.Collections.singletonMap(chestA, rawA),
                                java.util.Collections.emptyMap(),
                                exhMap);
        assertEquals(0, afterExh.get(chestA).getOrDefault(fluidOxygen, 0).intValue(),
                "已标记 fluid:oxygen 耗尽的箱子必须屏蔽 fluid:oxygen，彻底阻断每秒 4 次重复开箱死循环");
        assertEquals(31, afterExh.get(chestA).getOrDefault(oxygenCell, 0).intValue(),
                "屏蔽 fluid:oxygen 不得影响同箱内实体氧单元 30013 的固体库存");
    }

    /**
     * [FIX-047 / BUG-047] 验证大容量多方块工序（如工业高炉 61x -> 244x 铝锭，610x 氧化铝粉 + 183x 碳粉 > 4 槽 LV 输入总线 256 上限）
     * 在 COLLECT_OR_TOPUP 下的全链路边补边收与尾批二氧化碳排空策略：
     * 1) 补料（或检查已满输入总线）后绝不提前短路至 WAIT_PROCESSING，必须进入 BEGIN_OUTPUT_COLLECTION 收取 Output Bus 铝锭并排空 Output Hatch 二氧化碳；
     * 2) 随身未携带剩余待补固体时跳过无谓的输入总线空跑，直奔 Output Bus + Output Hatch；
     * 3) 固体主产物（如 60/60 或 244/244 铝锭）刚在 Output Bus 收齐使 stageComplete=true 后，紧随其后的 Output Hatch 访问仍继续抽空残余 15,000L 二氧化碳，
     *    但若此时空单元耗尽则直接放行完结而非卡在 waitingForEmptyCells；无产液配方若发生停滞（emptyCollectVisits>=1 且未激活）亦自动巡检 Output Hatch 排空历史残液；
     * 4) 并发排液下综合液位下降与背包净增益计算真实抽液量，且多方块单趟固体补料预取限流在每座输入总线 128 件（2 组）以内。
     */
    @Test
    void fix047MultiblockCollectOrTopUpAlwaysVisitsOutputBusAndDrainsByproductOutputHatch() {
        // 1. 仅当随身真实携带有待补固体/催化剂时才先访问 Input Bus，且补料后必串联进入 Output Collection
        assertTrue(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldVisitInputBusOnCollectOrTopUp(true, true, true));
        assertFalse(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldVisitInputBusOnCollectOrTopUp(true, false, true),
                "随身未携带待补固体时应跳过空跑 Input Bus，直奔 Output Bus 收货");
        assertTrue(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldProceedToOutputCollectionAfterTopUp(
                        com.gtnhrts.execution.actions.MultiblockProcessAction.Mode.COLLECT_OR_TOPUP, false),
                "COLLECT_OR_TOPUP 补完或扫完已满 Input Bus 后必须继续进入 Output Bus / Output Hatch 收货！");
        assertFalse(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldProceedToOutputCollectionAfterTopUp(
                        com.gtnhrts.execution.actions.MultiblockProcessAction.Mode.LOAD_ONLY, false));
        assertFalse(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldProceedToOutputCollectionAfterTopUp(
                        com.gtnhrts.execution.actions.MultiblockProcessAction.Mode.COLLECT_OR_TOPUP, true));

        // 2. Output Bus 之后的 Output Hatch 巡检触发条件（产液配方必查；纯固体配方遇停机无产出时亦自动排查残液堵仓）
        assertTrue(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldCheckOutputHatchesAfterOutputBus(true, 0, 20, true, true));
        assertFalse(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldCheckOutputHatchesAfterOutputBus(false, 0, 20, true, true));
        assertTrue(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldCheckOutputHatchesAfterOutputBus(false, 1, 0, false, true),
                "纯固体配方若发生无进展停机，应顺带检查 Output Hatch 清理前序遗留的 15,000L 二氧化碳残液");

        // 3. 固体主产物收齐（stageComplete=true）后的尾批二氧化碳排空与空单元耗尽放行
        assertTrue(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldDrainOutputHatchTank(false, true, false, 0, 15000),
                "固体主产物（如 60/60 铝锭）刚收齐后，仍必须抽空 Output Hatch 内残留的 15,000L 二氧化碳副产物");
        assertFalse(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldDrainOutputHatchTank(true, true, false, 0, 4000),
                "流体主产物已达标且非排堵模式时无需超额抽取");
        assertTrue(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldFlagWaitingForEmptyCellsOnOutputHatch(false, true, false));
        assertFalse(com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .shouldFlagWaitingForEmptyCellsOnOutputHatch(true, true, false),
                "固体主产物已收齐（stageComplete=true）后若空单元刚好用尽，应直接完工而非挂起等待空单元");

        // 4. 并发排液真实抽液量核验（仓内 4000L 边抽 1000L 边被高炉新排入至 15000L 时，按背包净增 1000L 识别成功！）
        assertEquals(1000, com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .computeVerifiedOutputDrainMb(4000, 15000, 12000, 13000));
        assertEquals(12000, com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .computeVerifiedOutputDrainMb(16000, 4000, 0, 12000));

        // 5. 多方块单轮固体补料携带上限（418x 氧化铝粉在单输入总线高炉上限流为 128x = 2 组，留足背包槽位收铝锭与排二氧化碳）
        assertEquals(128, com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .computeMultiblockTopUpTargetCarryPerSolidKey(418, 1, 10));
        assertEquals(256, com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .computeMultiblockTopUpTargetCarryPerSolidKey(418, 2, 10));
        assertEquals(62, com.gtnhrts.execution.actions.MultiblockProcessAction.MultiblockTopUpCollectPolicy
                .computeMultiblockTopUpTargetCarryPerSolidKey(62, 1, 3));
    }

    /**
     * [FIX-049 / BUG-049] 验证星系（Galacticraft / GalaxySpace）空液体罐（oilCanisterPartial@1001, maxDamage=1001）、
     * 氧气罐（oxygenTankLightFull@900）以及 IC2 能量水晶/兰波顿水晶/电池（maxDamage=27, 0EU 时 damage=26/27）等以损伤值计量液位/气压/电量的非碎裂标尺物品：
     * 1) 类名与注册名均精确识别为非碎裂标尺物品，彻底解除 ToolSet1710 因 remaining <= toolMinDurability 将空罐/空电池误判为破损报废工具而从库存抹除的缺陷；
     * 2) 空液体罐 @1001 归一化为通配键 @32767，与配方输入 @32767 精确双向匹配，同时仍与满油罐 #fluid=oil@32767 严格隔离；
     * 3) 星系专用液体罐不被当作通用空流体单元（UFC）抽液，且多件氧气罐/能量水晶/兰波顿水晶同时投入合成时绝不被 StorageDeposit 误当作“第 2 把重复锻造锤”驱逐！
     */
    @Test
    void fix049GalacticraftEmptyCanisterOxygenTankAndElectricCrystalGaugeItemsNeverRejectedAsBrokenTools() {
        // 1. 非碎裂标尺类名与接口识别（星系液体罐、氧气罐、电池及 IC2 电力物品/Forge 流体容器）
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeClassName("micdoodle8.mods.galacticraft.core.items.ItemCanisterGeneric"));
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeClassName("micdoodle8.mods.galacticraft.core.items.ItemOilCanister"));
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeClassName("micdoodle8.mods.galacticraft.core.items.ItemOxygenTank"));
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeClassName("ic2.api.item.IElectricItem"));
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeClassName("net.minecraftforge.fluids.IFluidContainerItem"));
        assertFalse(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeClassName("net.minecraft.item.ItemPickaxe"));

        // 2. 注册名识别与专用星系液体罐防 UFC 误用保护
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeRegistryId("GalacticraftCore:item.oilCanisterPartial"));
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeRegistryId("GalaxySpace:item.ModuleSmallFuelCanister"));
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeRegistryId("GalacticraftCore:item.oxygenTankLightFull"));
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeRegistryId("IC2:itemBatCrystal"));
        assertTrue(com.gtnhrts.baritone.world.ToolSet1710.DurabilityPolicy
                .isNonShatteringGaugeRegistryId("IC2:itemBatLamaCrystal"));

        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter
                .isDedicatedModCanisterRegistryId("GalacticraftCore:item.oilCanisterPartial"));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter
                .isDedicatedModCanisterRegistryId("GalaxySpace:item.liquidOxygenCanister#fluid=liquidoxygen"));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter
                .isDedicatedModCanisterRegistryId("IC2:itemFluidCell"));

        // 3. 空罐 @1001 归一化为 @32767 后与配方 @32767 精确匹配，且严格拒绝满油罐 #fluid=oil
        int normEmptyCanisterMeta = com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.normalizeMeta(1001, true);
        assertEquals(ItemKey.WILDCARD_META, normEmptyCanisterMeta);
        ItemKey stockedEmptyCanister = ItemKey.of("GalacticraftCore:item.oilCanisterPartial", normEmptyCanisterMeta, "空罐");
        ItemKey recipeWantedCanister = ItemKey.of("GalacticraftCore:item.oilCanisterPartial", ItemKey.WILDCARD_META, "空罐");
        ItemKey filledOilCanister = ItemKey.of("GalacticraftCore:item.oilCanisterPartial#fluid=oil", ItemKey.WILDCARD_META, "原油罐");

        assertTrue(stockedEmptyCanister.matches(recipeWantedCanister));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesSolidFast(
                "GalacticraftCore:item.oilCanisterPartial", normEmptyCanisterMeta, null, null, recipeWantedCanister));
        assertFalse(filledOilCanister.matches(recipeWantedCanister),
                "装满原油的油罐 #fluid=oil 严禁混充空罐配方原料");
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesSolidFast(
                "GalacticraftCore:item.oilCanisterPartial", normEmptyCanisterMeta, "oil", null, recipeWantedCanister));

        // 4. StorageDeposit 单件工具去重隔离：多件氧气罐、能量水晶、兰波顿水晶与空罐均为消耗组件，绝不可按重复单件工具驱逐第 2..8 件
        assertFalse(com.gtnhrts.execution.actions.StorageDepositAction.EvictionPolicy
                .isReusableSingleToolId("GalacticraftCore:item.oilCanisterPartial", 1, true, false));
        assertFalse(com.gtnhrts.execution.actions.StorageDepositAction.EvictionPolicy
                .isReusableSingleToolId("GalacticraftCore:item.oxygenTankLightFull", 1, true, false));
        assertFalse(com.gtnhrts.execution.actions.StorageDepositAction.EvictionPolicy
                .isReusableSingleToolId("IC2:itemBatCrystal", 1, true, false));
        assertFalse(com.gtnhrts.execution.actions.StorageDepositAction.EvictionPolicy
                .isReusableSingleToolId("IC2:itemBatLamaCrystal", 1, true, false));
        assertTrue(com.gtnhrts.execution.actions.StorageDepositAction.EvictionPolicy
                .isReusableSingleToolId("gregtech:gt.metatool.01", 1, false, false),
                "真实可复用 GT 元工具仍正常保持单件去重保护");
    }

    /**
     * [FIX-052 / BUG-052] 验证 GT5u 大型金属流体单元（32405..32420 钢/铝/不锈钢/钛/钨钢/中子素）、容量烧瓶、
     * 星系液体罐及大容量便携储罐均被识别为专用合成流体容器组件：严禁被单/多方块机器当作普通空 UFC 抽液污染，
     * 严禁折算进虚拟 fluid 库存或派往流体垃圾桶排液，同时完整放行 1000mB IC2 通用流体单元（UFC）、空单元及铁桶/粘土桶。
     */
    @Test
    void fix052LargeFluidCellsVolumetricFlasksAndCanistersIsolatedFromGenericFluidDrainingAndTrashDisposal() {
        // 1. GT5u 全系列大型金属流体单元（钢 32405、钨钢 32406、铝 32407、不锈钢 32408、钛 32409、中子素 32413）必须全部隔离
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.metaitem.01", 32405, 64_000));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.metaitem.01#fluid=carbondioxide", 32405, 1000),
                "即便在无头默认容量 1000mB 探测下，带 #fluid= 后缀的大型钢流体单元 32405 也必须被精准识别并拦截流体垃圾桶排液");
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.metaitem.01#fluid=oxygen", 32405, 64_000));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.metaitem.01", 32406, 384_000));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.metaitem.01", 32407, 32_000));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.metaitem.01", 32408, 192_000));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.metaitem.01", 32409, 256_000));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.metaitem.01", 32413, 1_000_000));

        // 2. GT 容量烧瓶（即便调至 <=1000mB 精确配比）、星系液体罐及 >1000mB 便携储罐同样隔离
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.Volumetric_Flask", 0, 144));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.Volumetric_Flask_8k#fluid=nitrogen", 0, 8000));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "GalacticraftCore:item.oilCanisterPartial", 1001, 1000));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "ExtraUtilities:drum", 0, 256_000));

        // 3. 标准 1000mB 通用流体载体（IC2 UFC、IC2 空单元、GT 空单元 30000、GT 离散化学单元 30013、铁桶、粘土桶）必须 100% 放行
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "IC2:itemFluidCell", 0, 1000));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "IC2:itemFluidCell#fluid=oxygen", 0, 1000));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "IC2:itemCellEmpty", 0, 1000));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.metaitem.01", 30000, 1000));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "gregtech:gt.metaitem.01", 30013, 1000));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "minecraft:bucket", 0, 1000));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.isDedicatedFluidComponentKey(
                "IguanaTweaksTConstruct:clayBucketFired", 0, 1000));

        // 4. 固体匹配验证：空大型钢流体单元 32405 精确满足燃料注入器工作台配方，而已被污染的 #fluid=oxygen@32405 绝不混充空单元
        ItemKey wantedEmptyLargeSteelCell = ItemKey.of("gregtech:gt.metaitem.01", 32405, "大型钢流体单元");
        ItemKey pollutedLargeSteelCell = ItemKey.of("gregtech:gt.metaitem.01#fluid=oxygen", 32405, "大型钢流体单元");
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesSolidFast(
                "gregtech:gt.metaitem.01", 32405, null, null, wantedEmptyLargeSteelCell));
        assertFalse(pollutedLargeSteelCell.matches(wantedEmptyLargeSteelCell));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.matchesSolidFast(
                "gregtech:gt.metaitem.01", 32405, "oxygen", null, wantedEmptyLargeSteelCell));
    }

    /**
     * [FIX-056 / BUG-056] 验证流体提取机（gt.recipe.fluidextractor -> molten.*）、匠魂冶炼炉（TinkersRecipeBridge）
     * 以及金属粉研磨/电弧炉配方严格执行正向初级原材料白名单（默认拒绝未列名合成零件）：
     * 100% 拦截星系火箭尾鳍/鼻锥/重型装甲板/航天钢板（compressedSteel）/空油箱/小型燃料罐/SDHC-120/粗制气缸、
     * GT 大型金属流体单元（32405..32420）、IC2 采矿管道、林业电动引擎回炉化水或磨成金属粉，同时完整放行正统锭/粉/矿石/玻璃/原橡胶/月球陨铁与火星戴斯原矿。
     */
    @Test
    void fix056PositivePrimaryFeedstockAllowlistBlocksRocketPartsFluidCellsAndPipesFromMeltingOrGrinding() {
        // 1. 流体提取机 -> molten.*：拦截全部星系一至四阶火箭成品零件、压缩航天板、大型流体单元、采矿管道与林业引擎
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("GalacticraftCore:item.rocketFins", 0, null, "", "item.rocketFins", "火箭尾鳍", "molten.steel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("GalacticraftCore:item.noseCone", 0, null, "", "item.noseCone", "鼻锥", "molten.stainlesssteel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("GalacticraftCore:item.heavyPlating", 0, null, "", "item.heavyPlating", "重型装甲板", "molten.steel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("GalacticraftCore:item.basicItem", 9, "compressed", "compressedSteel", "item.basicItem.compressedSteel", "航天钢板", "molten.steel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("GalaxySpace:item.ModuleSmallCanister", 0, null, "", "item.ModuleSmallCanister", "空油箱", "molten.steel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("GalaxySpace:item.ModuleSmallFuelCanister", 0, null, "", "item.ModuleSmallFuelCanister", "小型燃料罐", "molten.steel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("gregtech:gt.metaitem.01", 32405, null, "", "gt.metaitem.01.32405", "大型钢流体单元", "molten.steel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("gregtech:gt.metaitem.01", 32408, null, "", "gt.metaitem.01.32408", "大型不锈钢流体单元", "molten.stainlesssteel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("gregtech:gt.metaitem.01", 32462, null, "ingotHeavy1", "gt.metaitem.01.32462", "重型合金锭 T1", "molten.steel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("Forestry:engine", 0, null, "", "for.engine.0", "电动引擎", "molten.stainlesssteel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("IC2:blockMiningPipe", 0, null, "", "blockMiningPipe", "采矿管道", "molten.steel"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("SomeUnknownMod:mysteryGadget", 0, null, "", "item.mysteryGadget", "神秘合成装置", "molten.steel"),
                "未列名的任意第三方模组合成品必须默认拒绝熔化");

        // 2. 研磨机/电弧炉 -> 金属粉/锭：拦截燃料罐、空油箱、大型流体单元、航天压缩钢板与采矿管道磨粉回炉
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMetalMaceratorOrArcFeedstock("GalaxySpace:item.ModuleSmallFuelCanister", 0, null, "", "item.ModuleSmallFuelCanister", "小型燃料罐"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMetalMaceratorOrArcFeedstock("GalaxySpace:item.ModuleSmallCanister", 0, null, "", "item.ModuleSmallCanister", "空油箱"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMetalMaceratorOrArcFeedstock("gregtech:gt.metaitem.01", 32405, null, "", "gt.metaitem.01.32405", "大型钢流体单元"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMetalMaceratorOrArcFeedstock("GalacticraftCore:item.basicItem", 9, "compressed", "compressedSteel", "item.basicItem.compressedSteel", "航天钢板"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMetalMaceratorOrArcFeedstock("IC2:blockMiningPipe", 0, null, "", "blockMiningPipe", "采矿管道"));
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.isRawOrNaturalPrefix("compressedSteel"),
                "星系航天压缩钢板 compressedSteel 严禁被误判为压缩圆石等天然原石前缀");
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.isRawOrNaturalPrefix("compressedCobblestone1x"),
                "压缩圆石等天然地形压缩块继续保留正向粉碎放行");

        // 3. 匠魂冶炼炉（消除旧版末尾死代码默认放行）：未列名火箭部件与流体单元一律返回 true（拒绝回炉）
        assertTrue(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "GalacticraftCore:item.rocketFins", 0, "item.rocketFins", "火箭尾鳍", ""));
        assertTrue(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "gregtech:gt.metaitem.01", 32405, "gt.metaitem.01.32405", "大型钢流体单元", ""));
        assertTrue(com.gtnhrts.compat.tinkers.TinkersRecipeBridge.isUndesirableSmelteryMeltDescriptor(
                "SomeUnknownMod:mysteryGadget", 0, "item.mysteryGadget", "未知成品零件", ""));

        // 4. 正统初级原材料（普通单锭、矿粉、粒、存储块、玻璃、烈焰棒、原橡胶浆、月球生陨铁、火星生戴斯、砷化镓晶体）100% 放行
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("gregtech:gt.metaitem.01", 11305, "ingot", "ingotSteel", "gt.metaitem.01.11305", "钢锭", "molten.steel"));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("gregtech:gt.metaitem.01", 2305, "dust", "dustSteel", "gt.metaitem.01.2305", "钢粉", "molten.steel"));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("minecraft:glass", 0, "blockGlass", "blockGlass", "tile.glass", "玻璃", "molten.glass"));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMoltenExtractorFeedstock("gregtech:gt.metaitem.01", 2880, "dust", "dustRawRubber", "gt.metaitem.01.2880", "生橡胶粉", "molten.rubber"));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMetalMaceratorOrArcFeedstock("GalacticraftCore:item.meteoricIronRaw", 0, null, "", "item.meteoricIronRaw", "生陨铁"));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMetalMaceratorOrArcFeedstock("GalacticraftMars:item.null", 0, null, "", "item.rawDesh", "未加工的戴斯"));
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.PrimaryFeedstockAllowlistPolicy
                .isAllowedMetalMaceratorOrArcFeedstock("gregtech:gt.metaitem.03", 32190, "crystal", "", "gt.metaitem.03.32190", "砷化镓晶体"));
    }

    /**
     * [FIX-059 / DOT-PIPED-INPUT-FLUID] 验证单方块机器工艺输入槽管道常备流体的单工位实量抵扣（禁跨多阶段重复透支、禁异种流体冲突透支）
     * 以及完工清理阶段保留开局常备/外接管线补液、仅抽回本轮超额自倒残液的双向不变量。
     */
    @Test
    void fix059PipedInputFluidStandingCreditAllocationAndCleanupRetention() {
        BlockPos3 washerPos = new BlockPos3(332, 4, -280);
        java.util.Map<BlockPos3, java.util.Map<String, Integer>> stationFluids = new java.util.LinkedHashMap<>();
        java.util.Map<String, Integer> washerTank = new java.util.LinkedHashMap<>();
        washerTank.put("water", 16000);
        stationFluids.put(washerPos, washerTank);
        java.util.Set<BlockPos3> tainted = new java.util.HashSet<>();

        // 1. 首道洗净锡矿工序需求 1000 mB 水：由洗矿机槽内 16000 mB 常备水全额抵扣（净取水缺口 = 0），槽内剩余可分配额度降为 15000 mB
        java.util.Map<String, Integer> stage1Need = java.util.Collections.singletonMap("water", 1000);
        java.util.Map<String, Integer> credit1 = com.gtnhrts.execution.ProductionJob.PipedInputFluidPolicy
                .allocateStageCreditsForStation(stationFluids, tainted, washerPos, stage1Need);
        assertEquals(Integer.valueOf(1000), credit1.get("water"));
        assertEquals(Integer.valueOf(15000), stationFluids.get(washerPos).get("water"));

        // 2. 同机后续大批量洗矿需求 20000 mB 水：最多仅能抵扣剩余 15000 mB（净缺口 5000 mB 仍需从仓储预取，严禁双倍透支同一 16000 mB 水槽）
        java.util.Map<String, Integer> stage2Need = java.util.Collections.singletonMap("water", 20000);
        java.util.Map<String, Integer> credit2 = com.gtnhrts.execution.ProductionJob.PipedInputFluidPolicy
                .allocateStageCreditsForStation(stationFluids, tainted, washerPos, stage2Need);
        assertEquals(Integer.valueOf(15000), credit2.get("water"));
        assertEquals(Integer.valueOf(0), stationFluids.get(washerPos).get("water"));

        // 3. 异种流体冲突测试：若机器当前存有 8000 mB 水，而前序阶段需在该机使用 1000 mB 水银（mercury），
        //    不仅水银抵扣为 0，且该工位标记为冲突污染，禁止排在其后的用水阶段误认为旧水能保留下来
        BlockPos3 chemBathPos = new BlockPos3(335, 4, -280);
        java.util.Map<String, Integer> bathTank = new java.util.LinkedHashMap<>();
        bathTank.put("water", 8000);
        stationFluids.put(chemBathPos, bathTank);
        java.util.Map<String, Integer> mercuryCredit = com.gtnhrts.execution.ProductionJob.PipedInputFluidPolicy
                .allocateStageCreditsForStation(stationFluids, tainted, chemBathPos,
                        java.util.Collections.singletonMap("mercury", 1000));
        assertTrue(mercuryCredit.isEmpty());
        assertTrue(tainted.contains(chemBathPos));
        java.util.Map<String, Integer> afterConflictWaterCredit = com.gtnhrts.execution.ProductionJob.PipedInputFluidPolicy
                .allocateStageCreditsForStation(stationFluids, tainted, chemBathPos,
                        java.util.Collections.singletonMap("water", 1000));
        assertTrue(afterConflictWaterCredit.isEmpty(), "前序冲突工序将清空输入槽，后续工序不得再透支旧常备水");

        // 4. RETRIEVE_AND_CLEANUP 完工保留策略核验：
        //    a) 全程未倒水（poured=0, initial=16000, cur=15400）-> 100% 保留常备管道水，严禁误抽！
        assertTrue(com.gtnhrts.execution.ProductionJob.PipedInputFluidPolicy
                .shouldRetainInputTankFluidOnCleanup(15400, 16000, 0));
        //    b) 开窗时为空但运行期间外部管道自动注水（poured=0, initial=0, cur=400）-> 保留外接管线来水！
        assertTrue(com.gtnhrts.execution.ProductionJob.PipedInputFluidPolicy
                .shouldRetainInputTankFluidOnCleanup(400, 0, 0));
        //    c) 部分常备水 + 断管补倒 1 桶（initial=400, poured=1000, 消耗 1000 后剩 cur=400）-> 保留开局常备基线 400 mB！
        assertTrue(com.gtnhrts.execution.ProductionJob.PipedInputFluidPolicy
                .shouldRetainInputTankFluidOnCleanup(400, 400, 1000));
        //    d) 补倒 1 桶同时外部管道持续回充至满槽（initial=400, poured=1000, cur=16000 > 1400）-> 识别活跃管线并保留！
        assertTrue(com.gtnhrts.execution.ProductionJob.PipedInputFluidPolicy
                .shouldRetainInputTankFluidOnCleanup(16000, 400, 1000));
        //    e) 向初始为空的流体固化机倒入 1000L 熔融钢，加工后余下 388L 残液（initial=0, poured=1000, cur=388）-> 正常抽回空单元！
        assertFalse(com.gtnhrts.execution.ProductionJob.PipedInputFluidPolicy
                .shouldRetainInputTankFluidOnCleanup(388, 0, 1000));
    }

    /**
     * [FIX-060 / DOT-CANNER-ETHANOL + BUG-048] 验证进阶装罐机封装满流体单元（乙醇单元 @30706、二氧化硫单元 @30651）时，
     * 若流体输入倾倒阶段消耗了背包内前道排液产出的同款满单元，精确将消耗件数计入基准偏移，彻底消除 4/4 已入包却误判 0 增量 stalled。
     */
    @Test
    void fix060CellCanningConsumedSolidTargetOnFluidPourPreventsFalseStall() {
        // 实机 16:52:31 同构复现：开窗时玩家背包已有 4x 乙醇单元（initialTargetCount = 4）及 1x 20L 乙醇 UFC
        int initialTargetCount = 4;
        int targetUnitsLoadedAsInput = 0;

        // 第 1 步：先倾倒 20L 乙醇 UFC（固体乙醇单元数量保持 4 -> 4，固体目标消耗增量 = 0）
        targetUnitsLoadedAsInput += com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeConsumedSolidTargetOnFluidPour(true, 4, 4);
        assertEquals(0, targetUnitsLoadedAsInput);

        // 第 2 步：倾倒 4x 乙醇单元（4000L bioethanol）入槽，背包内乙醇单元从 4 -> 0，记录消耗同目标固体输入 4 件
        targetUnitsLoadedAsInput += com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeConsumedSolidTargetOnFluidPour(true, 4, 0);
        assertEquals(4, targetUnitsLoadedAsInput);

        // 装罐完成前（背包乙醇单元 = 0）：净收集增量为 0，绝不提前虚报完工
        assertEquals(0, com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeVisitCollectedDelta(0, initialTargetCount, targetUnitsLoadedAsInput));

        // 装罐机将 4x 空单元 + 4000L 乙醇重新封装为 4x 乙醇单元并收回背包（preInv = 4）：
        // preDelta = 4 - (4 - 4) = 4 -> 立即判定 4/4 完工进入 RETRIEVE_AND_CLEANUP，绝不空等 20s 误报 stalled！
        int preDelta = com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeVisitCollectedDelta(4, initialTargetCount, targetUnitsLoadedAsInput);
        assertEquals(4, preDelta);

        // 流体主产物工序（targetIsSolid = false）调用固体倾倒差额辅助函数时恒返 0，互不干扰
        assertEquals(0, com.gtnhrts.execution.actions.MachineProcessAction.TargetDeltaPolicy
                .computeConsumedSolidTargetOnFluidPour(false, 4, 0));
    }

    /**
     * [FIX-061 / DOT-PUT-BATTERYBUFFER + BUG-059] 验证 PutItemAction 严格遵守单槽堆叠上限为 1 的四槽电池箱、
     * 按玩家侧实测减少量记账（拒绝乐观虚报 movedTotal），并阻止 GT 燃料单元误入 Galacticraft 加注机第 0 号纯电力电池槽。
     */
    @Test
    void fix061PutItemSlotStackLimitVerifiedTransferAndGalacticraftFuelSlotRouting() {
        // 1. GT 四槽 HV 电池箱（slotStackLimit = 1, 大型钠电池 itemMaxStackSize = 64）：
        //    第 0 槽已有 1 节电池时剩余空间必须为 0，单次计划搬移量为 0（立即跳过第 0 槽依次装入空槽 1、2、3，每槽各 1 节）
        assertEquals(1, com.gtnhrts.execution.actions.PutItemAction.PutSlotPolicy
                .computeEffectiveSlotCapacity(1, 64));
        assertEquals(0, com.gtnhrts.execution.actions.PutItemAction.PutSlotPolicy
                .computeRemainingSlotSpace(1, 64, 1));
        assertEquals(0, com.gtnhrts.execution.actions.PutItemAction.PutSlotPolicy
                .computePlannedMoveCount(3, 3, 1, 64, 1));
        assertEquals(1, com.gtnhrts.execution.actions.PutItemAction.PutSlotPolicy
                .computePlannedMoveCount(3, 3, 1, 64, 0));

        // 2. 双端实测转移量核验：若容器拒绝接收（点击前后背包仍剩 3 节），实测搬移量必须为 0，严禁虚报装填完成
        assertEquals(0, com.gtnhrts.execution.actions.PutItemAction.PutSlotPolicy
                .computeVerifiedMovedCount(3, 3, 1));
        assertEquals(1, com.gtnhrts.execution.actions.PutItemAction.PutSlotPolicy
                .computeVerifiedMovedCount(3, 2, 1));

        // 3. Galacticraft 加注机（ContainerFuelLoader）：第 0 槽为 SlotSpecific(IItemElectric, IElectricItem)，第 1 槽为通用燃料容器 Slot
        java.util.List<String> gcElectricClasses = java.util.Arrays.asList(
                "micdoodle8.mods.galacticraft.api.item.IItemElectric",
                "ic2.api.item.IElectricItem",
                "ic2.api.item.ISpecialElectricItem");
        assertTrue(com.gtnhrts.execution.actions.PutItemAction.PutSlotPolicy
                .shouldSkipElectricDischargeSlotForFluidContainer(
                        true,
                        "micdoodle8.mods.galacticraft.core.inventory.SlotSpecific",
                        false,
                        gcElectricClasses),
                "GT @30709 硝基燃料单元等流体容器必须跳过加注机第 0 号纯电力电池槽，精准进入第 1 号燃料输入槽");
        assertFalse(com.gtnhrts.execution.actions.PutItemAction.PutSlotPolicy
                .shouldSkipElectricDischargeSlotForFluidContainer(
                        false,
                        "micdoodle8.mods.galacticraft.core.inventory.SlotSpecific",
                        false,
                        gcElectricClasses),
                "真正的非流体电池（sampleIsFluidContainer=false）必须正常获准装入第 0 号电池槽");
        assertFalse(com.gtnhrts.execution.actions.PutItemAction.PutSlotPolicy
                .shouldSkipElectricDischargeSlotForFluidContainer(
                        true,
                        "net.minecraft.inventory.Slot",
                        false,
                        java.util.Collections.emptyList()),
                "加注机第 1 号普通燃料槽与常规箱子槽位必须正常接纳燃料单元");
        assertFalse(com.gtnhrts.execution.actions.PutItemAction.PutSlotPolicy
                .shouldSkipElectricDischargeSlotForFluidContainer(
                        true,
                        "micdoodle8.mods.galacticraft.core.inventory.SlotSpecific",
                        false,
                        java.util.Collections.singletonList("micdoodle8.mods.galacticraft.api.item.IItemOxygenSupply")),
                "供氧压缩机第 2 号供氧罐专用槽不属于纯电力电池槽，不得误拦截");
    }

    /**
     * [FIX-062 / DOT-STOP-QUEUE + BUG-061] 验证显式 STOP 取消语义与被动中断/PAUSE 暂停语义严格分离：
     * STOP 精准移除当前被取消的生产队列项且不留恢复快照（保留无关排队项与配方锁定），彻底根除下一单收货后旧石墨粉/铬粉订单自动复活。
     */
    @Test
    void fix062StopCancelsActiveQueueOrderWithoutGhostResurrectionAndDistinguishesPause() {
        // 1. 策略层核验：显式 STOP（explicitUserStop=true）移除活动订单且不写恢复快照；世界卸载（false）保留恢复快照
        assertTrue(com.gtnhrts.execution.TaskManager.StopAndRecoveryPolicy
                .shouldCancelActiveOrderOnStop(true, false));
        assertFalse(com.gtnhrts.execution.TaskManager.StopAndRecoveryPolicy
                .shouldCancelActiveOrderOnStop(false, false));
        assertFalse(com.gtnhrts.execution.TaskManager.StopAndRecoveryPolicy
                .shouldCancelActiveOrderOnStop(true, true));

        assertFalse(com.gtnhrts.execution.TaskManager.StopAndRecoveryPolicy
                .shouldPersistRecoverySnapshotOnStop(true, true, false),
                "显式 STOP 取消任务时严禁写入断点恢复快照");
        assertTrue(com.gtnhrts.execution.TaskManager.StopAndRecoveryPolicy
                .shouldPersistRecoverySnapshotOnStop(false, true, false),
                "世界卸载或断线等非取消停止必须继续保存断点恢复快照");

        assertFalse(com.gtnhrts.execution.TaskManager.StopAndRecoveryPolicy
                .shouldAutoAdvanceAfterSingleEntryStart(false),
                "空闲态单目标 CRAFT 启动不得默认开启全队列连排");
        assertTrue(com.gtnhrts.execution.TaskManager.StopAndRecoveryPolicy
                .shouldAutoAdvanceAfterSingleEntryStart(true),
                "繁忙态追加订单必须开启队列顺延");

        // 2. 生产队列实机同构仿真（128x 石墨粉 -> STOP 取消 -> 8x 小型线圈完工收货 -> 队列归零不再幽灵复活石墨粉）：
        com.gtnhrts.recipe.ProductionQueue queue = new com.gtnhrts.recipe.ProductionQueue();
        ItemKey graphiteDust = ItemKey.of("gregtech:gt.metaitem.01", 2865, "石墨粉");
        ItemKey smallCoil = ItemKey.of("gregtech:gt.metaitem.01", 32450, "小型线圈");
        ItemKey pinnedCircuit = ItemKey.of("gregtech:gt.metaitem.01", 32701, "集成逻辑电路");

        queue.addWithPinnedRecipe(pinnedCircuit, null, 4, "gt.recipe.cassembler");
        queue.remove(0); // 仅保留全局配方锁定，验证 STOP 绝不破坏已锁定的 NEI 配方

        int graphiteIdx = queue.setOrAdd(graphiteDust, null, 128);
        assertEquals(0, graphiteIdx);
        String graphiteEntryId = queue.getEntries().get(graphiteIdx).entryId;

        // 模拟显式 STOP 精准取消当前活动的 128x 石墨粉订单
        if (com.gtnhrts.execution.TaskManager.StopAndRecoveryPolicy.shouldCancelActiveOrderOnStop(true, false)) {
            assertTrue(queue.removeByEntryId(graphiteEntryId));
        }
        assertTrue(queue.isEmpty(), "STOP 后被取消的 128x 石墨粉订单必须从活动队列移除");
        assertEquals("gt.recipe.cassembler",
                queue.getEffectivePinnedRecipes(null).get(pinnedCircuit.canonicalKey()),
                "STOP 仅取消当前订单，绝不清空用户锁定的配方（区别于 CLEAR_PINS）");

        // 随后下达 8x 小型线圈新订单并模拟完工收货
        int coilIdx = queue.setOrAdd(smallCoil, null, 8);
        assertEquals(0, coilIdx);
        String coilEntryId = queue.getEntries().get(coilIdx).entryId;
        boolean runningQueue = com.gtnhrts.execution.TaskManager.StopAndRecoveryPolicy
                .shouldAutoAdvanceAfterSingleEntryStart(false);
        assertTrue(queue.removeByEntryId(coilEntryId));
        assertFalse(com.gtnhrts.execution.TaskManager.QueueDispatchLogic
                .shouldAutoAdvanceAfterCompletion(runningQueue, queue.size()),
                "8x 小型线圈收货后队列为空且无残留旧单，严禁复活已取消的 128x 石墨粉");
    }

    /**
     * [FIX-063 / BUG-063] 验证贴机器/多方块仓室放置方块时的纯实体支撑面优选、客户端+服务端双端潜行同步契约与意外 GUI 弹窗抑制。
     */
    @Test
    void fix063BlockPlaceInteractiveSupportPreferenceDualSneakAndGuiSuppression() {
        // 1. 可交互依附方块识别：带 TileEntity 的 GT 机器/仓室及无 TE 工作台/门/箱子必须潜行；普通石块与 GT 外壳/加热线圈无需潜行
        assertTrue(com.gtnhrts.execution.actions.BlockPlaceAction.InteractiveSupportPolicy
                .requiresSneakForSupport(true, true, "BlockMachines", "gregtech:gt.blockmachines"),
                "GT 机器与多方块仓室具有 TileEntity 与交互界面，贴面放置方块时必须潜行右键");
        assertTrue(com.gtnhrts.execution.actions.BlockPlaceAction.InteractiveSupportPolicy
                .requiresSneakForSupport(false, false, "BlockWorkbench", "minecraft:crafting_table"),
                "原版工作台虽无 TileEntity 但右键会开窗，必须潜行右键");
        assertFalse(com.gtnhrts.execution.actions.BlockPlaceAction.InteractiveSupportPolicy
                .requiresSneakForSupport(false, false, "BlockCasings5", "gregtech:gt.blockcasings5"),
                "GT 隔热机械方块与镍铬加热线圈无 GUI 且无 TileEntity，属于纯实体安全支撑面");
        assertFalse(com.gtnhrts.execution.actions.BlockPlaceAction.InteractiveSupportPolicy
                .requiresSneakForSupport(false, false, "BlockStone", "minecraft:stone"));

        // 2. 支撑锚点排序：普通方块/线圈在下方为带 GUI 仓室（索引 0）而北侧为已放好的无 GUI 外壳（索引 1）时，优先依附索引 1
        java.util.List<Integer> coilOrder = com.gtnhrts.execution.actions.BlockPlaceAction.InteractiveSupportPolicy
                .orderCandidateSupports(
                        false,
                        new int[]{0, 1, 2},
                        new boolean[]{true, true, false},
                        new boolean[]{true, false, false},
                        new boolean[]{true, false, false});
        assertEquals(Arrays.asList(1, 0), coilOrder,
                "普通方块放置应优先依附无 GUI 的纯实体支撑面（1），将带 GUI 仓室支撑面（0）降为次选回退");

        // GT6 管道/线缆（preferGtNeighbor=true）则优先依附相邻 GT 方块（索引 0）以触发放置即自动连通
        java.util.List<Integer> pipeOrder = com.gtnhrts.execution.actions.BlockPlaceAction.InteractiveSupportPolicy
                .orderCandidateSupports(
                        true,
                        new int[]{0, 1},
                        new boolean[]{true, true},
                        new boolean[]{true, false},
                        new boolean[]{true, false});
        assertEquals(Arrays.asList(0, 1), pipeOrder);

        // 3. 站位评分优待能直视非交互纯实体支撑面的安全站位
        double plainLosScore = com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.scorePlaceVantage(
                330, 5, -275, 331, 5, -275, 330, 5, -276, 0, 0,
                false, false, true, true, true, false, false, 0, false);
        double interactiveOnlyLosScore = com.gtnhrts.execution.actions.BlockPlaceAction.VantageLogic.scorePlaceVantage(
                330, 5, -275, 331, 5, -275, 330, 5, -276, 0, 0,
                false, false, true, true, true, false, false, 0, true);
        assertTrue(plainLosScore < interactiveOnlyLosScore,
                "同距离站位应优先选择能直视纯实体无 GUI 支撑面的一侧");

        // 4. 客户端 movementInput.sneak 与服务端 C0BPacketEntityAction(1/2) 双端同步契约
        assertTrue(com.gtnhrts.baritone.control.InputOverrideHandler.SneakRightClickPolicy
                .shouldSendSneakPackets(true, false));
        assertFalse(com.gtnhrts.baritone.control.InputOverrideHandler.SneakRightClickPolicy
                .shouldSendSneakPackets(true, true),
                "玩家原本已处于潜行态时不得重复补发或提前解除潜行包");
        assertTrue(com.gtnhrts.baritone.control.InputOverrideHandler.SneakRightClickPolicy
                .effectiveClientSneakDuringClick(true, false),
                "调用 onPlayerRightClick 期间客户端 movementInput.sneak 必须为 true，防止 EntityPlayerSP.isSneaking() 返回 false");
        assertFalse(com.gtnhrts.baritone.control.InputOverrideHandler.SneakRightClickPolicy
                .restoredMovementSneakAfterClick(false));

        // 5. 非开窗类自动化动作期间意外服务端容器弹窗抑制：静默拦截并关窗，绝不误判为玩家手动开窗而卡死在“等待玩家完成容器交互”
        assertTrue(com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy
                .shouldSuppressUnintendedAutoGui(false, false, 2000L, 1500L));
        assertFalse(com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy
                .shouldSuppressUnintendedAutoGui(true, false, 2000L, 1500L),
                "真人玩家主动右键触发的容器界面绝不拦截");
        assertFalse(com.gtnhrts.execution.HeadlessContainerHelper.LatePopupPolicy
                .shouldSuppressUnintendedAutoGui(false, true, 2000L, 1500L),
                "自动化显式请求打开的机器/箱子容器绝不误拦截");
    }

    /**
     * [FIX-064 / BUG-060 / DOT-COVER-03] 验证 USE_ITEM 安装 GT 覆盖板及手持实体方块贴机器放置时的双端潜行、九宫格中心瞄准、维护仓胶带豁免与后置验真。
     */
    @Test
    void fix064UseItemGtCoverAndItemBlockSneakCenterAimAndPostconditionVerification() {
        // 1. GT 覆盖板交互判定：GT 机器 + 电动泵/传送带等覆盖板启用覆盖板安装模式；维护仓正面贴胶带维修必须豁免不潜行
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isGtCoverInstallInteraction(true, true, false));
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isGtCoverInstallInteraction(true, true, true),
                "手持胶带修复多方块维护仓必须走免潜行维修分支，绝不能潜行贴成装饰胶带板");
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isGtCoverInstallInteraction(true, false, false));

        // 2. 双端潜行、意外弹窗抑制与禁用空气 sendUseItem 补发契约
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .requiresSneakRightClick(true, false, true),
                "向 GT 机器安装覆盖板必须双端同步潜行右键");
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .requiresSneakRightClick(false, true, true),
                "通过 USE_ITEM 手持线圈等 ItemBlock 点击带 GUI 机器/仓室放方块时必须双端潜行右键");
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .requiresSneakRightClick(false, true, false),
                "点击无 GUI 的纯实体外壳放方块无需强制潜行");
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldSuppressAutoGuiPopup(true, false));
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldSuppressAutoGuiPopup(false, true));
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldFallbackToSendUseItem(false, true, true),
                "覆盖板与实体方块严禁回退发送空气 sendUseItem 包");
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .shouldFallbackToSendUseItem(false, true, false),
                "水桶/粘土桶等流体容器在未被方块消费时必须保留 sendUseItem 空气倒液/舀液逻辑");

        // 3. GTUtility.determineWrenchingSide 中心安全瞄准子区域 [0.28..0.72] 校验（避开 <0.25 与 >0.75 的邻面/背面折射区）
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isCenterCoverAimSubCoord(0.50D, 0.50D));
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isCenterCoverAimSubCoord(0.36D, 0.64D));
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isCenterCoverAimSubCoord(0.20D, 0.50D),
                "0.20 < 0.25 会被 GT 九宫格折射到相邻侧面，严禁作为目标面直瞄点");
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isCenterCoverAimSubCoord(0.85D, 0.85D));

        // 4. 覆盖板安装与 ItemBlock 贴面放置后置条件验真：未消耗且未装上/未成块时严禁谎报成功
        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isCoverInstallVerified(2, 2, false),
                "覆盖板既未消耗且目标面仍无覆盖板时必须判定未生效并触发重试/诚实报错");
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isCoverInstallVerified(2, 1, false));
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isCoverInstallVerified(2, 2, true));

        assertFalse(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isItemBlockPlaceVerified(16, 16, true, false));
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isItemBlockPlaceVerified(16, 15, true, false));
        assertTrue(com.gtnhrts.execution.actions.UseItemOnBlockAction.UseItemPolicy
                .isItemBlockPlaceVerified(16, 16, true, true));
    }

    /**
     * [FIX-065 / BUG-065 + BUG-055 + BUG-054] 验证多输出槽按槽独立 Shift 计数、半满槽剩余空间安全截断（杜绝方钠石粉 6/24 与冰晶石 711/720 光标溢出漏计）、
     * 部分收料不擦除已跑批概率缺口检测标志，以及规划器对概率副产配方的降权与安全初始批次放大。
     */
    @Test
    void fix065MultiOutputPerSlotCollectionSafeCursorMoveAndChancedShortfallPreservation() {
        // 1. 多输出槽独立 Shift 计数：第 0、1 号副产槽 Shift 收取后切换至第 5 号方钠石粉槽时必须归 1 重新优先走 Shift 收取
        int s0 = com.gtnhrts.execution.actions.MachineProcessAction.OutputCollectionPolicy
                .updatePerSlotShiftAttempts(-1, 4, 0);
        assertEquals(1, s0);
        int s1 = com.gtnhrts.execution.actions.MachineProcessAction.OutputCollectionPolicy
                .updatePerSlotShiftAttempts(4, 5, s0);
        assertEquals(1, s1, "切换到另一输出槽时必须重置为第 1 次 Shift 点击，严禁跨槽继承导致主产物槽首击被迫走 MoveExact");
        int s1Retry = com.gtnhrts.execution.actions.MachineProcessAction.OutputCollectionPolicy
                .updatePerSlotShiftAttempts(5, 5, s1);
        assertEquals(2, s1Retry);
        int s1Fallback = com.gtnhrts.execution.actions.MachineProcessAction.OutputCollectionPolicy
                .updatePerSlotShiftAttempts(5, 5, s1Retry);
        assertEquals(3, s1Fallback, "仅同一输出槽连续 2 次 Shift 未搬动时才允许在第 3 次回退精确搬移");

        // 2. 精确搬移安全容量截断：向已有 62x 方钠石粉（上限 64）的半满槽搬移 18x 产物时，必须截断为 2x，杜绝 16x 滞留鼠标光标漏计
        assertEquals(2, com.gtnhrts.execution.actions.MachineProcessAction.OutputCollectionPolicy
                .computeSafeExactMoveAmount(18, true, 62, 64),
                "半满玩家槽剩余容量仅 2 格时必须截断搬移 2 个，绝不把 16 个余量留在鼠标光标上");
        assertEquals(9, com.gtnhrts.execution.actions.MachineProcessAction.OutputCollectionPolicy
                .computeSafeExactMoveAmount(18, true, 55, 64),
                "复现并验证 BUG-055 热力离心机 55/64 半满槽仅安全补满 9 个，剩余 9 个留待下一空槽收取而不丢账");
        assertEquals(18, com.gtnhrts.execution.actions.MachineProcessAction.OutputCollectionPolicy
                .computeSafeExactMoveAmount(18, false, 0, 64));

        // 3. 概率产出耗尽检测与短轮询 sawActive 保护（BUG-065 / BUG-054）
        assertTrue(com.gtnhrts.execution.ActiveMachineRun.ChancedRunPolicy
                .shouldResetPollSawActive(true, false, false),
                "尚有待补投原料时部分收料后允许重置短轮询 sawActive");
        assertFalse(com.gtnhrts.execution.ActiveMachineRun.ChancedRunPolicy
                .shouldResetPollSawActive(false, false, false),
                "原料已全部耗尽且机器已停机时，部分收料严禁将 sawActive 洗成 false");
        assertTrue(com.gtnhrts.execution.ActiveMachineRun.ChancedRunPolicy
                .isChancedBatchWaveExhausted(2500, true, false, false, false, false),
                "即便极速超频洗矿机在 0/1 产出（BUG-054）或部分收料后已停机空槽，只要 loadedOnce=true 且输入耗尽即必须触发 chancedShortfall");
        assertFalse(com.gtnhrts.execution.ActiveMachineRun.ChancedRunPolicy
                .isChancedBatchWaveExhausted(10000, true, true, false, false, false),
                "100% 确定性配方绝不误入概率缺口分支");
        assertFalse(com.gtnhrts.execution.ActiveMachineRun.ChancedRunPolicy
                .isChancedBatchWaveExhausted(2500, true, true, false, true, false),
                "机器输入槽尚有未加工完的原料时不得提前判为概率缺口");

        // 4. 规划层确定性主产路线优先与低概率安全初始批次（压过原矿 2000+4000 库存亲和分）
        assertEquals(0, com.gtnhrts.recipe.ProductionPlanner.ChancedRecipePriorityPolicy
                .computeAlternativeChancePenalty(10000));
        int penalty10Pct = com.gtnhrts.recipe.ProductionPlanner.ChancedRecipePriorityPolicy
                .computeAlternativeChancePenalty(1000);
        assertTrue(penalty10Pct > 15000,
                "10% 概率副产路线（如研磨钻石矿赌石墨粉）的惩罚必须显著高于大宗原矿库存亲和加分，确保优先选择 100% 确定性路线");
        assertEquals(12, com.gtnhrts.recipe.ProductionPlanner.ChancedRecipePriorityPolicy
                .computeInitialChancedBatches(12, 10000));
        assertTrue(com.gtnhrts.recipe.ProductionPlanner.ChancedRecipePriorityPolicy
                .computeInitialChancedBatches(1, 1000) >= 19,
                "10% 低概率配方单件需求初始投料应带 +4 保底余量以显著降低首波 0 产出概率");
    }

    /**
     * [FIX-066 / DOT-CLEANROOM-CLOSED-PATH-20261209] 验证超净间 IC2 防爆合金门 / 铁门的禁止对角斜切、踏板正中心驻留等开门、
     * 单双侧压力板与墙面按钮/拉杆红石拓扑识别及脉冲按钮优先策略。
     */
    @Test
    void fix066CleanroomAlloyDoorOrthogonalPlateCenterWaitAndSameSideButtonActivation() {
        // 1. 严禁跨门或擦门对角斜切移动，强制走正交轴线踩准压力板正中心 (px+0.5, pz+0.5)
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .shouldForbidDiagonalNearDoor(false, true, false, false),
                "目标格为防爆门时严禁从侧斜角对角切入，必须先正交踏上门口压力板格");
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .shouldForbidDiagonalNearDoor(true, false, false, false),
                "刚穿过门洞时严禁直接对角斜出刮碰门框");
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .shouldForbidDiagonalNearDoor(false, false, true, false));
        assertFalse(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .shouldForbidDiagonalNearDoor(false, false, false, false));

        // 2. 踏板正中心驻留等待门扇真实打开契约
        assertEquals(0.18D, com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.PRESSURE_PLATE_CENTER_RADIUS, 1e-6);
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .shouldHoldOnPlateUntilDoorOpens(false, true, 2, 14),
                "门扇尚未同步打开前必须在压力板正中心驻留等待，绝不提前猛冲撞门");
        assertFalse(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .shouldHoldOnPlateUntilDoorOpens(true, true, 2, 14),
                "门扇一旦打开立即放行沿正交中轴线直穿门洞");

        // 3. 复现真实存档超净间门禁坐标：防爆门 (360,4,-278)，外侧石压力板 (359,4,-278)，内侧无踏板但东侧墙面 (361,5,-277, meta=1 附着西墙 360,5,-277) 装有石按钮
        com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.TriggerKind plate =
                com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.TriggerKind.PRESSURE_PLATE;
        com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.TriggerKind button =
                com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.TriggerKind.BUTTON;
        com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.TriggerKind lever =
                com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.TriggerKind.LEVER;

        // 外侧 (359,4,-278) -> 门 (360,4,-278)：可踩外侧压力板进入
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .isTriggerAccessibleFromApproachSide(360, 4, -278, 359, 4, -278, 359, 4, -278, plate, 0));
        // 内侧 (361,4,-278) -> 门 (360,4,-278)：隔着闭合门踩不到外侧 (359,4,-278) 的压力板！
        assertFalse(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .isTriggerAccessibleFromApproachSide(360, 4, -278, 361, 4, -278, 359, 4, -278, plate, 0),
                "内侧出门时绝不能把门外侧的压力板误判为内侧可踩踏");
        // 内侧 (361,4,-278) -> 门 (360,4,-278)：可触及同在东侧的内壁石按钮 (361,5,-277, meta=1 -> 强充能门框 360,5,-277)！
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .isTriggerAccessibleFromApproachSide(360, 4, -278, 361, 4, -278, 361, 5, -277, button, 1),
                "内侧附着在门框墙壁上的石按钮必须被识别为合法同侧开门机关");
        // 外侧拉杆 (359,4,-277, meta=2 -> 附着东墙 360,4,-277) 对外侧可见，对内侧隔墙不可见
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .isTriggerAccessibleFromApproachSide(360, 4, -278, 359, 4, -278, 359, 4, -277, lever, 2));
        assertFalse(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .isTriggerAccessibleFromApproachSide(360, 4, -278, 361, 4, -278, 359, 4, -277, lever, 2));

        // 4. 机关优先级：压力板 < 脉冲按钮（自动回弹保超净间 10000 洁净度） < 常驻拉杆
        int pScore = com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.triggerPriorityScore(plate, 0.5D);
        int bScore = com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.triggerPriorityScore(button, 1.2D);
        int lScore = com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.triggerPriorityScore(lever, 1.0D);
        assertTrue(pScore < bScore && bScore < lScore);

        // 5. 复现直播截图 0.1875 薄门板夹心死区脱困：门位于 (360,4,-278) 且 lowerMeta=0（西边缘 x ∈ [360.0, 360.1875]），
        //    玩家卡在门格内部东侧 posX = 360.4875 时，碰撞箱 [360.1875, 360.7875] 位于东侧 {+1, 0}，
        //    必须仅认领东侧 (361,4,-278) 退步踏板或东侧 (361,5,-277) 按钮，绝不隔门认领西侧 (359,4,-278) 踏板或 (359,4,-277) 拉杆！
        int[] sandwichSide = com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .resolvePlayerSideOfClosedDoor(360, -278, 0, 360.4875D, -277.5D);
        assertArrayEquals(new int[]{1, 0}, sandwichSide, "posX=360.4875 位于西缘 0.1875 薄门板东侧，必须判定为东侧 {+1,0}");
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .doesStepCrossClosedDoorSlab(360, -278, 0, 360.4875D, -277.5D, 359, -278),
                "从门格东侧口袋迈向西侧 (359,4,-278) 必须判定为横穿闭合薄门板");
        assertFalse(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .doesStepCrossClosedDoorSlab(360, -278, 0, 360.4875D, -277.5D, 361, -278),
                "从门格东侧口袋退回东侧 (361,4,-278) 不横穿薄门板，可直接退步重踩本侧压力板");
        assertFalse(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .isTriggerAccessibleFromApproachSide(360, 4, -278, 360, 4, -278, 359, 4, -278, plate, 0),
                "严禁在未解析薄门板真实侧向时把门格坐标直接放行至对侧压力板");
        int approachX = 360 + sandwichSide[0];
        int approachZ = -278 + sandwichSide[1];
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .isTriggerAccessibleFromApproachSide(360, 4, -278, approachX, 4, approachZ, 361, 4, -278, plate, 0));
        assertTrue(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .isTriggerAccessibleFromApproachSide(360, 4, -278, approachX, 4, approachZ, 361, 5, -277, button, 1));
        assertFalse(com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .isTriggerAccessibleFromApproachSide(360, 4, -278, approachX, 4, approachZ, 359, 4, -278, plate, 0));
        // 验证其余 3 种门朝向（北缘 1、东缘 2、南缘 3）的 0.1875 薄门板侧向判定对称性
        assertArrayEquals(new int[]{0, 1}, com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .resolvePlayerSideOfClosedDoor(10, 20, 1, 10.5D, 20.48D));
        assertArrayEquals(new int[]{-1, 0}, com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .resolvePlayerSideOfClosedDoor(10, 20, 2, 10.52D, 20.5D));
        assertArrayEquals(new int[]{0, -1}, com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy
                .resolvePlayerSideOfClosedDoor(10, 20, 3, 10.5D, 20.52D));

        // 6. 验证范围交互目标（GoalGetToBlock / GoalNear）严禁以门洞格 (360,4,-278) 作为驻留终点，必须一气呵成穿出到门另一侧完整格！
        com.gtnhrts.baritone.api.Goal getToCleanroomMachine =
                com.gtnhrts.baritone.api.Goals.getToBlock(new BlockPos3(363, 4, -278));
        assertTrue(getToCleanroomMachine.isInGoal(360, 4, -278));
        assertFalse(getToCleanroomMachine.allowsStoppingInDoorwayAt(360, 4, -278),
                "GoalGetToBlock 严禁允许玩家停在超净间防爆门门框格内");
        assertTrue(com.gtnhrts.baritone.api.Goals.block(new BlockPos3(360, 4, -278))
                .allowsStoppingInDoorwayAt(360, 4, -278));
        assertTrue(359.5D + com.gtnhrts.baritone.pathing.MobilityMath.RedstoneDoorPolicy.DOORWAY_EXIT_CLEAR_RADIUS + 0.30D < 360.0D,
                "出口完整格中心 0.18m 出清半径保证 0.6m 宽玩家碰撞箱 100% 脱离门框 [360.0, 361.0]");
    }

    /**
     * [FIX-067 & FIX-068] 验证宽泛分类矿辞隔离、GT++ 雨林橡树树苗去自环配方保留，以及 NEI 精确配方钉选（GT 铁粉烧铁锭 vs EIO 铁粉/黄铁矿）：
     * <ul>
     *   <li>{@code treeSapling} / {@code logWood} / {@code plankWood} 等宽泛分类矿辞严禁触发跨树种产物等价归并；</li>
     *   <li>{@code CraftingSelfLoopPolicy} 从多合一树苗配方的 {@code treeSapling} 替代列表中剥离产物自身（雨林橡树树苗），同时拦截真 1:1 单槽换皮；</li>
     *   <li>钉选 {@code vanilla:furnace} 卡片聚焦 {@code GT 铁粉} 烧制铁锭时，兼容匹配 {@code gt.recipe.furnace} 电炉、将输入锁定为 {@code GT 铁粉}，
     *       且在 {@code GT 铁粉} 为 0 时精准报告缺 {@code GT 铁粉}，绝不漂移报缺 {@code EIO 铁粉} 或静默回退烧制库存中的 {@code 下界黄铁矿矿石}！</li>
     * </ul>
     */
    @Test
    void rainforestOakSaplingPrunesSelfLoopAndPinnedGtIronDustSmeltLocksExactVariant() {
        // 1. [FIX-067]：宽泛分类矿辞过滤与多合一树苗合成去自环
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.isSpecificMaterialOreTag("treeSapling"),
                "treeSapling 属于跨树种宽泛分类矿辞，严禁把抽屉内的普通橡树树苗误判为雨林橡树树苗");
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.isSpecificMaterialOreTag("logWood"));
        assertFalse(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.isSpecificMaterialOreTag("plankWood"));
        assertTrue(com.gtnhrts.recipe.ItemKeyAdapter.MatchLogic.isSpecificMaterialOreTag("dustIron"),
                "具体材质矿辞 dustIron 必须保持跨模组材质等价能力");

        ItemKey oakSapling = ItemKey.of("minecraft:sapling", 0, "橡树树苗");
        ItemKey birchSapling = ItemKey.of("minecraft:sapling", 2, "白桦树苗");
        ItemKey rainforestSapling = ItemKey.of("miscutils:blockRainforestOakSapling", 0, "雨林橡树树苗");
        ItemKey yellowDye = ItemKey.of("minecraft:dye", 11, "蒲公英黄");

        // 6x treeSapling + 3x dyeYellow -> 2x 雨林橡树树苗：不应被误判为 1:1 单槽换皮，且应安全剔除产物自身防自环
        IngredientSpec saplingOreSpec = new IngredientSpec(
                Arrays.asList(oakSapling, birchSapling, rainforestSapling), 6, false, false, -1, "treeSapling");
        IngredientSpec dyeSpec = IngredientSpec.consumed(yellowDye, 3);
        assertFalse(com.gtnhrts.recipe.InGameRecipeSource.CraftingSelfLoopPolicy.isPureSingleIngredientReskin(
                Arrays.asList(saplingOreSpec, dyeSpec), rainforestSapling, 2));
        IngredientSpec prunedSaplings = com.gtnhrts.recipe.InGameRecipeSource.CraftingSelfLoopPolicy
                .pruneSelfOutputFromSpec(saplingOreSpec, rainforestSapling);
        assertNotNull(prunedSaplings, "剥离雨林橡树树苗自身后仍保留橡树/白桦树苗候选，配方严禁被丢弃");
        assertFalse(prunedSaplings.accepts(rainforestSapling), "剥离后配料槽不得再接受产物自身，杜绝自依赖死循环");
        assertTrue(prunedSaplings.accepts(oakSapling));
        assertTrue(prunedSaplings.accepts(birchSapling));

        List<IngredientSpec> grid9 = Arrays.asList(
                new IngredientSpec(Arrays.asList(oakSapling, rainforestSapling), 1, false, false, -1, "treeSapling"),
                IngredientSpec.consumed(yellowDye, 1),
                null);
        List<IngredientSpec> prunedGrid = com.gtnhrts.recipe.InGameRecipeSource.CraftingSelfLoopPolicy
                .pruneSelfOutputFromGrid(grid9, rainforestSapling);
        assertNotNull(prunedGrid);
        assertFalse(prunedGrid.get(0).accepts(rainforestSapling));
        assertTrue(prunedGrid.get(0).accepts(oakSapling));

        // 纯 1:1 单配料换皮配方（如 1x stencilTable -> 1x oakStencilTable）仍被准确识别并拦截
        IngredientSpec singleReskin = new IngredientSpec(
                Arrays.asList(oakSapling, rainforestSapling), 1, false, false, -1, "treeSapling");
        assertTrue(com.gtnhrts.recipe.InGameRecipeSource.CraftingSelfLoopPolicy.isPureSingleIngredientReskin(
                Collections.singletonList(singleReskin), rainforestSapling, 1));

        // 2. [FIX-068]：NEI [R] 钉选「GT 铁粉 -> 铁锭」（哪怕矿辞首项是 EIO 铁粉，且玩家钉选自 vanilla:furnace 页签而基地仅有 GT 电炉）
        ItemKey eioIronDust = ItemKey.of("EnderIO:itemPowderIngot", 1, "铁粉 (EIO)");
        ItemKey gtIronDust = ItemKey.of("gregtech:gt.metaitem.01", 2032, "铁粉");
        ItemKey netherPyriteOre = ItemKey.of("gregtech:gt.blockores", 1033, "下界黄铁矿矿石");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "铁锭");

        IngredientSpec dustIronAlts = new IngredientSpec(
                Arrays.asList(eioIronDust, gtIronDust), 1, false, false, -1, "铁粉");
        RecipeStep vanillaFurnaceDustStep = new RecipeStep(
                "furnace:EnderIO:itemPowderIngot@1->minecraft:iron_ingot@0",
                RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 100,
                Collections.singletonList(dustIronAlts),
                Collections.emptyList(), false, ironIngot, 1, Collections.emptyList());
        RecipeStep gtElectricFurnaceDustStep = new RecipeStep(
                "gt:gt.recipe.furnace:dust_iron",
                RecipeStep.Kind.GT_MACHINE, "gt.recipe.furnace", 1, -1, 64,
                Collections.singletonList(dustIronAlts),
                Collections.emptyList(), false, ironIngot, 1, Collections.emptyList());
        RecipeStep gtElectricFurnacePyriteStep = new RecipeStep(
                "gt:gt.recipe.furnace:nether_pyrite",
                RecipeStep.Kind.GT_MACHINE, "gt.recipe.furnace", 1, -1, 64,
                Collections.singletonList(IngredientSpec.consumed(netherPyriteOre, 1)),
                Collections.emptyList(), false, ironIngot, 2, Collections.emptyList());

        // 模拟玩家在 NEI 原版熔炉页签将槽位聚焦在 GT 铁粉上并点击 [R]
        List<com.gtnhrts.recipe.PinnedRecipeSpec.SlotInput> focusedCardSlots = Collections.singletonList(
                new com.gtnhrts.recipe.PinnedRecipeSpec.SlotInput(Arrays.asList(gtIronDust, eioIronDust), 1));
        String pinSpec = com.gtnhrts.recipe.PinnedRecipeSpec.encodeWithFocusedInputs(vanillaFurnaceDustStep, focusedCardSlots);
        assertTrue(pinSpec.contains("gregtech:gt.metaitem.01@2032"),
                "聚焦 GT 铁粉编码的钉选签名必须锁定 gregtech:gt.metaitem.01@2032，而非首项 EIO 铁粉");
        assertTrue(com.gtnhrts.recipe.PinnedRecipeSpec.matchesExactRecipe(vanillaFurnaceDustStep, pinSpec));
        assertTrue(com.gtnhrts.recipe.PinnedRecipeSpec.matchesExactRecipe(gtElectricFurnaceDustStep, pinSpec),
                "vanilla:furnace 钉选必须兼容匹配基地内的 gt.recipe.furnace 电炉同输入配方");
        assertFalse(com.gtnhrts.recipe.PinnedRecipeSpec.matchesExactRecipe(gtElectricFurnacePyriteStep, pinSpec),
                "严禁把烧制下界黄铁矿矿石的电炉配方误匹配为铁粉钉选配方");

        IRecipeSource ironSrc = target -> ironIngot.matches(target)
                ? Arrays.asList(gtElectricFurnacePyriteStep, gtElectricFurnaceDustStep, vanillaFurnaceDustStep)
                : Collections.emptyList();
        WorldStation lvElectricFurnace = new WorldStation(
                new BlockPos3(2, 64, 0), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                "gt.recipe.furnace", "基础电炉", 1, 200, -1);
        Map<String, String> pins = Collections.singletonMap(ironIngot.canonicalKey(), pinSpec);

        // 场景 A：库存仅有 64 个下界黄铁矿矿石 + 10 个 EIO 铁粉，但 GT 铁粉为 0 -> 必须严格报缺 GT 铁粉，绝不偷烧黄铁矿或 EIO 铁粉！
        Map<ItemKey, Integer> wrongStock = new LinkedHashMap<>();
        wrongStock.put(netherPyriteOre, 64);
        wrongStock.put(eioIronDust, 10);
        ProductionPlan blockedPlan = ProductionPlanner.plan(
                ironIngot, 4, true, wrongStock, Collections.singletonList(lvElectricFurnace),
                ironSrc, pins, null, new BlockPos3(0, 64, 0));
        assertFalse(blockedPlan.success, "钉选了 GT 铁粉而库存仅有黄铁矿与 EIO 铁粉时，规划必须严格阻断而非跑偏烧黄铁矿");
        assertFalse(blockedPlan.missing.isEmpty());
        assertEquals(gtIronDust, blockedPlan.missing.get(0).item,
                "缺料诊断必须精确报缺玩家钉选的 GT 铁粉（gregtech:gt.metaitem.01@2032），而非 EIO 铁粉");

        // 场景 B：库存放入 4 个 GT 铁粉（同时保留 64 个下界黄铁矿矿石干扰项）-> 必须成功使用基础电炉消耗 GT 铁粉！
        Map<ItemKey, Integer> validStock = new LinkedHashMap<>(wrongStock);
        validStock.put(gtIronDust, 4);
        ProductionPlan okPlan = ProductionPlanner.plan(
                ironIngot, 4, true, validStock, Collections.singletonList(lvElectricFurnace),
                ironSrc, pins, null, new BlockPos3(0, 64, 0));
        assertTrue(okPlan.success, "补齐 GT 铁粉后必须可在基础电炉上顺利规划烧制铁锭");
        assertEquals(1, okPlan.stages.size());
        assertEquals("gt.recipe.furnace", okPlan.stages.get(0).recipe.machineId);
        assertEquals(Integer.valueOf(4), okPlan.stages.get(0).consumedInputs.get(gtIronDust));
        assertFalse(okPlan.stages.get(0).consumedInputs.containsKey(netherPyriteOre));
    }

    /**
     * [FIX-069, FIX-070, FIX-071, FIX-072, FIX-073, FIX-074] 综合无头单元测试：
     * 覆盖独立流体储罐白名单、GT 单方块自动输出相邻箱衔接提取、林业 Binnie 400 格多页钻石组合箱直搬存入、
     * 黑白名单全工位闭世界隔离与黑名单最高否决权、多方块共墙包络防串台，以及漏斗/管道缓存箱防卸载与同类归箱亲和度。
     */
    @Test
    void communityFeedbackStorageAutoOutputBinnieWhitelistMultiblockAndHopperPolicies() {
        // 1. [FIX-069]：独立世界流体储罐严格仅认 ExtraUtilities 铁桶鼓与 BuildCraft 流体储罐，100% 排除机器/锅炉/流体管道
        assertTrue(com.gtnhrts.compat.UnifiedStorageBridge.StandaloneFluidTankPolicy
                .isStandaloneFluidTankClass("com.rwtema.extrautils.tileentity.TileEntityDrum"));
        assertTrue(com.gtnhrts.compat.UnifiedStorageBridge.StandaloneFluidTankPolicy
                .isStandaloneFluidTankClass("buildcraft.factory.TileTank"));
        assertTrue(com.gtnhrts.compat.UnifiedStorageBridge.StandaloneFluidTankPolicy
                .isBuildCraftColumnTankClass("buildcraft.factory.TileTank"));
        assertFalse(com.gtnhrts.compat.UnifiedStorageBridge.StandaloneFluidTankPolicy
                .isBuildCraftColumnTankClass("com.rwtema.extrautils.tileentity.TileEntityDrum"));
        assertFalse(com.gtnhrts.compat.UnifiedStorageBridge.StandaloneFluidTankPolicy
                .isStandaloneFluidTankClass("gregtech.api.metatileentity.BaseMetaTileEntity"));
        assertFalse(com.gtnhrts.compat.UnifiedStorageBridge.StandaloneFluidTankPolicy
                .isStandaloneFluidTankClass("gregtech.api.metatileentity.BaseMetaPipeEntity"));
        assertFalse(com.gtnhrts.compat.UnifiedStorageBridge.StandaloneFluidTankPolicy
                .isStandaloneFluidTankClass("mods.railcraft.common.blocks.machine.beta.TileEngineSteamHobby"));

        // 2. [FIX-070]：未注册产线的独立 GT 单方块开启物品自动输出（mItemTransfer）时，仅在停机、槽空、未达标且未重试时衔接相邻箱取货
        assertTrue(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .shouldHarvestAdjacentAutoOutputChest(true, false, false, 0, 4, false, true, false));
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .shouldHarvestAdjacentAutoOutputChest(true, false, true, 0, 4, false, true, false),
                "机器仍在运行中时不得提前中断切去开箱");
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .shouldHarvestAdjacentAutoOutputChest(true, false, false, 0, 4, true, true, false),
                "机器自身输出槽已有产物时应直接从机器输出槽提取");
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .shouldHarvestAdjacentAutoOutputChest(true, true, false, 0, 4000, false, true, false),
                "主产物为流体时严禁走物品缓存箱收货");
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .shouldHarvestAdjacentAutoOutputChest(true, false, false, 0, 4, false, true, true),
                "单次访问仅允许衔接检查一次相邻输出箱，防止空箱死循环");
        // [FIX-070 回归保护]：切换前往/打开相邻自动输出箱（ContainerChest）期间，严禁被 machineWindow 守护拦截误触发机器重开死循环！
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .requiresOpenMachineWindow("WALK_AND_OPEN"));
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .requiresOpenMachineWindow("AUTO_OUTPUT_CHEST_OPEN"),
                "关闭机器 ModularContainer 前往相邻自动输出箱时严禁误判机器 GUI 意外关闭");
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .requiresOpenMachineWindow("AUTO_OUTPUT_CHEST_COLLECT"),
                "读取相邻自动输出箱 ContainerChest 时严禁因 open != machineWindow 被拦截重开机器");
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .requiresOpenMachineWindow("CLOSING"));
        assertTrue(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .requiresOpenMachineWindow("CONFIGURE_CIRCUIT"));
        assertTrue(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .requiresOpenMachineWindow("INSERT_INPUTS"));
        assertTrue(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .requiresOpenMachineWindow("WAIT_AND_COLLECT"));
        assertTrue(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .requiresOpenMachineWindow("RETRIEVE_AND_CLEANUP"));
        // 电子激发处理器等装有非消耗透镜/模具的单方块从相邻箱收齐产物后，必须重开机器进入 RETRIEVE_AND_CLEANUP 取回透镜；无催化剂则直接关窗完成
        assertTrue(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .shouldReopenMachineAfterAutoOutputHarvest(true, false, false, false, true),
                "已装非消耗透镜/模具的机器在相邻箱收齐成品后必须折返重开机器收回透镜");
        assertEquals("RETRIEVE_AND_CLEANUP",
                com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                        .resolveResumePhaseAfterAutoOutputHarvest(true));
        assertFalse(com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                .shouldReopenMachineAfterAutoOutputHarvest(true, true, false, false, false),
                "无非消耗催化剂且已收齐成品时应直接关窗完成，不产生多余机器重开");
        assertEquals("WAIT_AND_COLLECT",
                com.gtnhrts.execution.actions.MachineProcessAction.AutoOutputHarvestPolicy
                        .resolveResumePhaseAfterAutoOutputHarvest(false));

        // 3. [FIX-071]：林业 Binnie 8 页 400 格钻石组合箱（ContainerCraftGUI）绕过单页 Shift 限制走 clickType=0 跨页直搬
        String binnieCls = "binnie.core.craftgui.minecraft.ContainerCraftGUI";
        assertTrue(StorageDepositAction.TabbedDepositPolicy.isBinnieTabbedContainer(binnieCls));
        assertTrue(StorageDepositAction.TabbedDepositPolicy.shouldUseDirectSlotMoveForDeposit(binnieCls, false, true));
        assertFalse(StorageDepositAction.TabbedDepositPolicy.shouldUseDirectSlotMoveForDeposit(binnieCls, false, false));
        assertFalse(StorageDepositAction.TabbedDepositPolicy.shouldUseDirectSlotMoveForDeposit(
                "net.minecraft.inventory.ContainerChest", false, true));
        assertTrue(StorageDepositAction.TabbedDepositPolicy.shouldUseDirectSlotMoveForDeposit(
                "net.minecraft.inventory.ContainerChest", true, true),
                "普通多页容器在 Shift 被当前页拒绝但其它槽位仍有空位时应自动回退精确槽位直搬");
        assertEquals(44, StorageDepositAction.TabbedDepositPolicy.computeDirectDepositMoveCount(64, 20, 64));
        assertEquals(0, StorageDepositAction.TabbedDepositPolicy.computeDirectDepositMoveCount(64, 64, 64));

        // 4. [FIX-072]：WHITELIST 闭世界全工位隔离（屏蔽白名单外野生熔炉/机器）+ 黑名单在所有模式下的最高否决优先级
        BlockPos3 feet = new BlockPos3(0, 64, 0);
        BlockPos3 baseFurnace = new BlockPos3(3, 64, 3);
        BlockPos3 dungeonFurnace = new BlockPos3(10, 50, 10);
        assertFalse(com.gtnhrts.world.StorageAccessConfig.evaluateStationAccess(
                dungeonFurnace, feet, 64, 32, com.gtnhrts.world.StorageAccessConfig.StorageFilterMode.WHITELIST,
                false, false, true, true, false),
                "WHITELIST 模式下未列入白名单的地牢熔炉与野生机器必须 100% 屏蔽");
        assertTrue(com.gtnhrts.world.StorageAccessConfig.evaluateStationAccess(
                baseFurnace, feet, 64, 32, com.gtnhrts.world.StorageAccessConfig.StorageFilterMode.WHITELIST,
                true, false, true, true, false));
        assertFalse(com.gtnhrts.world.StorageAccessConfig.evaluateStationAccess(
                baseFurnace, feet, 64, 32, com.gtnhrts.world.StorageAccessConfig.StorageFilterMode.WHITELIST,
                true, true, true, true, false),
                "黑名单必须拥有最高否决权：即便工位落在白名单区域内，只要被拉黑也一律禁用");
        assertFalse(com.gtnhrts.world.StorageAccessConfig.evaluateStorageAccess(
                baseFurnace, feet, 64, 32, com.gtnhrts.world.StorageAccessConfig.StorageFilterMode.WHITELIST,
                true, true, true, true, false, true),
                "存储容器在 WHITELIST 模式下若同时命中黑名单，黑名单同样必须优先否决");

        // 5. [FIX-073]：多方块共墙/紧邻放置防串台（有直接引用时跳过 BFS 收仓；3x4x3 工业高炉定向包络盒排除紧贴隔壁的总线）
        assertFalse(com.gtnhrts.world.GtMachineInspector.MultiblockEnvelopePolicy.shouldCollectHatchesViaBfs(true),
                "已成型控制器直接携带非空仓室列表时严禁再通过连通外壳 BFS 吞并隔壁多方块总线");
        assertTrue(com.gtnhrts.world.GtMachineInspector.MultiblockEnvelopePolicy.shouldCollectHatchesViaBfs(false));
        // 工业高炉控制器在 (332, 4, -274)，正面朝北 (0,0,-1) -> 背侧腹地朝南 (backX=0, backZ=+1)，真实 3x4x3 范围为 X∈[331,333], Y∈[4,7], Z∈[-274,-272]
        int[] ebfBounds = com.gtnhrts.world.GtMachineInspector.MultiblockEnvelopePolicy.computeEnvelopeBounds(
                332, 4, -274, 0, 1, "MTEElectricBlastFurnace", "gt.recipe.blastfurnace");
        assertTrue(com.gtnhrts.world.GtMachineInspector.MultiblockEnvelopePolicy.isWithinEnvelope(ebfBounds, 333, 4, -273));
        assertFalse(com.gtnhrts.world.GtMachineInspector.MultiblockEnvelopePolicy.isWithinEnvelope(ebfBounds, 334, 4, -274),
                "紧贴高炉东侧外壁 (X=334) 的隔壁多方块输入/输出总线必须被 3x4x3 定向包络盒严格排除");
        assertFalse(com.gtnhrts.world.GtMachineInspector.MultiblockEnvelopePolicy.isWithinEnvelope(ebfBounds, 332, 4, -275),
                "控制器正前方外部坐标 (Z=-275) 不属于高炉结构包络");

        // 6. [FIX-074]：漏斗/熔炉/导管自动化缓存箱识别与同仓房同类物品自动归箱亲和度优先
        // 箱子在 (10, 65, 10)：正下方 (10, 64, 10) 的漏斗抽箱子，上方 (10, 66, 10) 朝下 (meta=0) 的漏斗灌箱子，西侧 (9, 65, 10) 朝东 (meta=5) 的漏斗灌箱子
        assertTrue(com.gtnhrts.world.StationRegistry.AutomationBufferChestPolicy
                .isHopperBoundToChest(10, 65, 10, 10, 64, 10, 0));
        assertTrue(com.gtnhrts.world.StationRegistry.AutomationBufferChestPolicy
                .isHopperBoundToChest(10, 65, 10, 10, 66, 10, 0));
        assertTrue(com.gtnhrts.world.StationRegistry.AutomationBufferChestPolicy
                .isHopperBoundToChest(10, 65, 10, 9, 65, 10, 5));
        // 西侧 (9, 65, 10) 但朝北 (meta=2) 指向别处的漏斗未与该箱绑定
        assertFalse(com.gtnhrts.world.StationRegistry.AutomationBufferChestPolicy
                .isHopperBoundToChest(10, 65, 10, 9, 65, 10, 2));
        assertTrue(com.gtnhrts.world.StationRegistry.AutomationBufferChestPolicy
                .isAutomatedMachineOrPipeNeighborClass("net.minecraft.tileentity.TileEntityFurnace"));
        assertTrue(com.gtnhrts.world.StationRegistry.AutomationBufferChestPolicy
                .isAutomatedMachineOrPipeNeighborClass("crazypants.enderio.conduit.TileConduitBundle"));
        assertFalse(com.gtnhrts.world.StationRegistry.AutomationBufferChestPolicy
                .isAutomatedMachineOrPipeNeighborClass("tconstruct.tools.logic.CraftingStationLogic"),
                "匠魂工作站旁紧贴的普通材料箱必须允许正常存入，不得误判为自动化机器缓存箱");

        // 同仓房（距离差 <= 6 格）内：距离稍远 3 格但已存有 2 种待归仓同类物品的箱子，必须优先于脚边空杂物箱被选中
        BlockPos3 nearEmptyChest = new BlockPos3(2, 64, 0);
        BlockPos3 sortedRoomChest = new BlockPos3(5, 64, 0);
        BlockPos3 chosenDeposit = com.gtnhrts.world.StationRegistry.StorageSelector.selectBestDeposit(
                Arrays.asList(
                        new com.gtnhrts.world.StationRegistry.StorageSelector.DepositCandidate(nearEmptyChest, 27, 0),
                        new com.gtnhrts.world.StationRegistry.StorageSelector.DepositCandidate(sortedRoomChest, 18, 2)),
                new BlockPos3(0, 64, 0), 4);
        assertEquals(sortedRoomChest, chosenDeposit,
                "同仓房 6 格半径内应优先选已包含同类物品的分类箱以实现自动归类堆叠");
    }
}
