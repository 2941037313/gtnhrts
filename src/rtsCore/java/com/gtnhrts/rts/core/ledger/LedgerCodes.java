package com.gtnhrts.rts.core.ledger;

/** Stable C02 result codes and ledger message keys. */
public final class LedgerCodes {

    public static final String NO_OBSERVATION = "RTS-RES-001";
    public static final String INSUFFICIENT = "RTS-RES-002";
    public static final String MATCH_UNSUPPORTED = "RTS-RES-004";
    public static final String NOT_FOUND = "RTS-RES-006";
    public static final String INVALID = "RTS-RES-007";
    public static final String WHOLE_UNIT = "RTS-RES-008";
    public static final String EXPIRED = "RTS-RES-009";
    public static final String SLOT_CONFLICT = "RTS-RES-010";
    public static final String LOST = "RTS-RES-012";
    public static final String CLAIM_INVALID = "RTS-RES-014";
    public static final String INCONSISTENT = "RTS-RES-015";
    public static final String PRESENT_MISMATCH = "RTS-RES-017";

    public static final String KEY_EXPIRED = "rts.core.ledger.expired";
    public static final String KEY_LOST = "rts.core.ledger.lost";
    public static final String KEY_REBUILT = "rts.core.ledger.rebuilt";
    public static final String KEY_LOADED_DOWNGRADED = "rts.core.ledger.loaded-downgraded";
    public static final String KEY_INCONSISTENT = "rts.core.ledger.inconsistent";
    public static final String KEY_PERSIST_FAILED = "rts.core.ledger.persist-failed";
    public static final String KEY_CLAIM_RELEASED = "rts.core.ledger.claim-released";
    public static final String KEY_CLAIM_LOST = "rts.core.ledger.claim-lost";
    public static final String KEY_RECORD_UNREADABLE = "rts.core.ledger.record-unreadable";

    private LedgerCodes() {
    }
}
