package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.data.ScopeId;
import java.util.Objects;
import java.util.UUID;

/** Read-only player capability request; never reads PlayerControl or input ownership. */
public record PlayerCheck(UUID playerId, ScopeId scope, String capability, CommandOrigin origin) {

    public PlayerCheck {
        if (playerId == null || scope == null || capability == null || capability.isEmpty()
                || origin == null) {
            throw new IllegalArgumentException("player check fields must be present and non-empty");
        }
    }
}
