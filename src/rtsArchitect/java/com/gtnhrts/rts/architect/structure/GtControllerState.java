package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.api.world.TriState;
import com.gtnhrts.rts.archcore.structure.ControllerErrorKind;
import java.util.*;

/** Immutable read-only controller snapshot; never contains inventory, energy or NBT payload. */
public record GtControllerState(String machineId, boolean readable, boolean supported, TriState formedFlag,
        ControllerErrorKind errorKind, int rawErrorCode, TriState maintenanceDue,
        List<String> maintenanceProblems, String gtVersion, boolean structureLibAvailable) {
    public GtControllerState {
        machineId = machineId == null ? "" : machineId;
        Objects.requireNonNull(formedFlag, "formedFlag");
        Objects.requireNonNull(errorKind, "errorKind");
        Objects.requireNonNull(maintenanceDue, "maintenanceDue");
        maintenanceProblems = List.copyOf(Objects.requireNonNull(maintenanceProblems, "maintenanceProblems"));
        gtVersion = gtVersion == null ? "" : gtVersion;
    }
    public static GtControllerState unavailable(String machineId, String gtVersion) {
        return new GtControllerState(machineId, false, false, TriState.UNKNOWN, ControllerErrorKind.UNKNOWN,
                -1, TriState.UNKNOWN, List.of(), gtVersion, false);
    }
}
