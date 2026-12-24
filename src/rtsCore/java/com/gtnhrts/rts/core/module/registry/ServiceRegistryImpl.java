package com.gtnhrts.rts.core.module.registry;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ServiceRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Owner-checked single-provider service registry. Views returned to modules are bound to their module id. */
public final class ServiceRegistryImpl implements ServiceRegistry {

    private final Map<Class<?>, Registration> services;
    private final ModuleId caller;
    private final DiagnosticSink diagnostics;
    private final AtomicLong seq;

    public ServiceRegistryImpl(DiagnosticSink diagnostics) {
        this(new LinkedHashMap<>(), null, diagnostics, new AtomicLong());
    }

    ServiceRegistryImpl(DiagnosticSink diagnostics, AtomicLong seq) {
        this(new LinkedHashMap<>(), null, diagnostics, seq);
    }

    private ServiceRegistryImpl(Map<Class<?>, Registration> services, ModuleId caller,
            DiagnosticSink diagnostics, AtomicLong seq) {
        this.services = services;
        this.caller = caller;
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.seq = seq;
    }

    ServiceRegistryImpl forModule(ModuleId owner) {
        return new ServiceRegistryImpl(services, Objects.requireNonNull(owner, "owner"), diagnostics, seq);
    }

    @Override
    public <T> void register(Class<T> type, T impl, ModuleId owner) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(impl, "impl");
        Objects.requireNonNull(owner, "owner");
        if (caller != null && !caller.equals(owner)) {
            deny(owner, "owner-mismatch");
            return;
        }
        synchronized (services) {
            if (services.containsKey(type)) {
                deny(owner, "duplicate-service");
                return;
            }
            services.put(type, new Registration(impl, owner));
        }
    }

    @Override
    public <T> Optional<T> find(Class<T> type) {
        Objects.requireNonNull(type, "type");
        synchronized (services) {
            Registration registration = services.get(type);
            return registration == null ? Optional.empty() : Optional.of(type.cast(registration.impl()));
        }
    }

    @Override
    public <T> T require(Class<T> type) {
        return find(type).orElseThrow(() -> new IllegalStateException(
                "RTS-MOD-010 SERVICE_REGISTRATION_DENIED missing " + type.getName()));
    }

    @Override
    public Set<ModuleId> ownersOf(Class<?> type) {
        Objects.requireNonNull(type, "type");
        synchronized (services) {
            Registration registration = services.get(type);
            return registration == null ? Set.of() : Set.of(registration.owner());
        }
    }

    /** Removes every registration owned by a stopped/failed module. */
    public void unregisterOwner(ModuleId owner) {
        Objects.requireNonNull(owner, "owner");
        synchronized (services) {
            services.entrySet().removeIf(entry -> owner.equals(entry.getValue().owner()));
        }
    }

    private void deny(ModuleId owner, String detail) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("detail", detail);
        fields.put("messageKey", "rts.core.module.registrationDenied");
        diagnostics.emit(new DiagnosticEvent(seq.incrementAndGet(), 0L, owner.value(), "RTS-MOD-010",
                Severity.WARN, null, "module", fields, null, null));
    }

    private record Registration(Object impl, ModuleId owner) {}
}
