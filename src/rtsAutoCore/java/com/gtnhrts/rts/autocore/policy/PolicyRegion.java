package com.gtnhrts.rts.autocore.policy;

import java.util.Objects;
import java.util.regex.Pattern;

/** Immutable region rule. Passive kinds are protection facts, workspace kinds are automation scope. */
public record PolicyRegion(
        String id,
        RegionKind kind,
        int dimension,
        PolicyBox box,
        TargetMask targetMask,
        ListMode listMode,
        boolean enabled) {
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");

    public PolicyRegion {
        if (id == null || !ID.matcher(id).matches()) {
            throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        }
        Objects.requireNonNull(kind, "kind");
        PolicyRules.requireDimension(dimension);
        Objects.requireNonNull(box, "box");
        Objects.requireNonNull(targetMask, "targetMask");
        Objects.requireNonNull(listMode, "listMode");
        if ((kind == RegionKind.PASSIVE_PROTECTION || kind == RegionKind.PASSIVE_LINE)
                && listMode != ListMode.NONE) {
            // Passive regions never become allow-lists. Their listMode is fixed to NONE.
            throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        }
    }

    public boolean isPassive() {
        return kind == RegionKind.PASSIVE_PROTECTION || kind == RegionKind.PASSIVE_LINE;
    }
}
