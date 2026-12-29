package com.gtnhrts.building.construction;

import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 排式布局（2026-12-23 规则）：无间隔机器排 + 管线排（供能机在最左）+ 3 格行距 + 机器抬到第二格。 */
class RowLayoutPlannerTest {
    private static final int FLOOR_Y = 64;
    private static final int MACHINE_Y = FLOOR_Y + 2;   // 第二格：下面一层（65）留空

    private static TestBuildWorld flat(int minX, int maxX, int minZ, int maxZ) {
        TestBuildWorld w = new TestBuildWorld();
        w.floor(minX, maxX, minZ, maxZ, FLOOR_Y);
        return w;
    }

    private static AreaBox box(int minX, int maxX, int minZ, int maxZ) {
        return new AreaBox(minX, 60, minZ, maxX, 75, maxZ);
    }

    private static BuildDevice device() {
        return BuildDeviceCatalog.get().byId("furnace");
    }

    @Test
    void southFacingMakesContiguousRowsOfEightWithSupplyLineInFront() {
        TestBuildWorld w = flat(0, 12, 0, 20);
        RowLayoutPlanner.Plan plan = RowLayoutPlanner.plan(box(0, 12, 0, 20), MACHINE_Y, device(), 10,
                ForgeDirection.SOUTH, w);
        assertTrue(plan.success(), plan.failureReason);
        assertEquals(2, plan.rows.size());
        assertEquals(10, plan.machineCount());

        RowLayoutPlanner.Row first = plan.rows.get(0);
        assertEquals(8, first.machines.size(), "第一排 8 台");
        assertEquals(1, first.machines.get(0).x);
        assertEquals(8, first.machines.get(7).x);
        for (BlockPos3 p : first.machines) {
            assertEquals(MACHINE_Y, p.y);
            assertEquals(1, p.z, "facing SOUTH → 机器排在管线排南边 1 格");
        }
        // 相邻无间隔
        for (int i = 1; i < first.machines.size(); i++) {
            assertEquals(1, first.machines.get(i).x - first.machines.get(i - 1).x);
        }
        // 供能机在最左；线在机器正上方（背面）一格
        assertEquals(new BlockPos3(0, MACHINE_Y, 0), first.supply);
        assertEquals(8, first.lines.size());
        assertEquals(new BlockPos3(1, MACHINE_Y, 0), first.lines.get(0));
        assertEquals(new BlockPos3(8, MACHINE_Y, 0), first.lines.get(7));

        RowLayoutPlanner.Row second = plan.rows.get(1);
        assertEquals(2, second.machines.size(), "第二排 2 台");
        assertEquals(6, second.machines.get(0).z, "机排间距 = 1(线) + 1(机) + 3(空) = 5");
        assertEquals(1, second.machines.get(0).x);
    }

    @Test
    void northFacingStartsFromTheSouthEdge() {
        TestBuildWorld w = flat(0, 12, 0, 20);
        RowLayoutPlanner.Plan plan = RowLayoutPlanner.plan(box(0, 12, 0, 20), MACHINE_Y, device(), 9,
                ForgeDirection.NORTH, w);
        assertTrue(plan.success(), plan.failureReason);
        assertEquals(19, plan.rows.get(0).machines.get(0).z, "管线排在 maxZ=20 → 机器在 19");
        assertEquals(20, plan.rows.get(0).supply.z);
        assertEquals(14, plan.rows.get(1).machines.get(0).z, "第二排 19-5=14");
    }

    @Test
    void eastFacingMakesRowsAlongZ() {
        TestBuildWorld w = flat(0, 20, 0, 12);
        RowLayoutPlanner.Plan plan = RowLayoutPlanner.plan(box(0, 20, 0, 12), MACHINE_Y, device(), 9,
                ForgeDirection.EAST, w);
        assertTrue(plan.success(), plan.failureReason);
        RowLayoutPlanner.Row first = plan.rows.get(0);
        assertEquals(new BlockPos3(0, MACHINE_Y, 0), first.supply);
        assertEquals(1, first.machines.get(0).x);
        assertEquals(1, first.machines.get(0).z);
        assertEquals(8, first.machines.get(7).z);
        assertEquals(6, plan.rows.get(1).machines.get(0).x);
    }

    @Test
    void tooLittleDepthFailsTheWholePlan() {
        TestBuildWorld w = flat(0, 12, 0, 5);
        RowLayoutPlanner.Plan plan = RowLayoutPlanner.plan(box(0, 12, 0, 5), MACHINE_Y, device(), 10,
                ForgeDirection.SOUTH, w);
        assertFalse(plan.success());
        assertTrue(plan.failureReason.contains("放不下"), plan.failureReason);
    }

    @Test
    void hopperSlotBelowMustStayAir() {
        TestBuildWorld w = flat(0, 12, 0, 20);
        w.solid(3, MACHINE_Y - 1, 1); // 占掉某一台正下方（漏斗位）
        RowLayoutPlanner.Plan plan = RowLayoutPlanner.plan(box(0, 12, 0, 20), MACHINE_Y, device(), 4,
                ForgeDirection.SOUTH, w);
        assertFalse(plan.success());
        assertTrue(plan.failureReason.contains("不可放"), plan.failureReason);
    }

