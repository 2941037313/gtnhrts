package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.autocore.plan.budget.BudgetOutcome;
import com.gtnhrts.rts.autocore.plan.budget.IncrementalFrontier;
import com.gtnhrts.rts.autocore.plan.budget.PlanBudgetGuard;
import com.gtnhrts.rts.core.runtime.CancelSource;
import com.gtnhrts.rts.test.testkit.FakeClock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P062 incremental frontier and limit/abort tests (boundaries 2,4 and incremental expansion). */
final class IncrementalExpandTest {

    private record Node(String key, int cost) {
    }

    private static PlanBudgetGuard guard(int nodes, int stages, int candidates, int alternatives) {
        return PlanBudgetGuard.start(new PlanBudget(8, nodes, 1000L, stages, candidates, alternatives),
                new FakeClock(0L), new CancelSource().token());
    }

    @Test
    void frontierUsesComparatorThenMonotonicSequenceAndDoesNotPregenerate() {
        Comparator<Node> byCost = Comparator.comparingInt(Node::cost);
        IncrementalFrontier<Node> frontier = new IncrementalFrontier<>(byCost);
        assertTrue(frontier.isEmpty());
        assertTrue(frontier.poll().isEmpty());
        Node a = new Node("a", 5);
        Node b = new Node("b", 1);
        Node c = new Node("c", 5);
        Node d = new Node("d", 5);
        frontier.push(a, 1);
        frontier.push(b, 2);
        frontier.push(c, 1);
        frontier.push(d, 3);
        assertEquals(4, frontier.size());
        IncrementalFrontier.Item<Node> peek = frontier.peek().orElseThrow();
        assertEquals("b", peek.node().key());
        assertEquals(2, peek.depth());
        assertEquals(1L, peek.sequence());
        assertEquals(4, frontier.size(), "peek is read-only");
        IncrementalFrontier.Item<Node> first = frontier.poll().orElseThrow();
        assertEquals("b", first.node().key());
        IncrementalFrontier.Item<Node> second = frontier.poll().orElseThrow();
        assertEquals("a", second.node().key(), "equal cost ties break by insertion sequence");
        assertEquals(0L, second.sequence());
        IncrementalFrontier.Item<Node> third = frontier.poll().orElseThrow();
        assertEquals("c", third.node().key());
        IncrementalFrontier.Item<Node> fourth = frontier.poll().orElseThrow();
        assertEquals("d", fourth.node().key());
        assertTrue(frontier.isEmpty());
        assertTrue(frontier.poll().isEmpty());
        frontier.push(new Node("late", 0), 0);
        assertEquals(4L, frontier.poll().orElseThrow().sequence(), "sequence is not reset by draining");
        frontier.push(a, 0);
        frontier.push(b, 0);
        frontier.clear();
        assertTrue(frontier.isEmpty());
        assertEquals(0, frontier.size());
        assertTrue(frontier.peek().isEmpty());
        frontier.push(c, 0);
        assertEquals(7L, frontier.poll().orElseThrow().sequence(), "clear only discards pending nodes");
        assertThrows(NullPointerException.class, () -> frontier.push(null, 0));
        assertThrows(IllegalArgumentException.class, () -> frontier.push(a, -1));
        assertThrows(NullPointerException.class, () -> new IncrementalFrontier<Node>(null));
    }

    @Test
    void incrementalExpansionChargesOnlyVisitedNodesAndClearsOnAbort() {
        IncrementalFrontier<Node> frontier = new IncrementalFrontier<>(Comparator.comparing(Node::key));
        PlanBudgetGuard budget = guard(2, 3, 2, 2);
        frontier.push(new Node("root", 0), 0);
        List<String> visited = new ArrayList<>();
        IncrementalFrontier.Item<Node> root = frontier.poll().orElseThrow();
        budget.beginNode(root.depth(), root.node().key());
        budget.checkCandidates(2);
        visited.add(root.node().key());
        for (String child : List.of("alpha", "beta")) {
            budget.checkAlternatives(1);
            frontier.push(new Node(child, 1), 1);
        }
        budget.checkStages(1);
        assertEquals(BudgetOutcome.CONTINUE, budget.outcome());
        assertEquals(1L, budget.snapshot().nodesVisited());
        assertEquals(1, budget.snapshot().stagesBuilt());
        assertEquals(2, budget.snapshot().candidates());
        assertEquals(1, budget.snapshot().alternatives());

        IncrementalFrontier.Item<Node> alpha = frontier.poll().orElseThrow();
        budget.beginNode(alpha.depth(), alpha.node().key());
        assertEquals(BudgetOutcome.CONTINUE, budget.outcome());
        visited.add(alpha.node().key());
        frontier.push(new Node("alpha-child", 2), 2);
        assertEquals(2L, budget.snapshot().nodesVisited());
        // The next node hits the node limit; no partial frontier/result may escape the attempt.
        IncrementalFrontier.Item<Node> next = frontier.poll().orElseThrow();
        budget.beginNode(next.depth(), next.node().key());
        assertEquals(BudgetOutcome.NODES_EXHAUSTED, budget.outcome());
        frontier.clear();
        assertTrue(frontier.isEmpty());
        assertEquals(2L, budget.snapshot().nodesVisited());
        assertEquals(List.of("root", "alpha"), visited);
        assertEquals(BudgetOutcome.NODES_EXHAUSTED, budget.checkpoint("stopped").outcome());
    }

    @Test
    void candidateAlternativeAndStageExhaustionDiscardPartialFrontierNotShortage() {
        IncrementalFrontier<Node> frontier = new IncrementalFrontier<>(Comparator.comparing(Node::key));
        PlanBudgetGuard candidates = guard(10, 10, 2, 10);
        candidates.beginNode(0, "root");
        candidates.checkCandidates(3);
        assertEquals(BudgetOutcome.CANDIDATES_EXHAUSTED, candidates.outcome());
        frontier.push(new Node("a", 1), 1);
        frontier.push(new Node("b", 1), 1);
        candidates.checkStages(1);
        assertEquals(BudgetOutcome.CANDIDATES_EXHAUSTED, candidates.outcome());
        frontier.clear();
        assertTrue(frontier.isEmpty());
        assertEquals(3, candidates.snapshot().candidates());
        assertEquals(0, candidates.snapshot().stagesBuilt());

        PlanBudgetGuard stages = guard(10, 2, 10, 10);
        stages.beginNode(0, "root");
        stages.checkStages(2);
        assertEquals(BudgetOutcome.CONTINUE, stages.outcome());
        stages.checkStages(3);
        assertEquals(BudgetOutcome.STAGES_EXHAUSTED, stages.outcome());
        assertEquals(3, stages.snapshot().stagesBuilt());
        assertEquals(BudgetOutcome.STAGES_EXHAUSTED, stages.checkpoint("root").outcome());

        PlanBudgetGuard alternatives = guard(10, 10, 10, 2);
        alternatives.beginNode(0, "root");
        alternatives.checkAlternatives(2);
        assertEquals(BudgetOutcome.CONTINUE, alternatives.outcome());
        alternatives.checkAlternatives(3);
        assertEquals(BudgetOutcome.ALTERNATIVES_EXHAUSTED, alternatives.outcome());
        assertEquals(3, alternatives.snapshot().alternatives());
        assertTrue(alternatives.snapshot().outcome() != BudgetOutcome.CONTINUE);
    }
}
