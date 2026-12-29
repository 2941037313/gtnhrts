package com.gtnhrts.features.mining.seedcracker;

import org.junit.jupiter.api.Test;

import static com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType.*;
import static org.junit.jupiter.api.Assertions.*;

class DimensionStructuresTest {
    @Test void resourceWorldAcceptsSurfaceStructuresButDoesNotInventModGrids() {
        var rules = new DimensionStructures(VillageSurvey.surface(99, "Overworld"), 0, false, 707);
        for (var type : values()) {
            assertEquals(type != LOOTGAMES_DUNGEON && type != AE2_METEORITE, rules.predicts(type), type.name());
        }
    }

    @Test void planetaryGridsRequireTheirOwnGenerationSettings() {
        var rules = new DimensionStructures(false, 0, true, 707);
        assertTrue(rules.predicts(AE2_METEORITE));
        assertFalse(rules.predicts(VILLAGE));
        assertFalse(rules.predicts(GTNH_IGLOO));
        assertFalse(rules.predicts(LOOTGAMES_DUNGEON));
        assertTrue(new DimensionStructures(false, 15, false, 707).predicts(LOOTGAMES_DUNGEON));
        assertFalse(new DimensionStructures(false, 0, false, 707).hasPredictions());
    }

    @Test void ae2DimensionOverridesAreExactAndDefaultDistanceIsIndependentOfOrder() {
        String[] whitelist = {"0, DEFAULT", " 29, GalacticraftMars:tile.mars:9"};
        assertTrue(DimensionStructures.listed(29, whitelist));
        assertFalse(DimensionStructures.listed(2, whitelist));
        assertFalse(DimensionStructures.listed(99, whitelist));
        String[] config = {"0=707", "bad", "29=380", "-5=480"};
        assertEquals(380, DimensionStructures.distanceFor(29, config));
        assertEquals(480, DimensionStructures.distanceFor(-5, config));
        assertEquals(707, DimensionStructures.distanceFor(99, config));
        assertEquals(380, DimensionStructures.distanceFor(29, new String[]{"29=380", "0=707"}));
    }
}
