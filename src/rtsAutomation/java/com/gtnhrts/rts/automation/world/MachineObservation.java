package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.world.TriState;
import java.util.Objects;

/** Classifier result for one tile entity; all three tri-states are explicit and never guessed. */
public record MachineObservation(
        String machineId,
        int tier,
        TriState formed,
        TriState maintenanceDue,
        TriState powered) {

    public MachineObservation {
        Objects.requireNonNull(machineId, "machineId");
        if (machineId.isEmpty()) {
            throw new IllegalArgumentException("machineId must not be empty");
        }
        if (tier < 0) {
            throw new IllegalArgumentException("tier must be >= 0");
        }
        Objects.requireNonNull(formed, "formed");
        Objects.requireNonNull(maintenanceDue, "maintenanceDue");
        Objects.requireNonNull(powered, "powered");
    }
}
