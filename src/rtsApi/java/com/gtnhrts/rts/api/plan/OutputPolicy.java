package com.gtnhrts.rts.api.plan;

import java.util.Objects;

/** C05 disposition policy for main/extra/tailings outputs. */
public record OutputPolicy(OutputDisposition main, OutputDisposition guaranteedExtras, OutputDisposition chancedExtras,
        TailingsDisposition tailings, boolean releaseRequiresEmptyPorts, int maxLocalTopUps, int maxOrderReplans) {
    public OutputPolicy {
        Objects.requireNonNull(main, "main");
        Objects.requireNonNull(guaranteedExtras, "guaranteedExtras");
        Objects.requireNonNull(chancedExtras, "chancedExtras");
        Objects.requireNonNull(tailings, "tailings");
        if (maxLocalTopUps < 0 || maxOrderReplans < 0) {
            throw new IllegalArgumentException("maxLocalTopUps and maxOrderReplans must be >= 0");
        }
    }
}
