package com.gtnhrts.rts.automation;

import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.module.RtsModule;
import com.gtnhrts.rts.api.module.RtsModuleType;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.plan.PlanService;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.autocore.plan.service.PlanRevisionGuard;
import com.gtnhrts.rts.autocore.plan.service.PlanServiceEngine;
import com.gtnhrts.rts.automation.nav.world.NavPlanningFacade;
import com.gtnhrts.rts.automation.step1.Step1Runtime;
import com.gtnhrts.rts.automation.storage.registry.StorageDiscoveryService;
import com.gtnhrts.rts.automation.world.WorldTileEntityQueryImpl;
import com.gtnhrts.rts.automation.world.ForgeWorldReadSource;
import com.gtnhrts.rts.automation.world.WorldChangeSink;
import com.gtnhrts.rts.automation.world.WorldQueryImpl;
import com.gtnhrts.rts.automation.world.WorldQueryPolicy;
import com.gtnhrts.rts.automation.world.WorldRevisionTracker;
import com.gtnhrts.rts.core.command.CommandRegistry;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.core.module.registry.ModuleApi;
import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.core.runtime.GenerationSource;
import com.gtnhrts.rts.core.runtime.TickPipeline;
import com.gtnhrts.rts.core.runtime.Ticker;
import com.gtnhrts.rts.core.store.Journal;
import com.gtnhrts.rts.core.task.store.TaskKindRegistry;
import java.util.List;
import java.util.Set;

@RtsModuleType(id = AutomationModule.ID, version = AutomationModule.VERSION,
        defaultEnabled = true, requires = {"core"})
public final class AutomationModule implements RtsModule {
    public static final String ID = "automation";
    public static final String VERSION = "0.2.0.2";
    private AutomationRuntime runtime;
    private Step1Runtime step1;
    private TickPipeline ticks;
    private boolean attached;

    @Override public ModuleDescriptor descriptor() {
        return new ModuleDescriptor(new ModuleId(ID), VERSION, ModuleSide.CLIENT, false, true,
                Set.of(new ModuleId("core")), Set.of(), ModuleApi.CURRENT, ModuleApi.CURRENT);
    }

    @Override public void onLoad(RtsContext ctx) {
        var services = ctx.services();
        var owner = ctx.moduleId();
        ticks = services.require(TickPipeline.class);
        Clock clock = services.require(Clock.class);
        GenerationSource generations = services.require(GenerationSource.class);
        Ticker ticker = services.require(Ticker.class);
        WorldRevisionTracker revisions = new WorldRevisionTracker();
        var source = new ForgeWorldReadSource();
        var world = new WorldQueryImpl(source, revisions, WorldQueryPolicy.standard(), List.of(),
                ctx.diagnostics(), ticker::tick);
        var control = new ControlStateMachine(0L);
        var tiles = new WorldTileEntityQueryImpl(source, revisions, WorldQueryPolicy.standard(), ctx.diagnostics());
        services.register(StorageDiscoveryService.class, new StorageDiscoveryService(world, tiles, ctx.diagnostics()), owner);
        var drivers = new TaskKindRegistry();
        runtime = new AutomationRuntime(ctx, control, drivers, revisions);
        CommandRegistry commandRegistry = services.require(CommandRegistry.class);
        step1 = new Step1Runtime(ctx, runtime, world, source, tiles, revisions, generations, clock,
                ticker, control, drivers, commandRegistry, services.require(Journal.class));
        runtime.attachStep1(step1);
        drivers.register(new SurveyDriver(source, world, runtime));
        step1.registerOnce();
        services.register(WorldQuery.class, world, owner);
        services.register(WorldChangeSink.class, revisions, owner);
        services.register(PlanService.class, step1.planService(), owner);
        services.register(Step1Runtime.class, step1, owner);
        services.register(NavPlanningFacade.class, NavPlanningFacade.live(clock), owner);
        services.register(PlayerControl.class, control, owner);
        services.register(ControlStateMachine.class, control, owner);
        services.register(TaskKindRegistry.class, drivers, owner);
        services.register(TaskService.class, runtime, owner);
        services.register(AutomationRuntime.class, runtime, owner);
        commandRegistry.register("rts2.survey", owner, runtime::survey);
        for (String action : List.of("pause", "resume", "cancel")) {
            commandRegistry.register("task." + action, owner, runtime::taskAction);
        }
    }

    @Override public void onEnable(RtsContext ctx) {
        if (!attached) {
            ticks.add(runtime);
            if (step1 != null) step1.setEnabled(true);
            attached = true;
            runtime.enabled = true;
        }
    }

    @Override public void onDisable(RtsContext ctx) {
        if (attached) {
            runtime.enabled = false;
            if (step1 != null) step1.setEnabled(false);
            ticks.remove(runtime.name());
            attached = false;
            runtime.deactivate();
        }
    }

    @Override public void onUnload(RtsContext ctx) { onDisable(ctx); }
}
