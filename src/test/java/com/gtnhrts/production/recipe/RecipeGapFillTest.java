package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class RecipeGapFillTest {
    private final ProductionQueue queue = new ProductionQueue();
    private final ItemKey raw = ItemKey.of("test:raw");
    private final ItemKey part = ItemKey.of("test:part");
    private final ItemKey output = ItemKey.of("test:product");
    private final QueueEntry row = new QueueEntry(output, null, 1);
    private final RecipeStep slow = recipe("slow", raw, 5, output, 500);
    private final RecipeStep fast = recipe("fast", raw, 1, output, 20);
    private final List<RecipeStep> recipes = new ArrayList<>(List.of(slow, fast));
    private final IRecipeSource source = key -> recipes.stream().filter(step -> step.primaryOutput.equals(key)).toList();
    private final BlockPos3 feet = new BlockPos3(0, 64, 0);
    private final List<WorldStation> stations = List.of(WorldStation.gtMachine(feet, "gt.recipe.bender", "Bender", 1, 11, -1));

    private RecipeStep recipe(String name, ItemKey input, int amount, ItemKey product, int ticks) {
        return new RecipeStep(name, RecipeStep.Kind.GT_MACHINE, "gt.recipe.bender", 1, -1, ticks,
                List.of(IngredientSpec.consumed(input, amount)), null, false, product, 1, List.of());
    }

    private String pin(RecipeStep recipe) { return PinnedRecipeSpec.encodeIndexedChoice(recipe); }

    private ProductionPlan preview(List<WorldStation> available, Map<String, String> pins) {
        return ProductionPlanner.planWithPreview(output, 1, true, Map.of(raw, 100), available,
                source, pins, null, feet, null, () -> false);
    }

    private Map<String, String> find(List<WorldStation> available) {
        var pins = queue.recipeSearchPins(row);
        return ProductionQueue.missingChoices(preview(available, pins), pins);
    }

    @Test void fillsOnlyMissingBranchesAndKeepsPatternsAndHandPicks() {
        var wire = ItemKey.of("test:wire");
        var root = recipe("selected", part, 1, output, 20);
        var intermediate = recipe("middle", wire, 1, part, 20);
        var pattern = recipe("saved", raw, 2, wire, 20);
        recipes.addAll(List.of(root, intermediate, pattern, recipe("other", raw, 1, wire, 20)));
        row.setRoutePin(output, pin(root));
        queue.pinRecipe(wire, pin(pattern));
        queue.setRequirePatterns(true);
        var saved = Map.copyOf(queue.patterns());
        assertFalse(saved.isEmpty());
        assertFalse(preview(stations, queue.getEffectivePinnedRecipes(row)).success);
        var choices = find(stations);
        assertEquals(Map.of(part.canonicalKey(), pin(intermediate)), choices);
        assertTrue(row.applyRecommendations(row.editVersion(), choices));
        assertTrue(queue.requiresPatterns());
        assertEquals(saved, queue.patterns());
        assertEquals(pin(root), queue.getEffectivePinnedRecipes(row).get(output.canonicalKey()));
        assertTrue(preview(stations, queue.getEffectivePinnedRecipes(row)).success);
    }

    @Test void missingMachineStillHasADiagnosticAfterFillingAnEmptyTree() {
        queue.setRequirePatterns(true);
        assertTrue(row.applyRecommendations(row.editVersion(), find(List.of())));
        var replay = preview(List.of(), queue.getEffectivePinnedRecipes(row));
        assertFalse(replay.success);
        assertTrue(replay.rootTree.isStationMissing());
        assertFalse(replay.routeStationShortfalls.isBlank());
        assertTrue(queue.patterns().isEmpty());
    }

    @Test void persistenceKeepsAutomaticChoicesReplaceableAndManualChoicesLocked() {
        queue.setRequirePatterns(true);
        assertTrue(row.applyRecommendations(row.editVersion(), find(stations)));
        row.setRoutePin(part, pin(recipe("manual", raw, 1, part, 20)));
        var restored = new ProductionQueue.SavedEntry(row).restore();
        assertNotNull(restored);
        assertEquals(row.automaticKeys(), restored.automaticKeys());
        assertTrue(restored.automaticKeys().contains(output.canonicalKey()));
        assertFalse(restored.automaticKeys().contains(part.canonicalKey()));
        assertEquals(queue.getEffectivePinnedRecipes(row), queue.getEffectivePinnedRecipes(restored));
    }
}
