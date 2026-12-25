package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.plan.batch.*;
import com.gtnhrts.rts.autocore.plan.core.BatchChain;
import com.gtnhrts.rts.autocore.plan.core.BatchDecision;
import com.gtnhrts.rts.autocore.plan.core.BatchShard;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BatchToolRemainderTest {

    @Test
    void twoToolsAtThreeUsesPerBatchAcrossFiveBatchesGiveThirtyUsesAndEighteenTwelve() {
        ItemKey raw = PlanFixtures.item("tool_raw");
        ItemKey product = PlanFixtures.item("tool_product");
        ItemKey toolA = PlanFixtures.item("tool_a");
        ItemKey toolB = PlanFixtures.item("tool_b");
        ItemKey catalyst = PlanFixtures.item("catalyst_a");
        Recipe recipe = BatchFixtures.recipe("r:tools",
                List.of(PlanFixtures.consume(raw, 1), PlanFixtures.tool(toolA, 3),
                        PlanFixtures.tool(toolB, 3), PlanFixtures.catalyst(catalyst)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        List<Station> stations = List.of(PlanFixtures.station("s1"),
                PlanFixtures.station("s2"));
        BatchDecision decision = new SlotBatchPlanner().decide(
                BatchFixtures.request(recipe, product, 5, 100, stations));
        assertTrue(decision.feasible());
        assertEquals(5, decision.batches());
        assertEquals(List.of(toolA, toolB), decision.tools());
        assertEquals(6, decision.toolUsesPerBatch());
        assertEquals(30, decision.totalToolUses());
        assertEquals(List.of(3, 2), decision.shards().stream().map(BatchShard::batches).toList());
        assertEquals(List.of(18, 12),
                decision.shards().stream().map(BatchShard::toolUses).toList());
        assertEquals(Set.of(raw), decision.perBatchConsumed().keySet());
        assertFalse(decision.perBatchConsumed().containsKey(toolA));
        assertFalse(decision.perBatchConsumed().containsKey(toolB));
        assertFalse(decision.perBatchConsumed().containsKey(catalyst));
        assertEquals(List.of(new BatchChain(0, 1, false)), decision.chains());
        assertEquals(4, SlotLayout.perBatch(recipe).itemInSlots());

        ToolDurabilityPlan plan = ToolDurabilityPlan.plan(recipe, 5, List.of(3, 2));
        assertEquals(6, plan.usesPerBatch());
        assertEquals(30, plan.totalUses());
        assertTrue(plan.usageKnown());
        assertEquals(List.of(new ToolDurabilityPlan.ToolShardUses(0, 18),
                new ToolDurabilityPlan.ToolShardUses(1, 12)), plan.perShard());
        assertTrue(plan.tools().containsAll(List.of(toolA, toolB)));
    }

    @Test
    void zeroToolDurabilityIsMarkedUnknownAndOverflowIsRejectedNotThrownAsPartial() {
        ItemKey raw = PlanFixtures.item("tool_zero_raw");
        ItemKey product = PlanFixtures.item("tool_zero_product");
        ItemKey tool = PlanFixtures.item("tool_zero");
        Recipe zeroUse = BatchFixtures.recipe("r:zero_tool",
                List.of(PlanFixtures.consume(raw, 1), PlanFixtures.tool(tool, 0)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        ToolDurabilityPlan plan = ToolDurabilityPlan.plan(zeroUse, 5, List.of(3, 2));
        assertEquals(0, plan.usesPerBatch());
        assertEquals(0, plan.totalUses());
        assertFalse(plan.usageKnown());
        assertTrue(plan.tools().contains(tool));
        assertEquals(List.of(0, 0),
                plan.perShard().stream().map(ToolDurabilityPlan.ToolShardUses::toolUses).toList());

        BatchDecision decision = new SlotBatchPlanner().decide(
                BatchFixtures.request(zeroUse, product, 5, 100,
                        List.of(PlanFixtures.station("s1"), PlanFixtures.station("s2"))));
        assertTrue(decision.feasible());
        assertEquals(0, decision.totalToolUses());
        assertEquals(List.of(tool), decision.tools());
        assertThrows(IllegalArgumentException.class, () -> BatchMath.toolUses(-1, 2));
        assertThrows(IllegalArgumentException.class, () -> BatchMath.toolUses(2, 0));
        assertThrows(IllegalArgumentException.class,
                () -> BatchMath.toolUses(Integer.MAX_VALUE, 2));
        assertThrows(IllegalArgumentException.class,
                () -> ToolDurabilityPlan.plan(zeroUse, 5, List.of(3, 1)));
    }

    @Test
    void sevenBatchesOverThreeShardsUseRemainderOneAndBudgetLimitsShardCount() {
        ItemKey raw = PlanFixtures.item("remainder_raw");
        ItemKey product = PlanFixtures.item("remainder_product");
        Recipe recipe = BatchFixtures.recipe("r:remainder",
                List.of(PlanFixtures.consume(raw, 1)),
                List.of(PlanFixtures.guaranteed(product, 1)));
        List<Station> stations = List.of(PlanFixtures.station("s1"),
                PlanFixtures.station("s2"), PlanFixtures.station("s3"));
        SlotBatchPlanner planner = new SlotBatchPlanner();
        BatchDecision first = planner.decide(BatchFixtures.request(recipe, product, 7, 100,
                stations));
        BatchDecision second = planner.decide(BatchFixtures.request(recipe, product, 7, 100,
                stations));
        assertTrue(first.feasible());
        assertEquals(List.of(3, 2, 2),
                first.shards().stream().map(BatchShard::batches).toList());
        assertEquals(List.of("s1", "s2", "s3"),
                first.shards().stream().map(s -> s.preferredStation().value()).toList());
        assertEquals(7, first.shards().stream().mapToInt(BatchShard::batches).sum());
        assertTrue(first.shards().stream().allMatch(shard -> shard.batches() >= 1));
        assertTrue(first.chains().isEmpty());
        assertEquals(first, second);

        BatchDecision limited = planner.decide(BatchFixtures.request(recipe, product, 7, 2,
                stations));
        assertEquals(List.of(4, 3),
                limited.shards().stream().map(BatchShard::batches).toList());
        assertEquals(List.of("s1", "s2"),
                limited.shards().stream().map(s -> s.preferredStation().value()).toList());

        BatchDecision one = new SlotBatchPlanner(new BatchLimits(4096, 1, 1024)).decide(
                BatchFixtures.request(recipe, product, 7, 100, stations));
        assertEquals(List.of(7),
                one.shards().stream().map(BatchShard::batches).toList());
        assertEquals(List.of("s1"),
                one.shards().stream().map(s -> s.preferredStation().value()).toList());
        assertTrue(one.chains().isEmpty());
    }
}
