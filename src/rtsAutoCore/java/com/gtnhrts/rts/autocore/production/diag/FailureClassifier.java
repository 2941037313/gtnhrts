package com.gtnhrts.rts.autocore.production.diag;

import com.gtnhrts.rts.api.plan.ShortageProof;
import java.util.Objects;

/** Structured-code classification only; never inspects player text or exception messages. */
public final class FailureClassifier {
    public enum Category { MATERIAL_SHORTAGE, STATION_CAPABILITY, PORT_OWNERSHIP, RECEIPT_WAIT, OUTPUT_TAILINGS,
        AE2, LP, RECOVERY_CANCEL, CONTRACT_VIOLATION, BUDGET_EXHAUSTED, STOCK_UNKNOWN, EVIDENCE_INCOMPLETE, UNKNOWN }
    private FailureClassifier() { }
    public static Category classify(String code) {
        if (code == null || !code.matches("RTS-(EXEC|PLAN|RES|INT)-[0-9]{3}")) return Category.EVIDENCE_INCOMPLETE;
        if (code.equals("RTS-EXEC-016") || code.equals("RTS-PLAN-016")) return Category.BUDGET_EXHAUSTED;
        if (!code.startsWith("RTS-EXEC-")) return Category.UNKNOWN;
        return switch (code.substring(9)) {
            case "001" -> Category.STOCK_UNKNOWN;
            case "002", "003" -> Category.MATERIAL_SHORTAGE;
            case "004", "005", "020" -> Category.STATION_CAPABILITY;
            case "006", "007", "012", "015" -> Category.PORT_OWNERSHIP;
            case "008", "009", "010", "011", "024" -> Category.RECEIPT_WAIT;
            case "013", "014" -> Category.OUTPUT_TAILINGS;
            case "017", "018", "019" -> Category.AE2;
            case "021", "022", "023" -> Category.LP;
            case "025", "027", "028" -> Category.RECOVERY_CANCEL;
            case "029", "030" -> Category.CONTRACT_VIOLATION;
            default -> Category.UNKNOWN;
        };
    }
    /** Only an authoritative exhausted typed proof can turn a plan gap into material shortage. */
    public static Category classifyPlanGap(com.gtnhrts.rts.api.plan.PlanStatus status, String code,
            ShortageProof proof, boolean terminalExhausted, boolean failuresAuthoritative) {
        Objects.requireNonNull(status, "status");
        if (status == com.gtnhrts.rts.api.plan.PlanStatus.BUDGET_EXHAUSTED || "RTS-EXEC-016".equals(code)
                || "RTS-PLAN-016".equals(code)) return Category.BUDGET_EXHAUSTED;
        if (status == com.gtnhrts.rts.api.plan.PlanStatus.NO_SOLUTION && proof != null
                && terminalExhausted && failuresAuthoritative) return Category.MATERIAL_SHORTAGE;
        return Category.UNKNOWN;
    }
    public static boolean isShortage(Category c) { return c == Category.MATERIAL_SHORTAGE; }
    public static String messageKey(Category c) {
        return "rts.automation.production.diag.category." + c.name().toLowerCase(java.util.Locale.ROOT);
    }
}
