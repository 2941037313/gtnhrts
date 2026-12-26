package com.gtnhrts.rts.addons.research.thaum;

/** One explicit symmetric "these two placed aspects connect" fact; never defaulted. */
public record AspectCompatibility(String first, String second) implements Comparable<AspectCompatibility> {
    public AspectCompatibility {
        ResearchIds.aspect(first, "first");
        ResearchIds.aspect(second, "second");
        if (second.compareTo(first) < 0) {
            String swap = first;
            first = second;
            second = swap;
        }
    }

    @Override public int compareTo(AspectCompatibility other) {
        int byFirst = first.compareTo(other.first);
        return byFirst != 0 ? byFirst : second.compareTo(other.second);
    }
}
