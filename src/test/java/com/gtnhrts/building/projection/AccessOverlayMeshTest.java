package com.gtnhrts.building.projection;

import com.gtnhrts.building.projection.AccessOverlayMesh.Axis;
import com.gtnhrts.building.projection.AccessOverlayMesh.Face;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore.Region;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AccessOverlayMeshTest {
    @Test
    void drawerRowKeepsIndividualEntriesAndSplitsOnErase(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("storage.properties");
        StorageAccessConfig config = StorageAccessConfig.createIsolatedForTest(file.toFile());
        BlockPos3 first = new BlockPos3(-2666, 94, -3638);
        for (int i = 0; i < 8; i++) config.addWhitelistBlock(first.offset(i, 0, 0));
        config.renameMark(StorageAccessConfig.MarkList.STORAGE_ALLOW, first, null, "铁粉");
        byte[] before = Files.readAllBytes(file);
        int revision = config.getRevision();

        AccessOverlayMesh row = AccessOverlayMesh.build(config.getWhitelistPositions(), config.getWhitelistRegions());
        assertEquals(34, row.faces().size());
        // 沿 X 排成一行。垂直边和纵深边只能出现在两端。
        assertEquals(4, edges(row, Axis.X));
        assertEquals(4, edges(row, Axis.Y));
        assertEquals(32, edges(row, Axis.Z));
        assertEquals(8, config.getWhitelistPositions().size());
        assertTrue(config.getWhitelistRegions().isEmpty());
        assertEquals(revision, config.getRevision());
        assertArrayEquals(before, Files.readAllBytes(file));

        BlockPos3 gap = first.offset(3, 0, 0);
        assertTrue(config.clearStorageBlock(gap));
        StorageAccessConfig saved = StorageAccessConfig.createIsolatedForTest(file.toFile());
        assertEquals("铁粉", saved.blockLabel(StorageAccessConfig.MarkList.STORAGE_ALLOW, first));
        assertFalse(saved.isInStorageWhitelist(gap));
        assertEquals(7, saved.getWhitelistPositions().size());
        AccessOverlayMesh split = AccessOverlayMesh.build(saved.getWhitelistPositions(), saved.getWhitelistRegions());
        assertEquals(8, edges(split, Axis.X));
        assertEquals(8, edges(split, Axis.Y));
        assertEquals(28, edges(split, Axis.Z));
    }

    @Test
    void singleBlocksAndHugeRegionsShareFacesWithoutExpandingTheVolume() {
        BlockPos3 p = new BlockPos3(-1, 60, 0);
        Region same = new Region("重叠", -1, 60, 0, -1, 60, 0);
        Region next = new Region("相邻", 0, 60, 0, 0, 60, 0);
        Region huge = new Region("仓库", 1, 0, 0, 30000000, 255, 30000000);
        AccessOverlayMesh mesh = AccessOverlayMesh.build(Set.of(p), List.of(same, next, huge));
        assertTrue(mesh.faces().size() < 50);
        assertFalse(mesh.faces().stream().anyMatch(f -> f.normal() == Axis.X
                && Math.abs(f.plane() - 1) < 0.1 && covers(f, 60.5, 0.5)));
        assertEquals(6, AccessOverlayMesh.build(Set.of(), List.of(huge, huge)).faces().size());
    }

    @Test
    void cutInsideWarehouseDoesNotDrawSixSeparateFrames(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("storage.properties");
        StorageAccessConfig config = StorageAccessConfig.createIsolatedForTest(file.toFile());
        Region outer = new Region("整层", -2688, 84, -3648, -2657, 92, -3617);
        Region inner = new Region("禁取", -2672, 86, -3633, -2671, 86, -3632);
        config.addWhitelistRegion(outer);
        config.addBlacklistRegion(inner);
        assertEquals(6, config.getWhitelistRegions().size());
        byte[] before = Files.readAllBytes(file);
        int revision = config.getRevision();

        var overlay = AccessOverlayMesh.buildPair(config.getWhitelistPositions(), config.getWhitelistRegions(),
                config.getBlacklistPositions(), config.getBlacklistRegions());
        assertBox(overlay.allowed(), outer);
        assertBox(overlay.denied(), inner);
        assertEquals(revision, config.getRevision());
        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals(6, config.getWhitelistRegions().size());
        for (int x = outer.minX; x <= outer.maxX; x++) {
            for (int y = outer.minY; y <= outer.maxY; y++) {
                for (int z = outer.minZ; z <= outer.maxZ; z++) {
                    BlockPos3 p = new BlockPos3(x, y, z);
                    assertEquals(!inner.contains(p), config.isInStorageWhitelist(p));
                    assertEquals(inner.contains(p), config.isInStorageBlacklist(p));
                }
            }
        }
    }

    @Test
    void nestedMachineAllowListKeepsItsColorEvenWhenMarkedOneBlockAtATime(@TempDir Path dir) {
        StorageAccessConfig config = StorageAccessConfig.createIsolatedForTest(dir.resolve("machines.properties").toFile());
        config.addMachineRegion(MachineRule.BLACKLIST, "整层", new BlockPos3(0, 0, 0), new BlockPos3(6, 6, 6));
        for (int x = 2; x <= 4; x++) {
            for (int z = 2; z <= 4; z++) {
                BlockPos3 p = new BlockPos3(x, 3, z);
                config.addMachineRegion(MachineRule.WHITELIST, "单格", p, p);
            }
        }
        var mesh = AccessOverlayMesh.buildPair(
                config.machineMarks(MachineRule.WHITELIST), config.machineRegions(MachineRule.WHITELIST),
                config.machineMarks(MachineRule.BLACKLIST), config.machineRegions(MachineRule.BLACKLIST));
        assertBox(mesh.allowed(), new Region("单格合并", 2, 3, 2, 4, 3, 4));
        assertBox(mesh.denied(), new Region("整层", 0, 0, 0, 6, 6, 6));
    }

    @Test
    void twoCutsAndAnErasedCellKeepOnlyRealBoundaries(@TempDir Path dir) {
        StorageAccessConfig config = StorageAccessConfig.createIsolatedForTest(dir.resolve("cuts.properties").toFile());
        Region warehouse = new Region("仓库", 0, 0, 0, 12, 6, 9);
        config.addWhitelistRegion(warehouse);
        config.addBlacklistRegion(new Region("机器", 2, 2, 2, 4, 4, 4));
        BlockPos3 second = new BlockPos3(8, 2, 2);
        config.addBlacklistBlock(second);
        var mesh = AccessOverlayMesh.buildPair(config.getWhitelistPositions(), config.getWhitelistRegions(),
                config.getBlacklistPositions(), config.getBlacklistRegions());
        assertBox(mesh.allowed(), warehouse);
        assertTrue(mesh.denied().faces().stream().anyMatch(f -> f.normal() == Axis.X
                && f.plane() == 7.99 && covers(f, 2.5, 2.5)));
        assertTrue(config.clearStorageBlock(second));
        var cleared = AccessOverlayMesh.buildPair(config.getWhitelistPositions(), config.getWhitelistRegions(),
                config.getBlacklistPositions(), config.getBlacklistRegions());
        assertBox(cleared.denied(), new Region("机器", 2, 2, 2, 4, 4, 4));
        assertTrue(cleared.allowed().faces().stream().anyMatch(f -> f.normal() == Axis.X
                && f.plane() == 8.01 && covers(f, 2.5, 2.5)));
    }

    @Test
    void overlappingBoxesKeepOnlyTheSurfaceOfTheUnion() {
        var mesh = AccessOverlayMesh.build(Set.of(new BlockPos3(3, 0, 0)), List.of(
                new Region("左", -8, -2, -1, 4, 2, 1), new Region("右", 2, -2, -1, 8, 2, 1)));
        assertBox(mesh, new Region("合并", -8, -2, -1, 8, 2, 1));
    }

    private static boolean covers(Face face, double u, double v) {
        return face.u0() < u && face.u1() > u && face.v0() < v && face.v1() > v;
    }

    private static void assertBox(AccessOverlayMesh mesh, Region r) {
        int[] min = {r.minX, r.minY, r.minZ};
        int[] end = {r.maxX + 1, r.maxY + 1, r.maxZ + 1};
        for (Axis axis : Axis.values()) {
            int n = axis.ordinal(), u = (n + 1) % 3, v = (n + 2) % 3;
            double edgeLength = 0, area = 0;
            for (Face face : mesh.faces()) {
                if (face.normal() != axis) continue;
                assertTrue(face.plane() == min[n] - 0.01 || face.plane() == end[n] + 0.01, face::toString);
                if (face.bottomEdge()) assertEquals(min[v] - 0.01, face.v0(), 1e-8);
                if (face.topEdge()) assertEquals(end[v] + 0.01, face.v1(), 1e-8);
                double width = face.u1() - face.u0();
                if (face.bottomEdge()) edgeLength += width;
                if (face.topEdge()) edgeLength += width;
                area += width * (face.v1() - face.v0());
            }
            assertEquals(4 * (end[u] - min[u] + 0.02), edgeLength, 1e-7);
            assertEquals(2 * (end[u] - min[u] + 0.02) * (end[v] - min[v] + 0.02), area, 1e-7);
        }
    }

    @Test
    void holeHasItsOwnRimAndInsideCornersMeet() {
        Set<BlockPos3> ring = new HashSet<>();
        for (int x = 0; x < 3; x++) {
            for (int y = 0; y < 3; y++) {
                if (x != 1 || y != 1) ring.add(new BlockPos3(x, y, 0));
            }
        }
        AccessOverlayMesh mesh = AccessOverlayMesh.build(ring, List.of());
        assertEquals(32, mesh.faces().size());
        assertEquals(16, edges(mesh, Axis.X));
        assertEquals(8, edges(mesh, Axis.Y));
        assertEquals(16, edges(mesh, Axis.Z));
        Face inner = mesh.faces().stream().filter(f -> f.normal() == Axis.X && f.plane() == 1.01)
                .findFirst().orElseThrow();
        assertEquals(1.01, inner.u0(), 1e-8);
        assertEquals(1.99, inner.u1(), 1e-8);
    }

    @Test
    void allTwoByTwoByTwoShapesHideOnlyFlatSeams() {
        // 用棱周围的方块数独立核对三向轮廓。共面时无线，斜对时两条，凹凸角各一条。
        for (int mask = 0; mask < 256; mask++) {
            Set<BlockPos3> cells = new HashSet<>();
            for (int i = 0; i < 8; i++) {
                if ((mask & (1 << i)) != 0) cells.add(new BlockPos3(i & 1, (i >> 1) & 1, i >> 2));
            }
            AccessOverlayMesh mesh = AccessOverlayMesh.build(cells, List.of());
            assertEquals(cells.isEmpty(), mesh.isEmpty());
            for (Axis axis : Axis.values()) {
                int expected = 0;
                for (int n = 0; n <= 2; n++) {
                    for (int v = 0; v <= 2; v++) {
                        for (int u = 0; u < 2; u++) {
                            expected += edgeCount(cells, axis, n, u, v);
                        }
                    }
                }
                assertEquals(expected, edges(mesh, axis), "mask=" + mask + ", axis=" + axis);
            }
        }
    }

    private static int edgeCount(Set<BlockPos3> cells, Axis axis, int n, int u, int v) {
        Set<BlockPos3> around = new HashSet<>();
        for (int a = n - 1; a <= n; a++) {
            for (int b = v - 1; b <= v; b++) {
                BlockPos3 p = switch (axis) {
                    case X -> new BlockPos3(a, u, b);
                    case Y -> new BlockPos3(b, a, u);
                    case Z -> new BlockPos3(u, b, a);
                };
                if (cells.contains(p)) around.add(p);
            }
        }
        if (around.size() == 1 || around.size() == 3) return 1;
        if (around.size() != 2) return 0;
        var pair = around.iterator();
        return pair.next().manhattan(pair.next()) == 2 ? 2 : 0;
    }

    private static int edges(AccessOverlayMesh mesh, Axis normal) {
        return mesh.faces().stream().filter(f -> f.normal() == normal)
                .mapToInt(f -> (f.bottomEdge() ? 1 : 0) + (f.topEdge() ? 1 : 0)).sum();
    }
}
