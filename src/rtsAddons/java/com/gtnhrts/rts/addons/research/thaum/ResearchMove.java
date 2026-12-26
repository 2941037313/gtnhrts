package com.gtnhrts.rts.addons.research.thaum;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * One visible research-table action and its exact aspect-balance delta.
 *
 * <p>COMBINE has no cell target: {@code aspect} is the produced result and
 * {@code firstIngredient}/{@code secondIngredient} are consumed one each. PLACE has a visible
 * empty target cell and consumes one {@code aspect} from the balance. {@code aspects} is the
 * signed delta needed to replay the action over the observed pool; it never encodes an
 * ability to grant aspects.</p>
 */
public record ResearchMove(Kind kind, String aspect, ResearchPos target, String firstIngredient,
        String secondIngredient, Map<String, Integer> aspects) {
    public enum Kind { COMBINE, PLACE }

    public ResearchMove {
        Objects.requireNonNull(kind, "kind");
        ResearchIds.aspect(aspect, "aspect");
        Objects.requireNonNull(aspects, "aspects");
        if (kind == Kind.PLACE) {
            Objects.requireNonNull(target, "target");
            if (firstIngredient != null || secondIngredient != null)
                throw new IllegalArgumentException("PLACE has no ingredients");
            Map<String, Integer> expected = Map.of(aspect, -1);
            if (!expected.equals(new LinkedHashMap<>(aspects)))
                throw new IllegalArgumentException("PLACE delta must consume exactly one placed aspect");
        } else {
            if (target != null) throw new IllegalArgumentException("COMBINE has no cell target");
            ResearchIds.aspect(firstIngredient, "firstIngredient");
            ResearchIds.aspect(secondIngredient, "secondIngredient");
            if (secondIngredient.compareTo(firstIngredient) < 0) {
                String swap = firstIngredient;
                firstIngredient = secondIngredient;
                secondIngredient = swap;
            }
            Map<String, Integer> expected = new TreeMap<>();
            merge(expected, firstIngredient, -1);
            merge(expected, secondIngredient, -1);
            merge(expected, aspect, 1);
            if (!expected.equals(new TreeMap<>(aspects)))
                throw new IllegalArgumentException("COMBINE delta must consume both ingredients and yield the result");
        }
        TreeMap<String, Integer> sorted = new TreeMap<>();
        for (Map.Entry<String, Integer> e : aspects.entrySet()) {
            ResearchIds.aspect(e.getKey(), "delta aspect");
            Integer value = Objects.requireNonNull(e.getValue(), "delta value");
            if (value != 0) sorted.put(e.getKey(), value);
        }
        aspects = Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }

    public static ResearchMove combine(String first, String second, String result) {
        Map<String, Integer> delta = new TreeMap<>();
        merge(delta, first, -1);
        merge(delta, second, -1);
        merge(delta, result, 1);
        return new ResearchMove(Kind.COMBINE, result, null, first, second, delta);
    }

    public static ResearchMove place(String aspect, ResearchPos target) {
        return new ResearchMove(Kind.PLACE, aspect, Objects.requireNonNull(target, "target"), null, null,
                Map.of(aspect, -1));
    }

    private static void merge(Map<String, Integer> map, String key, int amount) {
        int next = map.getOrDefault(key, 0) + amount;
        if (next == 0) map.remove(key); else map.put(key, next);
    }
}
