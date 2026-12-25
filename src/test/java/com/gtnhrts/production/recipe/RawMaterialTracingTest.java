package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/** 用小型配方图验证原料追溯。具体用量由测试配方给出，不写进游戏规则。 */
class RawMaterialTracingTest {
    private static final ItemKey PART = ItemKey.of("test:part");
    private static final ItemKey INGOT = ItemKey.of("minecraft:iron_ingot");
    private static final ItemKey ORE = ItemKey.of("minecraft:iron_ore");
    private static final ItemKey RAW = gt(1, "rawOreIron");
    private static final ItemKey CRUSHED = gt(2, "crushedIron");
    private static final ItemKey PURIFIED = gt(3, "crushedPurifiedIron");
    private static final ItemKey DUST = gt(4, "dustIron");
    private static final ItemKey OIL = ItemKey.fluid("oil");
    private static final ItemKey WATER = ItemKey.fluid("water");
    private static final ItemKey NAPHTHA = ItemKey.fluid("naphtha");
    private static final ItemKey POLYMER = ItemKey.fluid("molten.polyethylene");
    private static final String GRINDER = "gt.recipe.macerator";
    private static final String REACTOR = "gt.recipe.chemicalreactor";
    private static final String DISTILLERY = "gt.recipe.distillery";

    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();
    private final IRecipeSource source = key -> recipes.getOrDefault(key, List.of());
    private final List<WorldStation> stations = new ArrayList<>(List.of(
            WorldStation.vanillaFurnace(new BlockPos3(0, 64, 0)),
            WorldStation.gtMachine(new BlockPos3(1, 64, 0), GRINDER, "Macerator", 1, 1, -1),
            WorldStation.gtMachine(new BlockPos3(2, 64, 0), DISTILLERY, "Distillery", 1, 2, -1),
            WorldStation.gtMachine(new BlockPos3(3, 64, 0), REACTOR, "Reactor", 1, 3, -1)));

    @BeforeAll
    static void initializeStackLookup() {
        // 游戏进入世界前已加载物品注册表。无头测试也在限时复算前完成首次类初始化。
        ProductionPlanner.estimateMaxStackSize(INGOT);
    }

    private static ItemKey gt(int meta, String tag) {
        return new ItemKey("gregtech:gt.metaitem.01", meta, "GT #" + meta, Set.of(tag));
    }

    private RecipeStep add(RecipeStep step) {
        recipes.computeIfAbsent(step.primaryOutput, ignored -> new ArrayList<>()).add(step);
        return step;
    }

    private RecipeStep craft(String name, ItemKey out, int quantity, IngredientSpec... inputs) {
        return add(new RecipeStep(name, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1,
                1, Arrays.asList(inputs), List.of(), false, out, quantity, List.of()));
    }

    private void smelt(ItemKey in) {
        add(new RecipeStep("smelt-" + in.meta, RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1,
                200, List.of(consumed(in, 1)), List.of(), false, INGOT, 1, List.of()));
    }

    private RecipeStep process(String machine, ItemKey in, int amount, ItemKey out, int yield) {
        return add(new RecipeStep(machine + "-" + out.canonicalKey(), RecipeStep.Kind.GT_MACHINE, machine, 1,
                -1, 20, List.of(consumed(in, amount)), List.of(), false, out, yield, List.of()));
    }

    private ProductionPlan plan(int count, Map<ItemKey, Integer> stock) {
        return ProductionPlanner.plan(PART, count, true, stock, stations, source, Map.of(), null, null);
    }

    private void checkMaterials(int quantity, Map<ItemKey, Integer> stock, Map<ItemKey, Integer> expected) {
        ProductionPlan blocked = plan(quantity, stock);
        assertFalse(blocked.success);
        assertTrue(blocked.stages.isEmpty());
        Map<ItemKey, Integer> missing = new LinkedHashMap<>();
        for (ProductionPlan.MissingRequirement gap : blocked.missing) {
            assertFalse(gap.stationMissing, gap.reason);
            missing.merge(gap.item, gap.missingCount, Integer::sum);
        }
        assertEquals(expected, missing, blocked.summary);
        Map<ItemKey, Integer> supplied = new LinkedHashMap<>(stock);
        missing.forEach((key, count) -> supplied.merge(key, count, Integer::sum));
        ProductionPlan ready = plan(quantity, supplied);
        assertTrue(ready.success, ready.summary);
        Map<String, String> pins = new LinkedHashMap<>();
        PlanDiagnostics.collectDiagnosticGuidedPins(blocked.rootTree, pins);
        ProductionPlan guided = ProductionPlanner.plan(PART, quantity, true, supplied, stations, source, pins);
        assertTrue(guided.success, guided.summary);
        assertFalse(blocked.rootTree.hasUnverifiedBranch, blocked.routeDiagnosticNote);
    }

