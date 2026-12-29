package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.building.power.PowerTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 选源与安培预算：安全系数、预占、外部预占、电压不符、不可用源、最近源优先/回退。 */
class SourceBudgetTest {
    @Test
    void fourAmpSourceAtEightyPercentFitsExactlyThreeOneAmpSinks() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3[] sinks = {p(4, 0, 0), p(0, 0, 4), p(-4, 0, 0), p(0, 0, -4)};
        PowerGrid.Builder b = openBox(-6, -2, -6, 6, 2, 6).set(s, PowerGrid.SOURCE);
        for (BlockPos3 t : sinks) b.set(t, PowerGrid.SINK);
        PowerGrid grid = b.build();
        List<SourceCandidate> srcs = Collections.singletonList(source(s, 32, 4));

        List<PowerDemand> three = new ArrayList<>();
        for (int i = 0; i < 3; i++) three.add(lv(sinks[i], 28));
        PowerPlan ok = PowerPlanner.plan(PowerPlanRequest.of(three), grid, srcs, tinOnly());
        assertTrue(ok.feasible(), ok.toString());
        assertEquals(3, ok.routes.size());
        assertEquals(Integer.valueOf(3), ok.ampReservations.get(s));
        for (PowerRoute r : ok.routes) assertEquals(1, r.amps);
        assertEquals(84L, ok.demandEuT);
        assertEquals(96L, ok.reservedEuT);

        // 第 4 台 1A：4A×0.8=3A 已占满 → SOURCE_AMPS（all-or-nothing：失败计划不带任何 routes）
        List<PowerDemand> four = new ArrayList<>(three);
        four.add(lv(sinks[3], 28));
        PowerPlan denied = PowerPlanner.plan(PowerPlanRequest.of(four), grid, srcs, tinOnly());
        assertFalse(denied.feasible());
        Shortage sh = denied.primaryShortage();
        assertEquals(Shortage.Code.SOURCE_AMPS, sh.code);
        assertEquals(1L, sh.needed);
        assertEquals(0L, sh.have);
        assertEquals(s, sh.sourcePos);
        // 等距同 EU/t：按 sink 坐标字典序 (POWER_ORDER) 规划，最后被处理的是 (4,0,0)
        assertEquals(sinks[0], sh.sinkPos);
        assertTrue(denied.routes.isEmpty());
        assertTrue(denied.ampReservations.isEmpty());

