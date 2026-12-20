package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.*;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/** 流体产物可能是副产物、装罐前的原液或真正的供给。分别核对求解和缺料树。 */
class FluidSupplyTest {
    private static final ItemKey STEAM = ItemKey.fluid("steam");
    private static final ItemKey WATER = ItemKey.fluid("water");
    private static final ItemKey FUEL = ItemKey.fluid("liquid_light_fuel");
    private static final ItemKey CRACKED = ItemKey.fluid("severelysteamcracked.lightfuel");
    private static final ItemKey KOH = ItemKey.of("test:potassium_hydroxide");
    private static final ItemKey ACID = ItemKey.fluid("nitricacid");
    private static final ItemKey SALTPETER = ItemKey.of("test:saltpeter");
    private static final String REACTOR = "gt.recipe.chemicalreactor";
    private static final String EXTRACTOR = "gt.recipe.fluidextractor";
    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();
    private final Map<ItemKey, Integer> stock = new LinkedHashMap<>();
    private final Map<String, String> pins = new HashMap<>();
    private final List<WorldStation> stations = new ArrayList<>();
    private final IRecipeSource source = key -> recipes.getOrDefault(key, Collections.emptyList());

    private void machine(String id) {
        BlockPos3 pos = new BlockPos3(stations.size(), 64, 0);
        if (id.equals("gt.recipe.thermalboiler") || id.equals("gt.recipe.largechemicalreactor")) {
            stations.add(WorldStation.gtMultiblock(pos, id, id, 2, 1, 0, false, Collections.emptyList(),
                    Collections.singletonList(new BlockPos3(0, 65, 1)), Collections.singletonList(new BlockPos3(0, 65, -1)),
                    Arrays.asList(new BlockPos3(0, 64, 1), new BlockPos3(0, 64, 2)),
                    Collections.singletonList(new BlockPos3(0, 64, -1))));
        } else {
            stations.add(WorldStation.gtMachine(pos, id, id, 2, 1, -1));
        }
    }

    private RecipeStep add(String id, ItemKey output, int count, IngredientSpec... inputs) {
        return addWithExtra(id, output, count, null, 0, inputs);
    }

    private RecipeStep addWithExtra(String id, ItemKey output, int count, ItemKey extra, int quantity,
                                    IngredientSpec... inputs) {
        List<RecipeStep> list = recipes.computeIfAbsent(output, k -> new ArrayList<>());
        RecipeStep step = new RecipeStep(id + ":" + output.canonicalKey() + ":" + list.size(),
                RecipeStep.Kind.GT_MACHINE, id, 1, -1, 20, Arrays.asList(inputs),
                Collections.emptyList(), false, output, count, extra == null ? Collections.emptyList()
                : Collections.singletonList(new RecipeStep.ItemAmount(extra, quantity)));
        list.add(step);
        return step;
    }

    private ProductionPlan plan(ItemKey target, int count) {
        return ProductionPlanner.plan(target, count, true, stock, stations, source, pins);
    }

    private static void gap(ProductionPlan plan, ItemKey expected, int amount) {
        assertFalse(plan.success, plan.summary);
        assertFalse(plan.rootTree.hasUnverifiedBranch, plan.summary);
        assertEquals(1, plan.missing.size(), plan.summary);
        ProductionPlan.MissingRequirement gap = plan.missing.get(0);
        assertFalse(gap.stationMissing, plan.summary);
        assertEquals(expected, gap.item, plan.summary);
        assertEquals(amount, gap.missingCount, plan.summary);
    }

