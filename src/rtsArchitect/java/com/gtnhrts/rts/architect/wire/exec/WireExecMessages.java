package com.gtnhrts.rts.architect.wire.exec;

/** Stable message keys; all seven keys have en_US/zh_CN resources in architect.wire.lang. */
public final class WireExecMessages {
    public static final String LOAD_UNVERIFIED = "rts.architect.wire.loadUnverified";
    public static final String PARTIAL = "rts.architect.wire.partial";
    public static final String MATERIAL_SHORTAGE = "rts.architect.wire.materialShortage";
    public static final String UNCERTAIN = "rts.architect.wire.uncertain";
    public static final String CROSS_NOT_CONNECTED = "rts.architect.wire.crossNotConnected";
    public static final String REUSED = "rts.architect.wire.reused";
    public static final String LOAD_VERIFIED = "rts.architect.wire.loadVerified";
    private WireExecMessages() { }

    public static String keyFor(String code) {
        if (code == null || code.isEmpty()) return LOAD_VERIFIED;
        return switch (code) {
            case WireExecCodes.LOAD_UNVERIFIED -> LOAD_UNVERIFIED;
            case WireExecCodes.CROSS -> CROSS_NOT_CONNECTED;
            case WireExecCodes.SHORTAGE -> MATERIAL_SHORTAGE;
            case WireExecCodes.RETRIES_EXHAUSTED -> PARTIAL;
            case WireExecCodes.BLOCKED -> UNCERTAIN;
            default -> PARTIAL;
        };
    }
}
