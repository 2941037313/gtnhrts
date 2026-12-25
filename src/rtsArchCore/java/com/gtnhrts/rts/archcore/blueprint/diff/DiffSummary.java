package com.gtnhrts.rts.archcore.blueprint.diff;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Counts over all evaluated target cells (never silently drops blocked/unknown). */
public record DiffSummary(int total, Map<DiffStatus,Integer> counts, int materialCells, int removalCells) {
    public DiffSummary {
        EnumMap<DiffStatus,Integer> copy = new EnumMap<>(DiffStatus.class); for (DiffStatus s : DiffStatus.values()) copy.put(s, counts.getOrDefault(s,0));
        counts = Collections.unmodifiableMap(copy);
    }
    public int count(DiffStatus s) { return counts.getOrDefault(s,0); }
    public static DiffSummary of(Iterable<CellDiff> cells) {
        EnumMap<DiffStatus,Integer> c = new EnumMap<>(DiffStatus.class); int n=0,m=0,r=0;
        for (CellDiff d : cells) { n++; c.merge(d.status(),1,Integer::sum); if(d.needsMaterial())m++; if(d.inRemovals())r++; }
        return new DiffSummary(n,c,m,r);
    }
}
