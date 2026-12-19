package com.gtnhrts.features.mining.seedcracker;

import org.junit.jupiter.api.Test;

import static com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType.*;
import static com.gtnhrts.features.mining.seedcracker.VillageSurvey.Part.*;
import static org.junit.jupiter.api.Assertions.*;

class VillageSurveyTest {
    @Test
    void resourceSurfaceUsesVillageSurveyWithoutTreatingPlanetsAsOverworld() {
        assertTrue(VillageSurvey.surface(99, "Overworld"));
        assertTrue(VillageSurvey.surface(0, "custom"));
        assertFalse(VillageSurvey.surface(99, "Mars"));
        assertFalse(VillageSurvey.surface(-1, "Nether"));
    }

    @Test
    void wellAndVillageNamesUseDifferentGridsInTheSameRegion() {
        int[] grid = {1, 50, 20};
        var well = VillageSurvey.start(107, 106, grid, true);
        var modern = VillageSurvey.start(107, 106, grid, false);
        assertEquals(VILLAGE, well.type);
        assertEquals(GTNH_VILLAGE, modern.type);
        assertEquals(11, well.offsetX);
        assertEquals(7, modern.offsetX);
        assertFalse(VillageSurvey.start(32, 32, grid, false).isValidRegionOffset());
        assertTrue(VillageSurvey.start(32, 32, grid, true).isValidRegionOffset());
    }

    @Test
    void deepVillageWellUnderTreesIsRecognizedButIrrigationWaterIsNot() {
        VillageSurvey.Column well = (x, y, z) -> {
            boolean inside = x >= 4 && x <= 5 && z >= 4 && z <= 5;
            if (y >= 61 && y <= 71) return inside ? WATER : MASONRY;
            if (y == 75) return MASONRY;
            return OTHER;
        };
        assertEquals(71, VillageSurvey.classicWellY(well, 95));
        assertEquals(-1, VillageSurvey.classicWellY((x, y, z) -> y == 71 ? WATER : OTHER, 95));
        assertEquals(-1, VillageSurvey.classicWellY((x, y, z) -> y == 75 ? OTHER : well.at(x, y, z), 95));
        assertEquals(-1, VillageSurvey.classicWellY((x, y, z) -> y < 69 ? OTHER : well.at(x, y, z), 95));
    }
}
