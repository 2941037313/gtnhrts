package com.gtnhrts.rts.archcore.wire.model;

import com.gtnhrts.rts.api.wire.WiringFamily;
import java.util.Objects;

/** Immutable rule row for one frozen wiring family. */
public record WireFamilyRule(
        WiringFamily family,
        ConnectionSource connectionSource,
        boolean supportsJunction,
        boolean cornerRequiresMirror,
        boolean endpointPieceRequired,
        boolean colorSensitive,
        boolean voxelSensitive,
        int defaultMaxConnections) {

    public enum ConnectionSource {
        EXPLICIT,
        AUTO
    }

    public WireFamilyRule {
        Objects.requireNonNull(family, "family");
        Objects.requireNonNull(connectionSource, "connectionSource");
        if (defaultMaxConnections < 1 || defaultMaxConnections > 6) {
            throw new IllegalArgumentException("defaultMaxConnections must be in [1, 6]");
        }
    }
}
