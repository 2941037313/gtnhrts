package com.gtnhrts.rts.addons.crops.model;

import java.util.Objects;

/** Positive crop tier/rank value (1..100); never inferred from a localized name. */
public record CropTier(int level) implements Comparable<CropTier> {

    public static final int MIN_LEVEL = 1;
    public static final int MAX_LEVEL = 100;

    public CropTier {
        if (level < MIN_LEVEL || level > MAX_LEVEL) {
            throw new IllegalArgumentException("crop tier level must be in [" + MIN_LEVEL + ", " + MAX_LEVEL + "]");
        }
    }

    public static CropTier of(int level) {
        return new CropTier(level);
    }

    public static CropTier first() {
        return new CropTier(MIN_LEVEL);
    }

    @Override
    public int compareTo(CropTier other) {
        return Integer.compare(level, Objects.requireNonNull(other, "other").level);
    }
}
