package com.gtnhrts.rts.core.event;

/** Stable subscription identifier unique within one event bus. */
public record SubscriptionId(String value) {

    private static final String PATTERN = "[A-Za-z0-9._:-]{1,64}";

    public SubscriptionId {
        if (value == null || !value.matches(PATTERN)) {
            throw new IllegalArgumentException(EventCodes.SUBSCRIPTION_CONFLICT + " invalid subscription id");
        }
    }
}
