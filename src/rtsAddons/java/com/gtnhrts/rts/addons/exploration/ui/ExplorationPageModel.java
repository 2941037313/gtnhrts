package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.ui.MapProjection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Single-instance page assembly/filter/draft state (never static, never persisted). Every refresh
 * reads its source; the bounded one-source cache is display-only and never treated as live state.
 */
public final class ExplorationPageModel {
    public static final int MAX_MARKERS_PER_LAYER = 256;
    public static final int MAX_MARKERS_TOTAL = 512;
    public static final int MAX_RADAR_RADIUS = 64;

    private static final Comparator<MapMarker> MARKER_ORDER = Comparator
            .comparingInt((MapMarker m) -> m.layer().ordinal())
            .thenComparingInt(m -> m.grade().ordinal())
            .thenComparingInt(MapMarker::y).thenComparingInt(MapMarker::z).thenComparingInt(MapMarker::x)
            .thenComparing(MapMarker::markerId);

    private final ExplorationViewSource source;
    private EvidenceFilter filter = EvidenceFilter.defaults();
    private String lastKey;
    private String lastScope = "";
    private int lastDimension = -1;
    private ExplorationViewSource.SourceView lastSource;
    private ExplorationViewModel lastView;
    private RoutePreview lastRoutePreview;

    public ExplorationPageModel(ExplorationViewSource source) {
        this.source = Objects.requireNonNull(source, "source");
    }

    public synchronized ExplorationViewModel refresh(String viewKey) {
        if (viewKey == null || viewKey.isBlank()) return unavailable(ExplorationUiKeys.UNAVAILABLE);
        ExplorationViewSource.SourceView src;
        try {
            Optional<ExplorationViewSource.SourceView> read = source.read(viewKey);
            if (read == null || read.isEmpty()) return unavailable(ExplorationUiKeys.UNAVAILABLE);
            src = read.get();
        } catch (RuntimeException failure) {
            return unavailable(ExplorationUiKeys.ERROR_PLACEHOLDER);
        }
        if (src.unavailableReason() != null && !src.unavailableReason().isBlank()) {
            lastSource = null;
            lastView = null;
            return unavailable(src.unavailableReason());
        }
        boolean scopeChanged = lastSource == null || !lastScope.equals(src.scopeKey())
                || lastDimension != src.dimension();
        if (scopeChanged) {
            filter = EvidenceFilter.defaults();
            lastRoutePreview = null;
        }
        lastKey = viewKey;
        lastScope = src.scopeKey();
        lastDimension = src.dimension();
        lastSource = src;
        ExplorationViewModel vm = assemble(src, filter);
        if (filter.selectedMarkerId() != null && vm.markers().stream()
                .noneMatch(m -> m.markerId().equals(filter.selectedMarkerId()))) {
            filter = filter.select(null);
            vm = assemble(src, filter);
        }
        lastView = vm;
        return vm;
    }

    public synchronized ExplorationViewModel refresh() {
        if (lastKey == null) return unavailable(ExplorationUiKeys.UNAVAILABLE);
        return refresh(lastKey);
    }

    public synchronized Optional<ExplorationViewModel> current() {
        return Optional.ofNullable(lastView);
    }

    public synchronized EvidenceFilter filter() {
        return filter;
    }

    public synchronized ExplorationViewModel setLayerVisible(MarkerLayer layer, boolean visible) {
        filter = filter.withLayer(layer, visible);
        return rebuildFromLastSource();
    }

    public synchronized ExplorationViewModel selectMarker(String markerId) {
        String candidate = markerId;
        boolean present = candidate != null && lastView != null && lastView.markers().stream()
                .anyMatch(m -> m.markerId().equals(candidate));
        filter = filter.select(present ? candidate : null);
        return rebuildFromLastSource();
    }

    public synchronized ExplorationViewModel resetFilter() {
        filter = EvidenceFilter.defaults();
        return rebuildFromLastSource();
    }

    private ExplorationViewModel rebuildFromLastSource() {
        if (lastSource == null) return unavailable(ExplorationUiKeys.UNAVAILABLE);
        ExplorationViewModel vm = assemble(lastSource, filter);
        if (filter.selectedMarkerId() != null && vm.markers().stream()
                .noneMatch(m -> m.markerId().equals(filter.selectedMarkerId()))) {
            filter = filter.select(null);
            vm = assemble(lastSource, filter);
        }
        lastView = vm;
        return vm;
    }

