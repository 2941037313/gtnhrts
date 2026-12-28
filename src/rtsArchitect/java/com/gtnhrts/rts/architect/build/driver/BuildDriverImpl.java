package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.build.BuildDriver;
import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import com.gtnhrts.rts.architect.build.plan.BuildWorkOrderService;
import java.util.Objects;
import java.util.Optional;

/** C06 BuildDriver facade: idempotent engine tick and TaskService pause/cancel only. */
public final class BuildDriverImpl implements BuildDriver {
    private final BuildDriverEngine engine;
    private final TaskService tasks;
    private final BuildWorkOrderService orders;

    public BuildDriverImpl(BuildDriverEngine engine, TaskService tasks, BuildWorkOrderService orders) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.orders = Objects.requireNonNull(orders, "orders");
    }

    @Override public void tick(String planId) { engine.tickByPlan(planId); }

    @Override public void pause(String planId) { apply(planId, TaskAction.PAUSE); }

    @Override public void cancel(String planId) { apply(planId, TaskAction.CANCEL); }

    private void apply(String planId, TaskAction action) {
        if (planId == null) return;
        Optional<WorkOrder> order = orders.findByPlan(planId);
        if (order.isEmpty()) return;
        TaskId taskId = order.get().taskId();
        Optional<TaskView> view = tasks.find(taskId);
        if (view.isEmpty() || view.get().state().isTerminal()) return;
        TaskOutcome outcome = tasks.apply(taskId, action, view.get().revision());
        if (outcome == null || !outcome.accepted()) return;
    }
}