    @Test
    void tracesVanillaIronThroughSmeltingToOre() {
        craft("part", PART, 1, consumed(INGOT, 2));
        smelt(ORE);
        checkMaterials(3, Map.of(INGOT, 1), Map.of(ORE, 5));
    }

    @Test
    void tracesPurifiedAndCrushedIntermediatesToRawOreWithBatchRounding() {
        craft("part", PART, 1, consumed(INGOT, 2));
        smelt(DUST);
        process(GRINDER, PURIFIED, 1, DUST, 2);
        craft("wash", PURIFIED, 1, consumed(CRUSHED, 1));
        process(GRINDER, RAW, 1, CRUSHED, 2);
        craft("artificial-ore", RAW, 1, consumed(PART, 4));
        checkMaterials(6, Map.of(INGOT, 1, DUST, 1, CRUSHED, 1), Map.of(RAW, 2));
        checkMaterials(6, Map.of(), Map.of(RAW, 3));
    }

    @Test
    void comparesDirectSmeltingAndGrindingByTheNumberOfOres() {
        craft("part", PART, 1, consumed(INGOT, 3));
        smelt(RAW);
        smelt(CRUSHED);
        process(GRINDER, RAW, 1, CRUSHED, 2);
        checkMaterials(2, Map.of(), Map.of(RAW, 3));
        stations.removeIf(station -> station.displayName.equals("Macerator"));
        checkMaterials(2, Map.of(), Map.of(RAW, 6));
    }

    @Test
    void followsChemicalIntermediatesButDoesNotManufactureWaterOrOilFromWaste() {
        craft("part", PART, 1, consumed(POLYMER, 250), consumed(WATER, 100));
        process(REACTOR, NAPHTHA, 200, POLYMER, 500);
        process(DISTILLERY, OIL, 1000, NAPHTHA, 400);
        process(DISTILLERY, ItemKey.fluid("wasteoil"), 5000, OIL, 1000);
        process(DISTILLERY, ItemKey.fluid("sewage"), 2000, WATER, 1000);
        checkMaterials(5, Map.of(POLYMER, 250, NAPHTHA, 100, OIL, 300, WATER, 120),
                Map.of(OIL, 700, WATER, 380));
    }

    @Test
    void tracesAnAlloyToBothOresAndCombinesDirectAndIndirectShortfalls() {
        ItemKey bronze = gt(5, "ingotBronze");
        ItemKey tin = gt(6, "ingotTin");
        ItemKey tinOre = gt(7, "rawOreTin");
        craft("part", PART, 1, consumed(bronze, 4), consumed(tin, 1));
        craft("alloy", bronze, 4, consumed(INGOT, 3), consumed(tin, 1));
        craft("tin", tin, 1, consumed(tinOre, 1));
        smelt(ORE);
        checkMaterials(2, Map.of(tin, 1, ORE, 1), Map.of(ORE, 5, tinOre, 3));
    }

    @Test
    void followsOnlyForwardOreGrindingWhenGtFlagsItAsRecycling() {
        craft("part", PART, 1, consumed(INGOT, 4));
        smelt(CRUSHED);
        add(new RecipeStep("salvage", RecipeStep.Kind.GT_MACHINE, GRINDER, 1, -1, 0, false, true, 20,
                List.of(consumed(gt(9, "plateIron"), 1)), List.of(), false, CRUSHED, 8, List.of()));
        add(new RecipeStep("grind", RecipeStep.Kind.GT_MACHINE, GRINDER, 1, -1, 0, false, true, 20,
                List.of(consumed(RAW, 1)), List.of(), false, CRUSHED, 2, List.of()));
        checkMaterials(1, Map.of(), Map.of(RAW, 2));
    }

    @Test
    void untraceableImportedIngotCannotBeatTheRouteThroughRealOre() {
        ItemKey orphan = gt(8, "ingotUnknown");
        craft("shortcut", PART, 1, consumed(orphan, 1));
        craft("mineable", PART, 1, consumed(INGOT, 3));
        smelt(ORE);
        checkMaterials(1, Map.of(), Map.of(ORE, 3));
        assertTrue(plan(1, Map.of(orphan, 1)).success);
    }

