package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static com.gtnhrts.production.recipe.IngredientSpec.consumedAny;
import static org.junit.jupiter.api.Assertions.*;

class RecursivePlanningReliabilityTest {
    private static final ItemKey ROOT = ItemKey.of("test:assembly");
    private static final ItemKey FRAME = ItemKey.of("test:frame");
    private static final ItemKey CORE = ItemKey.of("test:core");
    private static final ItemKey STRIP = ItemKey.of("test:strip");
    private static final ItemKey COPPER = ItemKey.of("test:copper");
    private static final ItemKey TIN = ItemKey.of("test:tin");
    private static final ItemKey ZINC = ItemKey.of("test:zinc");
    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();
    private final IRecipeSource source = item -> recipes.getOrDefault(item, List.of());

    private RecipeStep add(RecipeStep step) {
        recipes.computeIfAbsent(step.primaryOutput, ignored -> new ArrayList<>()).add(step);
        return step;
    }

    private RecipeStep craft(String id, ItemKey out, IngredientSpec... inputs) {
        return add(new RecipeStep(id, RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table", 0, -1, 1,
                List.of(inputs), List.of(), false, out, 1, List.of()));
    }

    private RecipeSearch search(Map<ItemKey, Integer> stock) {
        return new RecipeSearch(stock, List.of(), source, Map.of(), null, null, () -> false);
    }

    // 直接验证执行搜索，不能靠缺料树的二次重放把首次搜索的错误掩盖掉。
    private ProductionPlan solve(Map<ItemKey, Integer> stock) {
        var search = search(stock);
        var tree = search.solve(ROOT, 1);
        assertNotNull(tree, search::limitReason);
        return search.finishPlan(ROOT, 1, tree, null, stock, List.of(), source);
    }

    @Test void laterSiblingCanReopenANestedRecipeWithoutLeakingStagesOrStock() {
        craft("assemble", ROOT, consumed(CORE, 1), consumed(FRAME, 1));
        craft("core", CORE, consumed(STRIP, 1));
        var cheap = craft("cheap", STRIP, consumed(COPPER, 1));
        craft("spare", STRIP, consumed(TIN, 2));
        craft("frame", FRAME, consumed(COPPER, 1));
        var stock = Map.of(COPPER, 1, TIN, 2);
        var plan = solve(stock);
        assertEquals(stock, plan.baseResourcesUsed);
        assertEquals(List.of("spare", "frame", "core", "assemble"),
                plan.stages.stream().map(s -> s.recipe.recipeId).toList());
        assertTrue(plan.stages.get(1).dependsOn.isEmpty());
        assertEquals(Set.of(0), plan.stages.get(2).dependsOn);
        assertEquals(Set.of(1, 2), plan.stages.get(3).dependsOn);
        var locked = new RecipeSearch(stock, List.of(), source,
                Map.of(STRIP.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(cheap)), null, null, () -> false);
        assertNull(locked.solve(ROOT, 1));
    }

    @Test void repeatedSubtreeMayUseDifferentRecipesAtDifferentOccurrences() {
        craft("assemble", ROOT, consumed(CORE, 1), consumed(CORE, 1), consumed(FRAME, 1));
        craft("cheap", CORE, consumed(COPPER, 1));
        craft("spare", CORE, consumed(TIN, 2));
        craft("frame", FRAME, consumed(COPPER, 1));
        var stock = Map.of(COPPER, 2, TIN, 2);
        var plan = solve(stock);
        assertEquals(stock, plan.baseResourcesUsed);
        assertEquals(List.of("cheap", "spare", "frame", "assemble"),
                plan.stages.stream().map(s -> s.recipe.recipeId).toList());
    }

    @Test void twoFlexibleSlotsCanBacktrackPastALocallyValidStockChoice() {
        craft("assemble", ROOT, consumedAny(List.of(COPPER, TIN), 1, "coil"),
                consumedAny(List.of(COPPER, ZINC), 1, "contact"));
        var stock = Map.of(COPPER, 1, TIN, 1);
        var plan = solve(stock);
        assertEquals(stock, plan.baseResourcesUsed);
        assertEquals(TIN, plan.rootTree.children.get(0).item);
        assertEquals(COPPER, plan.rootTree.children.get(1).item);
    }

    @Test void splitCraftedAlternativesUseAllThreeAndTwoWithoutLosingTheLastUnit() {
        craft("assemble", ROOT, consumedAny(List.of(CORE, STRIP), 5, "metal"));
        craft("core", CORE, consumed(COPPER, 1));
        craft("strip", STRIP, consumed(TIN, 1));
        var stock = Map.of(COPPER, 3, TIN, 2);
        var plan = solve(stock);
        assertEquals(stock, plan.baseResourcesUsed);
        assertEquals(Map.of(CORE, 3, STRIP, 2), plan.stages.get(2).consumedInputs);
        assertEquals(Set.of(0, 1), plan.stages.get(2).dependsOn);
        assertNull(search(Map.of(COPPER, 3, TIN, 1)).solve(ROOT, 1));
    }

    @Test void ancestorCheckDoesNotSuppressAByproductNeededByAnotherSlot() {
        add(new RecipeStep("core-and-strip", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(consumed(COPPER, 1)), List.of(), false, CORE, 1,
                List.of(new RecipeStep.ItemAmount(STRIP, 1))));
        craft("assemble", ROOT, consumed(CORE, 1), consumed(STRIP, 1));
        var plan = solve(Map.of(COPPER, 1));
        assertEquals(Map.of(COPPER, 1), plan.baseResourcesUsed);
        assertEquals(Set.of(0), plan.stages.get(1).dependsOn);
        assertNull(search(Map.of()).solve(ROOT, 1));
    }

