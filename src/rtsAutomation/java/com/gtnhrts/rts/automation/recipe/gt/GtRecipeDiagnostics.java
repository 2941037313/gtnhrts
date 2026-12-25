package com.gtnhrts.rts.automation.recipe.gt;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.*;

public final class GtRecipeDiagnostics {
    public static final String INVALID = "RTS-PLAN-002";
    public static final String BATCH_QUANTUM = "RTS-PLAN-010";
    public static final String KEY_PREFIX = "rts.automation.recipe.gt.diag.";
    private GtRecipeDiagnostics() { }

    public static PlanDiagnostic diagnostic(String code, PlanSeverity severity, String reason,
            String mapKey, Map<String, Object> args) {
        Objects.requireNonNull(severity, "severity");
        if (!INVALID.equals(code) && !BATCH_QUANTUM.equals(code)) {
            throw new IllegalArgumentException("unsupported GT diagnostic code");
        }
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason required");
        Map<String, Object> clean = new LinkedHashMap<>();
        if (args != null) {
            for (Map.Entry<String, Object> entry : args.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) throw new IllegalArgumentException("arg key");
                Object value = entry.getValue();
                if (value == null || !(value instanceof String || value instanceof Integer)) {
                    throw new IllegalArgumentException("args allow only String/Integer");
                }
                clean.put(entry.getKey(), value);
            }
        }
        return new PlanDiagnostic(code, severity, KEY_PREFIX + reason, clean, -1,
                mapKey == null || mapKey.isEmpty() ? "gt.recipe" : mapKey);
    }

    public static GtScanIssue issue(PlanSeverity severity, String reason, String mapKey,
            Map<String, Object> args) {
        Map<String, Object> all = new LinkedHashMap<>();
        if (args != null) {
            for (Map.Entry<String, Object> entry : args.entrySet()) {
                Object value = entry.getValue();
                if (!(value instanceof String || value instanceof Integer)) {
                    throw new IllegalArgumentException("issue args allow only String/Integer");
                }
                all.put(entry.getKey(), value);
            }
        }
        all.put("mapKey", mapKey == null || mapKey.isEmpty() ? "gt.recipe" : mapKey);
        all.putIfAbsent("count", 1);
        return new GtScanIssue(severity, KEY_PREFIX + reason, all);
    }

    public static String argsCanonical(Map<String, Object> args) {
        List<String> keys = new ArrayList<>(args.keySet());
        Collections.sort(keys);
        StringBuilder out = new StringBuilder();
        for (String key : keys) {
            Object value = args.get(key);
            String tag;
            String text;
            if (value instanceof String s) { tag = "s"; text = s; }
            else if (value instanceof Integer i) { tag = "i"; text = Integer.toString(i); }
            else throw new IllegalArgumentException("unsupported arg type");
            out.append(key.length()).append(':').append(key).append('=').append(tag).append(':')
                    .append(text.length()).append(':').append(text).append(';');
        }
        return out.toString();
    }
}
