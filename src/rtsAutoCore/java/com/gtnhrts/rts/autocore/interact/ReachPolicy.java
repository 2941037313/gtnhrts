package com.gtnhrts.rts.autocore.interact;

/** Immutable hard bounds for local target reachability; defaults are the P040 frozen values. */
public record ReachPolicy(long maxReachMm, double eyeHeightBlocks, int horizontalRadius, int verticalRadius,
        int maxStandingCandidates, int maxFaceCandidates, double edgeInsetBlocks) {
    public ReachPolicy {
        if (maxReachMm <= 0L || !Double.isFinite(eyeHeightBlocks) || eyeHeightBlocks < 0.0d
                || horizontalRadius < 0 || verticalRadius < 0 || maxStandingCandidates <= 0
                || maxFaceCandidates <= 0 || maxFaceCandidates > 6
                || !Double.isFinite(edgeInsetBlocks) || edgeInsetBlocks < 0.0d) {
            throw new IllegalArgumentException("reach policy");
        }
    }

    public static ReachPolicy defaults() {
        return new ReachPolicy(4500L, 1.62d, 5, 2, 8, 6, 0.001d);
    }

    public long effectiveReachMm(long requestedMm) {
        return Math.min(requestedMm, maxReachMm);
    }
}
