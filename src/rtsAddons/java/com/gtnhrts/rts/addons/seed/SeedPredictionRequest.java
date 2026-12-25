package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.ScanScope;
import java.util.Objects;
import java.util.Set;

/**
 * Bounded prediction request bound to an active seed session and one world scope/dimension.
 * Requests carry no raw seed; the service resolves the seed only from the active session.
 */
public record SeedPredictionRequest(
        SeedSessionId sessionId,
        String scopeKey,
        int dimension,
        ScanScope box,
        Set<DepositKind> kinds,
        String modelId,
        String modelVersion,
        int maxChunks,
        int maxDeposits) {

    public static final int DEFAULT_MAX_CHUNKS = 1024;
    public static final int DEFAULT_MAX_DEPOSITS = 256;

    public SeedPredictionRequest {
        Objects.requireNonNull(sessionId, "sessionId");
        requireText(scopeKey, "scopeKey", 256);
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
        if (maxChunks <= 0 || maxDeposits <= 0) {
            throw new IllegalArgumentException("maxChunks and maxDeposits must be > 0");
        }
    }

    /** Request with the maximum allowed chunk and deposit budgets. */
    public static SeedPredictionRequest of(SeedSessionId sessionId, String scopeKey, int dimension,
            ScanScope box, Set<DepositKind> kinds, String modelId, String modelVersion) {
        return new SeedPredictionRequest(sessionId, scopeKey, dimension, box, kinds, modelId, modelVersion,
                DEFAULT_MAX_CHUNKS, DEFAULT_MAX_DEPOSITS);
    }

    /** Number of 16x16 chunk columns touched by a block box; saturated at Long.MAX_VALUE. */
    public static long chunkCount(ScanScope box) {
        Objects.requireNonNull(box, "box");
        long cx0 = Math.floorDiv(box.minX(), 16);
        long cx1 = Math.floorDiv(box.maxX(), 16);
        long cz0 = Math.floorDiv(box.minZ(), 16);
        long cz1 = Math.floorDiv(box.maxZ(), 16);
        long xCount = cx1 - cx0 + 1L;
        long zCount = cz1 - cz0 + 1L;
        return xCount > Long.MAX_VALUE / zCount ? Long.MAX_VALUE : xCount * zCount;
    }

    private static void requireText(String value, String field, int maxLength) {
        if (value == null || value.trim().isEmpty() || value.length() > maxLength || value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(field + " must be non-blank and at most " + maxLength + " chars");
        }
    }
}