    @Test
    void crackingUsesBoilerSupplyEvenIfTheAcidReactionCouldRun() {
        machine(REACTOR);
        machine("gt.recipe.largechemicalreactor");
        add("gt.recipe.largechemicalreactor", CRACKED, 800, consumed(FUEL, 2000), consumed(STEAM, 1000));
        addWithExtra(REACTOR, STEAM, 16000, SALTPETER, 1, consumed(KOH, 1), consumed(ACID, 5000));
        stock.put(FUEL, 2000);
        gap(plan(CRACKED, 800), STEAM, 1000);
        stock.put(KOH, 1);
        stock.put(ACID, 5000);
        stock.put(STEAM, 625);
        ProductionPlan partial = plan(CRACKED, 800);
        gap(partial, STEAM, 375);
        assertTrue(partial.routeDiagnosticNote.contains("375"));
        assertTrue(partial.routeDiagnosticNote.contains("锅炉") || partial.routeDiagnosticNote.contains("boiler"));
        assertNull(partial.rootTree.children.stream().filter(n -> n.item.equals(STEAM)).findFirst().get().recipe);
        stock.put(STEAM, 1000);
        ProductionPlan full = plan(CRACKED, 800);
        assertTrue(full.success, full.summary);
        assertEquals(1, full.stages.size());
        assertEquals(1000, full.baseResourcesUsed.get(STEAM).intValue());
        assertFalse(full.baseResourcesUsed.containsKey(ACID));
    }

    @Test
    void saltpeterStillProducesSteamForTheNextStep() {
        machine(REACTOR);
        addWithExtra(REACTOR, SALTPETER, 1, STEAM, 16000, consumed(KOH, 1), consumed(ACID, 5000));
        ItemKey result = ItemKey.of("test:result");
        add(REACTOR, result, 1, consumed(SALTPETER, 1), consumed(STEAM, 1000));
        stock.put(KOH, 1);
        stock.put(ACID, 5000);
        ProductionPlan plan = plan(result, 1);
        assertTrue(plan.success, plan.summary);
        assertEquals(2, plan.stages.size());
        assertTrue(plan.stages.get(1).dependsOn.contains(0));
    }

    @Test
    void thermalBoilerAndExistingBottlesWorkWithoutOrderingMissingBottles() {
        ItemKey lava = ItemKey.fluid("lava");
        ItemKey bottle = ItemKey.of("Railcraft:fluid.steam.bottle");
        String boiler = "gt.recipe.thermalboiler";
        add(boiler, STEAM, 16000, consumed(lava, 1000), consumed(WATER, 100));
        add(EXTRACTOR, STEAM, 1000, consumed(bottle, 1));
        machine(EXTRACTOR);
        gap(plan(STEAM, 1000), STEAM, 1000);
        stock.put(bottle, 1);
        assertTrue(plan(STEAM, 1000).success);
        stock.clear();
        machine(boiler);
        stock.put(lava, 1000);
        stock.put(WATER, 100);
        ProductionPlan supply = plan(STEAM, 16000);
        assertTrue(supply.success, supply.summary);
        assertEquals(boiler, supply.rootTree.recipe.machineId);
    }

    @Test
    void onlyOverworldFeedstocksAreNatural() {
        for (String id : Arrays.asList("gas_natural_gas", "liquid_light_oil", "liquid_medium_oil", "liquid_heavy_oil")) {
            assertTrue(RawMaterials.canGather(ItemKey.fluid(id)), id);
        }
        for (String id : Arrays.asList("liquid_extra_heavy_oil", "liquid_light_fuel", "liquid_heavy_fuel",
                "liquid_naphtha", "severelysteamcracked.lightfuel", "molten.plastic", "steam", "ic2steam")) {
            assertFalse(RawMaterials.canGather(ItemKey.fluid(id)), id);
        }
    }

