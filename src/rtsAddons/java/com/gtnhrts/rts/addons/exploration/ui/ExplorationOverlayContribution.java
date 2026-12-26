package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.ui.MapProjection;
import com.gtnhrts.rts.api.ui.OverlayKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Neutral P114-compatible overlay descriptor. Data values are sanitized primitives (no seeds,
 * positions as forbidden keys, player data or nested objects). Projection is supplied by P107
 * MapProjection; a failed projection is explicit rather than clamped.
 */
public record ExplorationOverlayContribution(String id, ModuleId owner, OverlayKind kind, double zOrder,
        boolean passThrough, Map<String, Object> data) {
    public ExplorationOverlayContribution {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("overlay id required");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(data, "data");
        if (!Double.isFinite(zOrder)) throw new IllegalArgumentException("zOrder must be finite");
        if (passThrough && kind != OverlayKind.HUD) {
            throw new IllegalArgumentException("passThrough is only legal for HUD overlays");
        }
        LinkedHashMap<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : data.entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null) {
                throw new IllegalArgumentException("overlay data key/value required");
            }
            String lower = e.getKey().toLowerCase(java.util.Locale.ROOT);
            if (lower.equals("x") || lower.equals("y") || lower.equals("z")
                    || lower.contains("seed") || lower.contains("token") || lower.contains("secret")
                    || lower.contains("password") || lower.contains("confirm") || lower.contains("chat")
                    || lower.contains("exception") || lower.contains("playername") || lower.contains("position")
                    || lower.contains("coords")) {
                throw new IllegalArgumentException("unsafe overlay data key");
            }
            Object value = e.getValue();
            if (!(value instanceof String || value instanceof Number || value instanceof Boolean
                    || value instanceof Character || value instanceof Enum<?>)) {
                throw new IllegalArgumentException("overlay data must be primitive/safe");
            }
            copy.put(e.getKey(), value);
        }
        data = Collections.unmodifiableMap(copy);
    }

    public static List<ExplorationOverlayContribution> from(ExplorationViewModel view, MapProjection projection) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(projection, "projection");
        if (view.unavailable()) return List.of();
        ModuleId owner = ExplorationUiModule.MODULE_ID;
        List<ExplorationOverlayContribution> out = new ArrayList<>();
        RadarView radar = view.radar();
        LinkedHashMap<String, Object> region = new LinkedHashMap<>();
        region.put("centerA", radar.center().x());
        region.put("centerB", radar.center().y());
        region.put("centerC", radar.center().z());
        region.put("radius", radar.radius());
        region.put("scannedKnown", radar.scannedKnown());
        region.put("unscanned", radar.unscanned());
        region.put("unloaded", radar.unloaded());
        region.put("measuredCount", radar.measuredCount());
        region.put("inferredCount", radar.inferredCount());
        region.put("predictedExcluded", radar.predictedExcluded());
        region.put("stale", radar.stale());
        region.put("partial", radar.partial());
        region.put("scannedEmpty", radar.scannedEmpty());
        region.put("radiusLimited", radar.radiusLimited());
        out.add(new ExplorationOverlayContribution("exploration:radar", owner, OverlayKind.MAP_REGION, 10.0d,
                false, region));
        for (MapMarker marker : view.markers()) {
            double[] projected = project(projection, marker.x(), marker.y(), marker.z());
            boolean ok = projected != null;
            LinkedHashMap<String, Object> markerData = new LinkedHashMap<>();
            markerData.put("markerId", marker.markerId());
            markerData.put("layer", marker.layer());
            markerData.put("grade", marker.grade());
            markerData.put("styleKey", marker.labelKey());
            markerData.put("actionability", marker.actionability());
            markerData.put("projected", ok);
            markerData.put("screenA", ok ? projected[0] : 0.0d);
            markerData.put("screenB", ok ? projected[1] : 0.0d);
            double base = 20.0d + marker.layer().ordinal();
            out.add(new ExplorationOverlayContribution("exploration:marker:" + marker.markerId(), owner,
                    OverlayKind.MAP_MARKER, base, false, markerData));
            LinkedHashMap<String, Object> label = new LinkedHashMap<>();
            label.put("markerId", marker.markerId());
            label.put("labelKey", marker.labelKey());
            label.put("layer", marker.layer());
            label.put("projected", ok);
            label.put("screenA", ok ? projected[0] : 0.0d);
            label.put("screenB", ok ? projected[1] : 0.0d);
            out.add(new ExplorationOverlayContribution("exploration:label:" + marker.markerId(), owner,
                    OverlayKind.MAP_LABEL, base + 0.5d, false, label));
        }
        for (ExplorationRoute route : view.routes()) {
            RoutePreview preview = RoutePreview.from(route, view.worldRevision(), projection);
            if (!preview.drawsSegments()) continue;
            int segments = 0;
            for (int i = 1; i < preview.points().size(); i++) {
                if (preview.points().get(i - 1).projected() && preview.points().get(i).projected()) segments++;
            }
            LinkedHashMap<String, Object> path = new LinkedHashMap<>();
            path.put("routeId", preview.routeId());
            path.put("styleKey", preview.styleKey());
            path.put("walkability", preview.walkability());
            path.put("previewOnly", preview.previewOnly());
            path.put("stale", preview.stale());
            path.put("projectedCount", preview.projectedCount());
            path.put("breakCount", preview.breakCount());
            path.put("segmentCount", segments);
            out.add(new ExplorationOverlayContribution("exploration:path:" + preview.routeId(), owner,
                    OverlayKind.MAP_PATH, 40.0d, false, path));
        }
        return List.copyOf(out);
    }

    private static double[] project(MapProjection projection, int x, int y, int z) {
        try {
            double[] xy = projection.worldToScreen(x, y, z);
            if (xy == null || xy.length != 2 || !Double.isFinite(xy[0]) || !Double.isFinite(xy[1])) return null;
            return new double[]{xy[0], xy[1]};
        } catch (RuntimeException failure) {
            return null;
        }
    }
}
