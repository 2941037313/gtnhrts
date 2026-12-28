package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.seedcracker.SeedObservations.OilSpringObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class OilSpringEvidenceTest {
    // GTNH 2.9.2 的五份测试存档。坐标和大小取自露天方块，求解时不传入采样世界的种子。
    private record Run(long seed, List<OilSpringObs> points) {}
    private static Map<String, Run> fixtures() throws IOException {
        Map<String, Run> runs = new LinkedHashMap<>();
        try (var in = OilSpringEvidenceTest.class.getResourceAsStream("oil-springs.csv")) {
            assertNotNull(in);
            var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String row : reader.lines().skip(1).toList()) {
                String[] f = row.split(",");
                var run = runs.computeIfAbsent(f[0], key -> new Run(Long.parseLong(f[1]), new ArrayList<>()));
                run.points.add(new OilSpringObs(Integer.parseInt(f[2]), Integer.parseInt(f[3]),
                        Integer.parseInt(f[4]), f[5].equals("L")));
            }
        }
        return runs;
    }

    @Test void allMeasuredSpringsInFiveSavesAgreeIncludingNegativePositionsAndSeeds() throws IOException {
        var worlds = fixtures();
        assertEquals(List.of(15,21,61,26,27), worlds.values().stream().map(w -> w.points.size()).toList());
        for (Run run : worlds.values()) {
            var survey = new OilSpringSurvey();
            for (var p : run.points) {
                assertTrue(survey.add(p), p.toString());
                assertFalse(survey.add(p));
            }
            var oil = survey.prepare();
            assertEquals(run.points.size(), oil.matches(run.seed));
            assertTrue(oil.test(run.seed));
            assertTrue(oil.test(run.seed ^ (1L << 48)));
            assertFalse(oil.test(run.seed + 1));
        }
    }

    @Test void usesTheObservedShapeAndAllowsOneDamagedSampleAmongFive() throws IOException {
        var points = new ArrayList<>(fixtures().get("B").points.subList(0, 5));
        var first = points.get(0);
        points.set(0, new OilSpringObs(first.x(), first.y(), first.z(), !first.large()));
        var oil = new OilSpringEvidence(OilSpringEvidence.GTNH, points);
        assertEquals(4, oil.matches(7097786));
        assertTrue(oil.test(7097786));
        assertFalse(new OilSpringEvidence(OilSpringEvidence.GTNH, points.subList(0,4)).test(7097786));
        assertFalse(OilSpringEvidence.EMPTY.test(7097786));
    }

    @Test void structureSearchFiltersBeforeTruncationWithoutLosingIndependentEvidence() throws IOException {
        var run = fixtures().get("B");
        var oil = new OilSpringEvidence(OilSpringEvidence.GTNH, run.points.subList(0,5));
        var filter = oil.new Filter();
        for (int i = 0; i <= SeedResolution.MAX_CANDIDATES; i++) assertFalse(filter.test(i));
        assertEquals(SeedResolution.MAX_CANDIDATES + 1, filter.result(List.of()).size());

        var structures = new ArrayList<StructureObs>();
        for (int i = 0; i < 4; i++) {
            int[] pos = GtnhSeedCrackerMath.predictStructureChunk(run.seed, i, -i, 14357617L, 32, 24);
            structures.add(new StructureObs(StructureType.GTNH_IGLOO, pos[0], pos[1]));
        }
        int high = (int) (run.seed >>> 20);
        var found = GtnhSeedCrackerMath.crackStructureSeeds48(structures, filter, high, high+1, 33,
                new AtomicBoolean(), new AtomicLong(), new AtomicLong());
        assertEquals(List.of(run.seed), filter.result(found));
        var incompatible = oil.new Filter();
        assertFalse(incompatible.test(run.seed + 1));
        assertEquals(List.of(run.seed + 1), incompatible.result(List.of()));
    }

    private static final class Surface implements OilSpringSurvey.Columns {
        private record Column(int x, int z) {}
        private record Oil(int top, int depth) {}
        private final Map<Column, Oil> wells = new HashMap<>();
        boolean eastLoaded = true;

        void place(int x, int y, int z, int depth) { wells.put(new Column(x,z),new Oil(y,depth)); }

        @Override public int top(int x, int z) {
            if (x >= 16 && !eastLoaded) return -1;
            Oil oil = wells.get(new Column(x,z));
            return oil == null ? 62 : oil.top;
        }

        @Override public boolean source(int x, int y, int z) {
            Oil oil = wells.get(new Column(x,z));
            return oil != null && y <= oil.top && y > oil.top - oil.depth;
        }
    }

    @Test void lateNeighborRechecksBorderAndFiveOilColumnsCountOnlyOnce() {
        var survey = new OilSpringSurvey();
        var surface = new Surface();
        surface.eastLoaded = false;
        surface.place(15,81,15,50);
        surface.place(16,73,15,42);
        surface.place(14,73,15,42);
        surface.place(15,73,14,42);
        surface.place(15,73,16,42);
        assertFalse(survey.observe(surface,0,0));
        surface.eastLoaded = true;
        assertTrue(survey.observe(surface,1,0));
        assertFalse(survey.observe(surface,0,1));
        assertFalse(survey.observe(surface,0,0));
        assertEquals(List.of(new OilSpringObs(15,81,15,true)), survey.samples());
    }

    @Test void shallowSpillsArtificialPoolsAndIncompleteArmsAreNotSprings() {
        var survey = new OilSpringSurvey();
        var surface = new Surface();
        surface.place(-24,69,-26,1);
        surface.place(-27,72,-24,50);
        surface.place(-28,72,-24,50);
        surface.place(-20,81,-18,48);
        surface.place(-20,73,-19,40);
        assertFalse(survey.observe(surface,-2,-2));
        surface.place(-17,77,-17,47);
        assertTrue(survey.observe(surface,-2,-2));
        assertEquals(List.of(new OilSpringObs(-17,77,-17,false)), survey.samples());
        assertFalse(survey.add(new OilSpringObs(-16,76,-16,false)));
        assertFalse(survey.add(new OilSpringObs(31,77,24,false)));
    }
}
