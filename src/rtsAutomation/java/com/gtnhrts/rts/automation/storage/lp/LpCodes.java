package com.gtnhrts.rts.automation.storage.lp;

import java.util.Set;

/** Frozen LP/storage/data codes and tick constants; never introduces a second protocol. */
public final class LpCodes {

    public static final String PROVIDER_ID = "lp.request_table";
    public static final String DATA_KIND = "lp-orders";
    public static final int DATA_VERSION = 1;
    public static final int SLOT_COUNT = 27;
    public static final int QUIET_TICKS = 4;
    public static final int INSUFFICIENT_QUIET_TICKS = 20;
    public static final int TIMEOUT_TICKS = 600;

    public static final String EXEC_020 = "RTS-EXEC-020";
    public static final String EXEC_021 = "RTS-EXEC-021";
    public static final String EXEC_022 = "RTS-EXEC-022";
    public static final String EXEC_023 = "RTS-EXEC-023";
    public static final String EXEC_030 = "RTS-EXEC-030";
    public static final String RES_005 = "RTS-RES-005";
    public static final String RES_010 = "RTS-RES-010";
    public static final String RES_011 = "RTS-RES-011";
    public static final String RES_013 = "RTS-RES-013";
    public static final String RES_016 = "RTS-RES-016";
    public static final String RES_017 = "RTS-RES-017";
    public static final String DATA_001 = "RTS-DATA-001";
    public static final String DATA_002 = "RTS-DATA-002";
    public static final String DATA_003 = "RTS-DATA-003";
    public static final String DATA_004 = "RTS-DATA-004";
    public static final String DATA_005 = "RTS-DATA-005";

    public static final Set<String> DATA_CODES = Set.of(DATA_001, DATA_002, DATA_003, DATA_004, DATA_005);
    public static final Set<String> DIAGNOSTIC_CODES = Set.of(EXEC_020, EXEC_021, EXEC_022, EXEC_023,
            EXEC_030, RES_005, RES_010, RES_011, RES_013, RES_016, RES_017, DATA_001, DATA_002, DATA_003,
            DATA_004, DATA_005);

    private LpCodes() {
    }

    public static boolean isDiagnosticCode(String code) {
        return code != null && DIAGNOSTIC_CODES.contains(code);
    }

    public static String dataCode(String code, String fallback) {
        return code != null && DATA_CODES.contains(code) ? code : fallback;
    }
}
