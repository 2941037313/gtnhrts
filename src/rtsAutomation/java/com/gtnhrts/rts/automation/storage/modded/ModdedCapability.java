package com.gtnhrts.rts.automation.storage.modded;

import java.util.Objects;

/** Cached probe result with a stable bounded reason; no classpath, stack or version text is exposed. */
public record ModdedCapability(ModdedKind kind, Availability availability, String reasonCode) {
    public enum Availability { AVAILABLE, MISSING_MOD, INCOMPATIBLE }
    public ModdedCapability {
        Objects.requireNonNull(kind, "kind"); Objects.requireNonNull(availability, "availability");
        Objects.requireNonNull(reasonCode, "reasonCode");
        if (!reasonCode.matches("[a-z][A-Za-z0-9_:.-]{0,95}")) throw new IllegalArgumentException("reasonCode");
        if (availability == Availability.AVAILABLE && !reasonCode.equals("available")) throw new IllegalArgumentException("available reason");
        if (availability == Availability.MISSING_MOD && !reasonCode.startsWith("missingMod:")) throw new IllegalArgumentException("missing reason");
        if (availability == Availability.INCOMPATIBLE && !reasonCode.startsWith("incompatible:")) throw new IllegalArgumentException("incompatible reason");
    }
}
