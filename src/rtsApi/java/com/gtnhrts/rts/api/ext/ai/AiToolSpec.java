package com.gtnhrts.rts.api.ext.ai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record AiToolSpec(String name, String owner, ToolRisk risk, boolean requiresApproval,
        Map<String, String> argumentSchema) {
    public AiToolSpec {
        Objects.requireNonNull(name, "name"); Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(risk, "risk"); Objects.requireNonNull(argumentSchema, "argumentSchema");
        if (!name.matches("[a-z][a-z0-9_.-]{1,63}") || !owner.matches("[a-z][a-z0-9_-]{1,31}")) {
            throw new IllegalArgumentException("invalid tool/owner name");
        }
        if (requiresApproval != risk.requiresApproval()) throw new IllegalArgumentException("requiresApproval must be derived from risk");
        argumentSchema = Collections.unmodifiableMap(new LinkedHashMap<>(argumentSchema));
    }
    public static AiToolSpec of(String name, String owner, ToolRisk risk, Map<String, String> schema) {
        return new AiToolSpec(name, owner, risk, risk.requiresApproval(), schema);
    }
}
