package com.gtnhrts.rts.autocore.plan.core;

/**
 * Budget/stop seam for one solve. A fresh default guard is created for every solve; an injected
 * P062 guard can additionally observe cancellation and wall-clock deadlines.
 */
public interface SearchGuard {

    void reset();

    void beginNode(int depth, String nodeKey);

    void checkpoint(String nodeKey);

    void checkCandidates(int count);

    void checkAlternatives(int count);

    void checkStages(int count);

    boolean stopped();

    /** BUDGET or CANCELLED only when stopped; null while the search may continue. */
    SearchOutcome outcome();

    /** Evidence only; deterministic default is zero and no route decision may depend on it. */
    default long elapsedMillis() {
        return 0L;
    }
}
