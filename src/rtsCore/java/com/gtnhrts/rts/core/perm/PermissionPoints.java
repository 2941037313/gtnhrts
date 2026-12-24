package com.gtnhrts.rts.core.perm;

import com.gtnhrts.rts.api.ext.ExtensionPoint;

/** Frozen extension points; modules contribute grants to GRANT during onLoad. */
public final class PermissionPoints {

    public static final ExtensionPoint<CapabilityGrant> GRANT = new ExtensionPoint<>() {
        @Override
        public String id() {
            return "rts.perm.grant";
        }

        @Override
        public Class<CapabilityGrant> type() {
            return CapabilityGrant.class;
        }
    };

    private PermissionPoints() {
    }
}
