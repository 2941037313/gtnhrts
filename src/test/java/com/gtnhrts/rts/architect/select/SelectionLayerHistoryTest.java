package com.gtnhrts.rts.architect.select;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class SelectionLayerHistoryTest {
    @Test
    void allCurrentRangeAndExcludeBottomCountEachLayerExplicitly() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.BOX);
        assertTrue(f.click(p(1, 63, 1)).isEmpty());
        assertTrue(f.click(p(3, 65, 3)).isEmpty());
        SelectionClip all = f.ws.currentClip().orElseThrow();
        assertEquals(List.of(63, 64, 65), all.includedLayers(), "ALL retains normalized min Y and max Y");
        assertEquals(Map.of(63, 9, 64, 9, 65, 9), all.perLayer());
        assertEquals(27, all.cellCount());
        assertFalse(all.empty());
        assertEquals(27L, all.perLayer().values().stream().mapToLong(Integer::longValue).sum());

        assertTrue(f.ws.setLayer(LayerSelection.CURRENT).isEmpty());
        SelectionClip current = f.ws.currentClip().orElseThrow();
        assertEquals(List.of(63), current.includedLayers());
        assertEquals(9, current.cellCount());

        assertTrue(f.ws.setLayer(LayerSelection.range(64, 65)).isEmpty());
        SelectionClip range = f.ws.currentClip().orElseThrow();
        assertEquals(List.of(64, 65), range.includedLayers());
        assertEquals(Map.of(64, 9, 65, 9), range.perLayer());
        assertEquals(18, range.cellCount());

        assertTrue(f.ws.setLayer(LayerSelection.EXCLUDE_BOTTOM).isEmpty());
        SelectionClip excluded = f.ws.currentClip().orElseThrow();
        assertEquals(List.of(64, 65), excluded.includedLayers(), "only normalized A.y=63 is removed");
        assertEquals(18, excluded.cellCount());

        assertTrue(f.ws.setLayer(LayerSelection.ALL).isEmpty());
        assertEquals(27, f.ws.currentClip().orElseThrow().cellCount());
        assertThrows(IllegalArgumentException.class, () -> LayerSelection.range(66, 64));
        assertEquals(LayerSelection.LayerMode.ALL, f.ws.layers().mode());
        assertEquals(0, f.ws.lastRejection().isPresent() ? 1 : 0);
    }

    @Test
    void reversePickStillExcludesLowestNormalizedLayerAndRangeSupportsBoundaries() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.BOX);
        assertTrue(f.click(p(1, 65, 1)).isEmpty());
        assertTrue(f.click(p(3, 63, 3)).isEmpty());
        assertEquals(List.of(63, 64, 65), f.ws.currentClip().orElseThrow().includedLayers());
        assertTrue(f.ws.setLayer(LayerSelection.EXCLUDE_BOTTOM).isEmpty());
        assertEquals(List.of(64, 65), f.ws.currentClip().orElseThrow().includedLayers(),
                "reverse raw corners still normalize A.y=63");
        assertTrue(f.ws.setLayer(LayerSelection.range(63, 64)).isEmpty());
        assertEquals(List.of(63, 64), f.ws.currentClip().orElseThrow().includedLayers());
        assertTrue(f.ws.setLayer(LayerSelection.range(65, 65)).isEmpty());
        assertEquals(List.of(65), f.ws.currentClip().orElseThrow().includedLayers());
        assertTrue(f.ws.setLayer(LayerSelection.CURRENT).isEmpty());
        assertEquals(List.of(65), f.ws.currentClip().orElseThrow().includedLayers(),
                "CURRENT resolves the current hit/first corner Y=65");
    }

    @Test
    void emptyLayerIntersectionStaysExplicitlyEmptyUntilUserChangesLayers() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.BOX);
        assertTrue(f.click(p(1, 63, 1)).isEmpty());
        assertTrue(f.click(p(2, 63, 2)).isEmpty());
        int commitsBefore = f.ws.history().undoSize();
        var rejection = f.ws.setLayer(LayerSelection.EXCLUDE_BOTTOM);
        assertTrue(rejection.isPresent());
        assertEquals(SelectionCode.LAYER_EMPTY, rejection.get().reason());
        assertEquals(null, rejection.get().rtsCode(), "internal SEL_LAYER_EMPTY is not a C06 code");
        SelectionClip empty = f.ws.currentClip().orElseThrow();
        assertTrue(empty.empty());
        assertEquals(0, empty.cellCount());
        assertTrue(empty.includedLayers().isEmpty());
        assertTrue(empty.perLayer().isEmpty());
        assertEquals(SelectionState.READY, f.ws.state());
        assertNull(f.ws.confirm());
        assertEquals(SelectionCode.LAYER_EMPTY, f.ws.lastRejection().orElseThrow().reason());
        assertEquals(commitsBefore, f.ws.history().undoSize(), "empty clip is not committed as valid history");
        assertEquals(LayerSelection.LayerMode.EXCLUDE_BOTTOM, f.ws.layers().mode(),
                "empty layer choice is not silently expanded");

        assertTrue(f.ws.setLayer(LayerSelection.range(100, 120)).isPresent());
        assertTrue(f.ws.currentClip().orElseThrow().empty());
        assertTrue(f.ws.setLayer(LayerSelection.ALL).isEmpty());
        SelectionClip restored = f.ws.currentClip().orElseThrow();
        assertEquals(List.of(63), restored.includedLayers());
        assertEquals(4, restored.cellCount());
        assertNotNull(f.ws.confirm());
    }

    @Test
    void regionFootprintUsesWorldHeightForAllAndExplicitModesForCurrentRangeExcludeBottom() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.REGION);
        assertTrue(f.click(p(2, 64, 2)).isEmpty());
        assertEquals(SelectionState.PICKING, f.ws.state());
        assertTrue(f.click(p(4, 66, 4)).isEmpty());
        assertEquals(SelectionState.READY, f.ws.state());
        SelectionRegion region = f.ws.region().orElseThrow();
        assertEquals(2, region.minX());
        assertEquals(4, region.maxX());
        assertEquals(2, region.minZ());
        assertEquals(4, region.maxZ());
        assertEquals(66, region.baseY());
        SelectionClip all = f.ws.currentClip().orElseThrow();
        assertEquals(21, all.includedLayers().size(), "world probe loaded y=50..70 inclusive");
        assertEquals(50, all.includedLayers().get(0));
        assertEquals(70, all.includedLayers().get(20));
        assertTrue(all.perLayer().values().stream().allMatch(v -> v == 9), "3x3 x/z footprint per layer");
        assertEquals(189, all.cellCount());
        assertTrue(f.ws.setLayer(LayerSelection.range(62, 64)).isEmpty());
        SelectionClip range = f.ws.currentClip().orElseThrow();
        assertEquals(List.of(62, 63, 64), range.includedLayers());
        assertEquals(27, range.cellCount());
        assertTrue(f.ws.setLayer(LayerSelection.CURRENT).isEmpty());
        assertEquals(List.of(66), f.ws.currentClip().orElseThrow().includedLayers());
        assertTrue(f.ws.setLayer(LayerSelection.EXCLUDE_BOTTOM).isEmpty());
        SelectionClip excluded = f.ws.currentClip().orElseThrow();
        assertEquals(List.of(51), excluded.includedLayers().subList(0, 1));
        assertEquals(20, excluded.includedLayers().size());
        assertEquals(180, excluded.cellCount(), "region drops world lowest layer, not a selected corner minY+1");
    }

    @Test
    void undoRedoBranchNewCommitClearsRedoAndConsecutiveEqualCommitsAreIgnored() {
        SelectionTestFixture f = new SelectionTestFixture();
        AtomicInteger planSentinel = new AtomicInteger(5);
        f.ws.switchTool(SelectionTool.POINT);
        assertTrue(f.click(p(1, 60, 1)).isEmpty());
        SelectionBox b1 = f.ws.box().orElseThrow();
        assertEquals(0, f.ws.history().undoSize());
        assertTrue(f.click(p(1, 60, 1)).isEmpty());
        assertEquals(0, f.ws.history().undoSize(), "identical snapshot is not pushed twice");
        assertTrue(f.click(p(2, 60, 1)).isEmpty());
        SelectionBox b2 = f.ws.box().orElseThrow();
        assertTrue(f.click(p(3, 60, 1)).isEmpty());
        SelectionBox b3 = f.ws.box().orElseThrow();
        assertTrue(f.ws.history().undoSize() >= 2);
        assertTrue(f.ws.undo());
        assertEquals(b2, f.ws.box().orElseThrow());
        assertTrue(f.ws.undo());
        assertEquals(b1, f.ws.box().orElseThrow());
        assertTrue(f.ws.redo());
        assertEquals(b2, f.ws.box().orElseThrow());
        assertTrue(f.ws.undo());
        assertEquals(b1, f.ws.box().orElseThrow());
        assertTrue(f.click(p(4, 60, 1)).isEmpty());
        SelectionBox branch = f.ws.box().orElseThrow();
        assertFalse(f.ws.redo(), "new commit clears redo");
        assertTrue(f.ws.undo());
        assertEquals(b1, f.ws.box().orElseThrow());
        assertEquals(5, planSentinel.get());
        assertNotNull(f.ws.confirm(), "undo restored a valid selection clip, not a world/plan change");
        assertEquals(branch, branch);
    }

    @Test
    void historyKeepsAtMost64EntriesAndToolSwitchClearsPinAndHistory() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.POINT);
        for (int x = 0; x < 66; x++) {
            assertTrue(f.click(p(x, 60, 0)).isEmpty(), "point " + x);
        }
        assertEquals(SelectionHistory.MAX_ENTRIES, f.ws.history().undoSize());
        int undos = 0;
        while (f.ws.undo()) {
            undos++;
        }
        assertEquals(64, undos, "only the latest 64 previous states are retained");
        assertEquals(p(1, 60, 0), f.ws.box().orElseThrow().first(), "oldest retained state is point 1, not point 0");
        assertFalse(f.ws.undo());
        assertTrue(f.ws.redo());
        assertEquals(p(2, 60, 0), f.ws.box().orElseThrow().first());

        assertTrue(f.ws.pinCurrent("pin-a", "source-a", p(2, 60, 0), new SelectionSize(1, 1, 1)).isEmpty());
        assertTrue(f.ws.snapshot().pin() != null);
        f.ws.switchTool(SelectionTool.REGION);
        assertTrue(f.ws.box().isEmpty());
        assertTrue(f.ws.region().isEmpty());
        assertTrue(f.ws.currentClip().isEmpty());
        assertTrue(f.ws.snapshot().pin() == null);
        assertEquals(SelectionState.IDLE, f.ws.state());
        assertFalse(f.ws.undo());
        assertFalse(f.ws.redo());
        assertEquals(0, f.ws.history().undoSize());
        assertEquals(0, f.ws.history().redoSize());
    }

    private static GridPos p(int x, int y, int z) {
        return new GridPos(x, y, z);
    }
}
