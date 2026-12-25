package com.gtnhrts.rts.addons.seed;

/**
 * Opaque inference candidate exposed to callers. It deliberately contains only a random
 * temporary identifier and counters; the candidate seed itself stays in the session's private
 * mapping and never appears in this object's fields or toString().
 */
public record SeedCandidate(String candidateId, int hits, int misses, int pending, int rank) {

    public SeedCandidate {
        if (candidateId == null || candidateId.trim().isEmpty() || candidateId.length() > 128
                || candidateId.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("candidateId must be non-blank and at most 128 chars");
        }
        if (hits < 0 || misses < 0 || pending < 0) {
            throw new IllegalArgumentException("candidate counters must be >= 0");
        }
        if (rank < 1) {
            throw new IllegalArgumentException("candidate rank must be >= 1");
        }
    }
}
