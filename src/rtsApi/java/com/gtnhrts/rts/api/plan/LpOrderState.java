package com.gtnhrts.rts.api.plan;

/** C05 Logistic Pipes order state; there is no cancellation state. */
public enum LpOrderState { RECORDED, SUBMITTED, AWAITING, PARTIAL, FULFILLED, TIMEOUT, WINDOW_INTERRUPTED, STALE }
