package com.gtnhrts.rts.architect.hologram;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.CellAction;
import java.util.*;

/** Immutable target box and per-cell placement projection derived strictly from BuildPlan steps. */
public record HologramProjection(Optional<GridPos> targetMin, Optional<GridPos> targetMax, List<Cell> cells) {
    public record Cell(int stepIndex, GridPos target, GridPos sourceLocal, int copyIndex, CellAction action,
            String expectedBlockId, int expectedMeta, Map<String, String> expectedConfig, StructureRole role, String group) {
        public Cell {
            if (stepIndex < 0) throw new IllegalArgumentException("stepIndex must be >= 0");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(sourceLocal, "sourceLocal");
            if (copyIndex < 0) throw new IllegalArgumentException("copyIndex must be >= 0");
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(expectedBlockId, "expectedBlockId");
            expectedConfig = Map.copyOf(Objects.requireNonNull(expectedConfig, "expectedConfig"));
            Objects.requireNonNull(role, "role");
            group = group == null ? "" : group;
        }
    }
    public HologramProjection {
        targetMin = targetMin == null ? Optional.empty() : targetMin;
        targetMax = targetMax == null ? Optional.empty() : targetMax;
        cells = List.copyOf(Objects.requireNonNull(cells, "cells"));
        if (cells.isEmpty() && (targetMin.isPresent() || targetMax.isPresent()))
            throw new IllegalArgumentException("empty projection cannot have a target box");
        if (!cells.isEmpty() && (targetMin.isEmpty() || targetMax.isEmpty()))
            throw new IllegalArgumentException("non-empty projection requires a target box");
    }
    public boolean empty() { return cells.isEmpty(); }
    public boolean contains(GridPos p) {
        if (targetMin.isEmpty() || targetMax.isEmpty() || p == null) return false;
        GridPos a = targetMin.get(), b = targetMax.get();
        return p.x() >= a.x() && p.x() <= b.x() && p.y() >= a.y() && p.y() <= b.y() && p.z() >= a.z() && p.z() <= b.z();
    }
}
