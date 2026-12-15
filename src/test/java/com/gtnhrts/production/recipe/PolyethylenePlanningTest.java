package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.ItemFluidContainer;
import org.junit.jupiter.api.Test;

import java.util.*;

import static com.gtnhrts.production.recipe.IngredientSpec.*;
import static org.junit.jupiter.api.Assertions.*;

/** GTNH 2.9.0 单方块石化路线。保留还空单元、非整桶产量和电路号。 */
class PolyethylenePlanningTest {
    private static final String HEATER = "gt.recipe.fluidheater";
    private static final ItemKey WATER = ItemKey.fluid("water");
    private static final String CHEM = "gt.recipe.chemicalreactor";
    private static final String DISTILL = "gt.recipe.distillery";
    private static final String SOLIDIFY = "gt.recipe.fluidsolidifier";
    private static final ItemKey FUEL = ItemKey.of("gregtech:gt.metaitem.01#fluid=liquid_light_fuel", 30740, "轻燃油单元");
    private static final ItemKey OXYGEN = ItemKey.of("gregtech:gt.metaitem.01#fluid=oxygen", 30013, "氧单元");
    private static final ItemKey EMPTY = ItemKey.of("IC2:itemCellEmpty");
    private static final ItemKey UFC = ItemKey.of("IC2:itemFluidCell");
    private static final ItemKey STEAM = ItemKey.fluid("steam");
    private static final ItemKey CRACKED = ItemKey.fluid("severelysteamcracked.lightfuel");
    private static final ItemKey ETHYLENE = ItemKey.fluid("ethylene");
    private static final ItemKey PLASTIC = ItemKey.fluid("molten.plastic");
    private static final ItemKey MOLD = ItemKey.of("gregtech:gt.metaitem.01", 32301, "模具（板）");
    private static final ItemKey PLATE = ItemKey.of("gregtech:gt.metaitem.01", 17874, "聚乙烯片");
    private final List<WorldStation> stations = new ArrayList<>(Arrays.asList(
            WorldStation.gtMachine(new BlockPos3(1, 64, 0), CHEM, "化学反应釜", 1, 421, -1),
            WorldStation.gtMachine(new BlockPos3(2, 64, 0), DISTILL, "蒸馏室", 1, 531, -1),
            WorldStation.gtMachine(new BlockPos3(3, 64, 0), SOLIDIFY, "固化机", 1, 1, -1)));

    private final Map<String, String> pins = new HashMap<>();
    private final Map<ItemKey, Integer> stock = new LinkedHashMap<>();
    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();

    PolyethylenePlanningTest() {
        stock.put(FUEL, 20);
        stock.put(OXYGEN, 16);
        stock.put(ItemKey.fluid("liquid_light_fuel"), 20000);
        stock.put(ItemKey.fluid("oxygen"), 16000);
        stock.put(UFC, 273);
        stock.put(EMPTY, 34);
        stock.put(MOLD, 1);
        // GT 2.9.0 分别注册这两条配方，不能把两种蒸汽在同一个槽里凑成一桶。
        add(CHEM, 3, CRACKED, 800, EMPTY, 1, consumed(FUEL, 1), consumed(STEAM, 1000));
        add(CHEM, 3, CRACKED, 800, EMPTY, 1, consumed(FUEL, 1), consumed(ItemKey.fluid("ic2steam"), 1000));
        add(DISTILL, 10, ETHYLENE, 250, ItemKey.of("test:tiny_carbon"), 3, consumed(CRACKED, 1000));
        add(CHEM, 9, PLASTIC, 1728, EMPTY, 8, consumed(OXYGEN, 8), consumed(ETHYLENE, 1152));
        add(CHEM, 1, PLASTIC, 216, EMPTY, 1, consumed(OXYGEN, 1), consumed(ETHYLENE, 144));
        add(SOLIDIFY, -1, PLATE, 1, null, 0, nonConsumedCatalyst(MOLD), consumed(PLASTIC, 144));
    }

    private void add(String machine, int circuit, ItemKey out, int amount, ItemKey extra, int returned,
                     IngredientSpec... inputs) {
        List<IngredientSpec> in = new ArrayList<>(Arrays.asList(inputs));
        if (circuit > 0) in.add(circuit(circuit));
        List<RecipeStep> steps = recipes.computeIfAbsent(out, k -> new ArrayList<>());
        steps.add(new RecipeStep("gt:" + machine + ":" + steps.size() + ":" + out.canonicalKey(),
                        RecipeStep.Kind.GT_MACHINE, machine, 1, circuit,
                        1, in, Collections.emptyList(), false, out, amount, extra == null
                        ? Collections.emptyList() : Collections.singletonList(new RecipeStep.ItemAmount(extra, returned))));
    }

