package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.*;

import static com.gtnhrts.production.recipe.IngredientSpec.*;
import static org.junit.jupiter.api.Assertions.*;

class FluidCellBootstrapTest {
    private static final ItemKey UFC = ItemKey.of("IC2:itemFluidCell", 0, "通用流体单元");
    private static final ItemKey STANDARD = ItemKey.of("IC2:itemCellEmpty", 0, "空单元");
    private static final ItemKey SOLDER = ItemKey.fluid("molten.solderingalloy");
    private static final ItemKey PART = ItemKey.of("test:part");
    private static final ItemKey TIN = ItemKey.of("test:tin");
    private static final String MACHINE = "gt.recipe.assembler";

    private static RecipeStep assemble(IngredientSpec input, RecipeStep.ItemAmount... extra) {
        return new RecipeStep("test:assemble", RecipeStep.Kind.GT_MACHINE, MACHINE, 1, -1, 20,
                List.of(input), List.of(), false, PART, 1, Arrays.asList(extra));
    }

    private static ProductionPlan plan(RecipeStep main, Map<ItemKey, Integer> stock) {
        RecipeStep cells = new RecipeStep("test:ufc", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(consumed(TIN, 1)), List.of(), false, UFC, 1, List.of());
        WorldStation machine = WorldStation.gtMachine(new BlockPos3(1, 1, 1), MACHINE, "组装机", 1, 1, -1);
        IRecipeSource recipes = key -> PART.equals(key) ? List.of(main) : UFC.equals(key) ? List.of(cells) : List.of();
        ProductionPlan result = ProductionPlanner.plan(PART, 1, true, stock, List.of(machine),
                recipes, Map.of(), UFC, null);
        assertTrue(result.success, result.summary);
        return result;
    }

    private static int craftedCells(ProductionPlan plan) {
        return plan.stages.stream().filter(stage -> stage.recipe.primaryOutput.equals(UFC))
                .mapToInt(stage -> stage.expectedOutputCount).sum();
    }

    @Test
    void fractionalOutputStillMakesOnePartialCellWhenTheFullReserveIsUnaffordable() {
        var feed = ItemKey.of("test:feed");
        var liquid = ItemKey.fluid("coaltar");
        var main = new RecipeStep("tar", RecipeStep.Kind.GT_MACHINE, MACHINE, 1, -1, 10,
                List.of(consumed(feed, 1)), List.of(), false, liquid, 200, List.of());
        var make = new RecipeStep("ufc", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(consumed(TIN, 1)), List.of(), false, UFC, 1, List.of());
        IRecipeSource source = k -> liquid.equals(k) ? List.of(main) : UFC.equals(k) ? List.of(make) : List.of();
        var machine = WorldStation.gtMachine(new BlockPos3(1, 1, 1), MACHINE, "Test", 1, 1, -1);
        var result = ProductionPlanner.plan(liquid, 200, true, Map.of(TIN, 1, feed, 1, STANDARD, 64),
                List.of(machine), source, Map.of(), UFC, null);
        assertTrue(result.success, result.summary);
        assertEquals(1, craftedCells(result));
        assertEquals(1, result.baseResourcesUsed.get(TIN));
        assertEquals(UFC, result.stages.get(0).recipe.primaryOutput);
    }

    @Test
    void smallOrderDoesNotStockpileCells() {
        RecipeStep small = assemble(consumed(SOLDER, 144));
        assertEquals(2, craftedCells(plan(small, Map.of(TIN, 64, SOLDER, 144))));
        assertEquals(1, craftedCells(plan(small, Map.of(TIN, 64, SOLDER, 144, UFC, 1))));
        assertEquals(0, craftedCells(plan(small, Map.of(TIN, 64, SOLDER, 144, UFC, 2))));
        assertEquals(2, craftedCells(plan(small, Map.of(TIN, 64, SOLDER, 144, STANDARD, 64))));
    }

    @Test
    void smallByproductNeedsSpaceButDoesNotAddAFullResidualTank() {
        RecipeStep small = assemble(consumed(SOLDER, 144), new RecipeStep.ItemAmount(ItemKey.fluid("water"), 250));
        int crafted = craftedCells(plan(small, Map.of(TIN, 64, SOLDER, 144)));
        assertTrue(crafted >= 2 && crafted <= 4, "小批量订单的单元数 " + crafted);
    }

