package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public record RawCraftingEntry(Shape shape, int width, int height, List<List<ItemKey>> slots,
        ItemKey output, int outputCount) {
    public enum Shape { SHAPED, SHAPELESS }
    public RawCraftingEntry {
        Objects.requireNonNull(shape, "shape");
        Objects.requireNonNull(output, "output");
        if (outputCount <= 0) throw new IllegalArgumentException("outputCount must be > 0");
        Objects.requireNonNull(slots, "slots");
        List<List<ItemKey>> copy = new ArrayList<>();
        for (List<ItemKey> slot : slots) {
            if (slot == null) throw new NullPointerException("slot");
            List<ItemKey> alternatives = new ArrayList<>();
            for (ItemKey key : slot) {
                if (key == null) throw new NullPointerException("alternative key");
                alternatives.add(key);
            }
            copy.add(List.copyOf(alternatives));
        }
        slots = List.copyOf(copy);
        if (shape == Shape.SHAPED) {
            if (width < 1 || width > 3 || height < 1 || height > 3 || slots.size() != width * height) {
                throw new IllegalArgumentException("invalid shaped grid dimensions");
            }
        } else if (width != 0 || height != 0) {
            throw new IllegalArgumentException("shapeless requires width=height=0");
        }
    }
}