    @Test
    void waterDoesNotSpendAcidsAndHandPickedRecipesRemainAvailable() {
        machine(REACTOR);
        RecipeStep reaction = addWithExtra(REACTOR, WATER, 1000, SALTPETER, 1, consumed(ACID, 5000));
        stock.put(ACID, 5000);
        gap(plan(WATER, 1000), WATER, 1000);
        pins.put(WATER.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(reaction));
        assertTrue(plan(WATER, 1000).success);
        pins.clear();
        machine(EXTRACTOR);
        stock.put(ItemKey.of("minecraft:snow"), 1);
        add(EXTRACTOR, WATER, 1000, consumed(ItemKey.of("minecraft:snow"), 1));
        ProductionPlan fromSnow = plan(WATER, 1000);
        assertTrue(fromSnow.success, fromSnow.summary);
        assertEquals(EXTRACTOR, fromSnow.rootTree.recipe.machineId);
    }

    private static final ItemKey DISTILLED = ItemKey.fluid("ic2distilledwater");
    private static final ItemKey BLANK = ItemKey.of("test:blank");
    private static final ItemKey SLICE = ItemKey.of("test:slice");
    private static final ItemKey ASSEMBLY = ItemKey.of("test:assembly");
    private static final ItemKey INGOT = ItemKey.of("test:ingot");

    private RecipeStep cuttingRoutes() {
        String cutter = "gt.recipe.cuttingsaw";
        String freezer = "gt.recipe.fluidsolidifier";
        String canner = "gt.recipe.canner";
        String press = "gt.recipe.bender";
        for (String id : Arrays.asList(cutter, freezer, canner, press, REACTOR)) machine(id);
        ItemKey mold = ItemKey.of("test:block_mold");
        ItemKey snow = ItemKey.of("minecraft:snow");
        ItemKey cell = ItemKey.of("IC2:itemCellEmpty#fluid=water");
        ItemKey empty = new ItemKey("IC2:itemCellEmpty", 0, "空单元", Set.of("cellEmpty"));
        add(freezer, snow, 1, IngredientSpec.nonConsumedCatalyst(mold), consumed(DISTILLED, 1000));
        add(canner, cell, 1, consumed(snow, 1), consumed(empty, 1));
        addWithExtra(canner, WATER, 1000, empty, 1, consumed(cell, 1));
        add(press, BLANK, 1, consumed(INGOT, 1));
        RecipeStep plain = add(cutter, SLICE, 1, consumed(BLANK, 1), consumed(WATER, 100));
        add(cutter, SLICE, 1, consumed(BLANK, 1), consumed(DISTILLED, 75));
        add(REACTOR, ASSEMBLY, 1, consumed(SLICE, 1));
        stock.put(mold, 1);
        stock.put(empty, 1);
        stock.put(DISTILLED, 1000);
        stock.put(INGOT, 2);
        return plain;
    }

    @Test
    void nestedCutterUsesDistilledStockWithoutFreezingItIntoSnow() {
        cuttingRoutes();
        ProductionPlan result = plan(ASSEMBLY, 2);
        assertTrue(result.success, result.summary);
        assertEquals(150, result.baseResourcesUsed.get(DISTILLED), result.summary);
        assertEquals(3, result.stages.size());
    }

    @Test
    void cutterPreviewAndChoicesPreferStockedFluidWhileBlankIsMissing() {
        RecipeStep plain = cuttingRoutes();
        stock.remove(INGOT);
        ProductionPlan result = plan(SLICE, 2);
        gap(result, INGOT, 2);
        assertSame(recipes.get(SLICE).get(1), result.rootTree.recipe);
        List<RecipeStep> choices = ProductionPlanner.recipeChoiceCandidates(SLICE, 2, stock, stations, source, null);
        assertEquals(2, choices.size());
        assertSame(plain, choices.get(1));
    }

    @Test
    void partialDistilledStockDoesNotCoverTheWholeCuttingOrder() {
        RecipeStep plain = cuttingRoutes();
        stock.put(DISTILLED, 149);
        stock.put(ItemKey.of("minecraft:snow"), 1);
        ProductionPlan result = plan(SLICE, 2);
        assertTrue(result.success, result.summary);
        assertSame(plain, result.rootTree.recipe);
        assertFalse(result.baseResourcesUsed.containsKey(DISTILLED));
    }

