package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.BlueprintLimits;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Standard limits and pure boundary checks; exceedance is reported, never truncated. */
public final class BlueprintLimitsSupport {
    private BlueprintLimitsSupport() { }
    public static BlueprintLimits standard() {
        return new BlueprintLimits(BlueprintLimits.MAX_BLUEPRINT_BYTES, BlueprintLimits.MAX_CELLS,
                BlueprintLimits.MAX_DIM, BlueprintLimits.MAX_NBT_DEPTH);
    }
    public static boolean withinBytes(long bytes, BlueprintLimits limits) { return bytes >= 0L && bytes <= Objects.requireNonNull(limits).maxBytes(); }
    public static boolean withinCells(long cells, BlueprintLimits limits) { return cells >= 0L && cells <= Objects.requireNonNull(limits).maxCells(); }
    public static boolean withinDimension(int axis, BlueprintLimits limits) { return axis >= 1 && axis <= Objects.requireNonNull(limits).maxDimension(); }
    public static boolean withinDepth(int depth, BlueprintLimits limits) { return depth >= 0 && depth <= Objects.requireNonNull(limits).maxNbtDepth(); }
    /** Limit-only findings (dimension/cell/depth); structural zero/negative dimensions are validator BOUNDS_INVALID. */
    public static List<BlueprintIssue> limitIssues(Blueprint blueprint, BlueprintLimits limits) {
        Objects.requireNonNull(blueprint); Objects.requireNonNull(limits);
        List<BlueprintIssue> out = new ArrayList<>(); GridPos s = blueprint.size();
        if (s.x() > limits.maxDimension() || s.y() > limits.maxDimension() || s.z() > limits.maxDimension())
            out.add(BlueprintIssues.blocker(BlueprintIssues.LIMIT_EXCEEDED, null, "dimension exceeds maxDimension"));
        if (blueprint.cells().size() > limits.maxCells()) out.add(BlueprintIssues.blocker(BlueprintIssues.LIMIT_EXCEEDED, null, "cell count exceeds maxCells"));
        for (Map.Entry<GridPos, BlueprintCell> e : blueprint.cells().entrySet()) {
            BlueprintCell c = e.getValue(); if (c == null) continue;
            for (Map.Entry<String, String> field : c.beFields().entrySet()) {
                String validation = BeFieldCodec.validationCode(field.getValue(), Integer.MAX_VALUE);
                if (BlueprintIssues.LIMIT_EXCEEDED.equals(validation))
                    out.add(BlueprintIssues.blocker(BlueprintIssues.LIMIT_EXCEEDED, c.local(), "beFields depth exceeds maxNbtDepth: " + field.getKey()));
                else if (validation == null && BeFieldCodec.depth(BeFieldCodec.decode(field.getValue(), Integer.MAX_VALUE)) > limits.maxNbtDepth())
                    out.add(BlueprintIssues.blocker(BlueprintIssues.LIMIT_EXCEEDED, c.local(), "beFields depth exceeds maxNbtDepth: " + field.getKey()));
            }
        }
        return List.copyOf(out);
    }
    public static List<BlueprintIssue> dimensionIssues(GridPos size, BlueprintLimits limits) {
        Objects.requireNonNull(limits); List<BlueprintIssue> out = new ArrayList<>();
        if (size == null) { out.add(BlueprintIssues.blocker(BlueprintIssues.BOUNDS_INVALID, null, "size is null")); return List.copyOf(out); }
        if (size.x() <= 0 || size.y() <= 0 || size.z() <= 0) out.add(BlueprintIssues.blocker(BlueprintIssues.BOUNDS_INVALID, null, "size must be positive on every axis"));
        else if (size.x() > limits.maxDimension() || size.y() > limits.maxDimension() || size.z() > limits.maxDimension())
            out.add(BlueprintIssues.blocker(BlueprintIssues.LIMIT_EXCEEDED, null, "dimension exceeds maxDimension"));
        return List.copyOf(out);
    }
}
