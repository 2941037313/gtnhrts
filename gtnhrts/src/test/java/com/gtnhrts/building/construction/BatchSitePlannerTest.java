package com.gtnhrts.building.construction;

import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S1 批量选址：一行 / 方阵、朝向一致、留通道；放不下时整体失败并给出原因。
 */
class BatchSitePlannerTest {
    private static final int Y = 64;

    private static AreaBox box(int minX, int maxX, int minZ, int maxZ) {
        return new AreaBox(minX, 60, minZ, maxX, 70, maxZ);
    }

    private static TestBuildWorld floor(int minX, int maxX, int minZ, int maxZ) {
        TestBuildWorld w = new TestBuildWorld();
        w.floor(minX, maxX, minZ, maxZ, Y - 1);
        return w;
    }

    private static BuildDevice furnace() {
        return BuildDeviceCatalog.get().byId("furnace");
    }

    private static int chebyshev(BlockPos3 a, BlockPos3 b) {
        return Math.max(Math.abs(a.x - b.x), Math.max(Math.abs(a.y - b.y), Math.abs(a.z - b.z)));
    }

    private static void assertSpaced(List<BuildOrder.Site> sites, int gap) {
        for (int i = 0; i < sites.size(); i++) {
            for (int j = i + 1; j < sites.size(); j++) {
                int d = chebyshev(sites.get(i).pos, sites.get(j).pos);
                assertTrue(d > gap, "sites " + sites.get(i) + " and " + sites.get(j) + " need a " + gap + "-block gap");
            }
        }
    }

    @Test
    void rowOfFiveFurnacesHasConsistentFacingAndLeavesAGap() {
        TestBuildWorld w = floor(0, 12, 0, 12);
        BlockPos3 origin = new BlockPos3(0, Y, 0);
        BatchSitePlanner.Selection sel = BatchSitePlanner.plan(box(0, 12, 0, 12), Y, furnace(), 5, origin, w,
                List.of(), SiteSelector.DEFAULT_SPACING, BatchSitePlanner.Layout.ROW);
        assertTrue(sel.success(), sel.failureReason);
        assertEquals(BatchSitePlanner.Layout.ROW, sel.usedLayout);
        assertEquals(5, sel.sites.size());

        // 一条直线：要么 X 相同，要么 Z 相同；相邻步长 = 1 格设备 + 1 格通道 = 2。
        boolean sameX = true, sameZ = true;
        for (BuildOrder.Site s : sel.sites) {
            assertEquals(Y, s.pos.y);
            sameX &= s.pos.x == sel.sites.get(0).pos.x;
            sameZ &= s.pos.z == sel.sites.get(0).pos.z;
        }
        assertTrue(sameX ^ sameZ, "five furnaces should sit in one straight row: " + sel.sites);
        for (int i = 1; i < sel.sites.size(); i++) {
            BlockPos3 a = sel.sites.get(i - 1).pos, b = sel.sites.get(i).pos;
            assertEquals(2, Math.abs(a.x - b.x) + Math.abs(a.z - b.z), "adjacent sites must be 2 apart (1 gap)");
        }
        assertSpaced(sel.sites, SiteSelector.DEFAULT_SPACING);

        // 朝向一致：所有位置面向玩家时用同一个朝向。
        for (BuildOrder.Site s : sel.sites) {
            assertEquals(sel.sites.get(0).facing, s.facing, "all devices in a batch must face the same way");
        }
        assertTrue(sel.sites.get(0).facing == ForgeDirection.NORTH || sel.sites.get(0).facing == ForgeDirection.SOUTH
                || sel.sites.get(0).facing == ForgeDirection.EAST || sel.sites.get(0).facing == ForgeDirection.WEST);
    }

    @Test
    void autoFallsBackToAGridWhenNoRowFits() {
        // 5x5 选区放 4 台：一行放不下（步长 2 需要 7 格），方阵 2x2 可以。
        TestBuildWorld w = floor(0, 4, 0, 4);
        BatchSitePlanner.Selection sel = BatchSitePlanner.plan(box(0, 4, 0, 4), Y, furnace(), 4,
                new BlockPos3(0, Y, 0), w, List.of(), SiteSelector.DEFAULT_SPACING, BatchSitePlanner.Layout.AUTO);
        assertTrue(sel.success(), sel.failureReason);
        assertEquals(BatchSitePlanner.Layout.GRID, sel.usedLayout);
        assertEquals(4, sel.sites.size());
        assertEquals(4, sel.sites.stream().map(s -> s.pos.x + "," + s.pos.z).distinct().count());
        long xs = sel.sites.stream().map(s -> s.pos.x).distinct().count();
        long zs = sel.sites.stream().map(s -> s.pos.z).distinct().count();
        assertEquals(2, xs, "2x2 grid: two columns");
        assertEquals(2, zs, "2x2 grid: two rows");
        assertSpaced(sel.sites, SiteSelector.DEFAULT_SPACING);
        for (BuildOrder.Site s : sel.sites) assertEquals(sel.sites.get(0).facing, s.facing);
    }

