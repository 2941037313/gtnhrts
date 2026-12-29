package com.gtnhrts.building.projection;

import com.gtnhrts.building.projection.AccessOverlayMesh.Axis;
import com.gtnhrts.building.projection.AccessOverlayMesh.Face;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore.Region;
import com.gtnhrts.world.StorageAccessConfig;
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
    void singletonBoxesJoinOnceAndLargeRegionsStayIntact() {
        BlockPos3 p = new BlockPos3(-1, 60, 0);
        Region same = new Region("重叠", -1, 60, 0, -1, 60, 0);
        Region next = new Region("相邻", 0, 60, 0, 0, 60, 0);
        Region huge = new Region("仓库", 1, 0, 0, 30000000, 255, 30000000);
        AccessOverlayMesh mesh = AccessOverlayMesh.build(Set.of(p), List.of(same, next, huge));
        assertEquals(List.of(huge), mesh.boxes());
        assertEquals(10, mesh.faces().size());
        assertEquals(4, edges(mesh, Axis.X));
        assertEquals(4, edges(mesh, Axis.Y));
        assertEquals(8, edges(mesh, Axis.Z));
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