    @Test
    void onlyAcceptedEmptyCellCanSupplyAnItemSlot() {
        ItemKey gt = new ItemKey("gregtech:gt.metaitem.01", 30001, "GT 空单元", Set.of("cellEmpty"));
        IngredientSpec choices = consumedAny(List.of(gt, STANDARD), 2, "空单元");
        ProductionPlan p = plan(assemble(choices), Map.of(STANDARD, 2, UFC, 8));
        assertEquals(Map.of(STANDARD, 2), p.stages.get(0).consumedInputs);
        assertFalse(choices.accepts(UFC));
        assertFalse(choices.accepts(ItemKey.of("IC2:itemCellEmpty", 1, "水单元")));
        assertFalse(choices.accepts(ItemKey.of("IC2:itemFluidCell#fluid=steam", 0, "蒸汽")));
    }

    private static ItemKey tank(String name, int amount) {
        return ItemKey.of("test:tank#fluid=" + name).withBulkContents(4_000_000, amount, 1);
    }

    private static RecipeSearch.RawStage output(ItemKey fluid, int amount, RecipeStep.ItemAmount... extras) {
        var recipe = new RecipeStep("test:out", RecipeStep.Kind.GT_MACHINE, MACHINE, 1, -1, 10,
                List.of(), List.of(), false, fluid, amount, List.of(extras));
        return new RecipeSearch.RawStage(recipe, null, 1, amount, Map.of(), Map.of(), List.of(), Set.of());
    }

    @Test void onlyMeasuredSameFluidSpaceCountsIncludingExactBoundary() {
        var water = ItemKey.fluid("water");
        var stages = List.of(output(water, 2_500_000));
        assertTrue(FluidCellBootstrap.quantities(stages, List.of(), Map.of(), Map.of(tank("water", 1_500_000), 1), UFC).isEmpty());
        for (ItemKey bad : List.of(tank("water", 1_500_001), tank("steam", 1), tank("water", 4_000_000),
                ItemKey.of("test:tank#fluid=water"), water)) {
            assertFalse(FluidCellBootstrap.quantities(stages, List.of(), Map.of(), Map.of(bad, 1), UFC).isEmpty());
        }
        assertFalse(FluidCellBootstrap.quantities(stages, List.of(), Map.of(), Map.of(), UFC).isEmpty());
    }

    @Test void aggregateActualReadingsAcrossBagAndChestWithoutChangingIdentity() {
        var stock = new LinkedHashMap<ItemKey, Integer>();
        ItemKey.mergeStock(stock, tank("water", 3_999_000), 1);
        ItemKey.mergeStock(stock, tank("water", 3_998_000), 1);
        assertEquals(2, stock.get(ItemKey.of("test:tank#fluid=water")));
        assertTrue(FluidCellBootstrap.hasPortableCapacity(List.of(output(ItemKey.fluid("water"), 3000)), stock));
        assertFalse(FluidCellBootstrap.hasPortableCapacity(List.of(output(ItemKey.fluid("water"), 3001)), stock));
        assertFalse(ItemKey.sameObservedStock(stock, Map.of(tank("water", 1), 2)));
        stock.replaceAll((key, n) -> 1);
        assertFalse(FluidCellBootstrap.hasPortableCapacity(List.of(output(ItemKey.fluid("water"), 3000)), stock));
    }

    @Test void filledSupplyAndSeparateDrainAvoidTinEvenWithByproducts() {
        var recipe = assemble(consumed(SOLDER, 144), new RecipeStep.ItemAmount(ItemKey.fluid("water"), 17000));
        var stock = Map.of(SOLDER, 500, tank(SOLDER.getFluidName(), 500), 1, tank("water", 10), 1, TIN, 64);
        assertEquals(0, craftedCells(plan(recipe, stock)));
        assertTrue(craftedCells(plan(recipe, Map.of(SOLDER, 500, tank(SOLDER.getFluidName(), 500), 1, TIN, 64))) > 0);
    }

    @Test void oneEmptyTankCannotHoldTwoProductsAndSmallestFittingTankIsUsed() {
        var water = ItemKey.fluid("water");
        var stages = List.of(output(water, 1000, new RecipeStep.ItemAmount(SOLDER, 16000)));
        var empty = ItemKey.of("test:empty");
        assertFalse(FluidCellBootstrap.hasPortableCapacity(stages, Map.of(empty, 1), (key, fluid) -> 1_000_000));
        assertTrue(FluidCellBootstrap.hasPortableCapacity(stages, Map.of(empty, 2), (key, fluid) -> 16000));
        assertTrue(FluidCellBootstrap.hasPortableCapacity(stages, Map.of(empty, 1, tank("water", 100), 1),
                (key, fluid) -> 16000));
        assertFalse(FluidCellBootstrap.hasPortableCapacity(stages, Map.of(empty, 2),
                (key, fluid) -> fluid.equals(water) ? 16000 : 0));
    }

