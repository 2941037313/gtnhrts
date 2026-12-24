package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.PinnedRecipeSpec.SlotInput;
import com.gtnhrts.production.recipe.RecipeSelection.CandidateOption;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static com.gtnhrts.production.recipe.PinnedRecipeSpec.*;
import static org.junit.jupiter.api.Assertions.*;

class RecipeChoiceReliabilityTest {
    private static final ItemKey OAK = ItemKey.of("minecraft:planks", 0);
    private static final ItemKey SPRUCE = ItemKey.of("minecraft:planks", 1);
    private static final ItemKey BIRCH = ItemKey.of("minecraft:planks", 2);
    private static final ItemKey PANEL = ItemKey.of("test:panel");
    private static final String TABLE = "vanilla:crafting_table";

    private static IngredientSpec wood(ItemKey... keys) {
        return IngredientSpec.consumedAny(List.of(keys), 1, "wood");
    }

    private static RecipeStep card(String id, IngredientSpec... inputs) {
        return new RecipeStep(id, RecipeStep.Kind.CRAFTING_2X2, TABLE, 0, -1, 1,
                List.of(inputs), List.of(inputs), true, PANEL, 1, List.of());
    }

    @Test void equalCostOrderSurvivesRenumberingAndStillRespectsDisabledAndManualChoices() {
        RecipeStep a = card("craft:0", wood(OAK));
        RecipeStep b = card("craft:1", wood(SPRUCE));
        RecipeStep movedA = card("craft:1", wood(OAK));
        RecipeStep movedB = card("craft:0", wood(SPRUCE));
        int rank = RecipeSelection.compareStable(option(a), option(b));
        assertNotEquals(0, rank);
        assertEquals(rank, RecipeSelection.compareStable(option(movedA), option(movedB)));
        assertEquals(0, RecipeSelection.compareStable(option(a), option(movedA)));
        var manual = Map.of(PANEL.canonicalKey(), encodeIndexedChoice(a));
        var stock = Map.of(OAK, 5, SPRUCE, 5);
        IRecipeSource source = item -> item.equals(PANEL) ? List.of(movedB, movedA) : List.of();
        ProductionPlan chosen = ProductionPlanner.plan(PANEL, 1, true, stock, List.of(), source, manual);
        assertTrue(chosen.success, chosen.summary);
        assertEquals(Map.of(OAK, 1), chosen.baseResourcesUsed);
        var disabled = DisabledRecipes.EMPTY.disable(a);
        ProductionPlan other = ProductionPlanner.plan(PANEL, 1, true, stock, List.of(), disabled.applyTo(source), manual);
        assertTrue(other.success, other.summary);
        assertEquals(Map.of(SPRUCE, 1), other.baseResourcesUsed);
        assertEquals(encodeIndexedChoice(a), manual.get(PANEL.canonicalKey()));
    }

    private static CandidateOption option(RecipeStep recipe) {
        return new CandidateOption(recipe, null, 1, 1);
    }

    @Test void carouselCannotPinAnUnrelatedVariantOrAnIncompleteCard() {
        var oak = card("craft:0", wood(OAK));
        var spruce = card("craft:1", wood(SPRUCE));
        var card = List.of(new SlotInput(List.of(SPRUCE, OAK), 1));
        assertSame(spruce, findBestMatchingStep(List.of(oak, spruce), TABLE, -1, card));
        assertNull(findBestMatchingStep(List.of(oak), TABLE, -1, card));
        assertNull(encodeWithFocusedInputs(oak, card));
        assertNull(findBestMatchingStep(List.of(spruce), TABLE, -1,
                List.of(card.get(0), SlotInput.single(null, 1))));
        assertNull(findBestMatchingStep(List.of(spruce), "gt.recipe.assembler", -1, card));
    }

    @Test void bestCompleteSlotAlignmentIsIndependentOfTheInputAndCandidateOrders() {
        var mixed = card("craft:0", wood(OAK, SPRUCE), wood(SPRUCE, OAK, BIRCH));
        var similar = card("craft:1", wood(OAK, SPRUCE), wood(SPRUCE, OAK));
        var left = new SlotInput(List.of(OAK, SPRUCE), 1);
        var right = new SlotInput(List.of(SPRUCE, OAK, BIRCH), 1);
        for (var slots : List.of(List.of(left, right), List.of(right, left))) {
            for (var choices : List.of(List.of(mixed, similar), List.of(similar, mixed))) {
                assertSame(mixed, findBestMatchingStep(choices, TABLE, -1, slots));
            }
        }
        assertNull(findBestMatchingStep(List.of(mixed, similar), TABLE, -1,
                List.of(SlotInput.single(OAK, 1), SlotInput.single(SPRUCE, 1))));
    }

