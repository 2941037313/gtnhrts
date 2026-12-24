package com.gtnhrts.rts.api.blueprint;

import java.util.Objects;
import java.util.Optional;

/**
 * Structured blueprint finding. {@code code} is a {@code RTS-BLD-*} error code or a documented
 * warning token; {@code local} is the offending local cell when the issue is cell-specific.
 * Issues are diagnostic only and never replace the actual blueprint content.
 */
public record BlueprintIssue(String code, Optional<GridPos> local, Severity severity, String detail) {

    public BlueprintIssue {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(local, "local");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(detail, "detail");
    }
}
