package com.gtnhrts.rts.architect.build.diag;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.BuildWorldView;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Read-only world probe. Unloaded, unsupported and unknown orientation are never guessed. */
public interface BuildWorldProbe {
    enum ReadState { READABLE, UNLOADED, UNSUPPORTED }
    record Observation(ReadState state, Optional<BlockIdentity> identity, boolean replaceable,
            Optional<String> orientation, Map<String, String> config) {
        public Observation {
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(identity, "identity");
            Objects.requireNonNull(orientation, "orientation");
            config = Map.copyOf(Objects.requireNonNull(config, "config"));
            if (state != ReadState.READABLE && (identity.isPresent() || orientation.isPresent() || !config.isEmpty())) {
                throw new IllegalArgumentException("non-readable observation cannot carry world facts");
            }
        }
    }
    @FunctionalInterface
    interface OrientationSource {
        Optional<String> orientation(GridPos pos);
    }
    Observation probe(GridPos pos);

    /** Adapter for C03/API world views; optional orientation source is only consulted for loaded cells. */
    static BuildWorldProbe from(BuildWorldView world, OrientationSource orientations) {
        Objects.requireNonNull(world, "world");
        return pos -> {
            Objects.requireNonNull(pos, "pos");
            try {
                if (!world.chunkLoaded(pos)) return new Observation(ReadState.UNLOADED, Optional.empty(), false,
                        Optional.empty(), Map.of());
                BlockIdentity identity = world.blockAt(pos);
                if (identity == null) return new Observation(ReadState.UNSUPPORTED, Optional.empty(), false,
                        Optional.empty(), Map.of());
                Optional<String> orientation = Optional.empty();
                if (orientations != null) {
                    Optional<String> read = orientations.orientation(pos);
                    orientation = read == null ? Optional.empty() : read;
                }
                return new Observation(ReadState.READABLE, Optional.of(identity), world.isReplaceable(pos),
                        orientation, orientation.map(v -> Map.of("orientation", v)).orElse(Map.of()));
            } catch (RuntimeException unavailable) {
                return new Observation(ReadState.UNSUPPORTED, Optional.empty(), false, Optional.empty(), Map.of());
            }
        };
    }
    static BuildWorldProbe from(BuildWorldView world) { return from(world, null); }
}
