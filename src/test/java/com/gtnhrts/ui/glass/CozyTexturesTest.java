package com.gtnhrts.ui.glass;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.kit.theme.CozyColors;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.HashSet;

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
        var other = CozyTextures.Pixels.read(bytes(CozyTextures.WINDOW_DARK), prepared);
        assertNotSame(prepared, other);
        assertEquals(other.width() * other.height(), other.argb().length);
        int center = other.height() / 2 * other.width() + other.width() / 2;
        assertNotEquals(prepared.argb()[center], other.argb()[center]);
        assertThrows(IOException.class, () -> CozyTextures.Pixels.read(new byte[0], prepared));
    }

    @Test void everyRegionAndAnimationFitsTheOriginalTexture() throws IOException {
        var paths = new HashSet<String>();
        for (var sprite : CozyTextures.values()) {
            String path = sprite.resource.getResourcePath();
            assertTrue(path.startsWith("textures/cozy/skin/"), path);
            if (paths.add(path)) {
                var png = image(sprite);
                assertEquals(sprite.imageWidth, png.getWidth(), path);
                assertEquals(sprite.imageHeight, png.getHeight(), path);
            }
            assertTrue(sprite.x >= 0 && sprite.x + sprite.width <= sprite.imageWidth, path);
            assertTrue(sprite.y >= 0 && sprite.y + sprite.height * sprite.frames <= sprite.imageHeight, path);
            assertTrue(2 * sprite.side < sprite.width, path);
            assertTrue(sprite.top + sprite.bottom < sprite.height, path);
            for (int frame = 0; frame < sprite.frames; frame++) {
                assertEquals(sprite.x + .5, sprite.u(0) * sprite.imageWidth, .0001);
                assertEquals(sprite.x + sprite.width - .5, sprite.u(3) * sprite.imageWidth, .0001);
                assertEquals(sprite.y + frame * sprite.height + .5, sprite.v(0, frame) * sprite.imageHeight, .0001);
                assertEquals(sprite.y + (frame + 1) * sprite.height - .5, sprite.v(3, frame) * sprite.imageHeight, .0001);
                if (sprite.side == 0) continue;
                for (int edge = 0; edge < 3; edge++) {
                    assertTrue(sprite.u(edge) < sprite.u(edge + 1), path);
                    assertTrue(sprite.v(edge, frame) < sprite.v(edge + 1, frame), path);
                }
            }
        }
    }

    @Test void largePanelsKeepTheirCornersAndSmallWidgetsCannotOverlap() {
        for (var sprite : CozyTextures.values()) {
            assertEquals(.25, sprite.scale(152, 80, 1));
            assertEquals(.25, sprite.scale(890, 405, 1));
            for (double w : new double[]{.5, 4, 8, 18, 21.5, 264}) {
                for (double h : new double[]{1, 4.5, 14, 18, 32, 64.5}) {
                    double scale = sprite.scale(w, h, 1);
                    assertTrue(scale > 0 && scale <= .25);
                    assertTrue(2 * sprite.side * scale < w);
                    assertTrue((sprite.top + sprite.bottom) * scale < h);
                }
            }
        }
    }

    @Test void sliderUsesThePackFrameOrderAndNeverSamplesANeighbouringFrame() {
        var sprite = CozyTextures.HANDLE_ACTIVE;
        int[] timeline = { 0, 1, 2, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
                3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 2, 1 };
        for (int i = 0; i < timeline.length * 2; i++) {
            int frame = CozyTextures.handleFrame(i * 50L + 49);
            assertEquals(timeline[i % timeline.length], frame);
            assertTrue(sprite.v(0, frame) > frame / 4d);
            assertTrue(sprite.v(3, frame) < (frame + 1) / 4d);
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
