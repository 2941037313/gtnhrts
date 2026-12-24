package com.gtnhrts.rts.api.world;

import java.util.List;
import java.util.Objects;

/** Immutable world view for one decision; never embed storage, reservations or control ownership. */
public record WorldSnapshot(
        long revision,
        int dimension,
        long tick,
        Observation observation,
        PlayerView player,
        List<BlockView> blocks,
        List<MachineView> machines) {

    public WorldSnapshot {
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        Objects.requireNonNull(observation, "observation");
        Objects.requireNonNull(player, "player");
        blocks = List.copyOf(Objects.requireNonNull(blocks, "blocks"));
        machines = List.copyOf(Objects.requireNonNull(machines, "machines"));
    }
}
