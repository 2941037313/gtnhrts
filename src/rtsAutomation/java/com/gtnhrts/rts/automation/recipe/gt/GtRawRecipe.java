package com.gtnhrts.rts.automation.recipe.gt;

import java.util.*;

public record GtRawRecipe(
        String recipeKey,
        List<GtRawItemStack> itemInputs, List<Integer> inputChances,
        List<GtRawFluidStack> fluidInputs, List<List<GtRawFluidStack>> altFluidInputs,
        List<Integer> fluidInputChances,
        List<GtRawItemStack> itemOutputs, List<Integer> outputChances,
        List<GtRawFluidStack> fluidOutputs, List<Integer> fluidOutputChances,
        List<GtRawSpecialSlot> specialItems,
        long specialValue, long euT, int durationTicks,
        boolean enabled, boolean hidden, boolean fakeRecipe, boolean nbtSensitive) {
    public GtRawRecipe {
        if (recipeKey == null || recipeKey.isBlank()) throw new IllegalArgumentException("recipeKey required");
        itemInputs = itemList(itemInputs, "itemInputs");
        inputChances = ints(inputChances, "inputChances");
        fluidInputs = fluidList(fluidInputs, "fluidInputs");
        altFluidInputs = altFluidList(altFluidInputs);
        fluidInputChances = ints(fluidInputChances, "fluidInputChances");
        itemOutputs = itemList(itemOutputs, "itemOutputs");
        outputChances = ints(outputChances, "outputChances");
        fluidOutputs = fluidList(fluidOutputs, "fluidOutputs");
        fluidOutputChances = ints(fluidOutputChances, "fluidOutputChances");
        Objects.requireNonNull(specialItems, "specialItems");
        List<GtRawSpecialSlot> slots = new ArrayList<>();
        for (GtRawSpecialSlot slot : specialItems) {
            if (slot == null) throw new NullPointerException("special slot");
            slots.add(slot);
        }
        specialItems = List.copyOf(slots);
    }
    private static List<GtRawItemStack> itemList(List<GtRawItemStack> source, String name) {
        Objects.requireNonNull(source, name);
        List<GtRawItemStack> copy = new ArrayList<>();
        for (GtRawItemStack value : source) copy.add(Objects.requireNonNull(value, name));
        return List.copyOf(copy);
    }
    private static List<GtRawFluidStack> fluidList(List<GtRawFluidStack> source, String name) {
        Objects.requireNonNull(source, name);
        List<GtRawFluidStack> copy = new ArrayList<>();
        for (GtRawFluidStack value : source) copy.add(Objects.requireNonNull(value, name));
        return List.copyOf(copy);
    }
    private static List<List<GtRawFluidStack>> altFluidList(List<List<GtRawFluidStack>> source) {
        Objects.requireNonNull(source, "altFluidInputs");
        List<List<GtRawFluidStack>> copy = new ArrayList<>();
        for (List<GtRawFluidStack> group : source) copy.add(fluidList(group, "altFluidInputs"));
        return List.copyOf(copy);
    }
    private static List<Integer> ints(List<Integer> source, String name) {
        Objects.requireNonNull(source, name);
        List<Integer> copy = new ArrayList<>();
        for (Integer value : source) copy.add(Objects.requireNonNull(value, name));
        return List.copyOf(copy);
    }
}
