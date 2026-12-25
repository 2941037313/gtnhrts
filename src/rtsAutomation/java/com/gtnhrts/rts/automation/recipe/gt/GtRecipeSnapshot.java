package com.gtnhrts.rts.automation.recipe.gt;

import java.util.*;

public record GtRecipeSnapshot(long observedAtTick, List<GtMapScan> maps,
        List<GtScanIssue> issues, GtCircuitTable circuitTable) {
    public GtRecipeSnapshot {
        if (observedAtTick < 0L) throw new IllegalArgumentException("observedAtTick must be >= 0");
        maps = copy(maps, "maps");
        issues = copy(issues, "issues");
        Objects.requireNonNull(circuitTable, "circuitTable");
    }
    public GtRecipeSnapshot(long observedAtTick, List<GtMapScan> maps, List<GtScanIssue> issues) {
        this(observedAtTick, maps, issues, GtCircuitTable.unavailable());
    }
    private static <T> List<T> copy(List<T> source, String name) {
        Objects.requireNonNull(source, name);
        List<T> out = new ArrayList<>();
        for (T value : source) out.add(Objects.requireNonNull(value, name));
        return List.copyOf(out);
    }
    public static GtRecipeSnapshot empty(long tick, GtCircuitTable table) {
        return new GtRecipeSnapshot(tick, List.of(), List.of(), table);
    }
}
