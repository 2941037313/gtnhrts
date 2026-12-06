package com.gtnhrts;

import com.gtnhrts.api.ui.AiProviderPreset;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goal;
import com.gtnhrts.baritone.pathing.AStarPathFinder;
import com.gtnhrts.baritone.pathing.ActionCosts;
import com.gtnhrts.baritone.pathing.IWorldView;
import com.gtnhrts.baritone.pathing.MobilityMath;
import com.gtnhrts.baritone.pathing.PathResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.oresim.miner.BaritoneOreMiner;
import com.gtnhrts.recipe.IRecipeSource;
import com.gtnhrts.recipe.IngredientSpec;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.recipe.ProductionQueue;
import com.gtnhrts.recipe.RecipeStep;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.screen.LiquidOverlays;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java headless JUnit 5 regression suite covering:
 * <ul>
 *   <li>Deep-vein rock staircase descent &amp; dry shore shaft entry around surface water ({@link BaritoneOreMiner.ShaftEntryPolicy}, {@link AStarPathFinder});</li>
 *   <li>North (&plusmn;180&deg;) continuous yaw unwrapping &amp; underfoot look-ahead camera stabilization ({@link MobilityMath});</li>
 *   <li>Fluid 1000 mB units, 1M mB queue caps, and single-bucket multi-wave container recycling ({@link LiquidOverlays.QuantityMath}, {@link ProductionPlanner});</li>
 *   <li>Live client language switching between Chinese ({@code zh_*}) and English ({@code en_US}) ({@link RtsI18n}).</li>
 * </ul>
 *
 * <p>Strictly zero {@code net.minecraft.*} or {@code org.lwjgl.*} imports.</p>
 */
class MiningCameraFluidAndI18nTest {

