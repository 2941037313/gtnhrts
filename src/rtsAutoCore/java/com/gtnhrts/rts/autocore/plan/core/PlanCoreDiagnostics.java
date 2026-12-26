package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Deterministic diagnostics for the pure core; only existing C04 codes are generated. */
public final class PlanCoreDiagnostics {

    public static final String STOCK_UNKNOWN = "RTS-PLAN-001";
    public static final String UNSUPPORTED = "RTS-PLAN-002";
    public static final String BATCH_QUANTUM = "RTS-PLAN-010";
    public static final String CHANCED_TARGET = "RTS-PLAN-013";
    public static final String UNCREDITED_SUPPLY = "RTS-PLAN-014";
    public static final String SHARED_PORT = "RTS-PLAN-015";
    public static final String BUDGET_EXHAUSTED = "RTS-PLAN-016";
    public static final String CANCELLED = "RTS-PLAN-017";
    public static final String STALE_PLAN = "RTS-PLAN-018";
    public static final String KEY_PREFIX = "rts.automation.plan.core.diag.";

    private static final Comparator<PlanDiagnostic> ORDER = Comparator
            .comparing(PlanDiagnostic::code)
            .thenComparing(PlanDiagnostic::nodeKey)
            .thenComparing(PlanDiagnostic::messageKey)
            .thenComparingInt(d -> d.severity().ordinal())
            .thenComparing(d -> argsCanonical(d.args()));

    private PlanCoreDiagnostics() {
    }

    public static PlanDiagnostic diagnostic(String code, PlanSeverity severity, String reason,
            String nodeKey, Map<String, Object> args) {
        Objects.requireNonNull(code, "code");
        if (!List.of(STOCK_UNKNOWN, UNSUPPORTED, "RTS-PLAN-007", "RTS-PLAN-008",
                "RTS-PLAN-009", BATCH_QUANTUM, CHANCED_TARGET, UNCREDITED_SUPPLY,
                "RTS-PLAN-015", BUDGET_EXHAUSTED, CANCELLED, STALE_PLAN).contains(code)) {
            throw new IllegalArgumentException("unsupported plan-core diagnostic code");
        }
        Objects.requireNonNull(severity, "severity");
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason required");
        }
        String node = nodeKey == null || nodeKey.isBlank() ? "plan" : nodeKey;
        return new PlanDiagnostic(code, severity, KEY_PREFIX + reason, cleanArgs(args), -1, node);
    }

    public static List<PlanDiagnostic> distinctSorted(List<PlanDiagnostic> diagnostics) {
        Objects.requireNonNull(diagnostics, "diagnostics");
        List<PlanDiagnostic> copy = new ArrayList<>();
        for (PlanDiagnostic diagnostic : diagnostics) {
            copy.add(Objects.requireNonNull(diagnostic, "diagnostic"));
        }
        copy.sort(ORDER);
        List<PlanDiagnostic> unique = new ArrayList<>();
        for (PlanDiagnostic diagnostic : copy) {
            if (unique.isEmpty() || compare(unique.get(unique.size() - 1), diagnostic) != 0) {
                unique.add(diagnostic);
            }
        }
        return Collections.unmodifiableList(unique);
    }

    public static int compare(PlanDiagnostic left, PlanDiagnostic right) {
        return ORDER.compare(left, right);
    }

    static Map<String, Object> cleanArgs(Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return Collections.emptyMap();
        }
        TreeMap<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("arg key required");
            }
            Object value = entry.getValue();
            if (!(value instanceof String || value instanceof Integer || value instanceof Boolean)) {
                throw new IllegalArgumentException("args allow only String/Integer/Boolean");
            }
            sorted.put(key, value);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }

    public static String argsCanonical(Map<String, Object> args) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Object> entry : new TreeMap<>(args).entrySet()) {
            Object value = entry.getValue();
            String tag;
            String text;
            if (value instanceof String s) {
                tag = "s";
                text = s;
            } else if (value instanceof Integer i) {
                tag = "i";
                text = Integer.toString(i);
            } else if (value instanceof Boolean b) {
                tag = "b";
                text = Boolean.toString(b);
            } else {
                throw new IllegalArgumentException("unsupported arg type");
            }
            out.append(entry.getKey().length()).append(':').append(entry.getKey())
                    .append('=').append(tag).append(':').append(text.length()).append(':')
                    .append(text).append(';');
        }
        return out.toString();
    }
}
