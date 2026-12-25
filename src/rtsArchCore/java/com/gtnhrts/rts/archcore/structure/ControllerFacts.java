package com.gtnhrts.rts.archcore.structure;

import com.gtnhrts.rts.api.world.TriState;
import java.util.Objects;

/** Read-only controller facts; UNKNOWN/unsupported/unreadable never imply FORMED. */
public record ControllerFacts(String machineId, boolean readable, boolean supported, TriState formedFlag,
        ControllerErrorKind errorKind, String rawErrorCode, TriState maintenanceDue,
        long observedAtTick, long worldRevision) {
    public ControllerFacts {
        machineId = machineId == null ? "" : machineId;
        Objects.requireNonNull(formedFlag, "formedFlag");
        Objects.requireNonNull(errorKind, "errorKind");
        Objects.requireNonNull(maintenanceDue, "maintenanceDue");
        rawErrorCode = rawErrorCode == null ? "" : rawErrorCode;
        if (observedAtTick < 0 || worldRevision < 0) throw new IllegalArgumentException("negative tick/revision");
    }
}
