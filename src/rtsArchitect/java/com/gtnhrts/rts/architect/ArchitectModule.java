package com.gtnhrts.rts.architect;

import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.RtsModule;
import com.gtnhrts.rts.api.module.RtsModuleType;
import com.gtnhrts.rts.api.module.ServiceRegistry;
import com.gtnhrts.rts.api.wire.WiringRouter;
import com.gtnhrts.rts.archcore.blueprint.diff.OccupancyView;
import com.gtnhrts.rts.archcore.build.plan.WorkOrderPlanner;
import com.gtnhrts.rts.archcore.projection.ProjectionDeriver;
import com.gtnhrts.rts.archcore.safety.OccupancyLedger;
import com.gtnhrts.rts.archcore.structure.StructureTemplateRegistry;
import com.gtnhrts.rts.archcore.wire.model.WireTypeCatalog;
import com.gtnhrts.rts.archcore.wire.router.WireRouter;
import com.gtnhrts.rts.architect.blueprint.format.FormatRegistry;
import com.gtnhrts.rts.architect.blueprint.library.BlueprintLibraryService;
import com.gtnhrts.rts.architect.blueprint.library.BlueprintLibraryStore;
import com.gtnhrts.rts.architect.build.plan.BuildWorkOrderService;
import com.gtnhrts.rts.architect.build.plan.MaterialProductionBinding;
import com.gtnhrts.rts.architect.build.plan.WorkOrderRuntime;
import com.gtnhrts.rts.architect.projection.ProjectionPreview;
import com.gtnhrts.rts.architect.projection.ProjectionRenderHost;
import com.gtnhrts.rts.architect.projection.ProjectionRenderSource;
import com.gtnhrts.rts.core.module.registry.ModuleApi;
import java.time.Clock;
import java.util.Set;

/** Standard client module. Only the host port acquires a Forge listener, and only on enable. */
@RtsModuleType(id = ArchitectModule.ID, version = ArchitectModule.VERSION, defaultEnabled = true, requires = {"core"})
public final class ArchitectModule implements RtsModule {
    public static final String ID = "architect";
    public static final String VERSION = "0.2.0.2";

    private ProjectionRenderHost.Registration renderer;
    private ProjectionPreview preview;

    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor(new ModuleId(ID), VERSION, ModuleSide.CLIENT, false, true,
                Set.of(new ModuleId("core")), Set.of(), ModuleApi.CURRENT, ModuleApi.CURRENT);
    }

    @Override
    public void onLoad(RtsContext ctx) {
        ServiceRegistry services = ctx.services();
        ModuleId owner = ctx.moduleId();
        BlueprintLibraryStore store = new BlueprintLibraryStore(services.require(DataStore.class));
        Clock clock = services.find(Clock.class).orElseGet(Clock::systemUTC);
        services.register(BlueprintLibraryStore.class, store, owner);
        services.register(BlueprintLibraryService.class,
                new BlueprintLibraryService(store, clock, ctx.diagnostics(), ID, "blueprint-library"), owner);
        services.register(FormatRegistry.class, new FormatRegistry(), owner);
        services.register(StructureTemplateRegistry.class, StructureTemplateRegistry.builtin(), owner);
        services.register(WorkOrderPlanner.class, new WorkOrderPlanner(), owner);
        OccupancyLedger ledger = new OccupancyLedger();
        services.register(OccupancyLedger.class, ledger, owner);
        services.register(OccupancyView.class, ledger, owner);
        services.find(WireTypeCatalog.class).filter(catalog -> catalog.size() > 0)
                .ifPresent(catalog -> services.register(WiringRouter.class, new WireRouter(catalog), owner));

        // Preview and pure planning remain usable without a live world, stock ledger or task engine.
        var runtime = services.find(WorkOrderRuntime.class);
        var tasks = services.find(TaskService.class);
        var stock = services.find(ReservationLedger.class);
        if (runtime.isPresent() && tasks.isPresent() && stock.isPresent()) {
            services.register(BuildWorkOrderService.class, new BuildWorkOrderService(runtime.get(), tasks.get(),
                    stock.get(), services.find(MaterialProductionBinding.class).orElse(null)), owner);
        }
        ProjectionDeriver deriver = new ProjectionDeriver();
        services.register(ProjectionDeriver.class, deriver, owner);
        preview = new ProjectionPreview(deriver, services.find(BuildWorkOrderService.class));
        services.register(ProjectionPreview.class, preview, owner);
        services.register(ProjectionRenderSource.class, preview, owner);
    }

    @Override
    public void onEnable(RtsContext ctx) {
        if (renderer == null) {
            ctx.services().find(ProjectionRenderHost.class).ifPresent(host -> renderer = host.install(ctx));
        }
    }

    @Override
    public void onDisable(RtsContext ctx) {
        if (preview != null) preview.clear();
        if (renderer != null) {
            renderer.uninstall();
            renderer = null;
        }
    }

    @Override
    public void onUnload(RtsContext ctx) {
        onDisable(ctx);
        preview = null;
    }
}
