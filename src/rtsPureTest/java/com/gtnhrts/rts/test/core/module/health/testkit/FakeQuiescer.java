package com.gtnhrts.rts.test.core.module.health.testkit;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.module.health.PendingWork;
import com.gtnhrts.rts.core.module.health.PendingWorkQuiescer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class FakeQuiescer implements PendingWorkQuiescer {
    private final Map<ModuleId, QuiesceResult> results = new LinkedHashMap<>();
    private final List<String> calls = new ArrayList<>();
    private RuntimeException failure;
    public FakeQuiescer result(ModuleId id, PendingWork remaining, List<com.gtnhrts.rts.api.core.TaskId> attention) {
        results.put(id, new QuiesceResult(remaining, attention));
        return this;
    }
    public FakeQuiescer failWith(RuntimeException failure) { this.failure = failure; return this; }
    public List<String> calls() { return List.copyOf(calls); }
    @Override public QuiesceResult quiesce(ModuleId id, PendingWork before, long tick) {
        calls.add(id.value() + "@" + tick);
        if (failure != null) throw failure;
        return results.getOrDefault(id, new QuiesceResult(PendingWork.none(), List.of()));
    }
}
