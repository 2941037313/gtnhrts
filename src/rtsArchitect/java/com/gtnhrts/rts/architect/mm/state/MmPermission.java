package com.gtnhrts.rts.architect.mm.state;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Read-only permission facts for MM use: owner, security/claim protection, AE access and uplink.
 * Only an explicitly observed ALLOWED value permits; DENIED and UNKNOWN both deny and never default
 * to allowed. No method changes permissions.
 */
public record MmPermission(Access owner, Access security, Access claim, Access ae, Access uplink,
        String source) {

    public enum Access {
        ALLOWED,
        DENIED,
        UNKNOWN
    }

    public static final String DENIED_CODE = "RTS-BLD-028";

    public MmPermission {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(security, "security");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(ae, "ae");
        Objects.requireNonNull(uplink, "uplink");
        Objects.requireNonNull(source, "source");
        if (source.isEmpty() || source.length() > 128) {
            throw new IllegalArgumentException("source must be 1..128 characters");
        }
    }

    public static MmPermission unknown(String source) {
        return new MmPermission(Access.UNKNOWN, Access.UNKNOWN, Access.UNKNOWN, Access.UNKNOWN,
                Access.UNKNOWN, source);
    }

    public static MmPermission allAllowed(String source) {
        return new MmPermission(Access.ALLOWED, Access.ALLOWED, Access.ALLOWED, Access.ALLOWED,
                Access.ALLOWED, source);
    }

    public boolean allAllowed() {
        return owner == Access.ALLOWED && security == Access.ALLOWED && claim == Access.ALLOWED
                && ae == Access.ALLOWED && uplink == Access.ALLOWED;
    }

    /** Sorted stable denial tokens; empty only when every permission is explicitly ALLOWED. */
    public List<String> deniedReasons() {
        List<String> reasons = new ArrayList<>();
        add(reasons, "permissionOwner", owner);
        add(reasons, "permissionSecurity", security);
        add(reasons, "permissionClaim", claim);
        add(reasons, "permissionAe", ae);
        add(reasons, "permissionUplink", uplink);
        reasons.sort(String::compareTo);
        return List.copyOf(reasons);
    }

    private static void add(List<String> reasons, String name, Access access) {
        if (access == Access.ALLOWED) {
            return;
        }
        reasons.add(DENIED_CODE + ":" + name + (access == Access.DENIED ? "Denied" : "Unknown"));
    }
}