    @Test void electrolyzerCellsSupplyTheNextStageWithoutASecondSetOfCarriers() {
        var hydrogen = ItemKey.fluid("hydrogen");
        var recipe = new RecipeStep("gt_cellfl:gt.recipe.electrolyzer:208:fluid:hydrogen@0",
                RecipeStep.Kind.GT_MACHINE, "gt.recipe.electrolyzer", 2, -1, 20,
                List.of(consumed(STANDARD, 4)), List.of(), false, hydrogen, 4000,
                List.of(new RecipeStep.ItemAmount(PART, 1)));
        var make = new RecipeSearch.RawStage(recipe, null, 8, 32000,
                Map.of(STANDARD, 32), Map.of(), List.of(), Set.of());
        var use = new RecipeSearch.RawStage(assemble(consumed(hydrogen, 32000)), null, 1, 1,
                Map.of(hydrogen, 32000), Map.of(), List.of(), Set.of());
        var slots = StageMetrics.machineSlots(recipe);
        assertEquals(2, slots.itemOut());
        assertEquals(0, slots.fluidOut());
        assertFalse(slots.fluidPrimary());
        assertTrue(recipe.producesFluid());
        assertTrue(FluidCellBootstrap.quantities(List.of(make), List.of(), Map.of(), Map.of(), UFC).isEmpty());
        assertTrue(FluidCellBootstrap.quantities(List.of(make, use), List.of(), Map.of(), Map.of(), UFC).isEmpty());
        assertFalse(FluidCellBootstrap.hasPortableCapacity(List.of(make, use, use), Map.of()));
        assertFalse(FluidCellBootstrap.hasPortableCapacity(List.of(make, use, output(hydrogen, 1000)), Map.of()));
    }

    @Test void intermediateLiquidDoesNotNeedSpaceTwice() {
        var make = output(SOLDER, 2000);
        var consume = new RecipeSearch.RawStage(assemble(consumed(SOLDER, 2000)), null, 1, 1,
                Map.of(SOLDER, 2000), Map.of(), List.of(), Set.of());
        var stock = Map.of(tank(SOLDER.getFluidName(), 3_998_000), 1);
        assertTrue(FluidCellBootstrap.hasPortableCapacity(List.of(make, consume, make), stock));
        assertFalse(FluidCellBootstrap.hasPortableCapacity(List.of(make, make, consume), stock));
    }

    @Test void meteredSupplyDoesNotNeedAnExtraEmptyTankAlongsideADifferentOutput() {
        var stage = new RecipeSearch.RawStage(assemble(consumed(SOLDER, 144),
                new RecipeStep.ItemAmount(ItemKey.fluid("water"), 3000)), null, 1, 1,
                Map.of(SOLDER, 144), Map.of(), List.of(), Set.of());
        var initial = Map.of(SOLDER.withCarriedGtCell(144), 144);
        var space = Map.of(tank("water", 3_997_000), 1);
        assertTrue(FluidCellBootstrap.quantities(List.of(stage), List.of(), initial, space, UFC).isEmpty());
        assertFalse(FluidCellBootstrap.quantities(List.of(stage), List.of(), initial, Map.of(), UFC).isEmpty());
        assertFalse(FluidCellBootstrap.quantities(List.of(stage), List.of(), Map.of(SOLDER, 144), space, UFC).isEmpty());
    }

    @Test void reserveTheOnlyHeatResistantTankForTheSmallerHotOutput() {
        var water = ItemKey.fluid("water");
        var stages = List.of(output(water, 16000, new RecipeStep.ItemAmount(SOLDER, 1000)));
        var heatProof = ItemKey.of("test:steel");
        var ordinary = ItemKey.of("test:plastic");
        var stock = new LinkedHashMap<ItemKey, Integer>();
        stock.put(heatProof, 1);
        stock.put(ordinary, 1);
        assertTrue(FluidCellBootstrap.hasPortableCapacity(stages, stock,
                (key, fluid) -> key.equals(heatProof) || fluid.equals(water) ? 16000 : 0));
    }
}
