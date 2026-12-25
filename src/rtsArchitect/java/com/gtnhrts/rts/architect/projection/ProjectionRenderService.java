package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import java.util.*;

/**
 * Stateful but per-instance render service: source lookup, hidden gate, cumulative stats and
 * bounded cached frame planning. It never derives models, mutates the world, or touches tasks.
 */
public final class ProjectionRenderService {
    public static final String MODULE_ID = "architect.projection";
    public static final String DIAG_REASON_CODE = "RTS-BLD-032";
    private final ProjectionRenderSource source;
    private final ProjectionRenderSink sink;
    private final ProjectionRenderConfig config;
    private final DiagnosticSink diagnostics;
    private final ProjectionRenderCache cache = new ProjectionRenderCache();
    private final ProjectionFramePlanner planner = new ProjectionFramePlanner();
    private ProjectionFrameCursor cursor = ProjectionFrameCursor.initial();
    private ProjectionRenderStats lastStats = ProjectionRenderStats.initial();
    private boolean hidden;
    private int dimension;
    private long diagnosticSeq;
    private long lastTick;

    public ProjectionRenderService() {
        this(Optional::empty, (batch, camera) -> { }, ProjectionRenderConfig.defaults(), null);
    }
    public ProjectionRenderService(ProjectionRenderSource source, ProjectionRenderSink sink) {
        this(source, sink, ProjectionRenderConfig.defaults(), null);
    }
    public ProjectionRenderService(ProjectionRenderSource source, ProjectionRenderSink sink,
            ProjectionRenderConfig config, DiagnosticSink diagnostics) {
        this.source = source == null ? Optional::empty : source;
        this.sink = sink == null ? (batch, camera) -> { } : sink;
        this.config = config == null ? ProjectionRenderConfig.defaults() : config;
        this.diagnostics = diagnostics;
    }
    public void setDimension(int dimension) { this.dimension = dimension; }
    public int dimension() { return dimension; }
    public ProjectionRenderConfig config() { return config; }
    public ProjectionRenderCache cache() { return cache; }
    public void setHidden(boolean hidden) {
        this.hidden = hidden;
        lastStats = new ProjectionRenderStats(lastStats.frames(), lastStats.lastCells(), lastStats.lastFaces(),
                lastStats.skippedCulled(), lastStats.skippedHiddenFace(), lastStats.cacheHits(),
                lastStats.cacheMisses(), lastStats.budgetExhausted(), lastStats.stale(), hidden);
    }
    public boolean isHidden() { return hidden; }
    public ProjectionRenderStats stats() { return lastStats; }
    public void invalidate(String planId) { cache.invalidate(planId); }
    /** Instance teardown: drops cached geometry and continuation; no static state exists. */
    public void clear() { cache.clear(); cursor = ProjectionFrameCursor.initial(); }

    public void renderFrame(ProjectionCamera camera, long tick) {
        lastTick = tick;
        long frames = lastStats.frames() == Long.MAX_VALUE ? Long.MAX_VALUE : lastStats.frames() + 1;
        if (hidden) {
            ProjectionRenderStats next = new ProjectionRenderStats(frames, 0, 0, 0, 0,
                    lastStats.cacheHits(), lastStats.cacheMisses(), false, false, true);
            deliver(new ProjectionRenderBatch(List.of(), cursor, next), camera);
            return;
        }
        ProjectionModel model = null;
        try {
            Optional<ProjectionModel> current = source.currentModel();
            if (current != null) model = current.orElse(null);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            diagnose("source", failure);
        }
        if (model == null) {
            ProjectionRenderStats next = new ProjectionRenderStats(frames, 0, 0, 0, 0,
                    lastStats.cacheHits(), lastStats.cacheMisses(), false, false, false);
            deliver(new ProjectionRenderBatch(List.of(), cursor, next), camera);
            return;
        }
        ProjectionRenderKey key = new ProjectionRenderKey(model.planId(), model.planHash(), model.worldRevision(),
                model.modelHash(), config.configHash(), dimension);
        ProjectionRenderBatch planned = planner.plan(model, camera, config, key, cursor, cache);
        cursor = planned.next();
        ProjectionRenderStats delta = planned.stats();
        ProjectionRenderStats cumulative = new ProjectionRenderStats(frames, delta.lastCells(), delta.lastFaces(),
                delta.skippedCulled(), delta.skippedHiddenFace(), saturatingAdd(lastStats.cacheHits(), delta.cacheHits()),
                saturatingAdd(lastStats.cacheMisses(), delta.cacheMisses()), delta.budgetExhausted(), delta.stale(),
                delta.hidden());
        lastStats = cumulative;
        deliver(new ProjectionRenderBatch(planned.faces(), cursor, cumulative), camera);
    }
    private void deliver(ProjectionRenderBatch batch, ProjectionCamera camera) {
        lastStats = batch.stats();
        try {
            sink.draw(batch, camera);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            diagnose("sink", failure);
        }
    }
    private void diagnose(String phase, Throwable failure) {
        if (diagnostics == null) return;
        long seq = diagnosticSeq == Long.MAX_VALUE ? Long.MAX_VALUE : ++diagnosticSeq;
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("phase", phase);
        fields.put("exceptionClass", failure == null ? "" : failure.getClass().getName());
        DiagnosticEvent event = new DiagnosticEvent(seq, lastTick, MODULE_ID, DIAG_REASON_CODE, Severity.WARN,
                "render_frame", "projection-render", fields, failure == null ? "" : failure.getClass().getName(), "");
        try { diagnostics.emit(event); }
        catch (RuntimeException | LinkageError | AssertionError ignored) { }
    }
    private static int saturatingAdd(int a, int b) {
        long sum = (long) a + b;
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }
}
