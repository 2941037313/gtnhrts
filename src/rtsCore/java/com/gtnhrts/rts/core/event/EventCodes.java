package com.gtnhrts.rts.core.event;

/** Stable event/result codes RTS-EVT-001..008 (not player-facing text). */
public final class EventCodes {

    public static final String INVALID_EVENT = "RTS-EVT-001";
    public static final String SUBSCRIPTION_CONFLICT = "RTS-EVT-002";
    public static final String TOPIC_UNSUPPORTED = "RTS-EVT-003";
    public static final String STALE = "RTS-EVT-004";
    public static final String REJECTED = "RTS-EVT-005";
    public static final String CONFLICT = "RTS-EVT-006";
    public static final String TYPE_MISMATCH = "RTS-EVT-007";
    public static final String VIEW_CAPACITY = "RTS-EVT-008";

    private EventCodes() {
    }
}
