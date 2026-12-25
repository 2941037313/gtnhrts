package com.gtnhrts.rts.autocore.machine.topology;

/** Existing C02/C03 codes are reused; P055 introduces no new RTS error range. */
public final class TopologyCodes {
    public static final String UNKNOWN = "RTS-RES-003";
    public static final String CONFLICT = "RTS-RES-005";
    public static final String DUPLICATE = "RTS-RES-010";
    public static final String INVALID = "RTS-RES-015";
    public static final String PARTIAL = "RTS-INT-007";

    private TopologyCodes() {
    }

    public static String messageKey(String detail) {
        return "rts.automation.machine.topology." + detail;
    }
}