    @Test
    void shaftEntryPolicyAndAStarRockStaircaseDescendCleanlyAroundWater() {
        // 1. Lake over vein center (0, 0) covering |x| <= 5 && |z| <= 5; dry shore starts at |x| >= 6 || |z| >= 6.
        //    A dry 3x3 patch requires center >= 7 from water edge at 5.
        BaritoneOreMiner.ShaftEntryPolicy.TerrainProbe lakeProbe = new BaritoneOreMiner.ShaftEntryPolicy.TerrainProbe() {
            @Override
            public boolean isColumnLoaded(int x, int z) {
                return Math.abs(x) <= 64 && Math.abs(z) <= 64;
            }

            @Override
            public boolean columnHasSurfaceLiquid(int x, int z, int minCheckY) {
                return Math.abs(x) <= 5 && Math.abs(z) <= 5;
            }

            @Override
            public int findDrySurfaceFeetY(int x, int z) {
                return (Math.abs(x) <= 5 && Math.abs(z) <= 5) ? -1 : 64;
            }

            @Override
            public int findLowestLiquidY(int x, int z, int minY) {
                return (Math.abs(x) <= 5 && Math.abs(z) <= 5) ? 59 : -1;
            }
        };

        BlockPos3 playerOnEastShore = new BlockPos3(12, 64, 0);
        BlockPos3 dryEntry = BaritoneOreMiner.ShaftEntryPolicy.findDryShaftEntry(0, 0, 20, playerOnEastShore, lakeProbe);
        assertNotNull(dryEntry, "Must find a dry 3x3 shore entry around surface lake");
        assertTrue(Math.abs(dryEntry.x) >= 7 || Math.abs(dryEntry.z) >= 7,
                "3x3 dry patch center must stay completely outside |x|<=5, |z|<=5 water: got " + dryEntry);
        assertTrue(dryEntry.x > 0, "Dry shaft entry should bias toward player's shore side (+X): got " + dryEntry);
        assertEquals(64, dryEntry.y);

        // 2. Seabed safety margin (at least 5 blocks below lowest overlying liquid) & 8-block descent stepping
        assertEquals(54, BaritoneOreMiner.ShaftEntryPolicy.computeSafeApproachY(58, 59),
                "Shallow underwater vein (y=58 under riverbed y=59) must descend safely to y=54 before tunneling under water");
        assertEquals(26, BaritoneOreMiner.ShaftEntryPolicy.computeSafeApproachY(26, 59),
                "Deep vein (y=26 under y=59 water) keeps its true deep Y");
        assertEquals(56, BaritoneOreMiner.ShaftEntryPolicy.computeNextDescentStepY(64, 26));
        assertEquals(48, BaritoneOreMiner.ShaftEntryPolicy.computeNextDescentStepY(56, 26));
        assertEquals(26, BaritoneOreMiner.ShaftEntryPolicy.computeNextDescentStepY(32, 26));

        BaritoneOreMiner.GoalDescendShaft shaftGoal = new BaritoneOreMiner.GoalDescendShaft(56, 10, 0, 24);
        assertFalse(shaftGoal.isInGoal(10, 60, 0));
        assertTrue(shaftGoal.isInGoal(18, 56, -6), "Direction-agnostic shaft goal accepts any dry staircase reaching targetY");

        // 3. Real A* rock-staircase descent with allowBreak=true through solid stone (break cost = 14 ticks/block)
        IWorldView solidStoneWorld = new IWorldView() {
            @Override public boolean isLoaded(int x, int z) { return Math.abs(x) <= 48 && Math.abs(z) <= 48; }
            @Override public boolean canWalkOn(int x, int y, int z) { return y >= 1 && y <= 62; }
            @Override public boolean canWalkThrough(int x, int y, int z) { return y >= 63; }
            @Override public boolean isWater(int x, int y, int z) { return false; }
            @Override public boolean isClimbable(int x, int y, int z) { return false; }
            @Override public boolean isDoorOrGate(int x, int y, int z) { return false; }
            @Override public boolean isDangerous(int x, int y, int z) { return false; }
            @Override public boolean isFallingBlock(int x, int y, int z) { return false; }
            @Override public double getBreakCostTicks(int x, int y, int z) {
                if (y <= 1) return ActionCosts.COST_INF;
                return y <= 62 ? 14.0D : 0.0D;
            }
            @Override public boolean canPlaceAt(int x, int y, int z) { return false; }
            @Override public boolean allowBreak() { return true; }
            @Override public boolean allowPlace() { return false; }
            @Override public boolean allowSprint() { return true; }
            @Override public int maxFallHeight() { return 3; }
            @Override public double placeBlockPenalty() { return 20.0D; }
        };

        BlockPos3 buriedOre = new BlockPos3(6, 50, 0);
        Goal mineGoal = BaritoneOreMiner.MinerScoringPolicy.createTightMineGoal(buriedOre);
        AStarPathFinder finder = new AStarPathFinder(new BlockPos3(0, 63, 0), mineGoal, solidStoneWorld);
        Optional<PathResult> pathOpt = finder.calculate(3000L, 4000L);
        assertTrue(pathOpt.isPresent(), "A* with allowBreak=true must carve a downward staircase instead of stalling at surface");
        BlockPos3 end = pathOpt.get().dest();
        assertTrue(mineGoal.isInGoal(end.x, end.y, end.z),
                "A* staircase must reach tight mining adjacency to buried ore " + buriedOre + ", ended at " + end);

        AStarPathFinder shaftFinder = new AStarPathFinder(new BlockPos3(10, 63, 0), shaftGoal, solidStoneWorld);
        Optional<PathResult> shaftPathOpt = shaftFinder.calculate(3000L, 4000L);
        assertTrue(shaftPathOpt.isPresent(), "GoalDescendShaft must solve a walkable rock staircase");
        assertTrue(shaftGoal.isInGoal(shaftPathOpt.get().dest().x, shaftPathOpt.get().dest().y, shaftPathOpt.get().dest().z));
        assertFalse(shaftPathOpt.get().moves.contains(com.gtnhrts.baritone.pathing.MoveType.DOWNWARD),
                "Open underground rock descent must prefer walkable DESCEND_* staircases over 1x1 vertical pits");
    }

