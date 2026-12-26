package com.gtnhrts.rts.autocore.plan.diag;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.ShortageCause;
import java.util.Objects;
import java.util.Set;

/** Frozen C04 codes and message-key spelling only; contains no localized prose. */
public final class DiagnosticText {
    public static final String PREFIX = "RTS-PLAN-";
    public static final String STOCK_UNKNOWN = "RTS-PLAN-001";
    public static final String UNSUPPORTED = "RTS-PLAN-002";
    public static final String NO_RECIPE = "RTS-PLAN-003";
    public static final String NO_MACHINE = "RTS-PLAN-004";
    public static final String MISSING_CAPABILITY = "RTS-PLAN-005";
    public static final String CHANGED_ROUTE_OR_QUANTITY = "RTS-PLAN-006";
    public static final String MATERIAL_SHORTAGE = "RTS-PLAN-007";
    public static final String MISSING_TOOL = "RTS-PLAN-008";
    public static final String MISSING_FUEL = "RTS-PLAN-009";
    public static final String BATCH_QUANTUM = "RTS-PLAN-010";
    public static final String ONLY_RECYCLE = "RTS-PLAN-011";
    public static final String DISABLED_BY_PIN = "RTS-PLAN-012";
    public static final String CHANCED_TARGET = "RTS-PLAN-013";
    public static final String UNCONFIRMED_SUPPLY = "RTS-PLAN-014";
    public static final String SHARED_PORT = "RTS-PLAN-015";
    public static final String BUDGET_EXHAUSTED = "RTS-PLAN-016";
    public static final String CANCELLED = "RTS-PLAN-017";
    public static final String STALE = "RTS-PLAN-018";
    private static final Set<String> ERROR_CODES = Set.of(STOCK_UNKNOWN, UNSUPPORTED, NO_RECIPE, NO_MACHINE,
            MISSING_CAPABILITY, CHANGED_ROUTE_OR_QUANTITY, MATERIAL_SHORTAGE, MISSING_TOOL, MISSING_FUEL,
            BATCH_QUANTUM, ONLY_RECYCLE, DISABLED_BY_PIN, SHARED_PORT, BUDGET_EXHAUSTED, STALE);
    private static final Set<String> WARN_CODES = Set.of(CHANCED_TARGET, UNCONFIRMED_SUPPLY);
    private DiagnosticText() { }
    public static String code(int number) {
        if (number < 1 || number > 18) throw new IllegalArgumentException("unknown plan diagnostic number");
        return PREFIX + String.format(java.util.Locale.ROOT, "%03d", number);
    }
    /** Accepts the frozen full spelling or its three-digit suffix and returns the full code. */
    public static String normalizeCode(String code) {
        Objects.requireNonNull(code, "code");
        String suffix = code.startsWith(PREFIX) ? code.substring(PREFIX.length()) : code;
        if (!suffix.matches("0[0-1][0-9]")) throw new IllegalArgumentException("unknown plan diagnostic code");
        int n = Integer.parseInt(suffix);
        String full = PREFIX + suffix;
        if (n < 1 || n > 18) throw new IllegalArgumentException("unknown plan diagnostic code");
        severity(full);
        return full;
    }
    public static String suffix(String code) { return normalizeCode(code).substring(PREFIX.length()); }
    public static boolean isKnown(String code) {
        if (code == null) return false;
        try { normalizeCode(code); return true; } catch (RuntimeException invalid) { return false; }
    }
    public static PlanSeverity severity(String code) {
        String full = code != null && code.startsWith(PREFIX) ? code : PREFIX + (code == null ? "" : code);
        if (ERROR_CODES.contains(full)) return PlanSeverity.ERROR;
        if (WARN_CODES.contains(full)) return PlanSeverity.WARN;
        if (CANCELLED.equals(full)) return PlanSeverity.INFO;
        throw new IllegalArgumentException("unknown plan diagnostic code");
    }
    public static String causeKey(ShortageCause cause) {
        Objects.requireNonNull(cause, "cause");
        return "plan.shortage." + cause.name().toLowerCase(java.util.Locale.ROOT);
    }
    public static String diagKey(String code) { return "plan.diag." + suffix(code); }
    public static String messageKey(String code) { return diagKey(code); }
}
