package com.gtnhrts.rts.addons.crops.exec;

import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import java.util.LinkedHashMap;
import java.util.Map;

/** C08/P123 module diagnostics; stable machine codes, never exception text or display names. */
public final class CropExecDiagnostics {
    public static final String NOT_PLANNED_TARGET = "RTS-CROPS-101";
    public static final String SITE_REQUIREMENT = "RTS-CROPS-102";
    public static final String MATERIAL_UNAVAILABLE = "RTS-CROPS-103";
    public static final String DANGEROUS_SITE = "RTS-CROPS-104";
    public static final String TOOL_DURABILITY = "RTS-CROPS-105";
    public static final String RECEIPT_UNCONFIRMED = "RTS-CROPS-106";
    public static final String DROPS_NOT_STORED = "RTS-CROPS-107";
    public static final String LAST_SOURCE_PROTECTED = "RTS-CROPS-108";
    public static final String INVALID_ARGS = "RTS-CROPS-109";
    public static final String MSG_PREFIX = "rts.crops.exec.";
    private CropExecDiagnostics() { }
    public static String messageKey(String code) {
        return MSG_PREFIX + switch (code) {
            case NOT_PLANNED_TARGET -> "notPlannedTarget";
            case SITE_REQUIREMENT -> "siteRequirement";
            case MATERIAL_UNAVAILABLE -> "materialUnavailable";
            case DANGEROUS_SITE -> "dangerousSite";
            case TOOL_DURABILITY -> "toolDurability";
            case RECEIPT_UNCONFIRMED -> "receiptUnconfirmed";
            case DROPS_NOT_STORED -> "dropsNotStored";
            case LAST_SOURCE_PROTECTED -> "lastSourceProtected";
            case INVALID_ARGS -> "invalidArgs";
            default -> "receiptUnconfirmed";
        };
    }
    public static InstructionResult failed(com.gtnhrts.rts.api.core.InstructionId id, String code,
            CropExecEvidence evidence, long tick) {
        return result(id, InstructionStatus.FAILED, code, evidence, tick);
    }
    public static InstructionResult result(com.gtnhrts.rts.api.core.InstructionId id, InstructionStatus status,
            String code, CropExecEvidence evidence, long tick) {
        String key = code == null || code.isEmpty() ? "" : messageKey(code);
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        if (evidence != null) values.putAll(evidence.values());
        if (!status.isTerminal()) throw new IllegalArgumentException("not terminal");
        return InstructionResult.terminal(id, status, code == null ? "" : code, key, values, tick);
    }
}
