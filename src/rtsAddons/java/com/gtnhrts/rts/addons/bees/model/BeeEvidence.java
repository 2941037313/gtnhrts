package com.gtnhrts.rts.addons.bees.model;

import com.gtnhrts.rts.api.world.Confidence;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Provenance of one observation or catalog rule. Only CONFIRMED and OBSERVED evidence may back a
 * decision; ESTIMATED and UNKNOWN are carried for transparency but never counted as stock.
 */
public record BeeEvidence(String source, String dataVersion, long observedAtTick, Confidence confidence, String detail) {

    private static final Pattern SOURCE = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:/-]{0,95}");
    private static final int MAX_DETAIL = 160;

    public BeeEvidence {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(dataVersion, "dataVersion");
        Objects.requireNonNull(confidence, "confidence");
        detail = detail == null ? "" : detail.trim();
        if (!SOURCE.matcher(source).matches()) {
            throw new IllegalArgumentException("invalid evidence source");
        }
        if (dataVersion.length() > 64) {
            throw new IllegalArgumentException("dataVersion must be at most 64 characters");
        }
        for (int i = 0; i < dataVersion.length(); i++) {
            char c = dataVersion.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new IllegalArgumentException("dataVersion must not contain control characters");
            }
        }
        if (observedAtTick < 0) {
            throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
        if (detail.length() > MAX_DETAIL) {
            throw new IllegalArgumentException("detail must be at most 160 characters");
        }
        for (int i = 0; i < detail.length(); i++) {
            char c = detail.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new IllegalArgumentException("detail must not contain control characters");
            }
        }
    }

    public static BeeEvidence of(String source, String dataVersion, long observedAtTick,
            Confidence confidence, String detail) {
        return new BeeEvidence(source, dataVersion == null ? "" : dataVersion, observedAtTick, confidence, detail);
    }

    /** Evidence of a declared catalog rule; tick 0 means "not a world-tick observation". */
    public static BeeEvidence rule(String source, String version, String detail) {
        return new BeeEvidence(source, version == null ? "" : version, 0L, Confidence.OBSERVED, detail);
    }

    public static BeeEvidence observed(String source, String version, long observedAtTick,
            Confidence confidence, String detail) {
        return new BeeEvidence(source, version == null ? "" : version, observedAtTick, confidence, detail);
    }

    /** Only CONFIRMED and OBSERVED may back execution or stock accounting. */
    public boolean actionable() {
        return confidence == Confidence.CONFIRMED || confidence == Confidence.OBSERVED;
    }

    public BeeEvidence withConfidence(Confidence replacement) {
        return new BeeEvidence(source, dataVersion, observedAtTick, replacement, detail);
    }
}
