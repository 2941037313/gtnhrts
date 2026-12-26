package com.gtnhrts.rts.addons.exploration.ui;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable read-only page snapshot. Rebuilt from a fresh source read; keeps no world references
 * and no mutable caches. Layer counts are unfiltered facts; markers are the displayed subset.
 */
public record ExplorationViewModel(String scopeKey, int dimension, long worldRevision, long surveyRevision,
        long observedAtTick, List<MapMarker> markers, RadarView radar, List<ExplorationRoute> routes,
        ScanPanelView scan, boolean stale, boolean partial, String unavailableReason,
        EvidenceFilter filter, Map<MarkerLayer, Integer> layerCounts, int unknownCount,
        int storedMarkerCount, boolean markersLimited) {
    public ExplorationViewModel {
        if (scopeKey == null) scopeKey = "";
        if (worldRevision < -1L || surveyRevision < -1L || observedAtTick < -1L || dimension < 0) {
            throw new IllegalArgumentException("invalid view revision/dimension");
        }
        markers = List.copyOf(Objects.requireNonNull(markers, "markers"));
        Objects.requireNonNull(radar, "radar");
        routes = List.copyOf(Objects.requireNonNull(routes, "routes"));
        Objects.requireNonNull(scan, "scan");
        Objects.requireNonNull(filter, "filter");
        EnumMap<MarkerLayer, Integer> counts = new EnumMap<>(MarkerLayer.class);
        for (MarkerLayer layer : MarkerLayer.values()) counts.put(layer, 0);
        if (layerCounts != null) {
            for (Map.Entry<MarkerLayer, Integer> entry : layerCounts.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null || entry.getValue() < 0) {
                    throw new IllegalArgumentException("invalid layer count");
                }
                counts.put(entry.getKey(), entry.getValue());
            }
        }
        layerCounts = Collections.unmodifiableMap(counts);
        if (unknownCount < 0 || storedMarkerCount < 0) throw new IllegalArgumentException("negative marker count");
    }

    public boolean unavailable() {
        return unavailableReason != null && !unavailableReason.isBlank();
    }

    public int count(MarkerLayer layer) {
        return layerCounts.getOrDefault(Objects.requireNonNull(layer, "layer"), 0);
    }

    public int visibleMarkerCount() {
        return markers.size();
    }

    public boolean predictionVisible() {
        return filter.shows(MarkerLayer.PREDICTED);
    }

    public boolean predictionMaybePresent() {
        return count(MarkerLayer.PREDICTED) > 0;
    }
}
