package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.core.geometry.UiRect;
import com.gtnhrts.ui.kit.canvas.UiCanvas2D;
import com.gtnhrts.ui.kit.canvas.UiChromeRenderer;
import com.gtnhrts.ui.kit.theme.UiColor;
import com.gtnhrts.ui.theme.RtsTheme;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class NameplateThemeAndIconsTest {
    private static final Set<Integer> ALLOWED_BADGE_COLORS = new HashSet<>(Arrays.asList(
            0x00000000,
            0xFF161B24, 0xFF2A3240, 0xFF46536A, 0xFF6E7E96, 0xFFA9B6C8, 0xFFE6ECF3,
            0xFF0B4E8A, 0xFF2F86D6, 0xFF7CC6FF,
            0xFFC2601A, 0xFFFFB240,
            0xFF1E7A45, 0xFF3FD08B,
            0xFFB8432F, 0xFF7A4FC2
    ));

    @Test void themeJsonTokensLoadForBothDarkAndLight() {
        RtsTheme.NameplateTokens.invalidateCache();
        RtsTheme.NameplateTokens dark = RtsTheme.NameplateTokens.forTheme(true);
        RtsTheme.NameplateTokens light = RtsTheme.NameplateTokens.forTheme(false);

        assertTrue(dark.chamfer);
        assertEquals(0xFF0C0F14, dark.frameOuter);
        assertEquals(0x12FFFFFF, dark.bevelLight);
        assertEquals(0x59000000, dark.bevelDark);
        assertEquals(0xFF1E232C, dark.plate);
        assertEquals(0xFF262D38, dark.plateRaised);
        assertEquals(0xFF12161C, dark.well);
        assertEquals(0xFF3A4454, dark.rivet);
        assertEquals(0xFFFFB240, dark.hazardA);
        assertEquals(0xFF171B22, dark.hazardB);
        assertEquals(0x08FFFFFF, dark.gridDot);

        assertTrue(light.chamfer);
        assertEquals(0xFFB7C0CA, light.frameOuter);
        assertEquals(0xFFFFFFFF, light.bevelLight);
        assertEquals(0x1A000000, light.bevelDark);
        assertEquals(0xFFEEF1F4, light.plate);
        assertEquals(0xFFFFFFFF, light.plateRaised);
        assertEquals(0xFFE3E8ED, light.well);
        assertEquals(0xFFAEB8C3, light.rivet);
        assertEquals(0xFF9A6200, light.hazardA);
        assertEquals(0xFFF4F6F8, light.hazardB);
        assertEquals(0x00000000, light.gridDot);
    }

    @Test void gtTierColorReadsLiveGregTechConstantsAndReturnsZeroForUnknown() {
        assertEquals(0, RtsTheme.gtTierColor(-1));
        assertEquals(0, RtsTheme.gtTierColor(99));
        // LV..ZPM are defined in GTValues.TIER_COLORS
        int lv = RtsTheme.gtTierColor(1);
        int mv = RtsTheme.gtTierColor(2);
        int hv = RtsTheme.gtTierColor(3);
        assertNotEquals(0, lv);
        assertNotEquals(0, mv);
        assertNotEquals(0, hv);
        assertNotEquals(lv, mv);
    }

    @Test void allLinearIconsAndDualLayersRasterizeCleanly() {
        for (RtsIcons.Icon icon : RtsIcons.Icon.values()) {
            BufferedImage merged = RtsIcons.rasterizeProcedural(icon);
            assertEquals(64, merged.getWidth(), icon.name());
            assertEquals(64, merged.getHeight(), icon.name());
            assertTrue(hasOpaquePixel(merged), "Blank icon: " + icon.name());
            assertTrue(hasTransparentPixel(merged), "No transparency: " + icon.name());
            if (RtsIcons.hasAccentLayer(icon)) {
                assertTrue(hasOpaquePixel(RtsIcons.rasterizeLayer(icon, true, false)), "Blank base: " + icon.name());
                assertTrue(hasOpaquePixel(RtsIcons.rasterizeLayer(icon, false, true)), "Blank accent: " + icon.name());
            }
        }
    }

    @Test void allPixelBadgesObeyDimensionsAndStrict16ColorPalette() throws Exception {
        for (RtsBadges.Badge badge : RtsBadges.Badge.values()) {
            String path = "/" + badge.assetPath();
            try (InputStream in = NameplateThemeAndIconsTest.class.getResourceAsStream(path)) {
                assertNotNull(in, "Missing badge PNG: " + path);
                BufferedImage img = ImageIO.read(in);
                assertNotNull(img, path);
                assertEquals(badge.nativeWidth, img.getWidth(), badge.fileName);
                assertEquals(badge.nativeHeight, img.getHeight(), badge.fileName);
                boolean hasTransparent = false;
                boolean hasOpaque = false;
                for (int y = 0; y < img.getHeight(); y++) {
                    for (int x = 0; x < img.getWidth(); x++) {
                        int argb = img.getRGB(x, y);
                        int a = (argb >>> 24) & 0xFF;
                        if (a == 0) {
                            hasTransparent = true;
                        } else {
                            hasOpaque = true;
                            assertTrue(ALLOWED_BADGE_COLORS.contains(argb),
                                    String.format("Color 0x%08X in %s not in 16-color palette", argb, badge.fileName));
                        }
                    }
                }
                assertTrue(hasTransparent, badge.fileName + " must have transparent background");
                assertTrue(hasOpaque, badge.fileName + " must not be empty");
            }
        }
    }

    @Test void uiChromeRendererChamferPrimitivesDrawWithoutErrors() {
        AtomicInteger fills = new AtomicInteger();
        UiCanvas2D canvas = new UiCanvas2D() {
            @Override public void fill(UiRect rect, UiColor color) { fills.incrementAndGet(); }
            @Override public void text(String text, double x, double topY, UiColor color) {}
            @Override public void pushClip(UiRect clip) {}
            @Override public void popClip() {}
            @Override public void pushTransform() {}
            @Override public void popTransform() {}
            @Override public void translate(double x, double y) {}
            @Override public void scale(double x, double y) {}
        };
        UiColor c1 = new UiColor(0xFF1E232C);
        UiColor c2 = new UiColor(0xFF0C0F14);
        UiColor c3 = new UiColor(0x12FFFFFF);
        UiColor c4 = new UiColor(0x59000000);
        UiChromeRenderer.chamferFill(canvas, 0, 0, 80, 40, 4, UiChromeRenderer.CORNERS_DIAG, c1);
        UiChromeRenderer.chamferFrame(canvas, 0, 0, 80, 40, 4, UiChromeRenderer.CORNERS_DIAG, c2, c3, c4, true);
        UiChromeRenderer.cornerBrackets(canvas, 0, 0, 80, 40, 5, 1, 4, UiChromeRenderer.CORNERS_DIAG, c1);
        UiChromeRenderer.hazardStrip(canvas, 0, 0, 80, 3, c1, c2);
        for (UiChromeRenderer.LedState st : UiChromeRenderer.LedState.values()) {
            UiChromeRenderer.led(canvas, 4, 4, 4, st, c2, c1);
        }
        assertTrue(fills.get() > 20);
    }

    private static boolean hasOpaquePixel(BufferedImage img) {
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                if (((img.getRGB(x, y) >>> 24) & 0xFF) > 128) return true;
            }
        }
        return false;
    }

    private static boolean hasTransparentPixel(BufferedImage img) {
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                if (((img.getRGB(x, y) >>> 24) & 0xFF) == 0) return true;
            }
        }
        return false;
    }
}
