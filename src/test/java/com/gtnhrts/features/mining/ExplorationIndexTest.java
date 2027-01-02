package com.gtnhrts.features.mining;

import com.gtnhrts.features.mining.ExplorationIndex.*;
import com.gtnhrts.features.mining.seedcracker.GtnhSeedCrackerMath;
import com.gtnhrts.features.mining.seedcracker.LootGame;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType;
import org.junit.jupiter.api.Test;

import java.util.*;

import static com.gtnhrts.features.mining.ExplorationIndex.Evidence.*;
import static com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType.*;
import static org.junit.jupiter.api.Assertions.*;

class ExplorationIndexTest {
    private record XZ(int x, int z) {}

    private static List<XZ> scan(long seed, StructureType type, int x, int z, int radius) {
        Grid grid = new Grid(seed, type == null ? null : new StructureObs(type, 0, 0), x, z, radius);
        List<XZ> results = new ArrayList<>();
        while (!grid.done()) grid.next((bx, bz) -> results.add(new XZ(bx, bz)));
        return results;
    }

    @Test void samplingSpiralsAcrossNegativeBoundariesWithoutRepeats() {
        var samples = scan(0, null, -1, 0, 128);
        assertEquals(new XZ(-56, 8), samples.get(0));
        assertEquals(25, samples.size());
        assertEquals(25, new HashSet<>(samples).size());
        assertTrue(samples.contains(new XZ(-184, -120)));
    }

    @Test void scannedCandidatesMatchTheReverseModels() {
        long seed = -75298163001234L;
        for (var type : StructureType.values()) {
            var points = scan(seed, type, -324, 855, 1024);
            assertFalse(points.isEmpty(), type.name());
            assertEquals(points, scan(seed & ((1L << 48) - 1), type, -324, 855, 1024));
            for (var p : points) {
                StructureObs obs = type == AE2_METEORITE ? StructureObs.ae2MeteoriteBlock(p.x, p.z, 707)
                        : new StructureObs(type, p.x >> 4, p.z >> 4);
                assertTrue(obs.isValidRegionOffset(), obs.toString());
                assertTrue(GtnhSeedCrackerMath.matchesStructureFull(seed, obs), obs.toString());
            }
        }
    }

    @Test void runtimeVillageSpacingIsUsed() {
        Grid g = new Grid(23, new StructureObs(GTNH_VILLAGE, 0, 0, 41, 9), -1, 700, 512);
        int[] chunk = GtnhSeedCrackerMath.predictStructureChunk(23, -1, 1, GTNH_VILLAGE.salt, 41, 9);
        g.next((x,z) -> {
            assertEquals(chunk[0] * 16 + 8, x);
            assertEquals(chunk[1] * 16 + 8, z);
        });
    }

    @Test void observationsReplaceManualOrEstimatedChunkAndKeepExactChest() {
        Point exact = new Point("ae2", "陨石", "Meteorite", -4, -3, OBSERVED);
        Point manual = new Point("ae2", "陨石", "Meteorite", -8, -8, MANUAL);
        Point guess = new Point("ae2", "陨石", "Meteorite", -1, -1, CANDIDATE);
        var points = List.of(manual, guess, exact);
        assertEquals(List.of(exact), ExplorationIndex.nearest(points, false, "METEOR", Filter.ALL, 0, 0, 512));
        assertEquals(List.of(exact), ExplorationIndex.nearest(points, false, "陨石", new Filter(Set.of(), Source.OBSERVED), 0, 0, 512));
        assertTrue(ExplorationIndex.nearest(List.of(guess, manual), false, "", new Filter(Set.of(), Source.OBSERVED), 0, 0, 512).isEmpty());
    }

    @Test void filtersByCircleWithoutOverflowAndSortsNearToFar() {
        Point edge = new Point("a", "A", "", 300, 400, CANDIDATE);
        Point near = new Point("b", "B", "", -5, -5, BIOME_MATCH);
        Point far = new Point("c", "C", "", 29_999_990, 29_999_990, OBSERVED);
        var points = List.of(edge, far, near);
        assertEquals(List.of(near, edge), ExplorationIndex.nearest(points, false, "", Filter.ALL, 0, 0, 500));
        assertEquals(List.of(near), ExplorationIndex.nearest(points, false, "", Filter.ALL, 0, 0, 499));
    }

    @Test void biomeSearchGroupsSamplesAndSupportsChinese() {
        Point near = new Point("#2", "Desert", RadarBiomes.aliases("Desert"), 8, 8, OBSERVED);
        Point next = new Point("#2", "Desert", "沙漠", 76, 8, CANDIDATE);
        Point distant = new Point("#2", "Desert", "沙漠", 600, 8, CANDIDATE);
        var points = List.of(distant, next, near);
        assertFalse(new Point("#20", "Hills", "", 1, 1, OBSERVED).matches("#2"));
        assertEquals(List.of(near), ExplorationIndex.nearest(points, true, "", Filter.ALL, 0, 0, 1024));
        for (String term : List.of("沙漠", "#2", "desert"))
            assertEquals(List.of(near, distant), ExplorationIndex.nearest(points, true, term, Filter.ALL, 0, 0, 1024));
    }

    @Test void sharedGridNeverClaimsAllTypesAtOnce() {
        assertEquals(GTNH_IGLOO, RadarBiomes.scattered("Ice Plains", true));
        assertEquals(WITCH_HUT, RadarBiomes.scattered("Swampland", false));
        assertEquals(JUNGLE_TEMPLE, RadarBiomes.scattered("Jungle", false));
        assertEquals(DESERT_PYRAMID, RadarBiomes.scattered("Desert", false));
        assertNull(RadarBiomes.scattered("Ocean", false));
    }

