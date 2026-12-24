package com.gtnhrts.rts.core.module.config;

import com.gtnhrts.rts.api.config.ConfigOption;
import com.gtnhrts.rts.api.config.ConfigScope;
import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.api.config.ConfigSnapshot;
import com.gtnhrts.rts.api.config.ConfigType;
import com.gtnhrts.rts.api.config.ConfigUpdate;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.ModuleId;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Sole config writer: validated schema values, ordered immutable snapshots, serial CAS and atomic cfg copies. */
public final class ConfigServiceImpl implements ConfigService {

    public static final String CFG_PATH = "config/gtnhrts-r2.cfg";
    public static final String INVALID = "RTS-MOD-006";

    private final ConfigSchemaRegistry schemas;
    private final ConfigFileOps ops;
    private final SecretStore secrets;
    private final DiagnosticSink diagnostics;
    private final AtomicLong seq;
    private final Object lock = new Object();
    private final Set<String> warnedUnknown = new LinkedHashSet<>();
    private ConfigFileFormat.Document current = new ConfigFileFormat.Document();
    private volatile ConfigSnapshot snapshot = new ConfigSnapshot(0L, Map.of());
    private volatile String activeScopeKey;

    public ConfigServiceImpl(ConfigSchemaRegistry schemas, ConfigFileOps ops, SecretStore secrets,
            DiagnosticSink diagnostics) {
        this(schemas, ops, secrets, diagnostics, new AtomicLong());
    }

    public ConfigServiceImpl(ConfigSchemaRegistry schemas, ConfigFileOps ops, SecretStore secrets,
            DiagnosticSink diagnostics, AtomicLong seq) {
        this.schemas = Objects.requireNonNull(schemas, "schemas");
        this.ops = Objects.requireNonNull(ops, "ops");
        this.secrets = Objects.requireNonNull(secrets, "secrets");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.seq = seq;
        reload();
    }

    public ModuleConfigView forModule(ModuleId moduleId) {
        return new ModuleConfigView(this, moduleId);
    }

    @Override
    public ConfigSnapshot snapshot() {
        return snapshot;
    }