    @Test
    void waterOnlyCutterStillNeedsAnActualWaterSource() {
        RecipeStep plain = cuttingRoutes();
        recipes.put(SLICE, Collections.singletonList(plain));
        ProductionPlan result = plan(SLICE, 2);
        assertTrue(result.success, result.summary);
        assertEquals(1000, result.baseResourcesUsed.get(DISTILLED));
        recipes.remove(WATER);
        gap(plan(SLICE, 2), WATER, 200);
    }

    @Test
    void cutterHonorsExplicitWaterAndUsesCheapWaterWhenAlreadyStocked() {
        RecipeStep plain = cuttingRoutes();
        pins.put(SLICE.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(plain));
        ProductionPlan pinned = plan(SLICE, 2);
        assertTrue(pinned.success, pinned.summary);
        assertEquals(1000, pinned.baseResourcesUsed.get(DISTILLED));
        pins.clear();
        stock.put(WATER, 200);
        ProductionPlan stocked = plan(ASSEMBLY, 2);
        assertTrue(stocked.success, stocked.summary);
        assertEquals(200, stocked.baseResourcesUsed.get(WATER));
    }

    @Test
    void gasRoutesUseWaterOrAirInsteadOfDemandingRareCells() {
        String electro = "gt.recipe.electrolyzer";
        String centrifuge = "gt.recipe.centrifuge";
        ItemKey air = ItemKey.fluid("air");
        ItemKey empty = new ItemKey("IC2:itemCellEmpty", 0, "空单元", Set.of("cellEmpty"));
        machine(electro);
        machine(centrifuge);
        for (String gas : Arrays.asList("oxygen", "hydrogen", "nitrogen")) {
            ItemKey output = ItemKey.fluid(gas);
            ItemKey feed = gas.equals("nitrogen") ? air : WATER;
            ItemKey rare = ItemKey.of("test:rare_cell#fluid=liquid" + gas);
            add(electro, output, 1000, consumed(rare, 1));
            add(gas.equals("nitrogen") ? centrifuge : electro, output, 1000,
                    consumed(empty, 1), consumed(feed, 1000));
            ProductionPlan noStock = plan(output, 1000);
            assertEquals(2, noStock.missing.size(), noStock.summary);
            assertTrue(noStock.missing.stream().anyMatch(gap -> feed.equals(gap.item)), noStock.summary);
            stock.put(empty, 1);
            gap(plan(output, 1000), feed, 1000);
            stock.put(feed, 1000);
            assertTrue(plan(output, 1000).success);
            stock.clear();
            stock.put(rare, 1);
            assertTrue(plan(output, 1000).success);
            stock.clear();
        }
    }

    @Test
    void refiningStartsWithOilButCanDistillExistingCrackedFuel() {
        ItemKey oil = ItemKey.fluid("oil");
        ItemKey hydrogen = ItemKey.fluid("hydrogen");
        ItemKey unrefined = ItemKey.fluid("liquid_sufluriclight_fuel");
        ItemKey cracked = ItemKey.fluid("lightlyhydrocracked.heavyfuel");
        String distillery = "gt.recipe.distillery";
        String large = "gt.recipe.largechemicalreactor";
        machine(large);
        machine(distillery);
        add(distillery, FUEL, 1000, consumed(cracked, 1000));
        add(large, FUEL, 1000, consumed(unrefined, 1000), consumed(hydrogen, 500));
        add(distillery, unrefined, 500, consumed(oil, 1000));
        stock.put(hydrogen, 500);
        gap(plan(FUEL, 1000), oil, 2000);
        stock.put(cracked, 1000);
        ProductionPlan fromCracked = plan(FUEL, 1000);
        assertTrue(fromCracked.success, fromCracked.summary);
        assertEquals(distillery, fromCracked.rootTree.recipe.machineId);
    }

