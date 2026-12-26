package com.gtnhrts.rts.addons.research.thaum;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable solver result. A failed/partial verdict never carries executable moves; budget
 * exhaustion is therefore never executed or reported as "no solution".
 */
public record ResearchPlan(ResearchPlanStatus status, List<ResearchMove> moves, List<String> proof,
        List<String> whyNot, ResearchBudget budget, Stats stats) {
    public record Stats(int expansions, int exploredStates, int maxDepthReached, int clicks,
            int placedNodes, int combinedNodes) {
        public Stats {
            if (expansions < 0 || exploredStates < 0 || maxDepthReached < 0 || clicks < 0
                    || placedNodes < 0 || combinedNodes < 0)
                throw new IllegalArgumentException("stats must be >= 0");
            if (clicks != placedNodes + combinedNodes || maxDepthReached > clicks)
                throw new IllegalArgumentException("inconsistent search stats");
        }
    }

    public ResearchPlan {
        Objects.requireNonNull(status, "status");
        moves = List.copyOf(Objects.requireNonNull(moves, "moves"));
        proof = List.copyOf(Objects.requireNonNull(proof, "proof"));
        whyNot = List.copyOf(Objects.requireNonNull(whyNot, "whyNot"));
        budget = Objects.requireNonNull(budget, "budget");
        stats = Objects.requireNonNull(stats, "stats");
        if (status == ResearchPlanStatus.READY) {
            if (moves.isEmpty() || proof.isEmpty() || !whyNot.isEmpty())
                throw new IllegalArgumentException("READY needs moves/proof and no whyNot");
        } else if (status == ResearchPlanStatus.COMPLETE) {
            if (!moves.isEmpty() || proof.isEmpty() || !whyNot.isEmpty())
                throw new IllegalArgumentException("COMPLETE has proof, no moves and no whyNot");
        } else if (!moves.isEmpty() || !proof.isEmpty() || whyNot.isEmpty()) {
            throw new IllegalArgumentException("a non-actionable plan has whyNot and no moves/proof");
        }
    }

    public boolean actionable() { return status == ResearchPlanStatus.READY || status == ResearchPlanStatus.COMPLETE; }

    public List<String> sortedProof() {
        List<String> copy = new ArrayList<>(proof);
        Collections.sort(copy);
        return List.copyOf(copy);
    }
}