    @Override
    public <T> T value(String key, Class<T> type) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(type, "type");
        Object value = snapshot.values().get(key);
        return value == null ? null : type.cast(value);
    }

    @Override
    public boolean secretConfigured(String key) {
        Objects.requireNonNull(key, "key");
        try {
            return secrets.isConfigured(key);
        } catch (RuntimeException failure) {
            return false;
        }
    }

    @Override
    public ConfigUpdate set(String key, Object value) {
        Objects.requireNonNull(key, "key");
        synchronized (lock) {
            Optional<ConfigOption> found = schemas.find(key);
            if (found.isEmpty()) {
                return reject("rts.core.config.unknownKey", key, "unknown-key");
            }
            ConfigOption option = found.get();
            String problem = validateValue(option, value);
            if (problem != null) {
                return reject("rts.core.config.invalidValue", key, problem);
            }
            long oldRevision = snapshot.revision();
            if (option.secret()) {
                try {
                    secrets.write(key, (String) value);
                } catch (IOException | RuntimeException failure) {
                    return reject("rts.core.config.writeFailed", key, failure.getClass().getSimpleName());
                }
                Map<String, Object> updated = new LinkedHashMap<>(snapshot.values());
                updated.put(key, "***");
                snapshot = new ConfigSnapshot(oldRevision + 1L, updated);
                return new ConfigUpdate(true, null, null, option.restartRequired(), snapshot.revision());
            }
            boolean worldAllowed = option.scopes().contains(ConfigScope.WORLD);
            boolean globalAllowed = option.scopes().contains(ConfigScope.GLOBAL);
            String targetScope = worldAllowed && activeScopeKey != null ? activeScopeKey : null;
            if (targetScope == null && !globalAllowed) {
                return reject("rts.core.config.noActiveScope", key, "no-active-scope");
            }
            ConfigFileFormat.Document candidate = copy(current);
            String encoded = encodeRaw(value);
            if (targetScope == null) {
                candidate.global.put(key, encoded);
            } else {
                candidate.scopes.computeIfAbsent(targetScope, ignored -> new LinkedHashMap<>()).put(key, encoded);
            }
            try {
                ops.backup(CFG_PATH);
                ops.writeAtomic(CFG_PATH, ConfigFileFormat.serialize(candidate));
            } catch (IOException | RuntimeException failure) {
                return reject("rts.core.config.writeFailed", key, failure.getClass().getSimpleName());
            }
            current = candidate;
            Map<String, Object> updated = new LinkedHashMap<>(snapshot.values());
            updated.put(key, normalizeTyped(option, value));
            snapshot = new ConfigSnapshot(oldRevision + 1L, updated);
            return new ConfigUpdate(true, null, null, option.restartRequired(), snapshot.revision());
        }
    }

    @Override
    public void reload() {
        synchronized (lock) {
            ConfigFileFormat.Document parsed;
            try {
                Optional<String> text = ops.read(CFG_PATH);
                parsed = text.isPresent() ? ConfigFileFormat.parse(text.get()) : new ConfigFileFormat.Document();
            } catch (IOException | RuntimeException failure) {
                emit("core", INVALID, "rts.core.config.readFailed", Severity.ERROR,
                        Map.of("detail", failure.getClass().getSimpleName()), failure);
                return;
            }
            ConfigFileFormat.Document normalized = new ConfigFileFormat.Document();
            Map<String, Object> effective = new LinkedHashMap<>();
            for (ConfigOption option : allOptions()) {
                String key = option.key();
                if (option.secret()) {
                    effective.put(key, "***");
                    continue;
                }
                String rawGlobal = option.scopes().contains(ConfigScope.GLOBAL) ? parsed.global.get(key) : null;
                Object globalValue = rawGlobal == null ? null : decodeAndValidate(option, rawGlobal);
                if (globalValue != null) {
                    normalized.global.put(key, rawGlobal);
                } else if (rawGlobal != null) {
                    badValue(key, "bad-value");
                }
                Object chosen = globalValue;
                if (option.scopes().contains(ConfigScope.WORLD) && activeScopeKey != null) {
                    Map<String, String> scopeValues = parsed.scopes.get(activeScopeKey);
                    String rawScope = scopeValues == null ? null : scopeValues.get(key);
                    Object scopeValue = rawScope == null ? null : decodeAndValidate(option, rawScope);
                    if (scopeValue != null) {
                        normalized.scopes.computeIfAbsent(activeScopeKey, ignored -> new LinkedHashMap<>())
                                .put(key, rawScope);
                        chosen = scopeValue;
                    } else if (rawScope != null) {
                        badValue(key, "bad-value");
                    }
                }
                effective.put(key, chosen == null ? option.defaultValue() : chosen);
            }
            for (Map.Entry<String, Map<String, String>> scopeEntry : parsed.scopes.entrySet()) {
                String scope = scopeEntry.getKey();
                for (Map.Entry<String, String> entry : scopeEntry.getValue().entrySet()) {
                    Optional<ConfigOption> option = schemas.find(entry.getKey());
                    if (option.isPresent() && option.get().scopes().contains(ConfigScope.WORLD)) {
                        Object valid = decodeAndValidate(option.get(), entry.getValue());
                        if (valid != null) {
                            normalized.scopes.computeIfAbsent(scope, ignored -> new LinkedHashMap<>())
                                    .put(entry.getKey(), entry.getValue());
                        } else {
                            badValue(entry.getKey(), "bad-value");
                        }
                    } else if (option.isEmpty()) {
                        preserveUnknown(normalized, entry.getKey(), entry.getValue());
                    }
                }
            }
            for (Map.Entry<String, String> entry : parsed.global.entrySet()) {
                if (schemas.find(entry.getKey()).isEmpty()) {
                    preserveUnknown(normalized, entry.getKey(), entry.getValue());
                }
            }
            for (Map.Entry<String, String> entry : parsed.preserved.entrySet()) {
                Optional<ConfigOption> option = schemas.find(entry.getKey());
                Object valid = option.isPresent() && !option.get().secret()
                        && option.get().scopes().contains(ConfigScope.GLOBAL)
                        ? decodeAndValidate(option.get(), entry.getValue()) : null;
                if (valid != null && !normalized.global.containsKey(entry.getKey())) {
                    normalized.global.put(entry.getKey(), entry.getValue());
                    effective.put(entry.getKey(), valid);
                } else if (option.isEmpty()) {
                    preserveUnknown(normalized, entry.getKey(), entry.getValue());
                } else {
                    normalized.preserved.put(entry.getKey(), entry.getValue());
                }
            }
            current = normalized;
            long nextRevision = snapshot.revision() + (snapshot.values().isEmpty() && snapshot.revision() == 0L ? 0L : 1L);
            snapshot = new ConfigSnapshot(nextRevision, effective);
        }
    }

    public void activateScope(String scopeKey) {
        synchronized (lock) {
            this.activeScopeKey = Objects.requireNonNull(scopeKey, "scopeKey");
            reload();
        }
    }

    public String activeScope() {
        return activeScopeKey;
    }

    private void preserveUnknown(ConfigFileFormat.Document normalized, String key, String value) {
        normalized.preserved.put(key, value);
        if (warnedUnknown.add(key)) {
            emit("core", INVALID, "rts.core.config.unknownKey", Severity.INFO,
                    Map.of("key", key, "detail", "unknown-key"), null);
        }
    }

    private List<ConfigOption> allOptions() {
        List<ConfigOption> result = new ArrayList<>();
        for (com.gtnhrts.rts.api.config.ConfigSchema schema : schemas.schemas()) {
            result.addAll(schema.options());
        }
        return result;
    }

    private Object decodeAndValidate(ConfigOption option, String raw) {
        try {
            Object decoded;
            switch (option.type()) {
                case BOOL -> {
                    if (!"true".equalsIgnoreCase(raw) && !"false".equalsIgnoreCase(raw)) {
                        return null;
                    }
                    decoded = Boolean.valueOf(raw);
                }
                case INT -> {
                    long parsed = Long.parseLong(raw);
                    decoded = parsed >= Integer.MIN_VALUE && parsed <= Integer.MAX_VALUE
                            ? Integer.valueOf((int) parsed) : Long.valueOf(parsed);
                }
                case DOUBLE -> {
                    double parsed = Double.parseDouble(raw);
                    if (!Double.isFinite(parsed)) {
                        return null;
                    }
                    decoded = Double.valueOf(parsed);
                }
                case STRING, ENUM -> {
                    decoded = raw;
                }
                case SECRET -> {
                    return null;
                }
                default -> {
                    return null;
                }
            }
            return validateValue(option, decoded) == null ? decoded : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static String validateValue(ConfigOption option, Object value) {
        if (value == null) {
            return "null-value";
        }
        ConfigType type = option.type();
        switch (type) {
            case BOOL -> {
                if (!(value instanceof Boolean)) {
                    return "expected-boolean";
                }
            }
            case INT -> {
                if (!(value instanceof Integer || value instanceof Long)) {
                    return "expected-int";
                }
                long number = ((Number) value).longValue();
                if (option.min() != null && number < ((Number) option.min()).longValue()) {
                    return "below-min";
                }
                if (option.max() != null && number > ((Number) option.max()).longValue()) {
                    return "above-max";
                }
            }
            case DOUBLE -> {
                if (!(value instanceof Number)) {
                    return "expected-double";
                }
                double number = ((Number) value).doubleValue();
                if (!Double.isFinite(number)) {
                    return "not-finite";
                }
                if (option.min() != null && number < ((Number) option.min()).doubleValue()) {
                    return "below-min";
                }
                if (option.max() != null && number > ((Number) option.max()).doubleValue()) {
                    return "above-max";
                }
            }
            case STRING, ENUM -> {
                if (!(value instanceof String)) {
                    return "expected-string";
                }
                if (type == ConfigType.ENUM) {
                    String text = (String) value;
                    for (String candidate : text.split("\\|", -1)) {
                        if (!candidate.matches("[A-Za-z0-9_.-]+")) {
                            return "invalid-enum";
                        }
                    }
                }
            }
            case SECRET -> {
                if (!(value instanceof String)) {
                    return "expected-secret-string";
                }
            }
            default -> {
                return "unsupported-type";
            }
        }
        return null;
    }

    private static Object normalizeTyped(ConfigOption option, Object value) {
        if (option.type() == ConfigType.INT && value instanceof Long) {
            long number = ((Long) value).longValue();
            return number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE
                    ? Integer.valueOf((int) number) : value;
        }
        if (option.type() == ConfigType.DOUBLE && value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        return value;
    }

    private static String encodeRaw(Object value) {
        return value instanceof Boolean || value instanceof Number ? value.toString() : (String) value;
    }

    private static ConfigFileFormat.Document copy(ConfigFileFormat.Document source) {
        ConfigFileFormat.Document copy = new ConfigFileFormat.Document();
        copy.global.putAll(source.global);
        for (Map.Entry<String, Map<String, String>> entry : source.scopes.entrySet()) {
            copy.scopes.put(entry.getKey(), new LinkedHashMap<>(entry.getValue()));
        }
        copy.preserved.putAll(source.preserved);
        return copy;
    }

    private ConfigUpdate reject(String messageKey, String key, String detail) {
        emit("core", INVALID, messageKey, Severity.WARN, Map.of("key", key, "detail", detail), null);
        return new ConfigUpdate(false, INVALID, messageKey, false, snapshot.revision());
    }

    private void badValue(String key, String detail) {
        emit("core", INVALID, "rts.core.config.badValue", Severity.WARN,
                Map.of("key", key, "detail", detail), null);
    }

    String ownerOf(String key) {
        Optional<ConfigOption> option = schemas.find(key);
        return option.isPresent() ? option.get().owner().value() : null;
    }

    Set<String> ownedKeys(ModuleId owner) {
        Set<String> keys = new LinkedHashSet<>();
        for (String key : snapshot.values().keySet()) {
            if (owner.value().equals(ownerOf(key))) {
                keys.add(key);
            }
        }
        return keys;
    }

    void emitDenied(ModuleId moduleId, String key) {
        emit(moduleId.value(), "RTS-MOD-010", "rts.core.module.configDenied", Severity.WARN,
                Map.of("key", key == null ? "" : key), null);
    }

    private void emit(String moduleId, String code, String messageKey, Severity severity,
            Map<String, String> fields, Throwable failure) {
        Map<String, String> all = new LinkedHashMap<>(fields);
        all.put("messageKey", messageKey);
        diagnostics.emit(new DiagnosticEvent(seq.incrementAndGet(), 0L, moduleId, code, severity,
                null, "module", all, failure == null ? null : failure.getClass().getName(), null));
    }
}