    @Test
    void returnedFluidIsNotNewSupplyButNetGainsAndAlternativesStaySelectable() {
        ItemKey oxygen = ItemKey.fluid("oxygen");
        RecipeStep otherProduct = addWithExtra(REACTOR, SALTPETER, 1, oxygen, 1000, consumed(oxygen, 2000));
        add(REACTOR, oxygen, 1000, consumed(oxygen, 500), consumed(oxygen, 500));
        addWithExtra(REACTOR, oxygen, 1000, SALTPETER, 1, consumed(oxygen, 2000));
        RecipeStep gain = add(REACTOR, oxygen, 2000, consumed(oxygen, 1000));
        RecipeStep alternatives = add(REACTOR, oxygen, 1000,
                IngredientSpec.consumedAny(Arrays.asList(oxygen, WATER), 1000, "gas"));
        RecipeStep catalyst = add(REACTOR, oxygen, 1000, IngredientSpec.nonConsumedCatalyst(oxygen));
        assertEquals(Arrays.asList(gain, alternatives, catalyst), source.enabledProductionRecipes(oxygen));
        assertEquals(Collections.singletonList(otherProduct), source.enabledProductionRecipes(SALTPETER));
    }

    @Test
    void directWaterHeatingIsAutomaticAndOtherSteamCoproductsDoNotEnterTheMenu() {
        String heater = "gt.recipe.fluidheater";
        machine(heater);
        machine(REACTOR);
        machine("gt.recipe.blastfurnace");
        add(REACTOR, STEAM, 16000, consumed(ACID, 5000), consumed(KOH, 1));
        add("gt.recipe.blastfurnace", STEAM, 3000, consumed(ItemKey.fluid("hydrogen"), 3000));
        add(heater, STEAM, 1000, consumed(ACID, 1));
        ItemKey distilled = ItemKey.fluid("ic2distilledwater");
        RecipeStep pure = add(heater, STEAM, 960, consumed(distilled, 6));
        RecipeStep normal = add(heater, STEAM, 960, consumed(WATER, 6));
        stock.put(ACID, 5000);
        stock.put(KOH, 1);
        stock.put(ItemKey.fluid("hydrogen"), 3000);
        List<RecipeStep> choices = ProductionPlanner.recipeChoiceCandidates(STEAM, 1000, stock, stations, source, null);
        assertEquals(Set.of(pure, normal), new HashSet<>(choices));
        gap(plan(STEAM, 1000), WATER, 12);
        for (ItemKey fluid : List.of(WATER, distilled)) {
            stock.put(fluid, 12);
            ProductionPlan result = plan(STEAM, 1000);
            assertTrue(result.success, result.summary);
            assertEquals(heater, result.rootTree.recipe.machineId);
            assertEquals(2, result.rootTree.batches);
            assertEquals(12, result.baseResourcesUsed.get(fluid).intValue());
            stock.remove(fluid);
        }
    }

    @Test
    void reachableSteamDependsOnTheActualSlotAmountAndType() {
        InGameRecipeSource.GraphBuilder graph = new InGameRecipeSource.GraphBuilder();
        ItemKey ic2 = ItemKey.fluid("ic2steam");
        ItemKey small = ItemKey.of("test:small_batch");
        graph.addRule(List.of(new int[]{graph.fluidInput(STEAM.canonicalKey(), 100)}),
                List.of(graph.intern(small.canonicalKey())));
        graph.addRule(List.of(new int[]{graph.fluidInput(STEAM.canonicalKey(), 1000),
                graph.fluidInput(ic2.canonicalKey(), 1000)}), List.of(graph.intern(CRACKED.canonicalKey())));
        InGameRecipeSource.CompiledReachabilityGraph recipes = graph.build("steam");
        ReachabilityMap partial = recipes.propagate(Map.of(STEAM, 350, ic2, 650));
        assertTrue(partial.isReachable(small));
        assertFalse(partial.isReachable(CRACKED));
        assertTrue(recipes.propagate(Map.of(STEAM, 1000)).isReachable(CRACKED));
        assertTrue(recipes.propagate(Map.of(ic2, 1000)).isReachable(CRACKED));
        assertFalse(recipes.propagate(Map.of(STEAM, 99)).isReachable(small));
    }

