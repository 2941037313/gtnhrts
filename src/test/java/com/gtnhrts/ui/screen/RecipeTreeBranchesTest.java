package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.planner.RecipeTreeSummary;
import com.gtnhrts.ui.planner.RtsTreeLayout;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the actual planner, branch layout and footer against the same order. */
class RecipeTreeBranchesTest {
    private static final ItemKey ORE = ItemKey.of("test:ore");
    private static final ItemKey WATER = ItemKey.of("test:water_cell");
    private static final ItemKey INGOT = ItemKey.of("test:ingot");
    private static final ItemKey POWDER = ItemKey.of("test:powder");
    private static final ItemKey OXYGEN = ItemKey.of("test:oxygen_cell");
    private static final ItemKey MIX = ItemKey.of("test:mix");
    private static final ItemKey PLATE = ItemKey.of("test:plate");
    private static final ItemKey PRODUCT = ItemKey.of("test:device");
    private static final Map<ItemKey, Integer> STOCK = Map.of(ORE, 1, WATER, 1, INGOT, 1);

    private static RecipeStep step(String id, int ticks, ItemKey output, ItemKey... inputs) {
        var kind = id.equals("vanilla:crafting_table") ? RecipeStep.Kind.CRAFTING_3X3 : RecipeStep.Kind.GT_MACHINE;
        return new RecipeStep("make-" + output.registryId, kind, id, kind == RecipeStep.Kind.GT_MACHINE ? 1 : 0,
                -1, ticks, Arrays.stream(inputs).map(item -> consumed(item, 1)).toList(),
                List.of(), false, output, 1, List.of());
    }

    private static ProductionPlan order(boolean electrolyzerInstalled) {
        // 1 + 2 -> 3, 3 + 4 -> 7. The longest step is on the deeper branch, not a direct child of 7.
        var one = step("gt.recipe.macerator", 300, POWDER, ORE);
        var two = step("gt.recipe.electrolyzer", 40 * 60 * 20, OXYGEN, WATER);
        var three = step("gt.recipe.mixer", 800, MIX, POWDER, OXYGEN);
        var four = step("gt.recipe.bender", 500, PLATE, INGOT);
        var seven = step("vanilla:crafting_table", 1, PRODUCT, MIX, PLATE);
        var options = Map.of(POWDER, List.of(one), OXYGEN, List.of(two), MIX, List.of(three),
                PLATE, List.of(four), PRODUCT, List.of(seven));
        var stations = new ArrayList<WorldStation>();
        stations.add(WorldStation.craftingStation(new BlockPos3(0, 64, 0), "Workbench"));
        for (var step : List.of(one, two, three, four)) {
            if (step == two && !electrolyzerInstalled) continue;
            int n = stations.size();
            stations.add(WorldStation.gtMachine(new BlockPos3(n, 64, 0), step.machineId, "Machine " + n, 1, n, -1));
        }
        return ProductionPlanner.plan(PRODUCT, 1, true, STOCK, stations,
                item -> options.getOrDefault(item, List.of()), Map.of(), null, null);
    }

