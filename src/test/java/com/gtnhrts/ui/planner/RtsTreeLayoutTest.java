package com.gtnhrts.ui.planner;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.planner.RtsTreeLayout.PositionedNode;
import com.gtnhrts.ui.planner.RtsTreeLayout.TreeVolume;
import com.gtnhrts.ui.planner.RtsTreeLayout.Viewport;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RtsTreeLayoutTest {
    private static RecipeTreeNode node(String name, RecipeTreeNode... children) {
        return new RecipeTreeNode(ItemKey.of("test:" + name), 1, 0, 0, null, null, 0,
                false, false, "", List.of(children));
    }

    @Test
    void compactBranchesKeepTheirOwnParentsAndBounds() {
        TreeVolume tree = RtsTreeLayout.layout(node("machine",
                node("motor", node("rod"), node("wire"), node("cable")),
                node("circuit", node("board")), node("frame")));
        PositionedNode root = tree.nodes.get(0);
        assertEquals(0, root.centerX());
        assertEquals(3, tree.getDepth());
        assertEquals(tree.nodes.stream().mapToInt(n -> n.x).min().orElseThrow(), tree.getMinLeft());
        assertEquals(tree.nodes.stream().mapToInt(n -> n.x + n.width).max().orElseThrow(), tree.getMaxRight());
        for (PositionedNode n : tree.nodes) {
            if (n == root) continue;
            assertEquals(n.path.substring(0, n.path.lastIndexOf('/')), n.parent.path);
            assertEquals(RtsTreeLayout.V_SPACING, n.y - n.parent.y);
            for (PositionedNode other : tree.nodes) {
                if (other.depth == n.depth && other != n) {
                    assertTrue(Math.abs(other.x - n.x) >= n.width + RtsTreeLayout.H_GAP);
                }
            }
        }
    }

    @Test
    void missingFilterRetainsOriginalPathsAndOnlyFoldsTheRequestedBranch() {
        RecipeTreeNode gap = RecipeTreeNode.missingLeaf(ItemKey.of("test:ingot"), 4, 1, false, "缺少锭");
        RecipeTreeNode root = node("machine", node("frame"), node("plate", gap), node("rod", gap));
        TreeVolume tree = RtsTreeLayout.layout(root, Set.of("0/1"), true);
        assertEquals(4, tree.nodes.size());
        assertTrue(tree.nodes.get(1).collapsed);
        assertTrue(tree.nodes.get(1).expandable);
        assertEquals("0/1", tree.nodes.get(1).path);
        assertEquals("0/2/0", tree.nodes.get(3).path);
        assertFalse(tree.nodes.get(3).expandable);
        assertSame(gap, tree.nodes.get(3).data);
        assertEquals(6, RtsTreeLayout.layout(root).nodes.size());
        assertEquals(1, RtsTreeLayout.layout(root, Set.of("0"), false).nodes.size());
    }

    @Test
    void layersPreserveHiddenFoldsAndDuplicateMaterialPaths() {
        RecipeTreeNode shared = node("wire");
        RecipeTreeNode root = node("machine", node("part", shared), node("motor", shared));
        var folded = new HashSet<String>();
        TreeVolume tree = RtsTreeLayout.layout(root);
        var first = tree.nodes.get(2);
        var second = tree.nodes.get(4);
        assertSame(second, tree.nextOccurrence(first));
        assertSame(first, tree.nextOccurrence(second));
        assertNull(tree.nextOccurrence(tree.nodes.get(0)));
        assertTrue(tree.stepLayer(folded, false));
        assertEquals(Set.of("0/0", "0/1"), folded);
        assertTrue(RtsTreeLayout.layout(root, folded, false).stepLayer(folded, false));
        assertEquals(Set.of("0", "0/0", "0/1"), folded);
        assertTrue(RtsTreeLayout.layout(root, folded, false).stepLayer(folded, true));
        assertEquals(Set.of("0/0", "0/1"), folded);
        assertTrue(RtsTreeLayout.layout(root, folded, false).stepLayer(folded, true));
        assertTrue(folded.isEmpty());
        assertFalse(tree.stepLayer(folded, true));
    }

    @Test
    void squareStationHasItsOwnHitAndStaysVisibleWhenFoldedOrFiltered() {
        var plate = ItemKey.of("test:plate");
        var press = new RecipeStep("plates", RecipeStep.Kind.GT_MACHINE, "press", 1, -1, 20,
                List.of(), List.of(), false, plate, 1, List.of());
        var root = new RecipeTreeNode(plate, 1, 0, 1, press, null, 1, false, false, "", List.of(node("ingot")));
        TreeVolume tree = RtsTreeLayout.layout(root);
        var head = tree.nodes.get(0);
        assertEquals(head.width, head.height);
        assertEquals(head.visualLeft(), tree.getMinLeft());
        assertTrue(head.processX() < head.x);
        assertTrue(head.processY() < head.bottomY());
        assertTrue(head.visualBottom() < tree.nodes.get(1).y);
        assertTrue(head.containsProcess(head.processX(), head.processY()));
        assertFalse(head.containsProcess(head.centerX(), head.processY()));
        assertFalse(head.containsProcess(head.processX() + head.processRadius(), head.processY() + 1));
        var view = new Viewport();
        view.fit(tree, 210, 145);
        assertSame(head, view.hit(tree, view.screenX(head.processX()), view.screenY(head.processY())));
        assertTrue(RtsTreeLayout.layout(root, Set.of("0"), false).nodes.get(0).hasProcess());
        TreeVolume filtered = RtsTreeLayout.layout(root, Set.of(), true);
        assertEquals(1, filtered.nodes.size());
        assertEquals(head.bottomY() + RtsTreeLayout.LABEL_H, filtered.getMaxBottom());
        assertFalse(filtered.nodes.get(0).hasToggle());
    }

    @Test
    void processPickerSeparatesMachinesAndKeepsEveryCircuitVariant() {
        var target = ItemKey.of("test:rod");
        var steps = java.util.stream.IntStream.range(0, 4)
                .mapToObj(i -> new RecipeStep("rods" + i, i == 3 ? RecipeStep.Kind.CRAFTING_3X3 : RecipeStep.Kind.GT_MACHINE,
                        i == 2 ? "extruder" : "lathe", 1, i, 20, List.of(), List.of(), false, target, 1, List.of()))
                .toList();
        var groups = TreeProcess.counts(steps);
        assertEquals(3, groups.size());
        assertEquals(2, groups.get(TreeProcess.of(steps.get(0))));
        assertEquals(List.of(TreeProcess.of(steps.get(0)), TreeProcess.of(steps.get(2)), TreeProcess.of(steps.get(3))),
                List.copyOf(groups.keySet()));
    }

    @Test
    void phasesRespectActualTransportAndRegistryBeforeNameFallbacks() {
        assertEquals(TreeMaterialKind.ITEM, TreeMaterialKind.of(ItemKey.of("test:oxygen_cell"), true));
        assertEquals(TreeMaterialKind.LIQUID, TreeMaterialKind.of(ItemKey.smelteryFluid("iron"), true));
        assertEquals(TreeMaterialKind.LIQUID, TreeMaterialKind.of(ItemKey.fluid("liquidoxygen"), null));
        assertEquals(TreeMaterialKind.GAS, TreeMaterialKind.of(ItemKey.fluid("oxygen"), null));
        assertEquals(TreeMaterialKind.LIQUID, TreeMaterialKind.of(ItemKey.fluid("oxygen"), false));
        assertEquals(TreeMaterialKind.GAS, TreeMaterialKind.of(ItemKey.fluid("custom"), true));
        assertEquals("×32", TreeMaterialKind.ITEM.quantity(32));
        assertEquals("32000 L", TreeMaterialKind.GAS.quantity(32000));
        assertEquals("1250 L", TreeMaterialKind.LIQUID.quantity(1250));
    }

    @Test
    void fittingPanningAndCursorZoomShareTheSameHitCoordinates() {
        TreeVolume tree = RtsTreeLayout.layout(node("plate", node("hammer"), node("ingot")));
        Viewport view = new Viewport();
        view.fit(tree, 120, 96);
        assertTrue(view.screenX(tree.getMinLeft()) >= 0);
        assertTrue(view.screenX(tree.getMaxRight()) <= 120);
        assertTrue(view.screenY(tree.getMaxBottom()) <= 96);
        PositionedNode target = tree.nodes.get(2);
        int x = view.screenX(target.centerX());
        int y = view.screenY(target.y + target.height / 2);
        double wx = view.worldX(x);
        double wy = view.worldY(y);
        view.zoomAt(x, y, 1.5);
        assertEquals(wx, view.worldX(x), 1e-8);
        assertEquals(wy, view.worldY(y), 1e-8);
        view.pan(-12, 7);
        assertSame(target, view.hit(tree, x - 12, y + 7));
        assertNull(view.hit(tree, x - 12, view.screenY(target.bottomY() + 10)));
    }

    @Test void ingredientsAreBelowTheirOwnParentAndHighlightOnlyNeighbours() {
        var product = node("board", node("wire", node("ingot", node("ore"))), node("plate"), node("resin"));
        var tree = RtsTreeLayout.layout(product, Set.of(), false);
        var view = new Viewport();
        view.fit(tree, 900, 560);
        var wire = tree.nodes.stream().filter(n -> n.data.item.registryId.equals("test:wire")).findFirst().orElseThrow();
        for (var n : tree.nodes) {
            if (n.parent != null) assertTrue(n.parent.visualBottom() < n.y);
            assertSame(n, view.hit(tree, view.screenX(n.centerX()), view.screenY(n.y + n.height / 2)));
            assertTrue(view.screenY(n.y) >= 0);
        }
        assertEquals(2, tree.nodes.stream().filter(n -> RtsTreeLayout.directLink(n, wire)).count());
        var folded = RtsTreeLayout.layout(product, Set.of(wire.path), false);
        assertEquals(tree.nodes.size() - 2, folded.nodes.size());
        assertTrue(folded.nodes.stream().anyMatch(n -> n.path.equals(wire.path) && n.collapsed));
    }

    @Test void stationsLabelsAndFoldControlsStayClearAtEveryDensity() {
        var key = ItemKey.of("test:plate");
        var step = new RecipeStep("plates", RecipeStep.Kind.GT_MACHINE, "press", 1, -1, 20,
                List.of(), List.of(), false, key, 1, List.of());
        var pressed = new RecipeTreeNode(key, 1, 0, 1, step, null, 1, false, false, "", List.of(node("ingot")));
        var product = node("device", pressed, node("stock"), pressed, node("nested", pressed, pressed), pressed);
        for (int side : new int[]{26, 32, 36, 40, 54}) {
            var tree = RtsTreeLayout.layout(product, Set.of(), false, side);
            var view = new Viewport();
            view.fit(tree, 360, 165);
            assertEquals(tree.nodes.stream().mapToInt(PositionedNode::visualLeft).min().orElseThrow(), tree.getMinLeft());
            for (var n : tree.nodes) {
                assertEquals(side, n.width);
                assertEquals(side, n.height);
                if (n.hasToggle()) assertTrue(n.toggleY() - RtsTreeLayout.FOLD_RADIUS >= n.bottomY() + RtsTreeLayout.LABEL_H);
                if (n.hasProcess()) {
                    assertFalse(n.contains(n.processX(), n.processY()));
                    assertSame(n, view.hit(tree, view.screenX(n.processX()), view.screenY(n.processY())));
                }
                for (var other : tree.nodes) {
                    if (other.depth == n.depth && other.x > n.x)
                        assertTrue(other.visualLeft() >= n.x + n.width + RtsTreeLayout.H_GAP);
                }
            }
            view.showRoot(360);
            assertEquals(180, view.screenX(tree.nodes.get(0).centerX()));
            assertEquals(12, view.screenY(0));
            assertEquals(1, view.scale());
        }
    }

    @Test void selectingAStationOrBottleneckSkipsAlreadyStockedOccurrences() {
        var oxygen = ItemKey.fluid("oxygen");
        var recipe = new RecipeStep("oxygen", RecipeStep.Kind.GT_MACHINE, "electrolyzer", 1, -1, 400,
                List.of(), List.of(), false, oxygen, 1000, List.of());
        var stock = RecipeTreeNode.fromStock(oxygen, 500, false);
        var make = new RecipeTreeNode(oxygen, 1000, 0, 1000, recipe, null, 1, false, false, "", List.of());
        var root = node("target", stock, node("mix", make));
        var all = RtsTreeLayout.layout(root);
        assertSame(stock, all.find(oxygen, null).data);
        assertSame(make, all.find(oxygen, recipe).data);
        var folded = RtsTreeLayout.layout(root, Set.of("0/1"), false);
        assertNull(folded.find(oxygen, recipe));
    }
}