    @Test void boundedInputChanceIsNotEliminatedBeforeARealAttempt() {
        var machine = WorldStation.gtMachine(new BlockPos3(1, 65, 0), "gt.recipe.bender", "Press", 2, 2, -1);
        add(new RecipeStep("press", RecipeStep.Kind.GT_MACHINE, machine.machineId, 1, -1, 1,
                List.of(consumed(COPPER, 1), consumed(TIN, 1).withConsumptionChance(1000)),
                List.of(), false, ROOT, 1, List.of()));
        var search = new RecipeSearch(Map.of(COPPER, 10, TIN, 2), List.of(machine), source, Map.of(), null, null, () -> false);
        assertNotNull(search.solve(ROOT, 10));
    }

    @Test void cyclicDetourCannotUseTheOrdersExistingOutputAsRawMaterial() {
        craft("assemble", ROOT, consumed(CORE, 1));
        craft("loop", CORE, consumed(ROOT, 1));
        assertNull(search(Map.of(ROOT, 2)).solve(ROOT, 1));
        craft("forward", CORE, consumed(TIN, 1));
        var plan = solve(Map.of(ROOT, 2, TIN, 1));
        assertEquals(Map.of(TIN, 1), plan.baseResourcesUsed);
    }

    @Test void prependingTransportCellsMovesBothSetsOfExplicitDependencies() {
        var main = craft("main", ROOT, consumed(CORE, 1));
        var cell = craft("cell", STRIP, consumed(TIN, 1));
        var stages = new ArrayList<>(List.of(raw(main, Set.of()), raw(main, Set.of(0)),
                raw(cell, Set.of()), raw(cell, Set.of(2))));
        assertEquals(2, RecipeSearch.prependBootstrap(stages, 2));
        assertSame(cell, stages.get(0).recipe);
        assertSame(main, stages.get(2).recipe);
        assertEquals(Set.of(0), stages.get(1).explicitDeps);
        assertEquals(Set.of(2), stages.get(3).explicitDeps);
    }

    private static RecipeSearch.RawStage raw(RecipeStep recipe, Set<Integer> dependencies) {
        return new RecipeSearch.RawStage(recipe, null, 1, 1, Map.of(), Map.of(), List.of(), dependencies);
    }

    @Test void aRecipeCanUseASiblingsByproductEvenWhenListedFirstAndAbsentFromReachability() {
        add(new RecipeStep("core-and-strip", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1, List.of(consumed(COPPER, 1)), List.of(), false, CORE, 1,
                List.of(new RecipeStep.ItemAmount(STRIP, 1))));
        craft("assemble", ROOT, consumed(STRIP, 1), consumed(CORE, 1));
        var stock = Map.of(COPPER, 1);
        var reach = new ReachabilityMap(Map.of(COPPER.canonicalKey(), 0, CORE.canonicalKey(), 1), Map.of());
        var search = new RecipeSearch(stock, List.of(), source, Map.of(), reach, null, () -> false);
        var result = search.solve(ROOT, 1);
        assertNotNull(result);
        var plan = search.finishPlan(ROOT, 1, result, null, stock, List.of(), source);
        assertEquals(2, plan.stages.size());
        assertEquals(stock, plan.baseResourcesUsed);
        assertEquals(Map.of(CORE, 1, STRIP, 1), plan.stages.get(1).consumedInputs);
        assertEquals(List.of(STRIP, CORE), result.children.stream().map(child -> child.item).toList());
        assertEquals(1, result.children.get(0).fromEarlierStages);
        var pins = new LinkedHashMap<String, String>();
        PlanDiagnostics.collectDiagnosticGuidedPins(result, pins);
        var pinned = new RecipeSearch(stock, List.of(), source, pins, null, null, () -> false);
        assertNotNull(pinned.solve(ROOT, 1));
        var replay = new RecipeSearch(stock, List.of(), PlanDiagnostics.replaySource(result), pins, null, null, () -> false);
        var replayed = replay.solveSelectedRoute(ROOT, 1);
        assertNotNull(replayed);
        assertEquals(List.of(STRIP, CORE), replayed.children.stream().map(child -> child.item).toList());
        assertEquals(1, replayed.children.get(0).fromEarlierStages);
    }

    @Test void theOnlyFeasibleToolCanAppearAfterSixUnavailableMaterials() {
        var tools = new ArrayList<ItemKey>();
        for (int i = 0; i < 7; i++) tools.add(ItemKey.of("test:file_" + i));
        craft("assemble", ROOT, IngredientSpec.tool(tools, "files"), consumed(COPPER, 1));
        craft("file", tools.get(6), consumed(TIN, 1));
        var plan = solve(Map.of(COPPER, 1, TIN, 1));
        assertEquals(List.of(tools.get(6)), plan.stages.get(1).requiredTools);
        assertEquals(Set.of(0), plan.stages.get(1).dependsOn);
    }

    @Test void hittingTheDepthBoundIsNotEvidenceThatAnItemIsUncraftable() {
        craft("assembly", ROOT, consumed(CORE, 1));
        craft("core", CORE, consumed(FRAME, 1));
        craft("frame", FRAME, consumed(STRIP, 1));
        craft("strip", STRIP, consumed(COPPER, 1));
        var stock = Map.of(COPPER, 1);
        var bounded = search(stock);
        assertNull(bounded.solveShortRoute(ROOT, 1, 2));
        assertTrue(bounded.wasTruncated());
        assertEquals(4, solve(stock).stages.size());
    }
}
