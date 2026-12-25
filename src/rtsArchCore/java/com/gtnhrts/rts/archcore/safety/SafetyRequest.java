package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.data.ScopeId;
import java.util.Objects;
import java.util.UUID;

/** Explicit gate input; expectedIdentity is informational here and is checked by ToolGuard/demolition. */
public record SafetyRequest(UUID actor, CommandOrigin origin, ScopeId scope, int dimension, long worldRevision,
        SafetyAction action, GridPos target, BlockIdentity expectedIdentity) {
    public SafetyRequest {
        Objects.requireNonNull(actor); Objects.requireNonNull(origin); Objects.requireNonNull(scope);
        Objects.requireNonNull(action); Objects.requireNonNull(target);
        if (worldRevision < 0) throw new IllegalArgumentException("worldRevision must be >= 0");
    }
}
