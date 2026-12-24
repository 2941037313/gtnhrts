package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskFilter;
import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.core.task.store.TaskRuntime;
import com.gtnhrts.rts.core.task.store.TaskServiceImpl;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Maps P021's frozen port onto the P018 scheduler-seam raw primitives. */
public final class TaskRuntimeScheduleAdapter implements TaskSchedulePort {
    private final TaskRuntime runtime;

    public TaskRuntimeScheduleAdapter(TaskRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    public TaskRuntimeScheduleAdapter(TaskServiceImpl service) {
        this(Objects.requireNonNull(service, "service").runtime());
    }

    public TaskRuntime runtime() { return runtime; }

    @Override public Optional<TaskView> find(TaskId id) { return runtime.find(id); }
    @Override public List<TaskView> snapshots() { return runtime.list(TaskFilter.all()); }
    @Override public TaskGroup rootGroup() { return runtime.rootGroup(); }
    @Override public TaskGroup group(TaskId parentId) { return runtime.group(parentId); }
    @Override public TaskDriver driverFor(TaskKind kind) { return runtime.driver(kind).orElse(null); }

    @Override
    public TaskContext bindContext(TaskId id, long tick, InstructionAdmission admission) {
        Objects.requireNonNull(admission, "admission");
        return runtime.bindContext(id, tick,
                (taskId, taskRevision, instruction, admissionTick) -> {
                    AdmissionResult result = admission.request(taskId, taskRevision, instruction, admissionTick);
                    if (result.accepted()) {
                        runtime.setActiveInstruction(taskId, instruction.id());
                    }
                    return result.accepted();
                });
    }

    @Override
    public Optional<WaitInfo> waitInfo(TaskId id) {
        return runtime.waitInfo(id).map(info -> new WaitInfo(info.wakeAtTick(), info.reasonKey(), info.woken()));
    }

    @Override public boolean markRunning(TaskId id, long rev) { return runtime.markRunning(id, rev); }
    @Override public boolean markWaitingWoken(TaskId id, long rev) { return runtime.markWaitingWoken(id, rev); }
    @Override public boolean markPaused(TaskId id, long rev) { return runtime.markPaused(id, rev); }
    @Override public boolean markNeedsAttention(TaskId id, long rev, TaskFailure failure) {
        return runtime.markNeedsAttention(id, rev, failure);
    }
    @Override public boolean markRecovering(TaskId id, long rev) { return runtime.markRecovering(id, rev); }
    @Override public void deliverRecover(TaskId id, RecoveryReport report) { runtime.deliverRecover(id, report); }

    @Override
    public void onInstructionTerminal(TaskId taskId, InstructionId instructionId) {
        try {
            runtime.clearActiveInstruction(taskId, instructionId);
        } catch (RuntimeException ignored) {
            // Terminal/cancelled records may retain an old active id; no further requests are possible.
            // The scheduler also isolates any port hook failure as code 012.
        }
    }
}
