package com.gtnhrts.rts.autocore.plan.core;

/** Optional frontier seam used by P062 incremental/abort adapters. */
public interface SearchFrontier {

    void push(SearchNode node);

    SearchNode poll();

    void clear();

    boolean isEmpty();
}
