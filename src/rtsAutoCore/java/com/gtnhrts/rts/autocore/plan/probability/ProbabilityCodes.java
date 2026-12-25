package com.gtnhrts.rts.autocore.plan.probability;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/** Only existing C04 plan codes/message-key prefix; deterministic diagnostic construction and ordering. */
public final class ProbabilityCodes {
    public static final String UNSUPPORTED = "RTS-PLAN-002";
    public static final String MATERIAL_SHORTAGE = "RTS-PLAN-007";
    public static final String TOOL_SHORTAGE = "RTS-PLAN-008";
    public static final String FUEL_SHORTAGE = "RTS-PLAN-009";
    public static final String CHANCED_TARGET = "RTS-PLAN-013";
    public static final String UNCONFIRMED_SUPPLY = "RTS-PLAN-014";
    public static final String KEY_PREFIX = "rts.automation.plan.probability.diag.";
    private static final Set<String> ALLOWED = Set.of(UNSUPPORTED, MATERIAL_SHORTAGE, TOOL_SHORTAGE,
            FUEL_SHORTAGE, CHANCED_TARGET, UNCONFIRMED_SUPPLY);
    private static final Comparator<PlanDiagnostic> ORDER = Comparator
            .comparingInt(PlanDiagnostic::stageIndex)
            .thenComparing(PlanDiagnostic::code)
            .thenComparing(PlanDiagnostic::nodeKey)
            .thenComparing(PlanDiagnostic::messageKey)
            .thenComparingInt(d -> d.severity().ordinal())
            .thenComparing(d -> argsCanonical(d.args()));
    private ProbabilityCodes() { }
    public static boolean isAllowed(String code) { return code != null && ALLOWED.contains(code); }
    public static PlanDiagnostic diagnostic(String code, PlanSeverity severity, String reason, int stageIndex,
            String nodeKey, Map<String, ?> args) {
        if (!isAllowed(code)) throw new IllegalArgumentException(UNSUPPORTED + ": unsupported diagnostic code " + code);
        Objects.requireNonNull(severity, "severity");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException(UNSUPPORTED + ": reason required");
        String node = nodeKey == null || nodeKey.isBlank() ? "stage" : nodeKey;
        if (stageIndex < -1) throw new IllegalArgumentException(UNSUPPORTED + ": stageIndex must be >= -1");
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
        for (Map.Entry<String, ?> entry : source.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) throw new IllegalArgumentException(UNSUPPORTED + ": arg key required");
            Object value = entry.getValue();
            if (!(value instanceof String || value instanceof Integer || value instanceof Long || value instanceof Boolean))
                throw new IllegalArgumentException(UNSUPPORTED + ": args allow only String/Integer/Long/Boolean");
            sorted.put(key, value);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
    public static String argsCanonical(Map<String, Object> args) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, Object> entry : new TreeMap<>(args).entrySet()) {
            Object value = entry.getValue();
            String tag, text;
            if (value instanceof String s) { tag = "s"; text = s; }
            else if (value instanceof Integer i) { tag = "i"; text = i.toString(); }
            else if (value instanceof Long l) { tag = "l"; text = l.toString(); }
            else { tag = "b"; text = value == null ? "" : value.toString(); }
            out.append(entry.getKey().length()).append(':').append(entry.getKey()).append('=')
                    .append(tag).append(':').append(text.length()).append(':').append(text).append(';');
        }
        return out.toString();
    }
    public static List<PlanDiagnostic> sorted(Collection<PlanDiagnostic> diagnostics) {
        List<PlanDiagnostic> copy = new ArrayList<>();
        for (PlanDiagnostic d : diagnostics) copy.add(Objects.requireNonNull(d, "diagnostic"));
        copy.sort(ORDER);
        List<PlanDiagnostic> unique = new ArrayList<>();
        for (PlanDiagnostic d : copy)
            if (unique.isEmpty() || ORDER.compare(unique.get(unique.size() - 1), d) != 0) unique.add(d);
        return Collections.unmodifiableList(unique);
    }
    /** Fixed C04 ERROR priority 014 > 008 > 009 > 013 > 007 (002 for unsupported input); WARN never fills it. */
    public static String statusCode(Collection<PlanDiagnostic> diagnostics) {
        String bestError = "";
        int errorRank = Integer.MAX_VALUE;
        for (PlanDiagnostic d : diagnostics) {
            if (d.severity() != PlanSeverity.ERROR) continue;
            int rank = rank(d.code());
            if (rank < errorRank) { errorRank = rank; bestError = d.code(); }
        }
        return bestError;
    }
    public static int rank(String code) {
        return switch (code) {
            case UNSUPPORTED -> 0;
            case UNCONFIRMED_SUPPLY -> 1;
            case TOOL_SHORTAGE -> 2;
            case FUEL_SHORTAGE -> 3;
            case CHANCED_TARGET -> 4;
            case MATERIAL_SHORTAGE -> 5;
            default -> Integer.MAX_VALUE;
        };
    }
}
