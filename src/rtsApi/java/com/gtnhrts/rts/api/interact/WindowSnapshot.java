package com.gtnhrts.rts.api.interact;

import com.gtnhrts.rts.api.world.Observation;
import java.util.List;
import java.util.Objects;

/** Immutable read-only window view; exposes no Minecraft container references. */
public record WindowSnapshot(
        WindowIdentity identity,
        List<WindowSlot> slots,
        CursorView cursor,
        boolean fullySynced,
        Observation observation) {

    public WindowSnapshot {
        Objects.requireNonNull(identity, "identity");
        slots = List.copyOf(Objects.requireNonNull(slots, "slots"));
        Objects.requireNonNull(cursor, "cursor");
        Objects.requireNonNull(observation, "observation");
    }
}
