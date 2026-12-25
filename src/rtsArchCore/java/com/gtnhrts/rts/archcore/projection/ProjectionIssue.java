package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.blueprint.*;
import java.util.Objects;
import java.util.Optional;

/** Structured projection issue; codes reuse C06 RTS-BLD-* only. */
public record ProjectionIssue(String code, Severity severity, Optional<GridPos> target, String detail) {
    public ProjectionIssue {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("code required");
        Objects.requireNonNull(severity, "severity");
        target = target == null ? Optional.empty() : target;
        detail = detail == null ? "" : detail;
    }
}
