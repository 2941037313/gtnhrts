package com.gtnhrts.building.power;

import com.gtnhrts.building.construction.AreaBox;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.building.power.PowerTestSupport.openBox;
import static com.gtnhrts.building.power.PowerTestSupport.p;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S4 蒸汽规划（经 {@link SteamPlanner} 适配 {@link PowerPlanner}）：锅炉/蒸汽罐 → 蒸汽管 → 用汽机器；
 * 管道按 L/t 选型、共享干线按叠加流量复选、温度/气密过滤、源容量（含预占/安全系数）、邻接禁区与短缺码。
 */
class SteamPlannerTest {
    private static final BlockPos3 S = p(0, 0, 0);
    private static final BlockPos3 A = p(0, 0, 9);
    private static final BlockPos3 B = p(-2, 0, 8);
    private static final BlockPos3 C = p(2, 0, 8);

    private static SteamPipeCatalog cat(SteamPipeSpec... specs) {
        return SteamPipeCatalog.of(Arrays.asList(specs));
    }

    private static SteamDemand dem(BlockPos3 sink, long litersPerTick) {
        return SteamDemand.of(sink, "steam machine", litersPerTick, false, "test");
    }

    private static SteamSourceCandidate boiler(BlockPos3 pos, long ratedLt) {
        return SteamSourceCandidate.boiler(pos, ratedLt, 0L, true);
    }

