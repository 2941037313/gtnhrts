package com.gtnhrts.rts.addons.crops.model;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Data-driven soil, water and light requirements. All thresholds come from catalog data (and are
 * covered by the catalog digest); evaluation functions contain no species tables or magic
 * species defaults.
 */
public record CropRequirement(Soil soil, Water water, Light light) {

    private static final Pattern BLOCK_ID = Pattern.compile("[a-z0-9_][a-z0-9_.-]{0,63}:[a-z0-9_][a-z0-9_./-]{0,95}");

    public CropRequirement {
        Objects.requireNonNull(soil, "soil");
        Objects.requireNonNull(water, "water");
        Objects.requireNonNull(light, "light");
    }

    public static CropRequirement of(Soil soil, Water water, Light light) {
        return new CropRequirement(soil, water, light);
    }

    /** Allowed soil blocks and the minimum farmland moisture (0..7) required from {@code stateKey=m0..m7}. */
    public record Soil(Set<String> allowedBlockIds, int minMoisture) {

        public Soil {
            allowedBlockIds = normalizeBlockIds(allowedBlockIds, "soil");
            if (minMoisture < 0 || minMoisture > 7) {
                throw new IllegalArgumentException("minMoisture must be in [0, 7]");
            }
        }

        public static Soil of(Set<String> allowedBlockIds, int minMoisture) {
            return new Soil(allowedBlockIds, minMoisture);
        }
    }

    /**
     * Allowed water block ids and the horizontal/vertical search window relative to each crop
     * cell: {@code dx,dz in [-horizontalRadius, horizontalRadius]}, {@code dy in [minDy, maxDy]}.
     */
    public record Water(Set<String> allowedBlockIds, int horizontalRadius, int minDy, int maxDy) {

        public Water {
            allowedBlockIds = normalizeBlockIds(allowedBlockIds, "water");
            if (horizontalRadius < 0 || horizontalRadius > 16) {
                throw new IllegalArgumentException("horizontalRadius must be in [0, 16]");
            }
            if (minDy < -16 || minDy > 16 || maxDy < -16 || maxDy > 16 || minDy > maxDy) {
                throw new IllegalArgumentException("dy range must be within [-16, 16] with minDy <= maxDy");
            }
        }

        public static Water of(Set<String> allowedBlockIds, int horizontalRadius, int minDy, int maxDy) {
            return new Water(allowedBlockIds, horizontalRadius, minDy, maxDy);
        }
    }

    public enum LightChannel {
        BLOCK,
        SKY,
        ANY
    }

    /** Minimum effective light strength [0, 15] on the chosen channel. */
    public record Light(int minStrength, LightChannel channel) {

        public Light {
            Objects.requireNonNull(channel, "channel");
            if (minStrength < 0 || minStrength > 15) {
                throw new IllegalArgumentException("minStrength must be in [0, 15]");
            }
        }

        public static Light of(int minStrength, LightChannel channel) {
            return new Light(minStrength, channel);
        }
    }

    private static Set<String> normalizeBlockIds(Set<String> allowedBlockIds, String axis) {
        Objects.requireNonNull(allowedBlockIds, axis + " allowedBlockIds");
        if (allowedBlockIds.isEmpty()) {
            throw new IllegalArgumentException(axis + " allowedBlockIds must not be empty");
        }
        TreeSet<String> sorted = new TreeSet<>();
        for (String id : allowedBlockIds) {
            Objects.requireNonNull(id, axis + " block id");
            if (!BLOCK_ID.matcher(id).matches()) {
                throw new IllegalArgumentException("invalid " + axis + " block id");
            }
            sorted.add(id);
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(sorted));
    }
}
