package com.gtnhrts.rts.architect.projection;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.archcore.projection.*;
import com.gtnhrts.rts.architect.projection.ProjectionRenderCache.CachedCell;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class ProjectionFramePlannerTest {
    static final GridPos EYE = new GridPos(0, 0, 0);
    static final ProjectionRenderConfig BASE_CFG = new ProjectionRenderConfig(2, 100, -1, 4, 65536, false, false);

    static final class RecordingDiag implements DiagnosticSink {
        final List<DiagnosticEvent> events = new ArrayList<>();
        @Override public void emit(DiagnosticEvent event) { events.add(event); }
    }

    static ProjectionCell cell(GridPos target, ProjectionStatus status, ProjectionReason reason) {
        return new ProjectionCell(target, target, 0, 0, BuildStepKind.PLACE, CellAction.PLACE, "minecraft:stone", 0,
                Map.of(), StructureRole.ANY, "g", status, reason, "", "");
    }
    static ProjectionCell placeable(GridPos target) {
        return cell(target, ProjectionStatus.PLACEABLE, ProjectionReason.ACTIONABLE);
    }
    static ProjectionModel model(String modelHash, int dimension, long revision, boolean stale,
            Collection<ProjectionCell> input) {
        List<ProjectionCell> sorted = new ArrayList<>(input);
        sorted.sort(Comparator.comparing(ProjectionCell::target, ProjectionRules.TARGET_ORDER));
        LinkedHashMap<GridPos, ProjectionCell> cells = new LinkedHashMap<>();
        List<GridPos> blocked = new ArrayList<>();
        for (ProjectionCell cell : sorted) {
            cells.put(cell.target(), cell);
            if (cell.status() == ProjectionStatus.BLOCKED) blocked.add(cell.target());
        }
        ProjectionSummary summary = ProjectionSummary.of(sorted, stale, true);
        return new ProjectionModel("plan-1", "plan-hash-1", revision, dimension, cells, Map.of(), Map.of(), Map.of(),
                blocked, stale, true, List.of(), summary, modelHash);
    }
    static ProjectionModel placeables(String hash, GridPos... targets) {
        List<ProjectionCell> cells = new ArrayList<>();
        for (GridPos target : targets) cells.add(placeable(target));
        return model(hash, 0, 7L, false, cells);
    }
    static ProjectionCamera camera(GridPos eye, float yaw, float pitch, float fov, int w, int h) {
        return new ProjectionCamera(eye, yaw, pitch, fov, w, h);
    }
    static ProjectionCamera frontCamera() { return camera(EYE, 0f, 0f, 100f, 800, 600); }
    static ProjectionRenderKey key(ProjectionModel model, ProjectionRenderConfig cfg, int dimension) {
        return new ProjectionRenderKey(model.planId(), model.planHash(), model.worldRevision(), model.modelHash(),
                cfg.configHash(), dimension);
    }
    private static GridPos[] fiveSeparatedVisibleCells() {
        return new GridPos[]{new GridPos(0, 0, 3), new GridPos(2, 0, 3), new GridPos(-2, 0, 3),
                new GridPos(0, 0, 5), new GridPos(2, 0, 5)};
    }

    @Test
    void perFrameCellBudgetContinuesExactlyAndEachCellIsEmittedInOneFrame() {
        ProjectionModel model = placeables("mh-budget", fiveSeparatedVisibleCells());
        ProjectionRenderConfig cfg = new ProjectionRenderConfig(2, 1000, -1, 4, 65536, false, false);
        ProjectionRenderKey key = key(model, cfg, 0);
        ProjectionCamera camera = frontCamera();
        ProjectionFramePlanner planner = new ProjectionFramePlanner();
        ProjectionRenderCache cache = new ProjectionRenderCache();
        ProjectionFrameCursor cursor = ProjectionFrameCursor.initial();
        Map<GridPos, Integer> emittedFrameByTarget = new HashMap<>();
        int totalFaces = 0;
        for (int frame = 0; frame < 3; frame++) {
            ProjectionRenderBatch batch = planner.plan(model, camera, cfg, key, cursor, cache);
            assertTrue(batch.stats().lastCells() <= cfg.effectiveCellsPerFrame());
            assertNotNull(batch.next());
            assertTrue(batch.faces().stream().allMatch(f -> f.status() == ProjectionStatus.PLACEABLE));
            Set<GridPos> thisFrame = new HashSet<>();
            for (ProjectionFace face : batch.faces()) {
                thisFrame.add(face.target());
                Integer prior = emittedFrameByTarget.putIfAbsent(face.target(), frame);
                if (prior != null) assertEquals(frame, prior.intValue(), "target emitted in two frames");
            }
            totalFaces += batch.faces().size();
            cursor = batch.next();
            if (frame < 2) {
                assertEquals(2, batch.stats().lastCells());
                assertEquals(2 + 2 * frame, cursor.nextIndex());
                assertFalse(cursor.complete());
                assertTrue(batch.stats().budgetExhausted());
                assertTrue(batch.stats().budgetExhausted() && batch.stats().frames() == 1L);
            } else {
                assertEquals(1, batch.stats().lastCells());
                assertTrue(cursor.complete());
                assertEquals(0, cursor.nextIndex());
                assertFalse(batch.stats().budgetExhausted());
            }
        }
        assertTrue(cursor.complete());
        assertEquals(5, emittedFrameByTarget.size());
        assertTrue(totalFaces >= 5);
    }

    @Test
    void faceBudgetStopsExactlyFirstUnsentCellOverflowOnlyForFirstEmittedGridAndDefaultsFallback() {
        ProjectionModel two = placeables("mh-faces", new GridPos(0, 0, 2), new GridPos(0, 0, 4));
        ProjectionRenderConfig faceOne = new ProjectionRenderConfig(10, 1, -1, 4, 65536, false, false);
        ProjectionCamera camera = frontCamera();
        ProjectionFramePlanner planner = new ProjectionFramePlanner();
        ProjectionRenderCache cache = new ProjectionRenderCache();
        ProjectionRenderKey key = key(two, faceOne, 0);
        ProjectionRenderBatch first = planner.plan(two, camera, faceOne, key, ProjectionFrameCursor.initial(), cache);
        assertEquals(1, first.faces().size());
        assertEquals(1, first.stats().lastFaces());
        assertEquals(1, first.stats().lastCells());
        assertEquals(1, first.next().nextIndex());
        assertFalse(first.next().complete());
        assertTrue(first.stats().budgetExhausted());
        ProjectionRenderBatch second = planner.plan(two, camera, faceOne, key, first.next(), cache);
        assertEquals(1, second.faces().size());
        assertEquals(2, second.next().emittedCells());
        assertEquals(1, first.next().emittedCells());
        assertTrue(second.next().complete());
        assertEquals(0, second.next().nextIndex());
        // Three faces would be visible but maxFaces=1: as the first emitted cell of the frame it is sent whole.
        ProjectionModel one = placeables("mh-overflow", new GridPos(0, 0, 2));
        ProjectionCamera side = camera(new GridPos(-1, -1, 1), -45f, -35.264f, 100f, 800, 600);
        ProjectionRenderConfig tinyFaceBudget = new ProjectionRenderConfig(10, 1, -1, 4, 65536, true, true);
        ProjectionRenderBatch overflow = planner.plan(one, side, tinyFaceBudget,
                key(one, tinyFaceBudget, 0), ProjectionFrameCursor.initial(), cache);
        assertEquals(3, overflow.faces().size());
        assertTrue(overflow.faces().size() > tinyFaceBudget.maxFacesPerFrame());
        assertTrue(overflow.next().complete());
        assertFalse(overflow.stats().budgetExhausted());
        // Non-positive budgets use 2048 cells / 8192 faces defaults, not an empty/stuck frame.
        ProjectionRenderConfig zero = new ProjectionRenderConfig(0, 0, -1, 0, 0, false, false);
        assertEquals(2048, zero.effectiveCellsPerFrame());
        assertEquals(8192, zero.effectiveFacesPerFrame());
        ProjectionRenderBatch defaulted = planner.plan(two, camera, zero, key(two, zero, 0),
                ProjectionFrameCursor.initial(), cache);
        assertTrue(defaulted.next().complete());
        assertEquals(2, defaulted.stats().lastCells());
        // Headless sink construction/draw is contained and never throws into the frame.
        McProjectionRenderSink headless = new McProjectionRenderSink();
        assertDoesNotThrow(() -> headless.draw(overflow, side));
        assertDoesNotThrow(() -> headless.draw(new ProjectionRenderBatch(List.of(), ProjectionFrameCursor.initial(),
                ProjectionRenderStats.initial()), side));
    }

    @Test
    void serviceHiddenKeepsContinuationAndSourceUntouchedThenRestoresWithCacheHit() {
        ProjectionModel model = placeables("mh-service", new GridPos(0, 0, 2), new GridPos(0, 0, 4));
        ProjectionRenderConfig oneCell = new ProjectionRenderConfig(1, 100, -1, 4, 65536, false, false);
        AtomicInteger sourceCalls = new AtomicInteger();
        List<ProjectionRenderBatch> drawn = new ArrayList<>();
        RecordingDiag diag = new RecordingDiag();
        ProjectionRenderService service = new ProjectionRenderService(
                () -> { sourceCalls.incrementAndGet(); return Optional.of(model); },
                (batch, camera) -> drawn.add(batch), oneCell, diag);
        service.setDimension(0);
        ProjectionCamera camera = frontCamera();
        service.renderFrame(camera, 1L);
        assertEquals(1, sourceCalls.get());
        assertEquals(1, service.stats().frames());
        assertEquals(1, service.stats().lastCells());
        assertEquals(1, service.stats().cacheMisses());
        assertEquals(0, service.stats().cacheHits());
        assertEquals(1, service.cache().size());
        service.setHidden(true);
        service.renderFrame(camera, 2L);
        assertEquals(1, sourceCalls.get(), "hidden frame must not read the source");
        assertTrue(service.stats().hidden());
        assertEquals(2, service.stats().frames());
        assertEquals(0, service.stats().lastCells());
        assertEquals(0, service.stats().lastFaces());
        assertEquals(1, service.stats().cacheMisses());
        assertEquals(0, service.stats().cacheHits());
        assertTrue(drawn.get(drawn.size() - 1).faces().isEmpty());
        assertEquals(1, drawn.get(drawn.size() - 1).next().nextIndex(), "hidden must not reset continuation");
        // Restore: continues at cell index 1, cache geometry from frame 1 is reused.
        service.setHidden(false);
        service.renderFrame(camera, 3L);
        assertEquals(2, sourceCalls.get());
        assertEquals(3, service.stats().frames());
        assertEquals(1, service.stats().lastCells());
        assertEquals(1, service.stats().cacheHits());
        assertTrue(service.stats().lastFaces() > 0);
        assertTrue(drawn.get(drawn.size() - 1).next().complete());
        assertEquals(Set.of(new GridPos(0, 0, 4)), drawn.get(drawn.size() - 1).faces().stream()
                .map(ProjectionFace::target).collect(java.util.stream.Collectors.toSet()));
        // A complete pass restarts at zero; repeated complete frames keep using the warm cache.
        service.renderFrame(camera, 4L);
        assertEquals(2, service.stats().cacheHits());
        service.renderFrame(camera, 5L);
        assertEquals(3, service.stats().cacheHits());
        assertEquals(1, service.stats().cacheMisses());
        assertTrue(diag.events.isEmpty());
        // invalidate(planId) drops cache for that plan; next render misses and rebuilds geometry.
        service.invalidate(model.planId());
        assertEquals(0, service.cache().size());
        service.renderFrame(camera, 6L);
        assertEquals(2, service.stats().cacheMisses());
        assertTrue(drawn.stream().allMatch(b -> b.faces().stream().allMatch(f -> f.status() == ProjectionStatus.PLACEABLE)));
    }

    @Test
    void serviceStaleNoSourceDimensionAndExceptionBoundariesAreFailClosedWithDiagnostics() {
        ProjectionModel stale = model("mh-stale", 0, 7L, true, List.of(placeable(new GridPos(0, 0, 2)),
                cell(new GridPos(0, 0, 4), ProjectionStatus.BLOCKED, ProjectionReason.CHUNK_UNLOADED)));
        RecordingDiag diag = new RecordingDiag();
        List<ProjectionRenderBatch> drawn = new ArrayList<>();
        ProjectionRenderService service = new ProjectionRenderService(() -> Optional.of(stale),
                (batch, camera) -> drawn.add(batch), ProjectionRenderConfig.defaults(), diag);
        service.setDimension(0);
        service.renderFrame(frontCamera(), 10L);
        assertTrue(service.stats().stale());
        assertFalse(drawn.isEmpty());
        assertTrue(drawn.get(drawn.size() - 1).faces().stream().allMatch(f -> f.argb() == ProjectionPalette.STALE));
        assertTrue(drawn.get(drawn.size() - 1).faces().stream().noneMatch(f -> f.target().equals(new GridPos(0, 0, 4))));
        // Dimension mismatch returns an empty batch and does not cache geometry.
        service.setDimension(2);
        int cacheBefore = service.cache().size();
        service.renderFrame(frontCamera(), 11L);
        assertTrue(drawn.get(drawn.size() - 1).faces().isEmpty());
        assertEquals(cacheBefore, service.cache().size());
        assertEquals(2, service.stats().frames());
        // No source/model is an ordinary empty frame, not an error.
        ProjectionRenderService empty = new ProjectionRenderService(Optional::empty, (b, c) -> { });
        assertDoesNotThrow(() -> empty.renderFrame(frontCamera(), 0L));
        assertEquals(0, empty.stats().lastFaces());
        assertFalse(empty.stats().hidden());
        assertEquals(1, empty.stats().frames());
        // Source throw and sink throw are contained and each records one diagnostic.
        RecordingDiag sourceDiag = new RecordingDiag();
        ProjectionRenderService sourceThrows = new ProjectionRenderService(
                () -> { throw new IllegalStateException("source failed"); }, (b, c) -> { },
                ProjectionRenderConfig.defaults(), sourceDiag);
        assertDoesNotThrow(() -> sourceThrows.renderFrame(frontCamera(), 1L));
        assertEquals(1, sourceThrows.stats().frames());
        assertEquals(0, sourceThrows.stats().lastFaces());
        assertEquals(1, sourceDiag.events.size());
        assertEquals("RTS-BLD-032", sourceDiag.events.get(0).reasonCode());
        assertFalse(sourceDiag.events.get(0).fields().values().stream().anyMatch(v -> v.contains("inventory")));
        ProjectionModel live = placeables("mh-sink", new GridPos(0, 0, 2));
        RecordingDiag sinkDiag = new RecordingDiag();
        ProjectionRenderService sinkThrows = new ProjectionRenderService(() -> Optional.of(live),
                (b, c) -> { throw new IllegalArgumentException("draw failed"); },
                ProjectionRenderConfig.defaults(), sinkDiag);
        assertDoesNotThrow(() -> sinkThrows.renderFrame(frontCamera(), 2L));
        assertEquals(1, sinkDiag.events.size());
        assertEquals(1, sinkThrows.stats().frames());
        assertTrue(sinkThrows.stats().lastFaces() > 0);
    }

    @Test
    void hiddenModelRefreshUsesNewCacheKeyAndKeepsTheContinuationIndex() {
        GridPos first = new GridPos(0, 0, 2);
        GridPos second = new GridPos(0, 0, 4);
        ProjectionModel modelA = placeables("mh-hidden-a", first, second);
        ProjectionModel modelB = model("mh-hidden-b", 0, 7L, false, List.of(
                cell(first, ProjectionStatus.BLOCKED, ProjectionReason.TARGET_OCCUPIED),
                cell(second, ProjectionStatus.BLOCKED, ProjectionReason.TARGET_OCCUPIED)));
        ProjectionModel[] current = {modelA};
        AtomicInteger sourceCalls = new AtomicInteger();
        List<ProjectionRenderBatch> drawn = new ArrayList<>();
        ProjectionRenderConfig oneCell = new ProjectionRenderConfig(1, 100, -1, 4, 65536, false, false);
        ProjectionRenderService service = new ProjectionRenderService(
                () -> { sourceCalls.incrementAndGet(); return Optional.ofNullable(current[0]); },
                (batch, camera) -> drawn.add(batch), oneCell, new RecordingDiag());
        service.setDimension(0);
        ProjectionCamera camera = frontCamera();
        service.renderFrame(camera, 1L);
        assertEquals(1, sourceCalls.get());
        assertTrue(drawn.get(0).faces().stream().allMatch(f -> f.argb() == ProjectionPalette.PLACEABLE
                && f.target().equals(first)));
        service.setHidden(true);
        current[0] = modelB;
        service.renderFrame(camera, 2L);
        assertEquals(1, sourceCalls.get(), "hidden model refresh does not poll the source");
        assertEquals(1, service.stats().cacheMisses());
        assertEquals(0, service.stats().cacheHits());
        service.setHidden(false);
        service.renderFrame(camera, 3L);
        assertEquals(2, sourceCalls.get());
        ProjectionRenderBatch restored = drawn.get(drawn.size() - 1);
        assertTrue(restored.faces().stream().allMatch(f -> f.target().equals(second)
                && f.argb() == ProjectionPalette.BLOCKED));
        assertEquals(0, restored.next().nextIndex());
        assertTrue(restored.next().complete(), "cursor index 1 completed the refreshed two-cell model");
        assertEquals(2, service.stats().cacheMisses(), "new modelHash must miss the old cached geometry");
        assertEquals(0, service.stats().cacheHits());
        // Completed pass restarts at zero on the new key and can reuse its fresh cache entry.
        service.renderFrame(camera, 4L);
        ProjectionRenderBatch restarted = drawn.get(drawn.size() - 1);
        assertTrue(restarted.faces().stream().allMatch(f -> f.target().equals(first)
                && f.argb() == ProjectionPalette.BLOCKED));
        assertEquals(1, service.stats().cacheHits());
        assertEquals(2, service.stats().cacheMisses());
    }
}
