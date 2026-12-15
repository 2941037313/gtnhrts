package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/** 覆盖基础电弧炉订单里分开用钢的机器外壳和钢板。 */
class IndustrialFurnacePlanningTest {
    private static final String BRICK = "gt.recipe.primitiveblastfurnace";
    private static final String ELECTRIC = "gt.recipe.blastfurnace";
    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot");
    private static final ItemKey COAL = ItemKey.of("minecraft:coal", 1);
    private static final ItemKey STEEL = new ItemKey("gregtech:gt.metaitem.01", 11305, "Steel", Set.of("ingotSteel"));
    private static final ItemKey IRON_DUST = new ItemKey("gregtech:gt.metaitem.01", 2032, "Iron dust", Set.of("dustIron"));
    private static final ItemKey CARBON = ItemKey.of("test:carbon");
    private static final ItemKey OXYGEN = ItemKey.fluid("oxygen");
    private static final ItemKey HULL = ItemKey.of("test:lv_hull");
    private static final ItemKey ARC = ItemKey.of("test:arc_furnace");
    private static final Map<ItemKey, Integer> STOCK = Map.of(
            IRON, 16, COAL, 64, IRON_DUST, 16, CARBON, 16, OXYGEN, 16000);

    private final Map<ItemKey, List<RecipeStep>> recipes = new LinkedHashMap<>();
    private final List<WorldStation> stations = new ArrayList<>(List.of(
            WorldStation.gtMachine(new BlockPos3(1, 64, 1), BRICK, "Brick", 0, 140, -1)));
    private final IRecipeSource source = key -> recipes.getOrDefault(key, List.of());
    private final RecipeStep brick = add("brick", BRICK, STEEL, consumed(IRON, 1), consumed(COAL, 4));
    private final RecipeStep electric = add("electric", ELECTRIC, STEEL,
            consumed(IRON_DUST, 1), consumed(CARBON, 1), consumed(OXYGEN, 1000), IngredientSpec.circuit(11));

    @BeforeAll
    static void initializeStackLookup() {
        ProductionPlanner.estimateMaxStackSize(IRON);
    }

    private RecipeStep add(String id, String machine, ItemKey output, IngredientSpec... inputs) {
        boolean ebf = machine.equals(ELECTRIC);
        RecipeStep.Kind kind = machine.equals("vanilla:crafting_table")
                ? RecipeStep.Kind.CRAFTING_2X2 : RecipeStep.Kind.GT_MACHINE;
        RecipeStep recipe = new RecipeStep(id, kind, machine, ebf ? 2 : 0, ebf ? 11 : -1, ebf ? 1000 : 0,
                false, false, 20, Arrays.asList(inputs), List.of(), false, output, 1, List.of());
        recipes.computeIfAbsent(output, ignored -> new ArrayList<>()).add(recipe);
        return recipe;
    }

    private void install(int tier, int heat, boolean fluidInput) {
        stations.add(WorldStation.gtMultiblock(new BlockPos3(2, 64, 1), ELECTRIC, "EBF", tier, 1000, heat, false,
                List.of(), List.of(new BlockPos3(2, 64, 2)), List.of(new BlockPos3(2, 64, 3)),
                fluidInput ? List.of(new BlockPos3(3, 64, 2)) : List.of(), List.of()));
    }

    private void addOrder() {
        add("hull", "vanilla:crafting_table", HULL, consumed(STEEL, 8));
        add("arc", "vanilla:crafting_table", ARC, consumed(HULL, 1), consumed(STEEL, 3));
    }

    private ProductionPlan plan(ItemKey item, int count, Map<ItemKey, Integer> stock) {
        return ProductionPlanner.plan(item, count, true, stock, stations, source, Map.of());
    }

    @Test
    void prefersIndustrialInThePreviewAndTheExecutableOrder() {
        install(2, 1801, true);
        addOrder();
        List<ProductionPlan> previews = new ArrayList<>();
        ProductionPlan plan = ProductionPlanner.planWithPreview(ARC, 1, true, STOCK, stations, source, Map.of(),
                null, null, previews::add, () -> false);
        assertTrue(plan.success, plan.summary);
        assertSame(electric, previews.get(0).rootTree.children.get(0).children.get(0).recipe);
        assertSame(electric, previews.get(0).rootTree.children.get(1).recipe);
        assertEquals(11, plan.stages.stream().filter(s -> s.recipe.machineId.equals(ELECTRIC)).mapToInt(s -> s.batches).sum());
        assertTrue(plan.stages.stream().noneMatch(s -> s.recipe.machineId.equals(BRICK)));
        assertSame(electric, plan(STEEL, 8, STOCK).rootTree.recipe);
    }

    @Test
    void respectsExplicitBrickChoiceAndFallsBackWhenIndustrialCannotRun() {
        assertSame(brick, plan(STEEL, 1, STOCK).rootTree.recipe);
        install(1, 1801, true);
        install(2, 999, true);
        install(2, 1801, false);
        assertSame(brick, plan(STEEL, 1, STOCK).rootTree.recipe);
        install(2, 1801, true);
        assertSame(brick, plan(STEEL, 1, Map.of(IRON, 1, COAL, 4)).rootTree.recipe);
        Map<String, String> pins = Map.of(STEEL.canonicalKey(), PinnedRecipeSpec.encodeIndexedChoice(brick));
        ProductionPlan pinned = ProductionPlanner.plan(STEEL, 1, true, STOCK, stations, source, pins);
        assertTrue(pinned.success);
        assertSame(brick, pinned.rootTree.recipe);
    }