    private ProductionPlan plan(ItemKey target, int amount) {
        IRecipeSource source = new IRecipeSource() {
            public List<RecipeStep> findRecipesProducing(ItemKey key) {
                return recipes.getOrDefault(key, Collections.emptyList());
            }

            public ReachabilityMap computeReachability(Map<ItemKey, Integer> initial, List<WorldStation> stations) {
                InGameRecipeSource.GraphBuilder graph = new InGameRecipeSource.GraphBuilder();
                for (List<RecipeStep> steps : recipes.values()) for (RecipeStep recipe : steps) {
                    if (stations.stream().noneMatch(station ->
                            station.supportsMachine(recipe.machineId, recipe.minTier, recipe.requiredHeat, recipe.requiresCleanroom)
                            && station.supportsCircuit(recipe.requiredCircuit))) continue;
                    List<int[]> inputs = new ArrayList<>();
                    for (IngredientSpec in : recipe.inputs) {
                        if (!in.isProgrammedCircuit) inputs.add(in.alternatives.stream()
                                .mapToInt(k -> graph.intern(k.canonicalKey())).toArray());
                    }
                    graph.addRule(inputs, Collections.singletonList(graph.intern(recipe.primaryOutput.canonicalKey())));
                }
                return graph.build("pe").propagate(initial);
            }
        };
        return ProductionPlanner.plan(target, amount, true, stock, stations, source, pins, UFC);
    }

    @Test
    void fixedCellWithAFluidInterfaceUsesItsRegisteredEmptyItem() {
        // 模拟 GT 单元。它实现了通用容器接口，但具体流体由物品编号决定，空单元是另一种物品。
        ItemFluidContainer fixed = new ItemFluidContainer(0, 0);
        ItemStack filled = new ItemStack(fixed, 1, 30013);
        ItemStack empty = new ItemStack(new Item());
        ItemStack actual = InGameRecipeSource.emptyContainerForFilling(filled, empty);
        assertNotNull(actual);
        assertSame(empty.getItem(), actual.getItem());
        assertEquals(30013, filled.getItemDamage());
    }

    @Test
    void unregisteredUniversalContainerKeepsItsOwnItemType() {
        ItemStack cell = new ItemStack(new ItemFluidContainer(0, 1000));
        ItemStack actual = InGameRecipeSource.emptyContainerForFilling(cell, null);
        assertNotNull(actual);
        assertSame(cell.getItem(), actual.getItem());
        assertNotSame(cell, actual);
    }

    @Test
    void nativeCannerRecipeIsNotDuplicatedByDynamicFilling() {
        ItemKey oxygenGas = ItemKey.fluid("oxygen");
        add("gt.recipe.canner", -1, OXYGEN, 1, null, 0, consumed(oxygenGas, 1000), consumed(EMPTY, 1));
        List<RecipeStep> choices = recipes.get(OXYGEN);
        assertTrue(InGameRecipeSource.hasRegisteredFill(choices, OXYGEN, EMPTY, oxygenGas, 1000));
        assertFalse(InGameRecipeSource.hasRegisteredFill(choices, OXYGEN, EMPTY, oxygenGas, 144));
        assertFalse(InGameRecipeSource.hasRegisteredFill(choices, OXYGEN, UFC, oxygenGas, 1000));
        assertFalse(InGameRecipeSource.hasRegisteredFill(choices, OXYGEN, EMPTY, ETHYLENE, 1000));
    }

    @Test
    void cannerFillsOxygenFromTankThenPackagesExactly144MbOfPlastic() {
        ItemKey plasticCell = ItemKey.of("gregtech:gt.metaitem.99#fluid=molten.plastic", 874, "熔融聚乙烯单元");
        ItemKey oxygenGas = ItemKey.fluid("oxygen");
        stock.remove(OXYGEN);
        stock.put(oxygenGas, 1000);
        stock.put(ETHYLENE, 144);
        stations.add(WorldStation.gtMachine(new BlockPos3(4, 64, 0), "gt.recipe.canner", "基础装罐机", 1, 231, -1));
        recipes.put(OXYGEN, Collections.singletonList(InGameRecipeSource.canningStep(OXYGEN, EMPTY, oxygenGas, 1000)));
        recipes.put(plasticCell, Collections.singletonList(InGameRecipeSource.canningStep(plasticCell, EMPTY, PLASTIC, 144)));

        ProductionPlan result = plan(plasticCell, 1);
        assertTrue(result.success, result.summary);
        assertEquals(3, result.stages.size());
        assertEquals(OXYGEN, result.stages.get(0).recipe.primaryOutput);
        assertEquals(PLASTIC, result.stages.get(1).recipe.primaryOutput);
        assertEquals(144, result.stages.get(2).consumedInputs.get(PLASTIC).intValue());
        assertEquals(plasticCell, result.stages.get(2).recipe.primaryOutput);
    }

