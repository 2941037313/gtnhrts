package com.gtnhrts.rts.architect.mm.state;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;
import java.util.Optional;

/** Raw selection fields projected from the whitelisted NBT snapshot (possibly incomplete). */
public record MmSelection(Optional<String> placeMode, Optional<GridPos> coordA, Optional<GridPos> coordB,
        Optional<GridPos> coordC, Optional<GridPos> arraySpan) {

    public MmSelection {
        Objects.requireNonNull(placeMode, "placeMode");
        Objects.requireNonNull(coordA, "coordA");
        Objects.requireNonNull(coordB, "coordB");
        Objects.requireNonNull(coordC, "coordC");
        Objects.requireNonNull(arraySpan, "arraySpan");
    }

    public static MmSelection from(MmNbtSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        return new MmSelection(snapshot.placeMode(), snapshot.coordA(), snapshot.coordB(), snapshot.coordC(),
                snapshot.arraySpan());
    }
}
