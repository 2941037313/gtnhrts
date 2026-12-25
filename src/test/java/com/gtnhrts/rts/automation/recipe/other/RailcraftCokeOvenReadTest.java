package com.gtnhrts.rts.automation.recipe.other;

import static com.gtnhrts.rts.automation.recipe.other.TinkersSmelteryReadTest.Fixtures;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class RailcraftCokeOvenReadTest {
    @Test
    void railcraftCokeOvenMapsCoalToCokeAndCreosoteWithCookTime() {
        ItemKey coal = Fixtures.item("minecraft:coal");
        ItemKey coke = Fixtures.item("railcraft:coke");
        FluidKey creosote = Fixtures.fluid("railcraft:creosote");
        RecipeConditions conditions = Fixtures.allowedConditions("railcraft.coke_oven", true, false);
        OtherRawRecipe raw = Fixtures.raw("railcraft.coke_oven", RecipeKind.MACHINE,
                List.of(Fixtures.consumeItem(coal, 1, 0, 1)),
                List.of(Fixtures.itemOutput(coke, 1, 0, OutputRole.PRIMARY),
                        Fixtures.fluidOutput(creosote, 500, 0, OutputRole.EXTRA)),
                1800, conditions, null);
        OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(raw)));
        Recipe recipe = Fixtures.onlyRecipe(result);
        assertTrue(recipe.id().canonical().matches("railcraft:coke_oven/[0-9a-f]{16}"));
        assertEquals("railcraft.coke_oven", recipe.sourceId());
        assertEquals(RecipeKind.MACHINE, recipe.kind());
        assertEquals("railcraft.coke_oven", recipe.machineGroup());
        assertEquals(1800, recipe.durationTicks());
        assertNull(recipe.fuel());
        assertTrue(recipe.flags().isEmpty());
        assertTrue(recipe.conditions().requireFormedStructure());
        assertFalse(recipe.conditions().requireMaintenance());
        assertEquals(Set.of("railcraft.coke_oven"), recipe.conditions().allowedMachineIds());
        Ingredient input = recipe.inputs().get(0);
        assertEquals(List.of(coal), input.anyOfItems());
        assertEquals(1, input.count());
        assertEquals(10_000, input.consumeChanceBp());
        assertEquals(2, recipe.outputs().size());
        OutputSpec primary = recipe.outputs().get(0);
        assertEquals(coke, primary.item());
        assertNull(primary.fluid());
        assertEquals(1, primary.count());
        assertEquals(10_000, primary.chanceBp());
        assertEquals(OutputRole.PRIMARY, primary.role());
        OutputSpec extra = recipe.outputs().get(1);
        assertNull(extra.item());
        assertEquals(creosote, extra.fluid());
        assertEquals(500, extra.count());
        assertEquals(10_000, extra.chanceBp());
        assertEquals(OutputRole.EXTRA, extra.role());
        OtherRecipeLayout layout = result.layouts().layoutOf(recipe.id()).orElseThrow();
        assertEquals("railcraft.coke_oven", layout.sourceId());
        assertEquals(0, layout.gridWidth());
        assertTrue(layout.slotToInput().isEmpty());
        assertNull(layout.toolInput());
        assertNull(layout.castInput());
        assertNull(layout.emptyContainer());
        assertNull(layout.filledContainer());
        assertTrue(result.issues().isEmpty());
        Fixtures.assertNoWarnOrError(result);
        assertTrue(result.limitations().containsAll(OtherRecipeLimitations.of("railcraft.coke_oven")));
        assertEquals(Set.of("railcraft.full_bucket_fill", "railcraft.canning"),
                OtherRecipeLimitations.of("railcraft.coke_oven").stream().map(OtherLimitation::key)
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, Fixtures.diagnostic(result, "railcraft.coke_oven", "limitations").args().get("count"));
        // Never fabricates a direct coke-bucket filling recipe or any recipe beyond the supplied static row.
        assertEquals(1, result.catalog().recipes().size());
        assertTrue(result.catalog().recipes().stream().noneMatch(r -> r.id().canonical().contains("bucket")));
    }

    @Test
    void zeroOrNegativeCookTimeFailsClosedForRailcraftMachineRecipe() {
        ItemKey coal = Fixtures.item("minecraft:coal");
        ItemKey coke = Fixtures.item("railcraft:coke");
        RecipeConditions conditions = Fixtures.allowedConditions("railcraft.coke_oven", true, false);
        for (int duration : new int[]{0, -1}) {
            OtherRawRecipe raw = Fixtures.raw("railcraft.coke_oven", RecipeKind.MACHINE,
                    List.of(Fixtures.consumeItem(coal, 1, 0, 1)),
                    List.of(Fixtures.itemOutput(coke, 1, 0, OutputRole.PRIMARY)),
                    duration, conditions, null);
            OtherRecipeReadResult result = Fixtures.read(Fixtures.snapshot(List.of(raw)));
            assertTrue(result.catalog().recipes().isEmpty());
            assertEquals(1, result.issues().size());
            assertEquals("railcraft.coke_oven", result.issues().get(0).sourceId());
            assertEquals(PlanSeverity.WARN, result.issues().get(0).severity());
            if (duration == 0) {
                assertEquals("rts.automation.recipe.other.diag.missing_duration",
                        result.issues().get(0).messageKey());
            } else {
                // Negative duration is rejected earlier as invalid_duration.
                assertEquals("rts.automation.recipe.other.diag.invalid_duration",
                        result.issues().get(0).messageKey());
            }
        }
    }
}
