package com.gtnhrts.rts.api.recipe;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import java.util.Objects;

/** One recipe input slot with optional item/fluid alternatives and batch constraints. */
public record Ingredient(
        List<ItemKey> anyOfItems,
        List<FluidKey> anyOfFluids,
        int count,
        IngredientUse use,
        int consumeChanceBp,
        int batchQuantum,
        int toolUsesPerBatch) {

    public Ingredient {
        anyOfItems = List.copyOf(Objects.requireNonNull(anyOfItems, "anyOfItems"));
        anyOfFluids = List.copyOf(Objects.requireNonNull(anyOfFluids, "anyOfFluids"));
        if (anyOfItems.isEmpty() && anyOfFluids.isEmpty()) {
            throw new IllegalArgumentException("ingredient needs at least one item or fluid alternative");
        }
        Objects.requireNonNull(use, "use");
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0");
        }
        if (consumeChanceBp < 0 || consumeChanceBp > 10_000) {
            throw new IllegalArgumentException("consumeChanceBp must be in [0, 10000]");
        }
        if (batchQuantum < 0) {
            throw new IllegalArgumentException("batchQuantum must be >= 0");
        }
        if (toolUsesPerBatch < 0) {
            throw new IllegalArgumentException("toolUsesPerBatch must be >= 0");
        }
        if (use == IngredientUse.CONSUME) {
            if (count <= 0) {
                throw new IllegalArgumentException("CONSUME requires count > 0");
            }
            if (toolUsesPerBatch != 0) {
                throw new IllegalArgumentException("CONSUME must not consume tool uses");
            }
        } else if (use == IngredientUse.CIRCUIT) {
            if (count != 0) {
                throw new IllegalArgumentException("CIRCUIT must have count == 0");
            }
            if (toolUsesPerBatch != 0) {
                throw new IllegalArgumentException("CIRCUIT must not consume tool uses");
            }
        } else if (use != IngredientUse.TOOL && use != IngredientUse.CATALYST) {
            // TOOL and CATALYST only reserve the item; their optional durability is carried by
            // toolUsesPerBatch and is never deducted from the ingredient count here.
            throw new IllegalArgumentException("unsupported ingredient use");
        } else {
            // TOOL/CATALYST: count >= 0 and toolUsesPerBatch >= 0 are valid together.
        }
        if (use != IngredientUse.CONSUME && consumeChanceBp != 0) {
            throw new IllegalArgumentException("only CONSUME may carry a consumption chance");
        }
        if (batchQuantum > 0) {
            if (count <= 0 || count % batchQuantum != 0) {
                throw new IllegalArgumentException("explicit batchQuantum must divide a positive count");
            }
        }
    }
}
