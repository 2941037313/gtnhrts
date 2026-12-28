package com.gtnhrts.rts.core.module.registry;

import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.api.module.RtsModule;
import com.gtnhrts.rts.core.module.config.ConfigFileOps;
import com.gtnhrts.rts.core.module.config.ConfigSchemaRegistry;
import com.gtnhrts.rts.core.module.config.ConfigServiceImpl;
import com.gtnhrts.rts.core.module.config.CoreConfigSchema;
import com.gtnhrts.rts.core.module.config.SecretStore;
import com.gtnhrts.rts.core.module.lifecycle.DisableReason;
import com.gtnhrts.rts.core.module.lifecycle.ModuleEntry;
import com.gtnhrts.rts.core.module.lifecycle.ModuleLifecycle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/** Core registry, installer and lifecycle owner for pure client modules. Main-thread single writer. */
public final class ModuleRegistry {

    private static final Pattern ID_PATTERN = Pattern.compile("(?=.{2,32}$)[a-z][a-z0-9-]*(?:\\.[a-z][a-z0-9-]*)*");

    private final DiagnosticSink diagnostics;
    private final OptionalModProbe optionalMods;
    private final AtomicLong diagnosticSeq = new AtomicLong();
    private final ServiceRegistryImpl services;
    private final ExtensionRegistryImpl extensions;
    private final ConfigSchemaRegistry schemas;
    private final CoreConfigSchema coreSchema = new CoreConfigSchema();
    private final ConfigServiceImpl config;
    private final Map<ModuleId, ModuleEntry> entries = new LinkedHashMap<>();
    private final List<ModuleId> installOrder = new ArrayList<>();

    public ModuleRegistry(DiagnosticSink diagnostics, OptionalModProbe optionalMods,
            ConfigFileOps fileOps, SecretStore secretStore) {
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.optionalMods = Objects.requireNonNull(optionalMods, "optionalMods");
        this.services = new ServiceRegistryImpl(diagnostics, diagnosticSeq);
        this.extensions = new ExtensionRegistryImpl(diagnostics, diagnosticSeq);
        this.schemas = new ConfigSchemaRegistry(diagnostics, diagnosticSeq);
        this.config = new ConfigServiceImpl(schemas, Objects.requireNonNull(fileOps, "fileOps"),
                Objects.requireNonNull(secretStore, "secretStore"), diagnostics, diagnosticSeq);
        schemas.register(coreSchema);
    }

    public void registerDiscovered(List<ModuleCandidate> candidates) {
        Objects.requireNonNull(candidates, "candidates");
        for (ModuleCandidate candidate : candidates) {
            if (candidate == null) {
                emit("core", "RTS-MOD-001", "rts.core.module.invalidDescriptor", Severity.WARN,
                        Map.of("detail", "null-candidate"), null);
                continue;
            }
            ModuleDescriptor descriptor = candidate.descriptor();
            ModuleId id = descriptor.id();
            if (!ID_PATTERN.matcher(id.value()).matches()) {
                emit(id.value(), "RTS-MOD-001", "rts.core.module.invalidDescriptor", Severity.WARN,
                        Map.of("detail", "invalid-id"), null);
                continue;
            }
            if (entries.containsKey(id)) {
                emit(id.value(), "RTS-MOD-001", "rts.core.module.duplicateId", Severity.WARN,
                        Map.of("origin", candidate.origin()), null);
                continue;
            }
            ModuleEntry entry = new ModuleEntry(candidate);
            entries.put(id, entry);
            if (!coreSchema.addModule(descriptor)) {
                emit("core", "RTS-MOD-006", "rts.core.module.schemaInvalid", Severity.WARN,
                        Map.of("key", "rts.core.module." + id.value() + ".enabled"), null);
            }
        }
        schemas.register(coreSchema);
        config.reload();
    }

