package com.gtnhrts.features.mining;

import com.gtnhrts.compat.VisualProspectingBridge.Observation;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinRoll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VeinPlacementResolverTest {
    private static VeinRoll attempt(int n, String name, int y) {
        var type = new VeinDef(name, name, 0, 255, 1, 2, 16,
                1, "", 0, 2, "", 0, 3, "", 0, 4, "", 0);
        return new VeinRoll(1, 1, n, 0L, 0L, type, y - 3, 0, 16, 0, 16, 0L);
    }

    @Test
    void unknownRemoteSiteKeepsFirstEstimateWithoutReadingWorld() {
        VeinRoll first = attempt(0, "high", 190);
        assertSame(first, VeinPlacementResolver.choose(8, i -> {
            assertEquals(0, i);
            return first;
        }, null, null, r -> fail("unloaded area")));
    }

    @Test
    void prospectingCanIdentifyLaterAttemptBeforeTerrainLoads() {
        var observed = new Observation("known", false);
        var match = VeinPlacementResolver.choose(8, i -> i == 3
                ? attempt(i, "known", 51) : attempt(i, "other", 140),
                observed, null, r -> fail("no terrain needed"));
        assertEquals(3, match.attempt);
        assertEquals(51, match.centerBlockY());
    }

    @Test
    void terrainMayChooseDifferentHeightButCannotOverrideKnownType() {
        VeinRoll[] rolls = { attempt(0, "high", 200), attempt(1, "wrong", 40), attempt(2, "high", 70) };
        var result = VeinPlacementResolver.choose(3, i -> rolls[i],
                new Observation("high", false), r -> r.centerBlockY() < 80, r -> false);
        assertSame(rolls[2], result);
    }

    @Test
    void terrainAllowsFullGtRetryBudgetAndRespectsConfiguredLimit() {
        var result = VeinPlacementResolver.choose(8, i -> attempt(i, "ore", 80),
                null, r -> r.attempt == 7, r -> true);
        assertEquals(7, result.attempt);
        assertNull(VeinPlacementResolver.choose(4, i -> {
            assertTrue(i < 4);
            return attempt(i, "ore", 80);
        }, null, r -> false, r -> true));
    }

    @Test
    void depletedAndIncompatibleSurveysAreNeverReplacedWithFirstGuess() {
        assertNull(VeinPlacementResolver.choose(8, i -> fail("depleted"),
                new Observation("coal", true), null, r -> false));
        assertNull(VeinPlacementResolver.choose(8, i -> attempt(i, "iron", 40),
                new Observation("coal", false), null, r -> false));
    }

    @Test
    void incompleteTerrainPreservesPredictionButConfirmedEmptyBandDoesNot() {
        VeinRoll first = attempt(0, "ore", 80);
        assertSame(first, VeinPlacementResolver.choose(1, i -> first, null, r -> false, r -> false));
        assertNull(VeinPlacementResolver.choose(1, i -> first, null, r -> false, r -> true));
    }
}