    private static final String EXTRACT = "gt.recipe.fluidextractor";
    private static final ItemKey BAR = ItemKey.of("gregtech:gt.metaitem.01", 11874, "聚乙烯条");
    private static final ItemKey CAN = ItemKey.of("test:plastic_fuel_can");
    private static final ItemKey AIR = ItemKey.of("test:air_cell");

    private void addRemelting() {
        stations.add(WorldStation.gtMachine(new BlockPos3(4, 64, 0), EXTRACT, "流体提取机", 1, 1, -1));
        add(EXTRACT, -1, PLASTIC, 144, null, 0, consumed(BAR, 1));
        add("vanilla:furnace", -1, BAR, 1, null, 0, consumed(CAN, 1));
        Collections.rotate(recipes.get(PLASTIC), 1);
    }

    @Test
    void menuShowsAllFourSingleBlockChoicesBeforeLargeReactorAndRemeltingEvenWithoutStock() {
        addRemelting();
        stock.clear();
        stations.clear();
        add("gt.recipe.largechemicalreactor", 1, PLASTIC, 216, null, 0,
                consumed(ETHYLENE, 144), consumed(ItemKey.fluid("oxygen"), 1000));
        add(CHEM, 1, PLASTIC, 144, EMPTY, 1, consumed(AIR, 1), consumed(ETHYLENE, 144));
        add(CHEM, 9, PLASTIC, 1152, EMPTY, 8, consumed(AIR, 8), consumed(ETHYLENE, 1152));
        List<RecipeStep> choices = ProductionPlanner.diagnosticRecipeChoices(PLASTIC, recipes::get);
        assertEquals(6, choices.size());
        Set<Integer> yields = new HashSet<>();
        for (int i = 0; i < 4; i++) {
            RecipeStep step = choices.get(i);
            assertEquals(CHEM, step.machineId);
            assertEquals(i < 2 ? 1 : 9, step.requiredCircuit);
            assertTrue(PinnedRecipeSpec.buildSummaryHint(step).contains("ethylene"));
            yields.add(step.primaryOutputCount);
            String selected = PinnedRecipeSpec.encodeIndexedChoice(step);
            assertEquals(1L, choices.stream().filter(s -> PinnedRecipeSpec.matchesExactRecipe(s, selected)).count());
        }
        assertEquals(new HashSet<>(Arrays.asList(144, 216, 1152, 1728)), yields);
        assertEquals(EXTRACT, choices.get(5).machineId);
    }

    @Test
    void missingFeedstockShowsPolymerizationForPlatesAndForDirectFluidOrders() {
        addRemelting();
        ProductionPlan plates = plan(PLATE, 64);
        RecipeTreeNode molten = plates.rootTree.children.stream().filter(n -> n.item.equals(PLASTIC)).findFirst().get();
        assertEquals(9216, molten.requiredCount);
        assertEquals(CHEM, molten.recipe.machineId);
        assertTrue(molten.children.stream().anyMatch(n -> ETHYLENE.equals(n.item)));
        assertEquals(CHEM, plan(PLASTIC, 16000).rootTree.recipe.machineId);
        RecipeStep remelt = recipes.get(PLASTIC).get(0);
        pins.put(PLASTIC.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(remelt));
        assertEquals(EXTRACT, plan(PLASTIC, 16000).rootTree.recipe.machineId);
    }

    @Test
    void airBulkPinOverridesReadyRemeltingForOneOrder() {
        addRemelting();
        stock.put(BAR, 112);
        assertEquals(EXTRACT, plan(PLASTIC, 16000).rootTree.recipe.machineId);
        add(CHEM, 9, PLASTIC, 1152, EMPTY, 8, consumed(AIR, 8), consumed(ETHYLENE, 1152));
        RecipeStep air = recipes.get(PLASTIC).get(3);
        pins.put(PLASTIC.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(air));
        RecipeTreeNode root = plan(PLASTIC, 16000).rootTree;
        assertEquals(CHEM, root.recipe.machineId);
        assertEquals(9, root.recipe.requiredCircuit);
        assertEquals(14, root.batches);
        assertTrue(root.children.stream().anyMatch(n -> AIR.equals(n.item) && n.requiredCount == 112));
        assertTrue(root.children.stream().anyMatch(n -> ETHYLENE.equals(n.item) && n.requiredCount == 16128));
    }

