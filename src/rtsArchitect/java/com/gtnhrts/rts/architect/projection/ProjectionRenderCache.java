package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.*;

/**
 * Bounded in-memory LRU of render-only geometry keyed by the full render key.
 * No model/plan/world/status decision is retained, and no static state exists.
 */
public final class ProjectionRenderCache {
    public record CachedCell(GridPos target, List<ProjectionFace> faces) {
        public CachedCell {
            Objects.requireNonNull(target, "target");
            faces = List.copyOf(Objects.requireNonNull(faces, "faces"));
        }
    }
    private final LinkedHashMap<ProjectionRenderKey, Map<GridPos, CachedCell>> entries;
    private int maxEntries;
    private int maxCells;
    public ProjectionRenderCache() { this(ProjectionRenderConfig.DEFAULT_CACHE_ENTRIES, ProjectionRenderConfig.DEFAULT_CACHE_CELLS); }
    public ProjectionRenderCache(int maxEntries, int maxCells) {
        entries = new LinkedHashMap<>(16, 0.75f, true);
        configure(maxEntries, maxCells);
    }
    public synchronized void configure(int maxEntries, int maxCells) {
        this.maxEntries = maxEntries > 0 ? maxEntries : ProjectionRenderConfig.DEFAULT_CACHE_ENTRIES;
        this.maxCells = maxCells > 0 ? maxCells : ProjectionRenderConfig.DEFAULT_CACHE_CELLS;
        trimEntries();
        trimCells();
    }
    public synchronized Optional<Map<GridPos, CachedCell>> get(ProjectionRenderKey key) {
        if (key == null) return Optional.empty();
        return Optional.ofNullable(entries.get(key));
    }
    public synchronized void put(ProjectionRenderKey key, Map<GridPos, CachedCell> cells) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(cells, "cells");
        List<Map.Entry<GridPos, CachedCell>> sorted = new ArrayList<>(cells.entrySet());
        sorted.sort(Comparator.comparing(Map.Entry::getKey, ProjectionRulesCompat.TARGET_ORDER));
        LinkedHashMap<GridPos, CachedCell> retained = new LinkedHashMap<>();
        for (Map.Entry<GridPos, CachedCell> e : sorted) {
            if (e.getKey() == null || e.getValue() == null || !e.getKey().equals(e.getValue().target()))
                throw new IllegalArgumentException("cached cell key/target mismatch");
            if (retained.size() >= maxCells) break;
            retained.put(e.getKey(), e.getValue());
        }
        entries.remove(key);
        entries.put(key, Collections.unmodifiableMap(retained));
        trimEntries();
        trimCells();
    }
    public synchronized void invalidate(String planId) {
        if (planId == null) return;
        entries.keySet().removeIf(k -> k.planId().equals(planId));
    }
    public synchronized void clear() { entries.clear(); }
    public synchronized int size() { return entries.size(); }
    public synchronized int cachedCells() {
        int total = 0;
        for (Map<GridPos, CachedCell> m : entries.values()) total += m.size();
        return total;
    }
    private void trimEntries() {
        Iterator<ProjectionRenderKey> it = entries.keySet().iterator();
        while (entries.size() > maxEntries && it.hasNext()) { it.next(); it.remove(); }
    }
    private void trimCells() {
        for (Map.Entry<ProjectionRenderKey, Map<GridPos, CachedCell>> e : entries.entrySet()) {
            Map<GridPos, CachedCell> m = e.getValue();
            if (m.size() <= maxCells) continue;
            LinkedHashMap<GridPos, CachedCell> cut = new LinkedHashMap<>();
            for (Map.Entry<GridPos, CachedCell> c : m.entrySet()) {
                if (cut.size() >= maxCells) break;
                cut.put(c.getKey(), c.getValue());
            }
            e.setValue(Collections.unmodifiableMap(cut));
        }
    }
    /** Local comparator avoids depending on mutable/static state elsewhere. */
    private static final class ProjectionRulesCompat {
        static final Comparator<GridPos> TARGET_ORDER = Comparator.comparingInt(GridPos::x)
                .thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);
    }
}