    @Test void nestedJoinAndIndependentBranchHaveDifferentParentsAndLocateTheActualBottleneck() {
        var plan = order(true);
        assertTrue(plan.success, plan.summary);
        var summary = RecipeTreeSummary.from(plan);
        assertEquals(STOCK, summary.materials);
        assertEquals(Map.of(POWDER, 1, OXYGEN, 1, MIX, 1, PLATE, 1), summary.intermediates);
        assertEquals(5, summary.stations.size());
        assertTrue(summary.stations.stream().allMatch(s -> s.count() == 1 && !s.missing()));
        var slow = plan.stages.get(plan.timeline().bottleneck()).recipe;
        assertEquals(OXYGEN, slow.primaryOutput);
        for (int slot : new int[]{32, 36, 40}) {
            var tree = RtsTreeLayout.layout(plan.rootTree, Set.of(), false, slot);
            var seven = tree.find(PRODUCT, null);
            var three = tree.find(MIX, null);
            var four = tree.find(PLATE, null);
            var one = tree.find(POWDER, null);
            var two = tree.find(OXYGEN, slow);
            assertSame(seven, three.parent);
            assertSame(seven, four.parent);
            assertSame(three, one.parent);
            assertSame(three, two.parent);
            assertEquals(three.y, four.y);
            assertEquals(one.y, two.y);
            assertTrue(four.y < two.y);
            assertFalse(RtsTreeLayout.directLink(four, three));
            var view = new RtsTreeLayout.Viewport();
            view.fit(tree, 218, 174);
            for (var n : tree.nodes) {
                assertTrue(view.screenX(n.visualLeft()) >= 0 && view.screenX(n.x + n.width) <= 218);
                assertTrue(view.screenY(n.y) >= 0 && view.screenY(n.visualBottom()) <= 174);
                assertSame(n, view.hit(tree, view.screenX(n.centerX()), view.screenY(n.y + slot / 2)));
                if (n.hasProcess()) assertSame(n, view.hit(tree, view.screenX(n.processX()), view.screenY(n.processY())));
            }
            var folded = RtsTreeLayout.layout(plan.rootTree, Set.of(three.path), false, slot);
            assertNull(folded.find(OXYGEN, slow));
            assertEquals(four.path, folded.find(PLATE, null).path);
            assertNotNull(folded.find(INGOT, null));
            var folds = new HashSet<>(Set.of(seven.path, three.path, two.path, four.path));
            var hidden = RtsTreeLayout.layout(plan.rootTree, folds, false, slot);
            assertFalse(hidden.reveal(ItemKey.of("test:absent"), null, folds));
            assertTrue(hidden.reveal(OXYGEN, slow, folds));
            assertEquals(Set.of(four.path, two.path), folds);
            var visible = RtsTreeLayout.layout(plan.rootTree, folds, false, slot);
            assertTrue(visible.find(OXYGEN, slow).collapsed);
            assertTrue(visible.find(PLATE, null).collapsed);
        }
    }

    @Test void missingElectrolyzerRemainsSelectableWithoutLosingInstalledSiblingsOrWorkbench() {
        var plan = order(false);
        assertFalse(plan.success);
        var tree = RtsTreeLayout.layout(plan.rootTree);
        var summary = RecipeTreeSummary.from(plan);
        var absent = summary.stations.stream().filter(RecipeTreeSummary.StationUse::missing).toList();
        assertEquals(1, absent.size());
        assertEquals(OXYGEN, absent.get(0).recipe().primaryOutput);
        assertEquals(0, absent.get(0).count());
        assertEquals(4, summary.stations.stream().filter(s -> !s.missing()).count());
        assertTrue(summary.stations.stream().anyMatch(s -> s.recipe().kind == RecipeStep.Kind.CRAFTING_3X3));
        assertTrue(tree.find(OXYGEN, null).data.isStationMissing());
        assertFalse(tree.find(PLATE, null).data.isStationMissing());
        var shelf = new RecipeShelf(summary);
        shelf.layout(new CommanderBounds(28, 240, 224, 86), 44);
        var machines = shelf.groups.stream().filter(g -> g.kind == RecipeShelf.Kind.STATIONS).findFirst().orElseThrow();
        assertEquals(1, machines.visible());
        var box = machines.bounds();
        for (int i = 0; i < machines.cells.size(); i++) {
            assertEquals(i, machines.first());
            var cell = machines.cells.get(i);
            var node = tree.find(cell.item(), cell.use().recipe());
            assertNotNull(node);
            assertEquals(cell.use().missing(), node.data.isStationMissing());
            assertTrue(shelf.wheel(box.cx(), box.cy(), -120));
        }
        assertEquals(machines.cells.size() - 1, machines.first());
        assertTrue(shelf.wheel(box.cx(), box.cy(), 1200));
        assertEquals(0, machines.first());
        assertTrue(shelf.groups.stream().allMatch(group -> group.first() == 0));
    }
}
