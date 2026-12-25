package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.Bounds;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Immutable explicit capture/plan intersection: original two corners plus normalized per-layer counts. */
public record SelectionClip(GridPos first, GridPos second, Bounds bounds, List<Integer> includedLayers,
        Map<Integer, Integer> perLayer, int cellCount, boolean empty, boolean stale) {
    public SelectionClip {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        Objects.requireNonNull(bounds, "bounds");
        Objects.requireNonNull(includedLayers, "includedLayers");
        Objects.requireNonNull(perLayer, "perLayer");
        TreeMap<Integer, Integer> sorted = new TreeMap<>(perLayer);
        if (!List.copyOf(sorted.keySet()).equals(includedLayers) || sorted.size() != includedLayers.size()) {
            throw new IllegalArgumentException("includedLayers must equal ascending perLayer keys");
        }
        List<Integer> layersCopy = List.copyOf(includedLayers);
        for (int i = 1; i < layersCopy.size(); i++) {
            if (layersCopy.get(i - 1) >= layersCopy.get(i)) {
                throw new IllegalArgumentException("includedLayers must be strictly ascending");
            }
        }
        long sum = 0L;
        LinkedHashMap<Integer, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<Integer, Integer> entry : sorted.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
                throw new IllegalArgumentException("invalid per-layer count");
            }
            sum += entry.getValue();
            copy.put(entry.getKey(), entry.getValue());
        }
        if (sum > Integer.MAX_VALUE || sum != cellCount) {
            throw new IllegalArgumentException("cellCount must equal sum of per-layer counts (no overflow)");
        }
        perLayer = java.util.Collections.unmodifiableMap(copy);
        includedLayers = layersCopy;
        if (empty != (cellCount == 0)) {
            throw new IllegalArgumentException("empty must be exactly cellCount==0");
        }
    }

    public static SelectionClip empty(GridPos first, GridPos second, Bounds bounds, boolean stale) {
        return new SelectionClip(first, second, bounds, List.of(), Map.of(), 0, true, stale);
    }
}
