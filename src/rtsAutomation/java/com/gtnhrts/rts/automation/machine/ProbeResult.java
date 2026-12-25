package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.autocore.machine.MachineReading;
import java.util.Objects;

/**
 * Result of one read-only probe. A failed probe still carries an all-unknown reading; it never
 * encodes zero values. A present machineId is an adapter hint, not a capability claim.
 */
public record ProbeResult(BlockPos pos, String machineId, MachineReading reading, String failure) {

    public ProbeResult {
        Objects.requireNonNull(pos, "pos");
        if (machineId != null && machineId.isEmpty()) {
            throw new IllegalArgumentException("machineId must not be empty when present");
        }
        Objects.requireNonNull(reading, "reading");
        if (failure != null && failure.isEmpty()) {
            throw new IllegalArgumentException("failure must not be empty when present");
        }
    }

    public static ProbeResult of(BlockPos pos, String machineId, MachineReading reading) {
        return new ProbeResult(pos, machineId, reading, null);
    }

    public static ProbeResult failed(BlockPos pos, String failure) {
        return new ProbeResult(pos, null, MachineReading.unknown(), failure);
    }

    public boolean success() {
        return failure == null;
    }
}
