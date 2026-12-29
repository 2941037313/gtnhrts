package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.gtnhrts.building.power.PowerTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 共享干线：同源同树可复用并叠加电流、干线规格自动升级到足够安培、异源/异树不复用且不 6-邻接、
 * 关闭共享后窄走廊走不通。
 */
class TrunkShareTest {
    private static final BlockPos3 S = p(0, 0, 0);
    private static final BlockPos3 A = p(0, 0, 9);
    private static final BlockPos3 B = p(-2, 0, 8);
    private static final BlockPos3 C = p(2, 0, 8);

    /**
     * 2D（y=0）地图：z=1..6 只有 x=0 一条 1 格宽走廊；z=7..10 是 x∈[-3,3] 的大厅。
     * 源 S 在走廊口，三个 sink 都在大厅里 —— 所有 route 必须共用走廊。
     */
    private static PowerGrid corridor() {
        PowerGrid.Builder b = PowerGrid.box(-3, 0, 0, 3, 0, 10).fill(PowerGrid.BLOCKED);
        for (int z = 1; z <= 10; z++) b.open(0, 0, z);
        for (int x = -3; x <= 3; x++) {
            for (int z = 7; z <= 10; z++) b.open(x, 0, z);
        }
        b.set(S, PowerGrid.SOURCE).set(A, PowerGrid.SINK).set(B, PowerGrid.SINK).set(C, PowerGrid.SINK);
        return b.build();
    }

    private static List<PowerDemand> threeDemands() {
        return Arrays.asList(lv(A, 20), lv(B, 20), lv(C, 20));
    }

    private static List<SourceCandidate> oneSource() {
        return Collections.singletonList(source(S, 32, 4));
    }

    @Test
    void threeSinksShareOneTrunkAndTrunkCableIsUpgradedToCarrySummedAmps() {
        PowerPlan plan = PowerPlanner.plan(PowerPlanRequest.of(threeDemands()), corridor(), oneSource(),
                tinAndCopper4());

        assertTrue(plan.feasible(), plan.toString());
        assertEquals(3, plan.routes.size());
        // 首选 1A 锡线无法承载 3 条 route 的走廊干线 → 整棵树升级为 4A 铜线（不能 1A 线硬挤 3A）
        for (PowerRoute r : plan.routes) {
            assertEquals("copper:cableGt04", r.cableId);
            assertTrue(r.sharesTrunk, "all three routes share the corridor trunk: " + r);
            assertEquals(1, r.amps);
            assertTrue(r.meetsDemand(), r.toString());
            assertEquals(PowerMath.deliveredEuT(r.amps, 32, r.hops, 1), r.deliveredEuT);
            assertEquals(S, r.sourcePos);
        }
        // 干线电流叠加：走廊格 3A、A 独占的末端格 1A
        assertEquals(Integer.valueOf(3), plan.cellAmps.get(p(0, 0, 1)));
        assertEquals(Integer.valueOf(3), plan.cellAmps.get(p(0, 0, 4)));
        assertEquals(Integer.valueOf(3), plan.cellAmps.get(p(0, 0, 7)));
        // 每个规划格都是同一个线缆 id；itemNeeds 按去重后的格数统计
        for (BlockPos3 cell : plan.allCableCells()) assertEquals("copper:cableGt04", plan.cellCableIds.get(cell));
        assertEquals(1, plan.itemNeeds.size());
        assertEquals(11, plan.cableCount());
        assertEquals(Integer.valueOf(11), plan.itemNeeds.get("copper:cableGt04"));
        assertEquals(Collections.singletonMap("copper:cableGt04", 11), plan.itemNeeds);
        // 4A 线在每条干线格上的叠加电流都不超过额定
        CableSpec copper4 = COPPER4;
        for (BlockPos3 cell : plan.allCableCells()) {
            assertTrue(plan.cellAmps.get(cell) <= copper4.maxAmps, "cell " + cell + " overloaded");
            assertTrue(copper4.voltage >= 32);
        }
        assertEquals(Integer.valueOf(3), plan.ampReservations.get(S));
        assertEquals(60L, plan.demandEuT);
        assertEquals(96L, plan.reservedEuT);
        // 分叉格 (0,0,7) 的 faceMask 取所有经过该格 route 的并集
        int union = 0;
        for (PowerRoute r : plan.routes) {
            for (int i = 0; i < r.cells.size(); i++) {
                if (r.cells.get(i).equals(p(0, 0, 7))) union |= r.faceMask[i];
            }
        }
        assertEquals(union, plan.faceMaskAt(p(0, 0, 7)));
        assertTrue(PowerDirs.allows(union, PowerDirs.NORTH), "toward source side");
        assertTrue(PowerDirs.allows(union, PowerDirs.SOUTH), "toward hall/sink");
    }

