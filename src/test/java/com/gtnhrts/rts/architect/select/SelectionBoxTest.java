package com.gtnhrts.rts.architect.select;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Bounds;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.FirstCorner;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class SelectionBoxTest {
    @Test
    void forwardReverseAndCrossAxisUseP006NormalizeAndKeepLowestLayer() {
        SelectionBox forward = new SelectionBox(p(1, 63, 1), p(3, 65, 3));
        SelectionBox reverse = new SelectionBox(p(3, 65, 3), p(1, 63, 1));
        Bounds expected = new FirstCorner(p(1, 63, 1), p(3, 65, 3)).normalize();
        assertEquals(expected, forward.normalize());
        assertEquals(expected, reverse.normalize());
        assertEquals(new SelectionSize(3, 3, 3), forward.size());
        assertEquals(forward.size(), reverse.size());
        assertEquals(27L, forward.cellCount());
        assertEquals(forward.normalize(), forward.reverse().normalize());
        assertEquals(new GridPos(3, 65, 3), reverse.first(), "raw first is retained until explicit drag/swap");
        assertEquals(new GridPos(1, 63, 1), reverse.second());
        assertEquals(new GridPos(4, 68, 4), new SelectionBox(p(4, 68, 4), p(1, 63, 1)).max());
        assertTrue(forward.contains(p(1, 63, 1)));
        assertTrue(forward.contains(p(3, 65, 3)));
        assertFalse(forward.contains(p(4, 65, 3)));

        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.BOX);
        assertTrue(f.click(p(3, 65, 3)).isEmpty());
        assertEquals(SelectionState.PICKING, f.ws.state());
        assertTrue(f.click(p(1, 63, 1)).isEmpty());
        SelectionClip clip = f.ws.currentClip().orElseThrow();
        assertEquals(p(3, 65, 3), clip.first(), "first picks remain raw");
        assertEquals(p(1, 63, 1), clip.second());
        assertEquals(expected, clip.bounds());
        assertEquals(List.of(63, 64, 65), clip.includedLayers(), "ALL must include normalized minY 63");
        assertEquals(3, clip.perLayer().size());
        assertTrue(clip.perLayer().values().stream().allMatch(v -> v == 9));
        assertEquals(27, clip.cellCount());
        assertFalse(clip.empty());
        assertFalse(clip.stale());
        SelectionClip confirmed = f.ws.confirm();
        assertNotNull(confirmed);
        assertEquals(clip, confirmed);
        assertThrowsUnsupported(() -> clip.perLayer().clear());
        assertThrowsUnsupported(() -> clip.includedLayers().clear());
        assertThrowsUnsupported(() -> CollectionsShim.mutate(clip));
    }

    @Test
    void thirdClickStartsNewBoxAndCancelRestoresLastCommittedSelection() {
        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.BOX);
        f.click(p(1, 62, 1));
        f.click(p(2, 63, 2));
        SelectionBox first = f.ws.box().orElseThrow();
        assertEquals(SelectionState.READY, f.ws.state());
        assertEquals(0, f.ws.history().undoSize(), "the first committed shape has no prior state");

        f.click(p(4, 64, 1)); // third click starts new uncommitted box, old one stays baseline
        SelectionBox pending = f.ws.box().orElseThrow();
        assertEquals(p(4, 64, 1), pending.first());
        assertEquals(SelectionState.PICKING, f.ws.state());
        f.ws.cancelDrag();
        assertEquals(first, f.ws.box().orElseThrow());
        assertEquals(SelectionState.READY, f.ws.state());
        assertEquals(0, f.ws.history().undoSize(), "cancelled pick adds no history");
        assertEquals(f.ws.currentClip().orElseThrow().cellCount(), 8);
    }

    @Test
    void snapModesShiftByFaceOrSelectionEdgeAndWorkspaceRejectsUnloadedOrTooHighPoints() {
        GridPos hit = p(5, 64, 2);
        assertEquals(hit, SelectionSnap.apply(hit, Face.UP, SnapMode.BLOCK, null));
        assertEquals(p(5, 65, 2), SelectionSnap.apply(hit, Face.UP, SnapMode.FACE_ADJACENT, null));
        assertEquals(p(4, 64, 2), SelectionSnap.apply(hit, Face.WEST, SnapMode.FACE_ADJACENT, null));
        assertEquals(p(5, 63, 2), SelectionSnap.apply(hit, Face.DOWN, SnapMode.FACE_ADJACENT, null));
        SelectionBox reference = new SelectionBox(p(4, 64, 2), p(8, 66, 5));
        assertEquals(p(4, 64, 2), SelectionSnap.apply(hit, Face.UP, SnapMode.SELECTION_EDGE, reference));
        assertEquals(p(4, 64, 2), SelectionSnap.apply(p(3, 64, 2), Face.UP, SnapMode.SELECTION_EDGE, reference),
                "within one of min face snaps exactly to min");
        assertEquals(p(8, 64, 2), SelectionSnap.apply(p(9, 64, 2), Face.UP, SnapMode.SELECTION_EDGE, reference));
        assertEquals(p(20, 64, 2), SelectionSnap.apply(p(20, 64, 2), Face.UP, SnapMode.SELECTION_EDGE, reference));
        assertEquals(hit, SelectionSnap.apply(hit, Face.UP, SnapMode.SELECTION_EDGE, null));

        SelectionTestFixture f = new SelectionTestFixture();
        f.ws.switchTool(SelectionTool.BOX);
        assertTrue(f.click(p(5, 64, 2)).isEmpty());
        assertTrue(f.click(p(5, 64, 2), Face.UP, true, SnapMode.FACE_ADJACENT).isEmpty());
        SelectionClip shifted = f.ws.currentClip().orElseThrow();
        assertEquals(new GridPos(5, 65, 2), shifted.second());
        assertEquals(1, shifted.bounds().size().x());
        assertEquals(2, shifted.bounds().size().y());

        SelectionTestFixture g = new SelectionTestFixture();
        g.ws.switchTool(SelectionTool.POINT);
        Optional<SelectionRejection> unloaded = g.click(p(5, 64, 2), Face.UP, false, SnapMode.BLOCK);
        assertTrue(unloaded.isPresent());
        assertEquals(SelectionCode.UNLOADED, unloaded.get().reason());
        assertEquals("RTS-BLD-016", unloaded.get().rtsCode());
        assertEquals("SEL_STALE", SelectionCode.STALE.token(), "internal token is distinct from C06 code");
        assertEquals("RTS-BLD-001", SelectionCode.OUT_OF_BOUNDS.token());
        assertEquals(null, SelectionRejection.of(SelectionCode.STALE, p(0, 64, 0), "stale").rtsCode());
        Optional<SelectionRejection> tooHigh = g.click(p(5, 71, 2), Face.UP, true, SnapMode.BLOCK);
        assertTrue(tooHigh.isPresent());
        assertEquals(SelectionCode.OUT_OF_BOUNDS, tooHigh.get().reason());
        assertEquals("RTS-BLD-001", tooHigh.get().rtsCode());
        assertTrue(g.ws.box().isEmpty());
        assertNull(g.ws.confirm());
        assertEquals(SelectionCode.NO_SELECTION, g.ws.lastRejection().orElseThrow().reason());
        Optional<SelectionRejection> neighbor = g.click(p(5, 70, 2), Face.UP, true, SnapMode.FACE_ADJACENT);
        assertTrue(neighbor.isPresent());
        assertEquals(SelectionCode.OUT_OF_BOUNDS, neighbor.get().reason(),
                "FACE_ADJACENT beyond world height is 001, never loaded as air");
    }

    private static GridPos p(int x, int y, int z) {
        return new GridPos(x, y, z);
    }

    private static void assertThrowsUnsupported(ThrowingRunnable action) {
        try {
            action.run();
        } catch (UnsupportedOperationException expected) {
            return;
        }
        throw new AssertionError("expected UnsupportedOperationException");
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run();
    }

    private static final class CollectionsShim {
        static void mutate(SelectionClip clip) {
            clip.perLayer().put(1, 1);
        }
    }
}

