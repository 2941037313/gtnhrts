package com.gtnhrts.rts.automation.recipe.other;

import java.util.*;

public record OtherRecipeSnapshot(long observedAtTick, List<OtherRawRecipe> sources,
        List<OtherScanIssue> issues, List<OtherSourceStatus> statuses) {
    public OtherRecipeSnapshot {
        if (observedAtTick < 0L) throw new IllegalArgumentException("observedAtTick must be >= 0");
        sources = copy(sources, "sources");
        issues = copy(issues, "issues");
        statuses = copy(statuses, "statuses");
    }
    public OtherRecipeSnapshot(long observedAtTick, List<OtherRawRecipe> sources, List<OtherScanIssue> issues) {
        this(observedAtTick, sources, issues, List.of());
    }
    private static <T> List<T> copy(List<T> source, String name) {
        if (source == null) throw new IllegalArgumentException(name + " must not be null");
        List<T> copy = new ArrayList<>();
        for (T value : source) {
            if (value == null) throw new IllegalArgumentException(name + " element must not be null");
            copy.add(value);
        }
        return List.copyOf(copy);
    }
}
