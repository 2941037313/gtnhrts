package com.gtnhrts.features.mining;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import com.gtnhrts.compat.VisualProspectingBridge.Observation;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PredictedOre;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PlacementRule;
import com.gtnhrts.features.mining.math.LegacyVeinPool;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.math.PureXstr;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VeinPlacementResolverTest {
    @Test
    void compatiblePlacementReplaysBoundsAndBlockRngWithoutChangingOreSelection() {
        int x = -20, z = -5;
        long cell = GtnhOreSimMath.computeOreVeinSeed(29164L, 0, x, z);
        var pool = List.of(attempt(0, "iron", 80).vein, attempt(1, "gold", 44).vein);
        for (int i = 0; i < 8; i++) {
            var current = GtnhOreSimMath.rollVeinAttempt(cell, i, pool, 2, x, z);
            var compat = GtnhOreSimMath.xorPlacement(cell, i, x, z, current.vein);
            assertSame(current.vein, compat.vein);
            assertEquals(cell ^ current.vein.primaryId, compat.placementSeed);
            var rng = new PureXstr(compat.placementSeed);
            assertEquals(rng.nextInt(250), compat.veinMinY);
            assertEquals(x * 16 - rng.nextInt(16), compat.veinWestX);
            assertEquals(x * 16 + 16 + rng.nextInt(16), compat.veinEastX);
            assertEquals(z * 16 - rng.nextInt(16), compat.veinNorthZ);
            assertEquals(z * 16 + 16 + rng.nextInt(16), compat.veinSouthZ);
            assertEquals(rng.getSeed(), compat.generationSeed);
            assertEquals(current.generationSeed, GtnhOreSimMath.rollVeinAttempt(cell, i, pool, 2, x, z).generationSeed);
        }
    }

    @Test
    void onlyAnObservedHeightCanOverrideTheDimensionDefault() {
        int x = -20, z = -5;
        long cell = GtnhOreSimMath.computeOreVeinSeed(29164L, 0, x, z);
        var pool = List.of(attempt(0, "iron", 80).vein);
        var current = GtnhOreSimMath.rollVeinAttempt(cell, 0, pool, 1, x, z);
        var compat = GtnhOreSimMath.xorPlacement(cell, 0, x, z, current.vein);
        assertNotEquals(current.veinMinY, compat.veinMinY);
        for (var rule : List.of(PlacementRule.CURRENT, PlacementRule.LEGACY_XOR)) {
            var first = rule == PlacementRule.CURRENT ? current : compat;
            var other = rule == PlacementRule.CURRENT ? compat : current;
            var scan = new GtnhVeinObs(0, "Overworld", x, z, "iron", other.veinMinY - 1, other.veinMinY + 7, 50);
            var predicted = VeinPlacementResolver.choose(1, current, pool, 1, null, rule, null, null, null, r -> false);
            assertEquals(first.generationSeed, predicted.generationSeed);
            var known = VeinPlacementResolver.choose(1, current, pool, 1, null, rule, null, scan, null, r -> true);
            assertEquals(other.generationSeed, known.generationSeed);
            assertNull(VeinPlacementResolver.choose(1, current, pool, 1, null, rule,
                    new Observation("iron", true), scan, null, r -> false));
            assertNull(VeinPlacementResolver.choose(1, current, pool, 1, null, rule, null, null,
                    r -> r.generationSeed == other.generationSeed, r -> true));
        }
    }

    private static VeinRoll attempt(int n, String name, int y) {
        var type = new VeinDef(name, name, 0, 255, 1, 2, 16,
                1, "", 0, 2, "", 0, 3, "", 0, 4, "", 0);
        return new VeinRoll(0, 0, n, 0L, 0L, type, y - 3, 0, 16, 0, 16, 0L);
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

    @Test
    void onlyActualPlacementPositionsCanSatisfyTheTerrainProbe() {
        VeinRoll first = attempt(0, "test", 44);
        var deposits = new ArrayList<PredictedOre>();
        GtnhOreSimMath.simulateVeinInChunk(first, 0, 0, deposits);
        assertFalse(deposits.isEmpty());
        // 只在不参与这次生成的方块上有石头，不能误判成放矿成功。
        var positions = new HashSet<Long>();
        for (var ore : deposits) positions.add(ore.packPos());
        assertFalse(GtnhOreSimMath.anyOreInChunk(first, 0, 0,
                (x, y, z, role) -> !positions.contains(GtnhOreSimMath.packBlockPos(x, y, z))));
        int[] calls = {0};
        assertTrue(GtnhOreSimMath.anyOreInChunk(first, 0, 0, (x, y, z, role) -> {
            var expected = deposits.get(calls[0]++);
            assertEquals(expected.packPos(), GtnhOreSimMath.packBlockPos(x, y, z));
            assertEquals(expected.role, role);
            return calls[0] == 3;
        }));
        assertEquals(3, calls[0]);
    }

    @Test
    void aLateUnplaceableMatchCannotFallBackToTheWrongFirstType() {
        VeinRoll wrong = attempt(0, "wrong", 40);
        VeinRoll match = attempt(1, "known", 55);
        var observed = new Observation("known", false);
        var chosen = VeinPlacementResolver.choose(2, i -> i == 0 ? wrong : match, observed,
                r -> false, r -> {
                    assertSame(match, r);
                    return false;
                });
        assertSame(match, chosen);
    }
    @Test
    void realOreBandCorrectsAValidStoneLayerAndWrongSameOreHeight() {
        var scan = new GtnhVeinObs(0, "Overworld", 0, 0, "diamond", 9, 17, 38);
        VeinRoll[] rolls = { attempt(0, "salt", 60), attempt(1, "diamond", 43), attempt(2, "diamond", 13) };
        assertSame(rolls[2], VeinPlacementResolver.choose(3, i -> rolls[i],
                null, scan, r -> true, r -> true));
        assertSame(rolls[0], VeinPlacementResolver.choose(3, i -> rolls[i],
                new Observation("salt", false), scan, r -> true, r -> true));
        assertNull(VeinPlacementResolver.choose(3, i -> rolls[i],
                new Observation("diamond", true), scan, r -> true, r -> true));
    }

    @Test
    void lunarBauxiteMustCoverTheWholeScannedBand() {
        var scan = new GtnhVeinObs(28, "moon", 1, -2, "bauxite", 47, 55, 176);
        // 同一矿点连续抽到铝土矿，第三次的 54..62 只擦到矿带顶端，第四次才是 47..55。
        VeinRoll[] rolls = {attempt(0, "bauxite", 36), attempt(1, "bauxite", 65),
                attempt(2, "bauxite", 58), attempt(3, "bauxite", 51)};
        var observed = new Observation("bauxite", false);
        assertSame(rolls[3], VeinPlacementResolver.choose(4, i -> rolls[i], observed, scan, r -> true, r -> false));
        assertNull(VeinPlacementResolver.choose(3, i -> rolls[i], null, scan, r -> true, r -> false));
    }

    @Test
    void aPartiallyMinedBandCanStillFitAFullVein() {
        var scan = new GtnhVeinObs(29, "mars", 0, 0, "iron", 31, 34, 40);
        var roll = attempt(0, "iron", 32);
        assertSame(roll, VeinPlacementResolver.choose(1, i -> roll, null, scan, r -> true, r -> false));
    }

    @Test
    void replayLegacyGlobalDrawsAndRecoverNewOrTransitionalPocketsInAnOldMap() {
        var pool = List.of(
                new VeinDef("ore.mix.coal", "", 30, 80, 80, 2, 32, 31, "", 1, 2, "", 2, 3, "", 3, 4, "", 4),
                new VeinDef("ore.mix.iron", "", 10, 40, 120, 2, 24, 41, "", 1, 2, "", 2, 3, "", 3, 4, "", 4),
                new VeinDef("ore.mix.copper", "", 5, 60, 80, 2, 24, 51, "", 1, 2, "", 2, 3, "", 3, 4, "", 4));
        var legacy = new LegacyVeinPool(pool);
        long seed = GtnhOreSimMath.computeOreVeinSeed(24681012, 0, -14, -62);
        var first = GtnhOreSimMath.rollVeinAttempt(seed, 0, pool, 280, -14, -62);
        assertEquals("ore.mix.iron", first.vein.internalName);
        assertEquals(27, first.veinMinY);
        var old = VeinPlacementResolver.choose(1, first, pool, 280, legacy, PlacementRule.GT_284,
                null, null, null, r -> false);
        assertEquals("ore.mix.coal", old.vein.internalName);
        assertEquals(69, old.veinMinY);
        assertEquals(-227, old.veinWestX);
        assertEquals(-194, old.veinEastX);
        assertEquals(-997, old.veinNorthZ);
        assertEquals(-968, old.veinSouthZ);
        var currentScan = new GtnhVeinObs(0, "Overworld", -14, -62, "ore.mix.iron", 26, 34, 75);
        assertSame(first, VeinPlacementResolver.choose(1, first, pool, 280, legacy, PlacementRule.GT_284,
                null, currentScan, null, r -> false));
        var xorScan = new GtnhVeinObs(0, "Overworld", -14, -62, "ore.mix.iron", 11, 19, 75);
        assertEquals(12, VeinPlacementResolver.choose(1, first, pool, 280, legacy, PlacementRule.GT_284,
                null, xorScan, null, r -> false).veinMinY);
        var oldScan = new GtnhVeinObs(0, "Overworld", -14, -62, "ore.mix.coal", 68, 76, 75);
        assertEquals(old.placementSeed, VeinPlacementResolver.choose(1, first, pool, 280, legacy,
                PlacementRule.CURRENT, null, oldScan, null, r -> false).placementSeed);
        assertNull(VeinPlacementResolver.choose(1, first, pool, 280, legacy, PlacementRule.CURRENT,
                new Observation("ore.mix.coal", true), oldScan, null, r -> false));
        assertNull(VeinPlacementResolver.choose(1, first, pool, 280, legacy, PlacementRule.CURRENT,
                null, oldScan, r -> false, r -> true));
    }
}
