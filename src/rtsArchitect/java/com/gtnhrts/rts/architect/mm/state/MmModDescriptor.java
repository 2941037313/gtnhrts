package com.gtnhrts.rts.architect.mm.state;

import java.util.Objects;

/**
 * Read-only result of identifying the held Matter Manipulator. {@code detected} means the held
 * item was identified as MM (registry/class/tooltip/chat marker); {@code compatible} additionally
 * requires the baseline version {@code 0.1.77}. An unknown version is not compatible.
 */
public record MmModDescriptor(boolean detected, String modVersion, boolean compatible, String source) {

    public static final String BASELINE_VERSION = "0.1.77";

    public MmModDescriptor {
        Objects.requireNonNull(modVersion, "modVersion");
        Objects.requireNonNull(source, "source");
        if (modVersion.length() > 64) {
            throw new IllegalArgumentException("modVersion must be at most 64 characters");
        }
        if (source.isEmpty() || source.length() > 64) {
            throw new IllegalArgumentException("source must be 1..64 characters");
        }
        if (compatible && !detected) {
            throw new IllegalArgumentException("compatible requires detected");
        }
    }

    public static MmModDescriptor unavailable(String source) {
        return new MmModDescriptor(false, "", false, source);
    }

    public static MmModDescriptor detected(String modVersion, String source) {
        String version = Objects.requireNonNull(modVersion, "modVersion").trim();
        return new MmModDescriptor(true, version, BASELINE_VERSION.equals(version), source);
    }

    public boolean usable() {
        return detected && compatible;
    }
}
