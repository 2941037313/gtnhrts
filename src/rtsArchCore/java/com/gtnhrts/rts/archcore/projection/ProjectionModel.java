package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;

/** Immutable read-only projection model plus deterministic hash and API ProjectionState projection. */
public record ProjectionModel(String planId, String planHash, long worldRevision, int dimension,
        Map<GridPos, ProjectionCell> cells, Map<ItemKey, Integer> required, Map<ItemKey, Integer> available,
        Map<ItemKey, Integer> missing, List<GridPos> blocked, boolean stale, boolean materialKnown,
        List<ProjectionIssue> issues, ProjectionSummary summary, String modelHash) {
    public ProjectionModel {
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(planHash, "planHash");
        if (worldRevision < 0) throw new IllegalArgumentException("negative worldRevision");
        Objects.requireNonNull(summary, "summary");
        if (summary.stale() != stale || summary.materialKnown() != materialKnown)
            throw new IllegalArgumentException("summary stale/materialKnown mismatch");
        Objects.requireNonNull(cells, "cells");
        LinkedHashMap<GridPos, ProjectionCell> ordered = new LinkedHashMap<>();
        List<GridPos> computedBlocked = new ArrayList<>();
        for (Map.Entry<GridPos, ProjectionCell> e : cells.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || !e.getKey().equals(e.getValue().target()))
                throw new IllegalArgumentException("cell key/target mismatch");
            ordered.put(e.getKey(), e.getValue());
            if (e.getValue().status() == ProjectionStatus.BLOCKED) computedBlocked.add(e.getKey());
        }
        cells = Collections.unmodifiableMap(ordered);
        required = itemMap(required, "required");
        available = itemMap(available, "available");
        missing = itemMap(missing, "missing");
        for (Map.Entry<ItemKey, Integer> e : required.entrySet()) {
            int expected = Math.max(0, e.getValue() - available.getOrDefault(e.getKey(), 0));
            if (missing.getOrDefault(e.getKey(), 0) != expected)
                throw new IllegalArgumentException("missing must equal max(0, required - available)");
        }
        for (Map.Entry<ItemKey, Integer> e : missing.entrySet())
            if (e.getValue() > 0 && !required.containsKey(e.getKey()))
                throw new IllegalArgumentException("missing key not present in required");
        if (blocked == null) throw new IllegalArgumentException("blocked required");
        blocked = List.copyOf(blocked);
        if (!blocked.equals(computedBlocked)) throw new IllegalArgumentException("blocked order/content mismatch with cells");
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        if (summary.total() != cells.size()) throw new IllegalArgumentException("summary total mismatch");
        for (ProjectionStatus status : ProjectionStatus.values())
            if (summary.count(status) != (int) cells.values().stream().filter(c -> c.status() == status).count())
                throw new IllegalArgumentException("summary count mismatch for " + status);
        if (modelHash == null || modelHash.isBlank()) throw new IllegalArgumentException("modelHash required");
    }
    private static Map<ItemKey, Integer> itemMap(Map<ItemKey, Integer> source, String name) {
        Objects.requireNonNull(source, name);
        TreeMap<ItemKey, Integer> sorted = new TreeMap<>(ProjectionRules.ITEM_ORDER);
        for (Map.Entry<ItemKey, Integer> e : source.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() < 0)
                throw new IllegalArgumentException(name + " amounts must be non-negative");
            sorted.put(e.getKey(), e.getValue());
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
    /** Read-only API projection; iterates canonical target order. */
    public ProjectionState state() {
        TreeMap<GridPos, ProjectionStatus> statuses = new TreeMap<>(ProjectionRules.TARGET_ORDER);
        for (Map.Entry<GridPos, ProjectionCell> e : cells.entrySet()) statuses.put(e.getKey(), e.getValue().status());
        return new ProjectionState(planId, statuses, required, available, missing, blocked, stale);
    }
}
