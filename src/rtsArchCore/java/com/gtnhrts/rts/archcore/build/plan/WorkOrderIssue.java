package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;
import java.util.Optional;

/** Stable work-order diagnostic reference; codes are existing C06 RTS-BLD codes only. */
public record WorkOrderIssue(String code, int stageIndex, Optional<GridPos> target, String detail) {
    public WorkOrderIssue {
        if (code == null || !code.matches("RTS-BLD-[0-9]{3}"))
            throw new IllegalArgumentException("issue code must be a stable RTS-BLD code");
        if (stageIndex < -1) throw new IllegalArgumentException("stageIndex must be >= -1");
        target = target == null ? Optional.empty() : target;
        Objects.requireNonNull(target, "target");
        if (detail == null) throw new IllegalArgumentException("detail must not be null");
    }
}
