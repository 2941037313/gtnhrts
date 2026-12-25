package com.gtnhrts.rts.autocore.plan.batch;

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

/** Stable P058 diagnostic factory; only existing C04 codes are emitted. */
public final class BatchDiagnostics {

    public static final String UNSUPPORTED = "RTS-PLAN-002";
    public static final String MISSING_CAPABILITY = "RTS-PLAN-005";
    public static final String QUANTUM = "RTS-PLAN-010";
    public static final String SHARED_PORT = "RTS-PLAN-015";
    public static final String LIMIT = "RTS-PLAN-016";
    public static final String KEY_PREFIX = "rts.automation.plan.batch.diag.";

    public static final String NO_YIELD = "no_yield";
    public static final String QUANTUM_INVALID = "quantum_invalid";
    public static final String SLOTS_INSUFFICIENT = "slots_insufficient";
    public static final String LIMIT_EXCEEDED = "limit_exceeded";
    public static final String SLOT_LIMIT_EXCEEDED = "slot_limit_exceeded";
    public static final String NO_STATION = "no_station";
    public static final String UNKNOWN_PORT = "unknown_port";
    public static final String OWNER_MISMATCH = "owner_mismatch";
    public static final String TYPE_MISMATCH = "type_mismatch";
    public static final String UNKNOWN_FILTER = "unknown_filter";
    public static final String FILTER_CONFLICT = "filter_conflict";
    public static final String PORT_CONFLICT = "port_conflict";
    public static final String CAPACITY = "capacity";

    private static final Comparator<PlanDiagnostic> ORDER = Comparator
            .comparing(PlanDiagnostic::code)
            .thenComparing(PlanDiagnostic::nodeKey)
            .thenComparing(PlanDiagnostic::messageKey)
            .thenComparingInt(diagnostic -> diagnostic.severity().ordinal())
            .thenComparing(diagnostic -> argsCanonical(diagnostic.args()));

    private BatchDiagnostics() {
    }

    public static PlanDiagnostic diagnostic(String code, PlanSeverity severity, String reason,
            String nodeKey, Map<String, Object> args) {
        Objects.requireNonNull(code, "code");
        if (!List.of(UNSUPPORTED, MISSING_CAPABILITY, QUANTUM, SHARED_PORT, LIMIT).contains(code)) {
            throw new IllegalArgumentException("unsupported batch diagnostic code");
        }
        Objects.requireNonNull(severity, "severity");
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason required");
        }
        String node = nodeKey == null || nodeKey.isBlank() ? "batch" : nodeKey;
        return new PlanDiagnostic(code, severity, KEY_PREFIX + reason, cleanArgs(args), -1, node);
    }

    public static PlanDiagnostic issue(String code, String reason, String nodeKey,
            Map<String, Object> args) {
        return diagnostic(code, PlanSeverity.WARN, reason, nodeKey, args);
    }

    public static List<PlanDiagnostic> sorted(List<PlanDiagnostic> diagnostics) {
        Objects.requireNonNull(diagnostics, "diagnostics");
        List<PlanDiagnostic> copy = new ArrayList<>();
        for (PlanDiagnostic diagnostic : diagnostics) {
            copy.add(Objects.requireNonNull(diagnostic, "diagnostic"));
        }
        copy.sort(ORDER);
        List<PlanDiagnostic> unique = new ArrayList<>();
        for (PlanDiagnostic diagnostic : copy) {
            if (unique.isEmpty() || ORDER.compare(unique.get(unique.size() - 1), diagnostic) != 0) {
                unique.add(diagnostic);
            }
        }
        return Collections.unmodifiableList(unique);
    }

    private static Map<String, Object> cleanArgs(Map<String, Object> args) {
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

    private static String argsCanonical(Map<String, Object> args) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Object> entry : new TreeMap<>(args).entrySet()) {
            Object value = entry.getValue();
            String tag;
            String text;
            if (value instanceof String string) {
                tag = "s";
                text = string;
            } else if (value instanceof Integer integer) {
                tag = "i";
                text = Integer.toString(integer);
            } else {
                tag = "b";
                text = Boolean.toString((Boolean) value);
            }
            out.append(entry.getKey().length()).append(':').append(entry.getKey()).append('=')
                    .append(tag).append(':').append(text.length()).append(':').append(text)
                    .append(';');
        }
        return out.toString();
    }
}
