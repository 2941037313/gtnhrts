package com.gtnhrts.rts.test.archcore.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.wire.LoadState;
import com.gtnhrts.rts.api.wire.WireConstraints;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.api.wire.WireResult;
import com.gtnhrts.rts.api.wire.WireRoute;
import com.gtnhrts.rts.api.wire.WiringFamily;
import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.archcore.wire.model.WireConnections;
import com.gtnhrts.rts.archcore.wire.model.WireObservedCell;
import com.gtnhrts.rts.archcore.wire.model.WireObservedView;
import com.gtnhrts.rts.archcore.wire.model.WireTypeSpec;
import com.gtnhrts.rts.archcore.wire.router.WireCostModel;
import com.gtnhrts.rts.archcore.wire.router.WireRouter;
import com.gtnhrts.rts.archcore.wire.router.WireRoutingPlanner;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class WiringRouterTest {
    private static final GridPos A = new GridPos(0, 0, 0);
    private static final GridPos M = new GridPos(1, 0, 0);
    private static final GridPos B = new GridPos(2, 0, 0);
    private static final WireRoutingPlanner PLANNER = new WireRoutingPlanner(WireCostModel.standard(),
            WireTestData.catalog());

    private static WiringSpec spec(boolean reuse, int maxLength) {
        return WireTestData.spec("w1", WiringFamily.GT_CABLE, "gt:tin",
                List.of(new WireEndpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                        new WireEndpoint(B, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin")), false, reuse,
                new WireConstraints(maxLength, 256, Set.of(), false, 0));
    }

    private static WireTestObserved view() {
        return new WireTestObserved(1L, Map.of(), Map.of(), Set.of());
    }

    @Test
    void straightRouteIsSixAdjacentPortedAndOnlyUnverifiedLoads() {
        WireResult result = PLANNER.route(spec(false, 100), view(), CancelToken.none());
        assertTrue(result.route().isPresent(), result.toString());
        WireRoute route = result.route().orElseThrow();
        assertEquals(List.of(A, M, B), route.path());
        assertEquals(2, route.connections().get(A));
        assertEquals(2, route.connections().get(M));
        assertEquals(2, route.connections().get(B));
        assertEquals("gt:endpoint", route.requiredBlocks().get(A));
        assertEquals("gt:cable", route.requiredBlocks().get(M));
        assertTrue(route.loadStates().values().stream().allMatch(state -> state == LoadState.UNVERIFIED));
        WireTypeSpec type = WireTestData.gtCable();
        assertEquals(2, route.materialCost().get(type.endpointPiece().orElseThrow().itemKey()));
        assertEquals(1, route.materialCost().get(type.itemKey()));
        assertEquals(null, result.failureCode());
        assertEquals(null, result.failureAt());
        assertEquals(null, result.detail());
    }

    @Test
    void avoidWallRoutesAroundAndBlockedWorldFailsWithStableAttribution() {
        Map<GridPos, com.gtnhrts.rts.archcore.wire.model.WireSiteClass> sites = Map.of(M,
                com.gtnhrts.rts.archcore.wire.model.WireSiteClass.AVOID);
        WireTestObserved avoid = new WireTestObserved(1L, Map.of(), sites, Set.of());
        WireRoute around = PLANNER.route(spec(false, 100), avoid, CancelToken.none()).route().orElseThrow();
        assertFalse(around.path().contains(M));
        assertEquals(A, around.path().get(0));
        assertEquals(B, around.path().get(around.path().size() - 1));
        for (int index = 1; index < around.path().size(); index++) {
            assertTrue(WireConnections.direction(around.path().get(index - 1), around.path().get(index)) != null);
        }
        WireResult blocked = PLANNER.route(spec(false, 3),
                new WireTestObserved(1L, Map.of(), Map.of(), Set.of(M)), CancelToken.none());
        assertTrue(blocked.route().isEmpty());
        assertEquals("RTS-BLD-022", blocked.failureCode());
        assertEquals(M, blocked.failureAt());
        assertEquals("unloaded", blocked.detail());
        assertTrue(blocked.toString().contains("RTS-BLD-022"));
    }

    @Test
    void limitsCancelAndWorldRevisionFailAtomically() {
        WireResult tooShort = PLANNER.route(spec(false, 2), view(), CancelToken.none());
        assertTrue(tooShort.route().isEmpty());
        assertEquals("RTS-BLD-022", tooShort.failureCode());
        assertEquals("max-length", tooShort.detail());
        WireResult tooFewBends = PLANNER.route(WireTestData.spec("b", WiringFamily.GT_CABLE, "gt:tin",
                List.of(new WireEndpoint(A, Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                        new WireEndpoint(new GridPos(1, 0, 1), Face.DOWN, WiringFamily.GT_CABLE, "gt:tin")), false, false,
                new WireConstraints(100, 0, Set.of(), false, 0)), view(), CancelToken.none());
        assertTrue(tooFewBends.route().isEmpty());
        assertEquals("max-bends", tooFewBends.detail());
        assertThrows(CancellationException.class, () -> PLANNER.route(spec(false, 100), view(), () -> true));

        AtomicInteger calls = new AtomicInteger();
        WireObservedView changing = new WireObservedView() {
            @Override public boolean loaded(GridPos pos) { return true; }
            @Override public java.util.Optional<WireObservedCell> wireAt(GridPos pos) { return java.util.Optional.empty(); }
            @Override public com.gtnhrts.rts.archcore.wire.model.WireSiteClass siteAt(GridPos pos) {
                return com.gtnhrts.rts.archcore.wire.model.WireSiteClass.FREE;
            }
            @Override public long revision() { return calls.getAndIncrement(); }
        };
        WireResult changed = PLANNER.route(spec(false, 100), changing, CancelToken.none());
        assertTrue(changed.route().isEmpty());
        assertEquals("RTS-BLD-022", changed.failureCode());
        assertEquals("world-changed", changed.detail());
    }

    @Test
    void genericBuildWorldViewDegradesSafelyAndWireRouterImplementsApi() {
        BuildWorldView world = new BuildWorldView() {
            @Override public boolean chunkLoaded(GridPos pos) { return true; }
            @Override public BlockIdentity blockAt(GridPos pos) { return new BlockIdentity("minecraft:air", 0, null); }
            @Override public boolean isReplaceable(GridPos pos) { return true; }
            @Override public String cableIdAt(GridPos pos) { return null; }
            @Override public int connectionsAt(GridPos pos) { return 0; }
            @Override public long revision() { return 7L; }
        };
        WireResult result = new WireRouter(WireTestData.catalog()).route(spec(false, 100), world, CancelToken.none());
        assertTrue(result.route().isPresent(), result.toString());
        assertEquals(List.of(A, M, B), result.route().orElseThrow().path());
        assertEquals(LoadState.UNVERIFIED,
                result.route().orElseThrow().loadStates().get(M));
    }

}
