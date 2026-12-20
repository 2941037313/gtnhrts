package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SolidifierSurplusTest {
    private static final String MACHINE = "gt.recipe.fluidsolidifier";
    private static final WorldStation STATION = WorldStation.gtMachine(new BlockPos3(1, 64, 2), MACHINE, "MV", 2, 100, -1);
    private static final ItemKey FLUID = ItemKey.fluid("molten.manganese");
    private static final ItemKey MOLD = ItemKey.of("test:mold", 0, "Nugget mold");
    private static final ItemKey OUTPUT = ItemKey.of("test:nugget", 0, "Manganese nugget");

    private static PlannedStage stage(int index, int count, int perItem) {
        var recipe = new RecipeStep("nugget", RecipeStep.Kind.GT_MACHINE, MACHINE, 1, -1, 2,
                List.of(IngredientSpec.nonConsumedCatalyst(MOLD), IngredientSpec.consumed(FLUID, perItem)),
                null, false, OUTPUT, 1, List.of());
        return new PlannedStage(index, recipe, STATION, count, count, Map.of(FLUID, count * perItem),
                List.of(MOLD), index > 0 ? Set.of(index - 1) : Set.of());
    }

    private static ActiveMachineRun settled(int poured) {
        var run = new ActiveMachineRun(stage(0, 100, 16), 0);
        run.collectedOutput = 104;
        run.solidifierSettled = true;
        run.recordPouredInputFluid(FLUID.getFluidName(), poured);
        return run;
    }

    private static ProductionPlan plan(PlannedStage... next) {
        List<PlannedStage> stages = new ArrayList<>();
        stages.add(stage(0, 100, 16));
        stages.addAll(List.of(next));
        return ProductionPlan.ok(OUTPUT, 125, stages, Map.of(), Map.of(FLUID, 2000), null);
    }

    @Test
    void paysForTheRemainingTwentyOneWithoutChangingTheCachedPlan() {
        var surplus = new SolidifierSurplus();
        var original = plan(stage(1, 25, 16));
        surplus.record(settled(2000));
        var adjusted = surplus.apply(original, s -> s.stageIndex == 1, i -> fail());
        var remaining = adjusted.stages.get(1);
        assertEquals(21, remaining.batches);
        assertEquals(21, remaining.expectedOutputCount);
        assertEquals(Map.of(FLUID, 336), remaining.consumedInputs);
        assertEquals(125, adjusted.targetCount);
        assertEquals(Set.of(0), remaining.dependsOn);
        assertEquals(25, original.stages.get(1).batches);
        assertSame(adjusted, surplus.apply(adjusted, s -> true, i -> fail()));
    }

    @Test
    void onlyPaysForReadyStagesOfTheSameRecipeAndAppliesEachUnitOnce() {
        var surplus = new SolidifierSurplus();
        var original = plan(stage(1, 2, 16), stage(2, 2, 32), stage(3, 21, 16));
        surplus.record(settled(2000));
        var satisfied = new ArrayList<Integer>();
        var stillWaiting = surplus.apply(original, s -> s.stageIndex == 1, satisfied::add);
        assertEquals(List.of(1), satisfied);
        assertSame(original, stillWaiting);
        var adjusted = surplus.apply(stillWaiting, s -> s.stageIndex >= 2, satisfied::add);
        assertEquals(List.of(1), satisfied);
        assertEquals(2, adjusted.stages.get(2).batches);
        assertEquals(19, adjusted.stages.get(3).batches);
    }

    @Test
    void noCreditWithoutConfirmedPourAndCollection() {
        var surplus = new SolidifierSurplus();
        var original = plan(stage(1, 25, 16));
        var busy = settled(2000);
        busy.solidifierSettled = false;
        surplus.record(busy);
        surplus.record(settled(1600));
        assertSame(original, surplus.apply(original, s -> s.stageIndex == 1, i -> fail()));
        surplus.record(settled(1616));
        assertEquals(24, surplus.apply(original, s -> s.stageIndex == 1, i -> fail()).stages.get(1).batches);
    }
}
