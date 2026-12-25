package com.gtnhrts.rts.autocore.policy;

/** Immutable revisioned snapshot; rule changes replace the complete object. */
public record PolicySnapshot(PolicyRules rules, long revision, boolean readOnly, long loadedAtTick) {
    public PolicySnapshot {
        if (rules == null) throw new IllegalArgumentException(PolicyCodes.INVALID_OR_DUPLICATE_RULE);
        if (revision < 0L || loadedAtTick < 0L) {
            throw new IllegalArgumentException(PolicyCodes.INVALID_PARAMETER);
        }
    }

    public static PolicySnapshot initial(PolicyRules rules, long tick) {
        return new PolicySnapshot(rules, 1L, false, tick);
    }
}
