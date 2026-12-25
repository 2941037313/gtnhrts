package com.gtnhrts.rts.api.plan;

/** C05 production-order lifecycle. */
public enum OrderState { PLANNING, READY, RUNNING, WAITING, PAUSED, NEEDS_ATTENTION, RECOVERING, COMPLETED, FAILED, CANCELLED }
