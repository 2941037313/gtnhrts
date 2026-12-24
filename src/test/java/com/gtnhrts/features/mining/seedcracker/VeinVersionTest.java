package com.gtnhrts.features.mining.seedcracker;

import java.util.ArrayList;
import java.util.List;

import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PlacementRule;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VeinVersionTest {
    private static final long WORLD = 24681012;
    private static final List<VeinDef> POOL = List.of(
            ore("coal", 30, 80, 80, 31, 32),
            ore("iron", 10, 40, 120, 41, 24),
            ore("copper", 5, 60, 80, 51, 24));

    private static VeinDef ore(String name, int low, int high, int weight, int id, int size) {
        return new VeinDef("ore.mix." + name, name, low, high, weight, 2, size,
                id, "", 1, 2, "", 2, 3, "", 3, 4, "", 4);
    }

    private static GtnhVeinObs site(int x, String ore, int y) {
        return new GtnhVeinObs(0, "Overworld", x, -62, "ore.mix." + ore, y - 1, y + 7, 80);
    }

    // 人工限定本维度只有三种矿、使用固定材料 ID。独立按 2.8.4 全局 3568 权重表计算。
    // 其余矿种的抽取仍消耗随机数。例如 (7,-62) 到第 58 抽才获得第一次本维度放矿机会。
    private static final List<GtnhVeinObs> OLD = List.of(
            site(-23, "coal", 73), site(-17, "copper", 11), site(-14, "coal", 69), site(-5, "copper", 17),
            site(1, "iron", 34), site(4, "copper", 16), site(7, "copper", 14), site(13, "iron", 26),
            site(16, "copper", 30), site(19, "coal", 41), site(22, "copper", 50), site(25, "iron", 16));
    private static final List<GtnhVeinObs> TRANSITION = List.of(
            site(-23, "copper", 45), site(-17, "coal", 56), site(-14, "iron", 12), site(-5, "iron", 17));
    private static final List<GtnhVeinObs> NEW = List.of(
            site(-23, "copper", 5), site(-17, "coal", 31), site(-14, "iron", 27), site(-5, "iron", 23),
            site(1, "coal", 42), site(4, "iron", 16), site(7, "coal", 57), site(13, "copper", 20));

    private static VeinEvidence check(List<GtnhVeinObs> samples) {
        return VeinEvidence.check(WORLD, samples, POOL, 280, 100, 1);
    }

    @Test
    void originalGlobalPoolTransitionalPlacementAndNewWorldAreIndependent() {
        assertEquals(new VeinEvidence(12, 12, PlacementRule.GT_284), check(OLD));
        assertEquals(new VeinEvidence(4, 4, PlacementRule.LEGACY_XOR), check(TRANSITION));
        assertEquals(new VeinEvidence(8, 8, PlacementRule.CURRENT), check(NEW));
        for (var samples : List.of(OLD, TRANSITION, NEW)) {
            var verifier = GtnhSeedCrackerMath.verifier(samples, POOL, 280, 100, 1);
            assertTrue(verifier.test(WORLD));
            assertFalse(verifier.test(WORLD + 1));
            assertFalse(GtnhSeedCrackerMath.verifier(samples, POOL, 280, 0, 1).test(WORLD));
        }
        // 多次重抽可能同样命中矿种，优先保留前两次就符合实际的历史规则。
        assertEquals(PlacementRule.GT_284, VeinEvidence.check(WORLD, OLD, POOL, 280, 100, 8).predictionRule());
    }

    @Test
    void diagnosticsAgreeWithTheThreeRulesAndCountEachMixedSiteOnce() {
        for (var samples : List.of(OLD, TRANSITION, NEW)) {
            var rule = check(samples).preferredRule();
            var diagnostics = GtnhSeedCrackerMath.diagnose(WORLD, samples, POOL, 280, 100, 1, rule);
            assertEquals(samples.size(), diagnostics.size());
            for (var site : samples) {
                assertEquals(GtnhSeedCrackerMath.VeinCheck.MATCH, diagnostics.get(site).reason());
                assertTrue(diagnostics.get(site).early());
            }
        }
        var mixed = new ArrayList<>(NEW);
        mixed.addAll(OLD.subList(8, 12));
        mixed.add(OLD.get(9));
        var diagnostics = GtnhSeedCrackerMath.diagnose(WORLD, mixed, POOL, 280, 100, 1, null);
        assertEquals(12, diagnostics.size());
        assertEquals(check(mixed).matched(), diagnostics.values().stream()
                .filter(f -> f.reason() == GtnhSeedCrackerMath.VeinCheck.MATCH).count());
    }

    @Test
    void oneSiteOneVoteAndSmallSurveysCannotCombineIncompatibleRules() {
        var mixed = new ArrayList<>(NEW.subList(0, 4));
        mixed.addAll(OLD.subList(4, 8));
        assertEquals(4, check(mixed).matched());
        assertFalse(GtnhSeedCrackerMath.verifier(mixed, POOL, 280, 100, 1).test(WORLD));
        assertEquals(PlacementRule.CURRENT, check(OLD.subList(0, 1)).predictionRule());
        mixed.addAll(OLD.subList(8, 12));
        mixed.add(OLD.get(8));
        assertEquals(new VeinEvidence(12, 12, PlacementRule.GT_284), check(mixed));
        assertTrue(GtnhSeedCrackerMath.verifier(mixed, POOL, 280, 100, 1).test(WORLD));
        assertFalse(GtnhSeedCrackerMath.verifier(mixed, POOL, 280, 100, 1).test(WORLD + 1));
    }

    @Test
    void outliersCannotBypassFirstTwoPlacementOrConsensusThresholds() {
        var late = new ArrayList<GtnhVeinObs>();
        for (int x = 31; x < 200 && late.size() < 11; x += 3) {
            long seed = GtnhOreSimMath.computeOreVeinSeed(WORLD, 0, x, -62);
            var roll = GtnhOreSimMath.rollVeinAttempt(seed, 6, POOL, 280, x, -62);
            var obs = site(x, roll.vein.displayName, roll.veinMinY);
            if (!GtnhSeedCrackerMath.matchesGtnhVein(WORLD, obs, POOL, 280, 100, 2)) late.add(obs);
        }
        assertEquals(11, late.size());
        late.add(site(217, "coal", 2)); // 不可能的高度
        assertFalse(GtnhSeedCrackerMath.verifier(late, POOL, 280, 100, 8).test(WORLD));
        var bad = new ArrayList<>(OLD);
        for (int i = 0; i < 4; i++) bad.set(i, site(OLD.get(i).oreseedX, "coal", 2));
        assertFalse(GtnhSeedCrackerMath.verifier(bad, POOL, 280, 100, 8).test(WORLD));
    }
}
