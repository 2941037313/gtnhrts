package com.gtnhrts.rts.automation.world;

import java.util.Objects;

/**
 * Session-local monotonic world revision. Initial value is 0; the first valid snapshot observes
 * revision 1. Revision increases only when identity, dimension or content fingerprint changes or
 * when explicitly invalidated; the state is never persisted or shared across sessions.
 */
public final class WorldRevisionTracker implements WorldChangeSink {

    private long revision;
    private boolean observed;
    private String worldIdentity;
    private int dimension;
    private String fingerprint;

    public synchronized long current() {
        return revision;
    }

    public synchronized long observe(String worldIdentity, int dimension, String fingerprint, long tick) {
        Objects.requireNonNull(worldIdentity, "worldIdentity");
        Objects.requireNonNull(fingerprint, "fingerprint");
        if (worldIdentity.isEmpty() || fingerprint.isEmpty()) {
            throw new IllegalArgumentException("worldIdentity and fingerprint must not be empty");
        }
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        boolean changed = !observed || this.dimension != dimension
                || !this.worldIdentity.equals(worldIdentity) || !this.fingerprint.equals(fingerprint);
        if (changed) {
            bump();
            this.observed = true;
            this.worldIdentity = worldIdentity;
            this.dimension = dimension;
            this.fingerprint = fingerprint;
        }
        return revision;
    }

    public synchronized long invalidate(String reason, long tick) {
        Objects.requireNonNull(reason, "reason");
        if (reason.isEmpty()) {
            throw new IllegalArgumentException("reason must not be empty");
        }
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        bump();
        return revision;
    }

    @Override
    public void onWorldChanged(String reason, long tick) {
        invalidate(reason, tick);
    }

    private void bump() {
        if (revision == Long.MAX_VALUE) {
            throw new IllegalStateException("world revision exhausted");
        }
        revision++;
    }
}