    @Test
    void cheapFluidOfUnknownOriginDoesNotDisplaceATraceableChemicalChain() {
        craft("part", PART, 1, consumed(POLYMER, 250));
        process(REACTOR, ItemKey.fluid("test.syntheticprecursor"), 1, POLYMER, 250);
        process(REACTOR, NAPHTHA, 200, POLYMER, 500);
        process(DISTILLERY, OIL, 1000, NAPHTHA, 400);
        checkMaterials(2, Map.of(), Map.of(OIL, 1000));
    }

    @Test
    void recognizesActualOreEvenWhenCrushedVariantsAlsoEndWithOre() {
        ItemKey crushed = ItemKey.of("example:crushed_iron_ore");
        craft("part", PART, 1, consumed(INGOT, 1));
        smelt(crushed);
        process(GRINDER, RAW, 1, crushed, 2);
        checkMaterials(3, Map.of(), Map.of(RAW, 2));
    }

    @Test
    void followsTheOresBehindRedstoneDustButNeverRequestsOreSynthesis() {
        ItemKey redstone = ItemKey.of("minecraft:redstone");
        ItemKey rawRedstone = gt(11, "rawOreRedstone");
        ItemKey impure = gt(12, "dustImpureRedstone");
        craft("part", PART, 1, consumed(redstone, 6));
        craft("clean", redstone, 1, consumed(impure, 1));
        process(GRINDER, rawRedstone, 1, impure, 5);
        craft("artificial", rawRedstone, 1, consumed(ItemKey.of("test:unknown"), 1));
        checkMaterials(1, Map.of(), Map.of(rawRedstone, 2));
    }

    @Test
    void handlesManyChemicalShortcutsWithoutLosingTheFeedstockRoute() {
        for (int i = 0; i < 30; i++) {
            craft("unknown-" + i, PART, 1, consumed(ItemKey.fluid("unknown" + i), 1));
        }
        craft("real", PART, 1, consumed(NAPHTHA, 250));
        process(DISTILLERY, OIL, 1000, NAPHTHA, 500);
        checkMaterials(2, Map.of(), Map.of(OIL, 1000));
    }

    @Test
    void waterSourceAndAnAvailableBucketAvoidReportingWaterAsMissing() {
        ItemKey bucket = ItemKey.of("minecraft:bucket");
        craft("part", PART, 1, consumed(WATER, 1000), consumed(ORE, 1));
        add(new RecipeStep("draw-water", RecipeStep.Kind.WATER_FILL, "gtnhrts:water_source", 0, -1,
                10, List.of(consumed(bucket, 1)), List.of(), false, WATER, 1000, List.of()));
        stations.add(WorldStation.waterSource(new BlockPos3(5, 64, 0)));
        checkMaterials(1, Map.of(bucket, 1), Map.of(ORE, 1));
    }

    @Test
    void reportsBothAnUnavailableMachineAndTheOreNeededWhenItIsInstalled() {
        craft("part", PART, 1, consumed(INGOT, 1));
        smelt(ORE);
        stations.clear();
        ProductionPlan blocked = plan(3, Map.of());
        assertTrue(blocked.missing.stream().anyMatch(gap -> gap.stationMissing));
        assertTrue(blocked.missing.stream().anyMatch(gap -> !gap.stationMissing && gap.item.equals(ORE)
                && gap.missingCount == 3));
        assertTrue(blocked.stages.isEmpty());
    }

    @Test
    void distinguishesMissingNaturalInputsAndUnresolvedIntermediatesInTheTree() {
        craft("part", PART, 1, consumed(WATER, 1000), consumed(INGOT, 2));
        ProductionPlan blocked = plan(1, Map.of(WATER, 350));
        RecipeTreeNode water = blocked.rootTree.children.stream().filter(n -> n.item.equals(WATER)).findFirst().orElseThrow();
        RecipeTreeNode ingot = blocked.rootTree.children.stream().filter(n -> n.item.equals(INGOT)).findFirst().orElseThrow();
        assertTrue(water.isGatherableShortage());
        assertFalse(water.isUntracedShortage());
        assertTrue(ingot.isUntracedShortage());
        assertFalse(ingot.isGatherableShortage());
        assertTrue(blocked.summary.contains("650 mB"), blocked.summary);
        assertTrue(blocked.routeMaterialShortfalls.contains("650 mB"));
    }

