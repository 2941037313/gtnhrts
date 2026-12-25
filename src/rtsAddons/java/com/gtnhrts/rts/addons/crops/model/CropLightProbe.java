package com.gtnhrts.rts.addons.crops.model;

import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.Objects;
import java.util.Optional;

/**
 * Injected, read-only light fact source. The world snapshot does not contain light levels, so the
 * caller (P029 adapter/P123/P147) supplies current effective values. An empty or absent result
 * means UNKNOWN; this package never assumes daylight, open sky or a wall-clock time.
 */
@FunctionalInterface
public interface CropLightProbe {

    /** Light levels in [0, 15]; {@code skyLight} is already adjusted for time/dimension by the probe. */
    record Sample(int blockLight, int skyLight) {

        public Sample {
            if (blockLight < 0 || blockLight > 15 || skyLight < 0 || skyLight > 15) {
                throw new IllegalArgumentException("light levels must be in [0, 15]");
            }
        }

        public static Sample of(int blockLight, int skyLight) {
            return new Sample(blockLight, skyLight);
        }
    }

    /** Empty means the probe is unsupported, refused or cannot observe this position. */
    Optional<Sample> sample(WorldSnapshot snapshot, WorldPos position);

    /** Explicit probe for callers that have no light integration yet: every sample is UNKNOWN. */
    static CropLightProbe unsupported() {
        return (snapshot, position) -> {
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(position, "position");
            return Optional.empty();
        };
    }
}
