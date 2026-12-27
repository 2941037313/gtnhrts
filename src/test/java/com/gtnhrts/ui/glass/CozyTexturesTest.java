package com.gtnhrts.ui.glass;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.kit.theme.CozyColors;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CozyTexturesTest {
    private static BufferedImage image(CozyTextures sprite) throws IOException {
        String path = "/assets/gtnhrts/" + sprite.resource.getResourcePath();
        try (var input = CozyTexturesTest.class.getResourceAsStream(path)) {
            assertNotNull(input, path);
            var image = ImageIO.read(input);
            assertNotNull(image, path);
            return image;
        }
    }

    private static byte[] bytes(CozyTextures sprite) throws IOException {
        try (var input = CozyTexturesTest.class.getResourceAsStream("/assets/gtnhrts/" + sprite.resource.getResourcePath())) {
            assertNotNull(input);
            return input.readAllBytes();
        }
    }

    @Test void prewarmOnlyReusesTheBytesOfTheCurrentResource() throws IOException {
        var prepared = CozyTextures.Pixels.read(bytes(CozyTextures.WINDOW), null);
        assertSame(prepared, CozyTextures.Pixels.read(bytes(CozyTextures.WINDOW), prepared));
        var other = CozyTextures.Pixels.read(bytes(CozyTextures.BUTTON), prepared);
        assertNotSame(prepared, other);
        assertEquals(other.width() * other.height(), other.argb().length);
        int center = other.height() / 2 * other.width() + other.width() / 2;
        assertNotEquals(prepared.width(), other.width());
        assertNotEquals(0, other.argb()[center] >>> 24);
        assertThrows(IOException.class, () -> CozyTextures.Pixels.read(new byte[0], prepared));
    }

    @Test void onlyValidSourceRectanglesSupplyTheCommonControlFaces() throws IOException {
        Map<ResourceLocation, CozyTextures.Pixels> images = new HashMap<>();
        for (var tile : CozyTextures.values()) {
            var image = CozyTextures.Pixels.read(bytes(tile), null);
            images.put(tile.resource, image);
            assertEquals(tile.imageWidth, image.width());
            assertEquals(tile.imageHeight, image.height());
            assertTrue(tile.x >= 0 && tile.x + tile.width <= image.width());
            assertTrue(tile.y >= 0 && tile.y + tile.height <= image.height());
            assertTrue(2 * tile.side < tile.width);
            assertTrue(tile.top + tile.bottom < tile.height);
        }
        var surfaces = CozyTextures.materials(images);
        var theme = RtsTheme.byId("trm-light");
        var actual = SkinSprite.atlas(theme.style, theme.base, surfaces);
        var base = SkinSprite.atlas(theme.style, theme.base, Map.of());
        for (var sprite : SkinSprite.values()) {
            assertEquals(sprite.cozy != null, surfaces.containsKey(sprite), sprite.name());
            var tile = sprite.local;
            for (int y = 0; y < tile.h(); y++) {
                for (int x = 0; x < tile.w(); x++) {
                    int at = (tile.y() + y) * tile.size() + tile.x() + x;
                    if (sprite.cozy == null || x < 2 || y < 2 || x >= tile.w() - 2 || y >= tile.h() - 2) {
                        assertEquals(base[at], actual[at], sprite.name());
                    }
                }
            }
        }
        var button = SkinSprite.BUTTON.local;
        int at = (button.y() + 16) * button.size() + button.x() + 16;
        assertNotEquals(base[at], actual[at]);
        images.put(CozyTextures.BUTTON.resource, images.get(CozyTextures.SLOT.resource));
        images.remove(CozyTextures.HIGHLIGHT.resource);
        var fallback = CozyTextures.materials(images);
        assertFalse(fallback.containsKey(SkinSprite.BUTTON));
        assertFalse(fallback.containsKey(SkinSprite.BUTTON_ACTIVE));
        assertTrue(fallback.containsKey(SkinSprite.SLOT));
        assertEquals(base[at], SkinSprite.atlas(theme.style, theme.base, fallback)[at]);
    }

    @Test void allPresetsKeepTheSameSilhouettesAndSelectionCorners() {
        var classic = RtsTheme.byId("classic-dark");
        var reference = SkinSprite.atlas(classic.style, classic.base, Map.of());
        for (var theme : RtsTheme.all()) {
            var atlas = SkinSprite.atlas(theme.style, theme.base, Map.of());
            assertEquals(reference.length, atlas.length);
            for (int i = 0; i < atlas.length; i++) {
                assertEquals(reference[i] >>> 24, atlas[i] >>> 24, theme.id);
            }
            var selector = SkinSprite.SELECTOR.local;
            int first = selector.y() * selector.size() + selector.x();
            assertEquals(theme.base.accent, atlas[first]);
            assertEquals(0, atlas[first + 8]);
            var active = SkinSprite.TAB_ACTIVE.local;
            int rivet = (active.y() + 3) * active.size() + active.x() + 3;
            assertEquals(theme.base.accentHover, atlas[rivet]);
        }
    }

    @Test void labelContrastUsesTheActualCozyButtonFaces() throws IOException {
        String previous = RtsConfig.uiThemeId;
        try {
            RtsConfig.uiThemeId = "trm-light";
            checkButtonInk();
        } finally {
            RtsConfig.uiThemeId = previous;
        }
    }

    private static void checkButtonInk() throws IOException {
        for (var sprite : new CozyTextures[]{CozyTextures.BUTTON, CozyTextures.HIGHLIGHT, CozyTextures.DISABLED}) {
            BufferedImage png = image(sprite);
            int ink = CommanderSkin.buttonInk(sprite != CozyTextures.DISABLED);
            for (int row = 20; row <= 50; row++) {
                int face = png.getRGB(png.getWidth() / 2, row);
                double a = luminance(ink), b = luminance(face);
                double contrast = (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
                assertTrue(contrast >= 4.5, sprite + " contrast " + contrast);
            }
        }
        assertEquals(CozyColors.BUTTON_INK, CommanderSkin.buttonInk(true));
        assertEquals(CozyColors.DISABLED_TEXT, CommanderSkin.buttonInk(false));
    }

    private static double luminance(int color) {
        return .2126 * channel(color >> 16) + .7152 * channel(color >> 8) + .0722 * channel(color);
    }

    private static double channel(int n) {
        double v = (n & 255) / 255d;
        return v <= .04045 ? v / 12.92 : Math.pow((v + .055) / 1.055, 2.4);
    }
}
