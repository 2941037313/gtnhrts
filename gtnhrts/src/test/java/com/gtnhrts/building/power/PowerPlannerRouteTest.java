package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.gtnhrts.building.power.PowerTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PowerPlanner 主流程：L 形/A*、障碍、未加载、tie-break、上限、输出面、边界面、输入不被修改。 */
class PowerPlannerRouteTest {
    private static PowerPlan planOne(PowerDemand d, PowerGrid grid, List<SourceCandidate> sources, CableCatalog cat) {
        return PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), grid, sources, cat);
    }

    private static void assertChain(BlockPos3 source, List<BlockPos3> cells, BlockPos3 sink) {
        assertFalse(cells.isEmpty(), "at least one cable cell");
        assertEquals(1, cells.get(0).manhattan(source), "first cable cell adjacent to source");
        assertEquals(1, cells.get(cells.size() - 1).manhattan(sink), "last cable cell adjacent to sink");
        for (int i = 0; i < cells.size(); i++) {
            for (int j = 0; j < i; j++) {
                assertNotEquals(cells.get(i), cells.get(j), "cable path must not repeat cells");
            }
            if (i > 0) assertEquals(1, cells.get(i - 1).manhattan(cells.get(i)), "cells must be 6-adjacent");
        }
    }

    @Test
    void straightLineUsesLShapeAndFillsFaceMasks() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        PowerPlan plan = planOne(lv(t, 30), grid, Collections.singletonList(source(s, 32, 4)), tinOnly());

        assertTrue(plan.feasible(), plan.toString());
        assertEquals(1, plan.routes.size());
        PowerRoute r = plan.routes.get(0);
        assertEquals(Arrays.asList(p(1, 0, 0), p(2, 0, 0)), r.cells);
        assertEquals(2, r.hops);
        assertEquals(30L, r.deliveredEuT);
        assertEquals("tin:cableGt01", r.cableId);
        assertEquals(1, r.amps);
        assertEquals(30L, r.euPerTick);
        assertEquals(32, r.voltage);
        assertFalse(r.sharesTrunk);
        assertTrue(r.meetsDemand());
        assertEquals(s, r.sourcePos);
        assertEquals(t, r.sinkPos);
        assertEquals(PowerDirs.EAST, r.sourceSide);
        assertEquals(PowerDirs.WEST, r.sinkSide);
        int westEast = PowerDirs.bit(PowerDirs.WEST) | PowerDirs.bit(PowerDirs.EAST);
        assertEquals(westEast, r.faceMask[0]);
        assertEquals(westEast, r.faceMask[1]);
        assertEquals(westEast, plan.faceMaskAt(p(1, 0, 0)));
        assertEquals(westEast, plan.faceMaskAt(p(2, 0, 0)));
        assertEquals(0, plan.faceMaskAt(p(0, 0, 0)));

        assertEquals(Collections.singletonMap("tin:cableGt01", 2), plan.itemNeeds);
        assertEquals(Integer.valueOf(1), plan.ampReservations.get(s));
        assertEquals(1, plan.ampReservations.size());
        assertEquals(30L, plan.demandEuT);
        assertEquals(32L, plan.reservedEuT);
        assertEquals(1, plan.maxTier);
        assertEquals(Integer.valueOf(1), plan.cellAmps.get(p(1, 0, 0)));
        assertEquals("tin:cableGt01", plan.cellCableIds.get(p(2, 0, 0)));
        assertEquals(2, plan.cableCount());
        assertEquals(2, plan.allCableCells().size());
        assertTrue(plan.shortages.isEmpty());
        assertEquals(Arrays.asList(p(1, 0, 0), p(2, 0, 0)), plan.cellsForCable("tin:cableGt01"));
    }

    @Test
    void lShapeForTwoAxisDisplacementHasManhattanMinusOneCells() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 2);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 5).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        PowerPlan plan = planOne(lv(t, 28), grid, Collections.singletonList(source(s, 32, 4)), tinOnly());

        assertTrue(plan.feasible(), plan.toString());
        PowerRoute r = plan.routes.get(0);
        assertEquals(s.manhattan(t) - 1, r.hops);
        assertEquals(4, r.hops);
        assertEquals(4, r.cells.size());
        assertEquals(28L, r.deliveredEuT);
        assertChain(s, r.cells, t);
        // 每格 faceMask 恰好指向路径前后邻格（首格指源、末格指汇）
        for (int i = 0; i < r.cells.size(); i++) {
            BlockPos3 c = r.cells.get(i);
            BlockPos3 prev = i == 0 ? s : r.cells.get(i - 1);
            BlockPos3 next = i == r.cells.size() - 1 ? t : r.cells.get(i + 1);
            int expected = PowerDirs.bit(PowerDirs.directionFromTo(c, prev))
                    | PowerDirs.bit(PowerDirs.directionFromTo(c, next));
            assertEquals(expected, r.faceMask[i], "faceMask[" + i + "]");
            assertEquals(expected, plan.faceMaskAt(c));
        }
        assertEquals(2, PowerDirs.countBits(r.faceMask[0]), "straight end cells connect 2 faces");
    }

    @Test
    void blockedStraightPathIsDetouredByAStar() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(4, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK)
                .block(2, 0, 0).build();
        PowerPlanRequest req = PowerPlanRequest.builder().addDemand(lv(t, 27)).preferLShape(false).build();
        PowerPlan plan = PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)), tinOnly());

        assertTrue(plan.feasible(), plan.toString());
        PowerRoute r = plan.routes.get(0);
        assertFalse(r.cells.contains(p(2, 0, 0)), "must not route through a blocked cell");
        assertEquals(5, r.hops);
        assertEquals(27L, r.deliveredEuT);
        assertChain(s, r.cells, t);
    }

    @Test
    void surroundedSinkReportsNoRouteAndEmptyPlan() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(4, 0, 0);
        PowerGrid.Builder b = openBox(-2, -2, -2, 7, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK);
        for (int d = 0; d < 6; d++) b.set(PowerDirs.offset(t, d), PowerGrid.BLOCKED);
        PowerPlan plan = planOne(lv(t, 20), b.build(), Collections.singletonList(source(s, 32, 4)), tinOnly());

        assertFalse(plan.feasible());
        assertEquals(Shortage.Code.NO_ROUTE, plan.primaryShortage().code);
        assertEquals(t, plan.primaryShortage().sinkPos);
        assertTrue(plan.routes.isEmpty());
        assertTrue(plan.cellAmps.isEmpty());
        assertTrue(plan.itemNeeds.isEmpty());
        assertTrue(plan.ampReservations.isEmpty());
        assertEquals(0L, plan.reservedEuT);
        assertEquals(20L, plan.demandEuT);
        assertEquals(1, plan.maxTier);
        assertSame(plan.primaryShortage(), plan.blockingShortages().get(0));
    }

    @Test
    void unloadedBarrierAndUnloadedEndpointReportUnloaded() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(4, 0, 0);
        PowerGrid.Builder b = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK);
        for (int y = -2; y <= 2; y++) {
            for (int z = -2; z <= 2; z++) b.set(2, y, z, PowerGrid.UNLOADED);
        }
        PowerPlan plan = planOne(lv(t, 20), b.build(), Collections.singletonList(source(s, 32, 4)), tinOnly());
        assertFalse(plan.feasible());
        assertEquals(Shortage.Code.UNLOADED, plan.primaryShortage().code);
        assertTrue(plan.routes.isEmpty());

        // sink 自身所在格未加载
        PowerGrid sinkUnloaded = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.UNLOADED).build();
        PowerPlan p2 = planOne(lv(t, 20), sinkUnloaded, Collections.singletonList(source(s, 32, 4)), tinOnly());
        assertEquals(Shortage.Code.UNLOADED, p2.primaryShortage().code);

        // source 自身所在格未加载
        PowerGrid srcUnloaded = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.UNLOADED).set(t, PowerGrid.SINK).build();
        PowerPlan p3 = planOne(lv(t, 20), srcUnloaded, Collections.singletonList(source(s, 32, 4)), tinOnly());
        assertEquals(Shortage.Code.UNLOADED, p3.primaryShortage().code);
    }

    @Test
    void tieBreakIsDeterministicAndIndependentOfSourceListOrder() {
        BlockPos3 a = p(0, 0, 0);
        BlockPos3 b = p(4, 0, 4);
        BlockPos3 t = p(4, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 8, 2, 6).set(a, PowerGrid.SOURCE).set(b, PowerGrid.SOURCE)
                .set(t, PowerGrid.SINK).build();
        PowerDemand d = lv(t, 20);
        PowerPlan planAB = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), grid,
                Arrays.asList(source(a, 32, 4), source(b, 32, 4)), tinOnly());
        PowerPlan planBA = PowerPlanner.plan(PowerPlanRequest.of(Collections.singletonList(d)), grid,
                Arrays.asList(source(b, 32, 4), source(a, 32, 4)), tinOnly());

        assertTrue(planAB.feasible(), planAB.toString());
        assertTrue(planBA.feasible(), planBA.toString());
        // 两源离 sink 等距、同种同 A → POS_ORDER 字典序选 (0,0,0)
        assertEquals(a, planAB.routes.get(0).sourcePos);
        assertEquals(a, planBA.routes.get(0).sourcePos);
        assertEquals(planAB.routes.get(0).cells, planBA.routes.get(0).cells);
        assertEquals(planAB.itemNeeds, planBA.itemNeeds);
        assertEquals(planAB.cellAmps, planBA.cellAmps);
    }

    @Test
    void repeatedRunsWithSymmetricObstaclesReturnIdenticalRoute() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(4, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK)
                .block(2, 0, 0).build();
        PowerPlanRequest req = PowerPlanRequest.builder().addDemand(lv(t, 20)).preferLShape(false).build();
        PowerPlan first = PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)), tinOnly());
        // 4 个对称绕行方向（±Y, ±Z）代价相同；tie-break 必须稳定
        for (int i = 0; i < 5; i++) {
            PowerPlan again = PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)), tinOnly());
            assertEquals(first.routes.get(0).cells, again.routes.get(0).cells);
        }
    }

    @Test
    void turnCostPrefersSingleTurnPathOverZigZag() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 3);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 6).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        PowerPlanRequest req = PowerPlanRequest.builder().addDemand(lv(t, 24)).preferLShape(false).build();
        PowerPlan plan = PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)), tinOnly());
        assertTrue(plan.feasible(), plan.toString());
        PowerRoute r = plan.routes.get(0);
        assertEquals(5, r.hops);
        assertEquals(1, LShapeRouter.turns(r.cells), "A* 的拐弯代价应选 1 拐弯的 L 路而不是多拐弯路径");
        assertEquals(27L, r.deliveredEuT);
    }

    @Test
    void maxRouteLengthOverflowGivesRouteTooLong() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(5, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 7, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        PowerPlanRequest req = PowerPlanRequest.builder().addDemand(lv(t, 20)).maxRouteLength(3).build();
        PowerPlan plan = PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)), tinOnly());
        assertFalse(plan.feasible());
        assertEquals(Shortage.Code.ROUTE_TOO_LONG, plan.primaryShortage().code);
        assertTrue(plan.routes.isEmpty());
    }

    @Test
    void maxNodesOverflowGivesNodeLimit() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(4, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK)
                .block(2, 0, 0).build();
        PowerPlanRequest req = PowerPlanRequest.builder().addDemand(lv(t, 20)).preferLShape(false).maxNodes(2).build();
        PowerPlan plan = PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)), tinOnly());
        assertFalse(plan.feasible());
        assertEquals(Shortage.Code.NODE_LIMIT, plan.primaryShortage().code);
        assertTrue(plan.routes.isEmpty());
        // 上限放宽后同场景可行
        PowerPlanRequest enough = PowerPlanRequest.builder().addDemand(lv(t, 20)).preferLShape(false).maxNodes(10_000).build();
        assertTrue(PowerPlanner.plan(enough, grid, Collections.singletonList(source(s, 32, 4)), tinOnly()).feasible());
    }

    @Test
    void maxCablePerTicketBlocksAndClearsEverything() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        PowerPlanRequest req = PowerPlanRequest.builder().addDemand(lv(t, 20)).maxCablePerTicket(1).build();
        PowerPlan plan = PowerPlanner.plan(req, grid, Collections.singletonList(source(s, 32, 4)), tinOnly());
        assertFalse(plan.feasible());
        assertEquals(Shortage.Code.CABLE_LIMIT, plan.primaryShortage().code);
        assertEquals(1L, plan.primaryShortage().needed);
        assertTrue(plan.routes.isEmpty());
        assertTrue(plan.cellAmps.isEmpty());
        // 恰好等于上限则可以通过
        PowerPlanRequest exact = PowerPlanRequest.builder().addDemand(lv(t, 20)).maxCablePerTicket(2).build();
        assertTrue(PowerPlanner.plan(exact, grid, Collections.singletonList(source(s, 32, 4)), tinOnly()).feasible());
    }

    @Test
    void sourceOutputMaskRestrictsFirstCableCell() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(-3, 0, 0);
        PowerGrid grid = openBox(-5, -2, -2, 3, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        SourceCandidate eastOnly = source(s, 32, 4).withOutputMask(PowerDirs.bit(PowerDirs.EAST));
        PowerPlan plan = planOne(lv(t, 26), grid, Collections.singletonList(eastOnly), tinOnly());

        assertTrue(plan.feasible(), plan.toString());
        PowerRoute r = plan.routes.get(0);
        assertEquals(p(1, 0, 0), r.cells.get(0), "must leave the source through an allowed output face (+X)");
        assertEquals(PowerDirs.EAST, r.sourceSide);
        assertEquals(6, r.hops, "going around the source takes 6 cable cells");
        assertEquals(26L, r.deliveredEuT);
        assertFalse(r.cells.contains(s));
        assertChain(s, r.cells, t);
    }

    @Test
    void emptyDemandListIsTriviallyFeasible() {
        PowerGrid grid = openBox(-1, -1, -1, 1, 1, 1).build();
        PowerPlan plan = PowerPlanner.plan(PowerPlanRequest.of(Collections.<PowerDemand>emptyList()), grid,
                Collections.<SourceCandidate>emptyList(), CableCatalog.empty());
        assertTrue(plan.feasible());
        assertTrue(plan.routes.isEmpty());
        assertEquals(0, plan.cableCount());
        assertEquals(0L, plan.demandEuT);
        assertTrue(plan.shortages.isEmpty());
    }

    @Test
    void planningDoesNotMutateAnyInput() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t1 = p(4, 0, 0);
        BlockPos3 t2 = p(0, 0, 4);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 6).set(s, PowerGrid.SOURCE)
                .set(t1, PowerGrid.SINK).set(t2, PowerGrid.SINK).build();
        byte[] kindsBefore = new byte[grid.volume()];
        byte[] hazardBefore = new byte[grid.volume()];
        for (int i = 0; i < grid.volume(); i++) {
            kindsBefore[i] = grid.kindAt(i);
            hazardBefore[i] = (byte) grid.hazardAt(i);
        }
        PowerDemand d1 = lv(t1, 20);
        PowerDemand d2 = lv(t2, 22);
        List<PowerDemand> demands = new ArrayList<>(Arrays.asList(d2, d1));
        List<PowerDemand> demandsCopy = new ArrayList<>(demands);
        SourceCandidate src = source(s, 32, 4);
        List<SourceCandidate> sources = new ArrayList<>(Collections.singletonList(src));
        CableCatalog catalog = tinAndCopper4();

        PowerPlan plan = PowerPlanner.plan(PowerPlanRequest.of(demands), grid, sources, catalog);
        assertTrue(plan.feasible(), plan.toString());

        assertEquals(demandsCopy, demands, "demand list order/content must be untouched");
        assertEquals(1, sources.size());
        assertSame(src, sources.get(0));
        assertEquals(catalog.specs(), tinAndCopper4().specs());
        assertEquals(catalog.stockOf("tin:cableGt01"), -1);
        for (int i = 0; i < grid.volume(); i++) {
            assertEquals(kindsBefore[i], grid.kindAt(i), "grid kinds mutated at " + i);
            assertEquals(hazardBefore[i], (byte) grid.hazardAt(i), "grid hazards mutated at " + i);
        }
        // 结果容器不可变（防御性拷贝）
        try {
            plan.itemNeeds.put("x", 1);
            throw new AssertionError("itemNeeds should be unmodifiable");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
        try {
            plan.cellAmps.clear();
            throw new AssertionError("cellAmps should be unmodifiable");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
    }
}
