package com.gtnhrts.compat.nei;

import com.gtnhrts.compat.nei.RecipeButtonLayout.Point;
import com.gtnhrts.compat.nei.RecipeButtonLayout.Rect;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RecipeButtonGeometryTest {
    @Test void autoAndLegacyColumnsShareTheBottomTwoRowsOnEveryCard() {
        for (int height : List.of(65, 67, 104)) {
            int y = height - 18;
            var auto = new Rect(0, 0, 12, 12);
            var legacy = List.of(new Rect(154, y, 12, 12), new Rect(154, y - 13, 12, 12),
                    new Rect(154, y - 26, 12, 12));
            for (var buttons : List.of(legacy, List.of(auto, auto, auto))) {
                var pair = RecipeButtonLayout.place(166, height, buttons, List.of(), false);
                assertEquals(List.of(new Point(141, y), new Point(141, y - 13)), pair);
                assertEquals(pair.subList(0, 1), RecipeButtonLayout.place(166, height, buttons, List.of(), true));
                for (var p : pair) assertTrue(legacy.stream().noneMatch(b -> b.overlaps(p)));
            }
        }
    }

    @Test void dynamicMarginAndMixedAddonButtonsStayClearOfBothColumns() {
        var nativeButtons = List.of(new Rect(168, 49, 12, 12), new Rect(168, 35, 12, 12),
                new Rect(168, 21, 12, 12), new Rect(9, 47, 12, 12));
        assertEquals(List.of(new Point(154, 49), new Point(154, 36)),
                RecipeButtonLayout.place(166, 67, nativeButtons, List.of(), false));
        var mixed = List.of(new Rect(154, 49, 12, 12), new Rect(0, 0, 12, 12), new Rect(141, 36, 12, 12));
        var pair = RecipeButtonLayout.place(166, 67, mixed, List.of(), false);
        assertEquals(2, pair.size());
        for (var p : pair) assertTrue(mixed.stream().noneMatch(b -> b.overlaps(p)));
    }

    @Test void emptyCardShortCardAndOccupiedFluidSlot() {
        assertEquals(List.of(new Point(140, 49), new Point(140, 36)),
                RecipeButtonLayout.place(152, 67, List.of(), List.of(), false));
        var nativeButton = new Rect(154, 10, 12, 12);
        assertEquals(List.of(new Point(141, 10), new Point(128, 10)),
                RecipeButtonLayout.place(166, 28, List.of(nativeButton), List.of(), false));
        var slot = new Rect(140, 33, 18, 18);
        var buttons = List.of(new Rect(154, 49, 12, 12));
        var pair = RecipeButtonLayout.place(166, 67, buttons, List.of(slot), false);
        assertEquals(2, pair.size());
        for (var p : pair) {
            assertFalse(slot.overlaps(p));
            assertTrue(p.x() > 110 && p.x() + 12 <= 166 && p.y() >= 36 && p.y() + 12 <= 61);
        }
    }
}
