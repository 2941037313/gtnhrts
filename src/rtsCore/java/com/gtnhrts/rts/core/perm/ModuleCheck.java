package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.module.ModuleId;

/** Module capability request; an empty namespace means the capability needs no namespace. */
public record ModuleCheck(ModuleId owner, String capability, String namespace) {

    public ModuleCheck {
        if (owner == null || capability == null || capability.isEmpty()) {
            throw new IllegalArgumentException("module check owner/capability must be present");
        }
        namespace = namespace == null ? "" : namespace;
    }
}