    @Test
    void disablingTrunkShareMakesTheNarrowCorridorUnsatisfiable() {
        PowerPlanRequest req = PowerPlanRequest.builder().demands(threeDemands()).allowTrunkShare(false).build();
        PowerPlan denied = PowerPlanner.plan(req, corridor(), oneSource(), tinAndCopper4());
        assertFalse(denied.feasible(), "没有共享干线时第二台 sink 不能穿过已被占用的 1 格宽走廊");
        assertEquals(Shortage.Code.NO_ROUTE, denied.primaryShortage().code);
        assertTrue(denied.routes.isEmpty(), "all-or-nothing");
        assertTrue(denied.cellAmps.isEmpty());
    }

    @Test
    void stockShortageOnTrunkCableIsAWarningOnly() {
        CableCatalog withStock = tinAndCopper4().withStock(Collections.singletonMap("copper:cableGt04", 5));
        PowerPlan plan = PowerPlanner.plan(PowerPlanRequest.of(threeDemands()), corridor(), oneSource(), withStock);
        assertTrue(plan.feasible(), plan.toString());
        assertEquals(11, plan.cableCount());
        assertEquals(1, plan.warnings().size());
        Shortage warn = plan.warnings().get(0);
        assertEquals(Shortage.Code.CABLE_STOCK, warn.code);
        assertEquals(11L, warn.needed);
        assertEquals(5L, warn.have);
        assertTrue(plan.blockingShortages().isEmpty());
    }

    @Test
    void differentSourceTreeIsNeitherReusedNorTouched() {
        // 2 格宽走廊（x∈{0,1}, z=1..9）；两个源并排在走廊口，两个 sink 在走廊尽头
        BlockPos3 s1 = p(0, 0, 0);
        BlockPos3 s2 = p(1, 0, 0);
        BlockPos3 a = p(1, 0, 9);
        BlockPos3 b = p(0, 0, 9);
        PowerGrid.Builder gb = PowerGrid.box(0, 0, 0, 1, 0, 9).fill(PowerGrid.BLOCKED);
        for (int x = 0; x <= 1; x++) {
            for (int z = 1; z <= 9; z++) gb.open(x, 0, z);
        }
        gb.set(s1, PowerGrid.SOURCE).set(s2, PowerGrid.SOURCE).set(a, PowerGrid.SINK).set(b, PowerGrid.SINK);
        PowerGrid grid = gb.build();

        PowerPlan plan = PowerPlanner.plan(PowerPlanRequest.of(Arrays.asList(lv(a, 20), lv(b, 20))), grid,
                Arrays.asList(source(s1, 32, 4), source(s2, 32, 4)), tinAndCopper4());
        assertTrue(plan.feasible(), plan.toString());
        assertEquals(2, plan.routes.size());
        // S2 的独立新树在 2 格宽走廊里每一步都贴着 S1 已规划的线 → 邻接禁区 → 失败；
        // 最终由 S1 的树用 4A 线同时供给两台（而不是 S2 复用/贴靠 S1 的格子）。
        for (PowerRoute r : plan.routes) {
            assertEquals(s1, r.sourcePos);
            assertEquals("copper:cableGt04", r.cableId);
            assertTrue(r.sharesTrunk);
        }
        assertNull(plan.ampReservations.get(s2));
        assertEquals(Integer.valueOf(2), plan.ampReservations.get(s1));
        assertEquals(Integer.valueOf(2), plan.cellAmps.get(p(0, 0, 1)));
        assertEquals(Integer.valueOf(2), plan.cellAmps.get(p(0, 0, 8)));
        assertEquals(Integer.valueOf(1), plan.cellAmps.get(p(1, 0, 8)), "branch to sink a");
        assertEquals(9, plan.cableCount());
    }
}
