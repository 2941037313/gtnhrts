package com.gtnhrts.ui.planner;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.ui.planner.RtsTreeLayout.PositionedNode;
import com.gtnhrts.ui.planner.RtsTreeLayout.TreeVolume;
import com.gtnhrts.ui.planner.RtsTreeLayout.Viewport;
import org.junit.jupiter.api.Test;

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
    void fittingPanningAndCursorZoomShareTheSameHitCoordinates() {
        TreeVolume tree = RtsTreeLayout.layout(node("plate", node("hammer"), node("ingot")));
        Viewport view = new Viewport();
        view.fit(tree, 120, 96);
        assertTrue(view.screenX(tree.getMinLeft()) >= 0);
        assertTrue(view.screenX(tree.getMaxRight()) <= 120);
        assertTrue(view.screenY(tree.getMaxBottom() + 20) <= 96);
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
}
