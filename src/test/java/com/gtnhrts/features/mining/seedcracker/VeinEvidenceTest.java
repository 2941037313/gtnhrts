package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PlacementRule;
import com.gtnhrts.features.mining.math.PureXstr;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCrackerMath.VeinCheck;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VeinEvidenceTest {
    private static GtnhVeinObs ore(int dim, int x, int y, int amount) {
        return new GtnhVeinObs(dim, "Overworld", x, 1, "iron", 12, y, amount);
    }

    @Test
    void ignoresDuplicatesOtherDimensionsAndContaminatedLayers() {
        var def = new VeinDef("iron", "", 10, 19, 1, 1, 1,
                1, "", 1, 2, "", 2, 3, "", 3, 4, "", 4);
        var points = List.of(ore(0, 1, 16, 44), ore(0, 1, 16, 90), ore(0, 4, 18, 80),
                ore(1, 1, 16, 55), ore(0, 7, 55, 90), ore(0, 10, 14, 10));
        assertEquals(new VeinEvidence(2, 2), VeinEvidence.check(13L, points, List.of(def), 1, 100, 8));
        assertEquals(VeinEvidence.NONE, VeinEvidence.check(13L, points, List.of(), 0, 100, 8));
    }

    @Test
    void partialLayerOverlapDoesNotVerifyACandidate() {
        assertTrue(GtnhSeedCrackerMath.coversLayer(21, 20, 28));
        assertFalse(GtnhSeedCrackerMath.coversLayer(21, 19, 27));
        assertFalse(GtnhSeedCrackerMath.coversLayer(21, 25, 31));
        assertTrue(GtnhSeedCrackerMath.coversLayer(21, 0, 255));
    }

    @Test
    void aSingleCoincidentalMatchNeverApprovesASeed() {
        assertFalse(new VeinEvidence(1, 1).supportsSeed());
        assertFalse(new VeinEvidence(2, 3).supportsSeed());
        assertTrue(new VeinEvidence(3, 4).supportsSeed());
        assertTrue(new VeinEvidence(7, 10).supportsSeed());
        assertFalse(new VeinEvidence(1, 2).contradictsSeed());
        assertTrue(new VeinEvidence(1, 3).contradictsSeed());
    }

    private static final VeinDef IRON = new VeinDef("iron", "", 10, 81, 1, 1, 12,
            1, "", 1, 2, "", 2, 3, "", 3, 4, "", 4);

    // 直接按两种放矿公式构造互斥的完整矿带，确保某一规则的后续重抽也不会碰巧吻合。
    private static List<GtnhVeinObs> mixed(long seed, int legacy, int current) {
        var points = new ArrayList<GtnhVeinObs>();
        for (int x = -101; points.size() < legacy + current && x < 200; x += 3) {
            long cell = GtnhOreSimMath.computeOreVeinSeed(seed, 0, x, -8);
            int y = IRON.minY + new PureXstr(cell ^ IRON.primaryId).nextInt(IRON.maxY - IRON.minY - 5);
            var point = new GtnhVeinObs(0, "Overworld", x, -8, "iron", y - 1, y + 7, 75);
            if (GtnhSeedCrackerMath.diagnose(seed, List.of(point), List.of(IRON), 1, 100, 8,
                    PlacementRule.CURRENT).get(point).reason() == VeinCheck.MATCH) continue;
            if (points.size() >= legacy) {
                y = GtnhOreSimMath.rollVeinAttempt(cell, 0, List.of(IRON), 1, x, -8).veinMinY;
                point = new GtnhVeinObs(0, "Overworld", x, -8, "iron", y - 1, y + 7, 75);
            }
            points.add(point);
        }
        assertEquals(legacy + current, points.size());
        return points;
    }

    @Test
    void dualPlacementUsesOneVotePerSiteAndRechecksTheSameRuleAfterRecovery() {
        long seed = 72451830661L;
        for (int legacy : new int[]{0, 6, 10, 12}) {
            var samples = mixed(seed, legacy, 12 - legacy);
            var verifier = GtnhSeedCrackerMath.verifier(samples, List.of(IRON), 1, 100, 8);
            assertTrue(verifier.test(seed));
            assertFalse(verifier.test(seed + 1));
            var evidence = VeinEvidence.check(seed, samples, List.of(IRON), 1, 100, 8);
            assertEquals(12, evidence.matched());
            assertEquals(12, evidence.checked());
            assertEquals(legacy > 6 ? PlacementRule.LEGACY_XOR : PlacementRule.CURRENT, evidence.predictionRule());
            assertFalse(GtnhSeedCrackerMath.verifier(samples, List.of(IRON), 1, 0, 8).test(seed));
        }
    }

    @Test
    void smallSurveysMustAgreeOnOneRuleAndCannotSwitchFromASingleObservation() {
        long seed = 95308163L;
        var samples = mixed(seed, 3, 3);
        var check = VeinEvidence.check(seed, samples, List.of(IRON), 1, 100, 8);
        assertEquals(3, check.matched());
        assertFalse(check.supportsSeed());
        assertFalse(GtnhSeedCrackerMath.verifier(samples, List.of(IRON), 1, 100, 8).test(seed));
        assertTrue(GtnhSeedCrackerMath.verifier(samples.subList(0, 3), List.of(IRON), 1, 100, 8).test(seed));
        assertEquals(PlacementRule.CURRENT,
                VeinEvidence.check(seed, samples.subList(0, 1), List.of(IRON), 1, 100, 8).predictionRule());
    }

    @Test
    void filtersPhysicallyImpossibleLayersBeforeTheyCanVoteAgainstAnySeed() {
        assertTrue(VeinEvidence.possibleLayer(IRON, 9, 17));
        assertTrue(VeinEvidence.possibleLayer(IRON, 74, 82));
        assertFalse(VeinEvidence.possibleLayer(IRON, 8, 16));
        assertFalse(VeinEvidence.possibleLayer(IRON, 75, 83));
        assertFalse(VeinEvidence.possibleLayer(IRON, 12, 21));
        var shifted = new GtnhVeinObs(0, "Overworld", 1, 1, "iron", 90, 98, 50);
        assertFalse(VeinEvidence.usable(shifted, 0, true, IRON));
        assertTrue(VeinEvidence.usable(shifted, 0, false, IRON));
        assertFalse(VeinEvidence.usable(shifted, 0, false, null));
    }

    @Test
    void failedVerificationDistinguishesEmptyOreTypeAndHeight() {
        var pool = List.of(IRON);
        var broad = new GtnhVeinObs(0, "Overworld", 1, 1, "iron", 0, 255, 48);
        var wrong = new GtnhVeinObs(0, "Overworld", 1, 1, "copper", 12, 19, 48);
        assertEquals(VeinCheck.NO_VEIN, GtnhSeedCrackerMath.diagnose(99, List.of(broad), pool, 1, 0, 8, null).get(broad).reason());
        assertEquals(VeinCheck.WRONG_ORE, GtnhSeedCrackerMath.diagnose(99, List.of(wrong), pool, 1, 100, 8, null).get(wrong).reason());
        var tall = ore(0, 4, 99, 48);
        var findings = GtnhSeedCrackerMath.diagnose(99, List.of(tall, broad), pool, 1, 100, 8, null);
        assertEquals(VeinCheck.WRONG_HEIGHT, findings.get(tall).reason());
        assertEquals(VeinCheck.MATCH, findings.get(broad).reason());
        assertFalse(findings.get(tall).describes(ore(0, 4, 18, 48)));
        assertFalse(findings.get(broad).describes(wrong));
    }

    @Test
    void latePlacementsWithOneOutlierCanBeReviewedButNeverOccupyStrictCandidateSlots() {
        long seed = 42L;
        var pool = List.of(IRON);
        var samples = new ArrayList<GtnhVeinObs>();
        for (int x = -29; x <= 100 && samples.size() < 11; x += 3) {
            long cell = GtnhOreSimMath.computeOreVeinSeed(seed, 0, x, 1);
            var roll = GtnhOreSimMath.rollVeinAttempt(cell, 6, pool, 1, x, 1);
            var obs = new GtnhVeinObs(0, "Overworld", x, 1, "iron", roll.veinMinY - 1, roll.veinMinY + 7, 60);
            if (!GtnhSeedCrackerMath.matchesGtnhVein(seed, obs, pool, 1, 100, 2)) samples.add(obs);
        }
        assertEquals(11, samples.size());
        samples.add(ore(0, 241, 20, 48));
        var late = new GtnhSeedCracker.LateMatches();
        var strict = GtnhSeedCrackerMath.verifier(samples, pool, 1, 100, 8, late::add);
        assertFalse(strict.test(seed));
        assertEquals(seed, late.unique());
        assertTrue(VeinEvidence.check(seed, samples, pool, 1, 100, 8).supportsSeed());
        late.add(seed);
        assertEquals(seed, late.unique());
        late.add(seed + 1);
        assertTrue(late.any());
        assertNull(late.unique());
        assertFalse(GtnhSeedCrackerMath.verifier(samples, pool, 1, 100, 2,
                ignored -> fail("Insufficient evidence cannot be reviewed")).test(seed));
    }
}
