package com.gtnhrts.rts.addons.crops.model;

import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

/**
 * Facts read for one crop-cell position from one snapshot and optional light probe. Water facts
 * count allowed water blocks only inside the requirement's bounded window; {@code coverageComplete}
 * is false whenever any position in that window was not observed as loaded.
 */
public record CropSite(WorldPos position, long worldRevision, long observedAtTick, boolean dimensionMatches,
        SoilFact soil, WaterFact water, LightFact light) {

    public record SoilFact(boolean loaded, String blockId, Integer moisture) {

        public SoilFact {
            Objects.requireNonNull(blockId, "blockId");
            if (!loaded && (!blockId.isEmpty() || moisture != null)) {
                throw new IllegalArgumentException("an unloaded soil fact has no blockId or moisture");
            }
            if (loaded && blockId.isEmpty()) {
                throw new IllegalArgumentException("a loaded soil fact needs a blockId");
            }
            if (moisture != null && (moisture < 0 || moisture > 7)) {
                throw new IllegalArgumentException("moisture must be in [0, 7]");
            }
        }

        public static SoilFact unknown() {
            return new SoilFact(false, "", null);
        }

        public static SoilFact loaded(String blockId, Integer moisture) {
            return new SoilFact(true, blockId, moisture);
        }
    }

    public record WaterFact(int allowedSources, boolean coverageComplete) {

        public WaterFact {
            if (allowedSources < 0) {
                throw new IllegalArgumentException("allowedSources must be >= 0");
            }
        }

        public static WaterFact unknown() {
            return new WaterFact(0, false);
        }
    }

    public record LightFact(boolean available, int blockLight, int skyLight) {

        public LightFact {
            if (blockLight < 0 || blockLight > 15 || skyLight < 0 || skyLight > 15) {
                throw new IllegalArgumentException("light values must be in [0, 15]");
            }
            if (!available && (blockLight != 0 || skyLight != 0)) {
                throw new IllegalArgumentException("unavailable light has no observed values");
            }
        }

        public static LightFact unknown() {
            return new LightFact(false, 0, 0);
        }

        public static LightFact observed(int blockLight, int skyLight) {
            return new LightFact(true, blockLight, skyLight);
        }
    }

    public CropSite {
        Objects.requireNonNull(position, "position");
        if (worldRevision < 0 || observedAtTick < 0) {
            throw new IllegalArgumentException("revision and tick must be >= 0");
        }
        Objects.requireNonNull(soil, "soil");
        Objects.requireNonNull(water, "water");
        Objects.requireNonNull(light, "light");
    }
}
