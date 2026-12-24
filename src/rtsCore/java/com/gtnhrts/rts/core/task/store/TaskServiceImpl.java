package com.gtnhrts.rts.core.task.store;

import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskFilter;
import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.Ticker;
import com.gtnhrts.rts.core.task.model.TaskIdSource;
import com.gtnhrts.rts.core.task.model.TaskRuleException;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Sole public task-management facade; converts rule failures into TaskOutcome rejections. */
public final class TaskServiceImpl implements TaskService {

    private final TaskRuntime runtime;

    public TaskServiceImpl(TaskRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    public TaskServiceImpl(ScopeId scope, TaskStorePort store, Ticker ticker,
            MainThread mainThread, Clock clock, DiagnosticSink sink) {
        this(new TaskRuntime(scope, store, ticker, mainThread, clock, sink));
    }

    public TaskServiceImpl(ScopeId scope, TaskStorePort store, Ticker ticker,
            MainThread mainThread, Clock clock, DiagnosticSink sink, TaskIdSource ids) {
        this(new TaskRuntime(scope, store, ticker, mainThread, clock, sink, ids));
    }

    /** Assembly overload with an externally owned TaskKindRegistry shared via ServiceRegistry. */
    public TaskServiceImpl(ScopeId scope, TaskStorePort store, Ticker ticker,
            MainThread mainThread, Clock clock, DiagnosticSink sink, TaskIdSource ids,
            TaskKindRegistry drivers) {
        this(new TaskRuntime(scope, store, ticker, mainThread, clock, sink, ids, drivers));
    }

    /** Scheduler-seam assembly overload with default registry and injected services. */
    public TaskServiceImpl(ScopeId scope, TaskStorePort store, Ticker ticker,
            MainThread mainThread, Clock clock, DiagnosticSink sink, TaskIdSource ids,
            RtsServices services) {
        this(new TaskRuntime(scope, store, ticker, mainThread, clock, sink, ids, services));
    }

    /** Scheduler-seam assembly overload with shared registry and services. */
    public TaskServiceImpl(ScopeId scope, TaskStorePort store, Ticker ticker,
            MainThread mainThread, Clock clock, DiagnosticSink sink, TaskIdSource ids,
            TaskKindRegistry drivers, RtsServices services) {
        this(new TaskRuntime(scope, store, ticker, mainThread, clock, sink, ids, drivers,
                services));
    }

    public TaskRuntime runtime() {
        return runtime;
    }

    /** Convenience for assembly/P021; registration never invokes driver callbacks. */
    public void registerDriver(TaskDriver driver) {
        runtime.registerDriver(driver);
    }

    public TaskContext bindContext(TaskId id, long tick, TaskInstructionAdmission admission) {
        return runtime.bindContext(id, tick, admission);
    }

    public Optional<TaskWaitInfo> waitInfo(TaskId id) {
        return runtime.waitInfo(id);
    }

    public boolean markRunning(TaskId id, long expectedRevision) {
        return runtime.markRunning(id, expectedRevision);
    }

    public boolean markWaitingWoken(TaskId id, long expectedRevision) {
        return runtime.markWaitingWoken(id, expectedRevision);
    }

    public boolean markPaused(TaskId id, long expectedRevision) {
        return runtime.markPaused(id, expectedRevision);
    }

    public boolean markNeedsAttention(TaskId id, long expectedRevision, TaskFailure failure) {
        return runtime.markNeedsAttention(id, expectedRevision, failure);
    }

    public boolean markRecovering(TaskId id, long expectedRevision) {
        return runtime.markRecovering(id, expectedRevision);
    }

    public void deliverRecover(TaskId id, RecoveryReport report) {
        runtime.deliverRecover(id, report);
    }

    @Override
    public TaskOutcome create(TaskSpec spec) {
        try {
            return runtime.create(spec);
        } catch (TaskRuleException failure) {
            return rejected(TaskAction.CREATE, failure);
        }
    }

    @Override
    public TaskOutcome apply(TaskId id, TaskAction action, long expectedRevision) {
        try {
            return runtime.apply(id, action, expectedRevision);
        } catch (TaskRuleException failure) {
            return rejected(action, failure);
        }
    }

    @Override
    public TaskOutcome reorder(TaskId parentOrNull, List<TaskId> ordered,
            long expectedRevision) {
        try {
            return runtime.reorder(parentOrNull, ordered, expectedRevision);
        } catch (TaskRuleException failure) {
            return rejected(TaskAction.REORDER, failure);
        }
    }

    @Override
    public Optional<TaskView> find(TaskId id) {
        return runtime.find(id);
    }

    @Override
    public List<TaskView> list(TaskFilter filter) {
        return runtime.list(filter);
    }

    @Override
    public TaskGroup rootGroup() {
        return runtime.rootGroup();
    }

    @Override
    public TaskGroup group(TaskId parentId) {
        return runtime.group(parentId);
    }

    private TaskOutcome rejected(TaskAction action, TaskRuleException failure) {
        TaskId taskId = failure.taskId();
        TaskState state = runtime.stateOrDraft(taskId);
        return new TaskOutcome(false, taskId, action, state, failure.revision(),
                failure.toFailure());
    }
}
