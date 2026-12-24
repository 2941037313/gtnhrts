package com.gtnhrts.rts.api.world;

import java.util.Objects;

public record MachineView(
        WorldPos pos,
        String machineId,
        int tier,
        TriState formed,
        TriState maintenanceDue,
        TriState powered,
        Observation observation) {

    public MachineView {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(machineId, "machineId");
        if (tier < 0) {
            throw new IllegalArgumentException("tier must be >= 0");
        }
        Objects.requireNonNull(formed, "formed");
        Objects.requireNonNull(maintenanceDue, "maintenanceDue");
        Objects.requireNonNull(powered, "powered");
        Objects.requireNonNull(observation, "observation");
    }
}
