package com.gtnhrts.rts.automation.recipe.vanilla;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class VanillaRecipeDiagnostics {
    public static final String INVALID = "RTS-PLAN-002";
    public static final String BATCH_QUANTUM = "RTS-PLAN-010";
    public static final String KEY_PREFIX = "rts.automation.recipe.vanilla.diag.";
    public static final String VANILLA_CRAFTING = "vanilla.crafting";
    public static final String VANILLA_FURNACE = "vanilla.furnace";
    public static final String IC2 = "ic2";
    public static final String CUSTOM_WORKBENCH = "custom.workbench";
    private VanillaRecipeDiagnostics() { }

    public static PlanDiagnostic diagnostic(String code, PlanSeverity severity, String reason,
            String sourceId, Map<String, Object> args) {
        Objects.requireNonNull(severity, "severity");
        if (!INVALID.equals(code) && !BATCH_QUANTUM.equals(code)) {
            throw new IllegalArgumentException("unsupported recipe read diagnostic code");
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
                sourceId == null || sourceId.isEmpty() ? "vanilla" : sourceId);
    }

    public static VanillaScanIssue issue(PlanSeverity severity, String reason, String provider,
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
        all.put("provider", provider);
        all.putIfAbsent("count", 1);
        return new VanillaScanIssue(severity, KEY_PREFIX + reason, all);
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
