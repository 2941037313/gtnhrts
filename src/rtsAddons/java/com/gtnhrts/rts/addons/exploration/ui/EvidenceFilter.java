package com.gtnhrts.rts.addons.exploration.ui;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Display-only layer filter; predicted is off by default and filters never modify evidence data. */
public record EvidenceFilter(Set<MarkerLayer> visibleLayers, String selectedMarkerId) {
    public EvidenceFilter {
        Objects.requireNonNull(visibleLayers, "visibleLayers");
        EnumSet<MarkerLayer> copy = EnumSet.noneOf(MarkerLayer.class);
        for (MarkerLayer layer : visibleLayers) {
            if (layer == null) throw new IllegalArgumentException("null layer");
            copy.add(layer);
        }
        visibleLayers = Collections.unmodifiableSet(copy);
        if (selectedMarkerId != null && selectedMarkerId.isBlank()) selectedMarkerId = null;
    }

    public static EvidenceFilter defaults() {
        return new EvidenceFilter(EnumSet.of(MarkerLayer.MEASURED, MarkerLayer.INFERRED, MarkerLayer.DEPLETED), null);
    }

    public boolean shows(MarkerLayer layer) {
        return visibleLayers.contains(Objects.requireNonNull(layer, "layer"));
    }

    public EvidenceFilter withLayer(MarkerLayer layer, boolean visible) {
        Objects.requireNonNull(layer, "layer");
        EnumSet<MarkerLayer> next = visibleLayers.isEmpty() ? EnumSet.noneOf(MarkerLayer.class)
                : EnumSet.copyOf(visibleLayers);
        if (visible) next.add(layer); else next.remove(layer);
        return new EvidenceFilter(next, selectedMarkerId);
    }

    public EvidenceFilter select(String markerId) {
        return new EvidenceFilter(visibleLayers, markerId);
    }

    public Optional<String> selected() {
        return Optional.ofNullable(selectedMarkerId);
    }
}