        // 安全系数 1.0 → 4A 全可用，4 台都过
        PowerPlan all = PowerPlanner.plan(PowerPlanRequest.builder().demands(four).ampSafety(1.0).build(),
                grid, srcs, tinOnly());
        assertTrue(all.feasible(), all.toString());
        assertEquals(4, all.routes.size());
        assertEquals(Integer.valueOf(4), all.ampReservations.get(s));
    }

    @Test
    void alreadyReservedAmpsFromOtherTicketsAreSubtracted() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        PowerDemand twoAmps = PowerDemand.of(t, "big", 1, 2, 60, false, "test");
        CableCatalog cat = CableCatalog.of(Collections.singletonList(COPPER4));

        PowerPlanRequest free = PowerPlanRequest.of(Collections.singletonList(twoAmps));
        PowerPlan ok = PowerPlanner.plan(free, grid, Collections.singletonList(source(s, 32, 4)), cat);
        assertTrue(ok.feasible(), ok.toString());
        assertEquals(2, ok.routes.get(0).amps);
        assertEquals(60L, ok.routes.get(0).deliveredEuT);

        Map<BlockPos3, Integer> external = Collections.singletonMap(s, 2);
        PowerPlanRequest squeezed = PowerPlanRequest.builder().addDemand(twoAmps)
                .alreadyReservedAmps(external).build();
        PowerPlan denied = PowerPlanner.plan(squeezed, grid, Collections.singletonList(source(s, 32, 4)), cat);
        assertFalse(denied.feasible());
        assertEquals(Shortage.Code.SOURCE_AMPS, denied.primaryShortage().code);
        assertEquals(2L, denied.primaryShortage().needed);
        assertEquals(1L, denied.primaryShortage().have, "usable 3A − external 2A = 1A");
        assertTrue(denied.routes.isEmpty());

        // 当外部预占 ≤2A 仍要留出安全系数：4A×0.8=3A，预占 1A 后剩 2A，正好够
        PowerPlanRequest justEnough = PowerPlanRequest.builder().addDemand(twoAmps)
                .alreadyReservedAmps(Collections.singletonMap(s, 1)).build();
        PowerPlan ok2 = PowerPlanner.plan(justEnough, grid, Collections.singletonList(source(s, 32, 4)), cat);
        assertTrue(ok2.feasible(), ok2.toString());
        assertEquals(Integer.valueOf(2), ok2.ampReservations.get(s), "reservation only counts this plan's amps");
    }

    @Test
    void voltageMismatchIsClassifiedNotSilentlyConnected() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();

        PowerPlan high = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(lv(t, 20))), grid,
                Collections.singletonList(source(s, 512, 1)), tinOnly());
        assertFalse(high.feasible());
        assertEquals(Shortage.Code.NEEDS_TRANSFORMER, high.primaryShortage().code,
                "HV 源不能直连 LV 机器（会炸机），MVP 只报需变压器");

        PowerPlan low = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(lv(t, 20))), grid,
                Collections.singletonList(source(s, 8, 4)), tinOnly());
        assertFalse(low.feasible());
        assertEquals(Shortage.Code.SOURCE_VOLTAGE_LOW, low.primaryShortage().code);

        PowerPlan none = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(lv(t, 20))), grid,
                Collections.<SourceCandidate>emptyList(), tinOnly());
        assertFalse(none.feasible());
        assertEquals(Shortage.Code.NO_SOURCE, none.primaryShortage().code);

        // HV+ULV 都有但没有同压源：高电压优先报 NEEDS_TRANSFORMER
        PowerPlan mixed = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(lv(t, 20))), grid,
                Arrays.asList(source(s, 512, 1), source(p(1, 0, 0), 8, 4)), tinOnly());
        assertEquals(Shortage.Code.NEEDS_TRANSFORMER, mixed.primaryShortage().code);
    }

    @Test
    void unavailableSourcesAreIgnored() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        PowerDemand d = lv(t, 28);

        // 没在烧、内部也没存电的发电机不算候选
        SourceCandidate idleEmpty = SourceCandidate.of(s, SourceCandidate.Kind.GENERATOR, 32, 4, 0, false, false);
        assertFalse(idleEmpty.available());
        PowerPlan a = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), grid,
                Collections.singletonList(idleEmpty), tinOnly());
        assertFalse(a.feasible());
        assertEquals(Shortage.Code.NO_SOURCE, a.primaryShortage().code);

        // 电池缓冲存量不足 1A×V
        PowerPlan b = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), grid,
                Collections.singletonList(SourceCandidate.battery(s, 32, 1, 16)), tinOnly());
        assertFalse(b.feasible());
        assertEquals(Shortage.Code.NO_SOURCE, b.primaryShortage().code);

        // 存量够 1A → 可用（estimating 标注由 UI 负责）
        PowerPlan c = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), grid,
                Collections.singletonList(SourceCandidate.battery(s, 32, 1, 32)), tinOnly());
        assertTrue(c.feasible(), c.toString());
        assertEquals(s, c.routes.get(0).sourcePos);
        assertEquals(32L, c.reservedEuT);
    }

    @Test
    void nearerSourceWinsAndGeneratorBeatsBatteryAtEqualDistance() {
        BlockPos3 t = p(4, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 8, 2, 6).set(t, PowerGrid.SINK)
                .set(p(0, 0, 0), PowerGrid.SOURCE).set(p(4, 0, 4), PowerGrid.SOURCE)
                .set(p(4, 0, 3), PowerGrid.SOURCE).build();
        PowerDemand d = lv(t, 20);

        // A=(0,0,0) 距离 4；B=(4,0,4) 距离 4；C=(4,0,3) 距离 3 → 最近优先 C
        SourceCandidate a = source(p(0, 0, 0), 32, 4);
        SourceCandidate b = source(p(4, 0, 4), 32, 4);
        SourceCandidate c = source(p(4, 0, 3), 32, 4);
        PowerPlan nearest = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), grid,
                Arrays.asList(a, b, c), tinOnly());
        assertTrue(nearest.feasible(), nearest.toString());
        assertEquals(c.pos, nearest.routes.get(0).sourcePos);
        assertNull(nearest.ampReservations.get(a.pos));
        assertNull(nearest.ampReservations.get(b.pos));
        assertEquals(Integer.valueOf(1), nearest.ampReservations.get(c.pos));

        // 等距时发电机优先于电池缓冲（即使电池有电）
        SourceCandidate batteryB = SourceCandidate.battery(p(4, 0, 4), 32, 4, 10_000);
        PowerPlan genFirst = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), grid,
                Arrays.asList(batteryB, a), tinOnly());
        assertTrue(genFirst.feasible(), genFirst.toString());
        assertEquals(a.pos, genFirst.routes.get(0).sourcePos);
        assertEquals(1, genFirst.ampReservations.size());
    }

    @Test
    void blockedNearestSourceFallsBackToNextCandidate() {
        BlockPos3 t = p(4, 0, 0);
        BlockPos3 s1 = p(0, 0, 0);
        BlockPos3 s2 = p(4, 0, 4);
        PowerGrid.Builder b = openBox(-2, -2, -2, 8, 2, 6).set(t, PowerGrid.SINK)
                .set(s1, PowerGrid.SOURCE).set(s2, PowerGrid.SOURCE);
        for (int d = 0; d < 6; d++) b.set(PowerDirs.offset(s1, d), PowerGrid.BLOCKED);
        PowerGrid grid = b.build();
        PowerDemand d = lv(t, 20);

        PowerPlan plan = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), grid,
                Arrays.asList(source(s1, 32, 4), source(s2, 32, 4)), tinOnly());
        assertTrue(plan.feasible(), plan.toString());
        assertEquals(s2, plan.routes.get(0).sourcePos);
        assertEquals(Integer.valueOf(1), plan.ampReservations.get(s2));
        assertNull(plan.ampReservations.get(s1));
    }
}
