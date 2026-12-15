package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/** 用 GTNH 2.9.0 的单方块配方核对整单原料、返还的单元和前后订单的预留。 */
class ChemicalRoutesTest {
    private static final String REACTOR = "gt.recipe.chemicalreactor";
    private static final String MIXER = "gt.recipe.mixer";
    private static final ItemKey EMPTY = ItemKey.of("IC2:itemCellEmpty");
    private static final ItemKey UFC = ItemKey.of("IC2:itemFluidCell");
    private static final ItemKey OXYGEN = ItemKey.fluid("oxygen");
    private static final ItemKey OXYGEN_CELL = ItemKey.of("gregtech:gt.metaitem.01#fluid=oxygen", 30013, "氧单元");
    private static final ItemKey SULFUR = ItemKey.of("test:sulfur_dust");
    private static final ItemKey SO2 = ItemKey.fluid("sulfurdioxide");
    private static final ItemKey SO3 = ItemKey.fluid("sulfurtrioxide");
    private static final ItemKey LAPIS = ItemKey.of("test:lapis_dust");
    private static final ItemKey WATER = ItemKey.fluid("water");
    private static final ItemKey DISTILLED = ItemKey.fluid("ic2distilledwater");
    private static final ItemKey COOLANT = ItemKey.fluid("ic2coolant");

    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();
    private final IRecipeSource source = key -> recipes.getOrDefault(key, List.of());
    private final List<WorldStation> stations = new ArrayList<>();
    private final Map<ItemKey, Integer> stock = new LinkedHashMap<>(Map.of(UFC, 128));

    private void station(String machine, int tier) {
        stations.add(WorldStation.gtMachine(new BlockPos3(stations.size(), 64, 0), machine, machine, tier, 1, -1));
    }

    private void add(String machine, int tier, int circuit, ItemKey out, int amount,
                     ItemKey extra, int returned, IngredientSpec... ingredients) {
        List<IngredientSpec> inputs = new ArrayList<>(Arrays.asList(ingredients));
        if (circuit >= 0) inputs.add(IngredientSpec.circuit(circuit));
        List<RecipeStep> steps = recipes.computeIfAbsent(out, k -> new ArrayList<>());
        steps.add(new RecipeStep("gt:" + machine + ":" + steps.size() + ":" + out.canonicalKey(),
                RecipeStep.Kind.GT_MACHINE, machine, tier, circuit, 1, inputs, List.of(), false,
                out, amount, extra == null ? List.of() : List.of(new RecipeStep.ItemAmount(extra, returned))));
    }

    private ProductionPlan plan(ItemKey target, int amount) {
        return ProductionPlanner.plan(target, amount, true, stock, stations, source, Map.of(), UFC);
    }

    @Test
    void sixteenLightFuelCellsFinishDesulfurizationInSixBatches() {
        ItemKey oil = ItemKey.fluid("oil");
        // sufluric 是 GT5u 在这个版本里的注册名。
        ItemKey sour = ItemKey.fluid("liquid_sufluriclight_fuel");
        ItemKey sourCell = ItemKey.of("gregtech:gt.metaitem.01#fluid=liquid_sufluriclight_fuel", 30737, "含硫轻燃油单元");
        ItemKey fuelCell = ItemKey.of("gregtech:gt.metaitem.01#fluid=liquid_light_fuel", 30740, "轻燃油单元");
        ItemKey hydrogen = ItemKey.fluid("hydrogen");
        ItemKey offGas = ItemKey.fluid("liquid_hydricsulfur");
        station("gt.recipe.distillery", 1);
        station("gt.recipe.canner", 1);
        station(REACTOR, 1);
        add("gt.recipe.distillery", 1, 2, sour, 50, null, 0, consumed(oil, 50));
        recipes.put(sourCell, List.of(InGameRecipeSource.canningStep(sourCell, EMPTY, sour, 1000)));
        add(REACTOR, 1, 4, fuelCell, 3, offGas, 250, consumed(sourCell, 3), consumed(hydrogen, 500));
        stock.put(oil, 18000);
        stock.put(EMPTY, 18);
        stock.put(hydrogen, 2500);
        ProductionPlan shortGas = plan(fuelCell, 16);
        assertFalse(shortGas.success);
        assertTrue(shortGas.missing.stream().anyMatch(m -> hydrogen.equals(m.item) && m.missingCount == 500),
                shortGas.summary);

        stock.put(hydrogen, 3000);
        ProductionPlan result = plan(fuelCell, 16);
        assertTrue(result.success, result.summary);
        assertEquals(18000, result.baseResourcesUsed.get(oil).intValue());
        assertEquals(18, result.baseResourcesUsed.get(EMPTY).intValue());
        assertEquals(3000, result.baseResourcesUsed.get(hydrogen).intValue());
        assertEquals(18, result.stages.stream().filter(s -> fuelCell.equals(s.recipe.primaryOutput))
                .mapToInt(s -> s.expectedOutputCount).sum());
        assertEquals(fuelCell, result.rootTree.item);
        assertEquals(4, result.rootTree.recipe.requiredCircuit);
        assertEquals(offGas, result.rootTree.recipe.extraOutputs.get(0).item);
    }

    private void coolantRecipes() {
        add("gt.recipe.vacuumfreezer", 2, -1, COOLANT, 1000, null, 0, consumed(ItemKey.fluid("ic2hotcoolant"), 1000));
        add(MIXER, 2, 4, COOLANT, 125, null, 0, consumed(LAPIS, 1), consumed(WATER, 125));
        add(MIXER, 2, 4, COOLANT, 1000, null, 0, consumed(LAPIS, 1), consumed(DISTILLED, 1000));
    }

