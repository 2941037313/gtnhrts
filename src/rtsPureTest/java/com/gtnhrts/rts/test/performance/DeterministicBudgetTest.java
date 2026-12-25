package com.gtnhrts.rts.test.performance;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.plan.CostTerm;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.PlanMode;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.autocore.plan.budget.*;
import com.gtnhrts.rts.autocore.plan.cost.PlanHashes;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** P142 deterministic gates: counters/hashes, never wall-clock thresholds. */
final class DeterministicBudgetTest {
    private static final Clock CLOCK = new Clock() {
        @Override public long epochMillis() { return 0L; }
        @Override public long monotonicNanos() { return 0L; }
    };
    private static PlanPolicy policy() {
        return new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false,
                List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL, CostTerm.DURATION,
                        CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), "v1");
    }

    @Test
    void nodeLimitStopsExactlyAtLimitWithoutPartialStagesAndIsRepeatable() {
        PlanBudget budget = new PlanBudget(4, 7, 1000L, 10, 8, 4);
        for (int run = 0; run < 3; run++) {
            PlanBudgetGuard guard = PlanBudgetGuard.start(budget, CLOCK, CancelToken.none());
            for (int i = 0; i < 50 && !guard.terminal(); i++) guard.beginNode(i % 5, "n" + i);
            assertEquals(BudgetOutcome.NODES_EXHAUSTED, guard.outcome());
            assertEquals(7L, guard.snapshot().nodesVisited());
            assertEquals(0, guard.snapshot().stagesBuilt());
        }
    }

    @Test
    void zeroTimeBudgetTerminatesBeforeAnyConsumption() {
        PlanBudgetGuard guard = PlanBudgetGuard.start(new PlanBudget(4, 100, 0L, 10, 8, 4), CLOCK, CancelToken.none());
        assertEquals(BudgetOutcome.TIME_EXHAUSTED, guard.outcome());
        assertTrue(guard.terminal());
        guard.beginNode(0, "root");
        assertEquals(0L, guard.snapshot().nodesVisited());
        assertEquals(0, guard.snapshot().stagesBuilt());
    }

    @Test
    void cancellationIsStickyAndNoFurtherNodesAreCounted() {
        AtomicInteger calls = new AtomicInteger();
        CancelToken cancel = () -> calls.incrementAndGet() >= 3;
        PlanBudgetGuard guard = PlanBudgetGuard.start(PlanBudget.standard(), CLOCK, cancel);
        for (int i = 0; i < 20 && !guard.terminal(); i++) guard.beginNode(0, "n" + i);
        long frozen = guard.snapshot().nodesVisited();
        assertEquals(BudgetOutcome.CANCELLED, guard.outcome());
        guard.beginNode(0, "late");
        assertEquals(frozen, guard.snapshot().nodesVisited());
        assertEquals(BudgetOutcome.CANCELLED, guard.outcome());
    }

    @Test
    void policyAndBudgetHashesAreCanonicalStableAndSensitive() {
        String hash = PlanHashes.policyHash(policy(), PlanBudget.standard());
        assertTrue(hash.matches("[0-9a-f]{64}"));
        assertEquals(hash, PlanHashes.policyHash(policy(), PlanBudget.standard()));
        assertNotEquals(hash, PlanHashes.policyHash(policy(), new PlanBudget(49, 120_000, 6000L, 2048, 300, 64)));
        assertNotEquals(hash, PlanHashes.policyHash(policy(), new PlanBudget(48, 120_000, 6000L, 2048, 300, 65)));
    }
}