    @Test void overlappingShapedSlotsRoundTripBothChosenVariantsWithoutSortingThem() {
        var recipe = card("craft:4", wood(OAK, SPRUCE), wood(OAK, SPRUCE, BIRCH));
        String first = encodeWithFocusedInputs(recipe, List.of(SlotInput.single(SPRUCE, 1), SlotInput.single(OAK, 1)));
        String other = encodeWithFocusedInputs(recipe, List.of(SlotInput.single(OAK, 1), SlotInput.single(SPRUCE, 1)));
        assertTrue(matchesExactRecipe(recipe, first));
        assertFalse(sameSavedChoice(first, other));
        var narrowed = narrowStepToPinnedInputs(recipe, first);
        assertEquals(List.of(SPRUCE), narrowed.craftingGrid.get(0).alternatives);
        assertEquals(List.of(OAK), narrowed.craftingGrid.get(1).alternatives);
        assertEquals(List.of(OAK, SPRUCE), recipe.inputs.get(0).alternatives);
    }

    @Test void equivalentFurnacesStillRequireTheOriginalOutputVariant() {
        var recipe = new RecipeStep("furnace:minecraft:planks@0->test:panel@0", RecipeStep.Kind.SMELTING,
                "vanilla:furnace", 0, -1, 100, List.of(consumed(OAK, 1)), List.of(), false, PANEL, 1, List.of());
        var exact = new RecipeStep("gt:0", RecipeStep.Kind.GT_MACHINE, "gt.recipe.furnace", 1, -1, 50,
                recipe.inputs, List.of(), false, PANEL, 1, List.of());
        var other = new RecipeStep("gt:1", RecipeStep.Kind.GT_MACHINE, "gt.recipe.furnace", 1, -1, 50,
                recipe.inputs, List.of(), false, ItemKey.of(PANEL.registryId, 1), 1, List.of());
        for (String pin : List.of(recipe.recipeId, encode(recipe))) {
            assertTrue(matchesExactRecipe(exact, pin));
            assertFalse(matchesExactRecipe(other, pin));
        }
    }

    @Test void invalidLegacyPinsDoNotSilentlySelectVariantZeroOrAnyCircuit() {
        var recipe = card("craft:5", wood(OAK));
        for (String signature : List.of("Cbad;minecraft:planks@0x1", "C-1;minecraft:planks@badx1",
                "C-1;minecraft:planks@0x-1", "C-1;minecraft:planks@0x0")) {
            String pin = encode(TABLE, recipe.recipeId, "", signature);
            assertFalse(matchesPinned(recipe, pin), signature);
        }
        assertTrue(matchesPinned(recipe, encode(TABLE, recipe.recipeId, "", "C-1;minecraft:planks@0x1")));
    }

    @Test void machineOnlyPinsRemainFlexibleForSpecialStations() {
        for (String machine : List.of(NasaTier1Layout.MACHINE_ID, "gtnhrts:water_source",
                "gtnhrts:blackbox:line", "gtnhrts:passive:line", "gtnhrts:proxy:line")) {
            var recipe = new RecipeStep("test:recipe", RecipeStep.Kind.GT_MACHINE, machine,
                    0, -1, 20, List.of(wood(OAK)), List.of(), false, PANEL, 1, List.of());
            assertFalse(hasExplicitRecipeConstraint(machine));
            assertTrue(matchesPinned(recipe, machine));
            assertTrue(hasExplicitRecipeConstraint(encodeIndexedChoice(recipe)));
            assertFalse(matchesPinned(recipe, "test:missing"));
        }
    }

    @Test void pruningRecyclingInputsPreservesGtConsumptionChanceAndRecipeIdentity() {
        var plate = new ItemKey("test:plate", 0, "plate", Set.of("plateIron"));
        var ore = new ItemKey("test:ore", 0, "ore", Set.of("rawOreIron"));
        var mixed = IngredientSpec.consumedAny(List.of(plate, ore), 2, "mixed").withConsumptionChance(2500);
        var recipe = new RecipeStep("gt:0", RecipeStep.Kind.GT_MACHINE, "gt.recipe.macerator", 1, -1, 10,
                List.of(mixed), List.of(), false, ItemKey.of("test:iron_dust"), 1, List.of());
        var filtered = RecipeDirection.productionRecipes(List.of(recipe)).get(0);
        var allowed = filtered.inputs.get(0);
        assertEquals(List.of(ore), allowed.alternatives);
        assertEquals(2500, allowed.consumptionChance);
        assertEquals(4, allowed.plannedAmount(5, 0, true));
        assertEquals(recipe.successfulRouteSignature(), filtered.successfulRouteSignature());
        assertEquals(List.of(plate, ore), recipe.inputs.get(0).alternatives);
    }
}
