package com.gtnhrts.rts.automation.recipe.vanilla;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.IngredientUse;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.automation.step1.contract.Step1RecipeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Fixture tests for the step-1 real crafting index: 8-cobblestone furnace 3x3 layout, caching and
 * revision, ore/wildcard alternatives already expanded by the scanner, and NBT/unreadable rejection.
 * Real MC registry scanning itself is NOT_RUN headless (see the existing scanner boundary test).
 */
final class VanillaCraftingIndexTest {

    private static final ItemKey COBBLE = new ItemKey("minecraft:cobblestone", 0, "");
    private static final ItemKey BASALT = new ItemKey("minecraft:basalt", 0, "");
    private static final ItemKey FURNACE = new ItemKey("minecraft:furnace", 0, "");
    private static final ItemKey STICK = new ItemKey("minecraft:stick", 0, "");
    private static final ItemKey PLANK = new ItemKey("minecraft:planks", 2, "");

    private static VanillaRecipeSnapshot furnaceSnapshot() {
        RawCraftingEntry raw = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 3, 3,
                furnaceSlots(),
                FURNACE, 1);
        return new VanillaRecipeSnapshot(100L, List.of(raw), List.of(), List.of(), List.of(),
                List.of(), List.of());
    }

    private static List<List<ItemKey>> furnaceSlots() {
        return List.of(
                List.of(COBBLE), List.of(COBBLE), List.of(COBBLE),
                List.of(COBBLE), List.of(), List.of(COBBLE),
                List.of(COBBLE), List.of(COBBLE), List.of(COBBLE));
    }

    @Test
    void furnaceIndexCachesExactThreeByThreeRecipeAndLayout() {
        int[] scans = {0};
        VanillaCraftingIndex index = new VanillaCraftingIndex(ctx -> {
            scans[0]++;
            return furnaceSnapshot();
        });
        assertFalse(index.loaded());
        assertEquals(0L, index.revision());
        assertEquals(0, scans[0]);
        assertTrue(index.recipesProducing(FURNACE).isEmpty());

        assertEquals(1L, index.ensureLoaded(50L));
        assertTrue(index.loaded());
        assertEquals(1, scans[0]);
        assertEquals(50L, index.refreshedAtTick());

        List<Recipe> produced = index.recipesProducing(FURNACE);
        assertEquals(1, produced.size());
        Recipe recipe = produced.get(0);
        assertTrue(recipe.id().canonical().matches("vanilla:crafting/shaped/3x3/[0-9a-f]{16}"),
                recipe.id().canonical());
        assertEquals("vanilla.crafting", recipe.sourceId());
        assertEquals(RecipeKind.CRAFTING, recipe.kind());
        assertEquals("crafting.table", recipe.machineGroup());
        assertEquals(8, recipe.inputs().size());
        for (Ingredient input : recipe.inputs()) {
            assertEquals(List.of(COBBLE), input.anyOfItems());
            assertEquals(1, input.count());
            assertEquals(IngredientUse.CONSUME, input.use());
            assertEquals(10_000, input.consumeChanceBp());
            assertEquals(1, input.batchQuantum());
        }
        assertEquals(1, recipe.outputs().size());
        OutputSpec output = recipe.outputs().get(0);
        assertEquals(FURNACE, output.item());
        assertEquals(1, output.count());
        assertEquals(OutputRole.PRIMARY, output.role());
        assertEquals(10_000, output.chanceBp());
        assertSame(recipe, index.recipe(recipe.id()).orElseThrow(), "cached recipe instance");

        Step1RecipeSource.GridLayout layout = index.layout(recipe.id()).orElseThrow();
        assertEquals(recipe.id(), layout.recipeId());
        assertEquals(3, layout.width());
        assertEquals(3, layout.height());
        assertEquals(List.of(0, 1, 2, 3, -1, 4, 5, 6, 7), layout.slotToInput());
        assertEquals(1, index.catalog().recipes().size());
        assertTrue(index.catalog().diagnostics().isEmpty());
        assertTrue(index.layouts().layoutOf(recipe.id()).isPresent());
        assertTrue(index.layout(com.gtnhrts.rts.api.recipe.RecipeId.parse(
                "vanilla:crafting/shaped/3x3/0000000000000000")).isEmpty());

        // All read accessors hit the cached immutable state and never rescan.
        index.recipe(recipe.id());
        index.recipesProducing(FURNACE);
        index.layout(recipe.id());
        index.catalog();
        index.diagnostics();
        assertEquals(1, scans[0]);

        // A refresh always advances the revision and publishes a consistent new state.
        assertEquals(2L, index.refresh(51L));
        assertEquals(2L, index.revision());
        assertEquals(2, scans[0]);
        assertEquals(51L, index.refreshedAtTick());
        assertEquals(recipe.id(), index.recipesProducing(FURNACE).get(0).id());
        assertEquals(2L, index.ensureLoaded(99L), "already loaded; ensureLoaded does not rescan");
        assertEquals(2, scans[0]);
    }

    @Test
    void craftingRecipesWinOverSmeltingAndIc2AndForeignDiagnosticsAreDropped() {
        List<VanillaScanIssue> issues = List.of(
                VanillaRecipeDiagnostics.issue(PlanSeverity.ERROR, "scan_failed",
                        VanillaRecipeDiagnostics.VANILLA_FURNACE, Map.of("sample", "FurnaceRecipes")),
                VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "unreadable_input",
                        VanillaRecipeDiagnostics.VANILLA_CRAFTING, Map.of("sample", "shaped-slot")),
                VanillaRecipeDiagnostics.issue(PlanSeverity.INFO, "provider_unavailable",
                        VanillaRecipeDiagnostics.IC2, Map.of("sample", "ic2")));
        RawCraftingEntry shaped = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 3, 3,
                furnaceSlots(), FURNACE, 1);
        VanillaRecipeSnapshot snapshot = new VanillaRecipeSnapshot(100L, List.of(shaped), List.of(),
                List.of(new RawFurnaceEntry(COBBLE, FURNACE, 1)),
                List.of(new FuelCandidate(new ItemKey("minecraft:coal", 0, ""), 1600)),
                List.of(new RawIc2Entry("macerator", List.of(COBBLE), 1,
                        List.of(new RawIc2Output(FURNACE, 1, 10_000)), 30)), issues);
        VanillaCraftingIndex index = new VanillaCraftingIndex(ctx -> snapshot);
        index.ensureLoaded(0L);
        List<Recipe> produced = index.recipesProducing(FURNACE);
        assertEquals(1, produced.size(), "only crafting-table recipes are exposed to step 1");
        assertEquals("vanilla.crafting", produced.get(0).sourceId());
        assertEquals(1, index.catalog().recipes().size());
        List<PlanDiagnostic> diagnostics = index.catalog().diagnostics();
        assertEquals(1, diagnostics.size());
        PlanDiagnostic only = diagnostics.get(0);
        assertEquals("rts.automation.recipe.vanilla.diag.unreadable_input", only.messageKey());
        assertEquals(PlanSeverity.WARN, only.severity());
        assertEquals("vanilla.crafting", only.nodeKey());
        assertTrue(diagnostics.stream().noneMatch(d -> d.severity() == PlanSeverity.ERROR),
                "a furnace/IC2 failure must not poison a crafting-only plan");
    }

    @Test
    void oreAndWildcardAlternativesArriveAsConcreteAlternativesWithLayoutPreserved() {
        ItemKey oak = new ItemKey("minecraft:planks", 0, "");
        ItemKey birch = new ItemKey("minecraft:planks", 1, "");
        ItemKey spruce = new ItemKey("minecraft:planks", 2, "");
        List<ItemKey> planksAlternatives = List.of(oak, birch, spruce);
        List<List<ItemKey>> slots = List.of(
                planksAlternatives, planksAlternatives, List.of(),
                planksAlternatives, planksAlternatives, List.of(),
                List.of(), List.of(), List.of());
        RawCraftingEntry shaped = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 3, 3, slots,
                STICK, 4);
        VanillaCraftingIndex index = new VanillaCraftingIndex(ctx -> new VanillaRecipeSnapshot(100L,
                List.of(shaped), List.of(), List.of(), List.of(), List.of(), List.of()));
        index.ensureLoaded(0L);
        Recipe recipe = index.recipesProducing(STICK).get(0);
        assertEquals(4, recipe.outputs().get(0).count());
        assertEquals(4, recipe.inputs().size());
        for (Ingredient ingredient : recipe.inputs()) {
            assertEquals(List.of(oak, birch, spruce), ingredient.anyOfItems(),
                    "concrete alternatives are sorted by canonical key");
        }
        Step1RecipeSource.GridLayout layout = index.layout(recipe.id()).orElseThrow();
        assertEquals(3, layout.width());
        assertEquals(3, layout.height());
        assertEquals(List.of(0, 1, -1, 2, 3, -1, -1, -1, -1), layout.slotToInput());
    }

    @Test
    void unreadableOrNbtCraftingInputsAreSkippedAndDiagnosedNotGuessed() {
        List<VanillaScanIssue> issues = List.of(
                VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "unreadable_input",
                        VanillaRecipeDiagnostics.VANILLA_CRAFTING, Map.of("sample", "shaped-slot")),
                VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "wildcard_unresolved",
                        VanillaRecipeDiagnostics.VANILLA_CRAFTING, Map.of("sample", "shaped-slot")));
        VanillaCraftingIndex index = new VanillaCraftingIndex(
                ctx -> new VanillaRecipeSnapshot(100L, List.of(), List.of(), List.of(), List.of(),
                        List.of(), issues));
        index.ensureLoaded(0L);
        assertTrue(index.catalog().recipes().isEmpty());
        assertTrue(index.recipesProducing(FURNACE).isEmpty());
        assertTrue(index.layout(com.gtnhrts.rts.api.recipe.RecipeId.parse(
                "vanilla:crafting/shaped/3x3/0000000000000000")).isEmpty());
        List<String> messages = index.diagnostics().stream().map(PlanDiagnostic::messageKey).toList();
        assertTrue(messages.contains("rts.automation.recipe.vanilla.diag.unreadable_input"));
        assertTrue(messages.contains("rts.automation.recipe.vanilla.diag.wildcard_unresolved"));
        assertTrue(index.diagnostics().stream().allMatch(d -> d.severity() == PlanSeverity.WARN));
    }

    @Test
    void refreshReflectsChangedRegistryContentAndClearsOldRecipes() {
        AtomicReference<VanillaRecipeSnapshot> current = new AtomicReference<>(furnaceSnapshot());
        int[] scans = {0};
        VanillaCraftingIndex index = new VanillaCraftingIndex(ctx -> {
            scans[0]++;
            return current.get();
        });
        index.ensureLoaded(0L);
        String furnaceId = index.recipesProducing(FURNACE).get(0).id().canonical();
        List<List<ItemKey>> stickSlots = new ArrayList<>();
        stickSlots.add(List.of(PLANK));
        stickSlots.add(List.of(PLANK));
        RawCraftingEntry sticks = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 1, 2,
                stickSlots, STICK, 4);
        current.set(new VanillaRecipeSnapshot(200L, List.of(sticks), List.of(), List.of(),
                List.of(), List.of(), List.of()));
        assertTrue(index.recipe(com.gtnhrts.rts.api.recipe.RecipeId.parse(furnaceId)).isPresent(),
                "before refresh, the cached state is unchanged");
        index.refresh(60L);
        assertEquals(2, scans[0]);
        assertTrue(index.recipe(com.gtnhrts.rts.api.recipe.RecipeId.parse(furnaceId)).isEmpty());
        assertTrue(index.recipesProducing(FURNACE).isEmpty());
        assertEquals(1, index.recipesProducing(STICK).size());
        assertTrue(index.layout(index.recipesProducing(STICK).get(0).id()).isPresent());
        assertTrue(index.layout(com.gtnhrts.rts.api.recipe.RecipeId.parse(furnaceId)).isEmpty());
    }

}
