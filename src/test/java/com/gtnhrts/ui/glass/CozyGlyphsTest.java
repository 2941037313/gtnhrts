package com.gtnhrts.ui.glass;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.BitSet;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

class CozyGlyphsTest {
    private static final String DIGITS = "0123456789";
    private static final String UNITS = ".KMGTmBL×%";

    @Test
    void originalProvidersSupplyVisibleChineseLatinAndBodyDigits() {
        String sample = "指挥官库存储罐锭样板合成树队列数量"
                + "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz" + DIGITS + UNITS;
        for (char ch : sample.toCharArray()) {
            var cell = CozyGlyphs.cell(ch);
            assertNotNull(cell, "Missing CozyUI+ glyph " + ch);
            var image = new BufferedImage(40, 56, BufferedImage.TYPE_INT_ARGB);
            var graphics = image.createGraphics();
            try {
                cell.draw(graphics, 0, 0, 36, image.getHeight());
            } finally {
                graphics.dispose();
            }
            assertFalse(ink(image).isEmpty(), "Empty CozyUI+ glyph " + ch);
        }
    }

    @Test
    void quantitySheetContainsTenDifferentVisibleDigitsAndLeavesUnitsToTheBodyFont() {
        for (char unit : UNITS.toCharArray()) assertFalse(CozyGlyphs.hasSmallDigit(unit), "Unit " + unit);
        for (int size : new int[]{18, 26, 36}) {
            var shapes = new HashSet<BitSet>();
            for (char digit : DIGITS.toCharArray()) {
                assertTrue(CozyGlyphs.hasSmallDigit(digit), "Missing small digit " + digit);
                var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
                var graphics = image.createGraphics();
                try {
                    CozyGlyphs.drawDigit(graphics, digit, 0, 0, size, size);
                } finally {
                    graphics.dispose();
                }
                BitSet shape = ink(image);
                assertFalse(shape.isEmpty(), "Empty small digit " + digit);
                assertTrue(shapes.add(shape), "Duplicate small digit " + digit + " at " + size);
            }
        }
    }

    @Test
    void quantityAtlasChangesDigitsButKeepsTheSameUnitsAndLabelsAsTheBodyAtlas() {
        for (int size : new int[]{9, 13, 18}) {
            var body = RtsTrueTypeFont.regular(size);
            var counts = RtsTrueTypeFont.quantity(size);
            boolean differentDigits = false;
            for (char ch : (DIGITS + UNITS + "合成Craft").toCharArray()) {
                int normal = RtsTrueTypeFont.countOpaqueAtlasPixelsForTest(body, ch);
                int badge = RtsTrueTypeFont.countOpaqueAtlasPixelsForTest(counts, ch);
                String context = ch + " at " + size;
                assertTrue(normal > 0 && badge > 0, context);
                if (Character.isDigit(ch)) differentDigits |= normal != badge;
                else assertEquals(normal, badge, context);
            }
            assertTrue(differentDigits, "Quantity atlas used ordinary digits at " + size);
        }
    }

    private static BitSet ink(BufferedImage image) {
        var pixels = new BitSet();
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                // Ignore nearly transparent spacing markers in the bitmap providers.
                if ((image.getRGB(x, y) >>> 24) >= 32) pixels.set(y * image.getWidth() + x);
            }
        }
        return pixels;
    }
}
