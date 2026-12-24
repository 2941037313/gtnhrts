package com.gtnhrts.rts.core.runtime;

/** Read-only view of the session tick counter; a session starts at tick zero. */
public interface Ticker {

    long tick();
}
