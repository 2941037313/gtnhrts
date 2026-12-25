package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.WiringFamily;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Explicit junction record emitted only by WireJunctionRule. */
public record WireJunction(GridPos pos, WiringFamily family, Set<String> networkIds, int mask,
        boolean connectsNetworks) {

    public WireJunction {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(family, "family");
        Objects.requireNonNull(networkIds, "networkIds");
        WireConnections.requireMask(mask);
        if (mask == 0) {
            throw new IllegalArgumentException("junction mask must not be zero");
        }
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String id : networkIds) {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("network id must be non-blank");
            }
            ids.add(id);
        }
        if (ids.isEmpty()) {
            throw new IllegalArgumentException("junction needs at least one network id");
        }
        networkIds = Collections.unmodifiableSet(ids);
    }
}
