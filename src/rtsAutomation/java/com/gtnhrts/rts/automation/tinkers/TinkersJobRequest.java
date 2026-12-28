package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.plan.ToolOperation;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Player/host intent for one workshop job. BUILD_NEW is only executable with explicit confirmation;
 * upgrades use the frozen REPLACE_PART operation plus an upgradeId and never add a new enum value.
 */
public record TinkersJobRequest(
        String toolId,
        String toolClass,
        ToolOperation operation,
        String targetSlot,
        String targetMaterial,
        String upgradeId,
        boolean newBuildConfirmed) {

    public TinkersJobRequest {
        toolId = optional(toolId, "toolId");
        toolClass = optional(toolClass, "toolClass");
        Objects.requireNonNull(operation, "operation");
        targetSlot = optional(targetSlot, "targetSlot");
        targetMaterial = optional(targetMaterial, "targetMaterial");
        upgradeId = optional(upgradeId, "upgradeId");
        switch (operation) {
            case INSPECT -> {
                if (toolId.isEmpty()) throw new IllegalArgumentException("INSPECT requires toolId");
            }
            case BUILD_NEW -> {
                if (toolClass.isEmpty()) throw new IllegalArgumentException("BUILD_NEW requires toolClass");
            }
            case REPLACE_PART -> {
                if (toolId.isEmpty() || toolClass.isEmpty()) {
                    throw new IllegalArgumentException("REPLACE_PART requires toolId and toolClass");
                }
                boolean upgrade = !upgradeId.isEmpty();
                boolean replace = !targetSlot.isEmpty() && !targetMaterial.isEmpty();
                if (upgrade == replace) {
                    throw new IllegalArgumentException("REPLACE_PART needs either upgradeId or targetSlot+targetMaterial");
                }
            }
        }
    }

    /** Strict parser for TaskContext/TaskSpec parameters; unknown or malformed keys are rejected. */
    public static TinkersJobRequest parseParams(Map<String, String> params) {
        Objects.requireNonNull(params, "params");
        for (String key : params.keySet()) {
            if (!SetHolder.KEYS.contains(key)) throw new IllegalArgumentException("unknown parameter " + key);
        }
        ToolOperation operation;
        try {
            operation = ToolOperation.valueOf(required(params, "operation"));
        } catch (IllegalArgumentException bad) {
            throw new IllegalArgumentException("invalid operation");
        }
        String confirmed = params.getOrDefault("newBuildConfirmed", "false");
        if (!confirmed.equals("true") && !confirmed.equals("false")) {
            throw new IllegalArgumentException("newBuildConfirmed must be true or false");
        }
        return new TinkersJobRequest(
                params.getOrDefault("toolId", ""),
                params.getOrDefault("toolClass", ""),
                operation,
                params.getOrDefault("targetSlot", ""),
                params.getOrDefault("targetMaterial", ""),
                params.getOrDefault("upgradeId", ""),
                Boolean.parseBoolean(confirmed));
    }

    /** Stable non-secret parameter view for task creation/diagnostics. */
    public Map<String, String> toParams() {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        put(out, "toolId", toolId);
        put(out, "toolClass", toolClass);
        out.put("operation", operation.name());
        put(out, "targetSlot", targetSlot);
        put(out, "targetMaterial", targetMaterial);
        put(out, "upgradeId", upgradeId);
        out.put("newBuildConfirmed", Boolean.toString(newBuildConfirmed));
        return Map.copyOf(out);
    }

    private static void put(Map<String, String> out, String key, String value) {
        if (!value.isEmpty()) out.put(key, value);
    }

    private static String required(Map<String, String> params, String key) {
        String value = params.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("missing parameter " + key);
        return value;
    }

    private static String optional(String value, String name) {
        Objects.requireNonNull(value, name);
        if (!value.isEmpty() && (value.length() > 160 || !value.matches("[A-Za-z0-9_.:/-]+"))) {
            throw new IllegalArgumentException("invalid " + name);
        }
        return value;
    }

    private static final class SetHolder {
        static final java.util.Set<String> KEYS = java.util.Set.of("toolId", "toolClass", "operation",
                "targetSlot", "targetMaterial", "upgradeId", "newBuildConfirmed");
    }
}
