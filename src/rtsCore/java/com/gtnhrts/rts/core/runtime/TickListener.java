package com.gtnhrts.rts.core.runtime;

/** One named tick listener; invoked on the main thread and expected to return quickly. */
public interface TickListener {

    String name();

    void onTick(long tick);
}
