package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionSource;

/** Existing C06/P025 codes only; this package introduces no new RTS-SAFE codes or RTS-BLD codes. */
public final class SafetyCodes {
    public static final String PROTECTION_DENIED = "RTS-BLD-017";
    public static final String PROTECTION_UNKNOWN = "RTS-BLD-018";
    public static final String TARGET_STALE = "RTS-BLD-019";
    public static final String DEMOLITION_UNCONFIRMED = "RTS-BLD-020";
    public static final String TOOL_UNSAFE = "RTS-BLD-021";
    public static final String BUILD_BLOCKED = "RTS-BLD-032";
    public static final String LIMIT_EXCEEDED = "RTS-BLD-007";
    public static final String DIMENSION_MISMATCH = "RTS-BLD-015";
    public static final String CHUNK_UNLOADED = "RTS-BLD-016";
    public static final String PERMISSION_DENIED = "RTS-CORE-015";
    // P047 policy codes are opaque diagnostics supplied through BuildScopePort.
    private SafetyCodes() { }
    public static String messageKey(String code) {
        if (code == null) return "";
        return switch (code) {
            case PROTECTION_DENIED -> "rts.archcore.safety.protection.denied";
            case PROTECTION_UNKNOWN -> "rts.archcore.safety.protection.unknown";
            case TARGET_STALE -> "rts.archcore.safety.target.stale";
            case DEMOLITION_UNCONFIRMED -> "rts.archcore.safety.demolition.unconfirmed";
            case TOOL_UNSAFE -> "rts.archcore.safety.tool.unsafe";
            case BUILD_BLOCKED -> "rts.archcore.safety.build.blocked";
            case LIMIT_EXCEEDED -> "rts.archcore.safety.limit.exceeded";
            case DIMENSION_MISMATCH -> "rts.archcore.safety.dimension.mismatch";
            case CHUNK_UNLOADED -> "rts.archcore.safety.chunk.unloaded";
            case PERMISSION_DENIED -> "rts.archcore.safety.permission.denied";
            default -> "rts.archcore.safety.blocked";
        };
    }
    public static SafetyVerdict deny(String code, ProtectionSource source, String detail, java.util.List<String> conflicts, long revision) {
        return new SafetyVerdict(ProtectionDecision.DENY, source, code, messageKey(code), detail, conflicts, revision);
    }
    public static SafetyVerdict unknown(String code, ProtectionSource source, String detail, long revision) {
        return new SafetyVerdict(ProtectionDecision.UNKNOWN, source, code, messageKey(code), detail, java.util.List.of(), revision);
    }
    public static SafetyVerdict allow(ProtectionSource source, long revision) {
        return new SafetyVerdict(ProtectionDecision.ALLOW, source, "", "", "", java.util.List.of(), revision);
    }
}