    @Test
    void honorsAChosenChemicalFeedstockEvenWhenItIsNormallyGathered() {
        ItemKey seed = ItemKey.of("test:oil_seed");
        craft("part", PART, 1, consumed(OIL, 500));
        RecipeStep extract = process(DISTILLERY, seed, 4, OIL, 250);
        checkMaterials(1, Map.of(), Map.of(OIL, 500));
        Map<String, String> pins = Map.of(OIL.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(extract));
        ProductionPlan pinned = ProductionPlanner.plan(PART, 1, true, Map.of(), stations, source, pins);
        assertFalse(pinned.success);
        assertFalse(pinned.rootTree.hasUnverifiedBranch);
        assertEquals(1, pinned.missing.size());
        assertEquals(seed, pinned.missing.get(0).item);
        assertEquals(8, pinned.missing.get(0).missingCount);
        assertTrue(ProductionPlanner.plan(PART, 1, true, Map.of(seed, 8), stations, source, pins).success);
    }

    @Test
    void tracesBothFluidHatchesOfAMultiblockAndReusesExistingChemicalIntermediates() {
        String large = "gt.recipe.largechemicalreactor";
        BlockPos3 first = new BlockPos3(5, 64, 1);
        BlockPos3 second = new BlockPos3(5, 64, 2);
        stations.add(WorldStation.gtMultiblock(new BlockPos3(5, 64, 0), large, "LCR", 3, 1,
                0, false, List.of(), List.of(), List.of(), List.of(first, second),
                List.of(new BlockPos3(6, 64, 1))));
        ItemKey distilled = ItemKey.fluid("ic2distilledwater");
        process(DISTILLERY, OIL, 1000, NAPHTHA, 500);
        process(DISTILLERY, WATER, 1000, distilled, 1000);
        add(new RecipeStep("polymer", RecipeStep.Kind.GT_MACHINE, large, 2, -1, 40,
                List.of(consumed(distilled, 1000), consumed(NAPHTHA, 250)), List.of(), false, POLYMER, 300, List.of()));
        craft("part", PART, 1, consumed(POLYMER, 200));
        checkMaterials(5, Map.of(POLYMER, 100, distilled, 500, WATER, 80, NAPHTHA, 250), Map.of(OIL, 1000, WATER, 2920));
    }

    private static final ItemKey MARS = new ItemKey("gregtech:gt.blockores", 12345, "火星铁矿石",
            Set.of("oreIron", "oreMarsIron"));

    private RecipeTreeNode coldPreview(Map<ItemKey, Integer> stock, Map<String, String> pins) {
        var search = new RecipeSearch(stock, stations, source, pins, null, null, () -> false);
        return search.buildDiagnosticTree(PART, 1, 1, 0L);
    }

    @Test
    void coldPreviewKeepsStockedSmeltingEvenWhenAnEarlierBranchUsedTheTimeBudget() {
        craft("steam-macerator", PART, 1, consumed(WATER, 1), consumed(INGOT, 6), consumed(INGOT, 2));
        for (int i = 0; i < 300; i++) smelt(gt(i + 200, "rawOreIron"));
        smelt(RAW);
        var tree = coldPreview(Map.of(RAW, 7), Map.of());
        var six = tree.children.stream().filter(n -> INGOT.equals(n.item) && n.requiredCount == 6).findFirst().orElseThrow();
        assertNotNull(six.recipe);
        assertEquals(RecipeStep.Kind.SMELTING, six.recipe.kind);
        assertEquals(RAW, six.children.get(0).item);
        assertEquals(6, six.children.get(0).fromStockCount);
        assertFalse(six.missing);
        var two = tree.children.stream().filter(n -> INGOT.equals(n.item) && n.requiredCount == 2).findFirst().orElseThrow();
        assertEquals(1, two.children.get(0).fromStockCount);
        assertTrue(two.missing);
        assertEquals(1, ProductionPlanner.collectLeafMissingRequirements(tree).stream()
                .filter(missing -> RAW.equals(missing.item)).findFirst().orElseThrow().missingCount);
    }

