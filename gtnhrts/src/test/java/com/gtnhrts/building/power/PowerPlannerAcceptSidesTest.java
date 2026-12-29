package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static com.gtnhrts.building.power.PowerTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 修复回归：{@link PowerDemand#acceptSides} 的位是“sink 面向相邻线缆格的方向”（与
 * {@link SourceCandidate#outputMask} 同约定）。A* 与 L 形必须用同一约定，否则只有一面可接线的
 * 能源仓（GT {@code MTEHatchEnergy} 正面）在 L 形失败后落到 A* 会被错误拒绝。
 */
class PowerPlannerAcceptSidesTest {
    private static final BlockPos3 SOURCE = new BlockPos3(0, 1, 3);
    private static final BlockPos3 SINK = new BlockPos3(4, 1, 3);
    private static final CableCatalog LOSSLESS = CableCatalog.of(Collections.singletonList(
            new CableSpec("lossless", 32, 1, 0, true)));

    private static PowerGrid grid() {
        return openBox(0, 0, 0, 4, 2, 6).set(SOURCE, PowerGrid.SOURCE).set(SINK, PowerGrid.SINK).build();
    }

    private static PowerPlan plan(boolean preferLShape, int acceptMask) {
        PowerDemand demand = PowerDemand.of(SINK, "hatch", 1, 1, 32, false, "test")
                .withAcceptSides(acceptMask);
        PowerPlanRequest req = PowerPlanRequest.builder().demands(Collections.singletonList(demand))
                .preferLShape(preferLShape).ampSafety(1.0).maxRouteLength(48).build();
        return PowerPlanner.plan(req, grid(), Collections.singletonList(source(SOURCE, 32, 1)), LOSSLESS);
    }

    @Test
    void astarAcceptsOnlyTheOutwardWestFaceOfTheSink() {
        PowerPlan viaAstar = plan(false, 1 << PowerDirs.WEST);
        assertTrue(viaAstar.feasible(), "A* must accept the west face of the sink (path ends at x=3): "
                + viaAstar);
        assertEquals(1, viaAstar.routes.size());
        PowerRoute route = viaAstar.routes.get(0);
        assertEquals(SINK, route.sinkPos);
        assertFalse(route.cells.isEmpty());
        assertEquals(new BlockPos3(3, 1, 3), route.cells.get(route.cells.size() - 1),
                "final cable cell is west of the sink");

        PowerPlan wrongFace = plan(false, 1 << PowerDirs.EAST);
        assertFalse(wrongFace.feasible(),
                "east is the face pointing at the incoming cable, not the sink's outward face: " + wrongFace);
    }

    @Test
    void lShapeAndAstarAgreeOnAsymmetricAcceptSides() {
        PowerPlan lshape = plan(true, 1 << PowerDirs.WEST);
        PowerPlan astar = plan(false, 1 << PowerDirs.WEST);
        assertTrue(lshape.feasible(), lshape.toString());
        assertTrue(astar.feasible(), astar.toString());
        assertEquals(lshape.routes.get(0).cells, astar.routes.get(0).cells,
                "both routers should pick the same direct path for this open corridor");

        assertEquals(false, plan(true, 1 << PowerDirs.EAST).feasible());
        assertEquals(false, plan(false, 1 << PowerDirs.EAST).feasible());
    }

    @Test
    void allFacesStillBehaveAsBefore() {
        assertTrue(plan(false, PowerDirs.ALL).feasible());
        assertTrue(plan(true, PowerDirs.ALL).feasible());
    }
}
