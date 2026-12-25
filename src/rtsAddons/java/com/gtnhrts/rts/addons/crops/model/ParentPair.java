package com.gtnhrts.rts.addons.crops.model;

import java.util.Objects;

/** Unordered parent species pair normalized so that {@code first <= second}. */
public record ParentPair(CropSpeciesId first, CropSpeciesId second) implements Comparable<ParentPair> {

    public ParentPair {
        Objects.requireNonNull(first, "first");
        Objects.requireNonNull(second, "second");
        if (first.compareTo(second) > 0) {
            CropSpeciesId swap = first;
            first = second;
            second = swap;
        }
    }

    public static ParentPair of(CropSpeciesId a, CropSpeciesId b) {
        return new ParentPair(a, b);
    }

    public boolean contains(CropSpeciesId species) {
        return first.equals(species) || second.equals(species);
    }

    public String canonical() {
        return first.canonical() + "+" + second.canonical();
    }

    @Override
    public String toString() {
        return canonical();
    }

    @Override
    public int compareTo(ParentPair other) {
        int byFirst = first.compareTo(other.first);
        return byFirst != 0 ? byFirst : second.compareTo(other.second);
    }
}
