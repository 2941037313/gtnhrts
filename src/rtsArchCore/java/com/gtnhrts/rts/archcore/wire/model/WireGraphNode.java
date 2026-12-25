package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.WiringFamily;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Expected graph node: one path cell with its final mask, pieces/flags and network labels. */
public record WireGraphNode(GridPos pos, WiringFamily family, String cableId, Set<String> networkIds,
        int mask, boolean endpoint, boolean junction, boolean reused) {

    public WireGraphNode {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(family, "family");
        if (cableId == null || cableId.isBlank()) {
            throw new IllegalArgumentException("cableId must be non-blank");
        }
        Objects.requireNonNull(networkIds, "networkIds");
        WireConnections.requireMask(mask);
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String id : networkIds) {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("network id must be non-blank");
            }
            ids.add(id);
        }
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("node needs at least one network id");
        }
        networkIds = Collections.unmodifiableSet(ids);
    }
}
