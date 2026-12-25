package com.gtnhrts.rts.autocore.policy;

/** Direction capability for a storage rule. NONE and one-way restrictions are stricter than grants. */
public enum AccessMode {
    FULL,
    FETCH_ONLY,
    DEPOSIT_ONLY,
    NONE;

    public boolean permitsFetch() {
        return this == FULL || this == FETCH_ONLY;
    }

    public boolean permitsDeposit() {
        return this == FULL || this == DEPOSIT_ONLY;
    }
}
