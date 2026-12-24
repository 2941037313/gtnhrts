package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.module.ModuleId;

@FunctionalInterface
public interface PendingWorkProbe {
    /** Must be fast and read-only; an exception is treated fail-closed by the coordinator. */
    PendingWork read(ModuleId id, long tick);
}
