package com.gtnhrts.rts.addons.research.thaum;

/** Observed combine operation: one first + one second produce one result. Order is immaterial. */
public record AspectRecipe(String result, String first, String second) implements Comparable<AspectRecipe> {
    public AspectRecipe {
        ResearchIds.aspect(result, "result");
        ResearchIds.aspect(first, "first");
        ResearchIds.aspect(second, "second");
        if (second.compareTo(first) < 0) {
            String swap = first;
            first = second;
            second = swap;
        }
        if (result.equals(first) || result.equals(second))
            throw new IllegalArgumentException("a recipe result must differ from its ingredients");
    }

    @Override public int compareTo(AspectRecipe other) {
        int byResult = result.compareTo(other.result);
        if (byResult != 0) return byResult;
        int byFirst = first.compareTo(other.first);
        return byFirst != 0 ? byFirst : second.compareTo(other.second);
    }
}
