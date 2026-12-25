package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;

/**
 * Pure deterministic frame planner: canonical target order, fixed-count frame budgets,
 * per-frame camera visibility, bounded geometry cache and no mutation of the model.
 */
public final class ProjectionFramePlanner {
    private static final int FACES_PER_CELL = Face.values().length;
    public ProjectionFramePlanner() { }

    /** Render-only geometry for every model cell (six faces); never copies model/plan/world state. */
    public static Map<GridPos, ProjectionRenderCache.CachedCell> buildGeometry(ProjectionModel model) {
        Objects.requireNonNull(model, "model");
        List<GridPos> targets = new ArrayList<>(model.cells().keySet());
        targets.sort(ProjectionRules.TARGET_ORDER);
        LinkedHashMap<GridPos, ProjectionRenderCache.CachedCell> geometry = new LinkedHashMap<>();
        for (GridPos target : targets) {
            ProjectionCell cell = model.cells().get(target);
            int argb = ProjectionPalette.argb(cell.status(), model.stale());
            float alpha = ((argb >>> 24) & 0xFF) / 255.0f;
            List<ProjectionFace> faces = new ArrayList<>(FACES_PER_CELL);
            for (Face face : Face.values())
                faces.add(new ProjectionFace(target, face, argb, cell.status(), alpha));
            geometry.put(target, new ProjectionRenderCache.CachedCell(target, faces));
        }
        return Collections.unmodifiableMap(geometry);
    }

    public ProjectionRenderBatch plan(ProjectionModel model, ProjectionCamera camera, ProjectionRenderConfig cfg,
            ProjectionRenderKey key, ProjectionFrameCursor cursor, ProjectionRenderCache cache) {
        ProjectionRenderConfig config = cfg == null ? ProjectionRenderConfig.defaults() : cfg;
        ProjectionFrameCursor current = cursor == null ? ProjectionFrameCursor.initial() : cursor;
        if (model == null || key == null || key.dimension() != model.dimension()
                || !ProjectionVisibility.isCameraValid(camera)) {
            return new ProjectionRenderBatch(List.of(), current, new ProjectionRenderStats(1, 0, 0, 0, 0,
                    0, 0, false, model != null && model.stale(), false));
        }
        ProjectionRenderCache effectiveCache = cache == null
                ? new ProjectionRenderCache(config.effectiveCacheEntries(), config.effectiveCachedCells()) : cache;
        effectiveCache.configure(config.effectiveCacheEntries(), config.effectiveCachedCells());
        Optional<Map<GridPos, ProjectionRenderCache.CachedCell>> cached = effectiveCache.get(key);
        boolean hit = cached.isPresent() && cached.get().size() == model.cells().size()
                && cached.get().keySet().containsAll(model.cells().keySet());
        Map<GridPos, ProjectionRenderCache.CachedCell> geometry;
        if (hit) {
            geometry = cached.get();
        } else {
            geometry = buildGeometry(model);
            effectiveCache.put(key, geometry);
        }
        List<ProjectionCell> sortedCells = new ArrayList<>(model.cells().values());
        sortedCells.sort(Comparator.comparing(ProjectionCell::target, ProjectionRules.TARGET_ORDER));
        Set<GridPos> visibleOpaque = new HashSet<>();
        for (ProjectionCell cell : sortedCells)
            if (ProjectionVisibility.cellVisible(cell, camera, config)) visibleOpaque.add(cell.target());

        int maxCells = config.effectiveCellsPerFrame();
        int maxFaces = config.effectiveFacesPerFrame();
        int total = sortedCells.size();
        boolean restart = current.complete();
        int index = restart ? 0 : Math.min(Math.max(current.nextIndex(), 0), total);
        int emittedCells = restart ? 0 : current.emittedCells();
        int emittedFaces = restart ? 0 : current.emittedFaces();
        int processed = 0, frameFaces = 0, frameEmittedCells = 0;
        int skippedCulled = 0, skippedHidden = 0;
        List<ProjectionFace> faces = new ArrayList<>();

        while (index < total && processed < maxCells) {
            ProjectionCell cell = sortedCells.get(index);
            ProjectionRenderCache.CachedCell cachedCell = geometry.get(cell.target());
            if (cachedCell == null) {
                // Defensive only: a partial cache is a miss above, so full local geometry is used.
                processed++; index++; emittedCells++;
                continue;
            }
            if (!visibleOpaque.contains(cell.target())) {
                skippedCulled += cachedCell.faces().size();
                processed++; index++; emittedCells++;
                continue;
            }
            ProjectionVisibility.FaceSelection selection = ProjectionVisibility.selectFaces(cell.target(),
                    cachedCell.faces(), visibleOpaque, camera.eye());
            int remainingFaces = maxFaces - frameFaces;
            if (!selection.visibleFaces().isEmpty() && selection.visibleFaces().size() > remainingFaces
                    && frameEmittedCells > 0) {
                break; // first un-emitted cell; cursor stays on index (no budget consumed)
            }
            // First emitted cell may exceed maxFaces (never starve on a single large cell).
            skippedHidden += selection.hiddenInternal();
            skippedCulled += selection.backfaceCulled();
            if (!selection.visibleFaces().isEmpty()) {
                faces.addAll(selection.visibleFaces());
                frameFaces += selection.visibleFaces().size();
                frameEmittedCells++;
                emittedFaces += selection.visibleFaces().size();
            }
            processed++; index++; emittedCells++;
            if (frameFaces >= maxFaces && index < total) break;
        }
        boolean complete = index >= total;
        ProjectionFrameCursor next = new ProjectionFrameCursor(complete ? 0 : index, emittedCells, emittedFaces, complete);
        ProjectionRenderStats stats = new ProjectionRenderStats(1, processed, frameFaces, skippedCulled,
                skippedHidden, hit ? 1 : 0, hit ? 0 : 1, !complete, model.stale(), false);
        return new ProjectionRenderBatch(faces, next, stats);
    }
}
