package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.plan.PlanBudget;
import java.util.Objects;

/** Deterministic node/depth/stage/candidate/alternative guard with no wall clock or threads. */
public final class CountingGuard implements SearchGuard {

    private final int maxDepth;
    private final int maxNodes;
    private final int maxStages;
    private final int maxCandidatesPerNode;
    private final int maxAlternativesPerIngredient;
    private int nodesVisited;
    private boolean stopped;
    private SearchOutcome outcome;

    public CountingGuard(PlanBudget budget) {
        Objects.requireNonNull(budget, "budget");
        this.maxDepth = budget.maxDepth();
        this.maxNodes = budget.maxNodes();
        this.maxStages = budget.maxStages();
        this.maxCandidatesPerNode = budget.maxCandidatesPerNode();
        this.maxAlternativesPerIngredient = budget.maxAlternativesPerIngredient();
    }

    public CountingGuard(int maxDepth, int maxNodes, int maxStages, int maxCandidatesPerNode,
            int maxAlternativesPerIngredient) {
        if (maxDepth < 0 || maxNodes < 0 || maxStages < 0 || maxCandidatesPerNode < 0
                || maxAlternativesPerIngredient < 0) {
            throw new IllegalArgumentException("guard limits must be >= 0");
        }
        this.maxDepth = maxDepth;
        this.maxNodes = maxNodes;
        this.maxStages = maxStages;
        this.maxCandidatesPerNode = maxCandidatesPerNode;
        this.maxAlternativesPerIngredient = maxAlternativesPerIngredient;
    }

    public long nodesVisited() {
        return nodesVisited;
    }

    public int stagesLimit() {
        return maxStages;
    }

    public int candidatesLimit() {
        return maxCandidatesPerNode;
    }

    public int alternativesLimit() {
        return maxAlternativesPerIngredient;
    }

    public int depthLimit() {
        return maxDepth;
    }

    @Override
    public void reset() {
        nodesVisited = 0;
        stopped = false;
        outcome = null;
    }

    @Override
    public void beginNode(int depth, String nodeKey) {
        if (depth < 0) {
            throw new IllegalArgumentException("depth must be >= 0");
        }
        if (stopped) {
            return;
        }
        if (maxDepth == 0 || depth > maxDepth || nodesVisited >= maxNodes) {
            stop();
            return;
        }
        nodesVisited++;
    }

    @Override
    public void checkpoint(String nodeKey) {
        // No wall-clock checks in the deterministic default; P062 may override this method.
        if (nodesVisited > maxNodes) {
            stop();
        }
    }

    @Override
    public void checkCandidates(int count) {
        requireCount(count);
        if (!stopped && count > maxCandidatesPerNode) {
            stop();
        }
    }

    @Override
    public void checkAlternatives(int count) {
        requireCount(count);
        if (!stopped && count > maxAlternativesPerIngredient) {
            stop();
        }
    }

    @Override
    public void checkStages(int count) {
        requireCount(count);
        if (!stopped && count > maxStages) {
            stop();
        }
    }

    @Override
    public boolean stopped() {
        return stopped;
    }

    @Override
    public SearchOutcome outcome() {
        return outcome;
    }

    private void stop() {
        if (!stopped) {
            stopped = true;
            outcome = SearchOutcome.BUDGET;
        }
    }

    private static void requireCount(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0");
        }
    }
}
