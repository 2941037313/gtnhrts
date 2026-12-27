package com.gtnhrts.ui.glass;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LineIconsTest {
    @Test void everyLineIconHasAnInkAndTransparentBackgroundAtEachScale() {
        var sheet = LineIcons.prepared();
        var icons = RtsIcons.Icon.values();
        int top = 0;
        for (int size : new int[]{16, 24, 36, 48}) {
            for (var icon : icons) {
                int x = icon.ordinal() % 12 * size, y = top + icon.ordinal() / 12 * size;
                int pixels = 0;
                for (int i = 0; i < size; i++) {
                    for (int j = 0; j < size; j++) {
                        if ((sheet.getRGB(x + i, y + j) >>> 24) > 64) pixels++;
                    }
                }
                assertTrue(pixels >= size && pixels < size * size * .8, icon + " at " + size + ": " + pixels);
            }
            top += (icons.length + 11) / 12 * size;
        }
        assertEquals(sheet.getHeight(), top);
    }
}