    @Test
    void coldPreviewDoesNotInventOreSmeltingOrOverrideTheChosenRecipe() {
        craft("steam-macerator", PART, 1, consumed(INGOT, 6));
        smelt(ORE);
        assertNull(coldPreview(Map.of(RAW, 6), Map.of()).children.get(0).recipe);
        String pin = PinnedRecipeSpec.encodeIndexedChoice(recipes.get(INGOT).get(0));
        smelt(RAW);
        var pinned = coldPreview(Map.of(RAW, 6), Map.of(INGOT.canonicalKey(), pin)).children.get(0);
        assertTrue(pinned.missing);
        assertTrue(pinned.recipe == null || pinned.recipe.inputs.get(0).accepts(ORE));
        var partial = coldPreview(Map.of(INGOT, 2, RAW, 4), Map.of()).children.get(0);
        assertEquals(2, partial.fromStockCount);
        assertEquals(4, partial.batches);
    }

    @Test
    void stockedOreWithoutAFurnaceShowsTheMissingStationAndNotAnUnverifiedIngot() {
        craft("steam-macerator", PART, 1, consumed(INGOT, 6));
        smelt(RAW);
        stations.clear();
        var child = coldPreview(Map.of(RAW, 6), Map.of()).children.get(0);
        assertNotNull(child.recipe);
        assertNull(child.station);
        assertTrue(child.missing);
        assertFalse(child.hasUnverifiedBranch);
        assertEquals(6, child.children.get(0).fromStockCount);
        assertTrue(ProductionPlanner.collectLeafMissingRequirements(child).stream().anyMatch(m -> m.stationMissing));
        assertFalse(plan(1, Map.of(RAW, 6)).success);
    }

    @Test
    void craftingRecoveryOfMachineCasingsIsNotAnIngotSourceButStorageBlocksStillAre() {
        var casing = ItemKey.of("IC2:blockMachine");
        var block = ItemKey.of("minecraft:iron_block");
        craft("dismantle", INGOT, 8, consumed(casing, 1));
        craft("unpack", INGOT, 9, consumed(block, 1));
        smelt(RAW);
        assertFalse(ironPlan(Map.of(casing, 1), "").success);
        assertTrue(ironPlan(Map.of(block, 1), "").success);
        assertTrue(ironPlan(Map.of(RAW, 4), "").success);
        assertFalse(ProductionPlanner.diagnosticRecipeChoices(INGOT, source).stream()
                .anyMatch(recipe -> recipe.recipeId.equals("dismantle")));
    }

    private RecipeStep sharedFurnaceRecipe() {
        return add(new RecipeStep("furnace:" + MARS.canonicalKey() + "->" + INGOT.canonicalKey(),
                RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                List.of(IngredientSpec.consumedAny(List.of(MARS, ORE), 1, "铁矿石")),
                List.of(), false, INGOT, 1, List.of()));
    }

    private ProductionPlan ironPlan(Map<ItemKey, Integer> stock, String pin) {
        return ProductionPlanner.plan(INGOT, 4, true, stock, stations, source,
                pin.isEmpty() ? Map.of() : Map.of(INGOT.canonicalKey(), pin), null, null);
    }

    @Test
    void unstockedFurnaceAlternativesPreferOrdinaryOreEvenWithoutWorldIndex() {
        sharedFurnaceRecipe();
        assertEquals(ORE, ironPlan(Map.of(), "").missing.get(0).item);
        assertEquals(ORE, ironPlan(Map.of(), "vanilla:furnace").missing.get(0).item);
    }

    @Test
    void furnaceUsesOreInStockAndHonorsTheActualFocusedInput() {
        RecipeStep recipe = sharedFurnaceRecipe();
        assertTrue(ironPlan(Map.of(MARS, 4), "").success);
        for (ItemKey focused : List.of(ORE, MARS)) {
            String pin = PinnedRecipeSpec.encodeWithFocusedInputs(recipe,
                    List.of(PinnedRecipeSpec.SlotInput.single(focused, 1)));
            ProductionPlan blocked = ironPlan(Map.of(), pin);
            assertEquals(focused, blocked.missing.get(0).item);
            assertEquals(4, blocked.missing.get(0).missingCount);
            assertTrue(ironPlan(Map.of(focused, 4), pin).success);
        }
    }

    @Test
    void independentFurnaceCardsDoNotPreferTheFirstRegisteredSpaceOre() {
        smelt(MARS);
        smelt(ORE);
        assertEquals(ORE, ironPlan(Map.of(), "").missing.get(0).item);
        Collections.reverse(recipes.get(INGOT));
        assertEquals(ORE, ironPlan(Map.of(), "").missing.get(0).item);
    }
}
