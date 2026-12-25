package com.gtnhrts.ui.screen;

import com.gtnhrts.features.mining.ExplorationIndex.Filter;
import com.gtnhrts.features.mining.ExplorationIndex.Source;
import com.gtnhrts.features.mining.ExplorationPreferences;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExplorationPageTest {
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
