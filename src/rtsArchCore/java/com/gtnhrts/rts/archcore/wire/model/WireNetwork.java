package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.WiringFamily;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** One uniform-family network component (cells sorted by coordinates). */
public record WireNetwork(String networkId, WiringFamily family, String cableId, Set<GridPos> cells) {

    public WireNetwork {
        if (networkId == null || networkId.isBlank()) {
            throw new IllegalArgumentException("networkId must be non-blank");
        }
        Objects.requireNonNull(family, "family");
        if (cableId == null || cableId.isBlank()) {
            throw new IllegalArgumentException("cableId must be non-blank");
        }
        Objects.requireNonNull(cells, "cells");
        if (cells.isEmpty()) {
            throw new IllegalArgumentException("network needs at least one cell");
        }
        List<GridPos> sorted = cells.stream().filter(Objects::nonNull).distinct()
                .sorted(Comparator.comparingInt(GridPos::x).thenComparingInt(GridPos::y)
                        .thenComparingInt(GridPos::z)).toList();
        if (sorted.size() != cells.size()) {
            throw new IllegalArgumentException("network cells must be unique non-null positions");
        }
        cells = Collections.unmodifiableSet(new LinkedHashSet<>(sorted));
    }
}
