package com.gtnhrts.rts.core.module.config;

import com.gtnhrts.rts.api.config.ConfigOption;
import com.gtnhrts.rts.api.config.ConfigSchema;
import com.gtnhrts.rts.api.config.ConfigType;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.ext.ExtensionPoint;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/** Validates and indexes config schemas; invalid keys are rejected individually with RTS-MOD-006. */
public final class ConfigSchemaRegistry {

    public static final ExtensionPoint<ConfigSchema> POINT = new ExtensionPoint<ConfigSchema>() {
        @Override
        public String id() {
            return "rts.config.schema";
        }

        @Override
        public Class<ConfigSchema> type() {
            return ConfigSchema.class;
        }
    };

    private final DiagnosticSink diagnostics;
    private final AtomicLong seq;
    private final Map<String, ConfigOption> options = new LinkedHashMap<>();
    private final Map<ModuleId, ConfigSchema> schemas = new LinkedHashMap<>();

    public ConfigSchemaRegistry(DiagnosticSink diagnostics) {
        this(diagnostics, new AtomicLong());
    }

    public ConfigSchemaRegistry(DiagnosticSink diagnostics, AtomicLong seq) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.seq = seq;
    }

    public boolean register(ConfigSchema schema) {
        if (schema == null) {
            reject("null", "null-schema");
            return false;
        }
        ModuleId owner = schema.owner();
        if (owner == null || owner.value().trim().isEmpty()) {
            reject("unknown", "missing-owner");
            return false;
        }
        if (schema.version() < 0) {
            reject(owner.value(), "invalid-version");
            return false;
        }
        List<ConfigOption> supplied = schema.options();
        if (supplied == null) {
            reject(owner.value(), "null-options");
            return false;
        }
        if (schema instanceof CoreConfigSchema) {
            options.entrySet().removeIf(entry -> owner.equals(entry.getValue().owner()));
            schemas.remove(owner);
        }
        boolean any = false;
        for (ConfigOption option : supplied) {
            String problem = validate(owner, option);
            if (problem == null && options.containsKey(option.key())) {
                problem = "duplicate-key";
            }
            if (problem != null) {
                reject(option == null ? owner.value() : option.key(), problem);
                continue;
            }
            options.put(option.key(), option);
            any = true;
        }
        if (any || supplied.isEmpty()) {
            schemas.putIfAbsent(owner, schema);
            return true;
        }
        return false;
    }

    private String validate(ModuleId schemaOwner, ConfigOption option) {
        if (option == null) {
            return "null-option";
        }
        if (!schemaOwner.equals(option.owner())) {
            return "owner-mismatch";
        }
        String[] parts = option.key().split("\\.");
        if (parts.length < 4 || !"rts".equals(parts[0]) || !schemaOwner.value().equals(parts[1])) {
            return "invalid-key";
        }
        ConfigType type = option.type();
        Object value = option.defaultValue();
        Object min = option.min();
        Object max = option.max();
        switch (type) {
            case BOOL -> {
                if (!(value instanceof Boolean) || min != null || max != null) {
                    return "invalid-boolean";
                }
            }
            case INT -> {
                if (!(value instanceof Integer || value instanceof Long)) {
                    return "invalid-int";
                }
                if (!validIntegralBound(min, max, ((Number) value).longValue())) {
                    return "invalid-int-range";
                }
            }
            case DOUBLE -> {
                if (!(value instanceof Number)) {
                    return "invalid-double";
                }
                double number = ((Number) value).doubleValue();
                if (min != null && !(min instanceof Number)) {
                    return "invalid-double-min";
                }
                if (max != null && !(max instanceof Number)) {
                    return "invalid-double-max";
                }
                if ((min != null && number < ((Number) min).doubleValue())
                        || (max != null && number > ((Number) max).doubleValue())) {
                    return "default-out-of-range";
                }
            }
            case STRING -> {
                if (!(value instanceof String) || min != null || max != null) {
                    return "invalid-string";
                }
            }
            case ENUM -> {
                if (!(value instanceof String) || ((String) value).isEmpty() || min != null || max != null) {
                    return "invalid-enum";
                }
            }
            case SECRET -> {
                if (!(value instanceof String) || !option.secret() || min != null || max != null) {
                    return "invalid-secret";
                }
            }
            default -> {
                return "unsupported-type";
            }
        }
        return null;
    }

    private static boolean validIntegralBound(Object min, Object max, long defaultValue) {
        if (min != null && !(min instanceof Integer || min instanceof Long)) {
            return false;
        }
        if (max != null && !(max instanceof Integer || max instanceof Long)) {
            return false;
        }
        if (min != null && max != null && ((Number) min).longValue() > ((Number) max).longValue()) {
            return false;
        }
        return (min == null || defaultValue >= ((Number) min).longValue())
                && (max == null || defaultValue <= ((Number) max).longValue());
    }

    private void reject(String key, String detail) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("key", key == null ? "" : key);
        fields.put("detail", detail);
        fields.put("messageKey", "rts.core.module.schemaInvalid");
        diagnostics.emit(new DiagnosticEvent(seq.incrementAndGet(), 0L, "core", "RTS-MOD-006",
                Severity.WARN, null, "module", fields, null, null));
    }

    public List<ConfigSchema> schemas() {
        return List.copyOf(schemas.values());
    }

    public Optional<ConfigOption> find(String key) {
        return Optional.ofNullable(options.get(key));
    }
}
