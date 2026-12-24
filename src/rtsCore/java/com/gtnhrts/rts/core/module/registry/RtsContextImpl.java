package com.gtnhrts.rts.core.module.registry;

import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.ext.ExtensionRegistry;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.ServiceRegistry;
import java.util.Objects;

/** Narrow capability view handed to one module; it never exposes registry or lifecycle internals. */
public final class RtsContextImpl implements RtsContext {

    private final ModuleId moduleId;
    private final ServiceRegistry services;
    private final ConfigService config;
    private final DiagnosticSink diagnostics;
    private final ExtensionRegistry extensions;

    public RtsContextImpl(ModuleId moduleId, ServiceRegistry services, ConfigService config,
            DiagnosticSink diagnostics, ExtensionRegistry extensions) {
        this.moduleId = Objects.requireNonNull(moduleId, "moduleId");
        this.services = Objects.requireNonNull(services, "services");
        this.config = Objects.requireNonNull(config, "config");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.extensions = Objects.requireNonNull(extensions, "extensions");
    }

    @Override
    public ModuleId moduleId() {
        return moduleId;
    }

    @Override
    public ServiceRegistry services() {
        return services;
    }

    @Override
    public ConfigService config() {
        return config;
    }

    @Override
    public DiagnosticSink diagnostics() {
        return diagnostics;
    }

    @Override
    public ExtensionRegistry extensions() {
        return extensions;
    }
}
