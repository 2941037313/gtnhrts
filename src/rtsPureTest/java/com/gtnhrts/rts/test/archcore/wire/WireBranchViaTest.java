package com.gtnhrts.rts.test.archcore.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import com.gtnhrts.rts.archcore.wire.router.WireCostModel;
import com.gtnhrts.rts.archcore.wire.router.WireRoutingPlanner;
import com.gtnhrts.rts.archcore.wire.router.WireWaypoints;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class WireBranchViaTest {
    private static final GridPos A = new GridPos(0, 0, 0);
    private static final GridPos B = new GridPos(0, 0, 2);
    private static final WireRoutingPlanner PLANNER = new WireRoutingPlanner(WireCostModel.standard(),
            WireTestData.catalog());

    private static WiringSpec spec(WiringFamily family, String cable, List<WireEndpoint> endpoints,
            boolean junction) {
        return WireTestData.spec("w", family, cable, endpoints, junction, false,
                new WireConstraints(100, 256, Set.of(), false, 0));
    }

    @Test
    void viaPointsAreVisitedInOrderAndInvalidViaIs024() {
        WiringSpec two = spec(WiringFamily.GT_CABLE, "gt:tin",
                List.of(new WireEndpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                        new WireEndpoint(B, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin")), false);
        GridPos viaPoint = new GridPos(1, 0, 0);
        WireResult routed = PLANNER.route(two, WireWaypoints.of(viaPoint),
                new WireTestObserved(1L, Map.of(), Map.of(), Set.of()), CancelToken.none());
        assertTrue(routed.route().isPresent(), routed.toString());
        WireRoute route = routed.route().orElseThrow();
        assertTrue(route.path().contains(viaPoint));
        assertEquals(A, route.path().get(0));
        assertEquals(B, route.path().get(route.path().size() - 1));
        assertTrue(route.path().indexOf(viaPoint) > 0 && route.path().indexOf(viaPoint) < route.path().size() - 1);

        WireResult endpointVia = PLANNER.route(two, WireWaypoints.of(A),
                new WireTestObserved(1L, Map.of(), Map.of(), Set.of()), CancelToken.none());
        assertEquals("RTS-BLD-024", endpointVia.failureCode());
        assertEquals("via-invalid", endpointVia.detail());
        assertTrue(endpointVia.route().isEmpty());
        WireResult duplicateVia = PLANNER.route(two, WireWaypoints.of(viaPoint, viaPoint),
                new WireTestObserved(1L, Map.of(), Map.of(), Set.of()), CancelToken.none());
        assertEquals("RTS-BLD-024", duplicateVia.failureCode());
    }

    @Test
    void threeEndpointChainFormsExplicitJunctionAndAllEndpointsStayPorted() {
        GridPos mid = new GridPos(2, 0, 0);
        GridPos end = new GridPos(4, 0, 0);
        WiringSpec three = spec(WiringFamily.GT_CABLE, "gt:tin",
                List.of(new WireEndpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                        new WireEndpoint(mid, Face.NORTH, WiringFamily.GT_CABLE, "gt:tin"),
                        new WireEndpoint(end, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin")), true);
        WireResult result = PLANNER.route(three, WireWaypoints.empty(), WireTestObserved.class.cast(
                new WireTestObserved(1L, Map.of(), Map.of(), Set.of())), CancelToken.none());
        assertTrue(result.route().isPresent(), result.toString());
        WireRoute route = result.route().orElseThrow();
        assertEquals(List.of(A, new GridPos(1, 0, 0), mid, new GridPos(3, 0, 0), end), route.path());
        assertEquals(3, route.connections().get(mid));
        assertEquals("gt:endpoint", route.requiredBlocks().get(mid));
        assertEquals(5, route.connections().size());
        assertTrue(route.loadStates().values().stream().allMatch(
                state -> state == com.gtnhrts.rts.api.wire.LoadState.UNVERIFIED));
    }

    @Test
    void branchPolicyAndViaWithMultipleEndpointsFailExplicitly() {
        List<WireEndpoint> three = List.of(
                new WireEndpoint(new GridPos(0, 0, 0), Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                new WireEndpoint(new GridPos(2, 0, 0), Face.NORTH, WiringFamily.GT_CABLE, "gt:tin"),
                new WireEndpoint(new GridPos(4, 0, 0), Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"));
        var view = new WireTestObserved(1L, Map.of(), Map.of(), Set.of());
        WireResult switchOff = PLANNER.route(spec(WiringFamily.GT_CABLE, "gt:tin", three, false),
                WireWaypoints.empty(), view, CancelToken.none());
        assertEquals("RTS-BLD-022", switchOff.failureCode());
        assertEquals("junction-required", switchOff.detail());
        WireResult via = PLANNER.route(spec(WiringFamily.GT_CABLE, "gt:tin", three, true),
                WireWaypoints.of(new GridPos(1, 0, 1)), view, CancelToken.none());
        assertEquals("RTS-BLD-024", via.failureCode());
        assertEquals("via-invalid", via.detail());
        List<WireEndpoint> laser = List.of(
                new WireEndpoint(new GridPos(0, 0, 0), Face.DOWN, WiringFamily.GT_LASER, "gt:laser"),
                new WireEndpoint(new GridPos(2, 0, 0), Face.NORTH, WiringFamily.GT_LASER, "gt:laser"),
                new WireEndpoint(new GridPos(4, 0, 0), Face.DOWN, WiringFamily.GT_LASER, "gt:laser"));
        WireResult unsupported = PLANNER.route(spec(WiringFamily.GT_LASER, "gt:laser", laser, true),
                WireWaypoints.empty(), view, CancelToken.none());
        assertEquals("RTS-BLD-023", unsupported.failureCode());
        assertEquals("junction-unsupported", unsupported.detail());
    }
}
