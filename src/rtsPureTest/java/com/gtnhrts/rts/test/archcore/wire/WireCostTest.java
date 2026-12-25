package com.gtnhrts.rts.test.archcore.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.wire.WireResult;
import com.gtnhrts.rts.api.wire.WiringFamily;
import com.gtnhrts.rts.api.wire.WireEndpoint;
import com.gtnhrts.rts.archcore.wire.router.WireCostModel;
import com.gtnhrts.rts.archcore.wire.router.WireHeuristic;
import com.gtnhrts.rts.archcore.wire.router.WireRoutingPlanner;
import com.gtnhrts.rts.archcore.wire.router.WireSearchQueue;
import com.gtnhrts.rts.archcore.wire.router.WireSearchState;
import com.gtnhrts.rts.archcore.wire.router.WireTieBreak;
import com.gtnhrts.rts.archcore.wire.router.WireRouterBudget;
import com.gtnhrts.rts.api.wire.WireConstraints;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class WireCostTest {
    @Test
    void standardCostsAreIntegersAdmissibleAndQueueOrderIsDeterministic() {
        WireCostModel cost = WireCostModel.standard();
        assertEquals(new WireCostModel(10, 4, 15, 20, 25, 4), cost);
        assertEquals(10, cost.step(false));
        assertEquals(4, cost.step(true));
        assertThrows(IllegalArgumentException.class, () -> new WireCostModel(10, 4, -1, 0, 0, 4));
        assertThrows(IllegalArgumentException.class, () -> new WireCostModel(10, 4, 15, 20, 25, 5));
        assertThrows(IllegalArgumentException.class, () -> new WireRouterBudget(0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> WireRouterBudget.effective(
                new WireConstraints(1025, 1, Set.of(), false, 0)));
        assertEquals(new WireRouterBudget(4096, 10, 2), WireRouterBudget.effective(
                new WireConstraints(10, 2, Set.of(), false, 0)));
        GridPos origin = new GridPos(0, 0, 0);
        GridPos target = new GridPos(3, 1, -2);
        assertEquals(6L, WireHeuristic.manhattan(origin, target));
        assertEquals(24L, WireHeuristic.estimate(origin, target, cost));
        WireSearchState best = new WireSearchState(new GridPos(1, 0, 0), Face.NORTH, 0, 10L, 2);
        WireSearchState tie = new WireSearchState(new GridPos(1, 0, 0), Face.EAST, 0, 10L, 2);
        WireSearchState worse = new WireSearchState(new GridPos(1, 0, 0), Face.EAST, 1, 25L, 2);
        assertTrue(WireTieBreak.compare(best, worse, target, cost) < 0);
        assertTrue(WireTieBreak.compare(best, tie, target, cost) < 0);
        WireSearchState a = new WireSearchState(new GridPos(0, 0, 0), null, 0, 0L, 1);
        WireSearchState b = new WireSearchState(new GridPos(1, 0, 0), Face.EAST, 0, 10L, 2);
        WireSearchQueue queue = new WireSearchQueue(new GridPos(2, 0, 0), cost);
        queue.offer(b);
        queue.offer(a);
        assertEquals(a, queue.poll(), "lower f/h path state is expanded first");
        assertEquals(b, queue.poll());
    }

    @Test
    void sameInputProducesSamePathAndCostAndShortestDetourPenalisesBends() {
        WireRoutingPlanner planner = new WireRoutingPlanner(WireCostModel.standard(), WireTestData.catalog());
        var spec = WireTestData.spec("w", WiringFamily.GT_CABLE, "gt:tin",
                List.of(new WireEndpoint(new GridPos(0, 0, 0), Face.DOWN, WiringFamily.GT_CABLE, "gt:tin"),
                        new WireEndpoint(new GridPos(2, 0, 0), Face.DOWN, WiringFamily.GT_CABLE, "gt:tin")),
                false, false);
        var view = new WireTestObserved(1L, Map.of(), Map.of(), Set.of());
        WireResult one = planner.route(spec, view, CancelToken.none());
        WireResult two = planner.route(spec, view, CancelToken.none());
        assertEquals(one, two);
        assertEquals(List.of(new GridPos(0, 0, 0), new GridPos(1, 0, 0), new GridPos(2, 0, 0)),
                one.route().orElseThrow().path());
        var obstacle = new WireTestObserved(1L, Map.of(),
                Map.of(new GridPos(1, 0, 0), com.gtnhrts.rts.archcore.wire.model.WireSiteClass.AVOID), Set.of());
        WireResult detour = planner.route(spec, obstacle, CancelToken.none());
        assertEquals(one, planner.route(spec, view, CancelToken.none()));
        assertTrue(detour.route().isPresent());
        assertTrue(detour.route().orElseThrow().path().size() > one.route().orElseThrow().path().size());
    }
}
