package com.gtnhrts.rts.test.core.module.health.testkit;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.module.health.PendingWork;
import com.gtnhrts.rts.core.module.health.PendingWorkProbe;
import java.util.LinkedHashMap;
import java.util.Map;

public final class FakePendingWorkProbe implements PendingWorkProbe {
    private final Map<ModuleId, PendingWork> values = new LinkedHashMap<>();
    private RuntimeException failure;
    private int calls;
    public FakePendingWorkProbe set(ModuleId id, PendingWork work) { values.put(id, work); return this; }
    public FakePendingWorkProbe failWith(RuntimeException failure) { this.failure = failure; return this; }
    public int calls() { return calls; }
    @Override public PendingWork read(ModuleId id, long tick) {
        calls++;
        if (failure != null) throw failure;
        return values.getOrDefault(id, PendingWork.none());
    }
}