    public synchronized RoutePreview previewRoute(String routeId, MapProjection projection) {
        if (lastSource == null || routeId == null || projection == null) {
            return RoutePreview.none(ExplorationUiKeys.ROUTE_UNAVAILABLE);
        }
        for (ExplorationRoute route : lastSource.routes()) {
            if (route.routeId().equals(routeId)) {
                lastRoutePreview = RoutePreview.from(route, lastSource.worldRevision(), projection);
                return lastRoutePreview;
            }
        }
        lastRoutePreview = null;
        return RoutePreview.none(ExplorationUiKeys.ROUTE_UNAVAILABLE);
    }

    public synchronized Optional<RoutePreview> lastRoutePreview() {
        return Optional.ofNullable(lastRoutePreview);
    }

    private ExplorationViewModel unavailable(String reason) {
        lastSource = null;
        lastView = null;
        lastRoutePreview = null;
        ExplorationViewModel vm = new ExplorationViewModel("", 0, -1L, -1L, -1L, List.of(),
                RadarView.unavailable(0, 0, 0), List.of(), ScanPanelView.unavailable(reason), true, true, reason,
                filter, Map.of(), 0, 0, false);
        return vm;
    }

    /** Deterministic pure assembly from an already-read source view and display filter. */
    public static ExplorationViewModel assemble(ExplorationViewSource.SourceView src, EvidenceFilter filter) {
        Objects.requireNonNull(src, "source");
        Objects.requireNonNull(filter, "filter");
        List<Deposit> deposits = new ArrayList<>();
        for (Deposit d : src.deposits()) {
            if (d.dimension() == src.dimension()) deposits.add(d);
        }
        List<OreEvidence> evidence = new ArrayList<>();
        for (OreEvidence e : src.evidence()) {
            if (e.dimension() == src.dimension()) evidence.add(e);
        }
        List<ScanResult> scans = new ArrayList<>();
        for (ScanResult s : src.scans()) {
            if (s.dimension() == src.dimension() && s.scope().equals(src.scopeKey())) scans.add(s);
        }
        List<MapMarker> raw = new ArrayList<>();
        int unknown = 0;
        for (Deposit d : deposits) {
            if (d.grade() == EvidenceGrade.UNKNOWN) {
                unknown++;
                continue;
            }
            try {
                raw.add(MapMarker.fromDeposit(d));
            } catch (RuntimeException invalid) {
                unknown++;
            }
        }
        for (OreEvidence e : evidence) {
            if (e.grade() == EvidenceGrade.UNKNOWN) {
                unknown++;
                continue;
            }
            try {
                raw.add(MapMarker.fromEvidence(e));
            } catch (RuntimeException invalid) {
                unknown++;
            }
        }
        raw.sort(MARKER_ORDER);
        EnumMap<MarkerLayer, Integer> counts = new EnumMap<>(MarkerLayer.class);
        for (MarkerLayer layer : MarkerLayer.values()) counts.put(layer, 0);
        for (MapMarker marker : raw) counts.merge(marker.layer(), 1, Integer::sum);
        int[] keptPerLayer = new int[MarkerLayer.values().length];
        List<MapMarker> capped = new ArrayList<>();
        for (MapMarker marker : raw) {
            int idx = marker.layer().ordinal();
            if (keptPerLayer[idx] >= MAX_MARKERS_PER_LAYER) continue;
            if (capped.size() >= MAX_MARKERS_TOTAL) break;
            keptPerLayer[idx]++;
            capped.add(marker);
        }
        boolean limited = capped.size() < raw.size();
        List<MapMarker> visible = new ArrayList<>();
        for (MapMarker marker : capped) if (filter.shows(marker.layer())) visible.add(marker);
        boolean stale = src.stale();
        for (ScanResult scan : scans) if (scan.worldRevision() != src.worldRevision()) stale = true;
        for (ExplorationRoute route : src.routes()) if (route.worldRevision() != src.worldRevision()) stale = true;
        ScanPanelView scanView = normalizeScan(src.scan());
        RadarView radar = buildRadar(src, raw, counts, scans, stale);
        boolean partial = radar.partial() || radar.unscanned() > 0 || radar.unloaded() > 0
                || scanView.status() == ScanStatus.PARTIAL || scanView.status() == ScanStatus.RUNNING
                || scanView.status() == ScanStatus.FAILED;
        return new ExplorationViewModel(src.scopeKey(), src.dimension(), src.worldRevision(), src.surveyRevision(),
                src.observedAtTick(), visible, radar, src.routes(), scanView, stale, partial, null, filter,
                counts, unknown, raw.size(), limited);
    }