    @Test
    void mixedBatchesDoNotPinTheFirstFurnaceForAllSubsequentSteps() {
        install(2, 1801, true);
        addOrder();
        Map<ItemKey, Integer> stock = Map.of(IRON_DUST, 8, CARBON, 8, OXYGEN, 8000, IRON, 3, COAL, 12);
        ProductionPlan plan = plan(ARC, 1, stock);
        assertTrue(plan.success, plan.summary);
        Map<String, String> hints = new LinkedHashMap<>();
        PlanDiagnostics.collectDiagnosticGuidedPins(plan.rootTree, hints);
        assertFalse(hints.containsKey(STEEL.canonicalKey()));
        assertTrue(ProductionPlanner.plan(ARC, 1, true, stock, stations, source, hints).success);
    }

    @Test
    void replayKeepsSeparateFurnaceChoicesForDifferentBatchSizes() {
        install(2, 1801, true);
        addOrder();
        Map<ItemKey, Integer> stock = Map.of(IRON_DUST, 8, CARBON, 8, OXYGEN, 8000, IRON, 3, COAL, 12);
        ProductionPlan plan = plan(ARC, 1, stock);
        assertTrue(plan.success, plan.summary);
        PlanDiagnostics.Replay selected = PlanDiagnostics.replaySource(plan.rootTree);
        assertTrue(selected.stillAvailable(source));
        assertEquals(ELECTRIC, selected.preferred(STEEL, 8, 0).machineId);
        assertEquals(BRICK, selected.preferred(STEEL, 3, 8).machineId);
        recipes.get(STEEL).remove(electric);
        assertFalse(selected.stillAvailable(source));
    }

    @Test
    void equalSizeBatchesCanUseDifferentFurnacesAndKeepAllocationOrder() {
        RecipeTreeNode first = new RecipeTreeNode(STEEL, 4, 0, 4, electric, null, 4,
                false, false, "", List.of());
        RecipeTreeNode second = new RecipeTreeNode(STEEL, 4, 0, 4, brick, null, 4,
                false, false, "", List.of());
        RecipeStep parent = add("order", "vanilla:crafting_table", ARC,
                IngredientSpec.consumedAny(List.of(STEEL, IRON), 4, "metal"), consumed(STEEL, 4));
        RecipeTreeNode order = new RecipeTreeNode(ARC, 1, 0, 1, parent, null, 1,
                false, false, "", List.of(first, second));
        PlanDiagnostics.Replay selected = PlanDiagnostics.replaySource(order);
        assertEquals(ELECTRIC, selected.preferred(STEEL, 4, 0).machineId);
        assertEquals(BRICK, selected.preferred(STEEL, 4, 4).machineId);
        RecipeStep narrowed = selected.findRecipesProducing(ARC).get(0);
        assertEquals(1, narrowed.inputs.get(0).alternatives.size());
        assertSame(narrowed.inputs.get(1), selected.allocationOrder(narrowed).get(0));
        assertEquals(2, parent.inputs.get(0).alternatives.size());
    }

    @Test
    void renumberingAnIndexedRecipeKeepsTheHintButChangingAnInputInvalidatesIt() {
        String table = "vanilla:crafting_table";
        add("craft:45:planks", table, HULL, consumed(IRON, 1));
        PlanDiagnostics.Replay saved = PlanDiagnostics.replaySource(plan(HULL, 1, STOCK).rootTree);
        recipes.get(HULL).clear();
        add("craft:7:planks", table, HULL, consumed(IRON, 1));
        assertTrue(saved.stillAvailable(source));
        recipes.get(HULL).clear();
        add("craft:7:planks", table, HULL, consumed(IRON, 2));
        assertFalse(saved.stillAvailable(source));
    }

    @Test
    void completePreviewIsReplayedWhenThePrecomputedIndexMissesABranch() {
        install(2, 1801, true);
        addOrder();
        IRecipeSource incomplete = new IRecipeSource() {
            @Override
            public List<RecipeStep> findRecipesProducing(ItemKey key) {
                return source.findRecipesProducing(key);
            }

            @Override
            public ReachabilityMap computeReachability(Map<ItemKey, Integer> stock, List<WorldStation> machines) {
                return new ReachabilityMap(Map.of(STEEL.canonicalKey(), 1), Map.of());
            }
        };
        List<ProductionPlan> previews = new ArrayList<>();
        ProductionPlan plan = ProductionPlanner.planWithPreview(ARC, 1, true, STOCK, stations, incomplete, Map.of(),
                null, null, previews::add, () -> false);
        assertFalse(previews.get(0).rootTree.missing);
        assertTrue(plan.success, plan.summary);
        assertTrue(plan.missing.isEmpty());
        assertTrue(plan.stages.stream().anyMatch(s -> s.recipe.primaryOutput.equals(HULL)));
        assertFalse(ProductionPlanner.plan(ARC, 1, true, Map.of(), stations, incomplete, Map.of()).success);
    }

    @Test
    void unresolvedPlanCannotInventAMissingHullFromACompleteBranch() {
        install(2, 1801, true);
        addOrder();
        ProductionPlan complete = plan(ARC, 1, STOCK);
        assertTrue(complete.success, complete.summary);
        ProductionPlan unresolved = PlanDiagnostics.failure(ARC, 1, 1, true, STOCK, complete.rootTree);
        assertFalse(unresolved.success);
        assertTrue(unresolved.rootTree.hasUnverifiedBranch);
        assertTrue(unresolved.missing.isEmpty());
        assertTrue(unresolved.routeMaterialShortfalls.isEmpty());
        assertFalse(unresolved.summary.contains(HULL.displayName));
        assertFalse(unresolved.routeDiagnosticNote.isEmpty());
        assertTrue(unresolved.stages.isEmpty());
    }
}
