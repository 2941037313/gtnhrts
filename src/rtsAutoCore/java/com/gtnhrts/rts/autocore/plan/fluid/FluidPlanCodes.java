package com.gtnhrts.rts.autocore.plan.fluid;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** C04-only diagnostic codes and stable message keys for the fluid planning pass. */
public final class FluidPlanCodes {

    public static final String UNSUPPORTED = "RTS-PLAN-002";
    public static final String MISSING_CAPABILITY = "RTS-PLAN-005";
    public static final String MISSING_FLUID = "RTS-PLAN-007";
    public static final String QUANTUM = "RTS-PLAN-010";
    public static final String SHARED_OR_CAPACITY = "RTS-PLAN-015";
    public static final String KEY_PREFIX = "rts.automation.plan.fluid.diag.";

    private FluidPlanCodes() {
    }

    public static PlanDiagnostic diagnostic(String code, PlanSeverity severity, String reason,
            String nodeKey, Map<String, Object> args) {
        Objects.requireNonNull(code, "code");
        if (!List.of(UNSUPPORTED, MISSING_CAPABILITY, MISSING_FLUID, QUANTUM,
                SHARED_OR_CAPACITY).contains(code)) {
            throw new IllegalArgumentException("unsupported fluid-plan diagnostic code");
        }
        Objects.requireNonNull(severity, "severity");
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason required");
        }
        String node = nodeKey == null || nodeKey.isBlank() ? "fluid" : nodeKey;
        return new PlanDiagnostic(code, severity, KEY_PREFIX + reason, cleanArgs(args), -1, node);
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
}
