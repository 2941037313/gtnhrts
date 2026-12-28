package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.build.BuildDriver;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.build.FormationVerifier;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.archcore.build.plan.BuildTaskKinds;
import com.gtnhrts.rts.architect.build.plan.BuildWorkOrderService;
import com.gtnhrts.rts.core.task.store.TaskKindRegistry;
import java.util.Map;
import java.util.Objects;

/**
 * Best-effort registrar over the frozen TaskKindRegistry/ServiceRegistry APIs. It never creates a
 * module, thread or network service; missing host bindings are diagnosed and left to P103/P147.
 */
public final class BuildDriverRegistrar {
    private final BuildWorkOrderService orders;
    private final BuildDriverEngine.PlanSource plans;
    private final BuildWorldView world;
    private final FormationVerifier formation;
    private final TaskService tasks;
    private BuildTaskDriver driver;
    private BuildDriverImpl impl;
    private BuildDriverDiagnostics diagnostics;

    public BuildDriverRegistrar(BuildWorkOrderService orders, BuildDriverEngine.PlanSource plans,
            BuildWorldView world, FormationVerifier formation, TaskService tasks) {
        this.orders = Objects.requireNonNull(orders, "orders");
        this.plans = Objects.requireNonNull(plans, "plans");
        this.world = Objects.requireNonNull(world, "world");
        this.formation = Objects.requireNonNull(formation, "formation");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
    }

    public void install(RtsContext ctx) {
        Objects.requireNonNull(ctx, "ctx");
        diagnostics = new BuildDriverDiagnostics(ctx.diagnostics(), ctx.moduleId().value());
        BuildDriverEngine engine = new BuildDriverEngine(orders, plans, world, formation, diagnostics);
        driver = new BuildTaskDriver(engine);
        impl = new BuildDriverImpl(engine, tasks, orders);
        try {
            TaskKindRegistry registry = ctx.services().find(TaskKindRegistry.class).orElse(null);
            if (registry == null) {
                diagnostics.emit("RTS-BLD-035", Severity.WARN, Map.of("detail", "task-kind-registry-missing"));
            } else {
                registry.register(BuildTaskKinds.BUILD, driver);
            }
        } catch (RuntimeException failure) {
            diagnostics.emit("RTS-BLD-035", Severity.WARN, Map.of("detail", "task-driver-register-failed"));
        }
        try { ctx.services().register(BuildDriver.class, impl, ctx.moduleId()); }
        catch (RuntimeException failure) {
            diagnostics.emit("RTS-BLD-035", Severity.WARN, Map.of("detail", "build-driver-register-failed"));
        }
    }

    /** Registry API has no unregister; this only drops this registrar's references. */
    public void uninstall() {
        driver = null;
        impl = null;
        diagnostics = null;
    }
}