    @Test
    void cameraSmoothingUnwrapsNorthBoundaryAndStabilizesUnderfootNodes() {
        // 1. Crossing North (+179.6 -> -179.6) unwraps to +180.4 (+0.8 deg delta instead of -359.2 deg 360-spin!)
        float unwrapped = MobilityMath.unwrapYawRelativeTo(179.6F, -179.6F);
        assertEquals(180.4F, unwrapped, 1.0E-3F);
        assertTrue(Math.abs(unwrapped - 179.6F) < 1.0F);

        float unwrappedReverse = MobilityMath.unwrapYawRelativeTo(-179.5F, 179.5F);
        assertEquals(-180.5F, unwrappedReverse, 1.0E-3F);

        // Multi-revolution continuity
        float multiRev = MobilityMath.unwrapYawRelativeTo(539.5F, -179.5F);
        assertEquals(540.5F, multiRev, 1.0E-3F);

        // 2. Deadband suppresses sub-degree micro-jitter; maxStep caps sudden 90-degree snaps
        assertEquals(10.0F, MobilityMath.smoothWalkAngleStep(10.0F, 10.4F, 0.24F, 13.5F, 0.65F), 1.0E-5F);
        float stepped = MobilityMath.smoothWalkAngleStep(0.0F, 90.0F, 0.24F, 13.5F, 0.65F);
        assertTrue(stepped > 0.0F && stepped <= 13.5F + 1.0E-4F, "Single-tick visual turn must be capped at 13.5 deg: " + stepped);

        // 3. Multi-node visual look-ahead along a staircase/diagonal corridor stays steady near -45 deg (SE)
        PathResult diagPath = new PathResult(
                Arrays.asList(
                        new BlockPos3(0, 64, 0),
                        new BlockPos3(1, 64, 0),
                        new BlockPos3(1, 64, 1),
                        new BlockPos3(2, 64, 1),
                        new BlockPos3(2, 64, 2),
                        new BlockPos3(3, 64, 2)),
                Collections.<com.gtnhrts.baritone.pathing.MoveType>emptyList(),
                null,
                true,
                6,
                1L);
        float[] lookA = MobilityMath.computeSmoothVisualLookAhead(diagPath, 0, 0.88D, 64.0D, 0.12D);
        float[] lookB = MobilityMath.computeSmoothVisualLookAhead(diagPath, 1, 1.12D, 64.0D, 0.88D);
        assertTrue(lookA[0] >= -65.0F && lookA[0] <= -20.0F, "Look-ahead yaw should track SE corridor, got " + lookA[0]);
        assertTrue(Math.abs(lookA[0] - lookB[0]) < 18.0F,
                "Look-ahead yaw should not whip 90 deg across zig-zag sub-steps: " + lookA[0] + " vs " + lookB[0]);
        assertTrue(Math.abs(lookA[1]) <= 14.0F);
    }

    @Test
    void fluidQuantityUnitsQueueCapAndSingleBucketWaveReuseWorkCleanly() {
        ItemKey oxygenFluid = ItemKey.fluid("oxygen", "Oxygen");
        ItemKey pistonItem = ItemKey.of("minecraft:piston", 0, "Piston");

        // 1. QuantityMath preserves solid item behavior while scaling fluid items to mB (default 1000, cap 1,000,000)
        assertFalse(LiquidOverlays.QuantityMath.isFluidUnit(pistonItem));
        assertTrue(LiquidOverlays.QuantityMath.isFluidUnit(oxygenFluid));
        assertEquals(1, LiquidOverlays.QuantityMath.parseQuantity(""));
        assertEquals(9999, LiquidOverlays.QuantityMath.parseQuantity("99999"));
        assertEquals(1000, LiquidOverlays.QuantityMath.parseQuantity("", true));
        assertEquals(64000, LiquidOverlays.QuantityMath.parseQuantity("64000", true));
        assertEquals(1_000_000, LiquidOverlays.QuantityMath.parseQuantity("9999999", true));
        assertEquals(1000, LiquidOverlays.QuantityMath.wheelStepDelta(120, false, false, true));
        assertEquals(8000, LiquidOverlays.QuantityMath.wheelStepDelta(120, true, false, true));
        assertEquals(64000, LiquidOverlays.QuantityMath.wheelStepDelta(120, false, true, true));
        assertEquals("16B", LiquidOverlays.QuantityMath.formatPresetChip(16000, true));

        // 2. Headless QuantityPicker initializes 1000 for fluid and 1 for solid
        LiquidWidgets ui = new LiquidWidgets();
        LiquidOverlays overlays = new LiquidOverlays();
        overlays.openQuantityPickerHeadless(ui, oxygenFluid, null);
        assertEquals("1000", overlays.getQuantityInputValue());
        overlays.openQuantityPickerHeadless(ui, pistonItem, null);
        assertEquals("1", overlays.getQuantityInputValue());

        // 3. ProductionQueue allows >9999 mB for fluids while clamping solid items at 9999
        ProductionQueue.QueueEntry fluidEntry = new ProductionQueue.QueueEntry(oxygenFluid, null, 64000);
        assertEquals(64000, fluidEntry.getCount());
        fluidEntry.adjustCount(16000);
        assertEquals(80000, fluidEntry.getCount());

        ProductionQueue.QueueEntry solidEntry = new ProductionQueue.QueueEntry(pistonItem, null, 50000);
        assertEquals(9999, solidEntry.getCount());

        // 4. Single-bucket wave recycling when starting with 0 buckets (only 3x Iron Ingot + 8x Clay Dust):
        //    Planner must craft 1 Bucket in Wave 1 and reuse it across 8 waves instead of demanding 24 Iron Ingots!
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "Iron Ingot");
        ItemKey emptyBucket = ItemKey.of("minecraft:bucket", 0, "Bucket");
        ItemKey waterBucket = ItemKey.of("minecraft:water_bucket", 0, "Water Bucket");
        ItemKey dryMix = ItemKey.of("gregtech:gt.metaitem.01", 2805, "Concrete Dust");
        ItemKey wetBlock = ItemKey.of("gregtech:gt.blockconcretes", 0, "Wet Concrete");

