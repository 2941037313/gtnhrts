package com.gtnhrts.rts.automation.storage.ae2;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Frozen code mapping and AE2 numeric/terminal vocabulary; no second protocol or new RTS code. */
public final class Ae2Codes {

    public static final String PROVIDER_ID = "ae2.terminal";
    public static final String ITEM_TERMINAL_TYPE = "ae2.terminal.item";
    public static final String RTS_RES_003 = "RTS-RES-003";
    public static final String RTS_RES_005 = "RTS-RES-005";
    public static final String RTS_RES_013 = "RTS-RES-013";
    public static final String RTS_EXEC_017 = "RTS-EXEC-017";
    public static final String RTS_EXEC_018 = "RTS-EXEC-018";
    public static final String RTS_EXEC_020 = "RTS-EXEC-020";
    public static final Set<String> ALLOWED_CODES = Set.of(RTS_RES_003, RTS_RES_005, RTS_RES_013,
            RTS_EXEC_017, RTS_EXEC_018, RTS_EXEC_020);
    public static final Set<String> SUPPORTED_TERMINAL_TYPES = Set.of(ITEM_TERMINAL_TYPE);

    private Ae2Codes() {
    }

    public static boolean isAllowedDiagnostic(String code) {
        return code != null && ALLOWED_CODES.contains(code);
    }

    public static boolean isSupportedTerminalType(String terminalType) {
        return terminalType != null && SUPPORTED_TERMINAL_TYPES.contains(terminalType);
    }

    /** Primary diagnostic code for a state; stable states have none. */
    public static String defaultDiagnostic(Ae2SyncState state) {
        return switch (state) {
            case UNBOUND, OPENING, SYNCING, OUT_OF_RANGE -> RTS_RES_013;
            case STABLE, EMPTY_CONFIRMED -> "";
            case PERMISSION_DENIED -> RTS_EXEC_018;
            case WINDOW_INTERRUPTED -> RTS_EXEC_020;
            case UNAVAILABLE -> RTS_RES_003;
        };
    }

    /**
     * Diagnostic list for an UNKNOWN StorageSnapshot: explicit allowed code (or state default)
     * first; UNBOUND/OPENING/SYNCING also carry RTS-EXEC-017 for the P071 empty/network gate.
     */
    public static List<String> snapshotDiagnosticCodes(Ae2SyncState state, String explicitCode) {
        if (state == Ae2SyncState.STABLE || state == Ae2SyncState.EMPTY_CONFIRMED) {
            return List.of();
        }
        String primary = isAllowedDiagnostic(explicitCode) ? explicitCode : defaultDiagnostic(state);
        List<String> codes = new ArrayList<>();
        if (!primary.isEmpty()) {
            codes.add(primary);
        }
        if ((state == Ae2SyncState.UNBOUND || state == Ae2SyncState.OPENING || state == Ae2SyncState.SYNCING)
                && !codes.contains(RTS_EXEC_017)) {
            codes.add(RTS_EXEC_017);
        }
        return List.copyOf(codes);
    }
}
