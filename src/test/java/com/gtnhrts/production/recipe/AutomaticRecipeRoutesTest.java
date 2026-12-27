package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class AutomaticRecipeRoutesTest {
    private static final ItemKey INGOT = tagged("ingotStainlessSteel");
    private static final ItemKey BLOCK = tagged("blockStainlessSteel");
    private static final ItemKey DUST = tagged("dustStainlessSteel");
    private static final ItemKey IRON = tagged("dustIron");
    private static final ItemKey CHROME = tagged("dustChrome");
    private static final ItemKey PART = ItemKey.of("example:part");
    private final List<WorldStation> machines = new ArrayList<>();
    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();
    private final RefillRoutes refills = new RefillRoutes();
    private final IRecipeSource source = new IRecipeSource() {
        @Override public List<RecipeStep> findRecipesProducing(ItemKey item) {
            return recipes.getOrDefault(item, List.of());
        }
        @Override public RefillRoutes refillRoutes() { return refills; }
    };

    private static ItemKey tagged(String tag) {
        return new ItemKey("example:" + tag, 0, "untranslated", Set.of(tag));
    }

    private RecipeStep add(String id, String machine, ItemKey target, int count, IngredientSpec... inputs) {
        boolean grid = machine.isEmpty();
        String map = grid ? "vanilla:crafting_table" : "gt.recipe." + machine;
        if (!grid && machines.stream().noneMatch(st -> st.machineId.equals(map))) {
            machines.add(WorldStation.gtMachine(new BlockPos3(machines.size(), 64, 0), map, machine, 2, 101, -1));
        }
        var recipe = new RecipeStep(id, grid ? RecipeStep.Kind.CRAFTING_2X2 : RecipeStep.Kind.GT_MACHINE,
                map, grid ? 0 : 1, -1, grid ? 1 : 60, List.of(inputs), List.of(), false, target, count, List.of());
        recipes.computeIfAbsent(target, ignored -> new ArrayList<>()).add(recipe);
        return recipe;
    }

    private ProductionPlan plan(ItemKey target, Map<ItemKey, Integer> stock, Map<String, String> pins) {
        return ProductionPlanner.plan(target, 1, true, stock, machines, source, pins, null, null);
    }

    private ProductionPlan plan(ItemKey target, Map<ItemKey, Integer> stock) {
        return plan(target, stock, Map.of());
    }

    private static Map<String, String> choose(RecipeStep recipe) {
        return Map.of(recipe.primaryOutput.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(recipe));
    }

    @Test void grindingAndUnpackingRemainAvailableAcrossMetalsWithoutLocalizedNames() {
        for (String metal : List.of("StainlessSteel", "Iron", "Copper", "RedAlloy")) {
            var dust = tagged("dust" + metal);
            var ingot = tagged("ingot" + metal);
            var block = tagged("block" + metal);
            for (String mill : List.of("macerator", "pulverizer", "hammer")) {
                for (var feed : List.of(ingot, block, tagged("rawOre" + metal))) {
                    var recipe = add(mill + "-" + feed.registryId, mill, dust, feed == block ? 9 : 1, consumed(feed, 1));
                    assertSame(recipe, plan(dust, Map.of(feed, 1), choose(recipe)).rootTree.recipe);
                }
            }
            var unpack = add("unpack-" + metal, "", ingot, 9, consumed(block, 1));
            assertSame(unpack, plan(ingot, Map.of(block, 1)).rootTree.recipe);
        }
    }

    @Test void aMortarRecipeAcceptsEitherIngredientWithoutChangingItsGridOrConsumingTheTool() {
        var tool = tagged("craftingToolMortar");
        var mortar = IngredientSpec.tool(List.of(tool), "tool");
        var ingot = tagged("ingotIron");
        var ore = tagged("crushedIron");
        var alternatives = IngredientSpec.consumedAny(List.of(ingot, ore), 1, "feed");
        var mixed = new RecipeStep("mixed", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(alternatives, mortar), java.util.Arrays.asList(alternatives, null, mortar, null),
                true, IRON, 1, List.of());
        recipes.put(IRON, List.of(mixed));
        for (var material : List.of(ingot, ore)) {
            var order = plan(IRON, Map.of(material, 1, tool, 1));
            assertTrue(order.success, order.summary);
            assertEquals(Map.of(material, 1), order.baseResourcesUsed);
            assertSame(mortar, mixed.craftingGrid.get(2));
            assertEquals(List.of(ingot, ore), mixed.craftingGrid.get(0).alternatives);
        }
    }

    @Test void grindingAndCompressionUseRegisteredOutputsIncludingDifferentMetalForms() {
        var forms = Map.of("WroughtIron", "Iron", "AnnealedCopper", "Copper", "StainlessSteel", "StainlessSteel");
        for (var pair : forms.entrySet()) {
            for (String prefix : List.of("ingot", "block")) {
                var input = tagged(prefix + pair.getKey());
                var output = tagged("dust" + pair.getValue());
                var recipe = add(input.registryId, "macerator", output, 1, consumed(input, 1));
                assertSame(recipe, plan(output, Map.of(input, 1)).rootTree.recipe);
            }
        }
        for (String raw : List.of("NetherQuartz", "CertusQuartz", "RedGranite", "BlackGranite",
                "Basalt", "Redstone", "Marble", "Glass", "Coal")) {
            var block = tagged("block" + raw);
            var dust = tagged("dust" + raw);
            var recipe = add(raw, "macerator", dust, 1, consumed(block, 1));
            assertSame(recipe, plan(dust, Map.of(block, 1)).rootTree.recipe);
        }
        var board = tagged("plateWoodSealed");
        var pulp = tagged("dustWoodSealed");
        var press = add("sealed", "compressor", board, 1, consumed(pulp, 1));
        assertSame(press, plan(board, Map.of(pulp, 1)).rootTree.recipe);
    }

    @Test void aChosenMixerIsUsedInBothPreviewAndExecutionRegardlessOfIndexOrder() {
        var grind = add("grind", "macerator", DUST, 1, consumed(INGOT, 1));
        var mix = add("mix", "mixer", DUST, 9, consumed(IRON, 8), consumed(CHROME, 1));
        add("part", "", PART, 1, consumed(DUST, 1));
        var stock = Map.of(INGOT, 1, IRON, 8, CHROME, 1);
        for (int pass = 0; pass < 2; pass++) {
            for (ItemKey target : List.of(PART, DUST)) {
                var previews = new ArrayList<ProductionPlan>();
                var order = ProductionPlanner.planWithPreview(target, 1, true, stock, machines, source,
                        choose(mix), null, null, previews::add, () -> false);
                assertTrue(order.success, order.summary);
                assertEquals(Map.of(IRON, 8, CHROME, 1), order.baseResourcesUsed);
                var root = previews.get(0).rootTree;
                assertSame(mix, target == PART ? root.children.get(0).recipe : root.recipe);
            }
            Collections.reverse(recipes.get(DUST));
        }
        assertSame(grind, plan(DUST, Map.of(INGOT, 1)).rootTree.recipe);
        assertSame(grind, plan(DUST, stock).rootTree.recipe);
    }

    @Test void aSelectedChainCanOverrideAReadySingleStepForThisOrderOnly() {
        var grind = add("grind", "macerator", DUST, 1, consumed(INGOT, 1));
        var mix = add("mix", "mixer", DUST, 9, consumed(IRON, 8), consumed(CHROME, 1));
        var ore = tagged("rawOreChrome");
        add("crush", "macerator", CHROME, 1, consumed(ore, 2));
        var stock = Map.of(INGOT, 1, IRON, 8, ore, 2);
        var previews = new ArrayList<ProductionPlan>();
        var order = ProductionPlanner.planWithPreview(DUST, 1, true, stock, machines, source,
                choose(mix), null, null, previews::add, () -> false);
        assertTrue(order.success, order.summary);
        assertSame(mix, order.rootTree.recipe);
        assertSame(mix, previews.get(0).rootTree.recipe);
        assertSame(grind, plan(DUST, Map.of(INGOT, 1, IRON, 8, ore, 1)).rootTree.recipe);
        machines.removeIf(station -> station.machineId.equals(mix.machineId));
        assertSame(grind, plan(DUST, stock).rootTree.recipe);
    }

    @Test void aPreferredIntermediateCannotStealAnotherBranchsOnlyMaterial() {
        var cover = ItemKey.of("example:cover");
        var wire = ItemKey.of("example:wire");
        var screw = ItemKey.of("example:screw");
        var billet = ItemKey.of("example:billet");
        add("grind", "macerator", DUST, 1, consumed(INGOT, 1));
        add("wire", "", wire, 2, consumed(billet, 1));
        add("screw", "", screw, 1, consumed(billet, 1));
        add("powder-cover", "", cover, 1, consumed(DUST, 1));
        var wireCover = add("wire-cover", "", cover, 1, consumed(wire, 2));
        add("product", "", PART, 1, consumed(cover, 1), consumed(screw, 1));
        var limited = Map.of(INGOT, 1, billet, 1);
        var search = new RecipeSearch(limited, machines, source, Map.of(), null, null, () -> false);
        var result = search.solve(PART, 1);
        assertNotNull(result);
        assertEquals("powder-cover", result.children.get(0).recipe.recipeId);
        var abundant = plan(PART, Map.of(INGOT, 1, billet, 2), choose(wireCover));
        assertTrue(abundant.success, abundant.summary);
        assertEquals(Map.of(billet, 2), abundant.baseResourcesUsed);
    }

    @Test void aReadyFallbackStillAppearsInPreviewWithManyUnavailableProductionVariants() {
        for (int i = 0; i < 20; i++) {
            add("missing-" + i, "mixer", DUST, 1, consumed(ItemKey.of("example:feed_" + i), 1));
        }
        var grind = add("grind", "macerator", DUST, 1, consumed(INGOT, 1));
        var previews = new ArrayList<ProductionPlan>();
        var order = ProductionPlanner.planWithPreview(DUST, 1, true, Map.of(INGOT, 1), machines, source,
                Map.of(), null, null, previews::add, () -> false);
        assertTrue(order.success, order.summary);
        assertSame(grind, order.rootTree.recipe);
        assertSame(grind, previews.get(0).rootTree.recipe);
        assertTrue(previews.get(0).missing.isEmpty());
    }

    @Test void grindingIngotsOrBlocksWorksAutomaticallyAndWithAnExplicitPattern() {
        var grind = add("grind", "macerator", DUST, 1, consumed(INGOT, 1));
        var crush = add("crush", "macerator", DUST, 9, consumed(BLOCK, 1));
        assertSame(crush, plan(DUST, Map.of(BLOCK, 1)).rootTree.recipe);
        assertTrue(ProductionPlanner.treeRecipeChoices(DUST, source, machines).recipes().contains(grind));
        var stock = Map.of(INGOT, 1);
        var manual = Map.of(DUST.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(grind));
        assertTrue(plan(DUST, stock, manual).success);
        var patterns = new LinkedHashMap<>(manual);
        patterns.put(ProductionQueue.MANUAL_TREE_KEY, "1");
        assertTrue(plan(DUST, stock, patterns).success);
        var legacy = DisabledRecipes.EMPTY.disable(grind);
        var blocked = ProductionPlanner.plan(DUST, 1, true, stock, machines, legacy.applyTo(source), manual);
        assertFalse(blocked.success);
        assertTrue(blocked.stages.isEmpty());
        var available = ProductionPlanner.plan(DUST, 1, true, Map.of(BLOCK, 1), machines,
                legacy.applyTo(source), Map.of());
        assertSame(crush, available.rootTree.recipe);
    }

    @Test void unavailableManualChoiceKeepsItsReasonEvenWhenTheOrderIsForAdditionalStock() {
        add("grind", "macerator", DUST, 1, consumed(INGOT, 1));
        add("part", "", PART, 1, consumed(DUST, 1));
        var staleChoice = Map.of(DUST.canonicalKey(), "gt.recipe.removed");
        for (var stock : List.of(Map.of(INGOT, 1), Map.of(INGOT, 1, DUST, 8))) {
            var previews = new ArrayList<ProductionPlan>();
            var order = ProductionPlanner.planWithPreview(DUST, 1, true, stock, machines, source,
                    staleChoice, null, null, previews::add, () -> false);
            assertFalse(order.success);
            assertEquals(PlanDiagnostics.unavailablePinReason(), order.rootTree.statusNote);
            assertEquals(previews.get(0).rootTree.statusNote, order.rootTree.statusNote);
            assertTrue(order.availabilitySummary().contains(order.rootTree.statusNote));
            assertTrue(order.missing.isEmpty());
        }
        var part = plan(PART, Map.of(INGOT, 1), staleChoice);
        assertFalse(part.success);
        assertEquals(DUST, part.missing.get(0).item);
        assertEquals(1, part.missing.get(0).missingCount);
        assertTrue(part.missing.get(0).unavailablePin());
        assertTrue(plan(PART, Map.of(DUST, 1), staleChoice).success);
    }

    @Test void woodPulpCanSupplyCompressedBoardsButExistingBoardsAreUsedFirst() {
        var board = tagged("plateWood");
        var pulp = tagged("dustWood");
        var log = tagged("logWood");
        var sticks = tagged("stickWood");
        add("grind", "macerator", pulp, 8, consumed(log, 1));
        var press = add("press", "compressor", board, 1, consumed(pulp, 8));
        add("sticks", "lathe", sticks, 2, consumed(board, 1));
        assertTrue(plan(pulp, Map.of(log, 1)).success);
        var stocked = plan(sticks, Map.of(board, 1, log, 1));
        assertEquals(Map.of(board, 1), stocked.baseResourcesUsed);
        assertEquals(1, stocked.stages.size());
        assertTrue(plan(sticks, Map.of(log, 1)).success);
        assertTrue(plan(sticks, Map.of(log, 1), Map.of(board.canonicalKey(),
                PinnedRecipeSpec.encodeIndexedChoice(press))).success);
    }

    @Test void mixedSlotsRetainOrdinaryMaterialsAndTheirChanceWithoutEditingTheSource() {
        var ore = tagged("rawOreStainlessSteel");
        var mixed = IngredientSpec.consumedAny(List.of(INGOT, ore), 1, "mixed").withConsumptionChance(7500);
        var recipe = add("mixed", "macerator", DUST, 1, mixed);
        for (var feed : List.of(INGOT, ore)) {
            var stock = Map.of(feed, 1);
            assertEquals(stock, plan(DUST, stock).baseResourcesUsed);
        }
        var pin = PinnedRecipeSpec.encodePatternChoice(recipe, Map.of(0, ore), false);
        var order = plan(DUST, Map.of(INGOT, 1, ore, 1), Map.of(DUST.canonicalKey(), pin));
        assertTrue(order.success, order.summary);
        assertEquals(Map.of(ore, 1), order.baseResourcesUsed);
        assertEquals(List.of(ore), order.rootTree.recipe.inputs.get(0).alternatives);
        assertEquals(7500, order.rootTree.recipe.inputs.get(0).consumptionChance);
        assertEquals(recipe.successfulRouteSignature(), order.rootTree.recipe.successfulRouteSignature());
        assertEquals(List.of(INGOT, ore), recipe.inputs.get(0).alternatives);
    }

    @Test void mixedSlotsCanUseBothSourcesUnlessThePlayerLocksOneMaterial() {
        var ore = tagged("rawOreStainlessSteel");
        var recipe = add("mixed", "macerator", DUST, 1, IngredientSpec.consumedAny(List.of(INGOT, ore), 1, "mixed"));
        var stock = Map.of(INGOT, 1, ore, 1);
        var both = ProductionPlanner.plan(DUST, 2, true, stock, machines, source, Map.of(), null, null);
        assertTrue(both.success, both.summary);
        assertEquals(stock, both.baseResourcesUsed);
        var pin = PinnedRecipeSpec.encodePatternChoice(recipe, Map.of(0, ore), false);
        var shortOne = ProductionPlanner.plan(DUST, 2, true, stock, machines, source,
                Map.of(DUST.canonicalKey(), pin), null, null);
        assertFalse(shortOne.success);
        assertEquals(List.of(ore), shortOne.rootTree.recipe.inputs.get(0).alternatives);
    }

    @Test void pendingPlansKeepTheirOwnPinsAndDoNotShareOrderCacheEntries() {
        var grind = add("grind", "macerator", DUST, 1, consumed(INGOT, 1));
        var mix = add("mix", "mixer", DUST, 9, consumed(IRON, 8), consumed(CHROME, 1));
        var stock = Map.of(INGOT, 1, IRON, 8, CHROME, 1);
        var context = QueuePlanCache.context(82, 1, 1, "zh_CN", null, null, machines);
        var pins = new LinkedHashMap<>(choose(grind));
        var key = QueuePlanCache.orderKey(context, DUST, 1, pins, stock);
        pins.putAll(choose(mix));
        assertEquals(key, QueuePlanCache.orderKey(context, DUST, 1, choose(grind), stock));
        assertNotEquals(key, QueuePlanCache.orderKey(context, DUST, 1, pins, stock));
        assertSame(grind, plan(DUST, stock, choose(grind)).rootTree.recipe);
        assertSame(mix, plan(DUST, stock, pins).rootTree.recipe);
    }

    @Test void aChangedSelectionCannotReuseAnOldRefillHint() {
        var grind = add("grind", "macerator", DUST, 1, consumed(INGOT, 1));
        var mix = add("mix", "mixer", DUST, 9, consumed(IRON, 8), consumed(CHROME, 1));
        var stock = Map.of(INGOT, 1);
        var inFlight = plan(DUST, stock, choose(grind));
        assertTrue(inFlight.success, inFlight.summary);
        var choices = new LinkedHashMap<String, String>();
        PlanDiagnostics.collectDiagnosticGuidedPins(inFlight.rootTree, choices);
        refills.remember(DUST, 1, choose(grind), choices, stock, machines, PlanDiagnostics.replaySource(inFlight.rootTree));
        assertNotNull(refills.lookup(DUST, 1, choose(grind), stock, machines));
        assertNull(refills.lookup(DUST, 1, choose(mix), stock, machines));
        assertNull(refills.lookup(DUST, 1, Map.of(), stock, machines));
    }

    @Test void aNewSelectionAndStockCanReplaceAReplayedGrindingRoute() {
        add("grind", "macerator", DUST, 1, consumed(INGOT, 1));
        var mix = add("mix", "mixer", DUST, 9, consumed(IRON, 8), consumed(CHROME, 1));
        var stock = Map.of(INGOT, 1);
        var previous = plan(DUST, stock);
        assertTrue(previous.success, previous.summary);
        var choices = new LinkedHashMap<String, String>();
        PlanDiagnostics.collectDiagnosticGuidedPins(previous.rootTree, choices);
        refills.remember(DUST, 1, Map.of(), choices, stock, machines, PlanDiagnostics.replaySource(previous.rootTree));
        assertSame(mix, plan(DUST, Map.of(INGOT, 1, IRON, 8, CHROME, 1), choose(mix)).rootTree.recipe);
    }
}
