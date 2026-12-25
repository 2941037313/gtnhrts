package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.StationId;
import java.util.Objects;

/** A station excluded from a candidate route because one planning field was not satisfied. */
public record StationReject(String field, StationId stationId) {

    public StationReject {
        Objects.requireNonNull(field, "field");
        if (field.isBlank()) {
            throw new IllegalArgumentException("field must not be blank");
        }
        Objects.requireNonNull(stationId, "stationId");
    }
}
