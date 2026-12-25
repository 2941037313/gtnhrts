package com.gtnhrts.rts.api.ext.sec;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

public record ModuleGrant(String moduleId, Set<ModulePermission> permissions) {
    public ModuleGrant {
        Objects.requireNonNull(moduleId, "moduleId"); Objects.requireNonNull(permissions, "permissions");
        if (!moduleId.matches("[a-z][a-z0-9_-]{1,31}")) throw new IllegalArgumentException("invalid module id");
        permissions = Collections.unmodifiableSet(EnumSet.copyOf(permissions));
        if (permissions.contains(ModulePermission.HTTP_ROUTE) && !moduleId.equals("ai")) throw new IllegalArgumentException("HTTP_ROUTE reserved to ai");
    }
    public boolean allows(ModulePermission permission) { return permissions.contains(Objects.requireNonNull(permission, "permission")); }
}
