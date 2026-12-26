package com.gtnhrts.rts.autocore.plan.diag;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Read-only explanation projection: exactly code/severity/messageKey/args/stageIndex/nodeKey.
 * Args contain only the frozen explanatory keys and pure value types (no prose, clock or objects).
 */
public record PlanExplanation(String code, PlanSeverity severity, String messageKey, Map<String,Object> args,
        int stageIndex, String nodeKey) {
    /** The contract lists budget/step evidence in §5.9/§6.5; those two keys are explicitly retained here. */
    public static final List<String> ARG_KEYS = List.of("resource", "required", "available", "cause", "routes",
            "alternatives", "stepCount", "budgetField", "nodesVisited", "elapsedMillis", "truncatedSteps");
    public PlanExplanation {
        code = DiagnosticText.normalizeCode(Objects.requireNonNull(code, "code"));
        Objects.requireNonNull(severity, "severity"); Objects.requireNonNull(messageKey, "messageKey"); Objects.requireNonNull(nodeKey, "nodeKey");
        if (messageKey.isEmpty()) throw new IllegalArgumentException("messageKey must not be empty");
        args = frozenArgs(Objects.requireNonNull(args, "args"));
        if (stageIndex < -1) throw new IllegalArgumentException("stageIndex must be >= -1");
    }
    public static PlanExplanation of(PlanDiagnostic diagnostic) {
        Objects.requireNonNull(diagnostic, "diagnostic");
        return new PlanExplanation(diagnostic.code(), diagnostic.severity(), diagnostic.messageKey(), diagnostic.args(), diagnostic.stageIndex(), diagnostic.nodeKey());
    }
    public PlanDiagnostic toDiagnostic() {
        return new PlanDiagnostic(code, severity, messageKey, args, stageIndex, nodeKey);
    }
    public PlanExplanation withArg(String key, Object value) {
        LinkedHashMap<String,Object> copy = new LinkedHashMap<>(args); copy.put(Objects.requireNonNull(key), Objects.requireNonNull(value));
        return new PlanExplanation(code, severity, messageKey, copy, stageIndex, nodeKey);
    }
    static Map<String,Object> frozenArgs(Map<String,Object> source) {
        if (source == null) throw new IllegalArgumentException("args required");
        LinkedHashMap<String,Object> copy = new LinkedHashMap<>();
        for (String key : ARG_KEYS) {
            if (!source.containsKey(key)) continue;
            Object value = source.get(key);
            validateArg(key, value);
            copy.put(key, copyValue(value));
        }
        if (copy.size() != source.size()) throw new IllegalArgumentException("unknown explanation arg key");
        return Collections.unmodifiableMap(copy);
    }
    private static void validateArg(String key, Object value) {
        Objects.requireNonNull(value, "arg value");
        if (key.equals("routes") || key.equals("alternatives")) {
            if (!(value instanceof List<?> list)) throw new IllegalArgumentException("arg must be a string list for " + key);
            for (Object element : list) if (!(element instanceof String)) throw new IllegalArgumentException("arg list must contain strings");
            return;
        }
        if (value instanceof String || value instanceof Integer || value instanceof Long || value instanceof Boolean) return;
        throw new IllegalArgumentException("unsupported explanation arg value for " + key);
    }
    private static Object copyValue(Object value) {
        if (value instanceof List<?> list) {
            List<String> copy = new ArrayList<>(); for (Object element : list) copy.add((String) element); return List.copyOf(copy);
        }
        return value;
    }
    public static String argsCanonical(Map<String,Object> args) {
        StringBuilder out = new StringBuilder();
        for (String key : ARG_KEYS) {
            if (!args.containsKey(key)) continue;
            Object value = args.get(key);
            out.append(key).append('=');
            if (value instanceof List<?> list) {
                out.append("L["); for (Object element : list) out.append(((String) element).length()).append(':').append(element).append(';'); out.append(']');
            } else if (value instanceof String s) out.append("S").append(s.length()).append(':').append(s);
            else if (value instanceof Integer i) out.append("I:").append(i);
            else if (value instanceof Long l) out.append("J:").append(l);
            else out.append("B:").append(value);
            out.append(';');
        }
        return out.toString();
    }
}
