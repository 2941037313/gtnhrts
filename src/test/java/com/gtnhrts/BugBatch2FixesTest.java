package com.gtnhrts;

import com.gtnhrts.building.projection.ProjectionMath;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.navigation.pathing.PathExecutor;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.screen.LiquidOverlays;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 覆盖第 2 批全部 19 项用户反馈问题的无头回归测试套件。
 */
public class BugBatch2FixesTest {

    // ---- Bug #1：屏幕锁定仅拦截视角与世界交互，NEI / 任务书 / 模组 GUI 保持可交互 ----
    @Test
    void bug1ScreenLockAllowsNeiInventoryQuestAndModGuisWhileBlockingServerContainers() {
        // 非容器类的模组 / 任务书 / 暂停菜单 GUI 始终允许点击
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, false, false, "betterquesting.client.gui2.GuiQuestLines"));
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, false, false, "journeymap.client.ui.fullscreen.Fullscreen"));
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, false, false, "net.minecraft.client.gui.GuiIngameMenu"));
        // NEI 配方界面与承载 NEI 侧边栏的玩家背包界面允许点击
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, true, false, "net.minecraft.client.gui.inventory.GuiInventory"));
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, true, true, "codechicken.nei.recipe.GuiCraftingRecipe"));
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, true, false, "com.gtnhrts.ui.screen.LiquidCommanderScreen"));
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, true, false, "com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen"));
        // 独立数量选择悬浮层始终保持可交互
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(true, true, true, "net.minecraft.client.gui.inventory.GuiChest"));
        // 机器人当前打开的服务端容器界面（windowId != 0）仍受防误触保护
        assertFalse(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, true, true, "net.minecraft.client.gui.inventory.GuiChest"));
    }

    // ---- Bug #2：禁止“圆石 -> 烧成石头 -> 锻造锤砸回圆石”的库存自循环；凿子变体转换正常工作 ----
    @Test
    void bug2BlocksStockBackedCobblestoneSelfLoopAndUsesChiselForVariant() {
        ItemKey cobble = ItemKey.of("minecraft:cobblestone", 0, "圆石");
        ItemKey chiseledCobble = ItemKey.of("chisel:cobblestone", 3, "凿制圆石");
        ItemKey stone = ItemKey.of("minecraft:stone", 0, "石头");
        ItemKey hammer = ItemKey.of("gregtech:gt.metatool.01", 12, "锻造锤");
        ItemKey chiselTool = ItemKey.of("chisel:chisel", 0, "凿子");

        RecipeStep hammerToCobble = new RecipeStep("craft:hammer_cobble", RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(IngredientSpec.nonConsumedCatalyst(hammer), IngredientSpec.consumed(stone, 1)),
                Collections.emptyList(), false, cobble, 1, Collections.emptyList());
        RecipeStep smeltToStone = new RecipeStep("furnace:cobble_stone", RecipeStep.Kind.SMELTING,
                "vanilla:furnace", 0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(cobble, 1)),
                Collections.emptyList(), false, stone, 1, Collections.emptyList());
        RecipeStep chiselVariant = new RecipeStep("chisel:cobble_v3", RecipeStep.Kind.CHISEL,
                "chisel:chisel", 0, -1, 1,
                Arrays.asList(IngredientSpec.consumed(cobble, 1), IngredientSpec.nonConsumedCatalyst(chiselTool)),
                Collections.emptyList(), false, chiseledCobble, 1, Collections.emptyList());

        List<RecipeStep> recipes = Arrays.asList(hammerToCobble, smeltToStone, chiselVariant);
        IRecipeSource src = target -> {
            java.util.List<RecipeStep> out = new java.util.ArrayList<>();
            for (RecipeStep r : recipes) {
                if (r.primaryOutput.matches(target)) out.add(r);
            }
            return out;
        };

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(cobble, 64);
        stock.put(stone, 8);
        stock.put(hammer, 1);
        stock.put(chiselTool, 1);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "工作台"),
                WorldStation.vanillaFurnace(new BlockPos3(1, 64, 0)));

        // 1. 请求合成 32 个原版圆石时，绝不能把库存圆石烧成石头再用锤子砸回圆石！
        ProductionPlan selfLoopAttempt = ProductionPlanner.plan(cobble, 32, true, stock, stations, src);
        assertFalse(selfLoopAttempt.success,
                "Must NOT satisfy 32x Cobblestone via Cobblestone -> Furnace(Stone) -> Hammer(Cobblestone) self-loop!");

        // 2. 请求凿制 32 个雕纹圆石变体时，仅通过 1 个干净的 CHISEL 阶段即可完成！
        ProductionPlan chiselPlan = ProductionPlanner.plan(chiseledCobble, 32, true, stock, stations, src);
        assertTrue(chiselPlan.success, "Chiseling cobblestone variant should succeed cleanly: " + chiselPlan.summary);
        assertEquals(1, chiselPlan.stages.size());
        assertEquals(RecipeStep.Kind.CHISEL, chiselPlan.stages.get(0).recipe.kind);
    }

    // ---- Bug #3：手动输入数量同时支持半角数字、中文输入法全角数字以及键码兜底识别 ----
    @Test
    void bug3QuantityInputResolvesAsciiFullWidthAndKeyCodeDigits() {
        assertEquals('5', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('5', 0, false));
        assertEquals('7', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('\uFF17', 0, false));
        assertEquals('0', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('\uFF10', 0, false));
        assertEquals('3', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('\0', 4, false));  // KEY_3 = 4
        assertEquals('9', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('\0', 73, false)); // KEY_NUMPAD9 = 73
        assertEquals('\0', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('5', 6, true));   // 按住 Ctrl 时视为快捷键组合，不作为数字输入
    }

    // ---- Bug #4：缺料规划的诊断记录在任务移出队列后仍保留在 ProductionQueue 中供排查 ----
    @Test
    void bug4ProductionQueuePreservesLastDiagnosticPlanForTreeDisplay() {
        ProductionQueue q = ProductionQueue.get();
        q.clear();
        q.clearLastDiagnosticPlan();
        ItemKey missingItem = ItemKey.of("gregtech:gt.metaitem.01", 11308, "红石合金锭");
        ProductionPlan failed = ProductionPlanner.plan(missingItem, 4, true,
                Collections.emptyMap(), Collections.emptyList(), target -> Collections.emptyList());
        assertFalse(failed.success);
        ProductionQueue.QueueEntry qe = new ProductionQueue.QueueEntry(missingItem, null, 4);
        q.setLastDiagnosticPlan(qe, failed);

        assertNotNull(q.getLastDiagnosticEntry());
        assertEquals(missingItem, q.getLastDiagnosticEntry().target);
        assertEquals(4, q.getLastDiagnosticEntry().getCount());
        assertNotNull(q.getLastDiagnosticEntry().getLastPlan().rootTree);
        q.clearLastDiagnosticPlan();
    }

    // ---- Bug #6 & #13：多组（>64）及多物品多方块取料充分利用背包全部空闲槽位 ----
    @Test
    void bugs6And13ProjectionFetchPlannerFetchesOver64AndPiggybacksMultiblockParts() {
        ItemKey casing = ItemKey.of("gregtech:gt.blockcasings", 0, "青铜机械方块");
        ItemKey hatch = ItemKey.of("gregtech:gt.blockmachines", 10, "蒸汽输入仓");
        Map<ItemKey, Integer> extra = new LinkedHashMap<>();
        extra.put(hatch, 4);
        Map<ItemKey, Integer> chest = new LinkedHashMap<>();
        chest.put(casing, 256);
        chest.put(hatch, 8);

        Map<ItemKey, Integer> batch = TaskManager.ProjectionFetchPlanner.planBatchForContainer(
                casing, 200, 0, extra, Collections.emptyMap(), chest, 10);

        assertEquals(200, batch.get(casing), "Must fetch all 200 blocks (>64 cap!) in one trip when slots permit");
        assertEquals(4, batch.get(hatch), "Must piggyback multiblock hatches in the same trip");
    }

    // ---- Bug #7 & #8：128 个水泥自动拆分为 <=18 槽位的多波次合成，并通过水源循环复用空粘土桶 ----
    @Test
    void bugs7And8Cement128ChunksForInventorySlotsAndRecyclesSmallBucketPool() {
        ItemKey cement = ItemKey.of("gtnh:cement", 0, "水泥");
        ItemKey sand = ItemKey.of("minecraft:sand", 0, "沙子");
        ItemKey clayDust = ItemKey.of("gregtech:gt.metaitem.01", 2805, "黏土粉");
        ItemKey gravel = ItemKey.of("minecraft:gravel", 0, "沙砾");
        ItemKey waterClayBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketWater", 0, "水黏土桶");
        ItemKey emptyClayBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "烧制黏土桶");

        // 单批配方：3 沙子 + 2 粘土粉 + 3 砂砾 + 1 粘土水桶 -> 4 水泥 + 返还 1 空粘土桶
        RecipeStep cementCraft = new RecipeStep("craft:cement", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 1,
                Arrays.asList(
                        IngredientSpec.consumed(sand, 3),
                        IngredientSpec.consumed(clayDust, 2),
                        IngredientSpec.consumed(gravel, 3),
                        IngredientSpec.consumed(waterClayBucket, 1)),
                Collections.emptyList(), false, cement, 4,
                Collections.singletonList(new RecipeStep.ItemAmount(emptyClayBucket, 1)));

        RecipeStep waterFill = new RecipeStep("water:clay_bucket", RecipeStep.Kind.WATER_FILL,
                "gtnhrts:water_source", 0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(emptyClayBucket, 1)),
                Collections.emptyList(), false, waterClayBucket, 1, Collections.emptyList());

        List<RecipeStep> recipes = Arrays.asList(cementCraft, waterFill);
        IRecipeSource src = target -> {
            java.util.List<RecipeStep> out = new java.util.ArrayList<>();
            for (RecipeStep r : recipes) {
                if (r.primaryOutput.matches(target)) out.add(r);
            }
            return out;
        };

        List<WorldStation> stations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "工作台"),
                WorldStation.waterSource(new BlockPos3(2, 64, 0)));

        // 场景 A（Bug #8）：箱子内已有 32 桶装满水的粘土桶 -> 必须每轮最多取 4 桶！
        Map<ItemKey, Integer> stockFull = new LinkedHashMap<>();
        stockFull.put(sand, 96);
        stockFull.put(clayDust, 64);
        stockFull.put(gravel, 96);
        stockFull.put(waterClayBucket, 32);

        ProductionPlan planFull = ProductionPlanner.plan(cement, 128, true, stockFull, stations, src);
        assertTrue(planFull.success, "128x Cement with 32 buckets must plan cleanly: " + planFull.summary);
        assertEquals(8, planFull.stages.size());
        assertTrue(planFull.stages.stream().allMatch(s -> s.batches == 4 && s.recipe == cementCraft));
        for (ProductionPlan.PlannedStage st : planFull.stages) {
            int slots = ProductionPlanner.estimateStageInputSlots(st.recipe, st.batches);
            assertTrue(slots <= ProductionPlanner.MAX_INVENTORY_SLOTS_PER_STAGE,
                    "Each wave must fit within 18 inventory slots, got " + slots + " for " + st);
        }

        // 场景 B（Bug #7）：仅有 4 个空粘土桶 + 无限水源 -> 每次打四桶水，循环 8 次完成 128 个水泥合成！
        Map<ItemKey, Integer> stockReusable = new LinkedHashMap<>();
        stockReusable.put(sand, 96);
        stockReusable.put(clayDust, 64);
        stockReusable.put(gravel, 96);
        stockReusable.put(emptyClayBucket, 4);

        ProductionPlan planRecycle = ProductionPlanner.plan(cement, 128, true, stockReusable, stations, src);
        assertTrue(planRecycle.success, "128x Cement with ONLY 4 empty clay buckets + water source must succeed: " + planRecycle.summary);
        long waterWaves = planRecycle.stages.stream()
                .filter(s -> s.recipe.kind == RecipeStep.Kind.WATER_FILL).count();
        long craftWaves = planRecycle.stages.stream()
                .filter(s -> s.recipe.primaryOutput.equals(cement)).count();
        assertEquals(8, waterWaves);
        assertEquals(8, craftWaves);
        for (int i = 1; i < planRecycle.stages.size(); i++) {
            ProductionPlan.PlannedStage wave = planRecycle.stages.get(i);
            assertEquals(4, wave.batches);
            assertTrue(wave.dependsOn.contains(i - 1), "每轮须等上一轮装水或合成结束，阶段 " + i);
        }

        stockReusable.put(emptyClayBucket, 1);
        ProductionPlan oneBucket = ProductionPlanner.plan(cement, 16, true, stockReusable, stations, src);
        assertTrue(oneBucket.success, oneBucket.summary);
        assertTrue(oneBucket.stages.stream().allMatch(wave -> wave.batches == 1));
        assertEquals(8, oneBucket.stages.size());
    }

    // ---- Bug #9：合成撬棍时无论请求哪条配方，均自动挑选当前拥有的最优材料 ----
    @Test
    void bug9CrowbarAutomaticallySelectsBestOwnedMaterialAcrossModVariants() {
        ItemKey railcraftCrowbar = ItemKey.of("Railcraft:tool.crowbar", 0, "铁撬棍");
        ItemKey gtCrowbar = ItemKey.of("gregtech:gt.metatool.01", 20, "撬棍");
        ItemKey ironStick = ItemKey.of("gt:stickIron", 0, "铁棍");
        ItemKey steelStick = ItemKey.of("gt:stickSteel", 0, "钢棍");
        ItemKey damascusStick = ItemKey.of("gt:stickDamascusSteel", 0, "大马士革钢棍");
        ItemKey titaniumStick = ItemKey.of("gt:stickTitanium", 0, "钛棍");

        RecipeStep rcIron = new RecipeStep("craft:rc_crowbar", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 0, false, false, 10000, -1, 0, 1,
                Collections.singletonList(IngredientSpec.consumed(ironStick, 3)),
                Collections.emptyList(), true, railcraftCrowbar, 1, Collections.emptyList(), 250);
        RecipeStep gtSteel = new RecipeStep("craft:gt_steel_crowbar", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 0, false, false, 10000, -1, 0, 1,
                Collections.singletonList(IngredientSpec.consumed(steelStick, 3)),
                Collections.emptyList(), true, gtCrowbar, 1, Collections.emptyList(), 512);
        RecipeStep gtDamascus = new RecipeStep("craft:gt_damascus_crowbar", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 0, false, false, 10000, -1, 0, 1,
                Collections.singletonList(IngredientSpec.consumed(damascusStick, 3)),
                Collections.emptyList(), true, gtCrowbar, 1, Collections.emptyList(), 1280);
        RecipeStep gtTitanium = new RecipeStep("craft:gt_titanium_crowbar", RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table", 0, -1, 0, false, false, 10000, -1, 0, 1,
                Collections.singletonList(IngredientSpec.consumed(titaniumStick, 3)),
                Collections.emptyList(), true, gtCrowbar, 1, Collections.emptyList(), 2400);

        List<RecipeStep> recipes = Arrays.asList(rcIron, gtSteel, gtDamascus, gtTitanium);
        IRecipeSource src = target -> recipes;

        // 玩家拥有铁、钢、大马士革钢（无钛） -> 即使请求合成铁路模组撬棍，也必须优选大马士革钢！
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(ironStick, 16);
        stock.put(steelStick, 16);
        stock.put(damascusStick, 16);

        List<WorldStation> stations = Collections.singletonList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "工作台"));

        ProductionPlan plan = ProductionPlanner.plan(railcraftCrowbar, 1, true, stock, stations, src);
        assertTrue(plan.success, "Crowbar plan should succeed: " + plan.summary);
        assertEquals("craft:gt_damascus_crowbar", plan.stages.get(0).recipe.recipeId,
                "Should automatically craft Damascus Steel Crowbar (best owned material!)");
    }

    // ---- Bug #10：适配 GT5U 100 倍耐久刻度，在工具濒临碎裂前及时预警 ----
    @Test
    void bug10GtToolDurabilityScaleFlagsWornToolsBeforeShatter() {
        // 最大耐久 6400、单次消耗 100 的 GT 工具仅剩 50 耐久时，必须标记为濒临损坏！
        assertTrue(ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(6350L, 6400L, 100, 5));
        assertTrue(ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(6000L, 6400L, 100, 5)); // 400 < 500
        assertFalse(ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(1000L, 6400L, 100, 5)); // 5400 >> 500
        // 低耐久燧石工具（最大 600）：预警阈值按 max/5 截断为 120 >= 单次消耗(100)
        assertFalse(ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(100L, 600L, 100, 5));
        assertTrue(ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(550L, 600L, 100, 5));
    }

    // ---- Bug #12：放宽 GoalPlaceBlock 放置高度范围（dy=-4..2）并校验一次性脚手架方块 ----
    @Test
    void bug12GoalPlaceReachAndDisposableScaffoldClassifier() {
        // 脚下上方 3 格（dy=-3，视线高度 py+1.62 -> eyeDy=-1.88，水平距离 1 -> distSq=4.53 <= 16.0）处于可放置范围内！
        assertTrue(ProjectionMath.isInPlaceGoal(0, 67, 0, 0, 0, 1, 64, 0));
        // 允许使用廉价临时方块垫脚；拒绝使用贵重机器或受重力影响的方块
        assertTrue(PathExecutor.ScaffoldPolicy.isDisposableScaffoldBlockId("minecraft:dirt"));
        assertTrue(PathExecutor.ScaffoldPolicy.isDisposableScaffoldBlockId("minecraft:cobblestone"));
        assertTrue(PathExecutor.ScaffoldPolicy.isDisposableScaffoldBlockId("IC2:blockScaffold"));
        assertFalse(PathExecutor.ScaffoldPolicy.isDisposableScaffoldBlockId("minecraft:sand"));
        assertFalse(PathExecutor.ScaffoldPolicy.isDisposableScaffoldBlockId("gregtech:gt.blockmachines"));
    }

    // ---- Bug #14：随身背包识别与零寻路虚拟存储规则 ----
    @Test
    void bug14BackpackClassifierAndVirtualStorageAccessRules() {
        assertTrue(BackpackStorageBridge.Classifier.isBackpackClassOrRegistry(
                "com.darkona.adventurebackpack.item.ItemAdventureBackpack", "adventurebackpack:adventureBackpack"));
        assertTrue(BackpackStorageBridge.Classifier.isBackpackClassOrRegistry(
                "forestry.storage.items.ItemBackpack", "Forestry:minerBag"));
        assertTrue(BackpackStorageBridge.Classifier.isBackpackClassOrRegistry(
                "com.rwtema.extrautils.item.ItemGoldenBag", "ExtraUtilities:golden_bag"));
        assertTrue(BackpackStorageBridge.Classifier.isBackpackClassOrRegistry(
                "de.eydamos.backpack.item.ItemBackpackBase", "Backpack:backpack"));
        assertTrue(BackpackStorageBridge.Classifier.isBackpackClassOrRegistry(
                "ganymedes01.etfuturum.blocks.itemblocks.ItemBlockShulkerBox", "etfuturum:shulker_box"));
        assertFalse(BackpackStorageBridge.Classifier.isBackpackClassOrRegistry(
                "net.minecraft.item.ItemBlock", "minecraft:cobblestone"));

        BlockPos3 vbag = new BlockPos3(0, WorldStation.VIRTUAL_BACKPACK_Y, 1);
        assertTrue(WorldStation.isVirtualBackpackPos(vbag));
        assertEquals(0.0, WorldStation.effectiveStorageDistSq(vbag, new BlockPos3(500, 64, 500)));
        assertTrue(StorageAccessConfig.evaluateStorageAccess(
                vbag, new BlockPos3(500, 64, 500), 32, 16,
                StorageAccessConfig.StorageFilterMode.WHITELIST, false, false, true, true, true, false));
    }

    // ---- Bug #15：熔炉自动挂起策略 ----
    @Test
    void bug15FurnaceSuspendPolicyTriggersAndCompletesCleanly() {
        assertFalse(ProductionJob.FurnaceSuspendPolicy.shouldAutoSuspendForFurnace(true, true, 200, 10));
        assertFalse(ProductionJob.FurnaceSuspendPolicy.shouldAutoSuspendForFurnace(false, true, 30, 10));
        assertTrue(ProductionJob.FurnaceSuspendPolicy.shouldAutoSuspendForFurnace(false, true, 200, 5));
        assertTrue(ProductionJob.FurnaceSuspendPolicy.isCookingComplete(false));
        assertFalse(ProductionJob.FurnaceSuspendPolicy.isCookingComplete(true));
    }

    // ---- Bug #18 & #19：锅炉蒸汽产率偏低时不禁用蒸汽合金炉，且合成青铜与红石合金时优先走合金炉 ----
    @Test
    void bugs18And19AlloySmelterPreferredOverGrindingAndSmeltsRedAlloy() {
        // 1. 即使仅有 2 台小型燃煤锅炉（12 L/t < 32 L/t），蒸汽合金炉也必须保持可用状态
        WorldStation steamAlloy = new WorldStation(
                new BlockPos3(0, 64, 0), StationType.GT_SINGLEBLOCK,
                "gt.recipe.alloysmelter", "Bronze Alloy Smelter", 1, 104, -1)
                .withExtraTag("gt:steam_bronze");
        assertFalse(WorldStation.isSteamMachineUnderpoweredPure(steamAlloy, 12, Collections.emptySet()),
                "Bronze Steam Alloy Smelter with 16kL internal tank must NOT be disabled when boiler L/t < 32!");
        assertTrue(WorldStation.isSteamMachineUnderpoweredPure(steamAlloy, 12, Collections.singleton(steamAlloy.pos)),
                "Explicitly unpressurized/paused/vent-blocked machine must still be flagged");

        // 2. 青铜锭：库存仅有 1 个剩余青铜粉但有充足铜锭/锡锭时，必须优先选合金炉而非把锭磨粉混合！
        ItemKey copperIngot = ItemKey.of("gt:ingotCopper", 0, "铜锭");
        ItemKey tinIngot = ItemKey.of("gt:ingotTin", 0, "锡锭");
        ItemKey copperDust = ItemKey.of("gt:dustCopper", 0, "铜粉");
        ItemKey tinDust = ItemKey.of("gt:dustTin", 0, "锡粉");
        ItemKey bronzeDust = ItemKey.of("gt:dustBronze", 0, "青铜粉");
        ItemKey bronzeIngot = ItemKey.of("gt:ingotBronze", 0, "青铜锭");
        ItemKey redstone = ItemKey.of("minecraft:redstone", 0, "红石");
        ItemKey redAlloyIngot = ItemKey.of("gregtech:gt.metaitem.01", 11308, "红石合金锭");
        ItemKey redAlloyDust = ItemKey.of("gregtech:gt.metaitem.01", 2308, "红石合金粉");

        List<RecipeStep> recipes = Arrays.asList(
                // 青铜的“研磨机磨粉 + 工作台混粉 + 熔炉烧制”路径
                new RecipeStep("gt:mac_cu", RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator", 1, -1, 100,
                        Collections.singletonList(IngredientSpec.consumed(copperIngot, 1)),
                        Collections.emptyList(), false, copperDust, 1, Collections.emptyList()),
                new RecipeStep("gt:mac_sn", RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator", 1, -1, 100,
                        Collections.singletonList(IngredientSpec.consumed(tinIngot, 1)),
                        Collections.emptyList(), false, tinDust, 1, Collections.emptyList()),
                new RecipeStep("craft:bronze_dust", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                        Arrays.asList(IngredientSpec.consumed(copperDust, 3), IngredientSpec.consumed(tinDust, 1)),
                        Collections.emptyList(), false, bronzeDust, 4, Collections.emptyList()),
                new RecipeStep("furnace:bronze", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                        Collections.singletonList(IngredientSpec.consumed(bronzeDust, 1)),
                        Collections.emptyList(), false, bronzeIngot, 1, Collections.emptyList()),
                // 青铜的“蒸汽合金炉直接冶炼”路径
                new RecipeStep("gt:alloy_bronze", RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter", 1, -1, 200,
                        Arrays.asList(IngredientSpec.consumed(copperIngot, 3), IngredientSpec.consumed(tinIngot, 1)),
                        Collections.emptyList(), false, bronzeIngot, 4, Collections.emptyList()),
                // 红石合金：对比合金炉直接冶炼（1 铜 + 4 红石 -> 1 红石合金）与熔炉烧制红石合金粉路径
                new RecipeStep("furnace:red_alloy", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                        Collections.singletonList(IngredientSpec.consumed(redAlloyDust, 1)),
                        Collections.emptyList(), false, redAlloyIngot, 1, Collections.emptyList()),
                new RecipeStep("gt:alloy_red_alloy", RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter", 1, -1, 50,
                        Arrays.asList(IngredientSpec.consumed(copperIngot, 1), IngredientSpec.consumed(redstone, 4)),
                        Collections.emptyList(), false, redAlloyIngot, 1, Collections.emptyList())
        );
        IRecipeSource src = target -> {
            java.util.List<RecipeStep> out = new java.util.ArrayList<>();
            for (RecipeStep r : recipes) {
                if (r.primaryOutput.matches(target)) out.add(r);
            }
            return out;
        };

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(copperIngot, 64);
        stock.put(tinIngot, 32);
        stock.put(bronzeDust, 1); // 库存残留的 1 个粉末绝不能误导规划器去把金属锭磨成粉！
        stock.put(redstone, 64);

        List<WorldStation> stations = Arrays.asList(
                steamAlloy,
                new WorldStation(new BlockPos3(1, 64, 0), StationType.GT_SINGLEBLOCK,
                        "gt.recipe.macerator", "Steam Macerator", 1, 102, -1),
                WorldStation.vanillaFurnace(new BlockPos3(2, 64, 0)),
                WorldStation.craftingStation(new BlockPos3(3, 64, 0), "工作台"));

        ProductionPlan bronzePlan = ProductionPlanner.plan(bronzeIngot, 32, true, stock, stations, src);
        assertTrue(bronzePlan.success, "Bronze plan should succeed: " + bronzePlan.summary);
        assertEquals(1, bronzePlan.stages.size(), "Bronze should use 1 direct Alloy Smelter stage instead of grinding!");
        assertEquals("gt.recipe.alloysmelter", bronzePlan.stages.get(0).recipe.machineId);

        ProductionPlan redAlloyPlan = ProductionPlanner.plan(redAlloyIngot, 16, true, stock, stations, src);
        assertTrue(redAlloyPlan.success, "Red Alloy Ingot in Alloy Smelter must succeed: " + redAlloyPlan.summary);
        assertEquals(1, redAlloyPlan.stages.size());
        assertEquals("gt.recipe.alloysmelter", redAlloyPlan.stages.get(0).recipe.machineId);
    }
}