    @Test
    void verticalFacingIsRejected() {
        TestBuildWorld w = flat(0, 12, 0, 20);
        RowLayoutPlanner.Plan plan = RowLayoutPlanner.plan(box(0, 12, 0, 20), MACHINE_Y, device(), 1,
                ForgeDirection.UP, w);
        assertFalse(plan.success());
        assertNotNull(plan.failureReason);
    }

    @Test
    void planFromSkipsOccupiedRowsForFreeRowSearch() {
        TestBuildWorld w = flat(0, 12, 0, 30);
        RowLayoutPlanner.Plan first = RowLayoutPlanner.plan(box(0, 12, 0, 30), MACHINE_Y, device(), 4,
                ForgeDirection.SOUTH, w);
        assertTrue(first.success(), first.failureReason);
        java.util.Set<BlockPos3> used = new java.util.HashSet<>();
        for (BlockPos3 p : first.rows.get(0).machines) used.add(p);
        for (BlockPos3 p : first.rows.get(0).lines) used.add(p);
        used.add(first.rows.get(0).supply);
        RowLayoutPlanner.Plan blocked = RowLayoutPlanner.planFrom(box(0, 12, 0, 30), MACHINE_Y, device(), 4,
                ForgeDirection.SOUTH, w, used, 8, 0);
        assertFalse(blocked.success(), "第 0 排已被占 → 从 0 排开始排不下");
        RowLayoutPlanner.Plan second = RowLayoutPlanner.planFrom(box(0, 12, 0, 30), MACHINE_Y, device(), 4,
                ForgeDirection.SOUTH, w, used, 8, 1);
        assertTrue(second.success(), second.failureReason);
        assertEquals(6, second.rows.get(0).machines.get(0).z, "跳过第 0 排 → 第 1 排（机排 z=6）");
        assertEquals(2, second.rows.get(0).index, "index 仍是按摆放顺序的 1-based 排号");
    }

    @Test
    void occupiedSupplyOrLineSlotFailsTheRow() {
        TestBuildWorld noSupply = flat(0, 12, 0, 20);
        noSupply.solid(0, MACHINE_Y, 0); // 供能机位被占
        RowLayoutPlanner.Plan p1 = RowLayoutPlanner.plan(box(0, 12, 0, 20), MACHINE_Y, device(), 2,
                ForgeDirection.SOUTH, noSupply);
        assertFalse(p1.success());
        assertTrue(p1.failureReason.contains("供能机位"), p1.failureReason);

        TestBuildWorld noLine = flat(0, 12, 0, 20);
        noLine.solid(2, MACHINE_Y, 0); // 第 2 台机器的背面线格被占
        RowLayoutPlanner.Plan p2 = RowLayoutPlanner.plan(box(0, 12, 0, 20), MACHINE_Y, device(), 2,
                ForgeDirection.SOUTH, noLine);
        assertFalse(p2.success());
        assertTrue(p2.failureReason.contains("管线格"), p2.failureReason);
    }

    @Test
    void maxStartRowMatchesRowGeometry() {
        assertEquals(3, RowLayoutPlanner.maxStartRow(box(0, 12, 0, 20), ForgeDirection.SOUTH),
                "深度 21 → 5r+2 ≤ 21 → r ≤ 3");
        assertEquals(0, RowLayoutPlanner.maxStartRow(box(0, 12, 0, 1), ForgeDirection.SOUTH));
    }

    @Test
    void narrowAreaGivesSmallerRows() {
        TestBuildWorld w = flat(0, 4, 0, 40);
        RowLayoutPlanner.Plan plan = RowLayoutPlanner.plan(box(0, 4, 0, 40), MACHINE_Y, device(), 7,
                ForgeDirection.SOUTH, w);
        assertTrue(plan.success(), plan.failureReason);
        assertEquals(2, plan.rows.size());
        assertEquals(4, plan.rows.get(0).machines.size(), "宽度 5 → 1 格供能机 + 4 台机器");
        assertEquals(3, plan.rows.get(1).machines.size());
    }

    @Test
    void rowCapacityIsFullRowGeometryAndLineDirectionIsRightwards() {
        assertEquals(8, RowLayoutPlanner.rowCapacity(box(0, 12, 0, 20), ForgeDirection.SOUTH, 8));
        assertEquals(4, RowLayoutPlanner.rowCapacity(box(0, 4, 0, 40), ForgeDirection.SOUTH, 8));
        assertEquals(0, RowLayoutPlanner.rowCapacity(box(0, 0, 0, 20), ForgeDirection.SOUTH, 8));
        // 机器朝 N/S 时管线排沿 X 从左往右（EAST）；朝 E/W 时管线排沿 Z（SOUTH）
        assertEquals(ForgeDirection.EAST, RowLayoutPlanner.lineDirection(ForgeDirection.SOUTH));
        assertEquals(ForgeDirection.EAST, RowLayoutPlanner.lineDirection(ForgeDirection.NORTH));
        assertEquals(ForgeDirection.SOUTH, RowLayoutPlanner.lineDirection(ForgeDirection.EAST));
        assertEquals(ForgeDirection.SOUTH, RowLayoutPlanner.lineDirection(ForgeDirection.WEST));
    }
}
