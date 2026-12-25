package com.gtnhrts.rts.automation.recipe.other;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.*;

public final class OtherRecipeDiagnostics {
    public static final String INVALID = "RTS-PLAN-002";
    public static final String KEY_PREFIX = "rts.automation.recipe.other.diag.";
    private OtherRecipeDiagnostics() { }

    public static PlanDiagnostic diagnostic(String code, PlanSeverity severity, String reason,
            String sourceId, Map<String, Object> args) {
        if (!INVALID.equals(code)) throw new IllegalArgumentException("unsupported other-recipe diagnostic code");
        if (severity == null) throw new IllegalArgumentException("severity required");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason required");
        String source = sourceId == null || sourceId.isBlank() ? "other" : sourceId;
        Map<String, Object> clean = new LinkedHashMap<>();
        if (args != null) {
            for (Map.Entry<String, Object> entry : args.entrySet()) {
                String key = entry.getKey();
                Object value = entry.getValue();
                if (key == null || key.isBlank()) throw new IllegalArgumentException("arg key required");
                if (value == null || !(value instanceof String || value instanceof Integer)) {
                    throw new IllegalArgumentException("diagnostic args allow only String/Integer");
                }
                clean.put(key, value);
            }
        }
        return new PlanDiagnostic(INVALID, severity, KEY_PREFIX + reason,
                Collections.unmodifiableMap(clean), -1, source);
    }
    public static PlanDiagnostic diagnostic(PlanSeverity severity, String reason, String sourceId,
            Map<String, Object> args) {
        return diagnostic(INVALID, severity, reason, sourceId, args);
    }
    public static OtherScanIssue issue(PlanSeverity severity, String reason, String sourceId,
            Map<String, Object> args) {
        if (severity == null) throw new IllegalArgumentException("severity required");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason required");
        String source = sourceId == null || sourceId.isBlank() ? "other" : sourceId;
        Map<String, Object> clean = new LinkedHashMap<>();
        if (args != null) {
            for (Map.Entry<String, Object> entry : args.entrySet()) {
                Object value = entry.getValue();
                if (!(value instanceof String || value instanceof Integer)) {
                    throw new IllegalArgumentException("issue args allow only String/Integer");
                }
                clean.put(entry.getKey(), value);
            }
        }
        clean.putIfAbsent("count", 1);
        return new OtherScanIssue(source, severity, KEY_PREFIX + reason, clean);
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
