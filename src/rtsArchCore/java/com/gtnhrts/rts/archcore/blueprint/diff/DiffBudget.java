package com.gtnhrts.rts.archcore.blueprint.diff;

/** Deterministic work accounting; exceeded means the result is partial and never complete. */
public record DiffBudget(int limit, int visited, int chunks, boolean exceeded) {
    public DiffBudget { if(limit<0||visited<0||chunks<0) throw new IllegalArgumentException("budget counters must be >= 0"); }
}