    @Test
    void disablingOneCircuitFiltersMenusAndNestedPlansWithoutChangingTheIndex() {
        RecipeStep small = recipes.get(PLASTIC).get(1);
        RecipeStep bulk = recipes.get(PLASTIC).get(0);
        ProductionQueue queue = new ProductionQueue();
        queue.disableRecipe(small);
        IRecipeSource source = queue.disabledRecipes().applyTo(k -> recipes.getOrDefault(k, Collections.emptyList()));
        stock.put(ETHYLENE, 1152);
        assertEquals(Collections.singletonList(bulk), ProductionPlanner.diagnosticRecipeChoices(PLASTIC, source));
        assertEquals(Collections.singletonList(bulk),
                ProductionPlanner.recipeChoiceCandidates(PLASTIC, 144, stock, stations, source, null));
        pins.put(PLASTIC.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(small));
        ProductionPlan plan = ProductionPlanner.plan(PLATE, 1, true, stock, stations, source, pins, UFC);
        assertTrue(plan.success, plan.summary);
        assertEquals(9, plan.stages.get(0).recipe.requiredCircuit);
        queue.disableRecipe(bulk);
        IRecipeSource none = queue.disabledRecipes().applyTo(k -> recipes.getOrDefault(k, Collections.emptyList()));
        assertFalse(ProductionPlanner.plan(PLATE, 1, true, stock, stations, none, pins, UFC).success);
        assertTrue(ProductionPlanner.diagnosticRecipeChoices(PLASTIC, none).isEmpty());
        assertEquals(2, recipes.get(PLASTIC).size());
    }

    @Test
    void pinnedBulkRecipeKeepsItsActualSteamRequirement() {
        RecipeStep bulk = recipes.get(PLASTIC).get(0);
        pins.put(PLASTIC.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(bulk));
        ProductionPlan result = plan(PLATE, 1);
        assertFalse(result.success);
        assertTrue(result.missing.stream().anyMatch(m -> m.item.equals(STEAM) && m.missingCount == 7000),
                result.summary);
    }

    @Test
    void directEthyleneNeedsOneOxygenCellAndNoCracking() {
        stock.put(ETHYLENE, 144);
        ProductionPlan result = plan(PLASTIC, 216);
        assertTrue(result.success, result.summary);
        assertEquals(1, result.stages.size());
        assertEquals(1, result.stages.get(0).recipe.requiredCircuit);
    }

    @Test
    void noSteamReportsTheMissingFluidInsteadOfPolyethylene() {
        ProductionPlan result = plan(PLATE, 1);
        assertFalse(result.success);
        assertTrue(result.missing.stream().anyMatch(m -> m.item.equals(STEAM) && m.missingCount == 2000),
                result.summary + result.missing);
        assertTrue(result.summary.contains("2000 mB"), result.summary);
        assertFalse(result.routeDiagnosticNote.isEmpty());
    }

    @Test
    void fuelCellsAndSteamFeedBothReactorStagesAndThePlateMold() {
        stock.put(STEAM, 20000);
        ProductionPlan result = plan(PLATE, 1);
        assertTrue(result.success, result.summary);
        assertEquals(4, result.stages.size());
        assertEquals(2, result.stages.get(0).batches);
        assertEquals(10, result.stages.get(1).recipe.requiredCircuit);
        assertEquals(1, result.stages.get(2).recipe.requiredCircuit);
        assertEquals(PLATE, result.stages.get(3).recipe.primaryOutput);
    }

    @Test
    void existingIc2SteamAlsoSatisfiesCracking() {
        stock.put(ItemKey.fluid("ic2steam"), 2000);
        ProductionPlan result = plan(PLATE, 1);
        assertTrue(result.success, result.summary);
        assertEquals(2000, result.baseResourcesUsed.get(ItemKey.fluid("ic2steam")).intValue());
    }

    private void addOtherCrackingAndHeatingRecipes() {
        // 石脑油产率更高，但库存只有轻燃油。按真实注册顺序让两条蒸馏配方竞争。
        ItemKey naphtha = ItemKey.of("test:naphtha_cell");
        ItemKey crackedNaphtha = ItemKey.fluid("severelysteamcracked.naphtha");
        add(CHEM, 3, crackedNaphtha, 800, EMPTY, 1, consumed(naphtha, 1), consumed(STEAM, 1000));
        add(DISTILL, 10, ETHYLENE, 500, ItemKey.of("test:tiny_carbon"), 3, consumed(crackedNaphtha, 1000));
        Collections.reverse(recipes.get(ETHYLENE));
        add(HEATER, 1, STEAM, 960, null, 0, consumed(WATER, 6));
        stock.put(WATER, 47000);
    }

