package com.gtnhrts.rts.autocore.storage.flow;

import java.util.Objects;

/** P043 flow policy hints forwarded to P042/P032; no slot/capacity calculation is done here. */
public record FlowConstraints(boolean allowPartial, boolean wholeStackOnly, boolean wholeContainerOnly,
        boolean preserveHotbar, boolean allowHotbarForFetch, int maxBatches, int maxClicksPerStep) {
    public FlowConstraints {
        if (maxBatches < 1 || maxBatches > 64) {
            throw new IllegalArgumentException("maxBatches must be within 1..64");
        }
        if (maxClicksPerStep < 1 || maxClicksPerStep > 64) {
            throw new IllegalArgumentException("maxClicksPerStep must be within 1..64");
        }
    }

    public static FlowConstraints defaults(FlowKind kind) {
        Objects.requireNonNull(kind, "kind");
        return new FlowConstraints(kind != FlowKind.FETCH, false, false, true, false, 8, 10);
    }
}