/** Shared neutral workspace fixture: P029 snapshot with a broad loaded probe, no Minecraft client. */
final class SelectionTestFixture {
    final SelectionWorkspace ws;

    SelectionTestFixture() {
        this(new SelectionWorkspace(SelectionLimits.standard()));
    }

    SelectionTestFixture(SelectionWorkspace workspace) {
        this.ws = workspace;
        assertTrue(ws.onWorldSnapshot(SelectionBoxTestSupport.snapshot(0, 7L, 100L, Set.of())).isEmpty());
    }

    Optional<SelectionRejection> click(GridPos hit) {
        return click(hit, Face.UP, true, SnapMode.BLOCK);
    }

    Optional<SelectionRejection> click(GridPos hit, Face face, boolean loaded, SnapMode snap) {
        return ws.click(hit, face, loaded, snap);
    }
}

final class SelectionBoxTestSupport {
    private SelectionBoxTestSupport() {
    }

    static WorldSnapshot snapshot(int dimension, long revision, long tick, Set<BlockPos> unloaded) {
        int minX = -1, maxX = 70, minY = 50, maxY = 70, minZ = -1, maxZ = 5;
        List<BlockView> blocks = new ArrayList<>();
        Observation observation = new Observation(tick, revision, "test", Confidence.OBSERVED);
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    boolean loaded = !unloaded.contains(pos);
                    blocks.add(new BlockView(pos, loaded ? "minecraft:air" : "rts:unloaded", "", loaded, loaded,
                            false, false, false, false, loaded ? Set.of() : Set.of("rts:unloaded"), observation));
                }
            }
        }
        WorldPos feet = new WorldPos(dimension, new BlockPos(0, 64, 0));
        PlayerView player = new PlayerView(feet, feet, BlockFace.NORTH, true, false, 0L);
        return new WorldSnapshot(revision, dimension, tick, observation, player, blocks, List.of());
    }
}
