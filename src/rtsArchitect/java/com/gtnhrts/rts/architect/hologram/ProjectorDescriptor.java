package com.gtnhrts.rts.architect.hologram;

import java.util.*;

/** Read-only projector identity/version/mode descriptor returned by a probe. Version whitelist is checked by the adapter. */
public record ProjectorDescriptor(String providerId, String blockId, String machineId, boolean detected,
        boolean verified, String modVersion, Set<HologramMode> supportedModes, String source, long observedAtTick) {
    public ProjectorDescriptor {
        providerId = providerId == null ? "" : providerId;
        blockId = blockId == null ? "" : blockId;
        machineId = machineId == null ? "" : machineId;
        modVersion = modVersion == null ? "" : modVersion;
        source = source == null ? "" : source;
        supportedModes = Collections.unmodifiableSet(new LinkedHashSet<>(Objects.requireNonNull(supportedModes, "supportedModes")));
        if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
    }
    public static ProjectorDescriptor unavailable(long observedAtTick, String source) {
        return new ProjectorDescriptor("", "", "", false, false, "", Set.of(), source, Math.max(0, observedAtTick));
    }
    public boolean supports(HologramMode mode) { return mode != null && supportedModes.contains(mode); }
}
