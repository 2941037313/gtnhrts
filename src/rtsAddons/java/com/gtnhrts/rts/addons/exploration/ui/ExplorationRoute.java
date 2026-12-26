package com.gtnhrts.rts.addons.exploration.ui;

import java.util.List;
import java.util.Objects;

/** Route nodes are only those supplied by the read-only source; P119 never generates/searches them. */
public record ExplorationRoute(String routeId, long revision, long worldRevision, Walkability walkability,
        List<Node> nodes, String labelKey, boolean previewOnly) {
    public enum Walkability {
        CONFIRMED,
        UNKNOWN
    }

    public record Node(int x, int y, int z) {
    }

    public ExplorationRoute {
        if (routeId == null || routeId.isBlank()) throw new IllegalArgumentException("routeId required");
        if (revision < 0 || worldRevision < 0) throw new IllegalArgumentException("negative route revision");
        Objects.requireNonNull(walkability, "walkability");
        nodes = List.copyOf(Objects.requireNonNull(nodes, "nodes"));
        for (Node n : nodes) Objects.requireNonNull(n, "node");
        if (labelKey == null || labelKey.isBlank()) throw new IllegalArgumentException("route label required");
    }

    public boolean safeOrExecutable() {
        return false;
    }

    public boolean uncertainStyle() {
        return walkability == Walkability.UNKNOWN || previewOnly;
    }

    public String styleKey() {
        if (previewOnly) return ExplorationUiKeys.ROUTE_PREVIEW_ONLY;
        return walkability == Walkability.UNKNOWN ? ExplorationUiKeys.ROUTE_UNKNOWN : ExplorationUiKeys.ROUTE_CONFIRMED;
    }
}