    /** Resolves eligibility, topologically installs enabled modules, and isolates all module-level failures. */
    public void installAll() {
        List<ModuleEntry> discovered = new ArrayList<>();
        for (ModuleEntry entry : entries.values()) {
            if (entry.state() != ModuleState.DISCOVERED) {
                continue;
            }
            discovered.add(entry);
            if (entry.candidate().factory() == null) {
                ModuleLifecycle.transition(entry, ModuleState.UNAVAILABLE, "RTS-MOD-004",
                        "rts.core.module.factoryMissing", List.of("factory"), false);
                        emit(entry.id().value(), "RTS-MOD-004", "rts.core.module.factoryMissing", Severity.ERROR,
                                Map.of("origin", entry.candidate().origin()), null);
            }
        }

        Map<ModuleId, ModuleEntry> viable = new LinkedHashMap<>();
        for (ModuleEntry entry : discovered) {
            if (entry.state() != ModuleState.DISCOVERED) {
                continue;
            }
            ModuleDescriptor d = entry.descriptor();
            boolean core = "core".equals(d.id().value());
            Boolean configured = config.value(enabledKey(d.id()), Boolean.class);
            boolean enabled = core || (configured != null ? configured : d.defaultEnabled());
            if (!enabled) {
                ModuleLifecycle.transition(entry, ModuleState.DISABLED, null, null, List.of(), false);
                continue;
            }
            if (ModuleApi.CURRENT < d.minApi() || ModuleApi.CURRENT > d.maxApi()) {
                unavailable(entry, "RTS-MOD-005", "rts.core.module.apiIncompatible", List.of("api"));
                continue;
            }
            List<String> missingMods = new ArrayList<>();
            for (String mod : d.optionalMods()) {
                OptionalModProbe.ProbeResult result = optionalMods.probe(mod);
                if (result == null || !result.present() || isMismatch(result.versionDetail())) {
                    missingMods.add(mod);
                }
            }
            if (!missingMods.isEmpty()) {
                unavailable(entry, "RTS-MOD-003", "rts.core.module.optionalMissing", missingMods);
                continue;
            }
            viable.put(entry.id(), entry);
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            for (ModuleId id : new ArrayList<>(viable.keySet())) {
                ModuleEntry entry = viable.get(id);
                List<String> missing = new ArrayList<>();
                for (ModuleId required : entry.descriptor().requires()) {
                    ModuleEntry dependency = entries.get(required);
                    if (!viable.containsKey(required) || dependency == null || dependency == entry) {
                        missing.add(required.value());
                    }
                }
                if (!missing.isEmpty()) {
                    viable.remove(id);
                    unavailable(entry, "RTS-MOD-002", "rts.core.module.dependencyMissing", missing);
                    changed = true;
                }
            }
        }

        Set<ModuleId> pending = new LinkedHashSet<>(viable.keySet());
        Set<ModuleId> installed = new LinkedHashSet<>();
        while (!pending.isEmpty()) {
            List<ModuleEntry> ready = new ArrayList<>();
            for (ModuleId id : pending) {
                ModuleEntry entry = viable.get(id);
                if (installed.containsAll(entry.descriptor().requires())) {
                    ready.add(entry);
                }
            }
            if (ready.isEmpty()) {
                for (ModuleId id : new ArrayList<>(pending)) {
                    unavailable(entries.get(id), "RTS-MOD-002", "rts.core.module.dependencyCycle",
                            List.of(id.value()));
                    pending.remove(id);
                }
                break;
            }
            ready.sort(Comparator
                    .comparingInt((ModuleEntry e) -> "core".equals(e.id().value()) ? 0 : 1)
                    .thenComparing(e -> e.id().value()));
            ModuleEntry next = ready.get(0);
            pending.remove(next.id());
            installed.add(next.id());
            installOne(next);
        }
    }

    private void installOne(ModuleEntry entry) {
        ModuleDescriptor descriptor = entry.descriptor();
        List<String> failedDependencies = new ArrayList<>();
        for (ModuleId required : descriptor.requires()) {
            ModuleEntry dependency = entries.get(required);
            if (dependency == null || dependency.state() != ModuleState.ENABLED) {
                failedDependencies.add(required.value());
            }
        }
        if (!failedDependencies.isEmpty()) {
            unavailable(entry, "RTS-MOD-002", "rts.core.module.dependencyMissing", failedDependencies);
            return;
        }
        ModuleLifecycle.transition(entry, ModuleState.LOADING, null, null, List.of(), false);
        RtsModule module = null;
        try {
            module = entry.candidate().factory().create();
            if (module == null) {
                throw new IllegalStateException("module factory returned null");
            }
            entry.setInstance(module);
            RtsContextImpl context = new RtsContextImpl(entry.id(), services.forModule(entry.id()),
                    config.forModule(entry.id()), diagnostics, extensions.forModule(entry.id()));
            entry.setContext(context);
            module.onLoad(context);
            collectSchemas(entry, context);
            module.onEnable(context);
            ModuleLifecycle.transition(entry, ModuleState.ENABLED, null, null, List.of(), false);
            installOrder.add(entry.id());
        } catch (Throwable failure) {
            entry.setInstance(null);
            entry.setContext(null);
            String code = "core".equals(entry.id().value()) ? "RTS-MOD-012" : "RTS-MOD-004";
            ModuleLifecycle.transition(entry, ModuleState.FAILED, code, "rts.core.module.installFailed",
                    List.of(), false);
            emit(entry.id().value(), code, "rts.core.module.installFailed", Severity.ERROR,
                    Map.of("phase", "install"), failure);
            services.unregisterOwner(entry.id());
            extensions.removeOwner(entry.id());
        }
    }

    private void collectSchemas(ModuleEntry entry, RtsContextImpl context) {
        List<com.gtnhrts.rts.api.ext.Contribution<com.gtnhrts.rts.api.config.ConfigSchema>> contributed =
                context.extensions().contributions(ConfigSchemaRegistry.POINT);
        for (com.gtnhrts.rts.api.ext.Contribution<com.gtnhrts.rts.api.config.ConfigSchema> contribution : contributed) {
            if (entry.id().equals(contribution.owner())) {
                schemas.register(contribution.value());
                config.reload();
            }
        }
    }

