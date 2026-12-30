package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.production.recipe.ProductionPlan.MissingRequirement;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StagePlanningTest {
    private static final ItemKey ORE = ItemKey.of("test:ore");
    private static final ItemKey INGOT = ItemKey.of("test:ingot");
    private static final ItemKey TOOL = ItemKey.of("test:tool");

    private static RecipeStep smelting(int ticks) {
        return new RecipeStep("smelt", RecipeStep.Kind.SMELTING, "vanilla:furnace", 0, -1, ticks,
                Collections.singletonList(IngredientSpec.consumed(ORE, 1)), Collections.emptyList(),
                false, INGOT, 1, Collections.emptyList());
    }

    @Test
    void durationPreservesLongTotalsAndCapsOverclocksAtFour() {
        WorldStation machine = new WorldStation(new BlockPos3(0, 4, 0), StationType.GT_SINGLEBLOCK,
                "test:machine", "Machine", 10, -1, -1);
        assertEquals(2L * Integer.MAX_VALUE, StageMetrics.durationTicks(smelting(Integer.MAX_VALUE), null, 2));
        assertEquals(30L, StageMetrics.durationTicks(smelting(167), machine, 3));
        assertEquals(1L, StageMetrics.durationTicks(smelting(1), machine, 0));
        assertEquals(1L, StageMetrics.durationTicks(null, machine, 9));
    }

    @Test
    void oddBatchSplitPreservesInputsAndWaitsForBothFurnaces() {
        WorldStation first = WorldStation.vanillaFurnace(new BlockPos3(0, 4, 0));
        WorldStation second = WorldStation.vanillaFurnace(new BlockPos3(1, 4, 0));
        PlannedStage smelt = new PlannedStage(0, smelting(200), first, 5, 5,
                Collections.singletonMap(ORE, 5), Collections.emptyList());
        RecipeStep craft = new RecipeStep("craft", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, Collections.singletonList(IngredientSpec.consumed(INGOT, 5)),
                Collections.emptyList(), false, TOOL, 1, Collections.emptyList());
        PlannedStage consume = new PlannedStage(1, craft,
                WorldStation.craftingStation(new BlockPos3(2, 4, 0), "Table"), 1, 1,
                Collections.singletonMap(INGOT, 5), Collections.emptyList(), Collections.singleton(0));
        int[] bootstrapIndex = {0};

        List<PlannedStage> result = ParallelScheduler.split(Arrays.asList(smelt, consume),
                Arrays.asList(first, second), bootstrapIndex);

        assertEquals(3, result.size());
        assertEquals(3, result.get(0).batches);
        assertEquals(2, result.get(1).batches);
        assertEquals(5, result.get(0).consumedInputs.get(ORE) + result.get(1).consumedInputs.get(ORE));
        assertEquals(5, result.get(0).expectedOutputCount + result.get(1).expectedOutputCount);
        assertEquals(new HashSet<>(Arrays.asList(0, 1)), result.get(2).dependsOn);
        assertEquals(1, bootstrapIndex[0]);
        assertEquals(Collections.singleton(0), consume.dependsOn);
    }

    @Test
    void missingLeavesSumMaterialsButOnlyCountReusableToolsOnce() {
        RecipeTreeNode root = new RecipeTreeNode(INGOT, 1, 0, 0, null, null, 0, false, true, "",
                Arrays.asList(RecipeTreeNode.missingLeaf(ORE, 5, 2, false, "ore"),
                        RecipeTreeNode.missingLeaf(TOOL, 2, 0, true, "tool"),
                        RecipeTreeNode.missingLeaf(ORE, 4, 1, false, "ore"),
                        RecipeTreeNode.missingLeaf(TOOL, 1, 0, true, "tool"),
                        RecipeTreeNode.unverifiedLeaf(ORE, 10, 0, false)));

        List<MissingRequirement> missing = ProductionPlanner.collectLeafMissingRequirements(root);

        assertEquals(2, missing.size());
        assertEquals(ORE, missing.get(0).item);
        assertEquals(6, missing.get(0).missingCount);
        assertEquals(TOOL, missing.get(1).item);
        assertEquals(1, missing.get(1).missingCount);
        assertTrue(ProductionPlanner.collectLeafMissingRequirements(null).isEmpty());
    }

    @Test
    void materialSummaryUsesNetShortfallsAndLeavesSpecificReasonsIntact() {
        var first = RecipeTreeNode.missingLeaf(ORE, 4, 0, false, "").withAllocatedInputs(9, 5, 3);
        var second = RecipeTreeNode.missingLeaf(ORE, 7, 0, false, "");
        var pattern = RecipeTreeNode.missingLeaf(INGOT, 2, 0, false, PlanDiagnostics.missingPatternReason());
        var pin = RecipeTreeNode.missingLeaf(TOOL, 1, 0, false, PlanDiagnostics.unavailablePinReason());
        var root = RecipeTreeNode.kit(INGOT, 1, List.of(first, second, pattern, pattern, pin, pin));

        var gaps = ProductionPlanner.collectLeafMissingRequirements(root);
        assertEquals(11, gaps.get(0).missingCount);
        assertEquals("共缺 11", gaps.get(0).reason);
        assertEquals(first.statusNote, ProductionPlanner.collectLeafMissingRequirements(first).get(0).reason);
        assertTrue(gaps.get(1).missingPattern());
        assertTrue(gaps.get(2).unavailablePin());
    }

    @Test
    void cancellingAfterPreviewStopsTheSearchAndKeepsTheOriginalStock() {
        WorldStation furnace = WorldStation.vanillaFurnace(new BlockPos3(0, 4, 0));
        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(ORE, 5);
        AtomicBoolean cancelled = new AtomicBoolean();

        assertThrows(CancellationException.class, () -> ProductionPlanner.planWithPreview(
                INGOT, 5, true, stock, Collections.singletonList(furnace),
                item -> item.equals(INGOT) ? Collections.singletonList(smelting(200)) : Collections.emptyList(),
                Collections.emptyMap(), null, null, preview -> cancelled.set(true), cancelled::get));

        assertTrue(cancelled.get());
        assertEquals(Collections.singletonMap(ORE, 5), stock);
    }

    @Test void coldFurnacesDoNotWasteCoalOnTinyShards() {
        var ovens = java.util.stream.IntStream.range(0, 8)
                .mapToObj(i -> WorldStation.vanillaFurnace(new BlockPos3(i, 4, 0))).toList();
        for (int meta : new int[]{0, 1}) {
            for (int count : new int[]{2, 8, 9, 16, 31, 61, 64, 65, 72, 79, 128, 513}) {
                var stage = new PlannedStage(0, smelting(200), ovens.get(0), count, count,
                        Map.of(ORE, count), List.of());
                int fuels = (count + 7) / 8;
                var steps = ParallelScheduler.split(List.of(stage), ovens, null, Map.of(ItemKey.of("minecraft:coal", meta), fuels));
                assertEquals(Math.min(8, fuels), steps.size());
                assertEquals(count, steps.stream().mapToInt(step -> step.consumedInputs.get(ORE)).sum());
                assertEquals(count, steps.stream().mapToInt(step -> step.expectedOutputCount).sum());
                assertEquals(fuels, steps.stream().mapToInt(step -> (step.batches + 7) / 8).sum());
                assertEquals(steps.size(), steps.stream().map(step -> step.station.pos).distinct().count());
            }
        }
        var fast = new PlannedStage(0, smelting(100), ovens.get(0), 32, 32, Map.of(ORE, 32), List.of());
        var steps = ParallelScheduler.split(List.of(fast), ovens, null, Map.of(ItemKey.of("minecraft:coal", 0), 2));
        assertEquals(List.of(16, 16), steps.stream().map(step -> step.batches).toList());
    }
}
