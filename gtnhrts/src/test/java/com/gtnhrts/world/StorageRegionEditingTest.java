package com.gtnhrts.world;

import com.gtnhrts.world.PassiveBlacklistStore.Region;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class StorageRegionEditingTest {
    @TempDir Path dir;

    private File file() {
        return dir.resolve("storage.properties").toFile();
    }

    private StorageAccessConfig config() {
        return StorageAccessConfig.createIsolatedForTest(file());
    }

    @Test
    void togglingTheMiddleOfABoxClearsJustThatCellAcrossReload() {
        StorageAccessConfig c = config();
        BlockPos3 center = new BlockPos3(-4, 65, -8);
        c.addWhitelistRegion(new Region("机房", -3, 66, -7, -5, 64, -9));
        int before = c.getRevision();
        assertFalse(c.toggleWhitelistBlock(center));
        assertEquals(before + 1, c.getRevision());
        StorageAccessConfig saved = config();
        for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++) {
            BlockPos3 p = center.offset(x, y, z);
            assertEquals(!p.equals(center), saved.isInStorageWhitelist(p), p.toString());
            assertFalse(saved.isInStorageBlacklist(p));
        }
        assertTrue(saved.toggleWhitelistBlock(center));
        assertTrue(config().isInStorageWhitelist(center));
    }

    @Test
    void paintingASingleBlockReplacesTheOtherListInOneEdit() {
        StorageAccessConfig c = config();
        BlockPos3 p = new BlockPos3(5, 67, 3);
        c.addBlacklistBlock(p);
        int before = c.getRevision();
        assertTrue(c.toggleWhitelistBlock(p));
        assertEquals(before + 1, c.getRevision());
        assertFalse(c.isInStorageBlacklist(p));
        assertTrue(c.isInStorageWhitelist(p));
        c.addBlacklistBlock(p);
        assertFalse(c.isInStorageWhitelist(p));
        assertTrue(config().isInStorageBlacklist(p));
        assertFalse(c.toggleBlacklistBlock(p));
        assertFalse(c.isInStorageWhitelist(p));
        assertFalse(c.isInStorageBlacklist(p));
    }

    @Test
    void newestBoxOwnsOnlyItsIntersectionWithEarlierBoxesAndSingleBlocks() {
        StorageAccessConfig c = config();
        c.addWhitelistRegion(new Region("A", -2, 63, -2, 1, 66, 1));
        c.addWhitelistBlock(new BlockPos3(2, 66, 2));
        c.addBlacklistRegion(new Region("B", 0, 64, 0, 2, 67, 2));
        c.addWhitelistRegion(new Region("C", 1, 66, 1, 1, 65, 0));
        StorageAccessConfig saved = config();
        for (int x = -3; x <= 3; x++) for (int y = 62; y <= 68; y++) for (int z = -3; z <= 3; z++) {
            BlockPos3 p = new BlockPos3(x, y, z);
            boolean inA = -2 <= x && x <= 1 && 63 <= y && y <= 66 && -2 <= z && z <= 1;
            boolean inB = 0 <= x && x <= 2 && 64 <= y && y <= 67 && 0 <= z && z <= 2;
            boolean inC = x == 1 && 65 <= y && y <= 66 && 0 <= z && z <= 1;
            assertEquals(inC || inA && !inB, saved.isInStorageWhitelist(p), p.toString());
            assertEquals(inB && !inC, saved.isInStorageBlacklist(p), p.toString());
        }
    }

    @Test
    void oldOverlapsKeepTheBlacklistAndNeverReappearAfterClearing() throws IOException {
        String legacy = """
                mode=WHITELIST
                whitelistRegionCount=1
                whitelistRegion.0.box=1,64,2,8,64,2
                whitelistBlocks=1,64,2;7,64,2
                blacklistBlocks=1,64,2
                blacklistRegionCount=1
                blacklistRegion.0.box=6,64,2,7,64,2
                """;
        Files.writeString(file().toPath(), legacy);
        StorageAccessConfig c = config();
        assertEquals(legacy, Files.readString(file().toPath()));
        for (int x : new int[]{1, 6, 7}) {
            BlockPos3 p = new BlockPos3(x, 64, 2);
            assertTrue(c.isInStorageBlacklist(p));
            assertFalse(c.isInStorageWhitelist(p));
            assertFalse(c.isStorageReadable(p, p));
        }
        BlockPos3 p = new BlockPos3(7, 64, 2);
        c.removeBlacklistBlock(p);
        assertFalse(config().isInStorageBlacklist(p));
        assertFalse(config().isInStorageWhitelist(p));
        assertTrue(c.isInStorageBlacklist(p.offset(-1, 0, 0)));
        assertTrue(c.isInStorageWhitelist(p.offset(1, 0, 0)));
    }

    @Test
    void clearingAnExplicitMarkAndAllCoveringBoxesKeepsNeighborsAndTransferRules() {
        StorageAccessConfig c = config();
        BlockPos3 p = new BlockPos3(4, 63, 9);
        BlockPos3 other = p.offset(1, 0, 0);
        c.rememberChestPartner(p, other);
        c.setTransferMode(p, StorageAccessConfig.TransferMode.FETCH_ONLY);
        c.addBlacklistBlock(p);
        c.addBlacklistRegion(new Region("一层", 3, 63, 9, 5, 63, 9));
        c.addBlacklistRegion(new Region("竖列", 4, 62, 9, 4, 64, 9));
        int before = c.getRevision();
        assertTrue(c.clearStorageBlock(p));
        assertFalse(c.clearStorageBlock(p));
        assertFalse(c.clearStorageBlock(null));
        assertEquals(before + 1, c.getRevision());
        assertFalse(c.isInStorageBlacklist(p));
        assertFalse(c.isStorageReadable(p, p), "大箱子另一半仍然被拉黑");
        assertTrue(c.clearStorageBlock(other));
        assertTrue(c.isStorageReadable(p, p));
        assertFalse(c.isStorageWritable(p, p));
        StorageAccessConfig saved = config();
        assertTrue(saved.isInStorageBlacklist(p.offset(-1, 0, 0)));
        assertTrue(saved.isInStorageBlacklist(p.offset(0, -1, 0)));
        assertTrue(saved.isInStorageBlacklist(p.offset(0, 1, 0)));
        assertFalse(saved.isInStorageWhitelist(p));
        assertFalse(saved.isInStorageBlacklist(p));
        assertFalse(saved.getBlacklistPositions().contains(p));
        assertEquals(StorageAccessConfig.TransferMode.FETCH_ONLY, saved.transferMode(p));
        assertEquals(StorageAccessConfig.TransferMode.FETCH_ONLY, saved.transferMode(other));
    }

    @Test
    void fullyCoveredWhitelistDoesNotOpenNearbyStorageOrStationsInHybridMode() throws IOException {
        Files.writeString(file().toPath(), """
                mode=HYBRID
                whitelistBlocks=1,64,2
                blacklistBlocks=1,64,2
                """);
        StorageAccessConfig c = config();
        BlockPos3 p = new BlockPos3(1, 64, 2);
        BlockPos3 neighbor = p.offset(1, 0, 0);
        assertFalse(c.hasAnyWhitelistEntries());
        assertTrue(c.isWhitelistCovered());
        assertFalse(c.isStorageReadable(neighbor, p));
        assertFalse(c.isStationPermitted(neighbor, p));
        assertTrue(c.clearStorageBlock(p));
        c = config();
        assertFalse(c.isInStorageWhitelist(p));
        assertFalse(c.isStorageReadable(neighbor, p));
        c.clearWhitelist();
        assertTrue(c.isStorageReadable(neighbor, p), "主动清空白名单后恢复默认范围");
        assertTrue(c.isStationPermitted(neighbor, p));

        c.addWhitelistBlock(p);
        c.addBlacklistRegion(new Region("B", 1, 64, 2, 1, 64, 2));
        c = config();
        assertTrue(c.isWhitelistCovered());
        assertFalse(c.isStorageReadable(neighbor, p));
        c.setHybridIncludeInRange(true);
        assertTrue(c.isStorageReadable(neighbor, p));
        assertFalse(c.isStorageReadable(p, p));
        c.addWhitelistBlock(p);
        assertFalse(c.isWhitelistCovered());
        assertTrue(c.isStorageReadable(p, p));
    }

    @Test
    void cuttingHugeBoxesPreservesLabelsAndNeverExpandsToIndividualBlocks() {
        StorageAccessConfig c = config();
        int lo = Integer.MIN_VALUE, hi = Integer.MAX_VALUE;
        c.addWhitelistRegion(new Region("大仓库", lo, lo, lo, hi, hi, hi));
        BlockPos3 center = new BlockPos3(0, 0, 0);
        int before = c.getRevision();
        c.addWhitelistBlock(center);
        assertEquals(before, c.getRevision());
        assertTrue(c.clearStorageBlock(center));
        assertEquals(6, c.getWhitelistRegions().size());
        assertTrue(c.getWhitelistPositions().isEmpty());
        for (Region r : c.getWhitelistRegions()) assertEquals("大仓库", r.label);
        BlockPos3 low = new BlockPos3(lo, lo, lo);
        BlockPos3 high = new BlockPos3(hi, hi, hi);
        c.removeWhitelistBlock(low);
        c.removeWhitelistBlock(high);
        StorageAccessConfig saved = config();
        assertFalse(saved.isInStorageWhitelist(low));
        assertFalse(saved.isInStorageWhitelist(high));
        assertFalse(saved.isInStorageWhitelist(center));
        assertTrue(saved.isInStorageWhitelist(low.offset(0, 0, 1)));
        assertTrue(saved.isInStorageWhitelist(high.offset(0, 0, -1)));
        assertFalse(saved.removeWhitelistRegion(-1));
        assertFalse(saved.removeWhitelistRegion(saved.getWhitelistRegions().size()));
        assertTrue(saved.removeWhitelistRegion(0));
    }

    @Test
    void mixedEditsAndReloadsMatchAPerBlockReference() {
        StorageAccessConfig c = config();
        Random random = new Random(20261216);
        Map<BlockPos3, Boolean> expected = new HashMap<>();
        for (int i = 0; i < 120; i++) {
            BlockPos3 p = randomPos(random);
            BlockPos3 q = randomPos(random);
            boolean white = random.nextBoolean();
            switch (random.nextInt(4)) {
                case 0 -> {
                    Region box = new Region("区域", p.x, p.y, p.z, q.x, q.y, q.z);
                    if (white) c.addWhitelistRegion(box);
                    else c.addBlacklistRegion(box);
                    for (int x = box.minX; x <= box.maxX; x++)
                        for (int y = box.minY; y <= box.maxY; y++)
                            for (int z = box.minZ; z <= box.maxZ; z++)
                                expected.put(new BlockPos3(x, y, z), white);
                }
                case 1 -> {
                    if (white) c.addWhitelistBlock(p);
                    else c.addBlacklistBlock(p);
                    expected.put(p, white);
                }
                case 2 -> {
                    boolean add = !Boolean.valueOf(white).equals(expected.get(p));
                    assertEquals(add, white ? c.toggleWhitelistBlock(p) : c.toggleBlacklistBlock(p));
                    if (add) expected.put(p, white);
                    else expected.remove(p);
                }
                case 3 -> assertEquals(expected.remove(p) != null, c.clearStorageBlock(p));
            }
            if ((i + 1) % 10 == 0) c = config();
            for (int x = -2; x <= 2; x++) for (int y = 63; y <= 65; y++) for (int z = -2; z <= 2; z++) {
                BlockPos3 test = new BlockPos3(x, y, z);
                assertEquals(Boolean.TRUE.equals(expected.get(test)), c.isInStorageWhitelist(test), test::toString);
                assertEquals(Boolean.FALSE.equals(expected.get(test)), c.isInStorageBlacklist(test), test::toString);
            }
        }
    }

    private static BlockPos3 randomPos(Random random) {
        return new BlockPos3(random.nextInt(5) - 2, 63 + random.nextInt(3), random.nextInt(5) - 2);
    }
}
