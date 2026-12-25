package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * Architect-visible read-only adapter facade. No Minecraft classes are referenced here: the
 * real client wire/NBT reader is injected only by a Forge-side host, otherwise empty (UNKNOWN).
 */
public final class ForgeWireSignalReader implements WireSignalReader {
    private final Function<GridPos, Optional<WireObservedCell>> delegate;
    public ForgeWireSignalReader(Function<GridPos, Optional<WireObservedCell>> delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }
    public static ForgeWireSignalReader unavailable() { return new ForgeWireSignalReader(pos -> Optional.empty()); }
    public static ForgeWireSignalReader ofMap(Map<GridPos, WireObservedCell> observed) {
        Objects.requireNonNull(observed, "observed");
        return new ForgeWireSignalReader(pos -> Optional.ofNullable(observed.get(pos)));
    }
    @Override public Optional<WireObservedCell> read(GridPos pos) {
        if (pos == null) return Optional.empty();
        try {
            Optional<WireObservedCell> value = delegate.apply(pos);
            return value == null ? Optional.empty() : value;
        } catch (RuntimeException unreadable) {
            return Optional.empty();
        }
    }
}
