package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.ui.MapProjection;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Display-only projection result. Unprojectable nodes are explicit breaks and never clamped to screen.
 * No route supplied => no fabricated straight line; no action is enabled by a preview.
 */
public record RoutePreview(String routeId, long revision, ExplorationRoute.Walkability walkability,
        boolean previewOnly, String labelKey, String styleKey, boolean drawsSegments, int projectedCount,
        int breakCount, boolean stale, boolean unavailable, List<ProjectedPoint> points) {
    public record ProjectedPoint(int nodeIndex, boolean projected, double screenX, double screenY) {
        public ProjectedPoint {
            if (nodeIndex < 0) throw new IllegalArgumentException("nodeIndex must be >= 0");
            if (projected && (!Double.isFinite(screenX) || !Double.isFinite(screenY))) {
                throw new IllegalArgumentException("projected coordinates must be finite");
            }
        }
    }

    public RoutePreview {
        Objects.requireNonNull(walkability, "walkability");
        Objects.requireNonNull(styleKey, "styleKey");
        points = List.copyOf(Objects.requireNonNull(points, "points"));
    }

    public static RoutePreview none(String labelKey) {
        return new RoutePreview("", -1L, ExplorationRoute.Walkability.UNKNOWN, true, labelKey,
                ExplorationUiKeys.ROUTE_UNAVAILABLE, false, 0, 0, false, true, List.of());
    }

    public static RoutePreview from(ExplorationRoute route, long currentWorldRevision, MapProjection projection) {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(projection, "projection");
        List<ProjectedPoint> points = new ArrayList<>(route.nodes().size());
        int projected = 0;
        for (int i = 0; i < route.nodes().size(); i++) {
            ExplorationRoute.Node node = route.nodes().get(i);
            double[] xy;
            try {
                xy = projection.worldToScreen(node.x(), node.y(), node.z());
            } catch (RuntimeException invalid) {
                xy = null;
            }
            boolean ok = xy != null && xy.length == 2 && Double.isFinite(xy[0]) && Double.isFinite(xy[1]);
            if (ok) {
                projected++;
                points.add(new ProjectedPoint(i, true, xy[0], xy[1]));
            } else {
                points.add(new ProjectedPoint(i, false, Double.NaN, Double.NaN));
            }
        }
        int breaks = 0;
        for (int i = 1; i < points.size(); i++) {
            if (!points.get(i - 1).projected() || !points.get(i).projected()) breaks++;
        }
        boolean stale = route.worldRevision() != currentWorldRevision;
        boolean unavailable = route.nodes().isEmpty();
        boolean draws = projected >= 2 && hasProjectedSegment(points);
        return new RoutePreview(route.routeId(), route.revision(), route.walkability(), route.previewOnly(),
                route.labelKey(), route.styleKey(), draws, projected, breaks, stale, unavailable, points);
    }

    private static boolean hasProjectedSegment(List<ProjectedPoint> points) {
        for (int i = 1; i < points.size(); i++) {
            if (points.get(i - 1).projected() && points.get(i).projected()) return true;
        }
        return false;
    }

    public boolean canStartOrExecute() {
        return false;
    }
}
