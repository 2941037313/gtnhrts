package com.gtnhrts.rts.autocore.recipe.model;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class RecipeModelDiagnostics {
    public static final String INVALID = "RTS-PLAN-002";
    public static final String BATCH_QUANTUM = "RTS-PLAN-010";
    public static final String KEY_PREFIX = "rts.automation.recipe.model.diag.";
    private RecipeModelDiagnostics() { }

    public static PlanDiagnostic diagnostic(String code, PlanSeverity severity, String reason,
            String nodeKey, Map<String, Object> args) {
        Objects.requireNonNull(severity, "severity");
        if (!INVALID.equals(code) && !BATCH_QUANTUM.equals(code)) {
            throw new IllegalArgumentException("unsupported recipe model diagnostic code");
        }
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason required");
        String key = KEY_PREFIX + reason;
        Map<String, Object> validated = new LinkedHashMap<>();
        if (args != null) {
            for (Map.Entry<String, Object> entry : args.entrySet()) {
                String k = Objects.requireNonNull(entry.getKey(), "arg key");
                Object v = Objects.requireNonNull(entry.getValue(), "arg value");
                if (k.isBlank()) throw new IllegalArgumentException("blank arg key");
                if (!(v instanceof String || v instanceof Integer || v instanceof Long || v instanceof Boolean)) {
                    throw new IllegalArgumentException("unsupported diagnostic arg type");
                }
                validated.put(k, v);
            }
        }
        return new PlanDiagnostic(code, severity, key, validated, -1,
                nodeKey == null || nodeKey.isEmpty() ? "recipe" : nodeKey);
    }

    public static PlanDiagnostic invalid(String reason, String nodeKey, Map<String, Object> args) {
        return diagnostic(INVALID, PlanSeverity.WARN, reason, nodeKey, args);
    }

    public static PlanDiagnostic quantum(String reason, String nodeKey, Map<String, Object> args) {
        return diagnostic(BATCH_QUANTUM, PlanSeverity.WARN, reason, nodeKey, args);
    }

    public static List<PlanDiagnostic> sorted(List<PlanDiagnostic> diagnostics) {
        List<PlanDiagnostic> copy = new ArrayList<>(diagnostics);
        copy.sort(Comparator.comparing(RecipeModelDiagnostics::sortKey));
        return List.copyOf(copy);
    }

    public static String sortKey(PlanDiagnostic diagnostic) {
        return diagnostic.code() + "\u0000" + diagnostic.nodeKey() + "\u0000"
                + diagnostic.messageKey() + "\u0000" + argsCanonical(diagnostic.args());
    }

    public static String argsCanonical(Map<String, Object> args) {
        List<String> keys = new ArrayList<>(args.keySet());
        Collections.sort(keys);
        StringBuilder out = new StringBuilder();
        for (String key : keys) {
            Object value = args.get(key);
            String type;
            String text;
            if (value instanceof String s) { type = "s"; text = s; }
            else if (value instanceof Boolean b) { type = "b"; text = Boolean.toString(b); }
            else if (value instanceof Integer i) { type = "i"; text = Integer.toString(i); }
            else if (value instanceof Long l) { type = "l"; text = Long.toString(l); }
            else throw new IllegalArgumentException("unsupported diagnostic arg type");
            out.append(part(key)).append(part(type)).append(part(text));
        }
        return out.toString();
    }

    private static String part(String value) {
        return value.length() + ":" + value + ";";
    }
}
