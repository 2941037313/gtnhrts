package com.gtnhrts.rts.architect.projection;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProjectionVisibilityTest {
    private static ProjectionRenderConfig flags(boolean matched, boolean outOfRange) {
        return new ProjectionRenderConfig(100, 1000, -1, 4, 65536, matched, outOfRange);
    }
    private static ProjectionRenderConfig range(int maxRange) {
        return new ProjectionRenderConfig(100, 1000, maxRange, 4, 65536, false, false);
    }
    @Test
    void cameraRangeFrustumBoundaryAndConservativeAabbChebyshevIndependent() {
        ProjectionCamera cam = ProjectionFramePlannerTest.frontCamera();
        assertTrue(ProjectionVisibility.cellVisible(ProjectionFramePlannerTest.placeable(new GridPos(0, 0, 2)),
                cam, flags(false, false)));
        assertFalse(ProjectionVisibility.cellVisible(ProjectionFramePlannerTest.placeable(new GridPos(0, 0, -3)),
                cam, flags(false, false)));
        assertFalse(ProjectionVisibility.cellVisible(ProjectionFramePlannerTest.placeable(new GridPos(-10, 0, 2)),
                cam, flags(false, false)));
        assertFalse(ProjectionVisibility.cellVisible(ProjectionFramePlannerTest.placeable(new GridPos(0, 10, 2)),
                cam, flags(false, false)));
        // Distance is eye to target-center Euclidean squared compared directly to maxRangeBlocks.
        double sq = ProjectionVisibility.squaredDistance(ProjectionFramePlannerTest.EYE, new GridPos(0, 0, 2));
        assertEquals(6.75, sq, 1e-9);
        GridPos near = new GridPos(0, 0, 2);
        assertFalse(ProjectionVisibility.cellVisible(ProjectionFramePlannerTest.placeable(near), cam, range(6)));
        assertTrue(ProjectionVisibility.cellVisible(ProjectionFramePlannerTest.placeable(near), cam, range(7)));
        assertTrue(ProjectionVisibility.cellVisible(ProjectionFramePlannerTest.placeable(near), cam, range(-1)));
        assertFalse(ProjectionVisibility.cellVisible(ProjectionFramePlannerTest.placeable(near), cam, range(0)));
        // Square 90-degree frustum: a cube whose center is outside but whose corner reaches the FOV is kept.
        ProjectionCamera square = ProjectionFramePlannerTest.camera(ProjectionFramePlannerTest.EYE, 0f, 0f, 90f, 600, 600);
        assertTrue(ProjectionVisibility.isInFrustum(new GridPos(0, 0, 2), square));
        assertTrue(ProjectionVisibility.isInFrustum(new GridPos(3, 0, 2), square));
        assertFalse(ProjectionVisibility.isInFrustum(new GridPos(4, 0, 2), square));
        assertFalse(ProjectionVisibility.isInFrustum(new GridPos(0, 0, -3), square));
        // Yaw 180 faces north (-z), yaw 90 faces west (-x).
        ProjectionCamera north = ProjectionFramePlannerTest.camera(ProjectionFramePlannerTest.EYE, 180f, 0f, 90f, 600, 600);
        assertTrue(ProjectionVisibility.isInFrustum(new GridPos(0, 0, -2), north));
        assertFalse(ProjectionVisibility.isInFrustum(new GridPos(0, 0, 2), north));
        ProjectionCamera west = ProjectionFramePlannerTest.camera(ProjectionFramePlannerTest.EYE, 90f, 0f, 90f, 600, 600);
        assertTrue(ProjectionVisibility.isInFrustum(new GridPos(-2, 0, 0), west));
        assertFalse(ProjectionVisibility.isInFrustum(new GridPos(2, 0, 0), west));
        // Positive pitch looks down; remains well-defined looking straight down.
        ProjectionCamera down = ProjectionFramePlannerTest.camera(new GridPos(0, 10, 0), 0f, 90f, 90f, 600, 600);
        assertTrue(ProjectionVisibility.isCameraValid(down));
        assertTrue(ProjectionVisibility.isInFrustum(new GridPos(0, 0, 0), down));
        assertFalse(ProjectionVisibility.isInFrustum(new GridPos(0, 10, 4), down));
        assertFalse(ProjectionVisibility.isCameraValid(new ProjectionCamera(ProjectionFramePlannerTest.EYE, 0f, 0f, 0f, 600, 600)));
        assertFalse(ProjectionVisibility.isCameraValid(new ProjectionCamera(ProjectionFramePlannerTest.EYE, 0f, 0f, 180f, 600, 600)));
        assertFalse(ProjectionVisibility.isCameraValid(new ProjectionCamera(ProjectionFramePlannerTest.EYE, Float.NaN, 0f, 90f, 600, 600)));
        assertFalse(ProjectionVisibility.isCameraValid(new ProjectionCamera(ProjectionFramePlannerTest.EYE, 0f, 0f, 90f, 0, 600)));
    }
    @Test
    void statusSwitchesChunkUnloadedAlwaysHiddenAndOtherBlockedStatesGeometryVisible() {
        ProjectionCamera cam = ProjectionFramePlannerTest.frontCamera();
        GridPos p = new GridPos(0, 0, 2);
        ProjectionCell out = ProjectionFramePlannerTest.cell(p, ProjectionStatus.OUT_OF_RANGE, ProjectionReason.OUT_OF_RANGE);
        assertFalse(ProjectionVisibility.cellVisible(out, cam, flags(false, false)));
        assertTrue(ProjectionVisibility.cellVisible(out, cam, flags(false, true)));
        ProjectionCell matched = ProjectionFramePlannerTest.cell(p, ProjectionStatus.ALREADY_MATCHED, ProjectionReason.KEEP);
        assertFalse(ProjectionVisibility.cellVisible(matched, cam, flags(false, false)));
        assertTrue(ProjectionVisibility.cellVisible(matched, cam, flags(true, false)));
        ProjectionCell unloaded = ProjectionFramePlannerTest.cell(p, ProjectionStatus.PLACEABLE, ProjectionReason.CHUNK_UNLOADED);
        assertFalse(ProjectionVisibility.cellVisible(unloaded, cam, flags(true, true)));
        ProjectionCell unloadedOut = ProjectionFramePlannerTest.cell(p, ProjectionStatus.OUT_OF_RANGE, ProjectionReason.CHUNK_UNLOADED);
        assertFalse(ProjectionVisibility.cellVisible(unloadedOut, cam, flags(true, true)));
        assertFalse(ProjectionVisibility.cellVisible(unloadedOut, null, flags(true, true)));
        for (ProjectionStatus status : List.of(ProjectionStatus.PLACEABLE, ProjectionStatus.BLOCKED,
                ProjectionStatus.MISSING_MATERIAL, ProjectionStatus.CONFIG_MISMATCH)) {
            ProjectionReason reason = switch (status) {
                case PLACEABLE -> ProjectionReason.ACTIONABLE;
                case BLOCKED -> ProjectionReason.TARGET_OCCUPIED;
                case MISSING_MATERIAL -> ProjectionReason.MISSING_MATERIAL;
                case CONFIG_MISMATCH -> ProjectionReason.CONFIG_MISMATCH;
                default -> throw new IllegalStateException();
            };
            ProjectionCell cell = ProjectionFramePlannerTest.cell(p, status, reason);
            assertTrue(ProjectionVisibility.cellVisible(cell, cam, flags(false, false)), status.name());
            assertFalse(ProjectionVisibility.cellVisible(cell, cam, range(1)), status.name() + " distance");
        }
    }
    @Test
    void internalFacesNeedVisibleOpaqueNeighborAndBackfacesAreCulledAfterInternalRule() {
        GridPos a = new GridPos(0, 0, 2);
        GridPos b = new GridPos(1, 0, 2);
        ProjectionModel model = ProjectionFramePlannerTest.placeables("mh-visible", a, b);
        ProjectionCamera cam = ProjectionFramePlannerTest.frontCamera();
        Map<GridPos, ProjectionRenderCache.CachedCell> geometry = ProjectionFramePlanner.buildGeometry(model);
        Set<GridPos> both = Set.of(a, b);
        ProjectionVisibility.FaceSelection sa = ProjectionVisibility.selectFaces(a, geometry.get(a).faces(), both,
                ProjectionFramePlannerTest.EYE);
        ProjectionVisibility.FaceSelection sb = ProjectionVisibility.selectFaces(b, geometry.get(b).faces(), both,
                ProjectionFramePlannerTest.EYE);
        assertEquals(1, sa.hiddenInternal());
        assertEquals(1, sb.hiddenInternal());
        assertEquals(List.of(Face.NORTH), sa.visibleFaces().stream().map(ProjectionFace::face).toList());
        assertEquals(List.of(Face.NORTH), sb.visibleFaces().stream().map(ProjectionFace::face).toList());
        assertEquals(4, sa.backfaceCulled());
        assertEquals(4, sb.backfaceCulled());
        // Without the visible opaque neighbor, the internal face is not hidden as internal (backface may still cull it).
        ProjectionVisibility.FaceSelection noNeighbor = ProjectionVisibility.selectFaces(b, geometry.get(b).faces(), Set.of(),
                ProjectionFramePlannerTest.EYE);
        assertEquals(0, noNeighbor.hiddenInternal());
        assertEquals(4, noNeighbor.backfaceCulled());
        assertEquals(2, noNeighbor.visibleFaces().size());
        // All six occupied neighbor cubes hide all six faces of a cell first, before backface checks.
        Set<GridPos> six = EnumSet.allOf(Face.class).stream().map(f -> ProjectionVisibility.neighbor(a, f))
                .collect(java.util.stream.Collectors.toSet());
        ProjectionVisibility.FaceSelection buried = ProjectionVisibility.selectFaces(a, geometry.get(a).faces(), six,
                ProjectionFramePlannerTest.EYE);
        assertEquals(6, buried.hiddenInternal());
        assertEquals(0, buried.backfaceCulled());
        assertTrue(buried.visibleFaces().isEmpty());
        // Eye on the opposite side sees only SOUTH and backfaces the other five.
        GridPos southEye = new GridPos(0, 0, 5);
        ProjectionVisibility.FaceSelection south = ProjectionVisibility.selectFaces(a, geometry.get(a).faces(), Set.of(), southEye);
        assertEquals(List.of(Face.SOUTH), south.visibleFaces().stream().map(ProjectionFace::face).toList());
        assertEquals(5, south.backfaceCulled());
        // Full planner emits only the two north faces, counting internal faces separately from culled backfaces.
        ProjectionRenderConfig cfg = flags(false, false);
        ProjectionRenderBatch batch = new ProjectionFramePlanner().plan(model, cam, cfg,
                ProjectionFramePlannerTest.key(model, cfg, 0), ProjectionFrameCursor.initial(), new ProjectionRenderCache());
        assertEquals(2, batch.faces().size());
        assertTrue(batch.faces().stream().allMatch(f -> f.face() == Face.NORTH));
        assertEquals(Set.of(a, b), batch.faces().stream().map(ProjectionFace::target).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, batch.stats().skippedHiddenFace());
        assertEquals(8, batch.stats().skippedCulled());
        assertEquals(2, batch.stats().lastCells());
    }
    @Test
    void visibleFaceCountNeverExceedsSixAndCulledCellsStillAdvanceBudget() {
        GridPos behind = new GridPos(0, 0, -3);
        GridPos front = new GridPos(0, 0, 2);
        GridPos out = new GridPos(0, 0, 4);
        GridPos matched = new GridPos(0, 0, 6);
        GridPos unloaded = new GridPos(0, 0, 8);
        ProjectionModel model = ProjectionFramePlannerTest.model("mh-cull", 0, 7L, false, List.of(
                ProjectionFramePlannerTest.placeable(behind),
                ProjectionFramePlannerTest.placeable(front),
                ProjectionFramePlannerTest.cell(out, ProjectionStatus.OUT_OF_RANGE, ProjectionReason.OUT_OF_RANGE),
                ProjectionFramePlannerTest.cell(matched, ProjectionStatus.ALREADY_MATCHED, ProjectionReason.ALREADY_MATCHED),
                ProjectionFramePlannerTest.cell(unloaded, ProjectionStatus.PLACEABLE, ProjectionReason.CHUNK_UNLOADED)));
        ProjectionRenderConfig cfg = new ProjectionRenderConfig(2, 1000, -1, 4, 65536, false, false);
        ProjectionRenderKey key = ProjectionFramePlannerTest.key(model, cfg, 0);
        ProjectionFramePlanner planner = new ProjectionFramePlanner();
        ProjectionRenderCache cache = new ProjectionRenderCache();
        ProjectionFrameCursor cursor = ProjectionFrameCursor.initial();
        ProjectionRenderBatch first = planner.plan(model, ProjectionFramePlannerTest.frontCamera(), cfg, key, cursor, cache);
        assertEquals(2, first.stats().lastCells());
        assertEquals(1, first.stats().lastFaces());
        assertEquals(new GridPos(0, 0, 2), first.faces().get(0).target());
        assertTrue(first.stats().skippedCulled() >= 6);
        assertEquals(2, first.next().nextIndex());
        assertFalse(first.next().complete());
        ProjectionRenderBatch second = planner.plan(model, ProjectionFramePlannerTest.frontCamera(), cfg, key, first.next(), cache);
        assertEquals(2, second.stats().lastCells());
        assertEquals(0, second.stats().lastFaces());
        assertTrue(second.faces().isEmpty());
        assertEquals(4, second.next().nextIndex());
        ProjectionRenderBatch third = planner.plan(model, ProjectionFramePlannerTest.frontCamera(), cfg, key, second.next(), cache);
        assertTrue(third.next().complete());
        assertEquals(1, third.stats().lastCells());
        assertEquals(0, third.stats().lastFaces());
        // Every emitted face for this model is one of the six canonical faces and at most six.
        assertTrue(first.faces().size() <= 6);
        assertTrue(first.faces().stream().allMatch(f -> f.status() == ProjectionStatus.PLACEABLE));
    }
}
