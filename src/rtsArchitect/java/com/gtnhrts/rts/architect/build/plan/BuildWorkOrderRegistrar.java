package com.gtnhrts.rts.architect.build.plan;

import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.ledger.ReservationLedger;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.architect.projection.ProjectionRenderSource;
import java.util.Objects;

/**
 * Best-effort P089 registrar over the frozen RtsContext service registry API. It does not add a
 * module, thread, command or registry mutation hook: if registry registration is denied or the
 * host does not expose the required TaskService/ReservationLedger, the returned in-memory service
 * is still usable directly and the gap is left for host integration.
 */
public final class BuildWorkOrderRegistrar {
    private final WorkOrderRuntime runtime;
    private final MaterialProductionBinding binding;

    public BuildWorkOrderRegistrar(WorkOrderRuntime runtime, MaterialProductionBinding binding) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.binding = binding;
    }

    public BuildWorkOrderService install(RtsContext context) {
        Objects.requireNonNull(context, "context");
        TaskService tasks;
        ReservationLedger ledger;
        try {
            tasks = context.services().find(TaskService.class).orElse(null);
            ledger = context.services().find(ReservationLedger.class).orElse(null);
        } catch (RuntimeException unavailable) {
            tasks = null;
            ledger = null;
        }
        if (tasks == null || ledger == null)
            throw new IllegalStateException("RTS-MOD-010 build work-order host services unavailable");
        BuildWorkOrderService service = new BuildWorkOrderService(runtime, tasks, ledger, binding);
        bestEffortRegister(context, BuildWorkOrderService.class, service);
        bestEffortRegister(context, WorkOrderRuntime.class, runtime);
        if (binding != null) bestEffortRegister(context, MaterialProductionBinding.class, binding);
        bestEffortRegister(context, ProjectionRenderSource.class, service);
        return service;
    }

    private static <T> void bestEffortRegister(RtsContext context, Class<T> type, T value) {
        try {
            context.services().register(type, value, context.moduleId());
        } catch (RuntimeException deniedOrDuplicate) {
            // In-memory service remains returned; host wiring owns registry conflict handling.
        }
    }

    public static BuildWorkOrderService install(RtsContext context, WorkOrderRuntime runtime,
            MaterialProductionBinding binding) {
        return new BuildWorkOrderRegistrar(runtime, binding).install(context);
    }
}
