package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.glass.RtsBadges.Badge;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ForgeIconsTest {
    private static final Set<Integer> COLORS = Set.of(ForgePalette.TEXT, ForgePalette.GOLD_HOVER,
            ForgePalette.GOLD, ForgePalette.BRASS, ForgePalette.BRONZE, ForgePalette.RED,
            ForgePalette.RED_FILL, ForgePalette.SHADOW);

    @Test
    void masksAreBinaryAlphaPixelArtWithACompleteDarkOutline() {
        for (var icon : Icon.values()) {
            check(icon, ForgeGlyphs.regular(icon), 12);
            check(icon, ForgeGlyphs.compact(icon), 8);
            if (ForgeGlyphs.large(icon) != null) check(icon, ForgeGlyphs.large(icon), 16);
        }
    }

    private static void check(Icon icon, String mask, int size) {
        int[] pixels = ForgeGlyphs.pixels(mask, size);
        int fill = 0;
        for (int index = 0; index < pixels.length; index++) {
            int p = pixels[index];
            if (p == 0) continue;
            assertTrue(COLORS.contains(p), icon.name());
            assertEquals(255, p >>> 24, icon.name());
            if (p == ForgePalette.SHADOW) continue;
            fill++;
            assertTrue(index >= size && index < pixels.length - size, icon.name());
            assertTrue(index % size > 0 && index % size < size - 1, icon.name());
            assertNotEquals(0, pixels[index - 1], icon.name());
            assertNotEquals(0, pixels[index + 1], icon.name());
            assertNotEquals(0, pixels[index - size], icon.name());
            assertNotEquals(0, pixels[index + size], icon.name());
        }
        assertTrue(fill >= 4, icon.name());
        assertEquals(0, pixels[0], icon.name());
    }

    @Test
    void allThreeEntryPointsStayInsideTheAtlasAndRetainTransparentGutters() {
        var atlas = new ForgeIcons.Atlas();
        Set<ForgeIcons.Tile> used = new HashSet<>();
        for (int size : new int[] {8, 12, 16, 24, 32, 40, 48, 64}) {
            for (var icon : Icon.values()) used.add(atlas.select(icon, size));
            for (var pixel : PixelIcon.values()) used.add(atlas.select(pixel, size, size));
            for (var badge : Badge.values()) used.add(atlas.select(badge, size, size));
        }
        int side = ForgeIcons.SIDE;
        for (var tile : used) {
            assertTrue(tile.u0() > 0 && tile.v0() > 0 && tile.u1() < 1 && tile.v1() < 1);
            assertEquals(tile.width(), (tile.u1() - tile.u0()) * side);
            assertEquals(tile.height(), (tile.v1() - tile.v0()) * side);
            int visible = 0;
            for (int y = -1; y <= tile.height(); y++) {
                for (int x = -1; x <= tile.width(); x++) {
                    int p = atlas.argb[(tile.y() + y) * side + tile.x() + x];
                    if (x < 0 || y < 0 || x == tile.width() || y == tile.height()) assertEquals(0, p);
                    if (p != 0) {
                        assertEquals(255, p >>> 24);
                        assertTrue(COLORS.contains(p), tile::toString);
                        visible++;
                    }
                }
            }
            assertTrue(visible > 0, tile.toString());
        }
        assertEquals(16, atlas.select(Icon.HOME, 16).width());
        for (var badge : Badge.values()) {
            var image = atlas.select(badge, 96, 64);
            boolean tool = badge.name().startsWith("TOOL_");
            assertEquals(tool ? 26 : badge.nativeWidth, image.width(), badge.name());
            assertEquals(tool ? 26 : badge.nativeHeight, image.height(), badge.name());
            if (tool) {
                assertEquals(52, ForgeIcons.fitWidth(image, 60, 60), badge.name());
                assertEquals(26, ForgeIcons.fitWidth(image, 48, 48), badge.name());
            }
        }
        for (var icon : PixelIcon.values()) {
            var badge = RtsBadges.fromPixelIcon(icon);
            if (badge != null) assertEquals(atlas.select(badge, 96, 64), atlas.select(icon, 96, 64));
        }
    }

    @Test
    void categoryAndActionIconsKeepTheirOwnPixelArtWhenTheGuiScaleChanges() {
        var atlas = new ForgeIcons.Atlas();
        for (var icon : new Icon[]{Icon.ITEM, Icon.FLUID, Icon.CRAFT_TABLE, Icon.FURNACE,
                Icon.QUEUE_ADD, Icon.MINUS, Icon.CHECK, Icon.CLOSE, Icon.DOWNLOAD}) {
            var tile = atlas.select(icon, 16);
            assertEquals(16, tile.width(), icon.name());
            assertEquals(tile, atlas.select(icon, 32), icon.name());
            var expected = ForgeGlyphs.pixels(ForgeGlyphs.large(icon), 16);
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    assertEquals(expected[y * 16 + x],
                            atlas.argb[(tile.y() + y) * ForgeIcons.SIDE + tile.x() + x], icon.name());
                }
            }
        }
    }

    @Test
    void clickAndAltImportNeverShareTheSameGlyph() {
        assertEquals(Icon.QUEUE_ADD, ForgeIcons.action(PixelIcon.NEI_ORDER));
        assertEquals(Icon.CHECK, ForgeIcons.action(PixelIcon.NEI_SELECT));
        assertEquals(ForgeGlyphs.regular(Icon.PLUS), ForgeGlyphs.regular(Icon.QUEUE_ADD));
        assertEquals(ForgeGlyphs.compact(Icon.PLUS), ForgeGlyphs.compact(Icon.QUEUE_ADD));
        assertEquals(ForgeGlyphs.large(Icon.PLUS), ForgeGlyphs.large(Icon.QUEUE_ADD));
        for (int size : new int[]{8, 12, 16}) {
            Set<Integer> forms = new HashSet<>();
            for (var icon : new Icon[]{Icon.PLUS, Icon.EDIT, Icon.CHECK, Icon.DOWNLOAD}) {
                String mask = switch (size) {
                    case 8 -> ForgeGlyphs.compact(icon);
                    case 12 -> ForgeGlyphs.regular(icon);
                    default -> ForgeGlyphs.large(icon);
                };
                forms.add(Arrays.hashCode(ForgeGlyphs.pixels(mask, size)));
            }
            assertEquals(4, forms.size());
        }
    }

    @Test
    void scalingUsesIntegerPhysicalPixelsAcrossGuiSizes() {
        var atlas = new ForgeIcons.Atlas();
        for (int width : new int[]{640, 960, 1280, 1366, 1440, 1920, 2560, 3840}) {
            for (double setting = 1; setting <= 4; setting += .5) {
                double dpr = UiScaleFrame.pixelRatio(width, width * 9 / 16, setting);
                for (int logical : new int[]{8, 11, 14, 16, 18, 32}) {
                    int room = ForgeIcons.room(logical, dpr);
                    for (var icon : Icon.values()) {
                        var tile = atlas.select(icon, room);
                        int pixels = ForgeIcons.fitWidth(tile, room, room);
                        assertTrue(pixels > 0 && pixels <= room, icon.name());
                        if (tile.width() <= room) assertEquals(0, pixels % tile.width(), icon.name());
                    }
                }
            }
        }
        assertEquals(8, atlas.select(Icon.QUEUE_ADD, 11).width());
        assertEquals(12, atlas.select(Icon.QUEUE_ADD, 12).width());
        assertEquals(16, atlas.select(Icon.HOME, 16).width());
        assertEquals(12, atlas.select(Icon.HOME, 24).width());
        assertEquals(16, atlas.select(Icon.HOME, 32).width());
    }
}
