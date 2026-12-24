package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Read-only snapshot of a Matter Manipulator observed through the held item, readable NBT,
 * capabilities, mode, coordinates, charge and upgrades. It is never written back. When
 * {@code detected=false} none of these values may be used to infer availability; non-Optional
 * fields still require non-null placeholder values (empty strings/collections, zero points). Charge
 * and observation tick are non-negative. This type is a snapshot only: no pause, resume or undo
 * semantics exist for native MM operations.
 */
public record MmState(
        boolean detected,
        String modVersion,
        ToolKind kind,
        int tier,
        String placeMode,
        Optional<GridPos> coordA,
        Optional<GridPos> coordB,
        Optional<GridPos> coordC,
        GridPos arraySpan,
        Transform transform,
        long charge,
        Set<String> upgrades,
        List<String> deniedReasons,
        long observedAtTick,
        String source) {

    public MmState {
        Objects.requireNonNull(modVersion, "modVersion");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(placeMode, "placeMode");
        Objects.requireNonNull(coordA, "coordA");
        Objects.requireNonNull(coordB, "coordB");
        Objects.requireNonNull(coordC, "coordC");
        Objects.requireNonNull(arraySpan, "arraySpan");
        Objects.requireNonNull(transform, "transform");
        if (charge < 0) {
            throw new IllegalArgumentException("charge must be >= 0");
        }
        upgrades = Set.copyOf(Objects.requireNonNull(upgrades, "upgrades"));
        deniedReasons = List.copyOf(Objects.requireNonNull(deniedReasons, "deniedReasons"));
        if (observedAtTick < 0) {
            throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
        Objects.requireNonNull(source, "source");
    }
}
