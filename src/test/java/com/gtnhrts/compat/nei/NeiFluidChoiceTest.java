package com.gtnhrts.compat.nei;

import com.gtnhrts.compat.nei.RtsRecipeButton.FluidPortion;
import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NeiFluidChoiceTest {
    private static final FluidPortion WATER = new FluidPortion(ItemKey.fluid("water"), 1000);
    private static final FluidPortion DISTILLED = new FluidPortion(ItemKey.fluid("distilledwater"), 1000);
    private static final FluidPortion STEAM = new FluidPortion(ItemKey.fluid("steam"), 500);
    private static final List<FluidPortion> COOLANTS = List.of(WATER, DISTILLED);

    @Test void mergedCardHonorsTheDisplayedAlternativeEvenWithReversedSlots() {
        assertEquals(List.of(DISTILLED, STEAM),
                FluidPortion.resolve(List.of(COOLANTS, List.of(STEAM)), List.of(STEAM, DISTILLED)));
    }

    @Test void useOnlyTheDeclaredAmountOfAnAlternative() {
        FluidPortion half = new FluidPortion(DISTILLED.key(), 500);
        assertEquals(List.of(WATER), FluidPortion.resolve(List.of(COOLANTS), List.of(half)));
        assertEquals(List.of(half), FluidPortion.resolve(List.of(List.of(WATER, half)), List.of(half)));
    }

    @Test void ignorePhysicalCellsAndUnrelatedFluids() {
        FluidPortion cell = new FluidPortion(ItemKey.of("IC2:itemCellEmpty#fluid=water"), 1000);
        assertEquals(List.of(WATER), FluidPortion.resolve(List.of(COOLANTS), List.of(cell)));
        assertEquals(List.of(WATER), FluidPortion.resolve(List.of(COOLANTS), List.of(STEAM)));
    }

    @Test void incompleteAmbiguousAndDuplicateDisplaysCannotReassignSlots() {
        List<List<FluidPortion>> inputs = List.of(COOLANTS, List.of(STEAM, DISTILLED));
        assertEquals(List.of(WATER, STEAM), FluidPortion.resolve(inputs, List.of(DISTILLED)));
        assertEquals(List.of(WATER, STEAM), FluidPortion.resolve(inputs, List.of(DISTILLED, STEAM)));
        assertEquals(List.of(WATER, STEAM),
                FluidPortion.resolve(List.of(COOLANTS, List.of(STEAM)), List.of(DISTILLED, WATER)));
    }
}
