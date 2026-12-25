package com.gtnhrts.rts.core.replay;

import java.util.List;

public record ReplayPlan(String scenarioId, long seed, List<FaultSpec> faults, long initialEpochMillis) {
    public ReplayPlan {
        if (scenarioId == null || !scenarioId.matches("[A-Za-z0-9._-]{1,64}") || faults == null || initialEpochMillis < 0)
            throw new IllegalArgumentException("invalid replay plan");
        faults = List.copyOf(faults);
    }
    public ReplayClock clock() { return new ReplayClock(initialEpochMillis); }
    public List<String> deterministicIds(int count) {
        java.util.ArrayList<String> ids = new java.util.ArrayList<>();
        for (int i = 1; i <= count; i++) ids.add(String.format("id-%06d", i));
        return List.copyOf(ids);
    }
    public long[] randomSequence(int count) {
        long[] values = new long[Math.max(0, count)]; java.util.Random random = new java.util.Random(seed);
        for (int i = 0; i < values.length; i++) values[i] = random.nextLong();
        return values;
    }
}
