package com.gtnhrts.rts.autocore.plan.budget;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.autocore.plan.core.SearchGuard;
import com.gtnhrts.rts.autocore.plan.core.SearchOutcome;
import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.Objects;

/**
 * Single-attempt cooperative budget/cancellation guard. Fixed order at every checkpoint:
 * cancellation, elapsed time, node units, depth, stages, candidates, alternatives. Once terminal
 * it never consumes or counts again and always reports the same outcome. Node units are consumed
 * only by a successful beginNode; other checkpoints never consume units. No wall clock/threads.
 */
public final class PlanBudgetGuard {

    private final PlanBudget limits;
    private final Clock clock;
    private final CancelToken cancelToken;
    private Budget budget;
    private BudgetOutcome outcome = BudgetOutcome.CONTINUE;
    private long nodesVisited;
    private int depthReached;
    private int stagesBuilt;
    private int candidates;
    private int alternatives;
    private long frozenElapsedMillis;
    private String lastNodeKey = "";

    private PlanBudgetGuard(PlanBudget limits, Clock clock, CancelToken cancelToken) {
        this.limits = limits;
        this.clock = clock;
        this.cancelToken = cancelToken;
        reset();
    }

    public static PlanBudgetGuard start(PlanBudget budget, Clock clock, CancelToken cancelToken) {
        if (budget == null || clock == null || cancelToken == null) {
            throw new IllegalArgumentException("budget, clock and cancelToken are required");
        }
        validateNonNegative(budget);
        return new PlanBudgetGuard(budget, clock, cancelToken);
    }

    private static void validateNonNegative(PlanBudget budget) {
        if (budget.maxDepth() < 0 || budget.maxNodes() < 0 || budget.maxMillis() < 0 || budget.maxStages() < 0
                || budget.maxCandidatesPerNode() < 0 || budget.maxAlternativesPerIngredient() < 0) {
            throw new IllegalArgumentException("budget limits must be >= 0");
        }
    }

    /** Resets counters for a fresh single attempt using the same configured limits/clock/token. */
    public void reset() {
        budget = Budget.of(limits.maxMillis(), limits.maxNodes(), clock);
        nodesVisited = 0L;
        depthReached = 0;
        stagesBuilt = 0;
        candidates = 0;
        alternatives = 0;
        lastNodeKey = "";
        outcome = BudgetOutcome.CONTINUE;
        frozenElapsedMillis = 0L;
        if (cancelToken.isCancelled()) {
            finish(BudgetOutcome.CANCELLED);
        } else if (limits.maxMillis() == 0L) {
            finish(BudgetOutcome.TIME_EXHAUSTED);
        } else if (limits.maxNodes() == 0) {
            finish(BudgetOutcome.NODES_EXHAUSTED);
        } else if (limits.maxStages() == 0) {
            finish(BudgetOutcome.STAGES_EXHAUSTED);
        } else if (limits.maxCandidatesPerNode() == 0) {
            finish(BudgetOutcome.CANDIDATES_EXHAUSTED);
        } else if (limits.maxAlternativesPerIngredient() == 0) {
            finish(BudgetOutcome.ALTERNATIVES_EXHAUSTED);
        }
    }

    public void beginNode(int depth, String nodeKey) {
        if (depth < 0) {
            throw new IllegalArgumentException("depth must be >= 0");
        }
        Objects.requireNonNull(nodeKey, "nodeKey");
        if (outcome != BudgetOutcome.CONTINUE) {
            return;
        }
        lastNodeKey = nodeKey;
        if (cancelToken.isCancelled()) {
            finish(BudgetOutcome.CANCELLED);
            return;
        }
        if (elapsedNow() >= limits.maxMillis()) {
            finish(BudgetOutcome.TIME_EXHAUSTED);
            return;
        }
        if (!budget.tryConsume(1L)) {
            finish(BudgetOutcome.NODES_EXHAUSTED);
            return;
        }
        nodesVisited++;
        depthReached = Math.max(depthReached, depth);
        if (depth > limits.maxDepth()) {
            finish(BudgetOutcome.DEPTH_EXHAUSTED);
            return;
        }
        evaluateExistingCounters();
    }

    /** Checks cancellation/time and all previously recorded counters without consuming a unit. */
    public BudgetCheckpoint checkpoint(String nodeKey) {
        Objects.requireNonNull(nodeKey, "nodeKey");
        if (outcome == BudgetOutcome.CONTINUE) {
            lastNodeKey = nodeKey;
            if (cancelToken.isCancelled()) {
                finish(BudgetOutcome.CANCELLED);
            } else if (elapsedNow() >= limits.maxMillis()) {
                finish(BudgetOutcome.TIME_EXHAUSTED);
            } else {
                evaluateExistingCounters();
            }
        }
        return new BudgetCheckpoint(outcome, nodesVisited, depthReached, stagesBuilt, elapsedMillis(), nodeKey);
    }

