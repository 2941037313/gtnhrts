package com.gtnhrts.rts.api.wire;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;
import java.util.Optional;

/**
 * Wiring outcome: exactly one of a successful route or a non-empty failure code. When
 * {@code route} is present, {@code failureCode}, {@code failureAt} and {@code detail} are all null.
 * When {@code route} is empty, {@code failureCode} is non-empty and {@code failureAt}/{@code detail}
 * may be null. A failed route places nothing and consumes no materials.
 */
public record WireResult(Optional<WireRoute> route, String failureCode, GridPos failureAt, String detail) {

    public WireResult {
        Objects.requireNonNull(route, "route");
        if (route.isPresent()) {
            if (failureCode != null || failureAt != null || detail != null) {
                throw new IllegalArgumentException(
                        "failureCode, failureAt and detail must be null when route is present");
            }
        } else {
            if (failureCode == null || failureCode.isEmpty()) {
                throw new IllegalArgumentException("failureCode must be non-empty when route is empty");
            }
        }
    }
}
