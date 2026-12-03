package com.gtnhrts.recipe;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.gui.RtsTreeLayout;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies ProductionQueue mutations, NEI pinned-recipe overrides, hierarchical RecipeTreeNode generation
 * (both success and diagnostic failure trees), and non-overlapping RtsTreeLayout geometry.
 */
class ProductionQueueAndTreeTest {
    private static final ItemKey BRONZE_INGOT = ItemKey.of("gregtech:ingot_bronze", 0, "Bronze Ingot");
    private static final ItemKey BRONZE_PLATE = ItemKey.of("gregtech:plate_bronze", 0, "Bronze Plate");
    private static final ItemKey GT_HAMMER = ItemKey.of("gregtech:tool_hammer", ItemKey.WILDCARD_META, "Bronze Hammer");

    private static IRecipeSource plateRecipes() {
        Map<String, List<RecipeStep>> map = new LinkedHashMap<>();
        List<RecipeStep> list = new ArrayList<>();
        list.add(new RecipeStep(
                "gt:hammer:bronze_plate",
                RecipeStep.Kind.GT_MACHINE,
                "gt.recipe.hammer",
                1, -1, 60,
                Collections.singletonList(IngredientSpec.consumed(BRONZE_INGOT, 3)),
                Collections.emptyList(), false,
                BRONZE_PLATE, 2, Collections.emptyList()
        ));
        list.add(new RecipeStep(
                "craft:bronze_plate",
                RecipeStep.Kind.CRAFTING_3X3,
                "vanilla:crafting_table",
                0, -1, 1,
                Arrays.asList(
                        IngredientSpec.consumed(BRONZE_INGOT, 2),
                        IngredientSpec.tool(Collections.singletonList(GT_HAMMER), "Hammer")
                ),
                Collections.emptyList(), true,
                BRONZE_PLATE, 1, Collections.emptyList()
        ));
        map.put(BRONZE_PLATE.canonicalKey(), list);
        return target -> map.getOrDefault(target.canonicalKey(), Collections.emptyList());
    }

    @Test
    void queueAddMergeAdjustAndPinnedRecipeOverride() {
        ProductionQueue queue = new ProductionQueue();
        int i1 = queue.addOrIncrement(BRONZE_PLATE, null, 2);
        int i2 = queue.addOrIncrement(BRONZE_PLATE, null, 2);
        assertEquals(0, i1);
        assertEquals(0, i2, "Adding same item should merge into existing queue row");
        assertEquals(4, queue.getSelectedEntry().getCount());

        Map<ItemKey, Integer> stock = new LinkedHashMap<>();
        stock.put(BRONZE_INGOT, 12);
        stock.put(GT_HAMMER, 1);

        List<WorldStation> stations = Arrays.asList(
                WorldStation.gtMachine(new BlockPos3(2, 64, 0), "gt.recipe.hammer", "Steam Forge Hammer", 1, 102, -1),
                WorldStation.craftingStation(new BlockPos3(4, 64, 0), "Crafting Station")
        );

        // Default: prefers Steam Forge Hammer
        queue.replanAll(stock, stations, plateRecipes());
        ProductionPlan defaultPlan = queue.getSelectedEntry().getLastPlan();
        assertTrue(defaultPlan.success);
        assertEquals("gt.recipe.hammer", defaultPlan.stages.get(0).station.machineId);
        assertNotNull(defaultPlan.rootTree);
        assertEquals(1, defaultPlan.rootTree.children.size());

        // User pins Crafting Table directly from NEI recipe screen -> planner respects pin!
        queue.pinRecipe(BRONZE_PLATE, "vanilla:crafting_table");
        queue.replanAll(stock, stations, plateRecipes());
        ProductionPlan pinnedPlan = queue.getSelectedEntry().getLastPlan();
        assertTrue(pinnedPlan.success);
        assertEquals(StationType.CRAFTING_STATION, pinnedPlan.stages.get(0).station.type);
        assertEquals(4, pinnedPlan.stages.get(0).batches);
        assertEquals(2, pinnedPlan.rootTree.children.size(), "Crafting recipe tree has ingot + hammer children");

        // Verify RtsTreeLayout lays out parent + 2 children without horizontal overlap
        RtsTreeLayout.TreeVolume vol = RtsTreeLayout.layout(pinnedPlan.rootTree);
        assertEquals(3, vol.nodes.size());
        RtsTreeLayout.PositionedNode leftChild = vol.nodes.get(1);
        RtsTreeLayout.PositionedNode rightChild = vol.nodes.get(2);
        assertTrue(leftChild.x + leftChild.width <= rightChild.x,
                "Sibling tree nodes must never overlap horizontally");
    }

    @Test
    void failedPlanStillProducesDiagnosticTreeHighlightingMissingLeaves() {
        Map<ItemKey, Integer> emptyStock = Collections.emptyMap();
        List<WorldStation> stations = Collections.singletonList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Station")
        );

        ProductionPlan plan = ProductionPlanner.plan(BRONZE_PLATE, 2, emptyStock, stations, plateRecipes());
        assertFalse(plan.success);
        assertNotNull(plan.rootTree, "Failed plan must still include diagnostic RecipeTreeNode for RTS GUI");
        assertTrue(plan.rootTree.missing);
        assertFalse(plan.rootTree.children.isEmpty());
        boolean sawMissingLeaf = plan.rootTree.children.stream().anyMatch(c -> c.missing);
        assertTrue(sawMissingLeaf, "Diagnostic tree should flag missing base ingredients/tools in red");
    }

    @Test
    void resolvesWildcardMetaOreDictIntermediatesLikePlankWood() {
        ItemKey oakLog = ItemKey.of("minecraft:log", 0, "Oak Log");
        ItemKey oakPlank = ItemKey.of("minecraft:planks", 0, "Oak Planks");
        ItemKey anyPlank = ItemKey.of("minecraft:planks", ItemKey.WILDCARD_META, "Any Planks");
        ItemKey chest = ItemKey.of("minecraft:chest", 0, "Chest");

        List<RecipeStep> plankRecs = Collections.singletonList(new RecipeStep(
                "craft:oak_plank", RecipeStep.Kind.CRAFTING_2X2, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(oakLog, 1)),
                Collections.emptyList(), false, oakPlank, 4, Collections.emptyList()
        ));
        List<RecipeStep> chestRecs = Collections.singletonList(new RecipeStep(
                "craft:chest", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1,
                Collections.singletonList(IngredientSpec.consumed(anyPlank, 8)),
                Collections.emptyList(), true, chest, 1, Collections.emptyList()
        ));

        IRecipeSource src = target -> {
            if (oakPlank.matches(target)) return plankRecs;
            if (chest.matches(target)) return chestRecs;
            return Collections.emptyList();
        };

        Map<ItemKey, Integer> stock = Collections.singletonMap(oakLog, 2);
        List<WorldStation> stations = Collections.singletonList(
                WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Crafting Table")
        );

        ProductionPlan plan = ProductionPlanner.plan(chest, 1, stock, stations, src);
        assertTrue(plan.success, "Must recursively produce wildcard-meta OreDict plankWood from Oak Log: " + plan.summary);
        assertEquals(2, plan.stages.size());
        assertEquals(oakPlank, plan.stages.get(0).recipe.primaryOutput);
        assertEquals(chest, plan.stages.get(1).recipe.primaryOutput);
    }
}