    @Test void navigationAcceptsNearbyTerrainAtAnyHeight() {
        var goal = new Approach(-125, 380);
        var start = new com.gtnhrts.world.BlockPos3(337, 73, 2220);
        assertEquals(new com.gtnhrts.world.BlockPos3(280, 73, 2008),
                com.gtnhrts.navigation.api.Goals.approach(new Approach(280, 2008), start));
        assertEquals(64, new Approach(280, 64, 2008).approachFrom(start).y);
        assertTrue(goal.isInGoal(-130, 110, 382));
        assertEquals(0, goal.heuristic(-130, 110, 382));
        assertFalse(goal.isInGoal(-131, 64, 380));
        assertTrue(goal.heuristic(-131, 64, 380) > 0);
    }

    @Test void predictedIncludesBiomeMatchesButNeverReintroducesVisitedLocations() {
        var predicted = new Filter(Set.of(), Source.PREDICTED);
        var known = new Point("village", "Village", "", 8, 8, OBSERVED);
        var stale = new Point("village", "Village", "", 9, 9, CANDIDATE);
        var candidate = new Point("village", "Village", "", 48, 48, CANDIDATE);
        var match = new Point("temple", "Temple", "", 24, 24, BIOME_MATCH);
        var manual = new Point("village", "Village", "", 72, 72, MANUAL);
        var list = List.of(known, stale, candidate, match, manual);
        assertEquals(List.of(match, candidate), ExplorationIndex.nearest(list, false, "", predicted, 0, 0, 500));
        assertEquals(List.of(match), ExplorationIndex.nearest(list, false, "", new Filter(Set.of(), Source.BIOME_MATCH), 0, 0, 500));
        assertEquals(List.of(manual), ExplorationIndex.nearest(list, false, "", new Filter(Set.of(), Source.MANUAL), 0, 0, 500));
        assertEquals(List.of(candidate), ExplorationIndex.nearest(list, false, "", predicted.toggle("village"), 0, 0, 500));
    }

    @Test void lootGamesSubtypesAreExclusiveWithTheirParentAndCombineWithOtherTypes() {
        String loot = LOOTGAMES_DUNGEON.name();
        Point mines = new Point(loot, "扫雷", "", 8, 8, OBSERVED, LootGame.MINESWEEPER);
        Point sudoku = new Point(loot, "数独", "", 24, 24, OBSERVED, LootGame.SUDOKU);
        Point unknown = new Point(loot, "待定", "", 40, 40, CANDIDATE, LootGame.UNKNOWN);
        Point meteor = new Point(AE2_METEORITE.name(), "陨石", "", 56, 56, OBSERVED);
        var list = List.of(mines, sudoku, unknown, meteor);
        Filter filter = Filter.ALL.toggle(loot).toggle(LootGame.MINESWEEPER.filterKey()).toggle(AE2_METEORITE.name());
        assertEquals(List.of(mines, meteor), ExplorationIndex.nearest(list, false, "", filter, 0, 0, 500));
        filter = filter.toggle(LootGame.SUDOKU.filterKey());
        assertEquals(List.of(sudoku), ExplorationIndex.nearest(list, false, "数独", filter, 0, 0, 500));
        assertEquals(List.of(mines, sudoku, meteor), ExplorationIndex.nearest(list, false, "", filter, 0, 0, 500));
        assertEquals(Set.of(loot, AE2_METEORITE.name()), filter.toggle(loot).types());
        assertEquals(list, ExplorationIndex.nearest(list, false, "", filter.toggle(loot), 0, 0, 500));
    }

    @Test void lootGamesDistinguishesPuzzleActivatorAndBoard() {
        assertEquals(LootGame.UNOPENED, LootGame.identify("lootgames:lootgamesmasterblock"));
        for (String suffix : List.of("_activator", "_master")) {
            assertEquals(LootGame.LIGHT, LootGame.identify("lootgames:gol" + suffix));
            assertEquals(LootGame.MINESWEEPER, LootGame.identify("lootgames:ms" + suffix));
            assertEquals(LootGame.SUDOKU, LootGame.identify("lootgames:sdk" + suffix));
        }
        assertEquals(LootGame.UNKNOWN, LootGame.identify("other:ms_master"));
        assertEquals(LootGame.UNKNOWN, LootGame.identify("lootgames:smart_subordinate"));
    }

    @Test void typeSelectionPrecedesDisplayLimitAndBiomeGroupingRespectsSource() {
        List<Point> points = new ArrayList<>();
        for (int i = 1; i <= 280; i++) points.add(new Point("a", "A", "", i * 16, 8, CANDIDATE));
        Point far = new Point("b", "B", "", 5000, 8, CANDIDATE);
        points.add(far);
        assertEquals(List.of(far), ExplorationIndex.nearest(points, false, "", Filter.ALL.toggle("b"), 0, 0, 8192));
        Point visited = new Point("#2", "Desert", "", 8, 8, OBSERVED);
        Point remote = new Point("#2", "Desert", "", 200, 8, CANDIDATE);
        assertEquals(List.of(remote), ExplorationIndex.nearest(List.of(visited, remote), true, "",
                new Filter(Set.of(), Source.PREDICTED), 0, 0, 512));
    }
}
