package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.archcore.wire.model.WireConnections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Immutable manual via points (only for a two-endpoint spec, never endpoints/avoid/ports). */
public record WireWaypoints(List<GridPos> points) {
    public WireWaypoints {
        points = List.copyOf(java.util.Objects.requireNonNull(points, "points"));
        if (points.stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalArgumentException("via point must not be null");
        }
    }

    public static WireWaypoints empty() {
        return new WireWaypoints(List.of());
    }

    public static WireWaypoints of(GridPos... points) {
        return new WireWaypoints(List.of(points));
    }

    public Optional<WireFailure> validate(WiringSpec spec) {
        if (points.isEmpty()) {
            return Optional.empty();
        }
        if (spec.endpoints().size() != 2) {
            return Optional.of(new WireFailure(WireFailure.CODE_ENDPOINT, points.get(0), "via-invalid"));
        }
        Set<GridPos> seen = new HashSet<>();
        Set<GridPos> endpoints = new HashSet<>();
        Set<GridPos> ports = new HashSet<>();
        for (WireEndpoint endpoint : spec.endpoints()) {
            endpoints.add(endpoint.pos());
            ports.add(WireConnections.neighbor(endpoint.pos(), endpoint.side()));
        }
        for (GridPos point : points) {
            if (!seen.add(point) || endpoints.contains(point) || ports.contains(point)
                    || spec.constraints().avoid().contains(point)) {
                return Optional.of(new WireFailure(WireFailure.CODE_ENDPOINT, point, "via-invalid"));
            }
        }
        return Optional.empty();
    }
}
