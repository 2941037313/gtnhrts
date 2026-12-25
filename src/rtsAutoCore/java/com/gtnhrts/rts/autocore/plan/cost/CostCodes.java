package com.gtnhrts.rts.autocore.plan.cost;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/** Existing C04 codes and stable cost diagnostic construction; no new plan error codes. */
public final class CostCodes {
    public static final String UNSUPPORTED = "RTS-PLAN-002";
    public static final String RECYCLE_ONLY = "RTS-PLAN-011";
    public static final String PIN_UNSATISFIED = "RTS-PLAN-012";
    public static final String PLAN_STALE = "RTS-PLAN-018";
    public static final String KEY_PREFIX = "rts.automation.plan.cost.diag.";
    private final Set<String> P061_CODES = Set.of(UNSUPPORTED, RECYCLE_ONLY, PIN_UNSATISFIED, PLAN_STALE);
    private static final Comparator<PlanDiagnostic> ORDER = Comparator
            .comparingInt(PlanDiagnostic::stageIndex)
            .thenComparing(PlanDiagnostic::code)
            .thenComparing(PlanDiagnostic::nodeKey)
            .thenComparing(PlanDiagnostic::messageKey)
            .thenComparingInt(d -> d.severity().ordinal())
            .thenComparing(d -> argsCanonical(d.args()));
    private CostCodes() { }
    public static boolean isKnownPlanCode(String code) {
        return code != null && code.matches("RTS-PLAN-[0-9]{3}");
    }
    public static PlanDiagnostic diagnostic(String code, PlanSeverity severity, String reason, int stageIndex,
            String nodeKey, Map<String, ?> args) {
        if (!isKnownPlanCode(code)) throw new IllegalArgumentException(UNSUPPORTED + ": unsupported plan diagnostic code");
        Objects.requireNonNull(severity, "severity");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException(UNSUPPORTED + ": reason required");
        if (stageIndex < -1) throw new IllegalArgumentException(UNSUPPORTED + ": stageIndex must be >= -1");
        String node = nodeKey == null || nodeKey.isBlank() ? "cost" : nodeKey;
        return new PlanDiagnostic(code, severity, KEY_PREFIX + reason, cleanArgs(args), stageIndex, node);
    }
    public static PlanDiagnostic error(String code, String reason, int stageIndex, String nodeKey, Map<String, ?> args) {
        return diagnostic(code, PlanSeverity.ERROR, reason, stageIndex, nodeKey, args);
    }
    public static PlanDiagnostic warn(String code, String reason, int stageIndex, String nodeKey, Map<String, ?> args) {
        return diagnostic(code, PlanSeverity.WARN, reason, stageIndex, nodeKey, args);
    }
    private static Map<String, Object> cleanArgs(Map<String, ?> source) {
        if (source == null || source.isEmpty()) return Collections.emptyMap();
        TreeMap<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<String, ?> e : source.entrySet()) {
            if (e.getKey() == null || e.getKey().isBlank())
                throw new IllegalArgumentException(UNSUPPORTED + ": arg key required");
            Object value = e.getValue();
            if (!(value instanceof String || value instanceof Integer || value instanceof Long || value instanceof Boolean))
                throw new IllegalArgumentException(UNSUPPORTED + ": args allow only String/Integer/Long/Boolean");
            sorted.put(e.getKey(), value);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
    public static String argsCanonical(Map<String, Object> args) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Object> e : new TreeMap<>(args).entrySet()) {
            Object v = e.getValue();
            String tag, text;
            if (v instanceof String s) { tag = "s"; text = s; }
            else if (v instanceof Integer i) { tag = "i"; text = i.toString(); }
            else if (v instanceof Long l) { tag = "l"; text = l.toString(); }
            else { tag = "b"; text = v == null ? "" : v.toString(); }
            out.append(e.getKey().length()).append(':').append(e.getKey()).append('=')
                    .append(tag).append(':').append(text.length()).append(':').append(text).append(';');
        }
        return out.toString();
    }
    public static List<PlanDiagnostic> sorted(Collection<PlanDiagnostic> source) {
        List<PlanDiagnostic> copy = new ArrayList<>();
        for (PlanDiagnostic d : source) copy.add(Objects.requireNonNull(d, "diagnostic"));
        copy.sort(ORDER);
        List<PlanDiagnostic> unique = new ArrayList<>();
        for (PlanDiagnostic d : copy)
            if (unique.isEmpty() || ORDER.compare(unique.get(unique.size() - 1), d) != 0) unique.add(d);
        return Collections.unmodifiableList(unique);
    }
}
