package com.gtnhrts.rts.automation.storage.lp;

/** Observed recovery facts; pure flags, no world/table handles or inventory values. */
public record LpRecoveryCheck(long tick, boolean sameWorld, boolean sameTable, boolean tableConfirmed,
        boolean orderEvidencePresent) {

    public LpRecoveryCheck {
        if (tick < 0) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
    }
}