        RecipeStep craftBucket = new RecipeStep(
                "craft:bucket", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 0,
                Collections.singletonList(IngredientSpec.consumed(ironIngot, 3)),
                null, false, emptyBucket, 1, Collections.emptyList());
        RecipeStep fillWater = new RecipeStep(
                "water_fill:vanilla_bucket", RecipeStep.Kind.WATER_FILL, "gtnhrts:water_source",
                0, -1, 10,
                Collections.singletonList(IngredientSpec.consumed(emptyBucket, 1)),
                null, false, waterBucket, 1, Collections.emptyList());
        RecipeStep craftWetConcrete = new RecipeStep(
                "craft:wet_concrete", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 0,
                Arrays.asList(IngredientSpec.consumed(waterBucket, 1), IngredientSpec.consumed(dryMix, 1)),
                null, false, wetBlock, 1,
                Collections.singletonList(new RecipeStep.ItemAmount(emptyBucket, 1)));

        IRecipeSource src = new IRecipeSource() {
            @Override
            public List<RecipeStep> findRecipesProducing(ItemKey target) {
                if (emptyBucket.equals(target)) return Collections.singletonList(craftBucket);
                if (waterBucket.equals(target)) return Collections.singletonList(fillWater);
                if (wetBlock.equals(target)) return Collections.singletonList(craftWetConcrete);
                return Collections.emptyList();
            }
        };

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(ironIngot, 3); // Enough for ONLY ONE iron bucket!
        stock.put(dryMix, 8);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.craftingStation(new BlockPos3(1, 64, 0), "Crafting Table"),
                new WorldStation(new BlockPos3(3, 63, 0), StationType.WATER_SOURCE, "gtnhrts:water_source", "Water Pool", 0, -1, -1));

        ProductionPlan plan = ProductionPlanner.plan(
                wetBlock, 8, true, stock, stations, src, Collections.emptyMap(), null);
        assertNotNull(plan);
        assertTrue(plan.success, "Planner must craft 1 bucket from 3 iron ingots and loop 8 waves: " + plan.summary);
        int bucketCrafts = 0;
        int waterScoops = 0;
        for (ProductionPlan.PlannedStage st : plan.stages) {
            if ("craft:bucket".equals(st.recipe.recipeId)) bucketCrafts += st.batches;
            if ("water_fill:vanilla_bucket".equals(st.recipe.recipeId)) waterScoops += st.batches;
        }
        assertEquals(1, bucketCrafts, "Must craft exactly 1 bucket across all 8 waves");
        assertEquals(8, waterScoops, "Must scoop water 8 times reusing that 1 bucket");
    }

    @Test
    void dynamicChineseAndEnglishUiLocalizationSwitchesLiveWithoutRestart() {
        try {
            RtsI18n.setLanguageOverrideForTest("en_US");
            assertFalse(RtsI18n.isChinese());
            for (LiquidCommanderScreen.Route route : LiquidCommanderScreen.Route.values()) {
                String lbl = route.label();
                assertNotNull(lbl);
                assertFalse(lbl.isEmpty());
                assertFalse(containsCjk(lbl), "Route label under en_US must be pure English: " + route + " -> " + lbl);
            }
            for (Builder3DHud.Tool tool : Builder3DHud.Tool.values()) {
                String t = tool.title();
                assertFalse(containsCjk(t), "Builder3DHud Tool title under en_US must be pure English: " + t);
            }
            assertFalse(containsCjk(RtsTheme.active().name()));
            assertFalse(containsCjk(RtsDynamicIsland.styleName(RtsDynamicIsland.STYLE_LIQUID_GLASS)));
            assertFalse(containsCjk(AiProviderPreset.SILICONFLOW.displayName()));
            assertFalse(containsCjk(UiActionResult.notInWorld().message));

            // Switch live to zh_CN with zero restart
            RtsI18n.setLanguageOverrideForTest("zh_CN");
            assertTrue(RtsI18n.isChinese());
            assertTrue(containsCjk(LiquidCommanderScreen.Route.HOME.label()));
            assertTrue(containsCjk(Builder3DHud.Tool.SINGLE.title()));
            assertTrue(containsCjk(AiProviderPreset.SILICONFLOW.displayName()));
            assertTrue(containsCjk(RtsDynamicIsland.styleName(RtsDynamicIsland.STYLE_LIQUID_GLASS)));
            assertTrue(containsCjk(UiActionResult.notInWorld().message));
        } finally {
            RtsI18n.setLanguageOverrideForTest(null);
        }
    }

    private static boolean containsCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4E00' && c <= '\u9FFF') {
                return true;
            }
        }
        return false;
    }
}
