package com.gtnhrts.rts.api.blueprint;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable portable blueprint: source size, cells keyed by local coordinate, an anchor and issues.
 * {@code meta.cellCount} must describe {@code cells.size()}, missing cells stay present in the
 * content and are reported through issues, and material lists are never trusted from imported
 * files. Structural consistency of these cross-field rules is enforced by P079's model validator
 * so invalid input can be reported as structured issues.
 */
public record Blueprint(
        String blueprintId,
        String name,
        BlueprintMeta meta,
        GridPos size,
        Map<GridPos, BlueprintCell> cells,
        BlueprintAnchor anchor,
        List<BlueprintIssue> issues) {

    public Blueprint {
        Objects.requireNonNull(blueprintId, "blueprintId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(meta, "meta");
        Objects.requireNonNull(size, "size");
        cells = Map.copyOf(Objects.requireNonNull(cells, "cells"));
        Objects.requireNonNull(anchor, "anchor");
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
    }
}
