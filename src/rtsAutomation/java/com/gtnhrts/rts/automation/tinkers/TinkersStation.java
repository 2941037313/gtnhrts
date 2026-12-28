package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import java.util.Objects;

/** A currently observed Tinkers workshop station. Hidden/unloaded stations may not be operated. */
public record TinkersStation(String stationId, TinkersStationType type, InteractionTarget target,
        boolean visible, boolean loaded, long revision) {
    public TinkersStation {
        Objects.requireNonNull(stationId, "stationId");
        if (stationId.isBlank() || stationId.length() > 128 || !stationId.matches("[A-Za-z0-9_.:/-]+")) {
            throw new IllegalArgumentException("invalid stationId");
        }
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(target, "target");
        if (revision < 0) throw new IllegalArgumentException("revision must be >= 0");
    }

    public boolean usable() {
        return visible && loaded;
    }
}
