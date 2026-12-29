package com.gtnhrts.building.placement;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 建设 ↔ 路径规划适配器：「当前可达的最近方块」按真实步行代价选，不是欧氏。 */
class ReachablePlacementPlannerTest {
    private static final BlockPos3 FROM = new BlockPos3(0, 64, 0);

    /** 假端口：表里没有的 = 不可达。 */
    private static final class StubPort implements BuildNavPort {
        final Map<PlacementTarget, StandChoice> choices = new LinkedHashMap<>();

        @Override
        public StandChoice reachableStand(BlockPos3 from, PlacementTarget target) {
            return choices.get(target);
        }

        @Override
        public int walkCost(BlockPos3 from, BlockPos3 stand) {
            return -1;
        }
    }

    private static PlacementTarget target(int x, int hint) {
        return new PlacementTarget(new BlockPos3(x, 64, 0), "MACHINE", hint);
    }

    @Test
    void picksReachableNearestByWalkCostNotEuclideanDistance() {
        StubPort port = new StubPort();
        PlacementTarget near = target(2, 0);   // 欧氏近，但走不到（绕远 100 步）
        PlacementTarget far = target(12, 1);
        port.choices.put(near, new StandChoice(new BlockPos3(1, 64, 0), 100, 1));
        port.choices.put(far, new StandChoice(new BlockPos3(11, 64, 0), 7, 1));

        ReachablePlacementPlanner.Decision d =
                ReachablePlacementPlanner.next(port, FROM, Arrays.asList(near, far));
        assertTrue(d.found());
        assertSame(far, d.target, "近但难走的应输给远但好走的");
        assertEquals(7, d.choice.walkCost);
    }

    @Test
    void tieBreaksByHintOrderThenReachCost() {
        StubPort port = new StubPort();
        PlacementTarget a = target(3, 5);
        PlacementTarget b = target(9, 1);
        port.choices.put(a, new StandChoice(new BlockPos3(2, 64, 0), 10, 1));
        port.choices.put(b, new StandChoice(new BlockPos3(8, 64, 0), 10, 1));
        assertSame(b, ReachablePlacementPlanner.next(port, FROM, Arrays.asList(a, b)).target,
                "walkCost 打平 → 规划顺序（hintOrder 小）优先");

        StubPort port2 = new StubPort();
        PlacementTarget c = target(3, 1);
        PlacementTarget e = target(9, 1);
        port2.choices.put(c, new StandChoice(new BlockPos3(2, 64, 0), 10, 3));
        port2.choices.put(e, new StandChoice(new BlockPos3(8, 64, 0), 10, 1));
        assertSame(e, ReachablePlacementPlanner.next(port2, FROM, Arrays.asList(c, e)).target,
                "再打平 → reachCost 小的优先");
    }

    @Test
    void skipsUnreachableCandidates() {
        StubPort port = new StubPort();
        PlacementTarget blocked = target(2, 0);   // 端口返回 null = 不可达
        PlacementTarget reachable = target(8, 1);
        port.choices.put(reachable, new StandChoice(new BlockPos3(7, 64, 0), 20, 1));

        ReachablePlacementPlanner.Decision d =
                ReachablePlacementPlanner.next(port, FROM, Arrays.asList(blocked, reachable));
        assertTrue(d.found());
        assertSame(reachable, d.target);
    }

    @Test
    void allUnreachableGivesNoDecisionInsteadOfSpinning() {
        StubPort port = new StubPort();
        ReachablePlacementPlanner.Decision d =
                ReachablePlacementPlanner.next(port, FROM, Arrays.asList(target(2, 0), target(4, 1)));
        assertFalse(d.found());
        assertEquals("UNREACHABLE", d.blockedReason);

        ReachablePlacementPlanner.Decision empty =
                ReachablePlacementPlanner.next(port, FROM, Collections.emptyList());
        assertFalse(empty.found());
        assertEquals("NO_CANDIDATE", empty.blockedReason);
    }

    @Test
    void orderAllSortsReachableByWalkCostThenHint() {
        StubPort port = new StubPort();
        PlacementTarget a = target(1, 2);
        PlacementTarget b = target(2, 0);
        PlacementTarget c = target(3, 1);
        PlacementTarget d = target(4, 0); // 不可达
        port.choices.put(a, new StandChoice(new BlockPos3(1, 64, 0), 30, 1));
        port.choices.put(b, new StandChoice(new BlockPos3(1, 64, 0), 5, 1));
        port.choices.put(c, new StandChoice(new BlockPos3(2, 64, 0), 5, 1));
        List<ReachablePlacementPlanner.Decision> out =
                ReachablePlacementPlanner.orderAll(port, FROM, Arrays.asList(a, b, c, d));
        assertEquals(3, out.size());
        assertSame(b, out.get(0).target);
        assertSame(c, out.get(1).target);
        assertSame(a, out.get(2).target);
    }

    @Test
    void defaultBatchPortLoopsReachableStand() {
        StubPort port = new StubPort();
        PlacementTarget a = target(1, 0);
        PlacementTarget b = target(2, 1);
        port.choices.put(a, new StandChoice(new BlockPos3(1, 64, 0), 3, 1));
        Map<PlacementTarget, StandChoice> batch = port.reachableStands(FROM, Arrays.asList(a, b));
        assertEquals(1, batch.size());
        assertTrue(batch.containsKey(a));
    }
}
