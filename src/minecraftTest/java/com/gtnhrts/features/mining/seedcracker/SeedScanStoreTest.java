package com.gtnhrts.features.mining.seedcracker;

import com.google.gson.Gson;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.*;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SeedScanStoreTest {
    @TempDir Path directory;
    private static final String WORLD = "mp:example.invalid:25565";
    private final StructureObs village = new StructureObs(StructureType.GTNH_VILLAGE, -49, 3, 51, 21);
    private final GtnhVeinObs vein = new GtnhVeinObs(0, "Overworld", -2, 1, "ore.mix.iron", 25, 33, 48);

    private WorldFeatureScanner open(String key, int dimension) {
        var scanner = new WorldFeatureScanner();
        scanner.openObservations(directory, key, dimension);
        return scanner;
    }

    @Test
    void nonVanillaRecoveryExplainsMissingVerificationInsteadOfPromisingAResult() {
        var none = GtnhSeedCracker.verificationCheck(false, 1, true, 0);
        var one = GtnhSeedCracker.verificationCheck(false, 1, true, 1);
        assertFalse(none.ready());
        assertTrue(none.guidance().contains("2"));
        assertFalse(one.ready());
        assertTrue(one.guidance().contains("1"));
        assertFalse(GtnhSeedCracker.verificationCheck(false, 1, false, 0).ready());
        assertTrue(GtnhSeedCracker.verificationCheck(false, 0, true, 2).ready());
        assertTrue(GtnhSeedCracker.verificationCheck(true, 1, false, 0).ready());
    }

    @Test
    void ordinaryTerrainCanUseAvailableVeinsOrRequestNearbyBiomeSamples() {
        var noSamples = GtnhSeedCracker.verificationCheck(true, 0, true, 0);
        assertFalse(noSamples.ready());
        assertEquals(noSamples, GtnhSeedCracker.verificationCheck(true, 0, false, 0));
        assertNotEquals(noSamples, GtnhSeedCracker.verificationCheck(false, 0, true, 0));
        assertTrue(GtnhSeedCracker.verificationCheck(true, 0, true, 2).ready());
    }

    @Test
    void radarSurvivesReconnectWithoutAddingSolverInputsOrSharingAcrossDimensions() {
        var scanner = open(WORLD, 0);
        var data = scanner.snapshot(0);
        var center = new BiomeObs(-8, 24, 129);
        var heights = new byte[256];
        heights[15 * 16 + 2] = (byte) 245;
        var sample = new SeedScanStore.RadarChunk(center, heights);
        var table = new BlockPos3(-14, 40, 31);
        data.radar = List.of(sample);
        data.tables = List.of(table);
        scanner.restore(data);
        scanner.saveObservations(true);
        var after = open(WORLD, 0);
        assertEquals(center, after.exploredAt(-1, 1));
        assertEquals(245, after.surfaceAt(-14, 31));
        assertEquals(-1, after.surfaceAt(-14, 30));
        assertEquals(List.of(table), after.enchantingTables());
        assertTrue(after.getBiomes().isEmpty());
        assertTrue(open(WORLD, -1).exploredBiomes().isEmpty());
        assertTrue(open("mp:another.invalid", 0).enchantingTables().isEmpty());
        after.clear();
        after.saveObservations(true);
        assertFalse(Files.exists(SeedScanStore.file(directory, WORLD, 0)));
    }

    @Test
    void olderArchivesAndIncompleteHeightTablesKeepTheirSolverEvidence() throws Exception {
        var scanner = open(WORLD, 0);
        scanner.addManualStructure(village);
        var legacy = scanner.snapshot(0);
        legacy.radar = null;
        legacy.tables = null;
        var path = SeedScanStore.file(directory, WORLD, 0);
        var json = new Gson();
        Files.writeString(path, json.toJson(legacy));
        var restored = open(WORLD, 0);
        assertTrue(restored.manual(village));
        assertTrue(restored.exploredBiomes().isEmpty());
        var sample = new SeedScanStore.RadarChunk(new BiomeObs(8, 8, 32), new byte[256]);
        sample.heights = "!".repeat(344);
        legacy.radar = List.of(sample);
        Files.writeString(path, json.toJson(legacy));
        restored = open(WORLD, 0);
        assertEquals(32, restored.exploredAt(0, 0).biomeId);
        assertEquals(-1, restored.surfaceAt(8, 8));
        assertTrue(restored.manual(village));
    }

    @Test
    void reconnectPreservesSolverInputsAndDoesNotPromoteRadarOnlyRecords() throws Exception {
        var before = open(WORLD, 0);
        before.addManualStructure(village);
        var data = before.snapshot(0);
        var meteorite = new SeedScanStore.Structure();
        meteorite.observation = StructureObs.ae2MeteoriteBlock(-202, 137, 801);
        meteorite.anchor = new BlockPos3(-202, 60, 137);
        var field = new SeedScanStore.Structure();
        field.observation = new StructureObs(StructureType.LOOTGAMES_DUNGEON, 4, 5);
        field.fieldOnly = true;
        field.game = LootGame.SUDOKU;
        data.structures.add(meteorite);
        data.structures.add(field);
        data.veins = List.of(vein);
        data.biomes = List.of(new BiomeObs(-8, 24, 129));
        data.dungeons = List.of(new DungeonObs(-12, 24, 17, 8, 9));
        data.chunks = List.of(-1234567890123456L, 8L);
        data.rwg2 = List.of(8L);
        before.restore(data);
        before.saveObservations(true);

        var after = open(WORLD, 0);
        assertEquals(2, after.getScannedChunkCount());
        assertEquals(2, after.getStructures().size());
        assertEquals(3, after.radarStructures().size());
        assertTrue(after.manual(village));
        assertEquals(51, after.getStructures().get(0).spacing);
        var ae2 = after.getStructures().get(1);
        assertFalse(after.manual(ae2));
        assertTrue(ae2.hasExactBlockPos);
        assertEquals(-202, ae2.blockX);
        assertEquals(801, ae2.spacing);
        assertEquals(60, after.anchor(ae2).y);
        assertEquals(LootGame.SUDOKU, after.lootGame(field.observation));
        assertEquals(129, after.getBiomes().get(0).biomeId);
        assertEquals(9, after.getDungeons().get(0).mossyCount);
        assertEquals(1, after.getTerrain().rwg2Chunks());
        assertEquals(48, after.getVein(0, -2, 1).matchedOreBlocks);
        assertEquals(33, after.getVein(0, -2, 1).observedMaxY);
        assertFalse(Files.readString(SeedScanStore.file(directory, WORLD, 0)).contains("example.invalid"));

        assertTrue(after.removeGtnhVein(vein));
        assertTrue(after.removeStructure(village));
        after.saveObservations(true);
        assertTrue(after.removeBiome(after.getBiomes().get(0)));
        after.saveObservations(true);
        var next = open(WORLD, 0);
        assertTrue(next.getGtnhVeins().isEmpty());
        assertEquals(List.of(ae2), next.getStructures());
        assertTrue(next.getBiomes().isEmpty());
    }

    @Test
    void clearingDuringBackgroundSaveCannotResurrectOldSamplesOrClearAnotherDimension() {
        var overworld = new GtnhSeedCracker();
        var scan = overworld.getScanner();
        scan.openObservations(directory, WORLD, 0);
        scan.addManualStructure(village);
        scan.saveObservations(false);
        var other = open(WORLD, -1);
        assertTrue(other.getStructures().isEmpty());
        other.addManualStructure(village);
        other.saveObservations(true);
        overworld.reset();
        assertFalse(Files.exists(SeedScanStore.file(directory, WORLD, 0)));
        assertTrue(open(WORLD, 0).getStructures().isEmpty());
        assertTrue(open(WORLD, -1).manual(village));
        assertTrue(open("mp:another.invalid", -1).getStructures().isEmpty());
        assertTrue(open("sp:example.invalid:25565", -1).getStructures().isEmpty());
        assertNull(SeedScanStore.file(directory, "mp:unknown", 0));
        assertNull(SeedScanStore.file(directory, "sp:default", 0));
    }

    @Test
    void newerArchiveIsNeverReplacedByAnOlderClient() throws Exception {
        var path = SeedScanStore.file(directory, WORLD, 0);
        String newer = "{\"version\":2,\"futureField\":true}";
        Files.writeString(path, newer);
        var scanner = open(WORLD, 0);
        scanner.addManualStructure(village);
        scanner.saveObservations(true);
        scanner.clear();
        scanner.saveObservations(true);
        assertEquals(newer, Files.readString(path));
    }

    @Test
    void disconnectFlushIncludesEditsMadeDuringThePeriodicSave() {
        var scanner = open(WORLD, 0);
        scanner.addManualStructure(village);
        scanner.saveObservations(false);
        var meteorite = StructureObs.ae2MeteoriteBlock(-202, 137, 801);
        scanner.addManualStructure(meteorite);
        assertTrue(scanner.removeStructure(village));
        scanner.saveObservations(true);
        assertEquals(List.of(meteorite), open(WORLD, 0).getStructures());
    }

    @Test
    void smallOresAndRockSamplesSurviveDirectJoinAndRemainScopedToTheOverworld() {
        String direct = "mp:example.invalid";
        var scanner = open(WORLD, 0);
        var data = scanner.snapshot(0);
        int[] grain = {14, 20, 9, 123};
        int[] edge = {24, 30, 17, 42};
        int[] rock = {-32, 33, 48, 8};
        data.grains = List.of(grain, edge, grain, new int[]{1600, 44, 16, 1}, new int[0]);
        data.rocks = List.of(rock, rock, new int[]{10, -1, 14, 8}, new int[]{10, 11, 12, 45});
        scanner.restore(data);
        scanner.saveObservations(true);

        var after = open(direct, 0);
        assertEquals(1, after.rockSamples());
        var restored = after.snapshot(0);
        assertEquals(2, restored.grains.size());
        assertArrayEquals(grain, restored.grains.get(0));
        assertArrayEquals(edge, restored.grains.get(1));
        assertArrayEquals(rock, restored.rocks.get(0));
        assertTrue(open(direct, -1).snapshot(-1).grains.isEmpty());
        assertEquals(0, open("mp:example.invalid:25566", 0).rockSamples());
        assertEquals(0, open("mp:another.invalid", 0).rockSamples());
        after.clear();
        after.saveObservations(true);
        assertFalse(Files.exists(SeedScanStore.file(directory, WORLD, 0)));
        assertTrue(open(direct, 0).snapshot(0).grains.isEmpty());
    }

    @Test
    void surfaceOilIsScopedDeduplicatedAndRemovableWithoutClearingTheOtherSamples() {
        var scanner = open(WORLD, 0);
        var data = scanner.snapshot(0);
        int[] p = {-216,83,-141,1};
        data.oilSprings = java.util.Arrays.asList(p, p, new int[]{-215,75,-140,0}, new int[]{-303,71,71,0},
                new int[]{3,-1,4,1}, new int[]{31,76,43,0}, new int[]{2,66,2,2}, null, new int[0]);
        scanner.restore(data);
        scanner.saveObservations(true);
        var spring = new OilSpringObs(-216,83,-141,true);
        var second = new OilSpringObs(-303,71,71,false);
        var resumed = open("mp:example.invalid", 0);
        assertEquals(List.of(spring,second), resumed.getOilSprings());
        assertEquals(2, resumed.naturalSamples().oil().matches(7097786));
        assertTrue(open(WORLD,-1).getOilSprings().isEmpty());
        assertTrue(open("mp:other.invalid",0).getOilSprings().isEmpty());
        assertTrue(resumed.removeOilSpring(spring));
        assertFalse(resumed.removeOilSpring(spring));
        assertEquals(1, resumed.naturalSamples().oil().size());
        resumed.addManualStructure(village);
        resumed.saveObservations(true);
        var after = open(WORLD,0);
        assertEquals(List.of(second),after.getOilSprings());
        assertTrue(after.manual(village));
        after.clear();
        after.saveObservations(true);
        assertTrue(open(WORLD,0).getOilSprings().isEmpty());
    }

    @Test
    void missingOrMalformedNewFieldsCannotInvalidateOlderStructureData() {
        var scanner = open(WORLD, 0);
        scanner.addManualStructure(village);
        var data = scanner.snapshot(0);
        data.rocks = null;
        data.oilSprings = null;
        data.grains = java.util.Arrays.asList(null, new int[]{1}, new int[]{12, -3, 12, 90});
        scanner.restore(data);
        scanner.saveObservations(true);
        var after = open(WORLD, 0);
        assertEquals(List.of(village), after.getStructures());
        assertTrue(after.snapshot(0).grains.isEmpty());
        assertTrue(after.getOilSprings().isEmpty());
        assertEquals(0, after.rockSamples());
    }

    @Test
    void invalidArchiveIsIsolatedWithoutPartiallyLoadingIt() throws Exception {
        var path = SeedScanStore.file(directory, WORLD, 0);
        Files.writeString(path, "{\"version\":1,\"structures\":[");
        var scanner = open(WORLD, 0);
        assertTrue(scanner.getStructures().isEmpty());
        scanner.addManualStructure(village);
        scanner.saveObservations(true);
        assertTrue(open(WORLD, 0).manual(village));
        try (var files = Files.list(directory)) {
            assertEquals(1, files.filter(file -> file.toString().contains(".invalid-")).count());
        }
    }
}