    @Test
    void gridArrangesSixInThreeByTwo() {
        TestBuildWorld w = floor(0, 8, 0, 8);
        BatchSitePlanner.Selection sel = BatchSitePlanner.plan(box(0, 8, 0, 8), Y, furnace(), 6,
                new BlockPos3(0, Y, 0), w, List.of(), SiteSelector.DEFAULT_SPACING, BatchSitePlanner.Layout.GRID);
        assertTrue(sel.success(), sel.failureReason);
        assertEquals(6, sel.sites.size());
        assertEquals(3, sel.sites.stream().map(s -> s.pos.x).distinct().count());
        assertEquals(2, sel.sites.stream().map(s -> s.pos.z).distinct().count());
        assertSpaced(sel.sites, SiteSelector.DEFAULT_SPACING);
    }

    @Test
    void tooManyForTheAreaFailsAsAWholeWithAReason() {
        TestBuildWorld w = floor(0, 4, 0, 4);
        BatchSitePlanner.Selection sel = BatchSitePlanner.plan(box(0, 4, 0, 4), Y, furnace(), 12,
                new BlockPos3(0, Y, 0), w, List.of(), SiteSelector.DEFAULT_SPACING, BatchSitePlanner.Layout.AUTO);
        assertFalse(sel.success());
        assertTrue(sel.sites.isEmpty(), "must not return a partial batch");
        assertNotNull(sel.failureReason);
        assertTrue(sel.failureReason.contains("/12") && sel.failureReason.contains("" + sel.bestFound),
                "failure should mention the shortfall: " + sel.failureReason);
        assertTrue(sel.bestFound > 0 && sel.bestFound < 12, "bestFound=" + sel.bestFound);
    }

    @Test
    void obstaclesAndAlreadyOccupiedCellsAreAvoided() {
        TestBuildWorld w = floor(0, 8, 0, 8);
        List<BlockPos3> obstacles = new ArrayList<>();
        obstacles.add(new BlockPos3(2, Y, 0)); // 挡住沿 X 的一行 → 必须另找排列
        BatchSitePlanner.Selection sel = BatchSitePlanner.plan(box(0, 8, 0, 8), Y, furnace(), 4,
                new BlockPos3(0, Y, 0), w, obstacles, 1, BatchSitePlanner.Layout.AUTO);
        assertTrue(sel.success(), sel.failureReason);
        for (BuildOrder.Site s : sel.sites) {
            assertFalse(obstacles.get(0).equals(s.pos), "must not pick the obstacle cell");
            assertTrue(chebyshev(obstacles.get(0), s.pos) > 1, "must keep 1-block spacing to obstacles");
        }
        assertEquals(4, Set.of(sel.sites.get(0).pos, sel.sites.get(1).pos, sel.sites.get(2).pos, sel.sites.get(3).pos).size());
    }

    @Test
    void missingSupportRejectsTheCandidate() {
        TestBuildWorld w = floor(0, 8, 0, 8);
        w.remove(4, Y - 1, 0); // 去掉一个支撑
        BatchSitePlanner.Selection sel = BatchSitePlanner.plan(box(0, 8, 0, 8), Y, furnace(), 5,
                new BlockPos3(0, Y, 0), w, List.of(), 1, BatchSitePlanner.Layout.ROW);
        assertTrue(sel.success(), sel.failureReason);
        for (BuildOrder.Site s : sel.sites) {
            assertFalse(s.pos.equals(new BlockPos3(4, Y, 0)), "a cell without support below must not be used");
        }
    }

    @Test
    void fixedFacingDeviceKeepsItsFacingAcrossTheBatch() {
        TestBuildWorld w = floor(0, 8, 0, 8);
        BuildDevice fixed = new BuildDevice("test_fixed", "Fixed", furnace().itemKey, "", null,
                1, 1, 1, true, BuildDevice.FacingPolicy.FIXED, ForgeDirection.EAST, true, "", 1);
        BatchSitePlanner.Selection sel = BatchSitePlanner.plan(box(0, 8, 0, 8), Y, fixed, 3,
                new BlockPos3(0, Y, 0), w, List.of(), 1, BatchSitePlanner.Layout.ROW);
        assertTrue(sel.success(), sel.failureReason);
        for (BuildOrder.Site s : sel.sites) assertEquals(ForgeDirection.EAST, s.facing);
    }
}
