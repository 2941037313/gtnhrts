package com.gtnhrts.rts.core.recovery;

import com.gtnhrts.rts.core.sched.AutoRunGate;

/** Closed until tasks are safely parked; opening never grants player confirmation or AUTO control. */
public final class RecoveryAutoRunGate implements AutoRunGate {
    private boolean open;
    @Override public boolean allowsAutoRun() { return open; }
    void close() { open = false; }
    void open() { open = true; }
}
