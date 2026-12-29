package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class DimensionRecoveryTest {
    private static final int DIM = -27;
    private static final List<VeinDef> POOL = java.util.stream.IntStream.range(0, 10)
            .mapToObj(i -> new VeinDef("v" + i, "", 5, 125, 1, 1, 12,
                    i, "", 1, 2, "", 2, 3, "", 3, 4, "", 4)).toList();

    private static List<GtnhVeinObs> samples(long seed) {
        var points = new ArrayList<GtnhVeinObs>();
        for (int x = -50; points.size() < 30; x += 3) {
            long ore = GtnhOreSimMath.computeOreVeinSeed(seed, DIM, x, 7);
            if (!GtnhOreSimMath.rollChancePasses(ore, 80)) continue;
            var roll = GtnhOreSimMath.rollVeinAttempt(ore, 0, POOL, 10, x, 7);
            points.add(new GtnhVeinObs(DIM, "planet", x, 7, roll.vein.internalName,
                    roll.veinMinY, roll.veinMinY + 6, 50));
        }
        return points;
    }

    @Test
    void evenManyVeinsNeverStartASearchWithoutEnoughStructures() {
        var points = samples(-1234).stream().map(v -> new GtnhVeinObs(0, "Overworld", v.oreseedX, v.oreseedZ,
                v.veinInternalName, v.observedMinY, v.observedMaxY, 50)).toList();
        var village = new StructureObs(StructureType.GTNH_VILLAGE, 7, 12);
        for (var structures : List.of(List.<StructureObs>of(), List.of(village))) {
            AtomicLong checked = new AtomicLong();
            AtomicLong total = new AtomicLong();
            assertTrue(GtnhSeedCrackerMath.crackStructureSeeds48(structures, points, POOL, 10, 80,
                    0, 1 << 28, 33, new AtomicBoolean(), checked, total).isEmpty());
            assertEquals(0, checked.get());
            assertEquals(0, total.get());
        }
    }

    @Test
    void checksOnlyCompletedStructureMatchesAndAllowsRecoveryWithoutVeins() {
        long seed = 1234;
        var structures = new ArrayList<StructureObs>();
        for (int i = 0; i < 5; i++) {
            int[] pos = GtnhSeedCrackerMath.predictStructureChunk(seed, i, -i, 14357617L, 32, 24);
            structures.add(new StructureObs(StructureType.GTNH_IGLOO, pos[0], pos[1]));
        }
        assertTrue(GtnhSeedCrackerMath.isReadyToCrack(structures));
        var matches = GtnhSeedCrackerMath.crackStructureSeeds48(structures, candidate -> {
            assertTrue(structures.stream().allMatch(obs -> GtnhSeedCrackerMath.matchesStructureFull(candidate, obs)));
            return true;
        }, 0, 1, 33, new AtomicBoolean(), new AtomicLong(), new AtomicLong());
        assertEquals(List.of(seed), matches);
        var check = GtnhSeedCrackerMath.verifier(samples(seed), POOL, 10, 80, 8);
        assertTrue(check.test(seed));
        assertFalse(check.test(seed + 1));
        assertTrue(GtnhSeedCrackerMath.crackStructureSeeds48(structures, candidate -> false,
                0, 1, 33, new AtomicBoolean(), new AtomicLong(), new AtomicLong()).isEmpty());
    }

    @Test
    void variableHeightDimensionsMatchByTypeAndNeverCountOverworldVeins() {
        var points = samples(1234).stream().map(v -> new GtnhVeinObs(DIM, "planet", v.oreseedX, 7,
                v.veinInternalName, 180, 191, 40)).toList();
        assertEquals(VeinEvidence.NONE, VeinEvidence.check(1234, points, POOL, 10, 80, 8, DIM, true));
        assertEquals(new VeinEvidence(30, 30), VeinEvidence.check(1234, points, POOL, 10, 80, 8, DIM, false));
        assertEquals(VeinEvidence.NONE, VeinEvidence.check(1234, points, POOL, 10, 80, 8, 0, false));
    }

    @Test
    void retriesOneWrongStructureAgainstIndependentPlanetVeins() {
        long seed = 0x9e712d4b8f13L;
        var structures = new ArrayList<StructureObs>();
        for (int i = 0; i < 6; i++) {
            int[] pos = GtnhSeedCrackerMath.predictStructureChunk(seed, i, -i, 14357617L, 32, 24);
            structures.add(new StructureObs(StructureType.GTNH_IGLOO, pos[0], pos[1]));
        }
        var bad = new StructureObs(StructureType.GTNH_VILLAGE, 2, 3);
        assertFalse(GtnhSeedCrackerMath.matchesStructureFull(seed, bad));
        structures.add(bad);
        var result = GtnhSeedCrackerMath.retryOneOutlier(structures, List.of(bad),
                GtnhSeedCrackerMath.verifier(samples(seed), POOL, 10, 80, 8), new AtomicBoolean(), new AtomicLong(), new AtomicLong());
        assertEquals(List.of(seed), result);
        assertEquals(7, structures.size());
    }
}
