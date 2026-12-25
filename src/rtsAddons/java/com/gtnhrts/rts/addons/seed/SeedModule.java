package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.exploration.SurveyStore;
import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.RtsModule;
import com.gtnhrts.rts.api.module.RtsModuleType;
import com.gtnhrts.rts.core.module.registry.ModuleApi;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Default-off optional seed module. Enable creates an empty in-memory tool service but never
 * opens a session or predicts/inferes/validates by itself. Disable/unload closes any session,
 * clears candidates/seed references and leaves P117 survey data untouched. No thread, timer,
 * listener, network endpoint or persistent seed file is created.
 *
 * <p>A no-arg instance (required by discovery) has an empty model registry and may find a
 * SurveyStore through the context service registry. Local assembly can inject verified models
 * and the store through the explicit constructor. No module is registered while disabled.</p>
 */
@RtsModuleType(id = SeedModule.ID, version = SeedModule.VERSION, defaultEnabled = false,
        requires = {"core"})
public final class SeedModule implements RtsModule {

    public static final String ID = "seed";
    public static final String VERSION = "0.2.0.0";

    private final SeedModelRegistry models;
    private SurveyStore survey;
    private SeedToolService service;
    private boolean enabled;

    public SeedModule() {
        this(new SeedModelRegistry(), null);
    }

    /** Explicit local assembly constructor; does not enable the module. */
    public SeedModule(SeedModelRegistry models, SurveyStore survey) {
        this.models = Objects.requireNonNull(models, "models");
        this.survey = survey;
    }

    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor(new ModuleId(ID), VERSION, ModuleSide.CLIENT, false, false,
                Set.of(new ModuleId("core")), Set.of(), ModuleApi.CURRENT, ModuleApi.CURRENT);
    }

    @Override
    public void onLoad(RtsContext ctx) {
        // Loading never registers services, opens a session or validates anything.
    }

    @Override
    public synchronized void onEnable(RtsContext ctx) {
        if (enabled) {
            return;
        }
        enabled = true;
        SurveyStore resolved = survey;
        if (resolved == null && ctx != null) {
            resolved = ctx.services().find(SurveyStore.class).orElse(null);
        }
        if (resolved == null) {
            return;
        }
        DiagnosticSink sink = ctx == null ? event -> { } : ctx.diagnostics();
        service = new SeedToolService(models, resolved, new SeedDiagnostics(sink));
    }

    @Override
    public synchronized void onDisable(RtsContext ctx) {
        clearSession();
    }

    @Override
    public synchronized void onUnload(RtsContext ctx) {
        clearSession();
    }

    private void clearSession() {
        if (service != null) {
            service.disable();
            service = null;
        }
        enabled = false;
    }

    /** The registry attached at construction; useful for explicit local model registration. */
    public SeedModelRegistry models() {
        return models;
    }

    public synchronized boolean isEnabled() {
        return enabled;
    }

    /** Empty unless enabled with an available SurveyStore. */
    public synchronized Optional<SeedToolService> service() {
        return Optional.ofNullable(service);
    }

    /** Test/local assembly seam; ignored for binding after the service exists until re-enable. */
    public synchronized void bindSurvey(SurveyStore store) {
        this.survey = Objects.requireNonNull(store, "store");
    }
}
