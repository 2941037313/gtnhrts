package com.gtnhrts.features.mining;

import com.gtnhrts.features.mining.ExplorationIndex.Filter;
import com.gtnhrts.features.mining.ExplorationIndex.Source;
import com.gtnhrts.features.mining.seedcracker.LootGame;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExplorationPreferencesTest {
    @Test void surfacePoolsAndUndergroundOilAreSeparateSavedPages() {
        var prefs = new Properties();
        var selection = new ExplorationPreferences(ExplorationPreferences.SURFACE_OIL, "", "light oil",
                32, "", "", 2048, Filter.ALL, Filter.ALL);
        selection.store(prefs);
        assertEquals(selection, ExplorationPreferences.read(prefs));
        assertNotEquals("oil", selection.tab());
    }

    @Test void coordinateTabReopensWithoutChangingTheVeinOrOilSearch() {
        Properties properties = new Properties();
        var saved = new ExplorationPreferences("coordinates", "铁", "石油", 24, "", "", 2048, Filter.ALL, Filter.ALL);
        saved.store(properties);
        assertEquals(saved, ExplorationPreferences.read(properties));
        assertEquals(java.util.List.of("veins", "oil", "coordinates"), ExplorationPreferences.TABS.subList(0, 3));
    }

    @Test void restoresIndependentSearchesMultiSelectAndRadiusAfterPropertiesReload() throws Exception {
        var saved = new ExplorationPreferences("structures", "铁", "oil", 48, "LootGames", "#12", 8192,
                new Filter(Set.of(LootGame.SUDOKU.filterKey(), ExplorationIndex.SPAWNER), Source.OBSERVED),
                new Filter(Set.of(), Source.PREDICTED));
        Properties p = new Properties();
        saved.store(p);
        var bytes = new ByteArrayOutputStream();
        p.store(bytes, "test");
        var restored = new Properties();
        restored.load(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals(saved, ExplorationPreferences.read(restored));
        ExplorationPreferences.DEFAULT.store(restored);
        assertEquals(ExplorationPreferences.DEFAULT, ExplorationPreferences.read(restored));
    }

    @Test void unknownTypesDoNotHideEverythingAndOldConfigsKeepOriginalDefaults() {
        Properties p = new Properties();
        assertEquals(ExplorationPreferences.DEFAULT, ExplorationPreferences.read(p));
        p.setProperty("search.types", "obsolete,NotAMob");
        p.setProperty("search.biomeSource", "MANUAL");
        p.setProperty("search.structureSource", "bad");
        p.setProperty("search.tab", "missing");
        p.setProperty("search.radius", "NOT_A_NUMBER");
        p.setProperty("search.chunks", "98000");
        assertEquals(ExplorationPreferences.DEFAULT, ExplorationPreferences.read(p));
    }
}
