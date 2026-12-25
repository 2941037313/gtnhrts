package com.gtnhrts.rts.automation.recipe.vanilla;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import org.junit.jupiter.api.Test;

final class VanillaFurnaceReadTest {
    private static VanillaRecipeSnapshot snapshot(List<FuelCandidate> fuels) {
        return new VanillaRecipeSnapshot(12L, List.of(), List.of(),
                List.of(new RawFurnaceEntry(VanillaCraftingReadTest.Fixtures.item("test:ore"),
                        VanillaCraftingReadTest.Fixtures.item("test:ingot"), 2)),
                fuels, List.of(), List.of());
    }

    @Test
    void furnaceRecipeMapsFixedDurationPrimaryOutputAndSortedQualifiedFuel() {
        ItemKey charcoal = VanillaCraftingReadTest.Fixtures.item("test:charcoal");
        ItemKey coal = VanillaCraftingReadTest.Fixtures.item("test:coal");
        ItemKey lava = VanillaCraftingReadTest.Fixtures.item("test:lava");
        ItemKey tiny = VanillaCraftingReadTest.Fixtures.item("test:tiny");
        List<FuelCandidate> fuels = List.of(new FuelCandidate(lava, 300), new FuelCandidate(tiny, 100),
                new FuelCandidate(coal, 800), new FuelCandidate(coal, 1600), new FuelCandidate(charcoal, 1200));
        VanillaRecipeReadResult result = VanillaCraftingReadTest.Fixtures.reader(snapshot(fuels))
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("furnace"));
        assertEquals(1, result.catalog().recipes().size());
        Recipe recipe = result.catalog().recipes().get(0);
        assertEquals("vanilla.furnace", recipe.sourceId());
        assertEquals(RecipeKind.SMELTING, recipe.kind());
        assertEquals("vanilla.furnace", recipe.machineGroup());
        assertEquals(200, recipe.durationTicks());
        assertTrue(recipe.flags().isEmpty());
        assertTrue(recipe.conditions().allowedMachineIds().equals(Set.of("vanilla.furnace")));
        assertTrue(recipe.id().canonical().matches("vanilla:furnace/smelting/[0-9a-f]{16}"));
        Ingredient input = recipe.inputs().get(0);
        assertEquals(List.of(VanillaCraftingReadTest.Fixtures.item("test:ore")), input.anyOfItems());
        assertEquals(1, input.count());
        assertEquals(IngredientUse.CONSUME, input.use());
        assertEquals(10_000, input.consumeChanceBp());
        assertEquals(1, input.batchQuantum());
        OutputSpec output = recipe.outputs().get(0);
        assertEquals(VanillaCraftingReadTest.Fixtures.item("test:ingot"), output.item());
        assertEquals(2, output.count());
        assertEquals(10_000, output.chanceBp());
        assertEquals(OutputRole.PRIMARY, output.role());
        FuelSpec fuel = recipe.fuel();
        assertEquals(List.of(charcoal, coal, lava), fuel.anyOfItems());
        assertTrue(fuel.anyOfFluids().isEmpty());
        assertEquals(1, fuel.minUnitsPerBatch());
        assertEquals(300, fuel.burnTicksPerUnit());
        assertFalse(fuel.residualAllowed());
        assertTrue(result.layouts().all().isEmpty());
        assertTrue(result.catalog().diagnostics().isEmpty());
    }

    @Test
    void noVerifiedFuelSkipsFurnaceRecipesWithExplicitWarning() {
        VanillaRecipeReadResult result = VanillaCraftingReadTest.Fixtures
                .reader(snapshot(List.of(new FuelCandidate(VanillaCraftingReadTest.Fixtures.item("test:tiny"), 100))))
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("furnace"));
        assertTrue(result.catalog().recipes().isEmpty());
        assertEquals(1, result.catalog().diagnostics().size());
        var diag = result.catalog().diagnostics().get(0);
        assertEquals("RTS-PLAN-002", diag.code());
        assertEquals("rts.automation.recipe.vanilla.diag.fuel_unavailable", diag.messageKey());
        assertEquals("vanilla.furnace", diag.nodeKey());
        assertEquals(1, diag.args().get("count"));
    }

    @Test
    void fuelCandidatesAreDeduplicatedTruncatedAndChangeRecipeIdentity() {
        List<FuelCandidate> fuels = List.of(
                new FuelCandidate(VanillaCraftingReadTest.Fixtures.item("test:z"), 800),
                new FuelCandidate(VanillaCraftingReadTest.Fixtures.item("test:a"), 1200),
                new FuelCandidate(VanillaCraftingReadTest.Fixtures.item("test:m"), 900),
                new FuelCandidate(VanillaCraftingReadTest.Fixtures.item("test:a"), 700));
        VanillaReadLimits limits = new VanillaReadLimits(100, 64, 2);
        VanillaRecipeReadResult result = VanillaCraftingReadTest.Fixtures.reader(snapshot(fuels))
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("fuel-limit", limits));
        assertEquals(1, result.catalog().recipes().size());
        Recipe recipe = result.catalog().recipes().get(0);
        // canonical order of test:a/test:m/test:z => first two kept: test:a, test:m.
        assertEquals(List.of(VanillaCraftingReadTest.Fixtures.item("test:a"),
                VanillaCraftingReadTest.Fixtures.item("test:m")), recipe.fuel().anyOfItems());
        assertEquals(900, recipe.fuel().burnTicksPerUnit());
        assertTrue(result.catalog().diagnostics().stream().anyMatch(d -> d.messageKey().equals(
                "rts.automation.recipe.vanilla.diag.fuel_truncated")
                && d.args().get("limit").equals(2) && d.args().get("count").equals(3)));
        VanillaRecipeReadResult otherFuel = VanillaCraftingReadTest.Fixtures.reader(snapshot(
                List.of(new FuelCandidate(VanillaCraftingReadTest.Fixtures.item("test:a"), 2000))))
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("fuel-limit"));
        assertNotEquals(recipe.id(), otherFuel.catalog().recipes().get(0).id());
    }
}
