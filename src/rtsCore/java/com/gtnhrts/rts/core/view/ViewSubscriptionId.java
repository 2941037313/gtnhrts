package com.gtnhrts.rts.core.view;

import com.gtnhrts.rts.core.event.EventCodes;

/** Stable subscription id unique within one view store. */
public record ViewSubscriptionId(String value) {

    private static final String PATTERN = "[A-Za-z0-9._:-]{1,64}";

    public ViewSubscriptionId {
        if (value == null || !value.matches(PATTERN)) {
            throw new IllegalArgumentException(EventCodes.SUBSCRIPTION_CONFLICT + " invalid view subscription id");
        }
    }
}
