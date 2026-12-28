package com.gtnhrts.ui.screen;

import com.gtnhrts.features.mining.ExplorationIndex.Filter;
import com.gtnhrts.features.mining.ExplorationIndex.Source;
import com.gtnhrts.features.mining.ExplorationPreferences;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ExplorationPageTest {
    @Test void globalSearchRoutesCoordinatesToExplorationAndKeepsWrenchesInTools() {
        var exploration = LiquidCommanderScreen.Route.ORESIM;
        var building = LiquidCommanderScreen.Route.WORLD;
        for (String term : List.of("坐标", "坐标寻路", "寻路", "導航", "Coordinates", "navigate", "扳手", "扳手连接", "wrench")) {
            var hits = List.of(LiquidCommanderScreen.Route.values()).stream().filter(r -> LiquidCommanderScreen.GlobalSearchPolicy
                    .matchesRoute(r.name(), r.label + " " + r.labelEn, term)).toList();
            assertEquals(List.of(term.contains("扳手") || term.equals("wrench") ? building : exploration), hits, term);
        }
    }

    @Test void coordinateInputAcceptsNegativeNumbersAndCommonSeparators() {
        var expected = new BlockPos3(-12, 64, -32);
        for (String value : List.of("-12, 64, -32", "-12，64，-32", " -12 64 -32 ")) {
            assertEquals(expected, LiquidCommanderPages.parsePos(value, null));
        }
        assertNull(LiquidCommanderPages.parsePos("-12, -32", null));
        assertNull(LiquidCommanderPages.parsePos("x, y, z", null));
    }

    @Test void closeAndReopenRestoresSearchAndResizeKeepsTheLatestEdit() {
        var saved = new ExplorationPreferences("structures", "copper", "oil", 28, "LootGames", "plains", 4096,
                new Filter(Set.of("LOOTGAMES_DUNGEON"), Source.OBSERVED), Filter.ALL);
        var page = new ExplorationPage();
        var ui = new LiquidWidgets();
        page.register(ui, saved);
        assertEquals(saved, page.snapshot("structures", "copper", "oil", 28));
        ui.registerInput("radar_structures", "", "", 48).value = "";
        page.register(ui, saved);
        var updated = page.snapshot("structures", "copper", "oil", 28);
        assertEquals("", updated.structures());
        assertEquals("plains", updated.biomes());
        var reopened = new ExplorationPage();
        reopened.register(new LiquidWidgets(), updated);
        assertEquals(updated, reopened.snapshot("structures", "copper", "oil", 28));
    }
}
