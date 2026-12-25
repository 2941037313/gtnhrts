package com.gtnhrts.rts.addons.bees.model;

/**
 * Read-only policy for last-source protection. Each {@code keepLast*} is the minimum number of
 * usable units of that kind that must remain after a planned consumption; zero disables that
 * per-kind minimum. {@code protectLastOfSpecies} additionally forbids reducing a species to zero
 * usable units across all kinds. The conservative {@link #strict()} policy is the default.
 */
public record BeeSourcePolicy(int keepLastPrincess, int keepLastDrone, int keepLastQueen,
        boolean protectLastOfSpecies) {

    private static final int MAX_KEEP = 1_000_000;

    public BeeSourcePolicy {
        if (keepLastPrincess < 0 || keepLastPrincess > MAX_KEEP
                || keepLastDrone < 0 || keepLastDrone > MAX_KEEP
                || keepLastQueen < 0 || keepLastQueen > MAX_KEEP) {
            throw new IllegalArgumentException("keepLast minima must be in [0, " + MAX_KEEP + "]");
        }
    }

    /** Keep at least one princess, one drone, one queen, and the last unit of every species. */
    public static BeeSourcePolicy strict() {
        return new BeeSourcePolicy(1, 1, 1, true);
    }

    public static BeeSourcePolicy none() {
        return new BeeSourcePolicy(0, 0, 0, false);
    }

    public int minimumFor(BeeUnitKind kind) {
        return switch (kind) {
            case PRINCESS -> keepLastPrincess;
            case DRONE -> keepLastDrone;
            case QUEEN -> keepLastQueen;
        };
    }
}
