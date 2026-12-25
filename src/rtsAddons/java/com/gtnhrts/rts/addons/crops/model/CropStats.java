package com.gtnhrts.rts.addons.crops.model;

/** Observed/declared crop stats in [0, 31] per axis; no value is defaulted from a name. */
public record CropStats(int growth, int gain, int resistance) {

    public static final int MIN = 0;
    public static final int MAX = 31;
    public static final CropStats ZERO = new CropStats(0, 0, 0);

    public CropStats {
        if (growth < MIN || growth > MAX || gain < MIN || gain > MAX || resistance < MIN || resistance > MAX) {
            throw new IllegalArgumentException("crop stats must each be in [" + MIN + ", " + MAX + "]");
        }
    }

    public static CropStats of(int growth, int gain, int resistance) {
        return new CropStats(growth, gain, resistance);
    }

    public static CropStats zero() {
        return ZERO;
    }

    /** True when every axis of this observation is at least the supplied threshold. */
    public boolean meets(CropStats threshold) {
        return growth >= threshold.growth && gain >= threshold.gain && resistance >= threshold.resistance;
    }

    /** True when no axis requires a positive value. */
    public boolean isZero() {
        return growth == 0 && gain == 0 && resistance == 0;
    }
}
