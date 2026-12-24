package com.gtnhrts.features.mining.seedcracker;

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
