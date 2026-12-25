package com.gtnhrts.rts.autocore.recipe.direction;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.RecipeId;
import java.util.*;

public final class DirectionDiagnostics {
    public static final String INVALID = "RTS-PLAN-002";
    public static final String KEY_PREFIX = "rts.automation.recipe.direction.diag.";
    private DirectionDiagnostics() { }

    public static PlanDiagnostic diagnostic(String reason, RecipeId recipeId, Map<String, Object> args) {
        if (recipeId == null) throw new IllegalArgumentException("recipeId must not be null");
        return diagnostic(reason, recipeId.canonical(), args);
    }
    public static PlanDiagnostic diagnostic(String reason, String nodeKey, Map<String, Object> args) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("reason required");
        String node = nodeKey == null || nodeKey.isBlank() ? "recipe" : nodeKey;
        Map<String, Object> clean = new LinkedHashMap<>();
        if (args != null) {
            for (Map.Entry<String, Object> entry : args.entrySet()) {
                String key = entry.getKey();
                Object value = entry.getValue();
                if (key == null || key.isEmpty()) throw new IllegalArgumentException("arg key must not be null or empty");
                if (value == null || !(value instanceof String || value instanceof Integer || value instanceof Boolean)) {
                    throw new IllegalArgumentException("args allow only String/Integer/Boolean");
                }
                clean.put(key, value);
            }
        }
        return new PlanDiagnostic(INVALID, PlanSeverity.WARN, KEY_PREFIX + reason,
                Collections.unmodifiableMap(clean), -1, node);
    }
    public static PlanDiagnostic diagnostic(String code, String reason, String nodeKey, Map<String, Object> args) {
        if (!INVALID.equals(code)) throw new IllegalArgumentException("unsupported direction diagnostic code");
        return diagnostic(reason, nodeKey, args);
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
            else if (value instanceof Boolean b) { tag = "b"; text = Boolean.toString(b); }
            else throw new IllegalArgumentException("unsupported arg type");
            out.append(key.length()).append(':').append(key).append('=').append(tag).append(':')
                    .append(text.length()).append(':').append(text).append(';');
        }
        return out.toString();
    }
    static int compareDiagnostic(PlanDiagnostic left, PlanDiagnostic right) {
        int cmp = left.code().compareTo(right.code());
        if (cmp != 0) return cmp;
        cmp = left.nodeKey().compareTo(right.nodeKey());
        if (cmp != 0) return cmp;
        cmp = left.messageKey().compareTo(right.messageKey());
        if (cmp != 0) return cmp;
        return argsCanonical(left.args()).compareTo(argsCanonical(right.args()));
    }
}
