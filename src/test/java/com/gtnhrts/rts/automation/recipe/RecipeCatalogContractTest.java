package com.gtnhrts.rts.automation.recipe;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits;
import com.gtnhrts.rts.automation.recipe.vanilla.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class RecipeCatalogContractTest {
    private static final ItemKey IN = new ItemKey("test:input", 0, "");
    private static final ItemKey OUT = new ItemKey("test:output", 0, "");
    private static final ItemKey FUEL = new ItemKey("test:fuel", 0, "");

    private static VanillaRecipeSnapshot fullSnapshot(List<VanillaScanIssue> issues) {
        RawCraftingEntry shaped = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 2, 2,
                List.of(List.of(IN), List.of(), List.of(), List.of(IN)), OUT, 1);
        RawCustomEntry custom = new RawCustomEntry("owner", RawCraftingEntry.Shape.SHAPED, 2, 2,
                List.of(List.of(IN), List.of(), List.of(), List.of()), new ItemKey("test:custom", 0, ""), 1);
        return new VanillaRecipeSnapshot(8L, List.of(shaped), List.of(custom),
                List.of(new RawFurnaceEntry(IN, OUT, 1)), List.of(new FuelCandidate(FUEL, 400)),
                List.of(new RawIc2Entry("macerator", List.of(IN), 1,
                        List.of(new RawIc2Output(OUT, 1, 10_000)), 30)), issues);
    }

    private static RecipeReadContext context() {
        return new RecipeReadContext("contract-catalog", 12L, 88L,
                com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits.standard(),
                VanillaReadLimits.standard());
    }

    @Test
    void readerSourcesExposeFourProvidersExactSourceIdsAndRevision() {
        VanillaRecipeReader reader = new VanillaRecipeReader(ctx -> fullSnapshot(List.of()));
        List<RecipeSource> sources = reader.sources(context());
        assertEquals(List.of("vanilla.crafting", "vanilla.furnace", "ic2", "custom.workbench"),
                sources.stream().map(RecipeSource::sourceId).toList());
        assertEquals(List.of(12L, 12L, 12L, 12L), sources.stream().map(RecipeSource::revision).toList());
        assertTrue(sources.stream().allMatch(RecipeSource::available));
        for (RecipeSource source : sources) {
            RecipeCatalog catalog = source.read();
            assertEquals("contract-catalog", catalog.catalogId());
            assertEquals(12L, catalog.revision());
            assertEquals(1, catalog.recipes().size());
            assertEquals(source.sourceId(), catalog.recipes().get(0).sourceId());
            assertTrue(catalog.diagnostics().isEmpty());
        }
    }

    @Test
    void readAllMapsProvidersToFrozenKindsMachineGroupsAndLayoutIndex() {
        VanillaRecipeReader reader = new VanillaRecipeReader(ctx -> fullSnapshot(List.of()));
        VanillaRecipeReadResult result = reader.readAll(context());
        RecipeCatalog catalog = result.catalog();
        assertEquals(4, catalog.recipes().size());
        Map<String, Recipe> bySource = new LinkedHashMap<>();
        for (Recipe recipe : catalog.recipes()) {
            assertEquals(recipe.sourceId(), recipe.sourceId());
            bySource.put(recipe.sourceId(), recipe);
        }
        assertEquals(Set.of("vanilla.crafting", "vanilla.furnace", "ic2", "custom.workbench"),
                bySource.keySet());
        Recipe crafting = bySource.get("vanilla.crafting");
        assertEquals(RecipeKind.CRAFTING, crafting.kind());
        assertEquals("crafting.table", crafting.machineGroup());
        assertEquals(RecipeKind.SMELTING, bySource.get("vanilla.furnace").kind());
        assertEquals("vanilla.furnace", bySource.get("vanilla.furnace").machineGroup());
        assertEquals(200, bySource.get("vanilla.furnace").durationTicks());
        Recipe ic2 = bySource.get("ic2");
        assertEquals(RecipeKind.MACHINE, ic2.kind());
        assertEquals("ic2.macerator", ic2.machineGroup());
        assertEquals(Set.of("ic2.macerator"), ic2.conditions().allowedMachineIds());
        Recipe custom = bySource.get("custom.workbench");
        assertEquals(RecipeKind.CRAFTING, custom.kind());
        assertEquals("crafting.table", custom.machineGroup());
        assertTrue(catalog.byOutput(OUT).size() >= 3);
        assertTrue(catalog.byId(crafting.id()).isPresent());
        assertEquals(2, result.layouts().all().size());
        assertEquals(Set.of(crafting.id(), custom.id()),
                new HashSet<>(result.layouts().all().stream().map(CraftingGridLayout::recipeId).toList()));
        assertTrue(catalog.diagnostics().isEmpty());
    }

    @Test
    void unavailableProviderIsExplicitAndDoesNotHideOtherProviderRecipes() {
        VanillaRecipeSnapshot snapshot = fullSnapshot(List.of(
                VanillaRecipeDiagnostics.issue(PlanSeverity.INFO, "provider_unavailable", "ic2",
                        Map.of("sample", "ic2"))));
        VanillaRecipeReader reader = new VanillaRecipeReader(ctx -> snapshot);
        List<RecipeSource> sources = reader.sources(context());
        assertEquals(List.of(true, true, false, true),
                sources.stream().map(RecipeSource::available).toList());
        RecipeCatalog ic2 = sources.get(2).read();
        assertTrue(ic2.recipes().isEmpty());
        assertEquals(1, ic2.diagnostics().size());
        assertEquals("rts.automation.recipe.vanilla.diag.provider_unavailable",
                ic2.diagnostics().get(0).messageKey());
        assertEquals(PlanSeverity.INFO, ic2.diagnostics().get(0).severity());
        assertTrue(sources.get(0).read().recipes().size() == 1);
        assertEquals(3, reader.readAll(context()).catalog().recipes().size());
        // Mapper-side provider filtering keeps furnace/crafting/custom unaffected by IC2 issue.
        assertEquals(1, reader.readProvider("vanilla.crafting", context()).catalog().recipes().size());
        assertTrue(reader.readProvider("vanilla.crafting", context()).catalog().diagnostics().isEmpty());
    }

    @Test
    void sourceReadRescansOnEveryCallAndReflectsCurrentRegistryState() {
        int[] scans = {0};
        VanillaRecipeReader reader = new VanillaRecipeReader(ctx -> {
            scans[0]++;
            VanillaRecipeSnapshot base = fullSnapshot(List.of());
            if (scans[0] <= 2) {
                return new VanillaRecipeSnapshot(base.observedAtTick(), List.of(), base.custom(), base.furnace(),
                        base.furnaceFuels(), base.ic2(), base.issues());
            }
            return base;
        });
        RecipeReadContext ctx = context();
        List<RecipeSource> sources = reader.sources(ctx);
        assertEquals(1, scans[0]);
        assertEquals(0, sources.get(0).read().recipes().size());
        assertEquals(2, scans[0]);
        assertEquals(1, sources.get(0).read().recipes().size());
        assertEquals(3, scans[0]);
        assertEquals(0, sources.get(0).read().diagnostics().size());
        assertThrows(IllegalArgumentException.class,
                () -> new RecipeReadContext("x", 0, 0, RecipeModelLimits.standard(), new VanillaReadLimits(0, 1, 1)));
    }
}
