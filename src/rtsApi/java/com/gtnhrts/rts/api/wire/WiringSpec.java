package com.gtnhrts.rts.api.wire;

import java.util.List;
import java.util.Objects;

/**
 * Immutable wiring request. The family and cable id are explicit; endpoints are immutable and must
 * agree with them, which P096/P097 validate as {@code RTS-BLD-023/024}. The carrier only enforces
 * non-null immutable structure so invalid ids, endpoints or constraints can be diagnosed as
 * structured routing failures instead of exceptions. Existing wires may only be reused when
 * {@code reuseExisting=true} and the same family/model/color can be safely continued.
 */
public record WiringSpec(
        String wiringId,
        int dimension,
        WiringFamily family,
        String cableId,
        List<WireEndpoint> endpoints,
        WireConstraints constraints,
        boolean junctionAllowed,
        boolean reuseExisting) {

    public WiringSpec {
        Objects.requireNonNull(wiringId, "wiringId");
        Objects.requireNonNull(family, "family");
        Objects.requireNonNull(cableId, "cableId");
        endpoints = List.copyOf(Objects.requireNonNull(endpoints, "endpoints"));
        Objects.requireNonNull(constraints, "constraints");
    }
}
