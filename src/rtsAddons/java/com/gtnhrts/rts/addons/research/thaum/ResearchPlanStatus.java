package com.gtnhrts.rts.addons.research.thaum;

/** Solver verdict. Only READY (proven moves) and COMPLETE (already connected) are actionable. */
public enum ResearchPlanStatus {
    COMPLETE,
    READY,
    NO_PROOF,
    UNSUPPORTED,
    UNSOLVABLE,
    BUDGET_EXHAUSTED,
    CANCELLED
}
