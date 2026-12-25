package com.gtnhrts.rts.automation.recipe.vanilla;

import java.util.List;
import java.util.Objects;

public record VanillaRecipeSnapshot(long observedAtTick, List<RawCraftingEntry> crafting,
        List<RawCustomEntry> custom, List<RawFurnaceEntry> furnace, List<FuelCandidate> furnaceFuels,
        List<RawIc2Entry> ic2, List<VanillaScanIssue> issues) {
    public VanillaRecipeSnapshot {
        if (observedAtTick < 0L) throw new IllegalArgumentException("observedAtTick must be >= 0");
        crafting = list(crafting, "crafting");
        custom = list(custom, "custom");
        furnace = list(furnace, "furnace");
        furnaceFuels = list(furnaceFuels, "furnaceFuels");
        ic2 = list(ic2, "ic2");
        issues = list(issues, "issues");
    }
    private static <T> List<T> list(List<T> source, String name) {
        Objects.requireNonNull(source, name);
        List<T> copy = new java.util.ArrayList<>();
        for (T value : source) copy.add(Objects.requireNonNull(value, name));
        return List.copyOf(copy);
    }
    public static VanillaRecipeSnapshot empty(long tick) {
        return new VanillaRecipeSnapshot(tick, List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }
}
