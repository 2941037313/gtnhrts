package com.gtnhrts.rts.test.testkit;

import java.util.UUID;

/** Instance-scoped deterministic monotonic identifiers, starting at zero. */
public final class DeterministicIds {
    private long next;
    public synchronized long next() { return next++; }
    public synchronized UUID nextUuid() { return new UUID(0L, next++); }
    public synchronized String nextCanonical() { return nextUuid().toString(); }
    public synchronized void reset() { next = 0L; }
}