    public void checkCandidates(int count) {
        requireCount(count);
        if (!beforeCountCheck()) {
            return;
        }
        candidates = Math.max(candidates, count);
        if (count > limits.maxCandidatesPerNode()) {
            finish(BudgetOutcome.CANDIDATES_EXHAUSTED);
        }
    }

    public void checkAlternatives(int count) {
        requireCount(count);
        if (!beforeCountCheck()) {
            return;
        }
        alternatives = Math.max(alternatives, count);
        if (count > limits.maxAlternativesPerIngredient()) {
            finish(BudgetOutcome.ALTERNATIVES_EXHAUSTED);
        }
    }

    public void checkStages(int count) {
        requireCount(count);
        if (!beforeCountCheck()) {
            return;
        }
        stagesBuilt = Math.max(stagesBuilt, count);
        if (count > limits.maxStages()) {
            finish(BudgetOutcome.STAGES_EXHAUSTED);
        }
    }

    public BudgetOutcome outcome() {
        return outcome;
    }

    public boolean terminal() {
        return outcome != BudgetOutcome.CONTINUE;
    }

    public long elapsedMillis() {
        return outcome == BudgetOutcome.CONTINUE ? Math.max(0L, elapsedNow()) : frozenElapsedMillis;
    }

    public BudgetSnapshot snapshot() {
        return new BudgetSnapshot(nodesVisited, limits.maxNodes(), depthReached, limits.maxDepth(), stagesBuilt,
                limits.maxStages(), elapsedMillis(), limits.maxMillis(), candidates, alternatives, outcome);
    }

    /** Adapter for P057 PlanCoreHooks.guard(); P057 calls reset at the start of a solve. */
    public SearchGuard asSearchGuard() {
        PlanBudgetGuard guard = this;
        return new SearchGuard() {
            @Override
            public void reset() {
                guard.reset();
            }

            @Override
            public void beginNode(int depth, String nodeKey) {
                guard.beginNode(depth, nodeKey);
            }

            @Override
            public void checkpoint(String nodeKey) {
                guard.checkpoint(nodeKey);
            }

            @Override
            public void checkCandidates(int count) {
                guard.checkCandidates(count);
            }

            @Override
            public void checkAlternatives(int count) {
                guard.checkAlternatives(count);
            }

            @Override
            public void checkStages(int count) {
                guard.checkStages(count);
            }

            @Override
            public boolean stopped() {
                return guard.outcome != BudgetOutcome.CONTINUE;
            }

            @Override
            public SearchOutcome outcome() {
                if (guard.outcome == BudgetOutcome.CONTINUE) {
                    return null;
                }
                return guard.outcome == BudgetOutcome.CANCELLED ? SearchOutcome.CANCELLED : SearchOutcome.BUDGET;
            }

            @Override
            public long elapsedMillis() {
                return guard.elapsedMillis();
            }
        };
    }

    private boolean beforeCountCheck() {
        if (outcome != BudgetOutcome.CONTINUE) {
            return false;
        }
        if (cancelToken.isCancelled()) {
            finish(BudgetOutcome.CANCELLED);
            return false;
        }
        if (elapsedNow() >= limits.maxMillis()) {
            finish(BudgetOutcome.TIME_EXHAUSTED);
            return false;
        }
        return evaluateExistingCounters();
    }

    private boolean evaluateExistingCounters() {
        if (outcome != BudgetOutcome.CONTINUE) {
            return false;
        }
        if (nodesVisited > limits.maxNodes()) {
            finish(BudgetOutcome.NODES_EXHAUSTED);
        } else if (depthReached > limits.maxDepth()) {
            finish(BudgetOutcome.DEPTH_EXHAUSTED);
        } else if (stagesBuilt > limits.maxStages()) {
            finish(BudgetOutcome.STAGES_EXHAUSTED);
        } else if (candidates > limits.maxCandidatesPerNode()) {
            finish(BudgetOutcome.CANDIDATES_EXHAUSTED);
        } else if (alternatives > limits.maxAlternativesPerIngredient()) {
            finish(BudgetOutcome.ALTERNATIVES_EXHAUSTED);
        }
        return outcome == BudgetOutcome.CONTINUE;
    }

    private long elapsedNow() {
        return Math.max(0L, budget.elapsedMillis());
    }

    private void finish(BudgetOutcome terminalOutcome) {
        if (outcome == BudgetOutcome.CONTINUE) {
            outcome = terminalOutcome;
            frozenElapsedMillis = elapsedNow();
        }
    }

    private static void requireCount(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0");
        }
    }
}