    @Test
    void registeredSteamSupplyCanBeReachedWithoutStock() {
        for (boolean passive : List.of(false, true)) {
            InGameRecipeSource.GraphBuilder graph = new InGameRecipeSource.GraphBuilder();
            graph.addRule(passive ? List.of() : List.of(new int[]{graph.intern(WATER.canonicalKey())}),
                    List.of(graph.intern(STEAM.canonicalKey())));
            graph.addRule(List.of(new int[]{graph.fluidInput(STEAM.canonicalKey(), 1000)}),
                    List.of(graph.intern(CRACKED.canonicalKey())));
            InGameRecipeSource.CompiledReachabilityGraph recipes = graph.build("supply");
            assertEquals(passive, recipes.propagate(Map.of()).isReachable(CRACKED));
            assertTrue(recipes.propagate(Map.of(STEAM, 50, WATER, 12)).isReachable(CRACKED));
        }
    }

    @Test
    void noEmptyCellsFromUnpackingPowderButThePowderItselfIsStillAvailable() {
        ItemKey empty = new ItemKey("IC2:itemCellEmpty", 0, "空单元", Set.of("cellEmpty"));
        ItemKey filled = new ItemKey("gregtech:cell", 1, "石墨单元", Set.of("cellGraphite"));
        ItemKey powder = new ItemKey("gregtech:dust", 1, "石墨粉", Set.of("dustGraphite"));
        String canner = "gt.recipe.canner";
        addWithExtra(canner, empty, 1, powder, 1, consumed(filled, 1));
        RecipeStep unpack = addWithExtra(canner, powder, 1, empty, 1, consumed(filled, 1));
        RecipeStep make = add("gt.recipe.metalbender", empty, 1, consumed(ItemKey.of("test:tin_plate"), 2));
        assertEquals(List.of(make), source.enabledProductionRecipes(empty));
        assertEquals(List.of(unpack), source.enabledProductionRecipes(powder));
    }

    @Test
    void directCrackingCompetesWithHigherYieldSecondaryFractions() {
        ItemKey ethylene = ItemKey.fluid("ethylene");
        ItemKey secondary = ItemKey.fluid("moderatelysteamcracked.butadiene");
        String distillery = "gt.recipe.distillery";
        String large = "gt.recipe.largechemicalreactor";
        machine(distillery);
        machine(large);
        add(distillery, ethylene, 750, consumed(secondary, 500));
        add(distillery, ethylene, 250, consumed(CRACKED, 1000));
        add(large, CRACKED, 1000, consumed(FUEL, 1000), consumed(STEAM, 1000));
        stock.put(FUEL, 1000);
        gap(plan(ethylene, 250), STEAM, 1000);
        stock.put(secondary, 500);
        ProductionPlan ready = plan(ethylene, 250);
        assertTrue(ready.success, ready.summary);
        assertEquals(500, ready.baseResourcesUsed.get(secondary).intValue());
    }

    @Test
    void compressorTracesEmptyCellsInsteadOfStoppingAtAir() {
        ItemKey air = ItemKey.fluid("air");
        ItemKey empty = new ItemKey("IC2:itemCellEmpty", 0, "空单元", Set.of("cellEmpty"));
        String compressor = "gt.recipe.compressor";
        add(compressor, air, 2000, consumed(empty, 1));
        gap(plan(air, 4000), air, 4000);
        machine(compressor);
        gap(plan(air, 4000), empty, 2);
        stock.put(empty, 2);
        assertTrue(plan(air, 4000).success);
    }
}
