package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.ScanScope;
import java.util.Objects;
import java.util.Set;

/**
 * Bounded seed-inference request. The candidate space is exactly
 * {@code [rangeStart, rangeStart + span)}; no caller may widen it silently.
 */
public record SeedInferenceRequest(
        long rangeStart,
        int span,
        int dimension,
        ScanScope box,
        Set<DepositKind> kinds,
        String modelId,
        String modelVersion,
        int maxCandidates,
        int maxObserved) {

    public static final int MAX_SPAN = 65536;
    public static final int MAX_CANDIDATES = 4096;
    public static final int MAX_OBSERVED = 256;

    public SeedInferenceRequest {
        if (span <= 0) {
            throw new IllegalArgumentException("span must be > 0");
        }
        Objects.requireNonNull(box, "box");
        Objects.requireNonNull(kinds, "kinds");
        if (kinds.isEmpty()) {
            throw new IllegalArgumentException("kinds must not be empty");
        }
        for (DepositKind kind : kinds) {
            Objects.requireNonNull(kind, "kind");
        }
        kinds = Set.copyOf(kinds);
        requireText(modelId, "modelId", 64);
        requireText(modelVersion, "modelVersion", 64);
        if (maxCandidates <= 0 || maxObserved <= 0) {
            throw new IllegalArgumentException("maxCandidates and maxObserved must be > 0");
        }
    }

    public static SeedInferenceRequest of(long rangeStart, int span, int dimension, ScanScope box,
            Set<DepositKind> kinds, String modelId, String modelVersion) {
        return new SeedInferenceRequest(rangeStart, span, dimension, box, kinds, modelId, modelVersion,
                MAX_CANDIDATES, MAX_OBSERVED);
    }

    private static void requireText(String value, String field, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + maxLength + " chars");
        }
    }
}
