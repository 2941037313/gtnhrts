package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** A local player or a registered module; no server/team roles exist. */
public record PermissionSubject(SubjectKind kind, UUID playerId, ModuleId moduleId, ScopeId scope) {

    public PermissionSubject {
        Objects.requireNonNull(kind, "kind");
        if (kind == SubjectKind.PLAYER) {
            Objects.requireNonNull(playerId, "playerId");
            if (moduleId != null || scope == null) {
                throw new IllegalArgumentException("a player subject needs playerId+scope and no moduleId");
            }
        } else {
            Objects.requireNonNull(moduleId, "moduleId");
            if (playerId != null || scope != null) {
                throw new IllegalArgumentException("a module subject needs only moduleId");
            }
        }
    }

    public static PermissionSubject player(UUID playerId, ScopeId scope) {
        return new PermissionSubject(SubjectKind.PLAYER, playerId, null, scope);
    }

    public static PermissionSubject module(ModuleId moduleId) {
        return new PermissionSubject(SubjectKind.MODULE, null, moduleId, null);
    }

    public String ref() {
        if (kind == SubjectKind.PLAYER) {
            return "player:" + playerId.toString().toLowerCase(Locale.ROOT);
        }
        return "module:" + moduleId.value();
    }
}
