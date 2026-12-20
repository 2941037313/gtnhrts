package com.gtnhrts.production.recipe;

import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

class DirectFillStationTest {
    private static final String MAP = "gt.recipe.fluidextractor";
    private static final ItemKey DUST = ItemKey.of("test:dustCupronickel", 0, "白铜粉");
    private static final ItemKey EMPTY = ItemKey.of("IC2:itemCellEmpty", 0, "空单元");
    private static final ItemKey FILLED = ItemKey.of("gregtech:gt.metaitem.99#fluid=molten.cupronickel", 1, "熔融白铜单元");
    private static final WorldStation EXTRACTOR = WorldStation.gtMachine(new BlockPos3(1, 64, 0), MAP,
            "进阶流体提取机", 2, 512, -1).withExtraTag("gt:in_slots=1").withExtraTag("gt:out_slots=1")
            .withExtraTag("gt:no_circuit");

    private static RecipeStep fill(List<IngredientSpec> inputs) {
        return new RecipeStep(InGameRecipeSource.CokeOvenBucketPolicy.buildGtTankFillRecipeId(
                1, true, FILLED.canonicalKey(), 0), RecipeStep.Kind.GT_MACHINE, MAP,
                2, -1, 0, false, false, 10000, 1, 0, 20, inputs, List.of(), false, FILLED, 1, List.of());
    }

    private static ProductionPlan plan(RecipeStep recipe, Map<ItemKey, Integer> stock, WorldStation station) {
        return ProductionPlanner.plan(FILLED, 16, stock, List.of(station),
                target -> target.equals(FILLED) ? List.of(recipe) : List.of());
    }

    @Test
    void twoSolidSlotsCanTakeTwoAllowedVariantsPlusAnInventoryCell() {
        ItemKey alternate = ItemKey.of("other:dustCupronickel");
        RecipeStep recipe = fill(List.of(IngredientSpec.consumedAny(List.of(DUST, alternate), 1, "白铜粉"), consumed(EMPTY, 1)));
        WorldStation twoSlots = WorldStation.gtMachine(EXTRACTOR.pos, MAP, "提取机", 2, 512, -1)
                .withExtraTag("gt:in_slots=2");
        ProductionPlan plan = plan(recipe, Map.of(DUST, 8, alternate, 8, EMPTY, 16), twoSlots);
        assertTrue(plan.success, plan.summary);
        assertEquals(16, plan.baseResourcesUsed.get(EMPTY));
        for (var stage : plan.stages) assertTrue(ProductionJob.StationSelectionPolicy.canPeerStationExecuteStage(twoSlots, stage));
    }

    @Test
    void actualMachineInputsAndVoltageStillLimitTheRecipe() {
        RecipeStep fill = fill(List.of(consumed(DUST, 1), consumed(EMPTY, 1)));
        var stock = Map.of(DUST, 16, EMPTY, 16);
        WorldStation lv = WorldStation.gtMachine(EXTRACTOR.pos, MAP, "基础流体提取机", 1, 511, -1);
        assertFalse(plan(fill, stock, lv).success);
        RecipeStep realInputs = new RecipeStep("gt:real", RecipeStep.Kind.GT_MACHINE, MAP, 2, -1, 20,
                fill.inputs, List.of(), false, FILLED, 1, List.of());
        assertFalse(StageMetrics.machineSlots(realInputs).fits(EXTRACTOR, realInputs));
        assertEquals(2, StageMetrics.machineSolidInputs(realInputs, stock));
        assertEquals(1, StageMetrics.machineSolidInputs(fill, stock));
        assertEquals(1, StageMetrics.machineSolidInputs(fill, Map.of(DUST, 16)));
        assertEquals(0, StageMetrics.machineSlots(fill).itemOut());
        assertEquals(1, StageMetrics.machineSlots(fill).fluidOut());
    }

    @Test
    void oneSlotMvExtractorCanFillSixteenCells() {
        RecipeStep recipe = fill(List.of(consumed(DUST, 1), consumed(EMPTY, 1)));
        ProductionPlan plan = plan(recipe, Map.of(DUST, 16, EMPTY, 16), EXTRACTOR);
        assertTrue(plan.success, plan.summary);
        assertFalse(plan.rootTree.isStationMissing());
        assertEquals(16, plan.baseResourcesUsed.get(EMPTY));
        assertEquals(16, plan.baseResourcesUsed.get(DUST));
        for (var stage : plan.stages) assertTrue(ProductionJob.StationSelectionPolicy.canPeerStationExecuteStage(EXTRACTOR, stage));
    }
}
