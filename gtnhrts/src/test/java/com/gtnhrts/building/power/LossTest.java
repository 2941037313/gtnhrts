package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static com.gtnhrts.building.power.PowerTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 线损边界：恰好达标 / 差 1 EU/t、多安培、零线损、先低损线后高压线、欠压容忍开关。 */
class LossTest {
    private static PowerGrid line(BlockPos3 s, BlockPos3 t) {
        int maxX = Math.max(s.x, t.x) + 3;
        int minX = Math.min(s.x, t.x) - 3;
        int maxZ = Math.max(s.z, t.z) + 3;
        int minZ = Math.min(s.z, t.z) - 3;
        return openBox(minX, -2, minZ, maxX, 2, maxZ).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
    }

    private static PowerPlan plan(BlockPos3 t, PowerDemand d, CableCatalog cat) {
        BlockPos3 s = p(0, 0, 0);
        return PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), line(s, t),
                Collections.singletonList(source(s, 32, 4)), cat);
    }

    @Test
    void lossBoundaryExactPassesAndOneEutShortFails() {
        BlockPos3 s = p(0, 0, 0);
        // (4,0,0)：3 根线缆格 → 32 − 3×1 = 29 EU/t
        PowerPlan exact = plan(p(4, 0, 0), lv(p(4, 0, 0), 29), tinOnly());
        assertTrue(exact.feasible(), exact.toString());
        PowerRoute r = exact.routes.get(0);
        assertEquals(3, r.hops);
        assertEquals(29L, r.deliveredEuT);
        assertEquals(29L, r.euPerTick);
        assertTrue(r.meetsDemand());

        // 差 1 EU/t：30 EU/t 在该距离达不到 → TOO_LONG_LOSS，且不残留 routes
        PowerPlan shortByOne = plan(p(4, 0, 0), lv(p(4, 0, 0), 30), tinOnly());
        assertFalse(shortByOne.feasible());
        Shortage sh = shortByOne.primaryShortage();
        assertEquals(Shortage.Code.TOO_LONG_LOSS, sh.code);
        assertEquals(30L, sh.needed);
        assertEquals(s, sh.sourcePos);
        assertEquals(p(4, 0, 0), sh.sinkPos);
        assertTrue(shortByOne.routes.isEmpty());
        assertTrue(shortByOne.cellAmps.isEmpty());

        // 短 1 格：2 根线缆格 → 30 EU/t 恰好达标
        PowerPlan boundary = plan(p(3, 0, 0), lv(p(3, 0, 0), 30), tinOnly());
        assertTrue(boundary.feasible(), boundary.toString());
        assertEquals(30L, boundary.routes.get(0).deliveredEuT);
        assertEquals(2, boundary.routes.get(0).hops);
    }

    @Test
    void higherVoltageLowLossCableIsTriedAfterPreferredCableFailsLoss() {
        CableSpec lvLossy = new CableSpec("lv_lossy", 32, 1, 2, true);
        CableSpec mvLowLoss = new CableSpec("mv_lowloss", 128, 1, 1, true);
        CableCatalog cat = CableCatalog.of(Arrays.asList(mvLowLoss, lvLossy));
        BlockPos3 t = p(3, 0, 0);
        // 2 根线缆格。首选 lv_lossy（同压、线损 2）：32−4=28 <30 失败；换 mv_lowloss：32−2=30 达标
        PowerPlan plan = plan(t, lv(t, 30), cat);
        assertTrue(plan.feasible(), plan.toString());
        PowerRoute r = plan.routes.get(0);
        assertEquals("mv_lowloss", r.cableId);
        assertEquals(2, r.hops);
        assertEquals(30L, r.deliveredEuT);
    }

    @Test
    void zeroLossCableCarriesFullVoltageOverLongDistance() {
        CableSpec lossless = new CableSpec("superconductor", 32, 1, 0, true);
        BlockPos3 t = p(10, 0, 0);
        PowerPlan plan = plan(t, lv(t, 32), CableCatalog.of(Collections.singletonList(lossless)));
        assertTrue(plan.feasible(), plan.toString());
        PowerRoute r = plan.routes.get(0);
        assertEquals(9, r.hops);
        assertEquals(32L, r.deliveredEuT);
        assertEquals(32L, r.euPerTick);
    }

    @Test
    void multiAmpLossFormulaIsChecked() {
        CableSpec cable2 = new CableSpec("c2", 32, 2, 1, true);
        CableCatalog cat = CableCatalog.of(Collections.singletonList(cable2));
        // (3,0,0)：2 根线缆格 → 2×(32−2)=60 EU/t，恰好达标
        BlockPos3 t2 = p(3, 0, 0);
        PowerDemand twoA = PowerDemand.of(t2, "big", 1, 2, 60, false, "test");
        PowerPlan ok = plan(t2, twoA, cat);
        assertTrue(ok.feasible(), ok.toString());
        PowerRoute r = ok.routes.get(0);
        assertEquals(2, r.amps);
        assertEquals(2, r.hops);
        assertEquals(2L * (32L - 2L), r.deliveredEuT);
        assertEquals(60L, r.euPerTick);

        // (4,0,0)：3 根线缆格 → 2×(32−3)=58 < 60 → TOO_LONG_LOSS
        BlockPos3 t3 = p(4, 0, 0);
        PowerPlan denied = plan(t3, PowerDemand.of(t3, "big", 1, 2, 60, false, "test"), cat);
        assertFalse(denied.feasible());
        assertEquals(Shortage.Code.TOO_LONG_LOSS, denied.primaryShortage().code);
    }

    @Test
    void allowBrownoutKeepsRouteButFlagsShortfall() {
        BlockPos3 t = p(4, 0, 0);
        PowerDemand d = lv(t, 30);
        PowerGrid grid = line(p(0, 0, 0), t);
        BlockPos3 s = p(0, 0, 0);

        PowerPlanRequest normal = PowerPlanRequest.builder().addDemand(d).build();
        assertFalse(PowerPlanner.plan(normal, grid, Collections.singletonList(source(s, 32, 4)), tinOnly()).feasible());

        PowerPlanRequest brownout = PowerPlanRequest.builder().addDemand(d).allowBrownout(true).build();
        PowerPlan plan = PowerPlanner.plan(brownout, grid, Collections.singletonList(source(s, 32, 4)), tinOnly());
        assertTrue(plan.feasible(), "allowBrownout=true 时应允许建线，但 delivered < demand");
        PowerRoute r = plan.routes.get(0);
        assertEquals(29L, r.deliveredEuT);
        assertEquals(30L, r.euPerTick);
        assertFalse(r.meetsDemand());
        // 仍然受 maxRouteLength 限制
        PowerPlanRequest capped = PowerPlanRequest.builder().addDemand(d).allowBrownout(true).maxRouteLength(2).build();
        PowerPlan tooLong = PowerPlanner.plan(capped, grid, Collections.singletonList(source(s, 32, 4)), tinOnly());
        assertFalse(tooLong.feasible());
        assertEquals(Shortage.Code.ROUTE_TOO_LONG, tooLong.primaryShortage().code);
    }
}
