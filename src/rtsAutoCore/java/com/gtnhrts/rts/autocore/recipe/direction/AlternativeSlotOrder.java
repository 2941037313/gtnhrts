package com.gtnhrts.rts.autocore.recipe.direction;

import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

public final class AlternativeSlotOrder {
    private AlternativeSlotOrder() { }

    public static List<SlotView> slots(Recipe recipe, Map<ResourceKey, Integer> available) {
        if (recipe == null) throw new IllegalArgumentException("recipe must not be null");
        Map<ResourceKey, Integer> amounts = validateAvailable(available);
        List<SlotView> views = new ArrayList<>();
        List<Ingredient> inputs = recipe.inputs();
        for (int index = 0; index < inputs.size(); index++) {
            Ingredient ingredient = inputs.get(index);
            if (ingredient == null) throw new IllegalArgumentException("ingredient must not be null");
            List<ResourceKey> candidates = canonicalCandidates(ingredient);
            if (candidates.isEmpty()) throw new IllegalArgumentException("slot has no alternatives");
            long total = 0L;
            for (ResourceKey key : candidates) {
                total += Math.max(0, amount(amounts, key));
                if (total > Integer.MAX_VALUE) throw new IllegalArgumentException("availableTotal overflow");
            }
            views.add(new SlotView(index, candidates, candidates.size(), (int) total));
        }
        views.sort(Comparator.comparingInt((SlotView v) -> v.alternativeCount())
                .thenComparingInt(SlotView::availableTotal)
                .thenComparing(AlternativeSlotOrder::signature)
                .thenComparingInt(SlotView::ingredientIndex));
        return List.copyOf(views);
    }

    public static List<ResourceKey> candidates(SlotView slot, Map<ResourceKey, Integer> available) {
        if (slot == null) throw new IllegalArgumentException("slot must not be null");
        Map<ResourceKey, Integer> amounts = validateAvailable(available);
        List<ResourceKey> ordered = new ArrayList<>(slot.candidates());
        ordered.sort(Comparator.comparingInt((ResourceKey key) -> amount(amounts, key)).reversed()
                .thenComparing(ResourceKey::canonical)
                .thenComparing(key -> key.kind().name()));
        return List.copyOf(ordered);
    }

    private static List<ResourceKey> canonicalCandidates(Ingredient ingredient) {
        LinkedHashMap<String, ResourceKey> unique = new LinkedHashMap<>();
        for (ResourceKey key : ProductProtection.ingredientAlternatives(ingredient)) {
            if (key == null) throw new IllegalArgumentException("alternative key must not be null");
            if (key.canonical() == null || key.canonical().isBlank()) {
                throw new IllegalArgumentException("alternative canonical required");
            }
            unique.putIfAbsent(key.kind().name() + "\u0000" + key.canonical(), key);
        }
        List<ResourceKey> sorted = new ArrayList<>(unique.values());
        sorted.sort(Comparator.comparing(ResourceKey::canonical).thenComparing(key -> key.kind().name()));
        return List.copyOf(sorted);
    }

    private static String signature(SlotView view) {
        List<String> canonicals = new ArrayList<>();
        for (ResourceKey key : view.candidates()) canonicals.add(key.canonical());
        return String.join("|", canonicals);
    }

    private static int amount(Map<ResourceKey, Integer> amounts, ResourceKey key) {
        Integer value = amounts.get(key);
        return value == null ? 0 : Math.max(0, value);
    }

    private static Map<ResourceKey, Integer> validateAvailable(Map<ResourceKey, Integer> available) {
        if (available == null) throw new IllegalArgumentException("available must not be null");
        LinkedHashMap<ResourceKey, Integer> amounts = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : available.entrySet()) {
            ResourceKey key = entry.getKey();
            Integer value = entry.getValue();
            if (key == null) throw new IllegalArgumentException("available key must not be null");
            if (value == null) throw new IllegalArgumentException("available amount must not be null");
            if (key.canonical() == null || key.canonical().isBlank()) {
                throw new IllegalArgumentException("available canonical required");
            }
            amounts.put(key, value);
        }
        return amounts;
    }
}
