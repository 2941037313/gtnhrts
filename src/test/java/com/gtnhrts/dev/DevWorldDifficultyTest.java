package com.gtnhrts.dev;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.gtnhrts.dev.DevWorldDifficulty.applies;
import static org.junit.jupiter.api.Assertions.*;

class DevWorldDifficultyTest {
    @Test void testSavesAreRecognizedOnFirstLaunchAndWhenReopenedWithoutATrigger() {
        for (String folder : List.of("gtnhrts-e2e-world", "GTNH-RTS-DrawerWall", "gtnhrts-ui-1798238108933",
                "gtnhrts-e2e-ckpt-014", "gtnhrts-e2e-ckpt-1048")) {
            assertTrue(applies(folder, false, false, folder, false));
            assertTrue(applies(folder, false, true, null, false));
            assertTrue(applies(folder, true, false, null, false));
            assertFalse(applies(folder, false, false, null, false));
            assertTrue(applies(folder, false, false, null, true));
        }
        assertTrue(applies("Renamed test world", true, false, null, false));
    }

    @Test void ordinaryWorldsNeverInheritAnotherSavesDifficulty() {
        for (String folder : List.of("Survival", "GTNH", "gtnhrts-ui-123", "gtnhrts-ui-testing",
                "GTNH-RTS-DrawerWall2", "gtnhrts-e2e-world-copy", "gtnhrts-e2e-ckpt-blah")) {
            assertFalse(applies(folder, false, true, null, false));
            assertFalse(applies(folder, false, false, null, true));
            assertFalse(applies(folder, false, true, folder, false));
            assertFalse(applies(folder, false, false, "gtnhrts-e2e-world", false));
        }
        assertFalse(applies(null, false, true, null, false));
    }
}
