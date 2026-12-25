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
}
