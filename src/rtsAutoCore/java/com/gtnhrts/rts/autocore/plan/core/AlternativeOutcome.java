package com.gtnhrts.rts.autocore.plan.core;

/** Typed outcome of one anyOf alternative attempt; legacy callers without types see UNSPECIFIED. */
public enum AlternativeOutcome {
    STOCK_HELD,
    PLAN_PRODUCED,
    PLAN_PRODUCTION_FAILED,
    PLAN_PRODUCTION_INSUFFICIENT,
    LEGACY_UNSPECIFIED
}