    @Test
    void missingHeaterShowsSteamForStockedLightFuelRatherThanUnstockedNaphtha() {
        addOtherCrackingAndHeatingRecipes();
        ProductionPlan result = plan(PLATE, 1);
        assertFalse(result.success);
        assertEquals(1, result.missing.size(), result.summary);
        ProductionPlan.MissingRequirement gap = result.missing.get(0);
        assertTrue(gap.stationMissing && STEAM.equals(gap.item), result.summary);
        assertEquals(2000, gap.missingCount);
        assertTrue(result.routeDiagnosticNote.contains("2000"), result.routeDiagnosticNote);
    }

    @Test
    void steamShortageDeductsExistingStockAndDoesNotMixSteamTypes() {
        addOtherCrackingAndHeatingRecipes();
        stock.put(STEAM, 1500);
        stock.put(ItemKey.fluid("ic2steam"), 500);
        ProductionPlan result = plan(PLATE, 1);
        assertFalse(result.success, result.summary);
        assertEquals(1, result.missing.size(), result.summary);
        assertEquals(STEAM, result.missing.get(0).item, result.summary);
        assertEquals(500, result.missing.get(0).missingCount, result.summary);
        assertTrue(result.routeDiagnosticNote.contains("500"), result.routeDiagnosticNote);
    }

    @Test
    void sharedInputTankNeverPoolsTwoKindsOfSteamAndRollsBackPartialConsumption() {
        ItemKey ic2 = ItemKey.fluid("ic2steam");
        // 有些整合包把同量流体写进一个 mAltFluidInputs 槽，而非两条独立配方。
        recipes.remove(CRACKED);
        add(CHEM, 3, CRACKED, 800, EMPTY, 1, consumed(FUEL, 1),
                consumedAny(Arrays.asList(ic2, STEAM), 1000, "蒸汽"));
        stock.put(STEAM, 1500);
        stock.put(ic2, 500);
        ProductionPlan shortage = plan(PLATE, 1);
        assertFalse(shortage.success, shortage.summary);
        assertEquals(1, shortage.missing.size(), shortage.summary);
        assertEquals(STEAM, shortage.missing.get(0).item);
        assertEquals(500, shortage.missing.get(0).missingCount);

        add(HEATER, 1, STEAM, 960, null, 0, consumed(WATER, 6));
        stations.add(WorldStation.gtMachine(new BlockPos3(5, 64, 0), HEATER, "流体加热器", 1, 1, -1));
        stock.put(WATER, 6);
        ProductionPlan result = plan(PLATE, 1);
        assertTrue(result.success, result.summary);
        assertEquals(1500, result.baseResourcesUsed.get(STEAM).intValue());
        assertEquals(6, result.baseResourcesUsed.get(WATER).intValue());
        assertFalse(result.baseResourcesUsed.containsKey(ic2));
        assertEquals(2000, result.stages.get(1).consumedInputs.get(STEAM).intValue());
        assertFalse(result.stages.get(1).consumedInputs.containsKey(ic2));
    }

    @Test
    void waterInStorageAndLvFluidHeaterCanStartCrackingFromScratch() {
        addOtherCrackingAndHeatingRecipes();
        stations.add(WorldStation.gtMachine(new BlockPos3(5, 64, 0), HEATER, "流体加热器", 1, 1, -1));
        ProductionPlan result = plan(PLATE, 1);
        assertTrue(result.success, result.summary);
        assertEquals(5, result.stages.size());
        assertEquals(HEATER, result.stages.get(0).recipe.machineId);
        assertEquals(3, result.stages.get(0).batches);
        assertEquals(18, result.baseResourcesUsed.get(WATER).intValue());
        assertEquals(2, result.baseResourcesUsed.get(FUEL).intValue());
        assertEquals(1, result.baseResourcesUsed.get(OXYGEN).intValue());
    }

    @Test
    void sixteenOxygenCellsCanProduceTwentyFourPlates() {
        stock.put(STEAM, 13000);
        ProductionPlan result = plan(PLATE, 24);
        assertTrue(result.success, result.summary);
        assertEquals(13, result.baseResourcesUsed.get(FUEL).intValue());
        assertEquals(16, result.baseResourcesUsed.get(OXYGEN).intValue());
    }
}
