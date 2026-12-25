package com.gtnhrts.rts.addons.seed;

/**
 * Canonical seed value held only in memory. There is deliberately no public numeric getter,
 * serializer or useful {@link #toString()}; model implementations in this package read the
 * value through the package-private capability and must never log or persist it.
 */
public final class SeedInput {

    private final long canonicalSeed;

    SeedInput(long canonicalSeed) {
        this.canonicalSeed = canonicalSeed;
    }

    /** Package-private capability for trusted seed models and the session implementation. */
    long seedValueForModel() {
        return canonicalSeed;
    }

    @Override
    public String toString() {
        return SeedPrivacy.REDACTED_INPUT;
    }
}
