package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public record RawCustomEntry(String ownerId, RawCraftingEntry.Shape shape, int width, int height,
        List<List<ItemKey>> slots, ItemKey output, int outputCount) {
    public RawCustomEntry {
        Objects.requireNonNull(ownerId, "ownerId");
        ownerId = ownerId.trim().toLowerCase(Locale.ROOT);
        if (ownerId.isEmpty() || !ownerId.matches("[a-z0-9_.-]+")) {
            throw new IllegalArgumentException("invalid ownerId");
        }
        RawCraftingEntry valid = new RawCraftingEntry(shape, width, height, slots, output, outputCount);
        slots = valid.slots();
    }
}
