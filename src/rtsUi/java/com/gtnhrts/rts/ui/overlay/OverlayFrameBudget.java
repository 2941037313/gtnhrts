package com.gtnhrts.rts.ui.overlay;

import java.util.Objects;

/** Fixed per-frame bounds and deterministic truncation counters; never reads a clock or allocates threads. */
public final class OverlayFrameBudget {
    public static final int DEFAULT_MAX_OVERLAYS = 64;
    public static final int DEFAULT_MAX_MARKERS = 1024;
    public static final int DEFAULT_MAX_PATH_POINTS = 2048;
    public static final int DEFAULT_MAX_LABELS = 256;
    private final int maxOverlays, maxMarkers, maxPathPoints, maxLabels;
    private int overlaysDrawn, markersDrawn, pathPointsDrawn, labelsDrawn;
    private boolean truncated;
    public OverlayFrameBudget() { this(DEFAULT_MAX_OVERLAYS, DEFAULT_MAX_MARKERS, DEFAULT_MAX_PATH_POINTS, DEFAULT_MAX_LABELS); }
    public OverlayFrameBudget(int maxOverlays, int maxMarkers, int maxPathPoints, int maxLabels) {
        if (maxOverlays < 1 || maxMarkers < 1 || maxPathPoints < 1 || maxLabels < 1)
            throw new IllegalArgumentException("overlay frame limits must be positive");
        this.maxOverlays = maxOverlays; this.maxMarkers = maxMarkers; this.maxPathPoints = maxPathPoints; this.maxLabels = maxLabels;
    }
    public int maxOverlays() { return maxOverlays; }
    public int maxMarkers() { return maxMarkers; }
    public int maxPathPoints() { return maxPathPoints; }
    public int maxLabels() { return maxLabels; }
    public boolean acceptOverlay() { if (overlaysDrawn >= maxOverlays) { truncated = true; return false; } overlaysDrawn++; return true; }
    public boolean acceptMarker() { if (markersDrawn >= maxMarkers) { truncated = true; return false; } markersDrawn++; return true; }
    public boolean acceptPathPoint() { if (pathPointsDrawn >= maxPathPoints) { truncated = true; return false; } pathPointsDrawn++; return true; }
    public boolean acceptLabel() { if (labelsDrawn >= maxLabels) { truncated = true; return false; } labelsDrawn++; return true; }
    public boolean truncated() { return truncated; }
    public int overlaysDrawn() { return overlaysDrawn; }
    public int markersDrawn() { return markersDrawn; }
    public int pathPointsDrawn() { return pathPointsDrawn; }
    public int labelsDrawn() { return labelsDrawn; }
    public void markTruncated() { truncated = true; }
    @Override public String toString() {
        return Objects.toString(overlaysDrawn) + "/" + maxOverlays + "," + markersDrawn + "/" + maxMarkers + ","
                + pathPointsDrawn + "/" + maxPathPoints + "," + labelsDrawn + "/" + maxLabels + ",truncated=" + truncated;
    }
}
