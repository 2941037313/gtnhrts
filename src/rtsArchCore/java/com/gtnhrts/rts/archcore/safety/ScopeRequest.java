package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.data.ScopeId;
import java.util.Objects;
import java.util.UUID;

/** Automation-scope query (workspace/whitelist/blacklist/direction), never a protection verdict. */
public record ScopeRequest(UUID actor, CommandOrigin origin, ScopeId scope, int dimension, long worldRevision,
        SafetyAction action, GridPos target) {
    public ScopeRequest {
        Objects.requireNonNull(actor); Objects.requireNonNull(origin); Objects.requireNonNull(scope);
        Objects.requireNonNull(action); Objects.requireNonNull(target);
        if (worldRevision < 0) throw new IllegalArgumentException("worldRevision must be >= 0");
    }
}
