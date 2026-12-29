package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class RecipeOptimizerTest {
    private final ProductionQueue queue = new ProductionQueue();
    private final RecipeOptimizer search = new RecipeOptimizer();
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

    private RecipeOptimizer.Input capture(IRecipeSource index) {
        return RecipeOptimizer.Input.capture(queue, row, Map.of(raw, 100), stations, index, null, feet);
    }

    private String pin(RecipeStep recipe) { return PinnedRecipeSpec.encodeIndexedChoice(recipe); }

    private void baseline() {
        queue.setRequirePatterns(true);
        assertTrue(row.applyRecommendations(row.editVersion(), Map.of(output.canonicalKey(), pin(slow))));
        assertTrue(capture(source).plan(queue.getEffectivePinnedRecipes(row), () -> false).success);
    }

    private void await() throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (search.running() && System.nanoTime() < end) Thread.sleep(5);
        assertFalse(search.running());
        assertFalse(search.failed());
    }

    @AfterEach void close() { search.cancel(); }

    @Test void fillsOnlyMissingBranchesAndKeepsPatternsAndHandPicks() throws Exception {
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
        var input = capture(source);
        assertFalse(input.plan(input.pins(), () -> false).success);
        search.start(input, false, () -> false);
        await();
        assertNotNull(search.result());
        assertEquals(Map.of(part.canonicalKey(), pin(intermediate)), search.result().choices());
        assertTrue(search.apply(row, search.result()));
        assertTrue(queue.requiresPatterns());
        assertEquals(saved, queue.patterns());
        assertEquals(pin(root), queue.getEffectivePinnedRecipes(row).get(output.canonicalKey()));
        assertTrue(input.plan(queue.getEffectivePinnedRecipes(row), () -> false).success);
    }

    @Test void missingMachineStillHasADiagnosticAfterFillingAnEmptyTree() throws Exception {
        queue.setRequirePatterns(true);
        var input = RecipeOptimizer.Input.capture(queue, row, Map.of(raw, 10), List.of(), source, null, feet);
        search.start(input, false, () -> false);
        await();
        assertTrue(search.apply(row, search.result()));
        var replay = input.plan(queue.getEffectivePinnedRecipes(row), () -> false);
        assertFalse(replay.success);
        assertTrue(replay.rootTree.isStationMissing());
        assertFalse(replay.routeStationShortfalls.isBlank());
        assertTrue(queue.patterns().isEmpty());
    }

    @Test void cheaperParentCannotSilentlyDropAHandPickedChild() throws Exception {
        var root = recipe("root", part, 1, output, 500);
        var child = recipe("child", raw, 2, part, 20);
        recipes.addAll(List.of(root, child));
        queue.setRequirePatterns(true);
        row.setRoutePin(part, pin(child));
        assertTrue(row.applyRecommendations(row.editVersion(), Map.of(output.canonicalKey(), pin(root))));
        search.start(capture(source), true, () -> false);
        await();
        assertTrue(search.compared() > 0);
        assertNull(search.result());
    }

    @Test void changingMethodRejectsPreviouslyComputedProposal() throws Exception {
        baseline();
        search.start(capture(source), true, () -> false);
        await();
        var result = search.result();
        assertNotNull(result);
        row.selectRecipe(output, pin(slow));
        assertFalse(search.apply(row, result));
        assertEquals(pin(slow), queue.recipeForRepeat(row));
    }

    @Test void firstComparisonUsesPricesBeforeSpendingTheReplayBudget() throws Exception {
        baseline();
        recipes.add(1, recipe("waste", raw, 9, output, 900));
        var costs = RecipeCostGraph.build(recipes, stations);
        var priced = new IRecipeSource() {
            public List<RecipeStep> findRecipesProducing(ItemKey target) { return source.findRecipesProducing(target); }
            public RecipeCostGraph costGraph(List<WorldStation> available) { return costs; }
        };
        search.start(capture(priced), true, () -> false, 1, RecipeOptimizer.MILLIS);
        await();
        assertEquals(1, search.compared());
        assertNotNull(search.result());
        assertEquals(pin(fast), search.result().choices().get(output.canonicalKey()));
    }

    @Test void cheaperReplayIsImmutableAndRequiresExplicitApply() throws Exception {
        baseline();
        search.start(capture(source), true, () -> false);
        await();
        var result = search.result();
        assertNotNull(result);
        assertTrue(result.after().ticks() < result.before().ticks());
        assertTrue(result.after().materials() < result.before().materials());
        assertThrows(UnsupportedOperationException.class, () -> result.choices().clear());
        assertEquals(pin(slow), queue.recipeForRepeat(row));
        assertTrue(search.apply(row, result));
        assertEquals(pin(fast), queue.recipeForRepeat(row));
        assertFalse(search.apply(row, result));
    }

    @Test void handSelectedRouteCannotBeReplaced() throws Exception {
        baseline();
        row.setRoutePin(output, pin(slow));
        search.start(capture(source), true, () -> false);
        await();
        assertEquals(0, search.compared());
        assertNull(search.result());
    }

    @Test void infeasibleAndMoreExpensiveAlternativesAreRejected() throws Exception {
        baseline();
        recipes.remove(fast);
        recipes.add(recipe("too much", raw, 10, output, 600));
        recipes.add(recipe("missing", part, 1, output, 10));
        search.start(capture(source), true, () -> false);
        await();
        assertEquals(2, search.compared());
        assertNull(search.result());
    }

    @Test void changingCountEvenBackToOriginalRejectsOldProposal() throws Exception {
        baseline();
        search.start(capture(source), true, () -> false);
        await();
        var result = search.result();
        assertNotNull(result);
        row.setCount(2);
        row.setCount(1);
        assertFalse(search.apply(row, result));
        assertEquals(pin(slow), queue.recipeForRepeat(row));
    }

    @Test void comparesAtMostFortyEightVariants() throws Exception {
        baseline();
        for (int i = 6; i < 80; i++) recipes.add(recipe("variant" + i, raw, i, output, 500));
        search.start(capture(source), true, () -> false, 5000, 10000);
        await();
        assertEquals(48, search.compared());
    }

    @Test void cancellationDiscardsLateWorkAndNextGenerationStillRuns() throws Exception {
        baseline();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var daemon = new AtomicBoolean();
        IRecipeSource delayed = key -> {
            daemon.set(Thread.currentThread().isDaemon());
            started.countDown();
            try { release.await(2, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            return source.findRecipesProducing(key);
        };
        search.start(capture(delayed), true, () -> false);
        assertTrue(started.await(2, TimeUnit.SECONDS));
        search.cancel();
        assertFalse(search.running());
        assertTrue(daemon.get());
        release.countDown();
        search.start(capture(source), true, () -> true);
        await();
        assertNull(search.result());
        search.start(capture(source), true, () -> false);
        await();
        assertNotNull(search.result());
    }

    @Test void cannotApplyAfterWorldChangeEvenWhenSearchAlreadyFinished() throws Exception {
        baseline();
        var obsolete = new AtomicBoolean();
        search.start(capture(source), true, obsolete::get);
        await();
        var proposal = search.result();
        assertNotNull(proposal);
        obsolete.set(true);
        assertNull(search.result());
        assertFalse(search.apply(row, proposal));
        assertEquals(pin(slow), queue.recipeForRepeat(row));
    }

    @Test void persistenceKeepsAutomaticChoicesReplaceableAndManualChoicesLocked() {
        baseline();
        row.setRoutePin(part, pin(recipe("manual", raw, 1, part, 20)));
        var restored = new ProductionQueue.SavedEntry(row).restore();
        assertNotNull(restored);
        assertEquals(row.automaticKeys(), restored.automaticKeys());
        assertTrue(restored.automaticKeys().contains(output.canonicalKey()));
        assertFalse(restored.automaticKeys().contains(part.canonicalKey()));
        assertEquals(queue.getEffectivePinnedRecipes(row), queue.getEffectivePinnedRecipes(restored));
    }

    @Test void wallClockDeadlineDoesNotWaitForBlockedSource() throws Exception {
        baseline();
        var latch = new CountDownLatch(1);
        long begin = System.nanoTime();
        search.start(capture(key -> {
            try { latch.await(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            return source.findRecipesProducing(key);
        }), true, () -> false, 48, 70);
        await();
        latch.countDown();
        assertTrue(search.expired());
        assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(2));
        assertNull(search.result());
    }
}
