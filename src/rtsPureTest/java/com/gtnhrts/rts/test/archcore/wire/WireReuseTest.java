package com.gtnhrts.rts.test.archcore.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.wire.WireConstraints;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WireResult;
import com.gtnhrts.rts.api.wire.WireRoute;
import com.gtnhrts.rts.api.wire.WiringFamily;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.archcore.wire.model.WireConnections;
import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.archcore.wire.router.WireCostModel;
import com.gtnhrts.rts.archcore.wire.router.WireRoutingPlanner;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class WireReuseTest {
    private static final GridPos A = new GridPos(0, 0, 0);
    private static final GridPos M = new GridPos(1, 0, 0);
    private static final GridPos B = new GridPos(2, 0, 0);
    private static final WireRoutingPlanner PLANNER = new WireRoutingPlanner(WireCostModel.standard(),
            WireTestData.catalog());

    private static WiringSpec spec(WiringFamily family, String cable, boolean junction, boolean reuse, int minSep) {
        return WireTestData.spec("w", family, cable,
                List.of(new WireEndpoint(A, Face.DOWN, family, cable),
                        new WireEndpoint(B, Face.DOWN, family, cable)), junction, reuse,
                new WireConstraints(3, 256, Set.of(), false, minSep));
    }

    @Test
    void safeSameWireReuseInheritsMaskAndDoesNotChargeMaterialAgain() {
        var type = WireTestData.gtCable();
        WireObservedCell same = WireTestData.cell(M, type,
                WireConnections.bit(Face.WEST) | WireConnections.bit(Face.EAST), false);
        var view = new WireTestObserved(1L, Map.of(M, same), Map.of(), Set.of());
        WireRoute route = PLANNER.route(spec(WiringFamily.GT_CABLE, "gt:tin", false, true, 0), view,
                CancelToken.none()).route().orElseThrow();
        assertEquals(List.of(A, M, B), route.path());
        assertEquals(2, route.connections().get(M));
        assertEquals("gt:cable", route.requiredBlocks().get(M));
        assertFalse(route.materialCost().containsKey(type.itemKey()), "reused cable is not charged");
        assertEquals(2, route.materialCost().get(type.endpointPiece().orElseThrow().itemKey()));
        WireResult refused = PLANNER.route(spec(WiringFamily.GT_CABLE, "gt:tin", false, false, 0), view,
                CancelToken.none());
        assertTrue(refused.route().isEmpty());
        assertEquals("RTS-BLD-022", refused.failureCode());
        assertEquals("occupied", refused.detail());
        assertEquals(M, refused.failureAt());
    }

    @Test
    void otherWireNeedsExplicitJunctionPieceAndUnsupportedFamilyIs023() {
        WireObservedCell other = new WireObservedCell(M, "gt:other.cable", 0, "gt:other",
                WireConnections.bit(Face.NORTH) | WireConnections.bit(Face.SOUTH), false, true);
        var view = new WireTestObserved(1L, Map.of(M, other), Map.of(), Set.of());
        WireResult crossed = PLANNER.route(spec(WiringFamily.GT_CABLE, "gt:tin", true, false, 0), view,
                CancelToken.none());
        assertTrue(crossed.route().isPresent(), crossed.toString());
        WireRoute route = crossed.route().orElseThrow();
        assertEquals(4, route.connections().get(M));
        assertEquals("gt:junction", route.requiredBlocks().get(M));
        assertEquals(1, route.materialCost().get(WireTestData.JUNCTION.itemKey()));
        assertEquals(3, route.connections().size());

        WireResult switchOff = PLANNER.route(spec(WiringFamily.GT_CABLE, "gt:tin", false, false, 0), view,
                CancelToken.none());
        assertTrue(switchOff.route().isEmpty());
        assertEquals("RTS-BLD-022", switchOff.failureCode());
        assertEquals("junction-required", switchOff.detail());
        assertEquals(M, switchOff.failureAt());
        WireResult laser = PLANNER.route(spec(WiringFamily.GT_LASER, "gt:laser", true, true, 0), view,
                CancelToken.none());
        assertEquals("RTS-BLD-023", laser.failureCode());
        assertEquals("junction-unsupported", laser.detail());
    }

    @Test
    void minimumSeparationIsHardAndNeverRoutesTooCloseToAnotherCable() {
        GridPos near = new GridPos(1, 1, 0);
        WireObservedCell other = new WireObservedCell(near, "gt:other.cable", 0, "gt:other",
                WireConnections.bit(Face.DOWN), false, true);
        var view = new WireTestObserved(1L, Map.of(near, other), Map.of(), Set.of());
        WireResult blocked = PLANNER.route(spec(WiringFamily.GT_CABLE, "gt:tin", false, false, 2), view,
                CancelToken.none());
        assertTrue(blocked.route().isEmpty());
        assertEquals("RTS-BLD-022", blocked.failureCode());
        assertEquals("min-separation", blocked.detail());
    }
}
