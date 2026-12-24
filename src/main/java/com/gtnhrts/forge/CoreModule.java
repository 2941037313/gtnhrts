package com.gtnhrts.forge;

import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.RtsModule;
import com.gtnhrts.rts.api.module.RtsModuleType;
import com.gtnhrts.rts.core.module.registry.ModuleApi;
import java.util.Objects;
import java.util.Set;

/** Required built-in core module; registers platform services during onLoad and creates no threads. */
@RtsModuleType(id = "core", version = "0.2.0.0", required = true, defaultEnabled = true)
public final class CoreModule implements RtsModule {

    public static final String ID = "core";
    public static final String VERSION = "0.2.0.0";
    private final R2Runtime runtime;

    public CoreModule(R2Runtime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor(new ModuleId(ID), VERSION, ModuleSide.CLIENT, true, true,
                Set.of(), Set.of(), ModuleApi.CURRENT, ModuleApi.CURRENT);
    }

    @Override
    public void onLoad(RtsContext ctx) {
        runtime.registerCoreServices(ctx);
    }

    @Override
    public void onEnable(RtsContext ctx) {
        // No background work or listeners are created here.
    }

    @Override
    public void onDisable(RtsContext ctx) {
        // Core services stay owned by the runtime until close().
    }

    @Override
    public void onUnload(RtsContext ctx) {
        // No module-owned OS resources.
    }
}
