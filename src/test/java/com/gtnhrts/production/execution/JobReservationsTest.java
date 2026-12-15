package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobReservationsTest {
    private static PlannedStage stage(int index, ItemKey input, int amount, ItemKey output) {
        RecipeStep recipe = new RecipeStep("craft-" + index, RecipeStep.Kind.CRAFTING_2X2,
                "vanilla:crafting_table", 0, -1, 1, Collections.singletonList(IngredientSpec.consumed(input, amount)),
                Collections.emptyList(), false, output, 1, Collections.emptyList());
        return new PlannedStage(index, recipe, null, 1, 1, Collections.singletonMap(input, amount),
                Collections.emptyList(), index == 0 ? Collections.emptySet() : Collections.singleton(0));
    }

    @Test
    void futureOutputsOffsetDemandUntilTheirStageCompletes() {
        ItemKey plank = ItemKey.of("test:plank");
        ItemKey stick = ItemKey.of("test:stick");
        ItemKey handle = ItemKey.of("test:handle");
        ProductionPlan plan = ProductionPlan.ok(handle, 1, Arrays.asList(stage(0, plank, 2, stick),
                stage(1, stick, 3, handle)), Collections.emptyMap(), Collections.emptyMap(), null);
        boolean[] completed = {false, false};
        JobReservations reservations = new JobReservations(plan, completed, Collections.emptyMap());

        Map<ItemKey, Integer> initial = reservations.reservedSolidItems();
        assertEquals(2, initial.size());
        assertEquals(2, initial.get(plank).intValue());
        assertEquals(2, initial.get(stick).intValue());
        assertEquals(Collections.singletonMap(plank, 2), reservations.solidReservationsExcluding(1));

        completed[0] = true;
        assertEquals(Collections.singletonMap(stick, 3), reservations.reservedSolidItems());
        assertTrue(reservations.solidReservationsExcluding(1).isEmpty());

        completed[1] = true;
        assertEquals(Collections.singletonMap(handle, 1), reservations.reservedSolidItems());
        assertEquals(2, initial.get(stick).intValue());
    }

    @Test
    void partialCollectionReservesOnlyCollectedOutputsAndInputsStillToLoad() {
        ItemKey ore = ItemKey.of("test:ore");
        ItemKey ingot = ItemKey.of("test:ingot");
        WorldStation furnace = WorldStation.vanillaFurnace(new BlockPos3(0, 4, 0));
        RecipeStep recipe = new RecipeStep("smelt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, 200,
                Collections.singletonList(IngredientSpec.consumed(ore, 1)), Collections.emptyList(),
                false, ingot, 1, Collections.emptyList());
        PlannedStage smelt = new PlannedStage(0, recipe, furnace, 5, 5, Collections.singletonMap(ore, 5),
                Collections.emptyList());
        ProductionPlan plan = ProductionPlan.ok(ingot, 5, Collections.singletonList(smelt),
                Collections.emptyMap(), Collections.emptyMap(), null);
        ActiveMachineRun run = new ActiveMachineRun(smelt, 0);
        run.remainingItemsToLoad.put(ore, 1);
        run.collectedOutput = 2;
        JobReservations reservations = new JobReservations(plan, new boolean[1], Collections.singletonMap(0, run));

        Map<ItemKey, Integer> reserved = reservations.reservedSolidItems();
        assertEquals(2, reserved.size());
        assertEquals(1, reserved.get(ore).intValue());
        assertEquals(2, reserved.get(ingot).intValue());
        assertEquals(Collections.singletonMap(ingot, 2), reservations.solidReservationsExcluding(0));

        run.remainingItemsToLoad.clear();
        run.collectedOutput = 5;
        assertEquals(Collections.singletonMap(ingot, 5), reservations.reservedSolidItems());
    }
}
