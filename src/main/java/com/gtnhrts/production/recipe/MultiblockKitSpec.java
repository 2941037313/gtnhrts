package com.gtnhrts.production.recipe;

import java.util.List;
import java.util.Objects;

/** One physical build. A dedicated hatch (e.g. top muffler) never replaces a shell block. */
public record MultiblockKitSpec(ItemKey controller, CasingSlot casingSlot, List<Part> parts,
                                List<Limit> limits, boolean approximate) {
    public MultiblockKitSpec(ItemKey controller, CasingSlot casingSlot, List<Part> parts) {
        this(controller, casingSlot, parts, List.of(), false);
    }

    /** E.g. bottom-only hatches cannot overflow into the exhaust layer. */
    public record Limit(java.util.Set<String> roles, int slots) {
        public Limit { roles = java.util.Set.copyOf(roles); }
    }

    public record CasingSlot(ItemKey item, int totalShellSlots, int minCasingCount, List<ItemKey> variants) {
        public CasingSlot(ItemKey item, int totalShellSlots, int minCasingCount) {
            this(item, totalShellSlots, minCasingCount, List.of(item));
        }

        public CasingSlot {
            variants = List.copyOf(variants);
            if (!item.equals(variants.get(0))) throw new IllegalArgumentException();
            if (minCasingCount < 0 || minCasingCount > totalShellSlots) throw new IllegalArgumentException();
        }
    }

    public record Part(String role, List<ItemKey> variants, int count, int minCount, int maxCount,
                       boolean consumesCasing) {
        public Part {
            variants = List.copyOf(variants);
            if (variants.isEmpty() || minCount < 0 || count < minCount || count > maxCount)
                throw new IllegalArgumentException();
        }

        public static Part fixed(String role, List<ItemKey> variants, int count) {
            return new Part(role, variants, count, count, count, false);
        }

        public boolean fixedCount() { return minCount == maxCount; }
    }

    public MultiblockKitSpec {
        Objects.requireNonNull(controller);
        parts = List.copyOf(parts);
        limits = List.copyOf(limits);
        long occupied = parts.stream().filter(Part::consumesCasing).mapToLong(Part::count).sum();
        if (casingSlot == null ? parts.stream().anyMatch(Part::consumesCasing)
                : occupied > casingSlot.totalShellSlots - casingSlot.minCasingCount)
            throw new IllegalArgumentException("Not enough shell slots");
    }
}
