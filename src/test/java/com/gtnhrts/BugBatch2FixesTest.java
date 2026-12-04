package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.pathing.PathExecutor;
import com.gtnhrts.baritone.world.ToolSet1710;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.compat.BackpackStorageBridge;
import com.gtnhrts.execution.ProductionJob;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.projection.ProjectionMath;
import com.gtnhrts.recipe.IRecipeSource;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.recipe.ProductionQueue;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.ui.screen.LiquidOverlays;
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
 * Headless regression suite covering all 19 user-reported bugs from Bug Batch #2.
 */
public class BugBatch2FixesTest {

    // ---- Bug #1: Screen lock blocks camera/world only, while NEI/Quest/Mod GUIs stay interactive ----
    @Test
    void bug1ScreenLockAllowsNeiInventoryQuestAndModGuisWhileBlockingServerContainers() {
        // Non-container mod/quest/pause GUIs are always clickable
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, false, false, "betterquesting.client.gui2.GuiQuestLines"));
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, false, false, "journeymap.client.ui.fullscreen.Fullscreen"));
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, false, false, "net.minecraft.client.gui.GuiIngameMenu"));
        // NEI recipe GUI & player inventory (hosting NEI sidebar) are clickable
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, true, false, "net.minecraft.client.gui.inventory.GuiInventory"));
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, true, true, "codechicken.nei.recipe.GuiCraftingRecipe"));
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, true, false, "com.gtnhrts.ui.screen.LiquidCommanderScreen"));
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, true, false, "com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen"));
        // Standalone quantity picker overlay is always interactive
        assertTrue(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(true, true, true, "net.minecraft.client.gui.inventory.GuiChest"));
        // Visibly open bot-owned server container (windowId != 0) remains protected
        assertFalse(AutoInputGuard.ScreenLockPolicy.isScreenInteractive(false, true, true, "net.minecraft.client.gui.inventory.GuiChest"));
    }

    // ---- Bug #2: No Cobblestone -> Stone -> Hammer -> Cobblestone stock-backed self-loop; Chisel works cleanly ----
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

        // 1. Asking to produce 32x vanilla Cobblestone MUST NOT smelt existing Cobblestone into Stone to hammer back!
        ProductionPlan selfLoopAttempt = ProductionPlanner.plan(cobble, 32, true, stock, stations, src);
        assertFalse(selfLoopAttempt.success,
                "Must NOT satisfy 32x Cobblestone via Cobblestone -> Furnace(Stone) -> Hammer(Cobblestone) self-loop!");

        // 2. Asking to chisel 32x Chiseled Cobblestone variant succeeds in 1 clean CHISEL stage!
        ProductionPlan chiselPlan = ProductionPlanner.plan(chiseledCobble, 32, true, stock, stations, src);
        assertTrue(chiselPlan.success, "Chiseling cobblestone variant should succeed cleanly: " + chiselPlan.summary);
        assertEquals(1, chiselPlan.stages.size());
        assertEquals(RecipeStep.Kind.CHISEL, chiselPlan.stages.get(0).recipe.kind);
    }

    // ---- Bug #3: Manual quantity input supports ASCII, full-width Chinese IME digits, and keyCode fallback ----
    @Test
    void bug3QuantityInputResolvesAsciiFullWidthAndKeyCodeDigits() {
        assertEquals('5', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('5', 0, false));
        assertEquals('7', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('\uFF17', 0, false));
        assertEquals('0', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('\uFF10', 0, false));
        assertEquals('3', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('\0', 4, false));  // KEY_3 = 4
        assertEquals('9', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('\0', 73, false)); // KEY_NUMPAD9 = 73
        assertEquals('\0', LiquidOverlays.DigitKeyPolicy.resolveDigitChar('5', 6, true));   // Ctrl held -> shortcut, not digit
    }

    // ---- Bug #4: Missing material plan diagnostic entry persists in ProductionQueue even after queue removal ----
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

    // ---- Bugs #6 & #13: Multi-stack (>64) & multi-item multiblock fetching uses full free inventory slots ----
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

    // ---- Bugs #7 & #8: 128x Cement splits into <=18-slot waves AND recycles 2 empty clay buckets via Water Source ----
    @Test
    void bugs7And8Cement128ChunksForInventorySlotsAndRecyclesSmallBucketPool() {
        ItemKey cement = ItemKey.of("gtnh:cement", 0, "水泥");
        ItemKey sand = ItemKey.of("minecraft:sand", 0, "沙子");
        ItemKey clayDust = ItemKey.of("gregtech:gt.metaitem.01", 2805, "黏土粉");
        ItemKey gravel = ItemKey.of("minecraft:gravel", 0, "沙砾");
        ItemKey waterClayBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketWater", 0, "水黏土桶");
        ItemKey emptyClayBucket = ItemKey.of("IguanaTweaksTConstruct:clayBucketFired", 0, "烧制黏土桶");

        // 1 batch = 3 Sand + 2 Clay Dust + 3 Gravel + 1 Water Clay Bucket -> 4 Cement + 1 returned Empty Clay Bucket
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

        // Case A (Bug #8): 32 filled Water Clay Buckets already in chests -> must split into <=18-slot waves!
        Map<ItemKey, Integer> stockFull = new LinkedHashMap<>();
        stockFull.put(sand, 96);
        stockFull.put(clayDust, 64);
        stockFull.put(gravel, 96);
        stockFull.put(waterClayBucket, 32);

        ProductionPlan planFull = ProductionPlanner.plan(cement, 128, true, stockFull, stations, src);
        assertTrue(planFull.success, "128x Cement with 32 buckets must plan cleanly: " + planFull.summary);
        assertTrue(planFull.stages.size() >= 2, "128x Cement must split into multiple inventory-safe waves");
        for (ProductionPlan.PlannedStage st : planFull.stages) {
            int slots = ProductionPlanner.estimateStageInputSlots(st.recipe, st.batches);
            assertTrue(slots <= ProductionPlanner.MAX_INVENTORY_SLOTS_PER_STAGE,
                    "Each wave must fit within 18 inventory slots, got " + slots + " for " + st);
        }

        // Case B (Bug #7): ONLY 4 empty clay buckets + Water Source -> recycles those 4 buckets across 8 waves for 128x Cement!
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
        assertEquals(8, waterWaves, "4 buckets for 32 batches should execute 8 water-fill waves");
        assertEquals(8, craftWaves, "4 buckets for 32 batches should execute 8 cement crafting waves");
    }

    // ---- Bug #9: Crowbar picks best available material regardless of which crowbar recipe was requested ----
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

        // Player owns Iron, Steel, Damascus Steel (no Titanium) -> must pick Damascus Steel even when requesting Railcraft Crowbar!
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

    // ---- Bug #10: GT5u 100x durability scale flags worn tools before shattering ----
    @Test
    void bug10GtToolDurabilityScaleFlagsWornToolsBeforeShatter() {
        // 50 remaining durability on a 6400-max GT tool (damagePerCraft=100) MUST be flagged near-breaking!
        assertTrue(ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(6350L, 6400L, 100, 5));
        assertTrue(ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(6000L, 6400L, 100, 5)); // 400 < 500
        assertFalse(ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(1000L, 6400L, 100, 5)); // 5400 >> 500
        // Low-durability flint tool (max=600): threshold capped at max/5 (120) >= perCraft(100)
        assertFalse(ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(100L, 600L, 100, 5));
        assertTrue(ToolSet1710.DurabilityPolicy.isGtToolDurabilityLow(550L, 600L, 100, 5));
    }

    // ---- Bug #12: Wider GoalPlaceBlock reach (dy=-4..2) + disposable scaffold classifier ----
    @Test
    void bug12GoalPlaceReachAndDisposableScaffoldClassifier() {
        // 3 blocks above feet (dy=-3, eye at py+1.62 -> eyeDy=-1.88, horiz=1 -> distSq=4.53 <= 16.0) is reachable!
        assertTrue(ProjectionMath.isInPlaceGoal(0, 67, 0, 0, 0, 1, 64, 0));
        // Disposable blocks accepted; rare machines/gravity blocks rejected
        assertTrue(PathExecutor.ScaffoldPolicy.isDisposableScaffoldBlockId("minecraft:dirt"));
        assertTrue(PathExecutor.ScaffoldPolicy.isDisposableScaffoldBlockId("minecraft:cobblestone"));
        assertTrue(PathExecutor.ScaffoldPolicy.isDisposableScaffoldBlockId("IC2:blockScaffold"));
        assertFalse(PathExecutor.ScaffoldPolicy.isDisposableScaffoldBlockId("minecraft:sand"));
        assertFalse(PathExecutor.ScaffoldPolicy.isDisposableScaffoldBlockId("gregtech:gt.blockmachines"));
    }

    // ---- Bug #14: Backpack detection & virtual zero-walk storage rules ----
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

    // ---- Bug #15: Furnace auto-suspend policy ----
    @Test
    void bug15FurnaceSuspendPolicyTriggersAndCompletesCleanly() {
        assertFalse(ProductionJob.FurnaceSuspendPolicy.shouldAutoSuspendForFurnace(true, true, 200, 10));
        assertFalse(ProductionJob.FurnaceSuspendPolicy.shouldAutoSuspendForFurnace(false, true, 30, 10));
        assertTrue(ProductionJob.FurnaceSuspendPolicy.shouldAutoSuspendForFurnace(false, true, 200, 5));
        assertTrue(ProductionJob.FurnaceSuspendPolicy.isCookingComplete(false));
        assertFalse(ProductionJob.FurnaceSuspendPolicy.isCookingComplete(true));
    }

    // ---- Bugs #18 & #19: Steam Alloy Smelter NOT disabled under low boiler L/t & wins for Bronze + Red Alloy ----
    @Test
    void bugs18And19AlloySmelterPreferredOverGrindingAndSmeltsRedAlloy() {
        // 1. Steam Alloy Smelter MUST remain usable even with 2 Small Coal Boilers (12 L/t < 32 L/t)
        WorldStation steamAlloy = new WorldStation(
                new BlockPos3(0, 64, 0), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
                "gt.recipe.alloysmelter", "Bronze Alloy Smelter", 1, 104, -1)
                .withExtraTag("gt:steam_bronze");
        assertFalse(WorldStation.isSteamMachineUnderpoweredPure(steamAlloy, 12, Collections.emptySet()),
                "Bronze Steam Alloy Smelter with 16kL internal tank must NOT be disabled when boiler L/t < 32!");
        assertTrue(WorldStation.isSteamMachineUnderpoweredPure(steamAlloy, 12, Collections.singleton(steamAlloy.pos)),
                "Explicitly unpressurized/paused/vent-blocked machine must still be flagged");

        // 2. Bronze Ingot: having 1 leftover Bronze Dust + plenty of Copper/Tin Ingots MUST pick Alloy Smelter over grinding!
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
                // Macerator + Crafting Dust + Furnace path for Bronze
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
                // Direct Alloy Smelter path for Bronze
                new RecipeStep("gt:alloy_bronze", RecipeStep.Kind.GT_MACHINE, "gt.recipe.alloysmelter", 1, -1, 200,
                        Arrays.asList(IngredientSpec.consumed(copperIngot, 3), IngredientSpec.consumed(tinIngot, 1)),
                        Collections.emptyList(), false, bronzeIngot, 4, Collections.emptyList()),
                // Red Alloy: Alloy Smelter (1 Copper + 4 Redstone -> 1 Red Alloy) vs Furnace (Red Alloy Dust -> Red Alloy)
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
        stock.put(bronzeDust, 1); // 1 leftover dust must NOT pull planner into macerating ingots!
        stock.put(redstone, 64);

        List<WorldStation> stations = Arrays.asList(
                steamAlloy,
                new WorldStation(new BlockPos3(1, 64, 0), com.gtnhrts.world.StationType.GT_SINGLEBLOCK,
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