    @Test
    void coolantChoosesDistilledWaterThenFallsBackToEightBatchesOfWater() {
        coolantRecipes();
        station(MIXER, 2);
        stock.put(WATER, 1000);
        stock.put(DISTILLED, 1000);
        stock.put(LAPIS, 8);
        ItemKey target = ItemKey.fromSavedTarget("NotEnoughItems:neiFluidDisplay#fluid=ic2coolant", 5, "冷却液");
        ProductionPlan efficient = plan(target, 1000);
        assertTrue(efficient.success, efficient.summary);
        assertEquals(1, efficient.baseResourcesUsed.get(LAPIS).intValue());
        assertEquals(1000, efficient.baseResourcesUsed.get(DISTILLED).intValue());
        stock.remove(DISTILLED);
        ProductionPlan water = plan(target, 1000);
        assertTrue(water.success, water.summary);
        assertEquals(8, water.baseResourcesUsed.get(LAPIS).intValue());
        assertEquals(1000, water.baseResourcesUsed.get(WATER).intValue());
        assertEquals(4, water.rootTree.recipe.requiredCircuit);
    }

    @Test
    void coolantRejectsUnderpoweredMixerAndExplainsWhatWaterRouteLacks() {
        coolantRecipes();
        station(MIXER, 1);
        stock.put(WATER, 1000);
        stock.put(LAPIS, 8);
        ProductionPlan lowTier = plan(COOLANT, 1000);
        assertFalse(lowTier.success);
        assertTrue(lowTier.missing.stream().anyMatch(m -> m.stationMissing && COOLANT.equals(m.item)), lowTier.summary);
        station(MIXER, 2);
        stock.put(LAPIS, 7);
        ProductionPlan shortage = plan(COOLANT, 1000);
        assertFalse(shortage.success);
        assertTrue(shortage.missing.stream().anyMatch(m -> LAPIS.equals(m.item) && m.missingCount == 1), shortage.summary);
    }

    private void sulfurRecipes() {
        station(REACTOR, 1);
        add(REACTOR, 0, 3, SO2, 1000, null, 0, consumed(SULFUR, 1), consumed(OXYGEN, 2000));
        add(REACTOR, 1, 1, SO3, 1000, EMPTY, 1, consumed(OXYGEN_CELL, 1), consumed(SO2, 1000));
    }

    @Test
    void sulfuricAcidFromSulfurWithFreeOxygenAndOneOxygenCell() {
        sulfurRecipes();
        ItemKey acid = ItemKey.fluid("sulfuricacid");
        ItemKey waterCell = ItemKey.of("IC2:itemCellEmpty", 1, "水单元");
        add(REACTOR, 0, 1, acid, 1000, EMPTY, 1, consumed(waterCell, 1), consumed(SO3, 1000));
        stock.put(SULFUR, 1);
        stock.put(OXYGEN, 3000);
        stock.put(OXYGEN_CELL, 1);
        stock.put(waterCell, 1);
        ProductionPlan result = plan(acid, 1000);
        assertTrue(result.success, result.summary);
        assertEquals(3, result.stages.size());
        assertEquals(2000, result.baseResourcesUsed.get(OXYGEN).intValue());
        assertEquals(1, result.baseResourcesUsed.get(OXYGEN_CELL).intValue());
        assertEquals(acid, result.stages.get(2).recipe.primaryOutput);
    }

    @Test
    void reservingFreeGasKeepsCellsIntactUntilItNeedsToOpenOne() {
        stock.put(OXYGEN, 2700);
        stock.put(OXYGEN_CELL, 2);
        ProductionQueue.deductBaseResources(stock, Map.of(OXYGEN, 700));
        assertEquals(2, stock.get(OXYGEN_CELL).intValue());
        ProductionQueue.deductBaseResources(stock, Map.of(OXYGEN, 500));
        assertEquals(1, stock.get(OXYGEN_CELL).intValue());
        assertEquals(1500, stock.get(OXYGEN).intValue());
        ProductionQueue.deductBaseResources(stock, Map.of(OXYGEN_CELL, 1));
        assertFalse(stock.containsKey(OXYGEN_CELL));
        assertEquals(500, stock.get(OXYGEN).intValue());
    }

    @Test
    void separateOrdersCannotSpendTheSameOxygenAsGasAndAsAFullCell() {
        sulfurRecipes();
        stock.put(SULFUR, 1);
        stock.put(SO2, 1000);
        stock.put(OXYGEN, 2000); // 其中 1000 L 就在下面这只氧单元里。
        stock.put(OXYGEN_CELL, 1);
        for (List<ItemKey> order : List.of(List.of(SO3, SO2), List.of(SO2, SO3))) {
            ProductionQueue queue = new ProductionQueue();
            for (ItemKey key : order) queue.addNewEntryWithPinnedRecipe(key, null, 1000, null);
            queue.replanAll(stock, stations, source, UFC);
            assertTrue(queue.getEntries().get(0).getLastPlan().success);
            assertFalse(queue.getEntries().get(1).getLastPlan().success, order.toString());
            stock.put(OXYGEN, 3000);
            queue.replanAll(stock, stations, source, UFC);
            assertTrue(queue.getEntries().get(1).getLastPlan().success);
            stock.put(OXYGEN, 2000);
        }
    }
}