    private static ScanPanelView normalizeScan(ScanPanelView scan) {
        if (scan.status() == ScanStatus.DONE && !scan.completed()) {
            String key = scan.budgetExhausted() ? ExplorationUiKeys.SCAN_PARTIAL_BUDGET
                    : scan.unloaded() > 0 ? ExplorationUiKeys.SCAN_PARTIAL_UNLOADED
                    : ExplorationUiKeys.SCAN_PARTIAL_SKIPPED;
            return new ScanPanelView(scan.requestId(), ScanStatus.PARTIAL, scan.scope(), scan.dimension(),
                    scan.box(), scan.maxBlocks(), scan.hits(), scan.skipped(), scan.unloaded(),
                    scan.budgetExhausted(), scan.resultMarkerIds(), key, scan.observedAtTick(),
                    scan.awaitingVerification(), scan.canCancel(), scan.canRetry());
        }
        return scan;
    }

    private static RadarView buildRadar(ExplorationViewSource.SourceView src, List<MapMarker> raw,
            EnumMap<MarkerLayer, Integer> counts, List<ScanResult> scans, boolean stale) {
        ExplorationViewSource.RadarInput input = src.radar();
        GridPos center = new GridPos(input.centerX(), input.centerY(), input.centerZ());
        int effectiveRadius = Math.min(input.radius(), MAX_RADAR_RADIUS);
        boolean limited = input.radius() > MAX_RADAR_RADIUS;
        long radiusSquared = (long) effectiveRadius * (long) effectiveRadius;
        Map<String, ExplorationViewSource.Probe> uniqueProbes = new LinkedHashMap<>();
        for (ExplorationViewSource.Probe probe : input.probes()) {
            uniqueProbes.putIfAbsent(probe.x() + ":" + probe.z(), probe);
        }
        int scannedKnown = 0;
        int unscanned = 0;
        int unloaded = 0;
        boolean partial = limited;
        for (ExplorationViewSource.Probe probe : uniqueProbes.values()) {
            long dx = (long) probe.x() - center.x();
            long dz = (long) probe.z() - center.z();
            if (dx * dx + dz * dz > radiusSquared) continue;
            if (!probe.loaded()) {
                unloaded++;
                continue;
            }
            boolean covered = false;
            for (ScanResult scan : scans) {
                if (scan.dimension() != src.dimension() || !scan.scope().equals(src.scopeKey())
                        || scan.worldRevision() != src.worldRevision()) continue;
                if (scan.complete() && probe.x() >= scan.box().minX() && probe.x() <= scan.box().maxX()
                        && probe.z() >= scan.box().minZ() && probe.z() <= scan.box().maxZ()) {
                    covered = true;
                    break;
                }
            }
            if (covered) scannedKnown++; else unscanned++;
        }
        for (ScanResult scan : scans) {
            if (scan.dimension() != src.dimension() || !scan.scope().equals(src.scopeKey())
                    || scan.worldRevision() != src.worldRevision()) continue;
            if (!scan.complete() && boxNearRadar(scan.box(), center, effectiveRadius)) partial = true;
        }
        int measured = 0;
        int inferred = 0;
        int predicted = 0;
        for (MapMarker marker : raw) {
            long dx = Math.round(marker.centerX()) - center.x();
            long dz = Math.round(marker.centerZ()) - center.z();
            if (dx * dx + dz * dz > radiusSquared) continue;
            if (marker.layer() == MarkerLayer.MEASURED) measured++;
            else if (marker.layer() == MarkerLayer.INFERRED) inferred++;
            else if (marker.layer() == MarkerLayer.PREDICTED) predicted++;
        }
        boolean scannedEmpty = scannedKnown > 0 && unscanned == 0 && unloaded == 0 && !partial
                && measured + inferred == 0;
        return new RadarView(center, effectiveRadius, scannedKnown, unscanned, unloaded, measured, inferred,
                predicted, stale, partial, scannedEmpty, limited);
    }

    private static boolean boxNearRadar(ScanScope box, GridPos center, int radius) {
        long dx = center.x() < box.minX() ? (long) box.minX() - center.x()
                : center.x() > box.maxX() ? (long) center.x() - box.maxX() : 0L;
        long dz = center.z() < box.minZ() ? (long) box.minZ() - center.z()
                : center.z() > box.maxZ() ? (long) center.z() - box.maxZ() : 0L;
        return dx * dx + dz * dz <= (long) radius * radius;
    }
}