    private void unavailable(ModuleEntry entry, String code, String messageKey, List<String> missing) {
        ModuleLifecycle.transition(entry, ModuleState.UNAVAILABLE, code, messageKey, missing, false);
        emit(entry.id().value(), code, messageKey, Severity.WARN, Map.of("missing", String.join(",", missing)), null);
    }

    private static boolean isMismatch(String detail) {
        if (detail == null) {
            return false;
        }
        String lower = detail.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("mismatch") || lower.contains("incompatible") || lower.contains("unsupported");
    }

    private static String enabledKey(ModuleId id) {
        return "rts.core.module." + id.value() + ".enabled";
    }

    public Optional<ModuleStatus> status(ModuleId id) {
        Objects.requireNonNull(id, "id");
        ModuleEntry entry = entries.get(id);
        return entry == null ? Optional.empty() : Optional.of(entry.status());
    }

    public List<ModuleDescriptor> descriptors() {
        return entries.values().stream().map(ModuleEntry::descriptor).toList();
    }

    public List<ModuleStatus> statuses() {
        List<ModuleStatus> result = new ArrayList<>();
        for (ModuleEntry entry : entries.values()) {
            result.add(entry.status());
        }
        return List.copyOf(result);
    }

    public boolean disable(ModuleId id, DisableReason reason) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(reason, "reason");
        ModuleEntry entry = entries.get(id);
        if (entry == null) {
            return false;
        }
        if ("core".equals(id.value()) && reason != DisableReason.SHUTDOWN) {
            emit(id.value(), "RTS-MOD-010", "rts.core.module.coreUnyielding", Severity.WARN,
                    Map.of("operation", "disable"), null);
            return false;
        }
        if (entry.state() == ModuleState.DISABLED) {
            return true;
        }
        if (entry.state() != ModuleState.ENABLED) {
            return false;
        }
        ModuleLifecycle.transition(entry, ModuleState.STOPPING, null, null, List.of(), false);
        RtsModule module = entry.instance();
        RtsContextImpl context = entry.context();
        try {
            if (module != null) {
                module.onDisable(context);
            }
        } catch (Throwable failure) {
            emit(id.value(), "RTS-MOD-007", "rts.core.module.disableFailed", Severity.ERROR,
                    Map.of("reason", reason.name()), failure);
        }
        try {
            if (module != null) {
                module.onUnload(context);
            }
        } catch (Throwable failure) {
            emit(id.value(), "RTS-MOD-007", "rts.core.module.unloadFailed", Severity.ERROR,
                    Map.of("reason", reason.name()), failure);
        }
        entry.setInstance(null);
        entry.setContext(null);
        services.unregisterOwner(id);
        extensions.removeOwner(id);
        ModuleLifecycle.transition(entry, ModuleState.DISABLED, null, null, List.of(), false);
        return true;
    }

    public boolean reportRuntimeFailure(ModuleId id, String code, Throwable failure) {
        Objects.requireNonNull(id, "id");
        ModuleEntry entry = entries.get(id);
        if (entry == null || entry.state() != ModuleState.ENABLED) {
            return false;
        }
        String reasonCode = code == null || code.isBlank()
                ? ("core".equals(id.value()) ? "RTS-MOD-012" : "RTS-MOD-007") : code;
        ModuleLifecycle.transition(entry, ModuleState.FAILED, reasonCode, "rts.core.module.runtimeFailure",
                List.of(), false);
        emit(id.value(), reasonCode, "rts.core.module.runtimeFailure", Severity.ERROR,
                Map.of("phase", "runtime"), failure);
        services.unregisterOwner(id);
        extensions.removeOwner(id);
        entry.setInstance(null);
        return true;
    }

    public void stopAll() {
        for (int i = installOrder.size() - 1; i >= 0; i--) {
            ModuleId id = installOrder.get(i);
            ModuleEntry entry = entries.get(id);
            if (entry != null && entry.state() == ModuleState.ENABLED) {
                disable(id, DisableReason.SHUTDOWN);
            }
        }
        installOrder.clear();
    }

    public ServiceRegistryImpl services() {
        return services;
    }

    public ExtensionRegistryImpl extensions() {
        return extensions;
    }

    public ConfigServiceImpl config() {
        return config;
    }

    public ConfigSchemaRegistry schemaRegistry() {
        return schemas;
    }

    private void emit(String moduleId, String code, String messageKey, Severity severity,
            Map<String, String> fields, Throwable failure) {
        Map<String, String> allFields = new LinkedHashMap<>(fields);
        allFields.put("messageKey", messageKey);
        diagnostics.emit(new DiagnosticEvent(diagnosticSeq.incrementAndGet(), 0L, moduleId, code, severity,
                null, "module", allFields, failure == null ? null : failure.getClass().getName(), null));
    }
}
