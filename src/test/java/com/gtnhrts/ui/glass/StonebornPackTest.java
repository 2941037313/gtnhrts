package com.gtnhrts.ui.glass;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.kit.theme.CozyColors;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import com.gtnhrts.ui.theme.RtsTheme;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StonebornPackTest {
    @Test void requiresNamedPackAndDescriptionBeforeReadingTheActiveResources() {
        String name = "STONEBORN - 1.7.10 - V2.1.1.zip";
        String description = "Tolkien-inspired Dwarven-Fantasy UI overhaul";
        assertTrue(StonebornPack.isCandidate(name, description + "§r"));
        assertTrue(StonebornPack.isCandidate("stoneborn", description));
        assertFalse(StonebornPack.isCandidate("Vanilla", description));
        assertFalse(StonebornPack.isCandidate(name, "Invalid pack.mcmeta"));
        assertFalse(StonebornPack.isCandidate(name, null));
    }

    @Test void unsupportedOrOverriddenSheetsCannotActivateTheUvs() throws IOException {
        for (var sheet : StonebornPack.Sheet.values()) {
            assertTrue(sheet.path.startsWith("textures/gui/"));
            assertNull(sheet.readVerified(new ByteArrayInputStream(new byte[sheet.bytes - 1])));
            assertNull(sheet.readVerified(new ByteArrayInputStream(new byte[sheet.bytes])));
            var longFile = new ByteArrayInputStream(new byte[sheet.bytes + 1024]);
            assertNull(sheet.readVerified(longFile));
            assertEquals(1023, longFile.available(), "read only one byte beyond the supported size");
        }
    }

    @Test void bothAtlasesFitAndSmallControlsKeepOrderedEdges() {
        for (var sprite : SkinSprite.values()) {
            for (var r : new SkinSprite.Region[]{sprite.external, sprite.local}) {
                int parts = r.parts();
                assertTrue(r.u(0) >= 0 && r.u(parts) <= 1, sprite.name());
                assertTrue(r.v(0) >= 0 && r.v(parts) <= 1, sprite.name());
                assertEquals(r.w(), (r.u(parts) - r.u(0)) * r.size(), .0001);
                assertEquals(r.h(), (r.v(parts) - r.v(0)) * r.size(), .0001);
                for (int edge = 0; edge < parts; edge++) {
                    assertTrue(r.u(edge) < r.u(edge + 1), sprite.name());
                    assertTrue(r.v(edge) < r.v(edge + 1), sprite.name());
                    for (double span : new double[]{.5, 1.25, 2, 4, 6, 9, 17.5, 23, 86, 395}) {
                        for (int cap : new int[]{r.side(), r.cap()}) {
                            assertTrue(r.at(edge, span, cap) <= r.at(edge + 1, span, cap), sprite.name());
                        }
                    }
                }
            }
        }
    }

    @Test void windowKeepsTheSameRivetWidthWhenStretched() {
        var r = SkinSprite.WINDOW.local;
        assertEquals(3, r.parts());
        for (int width : new int[]{120, 248, 486, 851}) {
            assertEquals(7, r.at(1, width, r.side()));
            assertEquals(width - 14, r.at(2, width, r.side()) - r.at(1, width, r.side()));
            assertEquals(7, width - r.at(2, width, r.side()));
        }
    }

    @Test void fractionalSlotEdgesCannotSampleTheBlueSelectorNextDoor() {
        var theme = RtsTheme.byId("trm-dark");
        int[] pixels = SkinSprite.atlas(theme.style, theme.base, Map.of());
        var r = SkinSprite.SLOT.local;
        int first = r.y() * r.size() + r.x();
        assertEquals(theme.base.accent, pixels[first - 1]);
        // 图集边界向两侧各偏 1/64 个纹素，模拟缩放后光栅化位置的舍入误差。
        for (double error : new double[]{-1d / 64, 0, 1d / 64}) {
            int left = (int) Math.floor(r.minU() * r.size() + error);
            int right = (int) Math.floor(r.maxU() * r.size() + error);
            assertEquals(r.x(), left);
            assertEquals(r.x() + r.w() - 1, right);
            assertEquals(r.y(), Math.floor(r.minV() * r.size() + error));
            assertEquals(r.y() + r.h() - 1, Math.floor(r.maxV() * r.size() + error));
            for (int row = r.y(); row < r.y() + r.h(); row++)
                assertNotEquals(theme.base.accent, pixels[row * r.size() + left]);
        }
    }

    @Test void offlineAtlasHasDarkOpaqueFacesAndTransparentSelectionCenter() {
        var iron = RtsTheme.byId("trm-dark");
        int[] pixels = SkinSprite.atlas(iron.style, iron.base, Map.of());
        assertEquals(SkinSprite.ATLAS_SIZE * SkinSprite.ATLAS_SIZE, pixels.length);
        for (var sprite : SkinSprite.values()) {
            if (sprite == SkinSprite.SELECTOR || sprite == SkinSprite.CHECK) continue;
            var r = sprite.local;
            for (int y = 0; y < r.h(); y++) {
                for (int x = 0; x < r.w(); x++) {
                    assertEquals(255, pixels[(r.y() + y) * r.size() + r.x() + x] >>> 24);
                }
            }
        }
        assertEquals(0, center(pixels, SkinSprite.SELECTOR));
        assertEquals(ForgePalette.BUTTON, center(pixels, SkinSprite.BUTTON));
        assertEquals(ForgePalette.BUTTON_HOVER, center(pixels, SkinSprite.BUTTON_ACTIVE));
        assertEquals(ForgePalette.INPUT, center(pixels, SkinSprite.FIELD));
        assertEquals(ForgePalette.SLOT, center(pixels, SkinSprite.SLOT));
        assertArrayEquals(pixels, SkinSprite.atlas(iron.style, iron.base, Map.of()));
    }

    private static int center(int[] atlas, SkinSprite sprite) {
        var r = sprite.local;
        return atlas[(r.y() + r.h() / 2) * r.size() + r.x() + r.w() / 2];
    }

    @Test void buttonInkChangesImmediatelyWithTheTextureSet() {
        String previous = RtsConfig.uiThemeId;
        try {
            RtsConfig.uiThemeId = "trm-dark";
            assertEquals(ForgePalette.BUTTON_INK, CommanderSkin.buttonInk(true));
            assertEquals(ForgePalette.DISABLED_TEXT, CommanderSkin.buttonInk(false));
            RtsConfig.uiThemeId = "trm-light";
            assertEquals(CozyColors.BUTTON_INK, CommanderSkin.buttonInk(true));
            assertEquals(CozyColors.DISABLED_TEXT, CommanderSkin.buttonInk(false));
            assertFalse(CommanderSkin.usesStoneborn());
            RtsConfig.uiThemeId = "trm-dark";
            assertEquals(ForgePalette.BUTTON_INK, CommanderSkin.buttonInk(true));
        } finally {
            RtsConfig.uiThemeId = previous;
        }
    }

    @Test void pendingAtlasCanBeDiscardedWhenThemeChangesDuringPrewarm() {
        var old = RtsConfig.uiThemeId;
        try {
            RtsConfig.uiThemeId = "trm-dark";
            SkinAtlas.prewarm();
            assertTrue(SkinAtlas.pending());
            RtsConfig.uiThemeId = "classic-dark";
            assertEquals(0, SkinAtlas.uploadPending());
            assertFalse(SkinAtlas.pending());
        } finally {
            RtsConfig.uiThemeId = old;
        }
    }
}
