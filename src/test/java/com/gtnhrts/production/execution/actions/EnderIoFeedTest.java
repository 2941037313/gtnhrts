package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.gtnhrts.production.execution.actions.EnderIoFeed.*;
import static org.junit.jupiter.api.Assertions.*;

class EnderIoFeedTest {
    private final ItemKey a = ItemKey.of("test:alloy");
    private final ItemKey b = ItemKey.of("test:plate");
    private final IngredientSpec first = IngredientSpec.consumedAny(List.of(a), 1, "Alloy");
    private final IngredientSpec second = IngredientSpec.consumedAny(List.of(b), 1, "Plate");
    private final Material empty = new Material(null, 0, 64);
    private Material supply(ItemKey key, int count) { return new Material(key, count, 64); }

    @Test void repeatedGlassDustInAnAlloyRecipeNeedsThreeSeparateStacks() {
        var recipe = List.of(first, first, first);
        for (int count = 1; count <= 64; count++) {
            var one = supply(a, count);
            assertEquals(new Load(0, a, count), allocate(recipe, List.of(empty, empty, empty),
                    List.of(supply(a, count * 3))));
            assertEquals(new Load(1, a, count), allocate(recipe, List.of(one, empty, empty),
                    List.of(supply(a, count * 2))));
            assertEquals(new Load(2, a, count), allocate(recipe, List.of(one, one, empty), List.of(one)));
        }
    }

    @Test void preflightPreventsHalfFilledBatchesAfterInventoryUnification() {
        var slice = List.of(first, second, first, second, first, second);
        var cells = java.util.Collections.nCopies(6, new Material(null, 0, 1));
        assertNull(allocate(slice, cells, List.of(supply(a, 2), supply(b, 40))));
        assertNull(allocate(slice, cells, List.of(supply(b, 40))));
        assertEquals(new Load(0, a, 1), allocate(slice, cells, List.of(supply(a, 6), supply(b, 6))));
        assertNull(allocate(List.of(first, second), List.of(supply(b, 1), empty),
                List.of(supply(a, 1), supply(b, 1))));
    }

    @Test void overlappingOreNamesReserveExactKeysAndRespectStackLimits() {
        var broad = IngredientSpec.consumedAny(List.of(a, b), 1, "Either");
        assertEquals(new Load(0, b, 3), allocate(List.of(broad, first), List.of(empty, empty),
                List.of(supply(a, 3), supply(b, 3))));
        var pair = IngredientSpec.consumedAny(List.of(a), 2, "Pair");
        assertEquals(new Load(0, a, 15), allocate(List.of(pair, second), List.of(supply(a, 1), empty),
                List.of(new Material(a, 31, 16), supply(b, 32))));
        assertNull(allocate(List.of(pair), List.of(empty), List.of(supply(a, 1))));
    }
}