    /**
     * 2D（y=0）地图：z=1..6 只有 x=0 一条 1 格宽走廊；z=7..10 是 x∈[-3,3] 的大厅。
     * 源 S 在走廊口，三个 sink 都在大厅里 —— 所有 route 必须共用走廊。与 TrunkShareTest 同图。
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

    private static SteamPlan straight(long liters, SteamPipeCatalog pipes, long boilerLt) {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        return SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, liters))), grid,
                Collections.singletonList(boiler(s, boilerLt)), pipes);
    }

    @Test
    void straightLineRoutesSteamAndFillsSteamPlanFields() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        SteamPipeCatalog pipes = cat(SteamPipeCatalogTest.COPPER_SMALL, SteamPipeCatalogTest.COPPER_MEDIUM,
                SteamPipeCatalogTest.BRONZE_SMALL, SteamPipeCatalogTest.BRONZE_MEDIUM);
        SteamPlan plan = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 25))), grid,
                Collections.singletonList(boiler(s, 120)), pipes);

        assertTrue(plan.feasible(), plan.toString());
        assertEquals(1, plan.routes.size());
        SteamRoute r = plan.routes.get(0);
        assertEquals(Arrays.asList(p(1, 0, 0), p(2, 0, 0)), r.cells);
        assertEquals(2, r.hops);
        assertEquals("pipeSmallBronze", r.pipeId, "25 L/t → smallest adequate is the 40 L/t small bronze pipe");
        assertEquals(25L, r.litersPerTick);
        assertEquals(s, r.sourcePos);
        assertEquals(t, r.sinkPos);
        assertEquals(PowerDirs.EAST, r.sourceSide);
        assertEquals(PowerDirs.WEST, r.sinkSide);
        assertFalse(r.sharesTrunk);
        int westEast = PowerDirs.bit(PowerDirs.WEST) | PowerDirs.bit(PowerDirs.EAST);
        assertEquals(westEast, r.faceMask[0]);
        assertEquals(westEast, r.faceMask[1]);
        assertEquals(westEast, plan.faceMaskAt(p(1, 0, 0)));
        assertEquals(westEast, plan.faceMaskAt(p(2, 0, 0)));
        assertEquals(0, plan.faceMaskAt(s));

        assertEquals(Collections.singletonMap("pipeSmallBronze", 2), plan.itemNeeds);
        assertEquals(Long.valueOf(25L), plan.sourceReservations.get(s));
        assertEquals(1, plan.sourceReservations.size());
        assertEquals(25L, plan.demandLt);
        assertEquals(25L, plan.reservedLt);
        assertEquals(Long.valueOf(25L), plan.cellLoads.get(p(1, 0, 0)));
        assertEquals("pipeSmallBronze", plan.cellPipeIds.get(p(2, 0, 0)));
        assertEquals(2, plan.pipeCount());
        assertEquals(Arrays.asList(p(1, 0, 0), p(2, 0, 0)), plan.allPipeCells());
        assertEquals(Arrays.asList(p(1, 0, 0), p(2, 0, 0)), plan.cellsForPipe("pipeSmallBronze"));
        assertTrue(plan.shortages.isEmpty());
        assertTrue(plan.blockingShortages().isEmpty());
        assertNull(plan.primaryShortage());
    }

    @Test
    void pipeSelectionFollowsSteamLitersPerTick() {
        SteamPipeCatalog pipes = cat(SteamPipeCatalogTest.COPPER_SMALL, SteamPipeCatalogTest.COPPER_MEDIUM,
                SteamPipeCatalogTest.BRONZE_SMALL, SteamPipeCatalogTest.BRONZE_MEDIUM,
                SteamPipeCatalogTest.BRONZE_LARGE);
        assertEquals("pipeSmallCopper", straight(5, pipes, 480).routes.get(0).pipeId);
        assertEquals("pipeSmallCopper", straight(6, pipes, 480).routes.get(0).pipeId);
        assertEquals("pipeMediumCopper", straight(7, pipes, 480).routes.get(0).pipeId);
        assertEquals("pipeMediumCopper", straight(20, pipes, 480).routes.get(0).pipeId);
        assertEquals("pipeSmallBronze", straight(21, pipes, 480).routes.get(0).pipeId);
        assertEquals("pipeSmallBronze", straight(40, pipes, 480).routes.get(0).pipeId);
        assertEquals("pipeMediumBronze", straight(41, pipes, 480).routes.get(0).pipeId);
        assertEquals("pipeMediumBronze", straight(120, pipes, 480).routes.get(0).pipeId);
        assertEquals("pipeLargeBronze", straight(121, pipes, 480).routes.get(0).pipeId);
        assertEquals("pipeLargeBronze", straight(240, pipes, 480).routes.get(0).pipeId);
        SteamPlan tooMuch = straight(241, pipes, 480);
        assertFalse(tooMuch.feasible());
        assertEquals(Shortage.Code.NO_STEAM_PIPE, tooMuch.primaryShortage().code);
        assertTrue(tooMuch.routes.isEmpty());
    }

    @Test
    void blockedStraightPathIsDetouredOrReportsNoRoute() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(4, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK)
                .block(2, 0, 0).build();
        SteamPlan plan = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 60))), grid,
                Collections.singletonList(boiler(s, 120)), cat(SteamPipeCatalogTest.BRONZE_MEDIUM));
        assertTrue(plan.feasible(), plan.toString());
        SteamRoute r = plan.routes.get(0);
        assertFalse(r.cells.contains(p(2, 0, 0)), "must not route through a blocked cell");
        assertTrue(r.hops >= 4);
        assertEquals(1, r.cells.get(0).manhattan(s));
        assertEquals(1, r.cells.get(r.cells.size() - 1).manhattan(t));
        for (int i = 1; i < r.cells.size(); i++) {
            assertEquals(1, r.cells.get(i - 1).manhattan(r.cells.get(i)), "pipe cells must be 6-adjacent");
        }

        // wall the sink in → NO_ROUTE, all-or-nothing
        PowerGrid.Builder b = openBox(-2, -2, -2, 7, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK);
        for (int d = 0; d < 6; d++) b.set(PowerDirs.offset(t, d), PowerGrid.BLOCKED);
        SteamPlan denied = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 20))), b.build(),
                Collections.singletonList(boiler(s, 120)), cat(SteamPipeCatalogTest.BRONZE_MEDIUM));
        assertFalse(denied.feasible());
        assertEquals(Shortage.Code.NO_ROUTE, denied.primaryShortage().code);
        assertTrue(denied.routes.isEmpty());
        assertTrue(denied.cellLoads.isEmpty());
        assertEquals(20L, denied.demandLt, "demand still reported on failure");
    }

    @Test
    void trunkShareSumsLitersAndUpsizesSharedPipe() {
        SteamPlan plan = SteamPlanner.plan(SteamPlanRequest.of(Arrays.asList(dem(A, 20), dem(B, 20), dem(C, 20))),
                corridor(), Collections.singletonList(boiler(S, 120)),
                cat(SteamPipeCatalogTest.BRONZE_SMALL, SteamPipeCatalogTest.BRONZE_MEDIUM));

        assertTrue(plan.feasible(), plan.toString());
        assertEquals(3, plan.routes.size());
        // 40 L/t 的小青铜管扛不住走廊里 20+20+20=60 L/t 的叠加 → 整棵树升级为 120 L/t 的中青铜管
        for (SteamRoute r : plan.routes) {
            assertEquals("pipeMediumBronze", r.pipeId);
            assertTrue(r.sharesTrunk, "all three routes share the corridor trunk: " + r);
            assertEquals(20L, r.litersPerTick);
            assertEquals(S, r.sourcePos);
        }
        assertEquals(Long.valueOf(60L), plan.cellLoads.get(p(0, 0, 1)));
        assertEquals(Long.valueOf(60L), plan.cellLoads.get(p(0, 0, 4)));
        assertEquals(Long.valueOf(60L), plan.cellLoads.get(p(0, 0, 7)));
        for (BlockPos3 cell : plan.allPipeCells()) {
            assertEquals("pipeMediumBronze", plan.cellPipeIds.get(cell));
            assertTrue(plan.cellLoads.get(cell) <= SteamPipeCatalogTest.BRONZE_MEDIUM.throughputLt,
                    "pipe cell " + cell + " over capacity");
        }
        assertEquals(Collections.singletonMap("pipeMediumBronze", 11), plan.itemNeeds);
        assertEquals(11, plan.pipeCount());
        assertEquals(Long.valueOf(60L), plan.sourceReservations.get(S));
        assertEquals(60L, plan.demandLt);
        assertEquals(60L, plan.reservedLt);
        // branch cell (0,0,7): union of face masks points north to the source and south / east-west to the sinks
        int union = plan.faceMaskAt(p(0, 0, 7));
        assertTrue(PowerDirs.allows(union, PowerDirs.NORTH), "toward source side");
        assertTrue(PowerDirs.allows(union, PowerDirs.SOUTH), "toward hall/sink");
    }

    @Test
    void disablingTrunkShareMakesTheNarrowCorridorUnsatisfiable() {
        SteamPlanRequest req = SteamPlanRequest.builder()
                .demands(Arrays.asList(dem(A, 20), dem(B, 20), dem(C, 20))).allowTrunkShare(false).build();
        SteamPlan denied = SteamPlanner.plan(req, corridor(), Collections.singletonList(boiler(S, 120)),
                cat(SteamPipeCatalogTest.BRONZE_SMALL, SteamPipeCatalogTest.BRONZE_MEDIUM));
        assertFalse(denied.feasible(), "without trunk sharing the second sink can not pass the occupied 1-wide corridor");
        assertEquals(Shortage.Code.NO_ROUTE, denied.primaryShortage().code);
        assertTrue(denied.routes.isEmpty(), "all-or-nothing");
        assertTrue(denied.cellLoads.isEmpty());
    }

    @Test
    void stockShortageOnSharedPipeIsAWarningOnly() {
        SteamPipeCatalog withStock = cat(SteamPipeCatalogTest.BRONZE_SMALL, SteamPipeCatalogTest.BRONZE_MEDIUM)
                .withStock(Collections.singletonMap("pipeMediumBronze", 5));
        SteamPlan plan = SteamPlanner.plan(SteamPlanRequest.of(Arrays.asList(dem(A, 20), dem(B, 20), dem(C, 20))),
                corridor(), Collections.singletonList(boiler(S, 120)), withStock);
        assertTrue(plan.feasible(), plan.toString());
        assertEquals(11, plan.pipeCount());
        assertEquals(1, plan.warnings().size());
        Shortage warn = plan.warnings().get(0);
        assertEquals(Shortage.Code.STEAM_PIPE_STOCK, warn.code);
        assertEquals(11L, warn.needed);
        assertEquals(5L, warn.have);
        assertTrue(warn.blocking() == false);
        assertTrue(plan.blockingShortages().isEmpty());
        assertTrue(plan.primaryShortage() == null);
    }

    @Test
    void missingOrInsufficientSteamSourcesReportSteamShortages() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        SteamPipeCatalog pipes = cat(SteamPipeCatalogTest.BRONZE_MEDIUM);

        SteamPlan none = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 60))), grid,
                Collections.<SteamSourceCandidate>emptyList(), pipes);
        assertFalse(none.feasible());
        assertEquals(Shortage.Code.NO_STEAM_SOURCE, none.primaryShortage().code);
        assertTrue(none.primaryShortage().detail.contains("L/t"));
        assertTrue(none.routes.isEmpty());

        SteamPlan nullSources = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 60))), grid,
                null, pipes);
        assertEquals(Shortage.Code.NO_STEAM_SOURCE, nullSources.primaryShortage().code);

        SteamPlan weak = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 60))), grid,
                Collections.singletonList(boiler(s, 50)), pipes);
        assertFalse(weak.feasible());
        Shortage sh = weak.primaryShortage();
        assertEquals(Shortage.Code.STEAM_SOURCE_LT, sh.code);
        assertEquals(60L, sh.needed);
        assertEquals(50L, sh.have);
        assertEquals(s, sh.sourcePos);
        assertEquals(t, sh.sinkPos);

        // capacitySafety derates the boiler's rated L/t
        SteamPlan derated = SteamPlanner.plan(SteamPlanRequest.builder()
                        .demands(Collections.singletonList(dem(t, 60))).capacitySafety(0.5).build(), grid,
                Collections.singletonList(boiler(s, 100)), pipes);
        assertFalse(derated.feasible());
        assertEquals(Shortage.Code.STEAM_SOURCE_LT, derated.primaryShortage().code);
        assertEquals(50L, derated.primaryShortage().have);

        // alreadyReservedLt from other tickets reduces the free L/t
        SteamPlan reserved = SteamPlanner.plan(SteamPlanRequest.builder()
                        .demands(Collections.singletonList(dem(t, 60)))
                        .alreadyReservedLt(Collections.singletonMap(s, 100L)).build(), grid,
                Collections.singletonList(boiler(s, 120)), pipes);
        assertFalse(reserved.feasible());
        assertEquals(Shortage.Code.STEAM_SOURCE_LT, reserved.primaryShortage().code);
        assertEquals(20L, reserved.primaryShortage().have);
    }

    @Test
    void allOrNothingAcrossMultipleSinksWhenBoilerCapacityRunsOut() {
        // 3 × 20 L/t on the shared corridor, but the boiler only rates 40 L/t
        SteamPlan plan = SteamPlanner.plan(SteamPlanRequest.of(Arrays.asList(dem(A, 20), dem(B, 20), dem(C, 20))),
                corridor(), Collections.singletonList(boiler(S, 40)),
                cat(SteamPipeCatalogTest.BRONZE_MEDIUM));
        assertFalse(plan.feasible());
        assertEquals(Shortage.Code.STEAM_SOURCE_LT, plan.primaryShortage().code);
        assertTrue(plan.routes.isEmpty());
        assertTrue(plan.cellLoads.isEmpty());
        assertTrue(plan.sourceReservations.isEmpty());
        assertEquals(60L, plan.demandLt);
    }

    @Test
    void noAdequatePipeOrNoPipeAtAllReportsNoSteamPipe() {
        SteamPipeCatalog woodOnly = cat(SteamPipeCatalogTest.WOOD_MEDIUM);
        assertEquals(Shortage.Code.NO_STEAM_PIPE, straight(10, woodOnly, 120).primaryShortage().code);
        assertEquals(Shortage.Code.NO_STEAM_PIPE, straight(10, SteamPipeCatalog.empty(), 120).primaryShortage().code);
        assertEquals(Shortage.Code.NO_STEAM_PIPE, straight(10, null, 120).primaryShortage().code);
        assertEquals(Shortage.Code.NO_STEAM_PIPE, straight(500, cat(SteamPipeCatalogTest.BRONZE_MEDIUM), 600)
                .primaryShortage().code);
        Shortage sh = straight(10, woodOnly, 120).primaryShortage();
        assertTrue(sh.detail.contains("L/t"));
        assertTrue(sh.detail.contains(String.valueOf(SteamMath.DEFAULT_STEAM_TEMPERATURE)));
        // quad pipes are not auto-planned for steam either
        assertEquals(Shortage.Code.NO_STEAM_PIPE, straight(10, cat(SteamPipeCatalogTest.BRONZE_QUAD), 120)
                .primaryShortage().code);

        // too hot for the available pipes (≥2001K needed, bronze only 2000K)
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        SteamPlan tooHot = SteamPlanner.plan(SteamPlanRequest.builder()
                        .demands(Collections.singletonList(dem(t, 10))).steamTemperature(2001).build(), grid,
                Collections.singletonList(boiler(s, 120)), cat(SteamPipeCatalogTest.BRONZE_MEDIUM));
        assertEquals(Shortage.Code.NO_STEAM_PIPE, tooHot.primaryShortage().code);
        // ...but at the default 400K the very same inputs work
        SteamPlan normal = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 10))), grid,
                Collections.singletonList(boiler(s, 120)), cat(SteamPipeCatalogTest.BRONZE_MEDIUM));
        assertTrue(normal.feasible(), normal.toString());
    }

    @Test
    void tanksAreBufferSourcesAndColdBoilersCanStillBePlannedFor() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-2, -2, -2, 6, 2, 2).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        SteamPipeCatalog pipes = cat(SteamPipeCatalogTest.BRONZE_MEDIUM);

        SteamSourceCandidate tank = SteamSourceCandidate.tank(s, 100L, PowerDirs.ALL);
        assertEquals(64L, tank.ratedLt, "tank output is capped by the existing 64 L/t convention");
        assertEquals(100L, tank.storedLt);
        assertTrue(tank.available());
        SteamPlan fromTank = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 60))), grid,
                Collections.singletonList(tank), pipes);
        assertTrue(fromTank.feasible(), fromTank.toString());
        assertEquals(Long.valueOf(60L), fromTank.sourceReservations.get(s));

        SteamSourceCandidate smallTank = SteamSourceCandidate.tank(s, 10L, PowerDirs.ALL);
        assertEquals(10L, smallTank.ratedLt);
        SteamPlan denied = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 60))), grid,
                Collections.singletonList(smallTank), pipes);
        assertFalse(denied.feasible());
        assertEquals(Shortage.Code.STEAM_SOURCE_LT, denied.primaryShortage().code);

        // empty tank (stored 0) is unavailable even if someone sets a rating
        SteamSourceCandidate empty = SteamSourceCandidate.of(s, SteamSourceCandidate.Kind.STEAM_TANK, 100L, 0L,
                false, PowerDirs.ALL, false);
        assertFalse(empty.available());
        SteamPlan noSource = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 60))), grid,
                Collections.singletonList(empty), pipes);
        assertEquals(Shortage.Code.NO_STEAM_SOURCE, noSource.primaryShortage().code);

        // a cold (not currently burning) boiler is still a candidate: it can be fuelled later
        SteamSourceCandidate cold = SteamSourceCandidate.boiler(s, 120L, 0L, false);
        assertTrue(cold.available());
        assertFalse(cold.active);
        assertFalse(cold.sustained);
        SteamPlan coldPlan = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 60))), grid,
                Collections.singletonList(cold), pipes);
        assertTrue(coldPlan.feasible(), coldPlan.toString());
    }

    @Test
    void boilerOutputFaceAndSinkAcceptSidesConstrainTheRouteEnds() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid grid = openBox(-3, -3, -3, 7, 4, 4).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        SteamPipeCatalog pipes = cat(SteamPipeCatalogTest.BRONZE_MEDIUM);

        SteamSourceCandidate topOnly = SteamSourceCandidate.boiler(s, 120L, 0L, true, 1 << PowerDirs.UP);
        SteamDemand upOnly = dem(t, 60).withAcceptSides(1 << PowerDirs.UP);
        SteamPlan plan = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(upOnly)), grid,
                Collections.singletonList(topOnly), pipes);
        assertTrue(plan.feasible(), plan.toString());
        SteamRoute r = plan.routes.get(0);
        assertEquals(PowerDirs.UP, r.sourceSide, "first pipe must be above the boiler");
        assertEquals(p(0, 1, 0), r.cells.get(0));
        assertEquals(PowerDirs.UP, r.sinkSide, "last pipe must be above the sink");
        assertEquals(p(3, 1, 0), r.cells.get(r.cells.size() - 1));

        // sink only accepts from below, but the cell below the sink is blocked → no route
        PowerGrid blockedBelow = openBox(-3, -3, -3, 7, 4, 4).set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK)
                .block(t.x, t.y - 1, t.z).build();
        SteamPlan denied = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(
                        dem(t, 60).withAcceptSides(1 << PowerDirs.DOWN))), blockedBelow,
                Collections.singletonList(boiler(s, 120L)), pipes);
        assertFalse(denied.feasible());
        assertEquals(Shortage.Code.NO_ROUTE, denied.primaryShortage().code);
    }

    @Test
    void unloadedCellsAndMissingGridProduceUnloadedShortage() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(3, 0, 0);
        PowerGrid unloaded = PowerGrid.box(-2, -2, -2, 6, 2, 2).fill(PowerGrid.UNLOADED)
                .set(s, PowerGrid.SOURCE).set(t, PowerGrid.SINK).build();
        SteamPlan plan = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 20))), unloaded,
                Collections.singletonList(boiler(s, 120)), cat(SteamPipeCatalogTest.BRONZE_MEDIUM));
        assertFalse(plan.feasible());
        assertEquals(Shortage.Code.UNLOADED, plan.primaryShortage().code);
        assertTrue(plan.routes.isEmpty());
    }

    @Test
    void emptyDemandsYieldAFeasibleEmptyPlanAndInputsAreNotMutated() {
        PowerGrid grid = corridor();
        SteamPlan empty = SteamPlanner.plan(SteamPlanRequest.of(Collections.<SteamDemand>emptyList()), grid,
                Collections.singletonList(boiler(S, 120)), cat(SteamPipeCatalogTest.BRONZE_MEDIUM));
        assertTrue(empty.feasible());
        assertTrue(empty.routes.isEmpty());
        assertEquals(0L, empty.demandLt);
        assertEquals(0, empty.pipeCount());

        List<SteamDemand> demands = Arrays.asList(dem(A, 20), dem(B, 20), dem(C, 20));
        List<SteamSourceCandidate> sources = Collections.singletonList(boiler(S, 120));
        SteamPipeCatalog pipes = cat(SteamPipeCatalogTest.BRONZE_SMALL, SteamPipeCatalogTest.BRONZE_MEDIUM);
        SteamPlanRequest req = SteamPlanRequest.of(demands);
        SteamPlan first = SteamPlanner.plan(req, grid, sources, pipes);
        SteamPlan second = SteamPlanner.plan(req, grid, sources, pipes);
        assertTrue(first.feasible(), first.toString());
        assertEquals(first.routes.size(), second.routes.size());
        for (int i = 0; i < first.routes.size(); i++) {
            assertEquals(first.routes.get(i).cells, second.routes.get(i).cells);
            assertEquals(first.routes.get(i).pipeId, second.routes.get(i).pipeId);
            assertEquals(first.routes.get(i).sinkPos, second.routes.get(i).sinkPos);
        }
        assertEquals(first.itemNeeds, second.itemNeeds);
        assertEquals(first.cellLoads, second.cellLoads);
        assertEquals(demands.get(0), req.demands.get(0), "request/demand objects are immutable and unchanged");
        assertEquals(20L, demands.get(0).litersPerTick);
        assertEquals(1, sources.size());
        assertEquals(120L, sources.get(0).ratedLt);
        assertEquals(2, pipes.specs().size());
    }

    private static final class AirView implements PowerGridView {
        final Map<BlockPos3, Cell> cells = new HashMap<>();

        @Override
        public Cell cellAt(int x, int y, int z) {
            Cell c = cells.get(new BlockPos3(x, y, z));
            return c == null ? Cell.AIR : c;
        }
    }

    @Test
    void existingFluidPipesAreBlockedAndTheirNeighboursAreHardHazards() {
        BlockPos3 s = p(0, 0, 0);
        BlockPos3 t = p(4, 0, 0);
        BlockPos3 existing = p(2, 1, 0);
        AirView view = new AirView();
        view.cells.put(s, PowerGridView.Cell.DEVICE);
        view.cells.put(t, PowerGridView.Cell.DEVICE);
        view.cells.put(existing, PowerGridView.Cell.OTHER_PIPE);
        PowerGrid grid = MinecraftPowerGrid.build(view, new AreaBox(0, 0, 0, 4, 0, 0), 0, 0,
                Collections.singletonList(s), Collections.singletonList(t), null);
        assertEquals(PowerGrid.EXISTING_PIPE, grid.kindAt(existing));
        assertTrue((grid.hazardAt(p(2, 0, 0)) & PowerGrid.HAZARD_FOREIGN_PIPE) != 0,
                "air below an existing fluid pipe must be a hard hazard");
        assertTrue((grid.hazardAt(p(2, 0, 0)) & PowerGrid.HARD_HAZARDS) != 0);

        SteamPlan plan = SteamPlanner.plan(SteamPlanRequest.of(Collections.singletonList(dem(t, 20))), grid,
                Collections.singletonList(boiler(s, 120)), cat(SteamPipeCatalogTest.BRONZE_MEDIUM));
        assertTrue(plan.feasible(), plan.toString());
        assertFalse(plan.allPipeCells().contains(existing), "existing pipes are never routing cells");
        for (BlockPos3 c : plan.allPipeCells()) {
            assertTrue(c.manhattan(existing) != 1,
                    "new pipe next to an existing fluid pipe would auto-connect: " + c);
        }
    }

    @Test
    void wrongMediumShortageCodesStaySteamFlavouredWhenTranslated() {
        // Directly exercise the translator: only steam-specific codes should come out of the adapter.
        List<Shortage> mapped = SteamPlanner.mapShortages(Arrays.asList(
                new Shortage(Shortage.Code.NO_SOURCE, A, null, 60L, 0L, "x"),
                new Shortage(Shortage.Code.SOURCE_AMPS, A, S, 60L, 20L, "x"),
                new Shortage(Shortage.Code.NO_CABLE_SPEC, A, S, 60L, 0L, "x"),
                new Shortage(Shortage.Code.CABLE_STOCK, null, null, 5L, 2L, "需要 线缆 ×5"),
                new Shortage(Shortage.Code.CABLE_LIMIT, A, S, 256L, 250L, "线缆格上限"),
                new Shortage(Shortage.Code.NO_ROUTE, A, S, 60L, 0L, "线缆路径被阻挡")
        ), 400);
        assertEquals(Shortage.Code.NO_STEAM_SOURCE, mapped.get(0).code);
        assertEquals(Shortage.Code.STEAM_SOURCE_LT, mapped.get(1).code);
        assertEquals(Shortage.Code.NO_STEAM_PIPE, mapped.get(2).code);
        assertEquals(Shortage.Code.STEAM_PIPE_STOCK, mapped.get(3).code);
        assertEquals(Shortage.Code.STEAM_PIPE_LIMIT, mapped.get(4).code);
        assertEquals(Shortage.Code.NO_ROUTE, mapped.get(5).code);
        assertFalse(mapped.get(3).blocking(), "stock warning must not block");
        assertTrue(mapped.get(1).blocking());
        assertTrue(mapped.get(2).detail.contains("400"));
        assertFalse(mapped.get(3).detail.contains("线缆"));
        assertFalse(mapped.get(4).detail.contains("线缆"));
        assertNotNull(mapped.get(5).detail);
    }
}
