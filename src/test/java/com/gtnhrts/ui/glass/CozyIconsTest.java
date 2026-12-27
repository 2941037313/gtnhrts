package com.gtnhrts.ui.glass;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.ui.glass.CozyIcons.sprite;
import static com.gtnhrts.ui.glass.RtsIcons.Icon;
import static com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon;
import static org.junit.jupiter.api.Assertions.*;

class CozyIconsTest {
    private static Map<Enum<?>, CozyIcons.Sprite> all() {
        var result = new LinkedHashMap<Enum<?>, CozyIcons.Sprite>();
        for (var icon : Icon.values()) result.put(icon, sprite(icon));
        for (var icon : PixelIcon.values()) result.put(icon, sprite(icon));
        for (var badge : RtsBadges.Badge.values()) result.put(badge, sprite(badge));
        return result;
    }

    @Test
    void everyFunctionPixelAndBadgeHasVisiblePixelsInsideItsOwnTexturePage() throws IOException {
        Map<String, BufferedImage> images = new HashMap<>();
        var mapped = all();
        assertEquals(Icon.values().length + PixelIcon.values().length + RtsBadges.Badge.values().length, mapped.size());
        for (var entry : mapped.entrySet()) {
            String key = entry.getKey().getClass().getSimpleName() + "." + entry.getKey();
            var region = entry.getValue();
            assertNotNull(region, key);
            var page = region.page();
            String path = "/assets/gtnhrts/" + CozyIcons.ROOT + page.file();
            if (!images.containsKey(path)) {
                try (var stream = CozyIconsTest.class.getResourceAsStream(path)) {
                    assertNotNull(stream, path);
                    images.put(path, ImageIO.read(stream));
                }
            }
            var source = images.get(path);
            assertNotNull(source, path);
            assertEquals(source.getWidth(), page.width(), key);
            assertEquals(source.getHeight(), page.height(), key);
            assertTrue(page.pageWidth() <= 1024 && page.pageHeight() <= 1024, key);
            assertTrue(page.left() >= 0 && page.left() + page.pageWidth() <= page.width(), key);
            assertTrue(page.top() >= 0 && page.top() + page.pageHeight() <= page.height(), key);
            assertTrue(0 < region.left() && region.left() < region.right() && region.right() < 1, key);
            assertTrue(0 < region.top() && region.top() < region.bottom() && region.bottom() < 1, key);
            assertEquals(region.x(), page.left() + (int) (region.left() * page.pageWidth()), key);
            assertEquals(region.y(), page.top() + (int) (region.top() * page.pageHeight()), key);
            assertEquals(region.x() + region.width() - 1,
                    page.left() + (int) (region.right() * page.pageWidth()), key);
            assertEquals(region.y() + region.height() - 1,
                    page.top() + (int) (region.bottom() * page.pageHeight()), key);

            int visible = 0, transparent = 0;
            for (int y = region.y(); y < region.y() + region.height(); y++) {
                for (int x = region.x(); x < region.x() + region.width(); x++) {
                    int alpha = source.getRGB(x, y) >>> 24;
                    if (alpha >= 128) visible++;
                    if (alpha < 24) transparent++;
                }
            }
            assertTrue(visible > region.width() * region.height() / 20, key + " is empty");
            assertTrue(transparent > 0, key + " lacks transparent edges");
        }
        assertEquals(33, images.size());
    }

    @Test
    void everyAtlasAndGlyphPageOnlyUploadsItsReferencedBounds() {
        var icons = all().values().stream().distinct().toList();
        var pages = icons.stream().map(CozyIcons.Sprite::page).distinct().toList();
        assertEquals(3, pages.stream().filter(page -> page.width() == 1024).count());
        for (var page : pages) {
            var regions = icons.stream().filter(icon -> icon.page().equals(page)).toList();
            if (page.height() == 7680) assertTrue(page.pageHeight() <= 20 * 48, page.file());
            assertEquals(page.left(), regions.stream().mapToInt(CozyIcons.Sprite::x).min().orElseThrow());
            assertEquals(page.top(), regions.stream().mapToInt(CozyIcons.Sprite::y).min().orElseThrow());
            assertEquals(page.left() + page.pageWidth(),
                    regions.stream().mapToInt(icon -> icon.x() + icon.width()).max().orElseThrow());
            assertEquals(page.top() + page.pageHeight(),
                    regions.stream().mapToInt(icon -> icon.y() + icon.height()).max().orElseThrow());
        }
    }

    @Test
    void actionsKeepTheirJeiMeaningsAndTheFourEmptyStatesAreDistinct() {
        assertTrue(sprite(PixelIcon.NEI_ORDER).page().file().endsWith("/recipe_transfer.png"));
        assertTrue(sprite(PixelIcon.NEI_SELECT).page().file().endsWith("/bookmark_button_enabled.png"));
        assertTrue(sprite(Icon.CRAFTING).page().file().endsWith("/craftable_first.png"));
        assertEquals(sprite(Icon.QUEUE_ADD), sprite(PixelIcon.NEI_ORDER));
        assertEquals(sprite(Icon.HOME), sprite(PixelIcon.NAV_HOME));
        assertFalse(sprite(Icon.HOME).tint());
        assertTrue(sprite(Icon.SEARCH).tint());
        for (var icon : Set.of(Icon.MACHINE, Icon.LINES, Icon.TRASH))
            assertTrue(sprite(icon).tint(), icon.name());
        for (var icon : Set.of(Icon.REFRESH, Icon.KEYBOARD, Icon.ITEM))
            assertFalse(sprite(icon).tint(), icon.name());
        assertEquals(sprite(Icon.SETTINGS), sprite(RtsBadges.Badge.SETTINGS_HEADER));
        assertEquals(4, Set.of(sprite(Icon.CHEVRON_UP), sprite(Icon.CHEVRON_DOWN),
                sprite(Icon.CHEVRON_LEFT), sprite(Icon.CHEVRON_RIGHT)).size());
        assertEquals(4, Set.of(sprite(PixelIcon.EMPTY_QUEUE), sprite(PixelIcon.EMPTY_PATTERNS),
                sprite(PixelIcon.EMPTY_SEARCH), sprite(PixelIcon.EMPTY_LINES)).size());
        for (var icon : PixelIcon.values()) {
            var badge = RtsBadges.fromPixelIcon(icon);
            if (badge != null) assertEquals(sprite(icon), sprite(badge), icon.name());
        }
    }

    @Test
    void cpuPrewarmDecodesEachReferencedPageOnceAndReloadDiscardsTheOldSet() {
        long pages = all().values().stream().map(CozyIcons.Sprite::page).distinct().count();
        CozyIcons.clear();
        try {
            assertEquals(pages, CozyIcons.prewarm());
            assertTrue(CozyIcons.hasPending());
            assertEquals(0, CozyIcons.prewarm());
            CozyIcons.clear();
            assertFalse(CozyIcons.hasPending());
            assertEquals(pages, CozyIcons.prewarm());
        } finally {
            CozyIcons.clear();
        }
    }
}
