package com.gtnhrts.rts.core.task.store;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskFilter;
import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskService;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.ledger.LedgerTaskLookup;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.Ticker;
import com.gtnhrts.rts.core.task.model.TaskDocument;
import com.gtnhrts.rts.core.task.model.TaskFacts;
import com.gtnhrts.rts.core.task.model.TaskGroupRecord;
import com.gtnhrts.rts.core.task.model.TaskIdSource;
import com.gtnhrts.rts.core.task.model.TaskRecord;
import com.gtnhrts.rts.core.task.model.TaskRuleException;
import com.gtnhrts.rts.core.task.model.TaskStateMachine;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Main-thread-only task state/persistence engine. Every mutation prepares a complete
 * replacement document, saves it, and only then swaps in-memory state and checksum.
 */
public class TaskRuntime implements LedgerTaskLookup {

    private final ScopeId scope;
    private final TaskStorePort store;
    private final Ticker ticker;
    private final MainThread mainThread;
    private final Clock clock;
    private final DiagnosticSink sink;
    private final TaskIdSource ids;
    private final TaskKindRegistry drivers;
    private final RtsServices services;

    private static final RtsServices NO_SERVICES = new RtsServices() {
        @Override
        public <T> Optional<T> find(Class<T> type) {
            Objects.requireNonNull(type, "type");
            return Optional.empty();
        }

        @Override
        public <T> T require(Class<T> type) {
            Objects.requireNonNull(type, "type");
            throw new IllegalStateException("no RtsServices bound to TaskRuntime");
        }

        @Override
        public boolean has(Class<?> type) {
            Objects.requireNonNull(type, "type");
            return false;
        }
    };

    private TaskDocument document;
    private String checksum;
    private TaskStoreStatus status;

    public TaskRuntime(ScopeId scope, TaskStorePort store, Ticker ticker, MainThread mainThread,
            Clock clock, DiagnosticSink sink) {
        this(scope, store, ticker, mainThread, clock, sink, TaskIdSource.random(),
                new TaskKindRegistry(), NO_SERVICES);
    }

    public TaskRuntime(ScopeId scope, TaskStorePort store, Ticker ticker, MainThread mainThread,
            Clock clock, DiagnosticSink sink, TaskIdSource ids) {
        this(scope, store, ticker, mainThread, clock, sink, ids, new TaskKindRegistry(),
                NO_SERVICES);
    }

    /** Assembly overload allowing P014 to own/share the registry registered as TaskKindRegistry. */
    public TaskRuntime(ScopeId scope, TaskStorePort store, Ticker ticker, MainThread mainThread,
            Clock clock, DiagnosticSink sink, TaskIdSource ids, TaskKindRegistry drivers) {
        this(scope, store, ticker, mainThread, clock, sink, ids, drivers, NO_SERVICES);
    }

    /** Scheduler-seam overload; services are exposed only through bound TaskContext instances. */
    public TaskRuntime(ScopeId scope, TaskStorePort store, Ticker ticker, MainThread mainThread,
            Clock clock, DiagnosticSink sink, TaskIdSource ids, RtsServices services) {
        this(scope, store, ticker, mainThread, clock, sink, ids, new TaskKindRegistry(),
                services);
    }

    /** Assembly overload with shared registry and services for TaskContext callbacks. */
    public TaskRuntime(ScopeId scope, TaskStorePort store, Ticker ticker, MainThread mainThread,
            Clock clock, DiagnosticSink sink, TaskIdSource ids, TaskKindRegistry drivers,
            RtsServices services) {
        this.scope = Objects.requireNonNull(scope, "scope");
        if (scope.kind() != ScopeKind.PLAYER) {
            throw new IllegalArgumentException("tasks require a PLAYER scope");
        }
        this.store = Objects.requireNonNull(store, "store");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.ids = Objects.requireNonNull(ids, "ids");
        this.drivers = Objects.requireNonNull(drivers, "drivers");
        this.services = Objects.requireNonNull(services, "services");
        this.mainThread.assertMainThread("task");
        this.document = TaskDocument.empty();
        this.status = TaskStoreStatus.ok();
        loadInitial();
    }

    private void loadInitial() {
        try {
            Optional<TaskStorePort.StoredTasks> loaded = store.load();
            if (loaded == null) {
                throw new IllegalStateException("task store returned null optional");
            }
            if (loaded.isEmpty()) {
                document = TaskDocument.empty();
                checksum = null;
                status = TaskStoreStatus.ok();
                return;
            }
            TaskStorePort.StoredTasks stored = loaded.get();
            if (stored == null) {
                throw new IllegalStateException("task store returned null stored value");
            }
            document = deriveRecovering(stored.doc(), ticker.tick());
            checksum = stored.checksum();
            status = TaskStoreStatus.ok();
        } catch (RuntimeException failure) {
            document = TaskDocument.empty();
            checksum = null;
            status = TaskStoreStatus.blocked("RTS-CORE-016", "rts.core.task.store-blocked");
            emit("RTS-CORE-016", Severity.ERROR, null, "RTS-CORE-016", 0L,
                    null, underlying(failure));
        }
    }

    private static TaskDocument deriveRecovering(TaskDocument loaded, long tick) {
        if (tick < 0L) {
            throw new IllegalArgumentException("negative ticker tick");
        }
        List<TaskRecord> tasks = new ArrayList<>();
        boolean changed = false;
        for (TaskRecord task : loaded.tasks()) {
            if (task.state().isTerminal()) {
                tasks.add(task);
                continue;
            }
            changed = true;
            tasks.add(new TaskRecord(task.id(), task.spec(), TaskState.RECOVERING,
                    task.progress(), task.revision() + 1L, task.failure(),
                    task.activeInstruction(), null, 0L, false, task.createdAtTick(), tick,
                    task.lastProgressTick(), tick));
        }
        if (!changed) {
            return loaded;
        }
        return new TaskDocument(TaskDocument.DATA_VERSION, tasks, loaded.groups());
    }

    private static String underlying(RuntimeException failure) {
        if (failure instanceof DataStoreException data) {
            return data.code();
        }
        if (failure instanceof TaskRuleException rule) {
            String value = rule.args().get("data.code");
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return "RTS-DATA-004";
    }

    private void requireMain() {
        mainThread.assertMainThread("task");
    }

    private void requireWritable(TaskId taskId, TaskState state, long revision) {
        if (status.blocked()) {
            throw new TaskRuleException("RTS-CORE-016", "rts.core.task.store-blocked",
                    Map.of(), taskId, revision);
        }
    }

    private void emit(String reasonCode, Severity severity, TaskId taskId, String code,
            long revision, TaskState state, String dataCode) {
        Map<String, String> fields = new LinkedHashMap<>();
        if (taskId != null) {
            fields.put("taskId", taskId.canonical());
        }
        fields.put("code", code);
        fields.put("revision", Long.toString(Math.max(0L, revision)));
        fields.put("tick", Long.toString(ticker.tick()));
        if (state != null) {
            fields.put("state", state.name());
        }
        if (dataCode != null) {
            fields.put("data.code", dataCode);
        }
        try {
            sink.emit(new DiagnosticEvent(0L, clock.millis(), "core", reasonCode, severity,
                    taskId == null ? null : taskId.canonical(), "task", fields, null, null));
        } catch (RuntimeException ignored) {
            // Diagnostics are observational and never alter task state.
        }
    }

    private void emitConflict(TaskId id, TaskState state, long actualRevision) {
        emit("RTS-CORE-004", Severity.WARN, id, "RTS-CORE-004", actualRevision, state, null);
    }

    private void persist(TaskDocument next, TaskId diagTask, TaskState diagState,
            long diagRevision) {
        try {
            String nextChecksum = store.save(next, checksum);
            if (nextChecksum == null || nextChecksum.isEmpty()) {
                throw new IllegalStateException("task store returned empty checksum");
            }
            document = next;
            checksum = nextChecksum;
        } catch (RuntimeException failure) {
            String dataCode = underlying(failure);
            status = TaskStoreStatus.blocked("RTS-CORE-016", "rts.core.task.store-blocked");
            emit("RTS-CORE-016", Severity.ERROR, diagTask, "RTS-CORE-016", diagRevision,
                    diagState, dataCode);
            throw new TaskRuleException("RTS-CORE-016", "rts.core.task.persist-failed",
                    Map.of("data.code", dataCode), diagTask, diagRevision);
        }
    }

    // ---------------------------------------------------------------------
    // Public TaskService operations (TaskServiceImpl maps TaskRuleException to TaskOutcome).

    public TaskOutcome create(TaskSpec spec) {
        requireMain();
        Objects.requireNonNull(spec, "spec");
        requireWritable(null, TaskState.DRAFT, 0L);
        if (drivers.find(spec.kind()).isEmpty()) {
            throw new TaskRuleException("RTS-CORE-001", "rts.core.task.invalid-spec",
                    Map.of("reason", "kind"), null, 0L);
        }
        try {
            TaskRecord.validateSpecLimits(spec);
        } catch (IllegalArgumentException invalid) {
            throw new TaskRuleException("RTS-CORE-001", "rts.core.task.invalid-spec",
                    Map.of("reason", "params"), null, 0L);
        }
        long tick = ticker.tick();
        Map<TaskId, TaskRecord> tasks = new LinkedHashMap<>(document.byId());
        Map<TaskId, TaskGroupRecord> groups = new LinkedHashMap<>(document.groupsByParent());
        TaskId parentId = spec.parent();
        if (parentId != null) {
            TaskRecord parent = tasks.get(parentId);
            if (parent == null || parent.state().isTerminal()) {
                throw new TaskRuleException("RTS-CORE-005", "rts.core.task.parent-child",
                        Map.of("reason", "parent"), parentId, parent == null ? 0L : parent.revision());
            }
        }
        TaskId id = Objects.requireNonNull(ids.next(), "task id source returned null");
        if (tasks.containsKey(id)) {
            throw new TaskRuleException("RTS-CORE-001", "rts.core.task.invalid-spec",
                    Map.of("reason", "duplicate-id"), id, 0L);
        }
        TaskRecord fresh = new TaskRecord(id, spec, TaskState.DRAFT,
                new TaskProgress(0, -1, ""), 1L, null, null, null, 0L, false, tick, tick,
                tick, tick);
        tasks.put(id, fresh);
        groups.put(id, new TaskGroupRecord(id, List.of(), 0L));
        if (parentId == null) {
            TaskGroupRecord root = groups.get(null);
            List<TaskId> order = new ArrayList<>(root.orderedChildren());
            order.add(id);
            groups.put(null, new TaskGroupRecord(null, order, root.revision() + 1L));
        } else {
            TaskGroupRecord parentGroup = groups.get(parentId);
            List<TaskId> order = new ArrayList<>(parentGroup.orderedChildren());
            order.add(id);
            groups.put(parentId, new TaskGroupRecord(parentId, order,
                    parentGroup.revision() + 1L));
            TaskRecord oldParent = tasks.get(parentId);
            tasks.put(parentId, copy(oldParent, oldParent.state(), oldParent.progress(),
                    oldParent.revision() + 1L, oldParent.failure(), oldParent.activeInstruction(),
                    oldParent.waitReasonKey(), oldParent.waitUntilTick(), oldParent.wakeRequested(),
                    oldParent.stateSinceTick(), oldParent.lastProgressTick(), tick));
        }
        TaskDocument next = new TaskDocument(TaskDocument.DATA_VERSION,
                new ArrayList<>(tasks.values()), new ArrayList<>(groups.values()));
        persist(next, id, TaskState.DRAFT, 0L);
        return new TaskOutcome(true, id, TaskAction.CREATE, TaskState.DRAFT, 1L, null);
    }

    public TaskOutcome apply(TaskId id, TaskAction action, long expectedRevision) {
        requireMain();
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(action, "action");
        Map<TaskId, TaskRecord> snapshot = document.byId();
        if (action == TaskAction.CREATE || action == TaskAction.REORDER) {
            TaskRecord existing = snapshot.get(id);
            throw new TaskRuleException("RTS-CORE-003", "rts.core.task.illegal-transition",
                    Map.of("action", action.name()), id,
                    existing == null ? 0L : existing.revision());
        }
        TaskRecord pre = snapshot.get(id);
        requireWritable(id, pre == null ? TaskState.DRAFT : pre.state(),
                pre == null ? 0L : pre.revision());
        TaskRecord current = snapshot.get(id);
        if (current == null) {
            throw new TaskRuleException("RTS-CORE-002", "rts.core.task.not-found",
                    Map.of("taskId", id.canonical()), id, 0L);
        }
        if (expectedRevision != current.revision()) {
            emitConflict(id, current.state(), current.revision());
            throw new TaskRuleException("RTS-CORE-004", "rts.core.task.revision-conflict",
                    Map.of("expected", Long.toString(expectedRevision),
                            "actual", Long.toString(current.revision())), id,
                    current.revision());
        }
        if (TaskStateMachine.isIdempotentNoop(current.state(), action)) {
            return new TaskOutcome(true, id, action, current.state(), current.revision(), null);
        }
        TaskState target = TaskStateMachine.onUserAction(id, current.state(), action,
                current.revision());
        long tick = ticker.tick();
        Map<TaskId, TaskRecord> tasks = new LinkedHashMap<>(snapshot);
        Map<TaskId, TaskGroupRecord> groups = new LinkedHashMap<>(document.groupsByParent());
        TaskRecord updated;
        if (action == TaskAction.CANCEL) {
            updated = cancelled(current, tick);
            tasks.put(id, updated);
            cancelDescendants(id, tasks, groups, tick);
            markParentWake(tasks, current.spec().parent(), tick);
        } else {
            TaskFailure failure = current.failure();
            if (action == TaskAction.ACKNOWLEDGE) {
                failure = null;
            }
            updated = copy(current, target, current.progress(), current.revision() + 1L,
                    failure, current.activeInstruction(), null, 0L, false,
                    current.stateSinceTick(), current.lastProgressTick(), tick);
            if (!current.state().isTerminal() && target != current.state()) {
                updated = copy(current, target, current.progress(), current.revision() + 1L,
                        failure, current.activeInstruction(), null, 0L, false, tick,
                        current.lastProgressTick(), tick);
            }
            tasks.put(id, updated);
        }
        TaskDocument next = new TaskDocument(TaskDocument.DATA_VERSION,
                new ArrayList<>(tasks.values()), new ArrayList<>(groups.values()));
        persist(next, id, current.state(), current.revision());
        return new TaskOutcome(true, id, action, target, updated.revision(), null);
    }

    public TaskOutcome reorder(TaskId parentOrNull, List<TaskId> ordered,
            long expectedRevision) {
        requireMain();
        Objects.requireNonNull(ordered, "ordered");
        Map<TaskId, TaskRecord> snapshot = document.byId();
        requireWritable(parentOrNull,
                parentOrNull == null || !snapshot.containsKey(parentOrNull) ? TaskState.DRAFT
                        : snapshot.get(parentOrNull).state(),
                expectedRevision >= 0L ? expectedRevision : 0L);
        Map<TaskId, TaskRecord> tasks = new LinkedHashMap<>(snapshot);
        Map<TaskId, TaskGroupRecord> groups = new LinkedHashMap<>(document.groupsByParent());
        if (parentOrNull != null && !tasks.containsKey(parentOrNull)) {
            throw new TaskRuleException("RTS-CORE-002", "rts.core.task.not-found",
                    Map.of("taskId", parentOrNull.canonical()), parentOrNull, 0L);
        }
        TaskGroupRecord group = groups.get(parentOrNull);
        if (group == null) {
            throw new TaskRuleException("RTS-CORE-002", "rts.core.task.not-found",
                    Map.of(), parentOrNull, 0L);
        }
        if (expectedRevision != group.revision()) {
            emitConflict(parentOrNull, parentOrNull == null ? TaskState.DRAFT
                    : tasks.get(parentOrNull).state(), group.revision());
            throw new TaskRuleException("RTS-CORE-004", "rts.core.task.revision-conflict",
                    Map.of("expected", Long.toString(expectedRevision),
                            "actual", Long.toString(group.revision())), parentOrNull,
                    group.revision());
        }
        List<TaskId> requested = new ArrayList<>();
        for (TaskId id : ordered) {
            if (id == null) {
                throw new TaskRuleException("RTS-CORE-005", "rts.core.task.parent-child",
                        Map.of("reason", "order-null"), parentOrNull, group.revision());
            }
            requested.add(id);
        }
        if (requested.size() != group.orderedChildren().size()
                || !requested.containsAll(group.orderedChildren())) {
            throw new TaskRuleException("RTS-CORE-005", "rts.core.task.parent-child",
                    Map.of("reason", "order-members"), parentOrNull, group.revision());
        }
        long tick = ticker.tick();
        TaskState state = parentOrNull == null ? TaskState.DRAFT
                : tasks.get(parentOrNull).state();
        if (requested.equals(group.orderedChildren())) {
            return new TaskOutcome(true, parentOrNull, TaskAction.REORDER, state,
                    group.revision(), null);
        }
        long nextGroupRevision = group.revision() + 1L;
        groups.put(parentOrNull, new TaskGroupRecord(parentOrNull, requested,
                nextGroupRevision));
        if (parentOrNull != null) {
            TaskRecord parent = tasks.get(parentOrNull);
            tasks.put(parentOrNull, copy(parent, parent.state(), parent.progress(),
                    parent.revision() + 1L, parent.failure(), parent.activeInstruction(),
                    parent.waitReasonKey(), parent.waitUntilTick(), parent.wakeRequested(),
                    parent.stateSinceTick(), parent.lastProgressTick(), tick));
        }
        TaskDocument next = new TaskDocument(TaskDocument.DATA_VERSION,
                new ArrayList<>(tasks.values()), new ArrayList<>(groups.values()));
        persist(next, parentOrNull, state, group.revision());
        return new TaskOutcome(true, parentOrNull, TaskAction.REORDER, state,
                nextGroupRevision, null);
    }

    public Optional<TaskView> find(TaskId id) {
        requireMain();
        Objects.requireNonNull(id, "id");
        TaskRecord record = document.byId().get(id);
        return record == null ? Optional.empty() : Optional.of(view(record));
    }

    public List<TaskView> list(TaskFilter filter) {
        requireMain();
        Objects.requireNonNull(filter, "filter");
        Map<TaskId, TaskRecord> tasks = document.byId();
        Map<TaskId, TaskGroupRecord> groups = document.groupsByParent();
        List<TaskView> result = new ArrayList<>();
        for (TaskRecord task : document.orderedTasks()) {
            if (!filter.states().isEmpty() && !filter.states().contains(task.state())) {
                continue;
            }
            if (filter.kind() != null && !filter.kind().equals(task.spec().kind())) {
                continue;
            }
            if (filter.parent() != null && !filter.parent().equals(task.spec().parent())) {
                continue;
            }
            if (filter.topLevelOnly() && task.spec().parent() != null) {
                continue;
            }
            TaskGroupRecord group = groups.get(task.id());
            result.add(task.toView(group == null ? List.of() : group.orderedChildren()));
        }
        return List.copyOf(result);
    }

    public TaskGroup rootGroup() {
        requireMain();
        TaskGroupRecord root = document.rootGroupRecord();
        return new TaskGroup(null, root.orderedChildren(), root.revision());
    }

    public TaskGroup group(TaskId parentId) {
        requireMain();
        Objects.requireNonNull(parentId, "parentId");
        TaskGroupRecord group = document.groupsByParent().get(parentId);
        return group == null ? new TaskGroup(parentId, List.of(), 0L)
                : new TaskGroup(parentId, group.orderedChildren(), group.revision());
    }

    // ---------------------------------------------------------------------
    // TaskRuntime internal seam used by P020/P021/P022/P023.

    public void registerDriver(TaskDriver driver) {
        requireMain();
        drivers.register(driver);
    }

    public Optional<TaskDriver> driver(TaskKind kind) {
        requireMain();
        return drivers.find(kind);
    }

    public TaskView enterRunning(TaskId id) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (current.state() != TaskState.READY) {
            throw illegal(id, current, "enter-running");
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, TaskState.RUNNING, current.progress(),
                current.revision() + 1L, current.failure(), current.activeInstruction(),
                null, 0L, false, tick, current.lastProgressTick(), tick);
        return persistOne(current, updated);
    }

    public TaskView enterWaiting(TaskId id, String reasonKey, long wakeAtTick) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (reasonKey == null || reasonKey.trim().isEmpty() || wakeAtTick < 0L) {
            throw new TaskRuleException("RTS-CORE-001", "rts.core.task.invalid-spec",
                    Map.of("reason", "wait"), id, current.revision());
        }
        if (current.state() != TaskState.RUNNING) {
            throw illegal(id, current, "enter-waiting");
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, TaskState.WAITING, current.progress(),
                current.revision() + 1L, current.failure(), current.activeInstruction(),
                reasonKey, wakeAtTick, false, tick, current.lastProgressTick(), tick);
        return persistOne(current, updated);
    }

    public TaskView wake(TaskId id) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (current.state() != TaskState.WAITING) {
            throw illegal(id, current, "wake");
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, TaskState.RUNNING, current.progress(),
                current.revision() + 1L, current.failure(), current.activeInstruction(),
                null, 0L, false, tick, current.lastProgressTick(), tick);
        return persistOne(current, updated);
    }

    public TaskView reportProgress(TaskId id, TaskProgress progress) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (progress == null) {
            throw internalArgument(id, "progress");
        }
        if (current.state().isTerminal()) {
            throw illegal(id, current, "progress-terminal");
        }
        if (current.progress().equals(progress)) {
            return view(current);
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, current.state(), progress,
                current.revision() + 1L, current.failure(), current.activeInstruction(),
                current.waitReasonKey(), current.waitUntilTick(), current.wakeRequested(),
                current.stateSinceTick(), tick, tick);
        return persistOne(current, updated);
    }

    public TaskView setActiveInstruction(TaskId id, InstructionId instructionId) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (instructionId == null || current.state() != TaskState.RUNNING
                || current.activeInstruction() != null) {
            throw new TaskRuleException("RTS-CORE-006", "rts.core.task.instruction-pending",
                    Map.of("taskId", id.canonical()), id, current.revision());
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, current.state(), current.progress(),
                current.revision() + 1L, current.failure(), instructionId,
                current.waitReasonKey(), current.waitUntilTick(), current.wakeRequested(),
                current.stateSinceTick(), current.lastProgressTick(), tick);
        return persistOne(current, updated);
    }

    public TaskView clearActiveInstruction(TaskId id, InstructionId instructionId) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (instructionId == null || current.state().isTerminal()
                || current.activeInstruction() == null
                || !current.activeInstruction().equals(instructionId)) {
            throw new TaskRuleException("RTS-CORE-007", "rts.core.task.stale-instruction",
                    Map.of("taskId", id.canonical()), id, current.revision());
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, current.state(), current.progress(),
                current.revision() + 1L, current.failure(), null,
                current.waitReasonKey(), current.waitUntilTick(), current.wakeRequested(),
                current.stateSinceTick(), current.lastProgressTick(), tick);
        return persistOne(current, updated);
    }

    public TaskView completeTask(TaskId id) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (current.state() != TaskState.RUNNING && current.state() != TaskState.WAITING) {
            throw illegal(id, current, "complete");
        }
        if (current.activeInstruction() != null) {
            throw instructionPending(id, current, "complete");
        }
        Map<TaskId, TaskRecord> tasks = new LinkedHashMap<>(document.byId());
        Map<TaskId, TaskGroupRecord> groups = new LinkedHashMap<>(document.groupsByParent());
        if (hasNonTerminalChild(id, tasks, groups)) {
            throw new TaskRuleException("RTS-CORE-005", "rts.core.task.parent-child",
                    Map.of("reason", "non-terminal-children"), id, current.revision());
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, TaskState.COMPLETED, current.progress(),
                current.revision() + 1L, null, null, null, 0L, false, tick,
                current.lastProgressTick(), tick);
        tasks.put(id, updated);
        markParentWake(tasks, current.spec().parent(), tick);
        return persistMany(current, updated, tasks, groups, current.spec().parent());
    }

    public TaskView failTask(TaskId id, TaskFailure failure) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (failure == null) {
            throw internalArgument(id, "failure");
        }
        if (current.state() != TaskState.RUNNING && current.state() != TaskState.WAITING) {
            throw illegal(id, current, "fail");
        }
        if (current.activeInstruction() != null) {
            throw instructionPending(id, current, "fail");
        }
        Map<TaskId, TaskRecord> tasks = new LinkedHashMap<>(document.byId());
        Map<TaskId, TaskGroupRecord> groups = new LinkedHashMap<>(document.groupsByParent());
        long tick = ticker.tick();
        TaskRecord updated = copy(current, TaskState.FAILED, current.progress(),
                current.revision() + 1L, failure, null, null, 0L, false, tick,
                current.lastProgressTick(), tick);
        tasks.put(id, updated);
        cancelDescendants(id, tasks, groups, tick);
        markParentWake(tasks, current.spec().parent(), tick);
        return persistMany(current, updated, tasks, groups, current.spec().parent());
    }

    public TaskView needsAttention(TaskId id, TaskFailure failure) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (failure == null) {
            throw internalArgument(id, "failure");
        }
        if (current.state() != TaskState.RUNNING && current.state() != TaskState.WAITING
                && current.state() != TaskState.PAUSED) {
            throw illegal(id, current, "needs-attention");
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, TaskState.NEEDS_ATTENTION, current.progress(),
                current.revision() + 1L, failure, current.activeInstruction(), null, 0L, false,
                tick, current.lastProgressTick(), tick);
        return persistOne(current, updated);
    }

    public TaskView finishRecovery(TaskId id, boolean needsAttention, TaskFailure failure) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (current.state() != TaskState.RECOVERING) {
            throw illegal(id, current, "finish-recovery");
        }
        if (current.activeInstruction() != null) {
            throw instructionPending(id, current, "finish-recovery");
        }
        TaskFailure effectiveFailure = failure != null ? failure : current.failure();
        if (needsAttention && effectiveFailure == null) {
            throw new TaskRuleException("RTS-CORE-001", "rts.core.task.invalid-spec",
                    Map.of("reason", "recovery-failure"), id, current.revision());
        }
        long tick = ticker.tick();
        TaskState target = needsAttention ? TaskState.NEEDS_ATTENTION : TaskState.PAUSED;
        TaskFailure stored = needsAttention ? effectiveFailure : null;
        TaskRecord updated = copy(current, target, current.progress(),
                current.revision() + 1L, stored, null, null, 0L, false, tick,
                current.lastProgressTick(), tick);
        return persistOne(current, updated);
    }

    public TaskView failRecovery(TaskId id, TaskFailure failure) {
        requireMain();
        requireInternalId(id);
        TaskRecord current = writableTask(id);
        if (failure == null) {
            throw internalArgument(id, "failure");
        }
        if (current.state() != TaskState.RECOVERING) {
            throw illegal(id, current, "fail-recovery");
        }
        if (current.activeInstruction() != null) {
            throw instructionPending(id, current, "fail-recovery");
        }
        Map<TaskId, TaskRecord> tasks = new LinkedHashMap<>(document.byId());
        Map<TaskId, TaskGroupRecord> groups = new LinkedHashMap<>(document.groupsByParent());
        long tick = ticker.tick();
        TaskRecord updated = copy(current, TaskState.FAILED, current.progress(),
                current.revision() + 1L, failure, null, null, 0L, false, tick,
                current.lastProgressTick(), tick);
        tasks.put(id, updated);
        cancelDescendants(id, tasks, groups, tick);
        markParentWake(tasks, current.spec().parent(), tick);
        return persistMany(current, updated, tasks, groups, current.spec().parent());
    }

    public TaskFacts facts(TaskId id) {
        requireMain();
        requireInternalId(id);
        TaskRecord record = document.byId().get(id);
        if (record == null) {
            throw new TaskRuleException("RTS-CORE-002", "rts.core.task.not-found",
                    Map.of("taskId", id.canonical()), id, 0L);
        }
        return record.facts();
    }

    public TaskStoreStatus storeStatus() {
        requireMain();
        return status;
    }

    // ---------------------------------------------------------------------
    // Scheduler seam primitives (P021 adapter). These are additive to the P018 API;
    // they do not import scheduler-package types and preserve every existing rule.

    /**
     * Binds a TaskContext to one task and one tick. requestInstruction delegates only
     * while that tick is the current Ticker tick, the task is RUNNING with no active
     * instruction and the Instruction belongs to the same task. Other context methods
     * delegate to the existing TaskRuntime operations and persistence rules.
     */
    public TaskContext bindContext(TaskId id, long tick, TaskInstructionAdmission admission) {
        requireMain();
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(admission, "admission");
        if (tick < 0L) {
            throw new IllegalArgumentException("tick must be >= 0");
        }
        if (!document.byId().containsKey(id)) {
            throw new IllegalArgumentException("unknown task");
        }
        return new RuntimeTaskContext(id, tick, admission);
    }

    /**
     * Read-only WAITING projection. Empty for missing tasks or any non-WAITING state.
     * wakeAtTick=0 means no timer; woken mirrors wakeRequested and is cleared when the
     * task leaves WAITING (including a successful markWaitingWoken/wake/cancel/pause).
     */
    public Optional<TaskWaitInfo> waitInfo(TaskId id) {
        requireMain();
        if (id == null) {
            return Optional.empty();
        }
        TaskRecord record = document.byId().get(id);
        if (record == null || record.state() != TaskState.WAITING) {
            return Optional.empty();
        }
        TaskFacts facts = record.facts();
        return Optional.of(new TaskWaitInfo(facts.waitUntilTick(), facts.waitReasonKey(),
                facts.wakeRequested()));
    }

    /** READY→RUNNING with exact revision CAS; false means no state/event/storage change. */
    public boolean markRunning(TaskId id, long expectedRevision) {
        requireMain();
        if (id == null) {
            return false;
        }
        TaskRecord current = document.byId().get(id);
        if (current == null || current.revision() != expectedRevision
                || current.state() != TaskState.READY) {
            return false;
        }
        if (status.blocked()) {
            return false;
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, TaskState.RUNNING, current.progress(),
                current.revision() + 1L, current.failure(), current.activeInstruction(),
                null, 0L, false, tick, current.lastProgressTick(), tick);
        return persistCas(current, updated);
    }

    /** WAITING→RUNNING with exact revision CAS; clears wait reason/timer/woken flag. */
    public boolean markWaitingWoken(TaskId id, long expectedRevision) {
        requireMain();
        if (id == null) {
            return false;
        }
        TaskRecord current = document.byId().get(id);
        if (current == null || current.revision() != expectedRevision
                || current.state() != TaskState.WAITING) {
            return false;
        }
        if (status.blocked()) {
            return false;
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, TaskState.RUNNING, current.progress(),
                current.revision() + 1L, current.failure(), current.activeInstruction(),
                null, 0L, false, tick, current.lastProgressTick(), tick);
        return persistCas(current, updated);
    }

    /**
     * READY/RUNNING/WAITING/RECOVERING→PAUSED with exact revision CAS. PAUSED at the
     * same revision is an idempotent true no-op (no write, no revision change). PAUSED
     * clears any stored failure, preserves progress and clears wait fields. A live
     * activeInstruction is retained for READY/RUNNING/WAITING→PAUSED; when landing from
     * RECOVERING it is cleared because recovery already reconciled P020 and the old
     * record is stale (matching finishRecovery's clean activeInstruction end state).
     * RECOVERING is accepted because P022 R7 lands recovered tasks via this primitive.
     * Does not call driver callbacks and does not wake parents; P021/P022 own callback policy.
     */
    public boolean markPaused(TaskId id, long expectedRevision) {
        requireMain();
        if (id == null) {
            return false;
        }
        TaskRecord current = document.byId().get(id);
        if (current == null || current.revision() != expectedRevision) {
            return false;
        }
        if (current.state() == TaskState.PAUSED) {
            return true;
        }
        if (current.state() != TaskState.READY && current.state() != TaskState.RUNNING
                && current.state() != TaskState.WAITING
                && current.state() != TaskState.RECOVERING) {
            return false;
        }
        if (status.blocked()) {
            return false;
        }
        long tick = ticker.tick();
        InstructionId landedActive = current.state() == TaskState.RECOVERING
                ? null : current.activeInstruction();
        TaskRecord updated = copy(current, TaskState.PAUSED, current.progress(),
                current.revision() + 1L, null, landedActive,
                null, 0L, false, tick, current.lastProgressTick(), tick);
        return persistCas(current, updated);
    }

    /**
     * RUNNING/WAITING/PAUSED/RECOVERING→NEEDS_ATTENTION with exact revision CAS and
     * non-null failure. Retains a live activeInstruction (P020 clears it later) for
     * RUNNING/WAITING/PAUSED, clears a stale activeInstruction when landing from
     * RECOVERING, clears wait fields and persists once. RECOVERING is accepted because
     * P022 R7 uses this primitive.
     */
    public boolean markNeedsAttention(TaskId id, long expectedRevision, TaskFailure failure) {
        requireMain();
        if (id == null || failure == null) {
            return false;
        }
        TaskRecord current = document.byId().get(id);
        if (current == null || current.revision() != expectedRevision
                || (current.state() != TaskState.RUNNING && current.state() != TaskState.WAITING
                        && current.state() != TaskState.PAUSED
                        && current.state() != TaskState.RECOVERING)) {
            return false;
        }
        if (status.blocked()) {
            return false;
        }
        long tick = ticker.tick();
        InstructionId landedActive = current.state() == TaskState.RECOVERING
                ? null : current.activeInstruction();
        TaskRecord updated = copy(current, TaskState.NEEDS_ATTENTION, current.progress(),
                current.revision() + 1L, failure, landedActive, null, 0L, false,
                tick, current.lastProgressTick(), tick);
        return persistCas(current, updated);
    }

    /**
     * Any non-terminal, non-RECOVERING state→RECOVERING with exact revision CAS.
     * RECOVERING at the same revision is an idempotent true no-op. Preserves progress,
     * activeInstruction and stored failure, clears wait fields; no driver callback occurs
     * here (deliverRecover is separate).
     */
    public boolean markRecovering(TaskId id, long expectedRevision) {
        requireMain();
        if (id == null) {
            return false;
        }
        TaskRecord current = document.byId().get(id);
        if (current == null || current.revision() != expectedRevision) {
            return false;
        }
        if (current.state() == TaskState.RECOVERING) {
            return true;
        }
        if (current.state().isTerminal()) {
            return false;
        }
        if (status.blocked()) {
            return false;
        }
        long tick = ticker.tick();
        TaskRecord updated = copy(current, TaskState.RECOVERING, current.progress(),
                current.revision() + 1L, current.failure(), current.activeInstruction(),
                null, 0L, false, tick, current.lastProgressTick(), tick);
        return persistCas(current, updated);
    }

    /**
     * Delivers RecoveryReport once to the registered driver of an existing task in
     * RECOVERING, PAUSED or NEEDS_ATTENTION. The bound context is read-only for
     * instruction admission (requestInstruction always false). Missing task/other state
     * is a no-op. Missing driver throws IllegalStateException; driver RuntimeException is
     * propagated unchanged so P022 can isolate it and call markNeedsAttention. This method
     * itself never changes task state, revision, checksum or storage.
     */
    public void deliverRecover(TaskId id, RecoveryReport report) {
        requireMain();
        Objects.requireNonNull(report, "report");
        if (id == null) {
            return;
        }
        TaskRecord current = document.byId().get(id);
        if (current == null) {
            return;
        }
        TaskState state = current.state();
        if (state != TaskState.RECOVERING && state != TaskState.PAUSED
                && state != TaskState.NEEDS_ATTENTION) {
            return;
        }
        TaskDriver driver = drivers.find(current.spec().kind())
                .orElseThrow(() -> new IllegalStateException("no driver registered for task kind"));
        TaskContext context = new RuntimeTaskContext(id, ticker.tick(),
                (taskId, taskRevision, instruction, tick) -> false);
        driver.onRecover(context, report);
    }

    // ---------------------------------------------------------------------
    // LedgerTaskLookup (P017). Missing task state is represented by null for claim cleanup rejection.

    @Override
    public boolean exists(TaskId taskId) {
        requireMain();
        Objects.requireNonNull(taskId, "taskId");
        return document.byId().containsKey(taskId);
    }

    @Override
    public Optional<ScopeId> scopeOf(TaskId taskId) {
        requireMain();
        Objects.requireNonNull(taskId, "taskId");
        return document.byId().containsKey(taskId) ? Optional.of(scope) : Optional.empty();
    }

    @Override
    public boolean isDirectParentChild(TaskId parent, TaskId child) {
        requireMain();
        Objects.requireNonNull(parent, "parent");
        Objects.requireNonNull(child, "child");
        TaskRecord record = document.byId().get(child);
        return record != null && parent.equals(record.spec().parent())
                && document.byId().containsKey(parent);
    }

    @Override
    public TaskState state(TaskId taskId) {
        requireMain();
        Objects.requireNonNull(taskId, "taskId");
        TaskRecord record = document.byId().get(taskId);
        return record == null ? null : record.state();
    }

    // ---------------------------------------------------------------------

    TaskState stateOrDraft(TaskId id) {
        if (id == null) {
            return TaskState.DRAFT;
        }
        TaskRecord record = document.byId().get(id);
        return record == null ? TaskState.DRAFT : record.state();
    }

    private TaskRecord writableTask(TaskId id) {
        Map<TaskId, TaskRecord> tasks = document.byId();
        TaskRecord current = tasks.get(id);
        if (status.blocked()) {
            throw new TaskRuleException("RTS-CORE-016", "rts.core.task.store-blocked",
                    Map.of(), id, current == null ? 0L : current.revision());
        }
        if (current == null) {
            throw new TaskRuleException("RTS-CORE-002", "rts.core.task.not-found",
                    Map.of("taskId", id.canonical()), id, 0L);
        }
        return current;
    }

    private void requireInternalId(TaskId id) {
        if (id == null) {
            throw internalArgument(null, "id");
        }
    }

    private TaskRuleException internalArgument(TaskId id, String reason) {
        long revision = 0L;
        if (id != null) {
            TaskRecord record = document.byId().get(id);
            if (record != null) {
                revision = record.revision();
            }
        }
        return new TaskRuleException("RTS-CORE-001", "rts.core.task.invalid-spec",
                Map.of("reason", reason), id, revision);
    }

    private static TaskRuleException illegal(TaskId id, TaskRecord current, String action) {
        return new TaskRuleException("RTS-CORE-003", "rts.core.task.illegal-transition",
                Map.of("action", action), id, current.revision());
    }

    private static TaskRuleException instructionPending(TaskId id, TaskRecord current,
            String action) {
        return new TaskRuleException("RTS-CORE-008", "rts.core.task.instruction-pending",
                Map.of("action", action, "taskId", id.canonical()), id, current.revision());
    }

    private static TaskRecord copy(TaskRecord r, TaskState state, TaskProgress progress,
            long revision, TaskFailure failure, InstructionId activeInstruction,
            String waitReasonKey, long waitUntilTick, boolean wakeRequested,
            long stateSinceTick, long lastProgressTick, long updatedAtTick) {
        return new TaskRecord(r.id(), r.spec(), state, progress, revision, failure,
                activeInstruction, waitReasonKey, waitUntilTick, wakeRequested, r.createdAtTick(),
                stateSinceTick, lastProgressTick, updatedAtTick);
    }

    private static TaskRecord cancelled(TaskRecord current, long tick) {
        return copy(current, TaskState.CANCELLED, current.progress(),
                current.revision() + 1L, null, current.activeInstruction(), null, 0L, false,
                tick, current.lastProgressTick(), tick);
    }

    private static void cancelDescendants(TaskId parent, Map<TaskId, TaskRecord> tasks,
            Map<TaskId, TaskGroupRecord> groups, long tick) {
        TaskGroupRecord group = groups.get(parent);
        if (group == null) {
            return;
        }
        for (TaskId childId : group.orderedChildren()) {
            TaskRecord child = tasks.get(childId);
            if (child == null || child.state().isTerminal()) {
                continue;
            }
            tasks.put(childId, cancelled(child, tick));
            cancelDescendants(childId, tasks, groups, tick);
        }
    }

    private static boolean hasNonTerminalChild(TaskId parent, Map<TaskId, TaskRecord> tasks,
            Map<TaskId, TaskGroupRecord> groups) {
        TaskGroupRecord group = groups.get(parent);
        if (group == null) {
            return false;
        }
        for (TaskId child : group.orderedChildren()) {
            TaskRecord record = tasks.get(child);
            if (record != null && !record.state().isTerminal()) {
                return true;
            }
        }
        return false;
    }

    private static void markParentWake(Map<TaskId, TaskRecord> tasks, TaskId parentId,
            long tick) {
        if (parentId == null) {
            return;
        }
        TaskRecord parent = tasks.get(parentId);
        if (parent != null && parent.state() == TaskState.WAITING && !parent.wakeRequested()) {
            tasks.put(parentId, copy(parent, parent.state(), parent.progress(),
                    parent.revision(), parent.failure(), parent.activeInstruction(),
                    parent.waitReasonKey(), parent.waitUntilTick(), true, parent.stateSinceTick(),
                    parent.lastProgressTick(), tick));
        }
    }

    private TaskDocument nextDocument(Map<TaskId, TaskRecord> tasks,
            Map<TaskId, TaskGroupRecord> groups) {
        return new TaskDocument(TaskDocument.DATA_VERSION, new ArrayList<>(tasks.values()),
                new ArrayList<>(groups.values()));
    }

    private TaskView persistOne(TaskRecord before, TaskRecord after) {
        Map<TaskId, TaskRecord> tasks = new LinkedHashMap<>(document.byId());
        Map<TaskId, TaskGroupRecord> groups = new LinkedHashMap<>(document.groupsByParent());
        tasks.put(after.id(), after);
        TaskDocument next = nextDocument(tasks, groups);
        persist(next, before.id(), before.state(), before.revision());
        return after.toView(groups.get(after.id()) == null ? List.of()
                : groups.get(after.id()).orderedChildren());
    }

    private TaskView persistMany(TaskRecord before, TaskRecord after,
            Map<TaskId, TaskRecord> tasks, Map<TaskId, TaskGroupRecord> groups,
            TaskId wakeParent) {
        TaskDocument next = nextDocument(tasks, groups);
        persist(next, before.id(), before.state(), before.revision());
        return after.toView(groups.get(after.id()).orderedChildren());
    }

    private boolean persistCas(TaskRecord before, TaskRecord after) {
        try {
            persistOne(before, after);
            return true;
        } catch (TaskRuleException persistenceFailure) {
            return false;
        }
    }

    private final class RuntimeTaskContext implements TaskContext {
        private final TaskId taskId;
        private final long boundTick;
        private final TaskInstructionAdmission admission;

        private RuntimeTaskContext(TaskId taskId, long boundTick,
                TaskInstructionAdmission admission) {
            this.taskId = taskId;
            this.boundTick = boundTick;
            this.admission = admission;
        }

        @Override
        public TaskId taskId() {
            return taskId;
        }

        @Override
        public TaskSpec spec() {
            TaskRecord record = document.byId().get(taskId);
            if (record == null) {
                throw new IllegalStateException("bound task no longer exists");
            }
            return record.spec();
        }

        @Override
        public TaskView view() {
            TaskRecord record = document.byId().get(taskId);
            if (record == null) {
                throw new IllegalStateException("bound task no longer exists");
            }
            return TaskRuntime.this.view(record);
        }

        @Override
        public long tick() {
            return boundTick;
        }

        @Override
        public RtsServices services() {
            return services;
        }

        @Override
        public InstructionId newInstructionId() {
            return InstructionId.of(UUID.randomUUID());
        }

        @Override
        public boolean requestInstruction(Instruction instruction) {
            if (instruction == null || status.blocked() || boundTick != ticker.tick()) {
                return false;
            }
            TaskRecord current = document.byId().get(taskId);
            if (current == null || current.state() != TaskState.RUNNING
                    || current.activeInstruction() != null
                    || !instruction.taskId().equals(taskId)) {
                return false;
            }
            return admission.request(taskId, current.revision(), instruction, boundTick);
        }

        @Override
        public void reportProgress(TaskProgress progress) {
            TaskRuntime.this.reportProgress(taskId, progress);
        }

        @Override
        public void await(String reasonKey, long wakeAtTick) {
            TaskRuntime.this.enterWaiting(taskId, reasonKey, wakeAtTick);
        }

        @Override
        public void wake() {
            TaskRuntime.this.wake(taskId);
        }

        @Override
        public void complete() {
            TaskRuntime.this.completeTask(taskId);
        }

        @Override
        public void fail(TaskFailure failure) {
            TaskRuntime.this.failTask(taskId, failure);
        }
    }

    private TaskView view(TaskRecord record) {
        TaskGroupRecord group = document.groupsByParent().get(record.id());
        return record.toView(group == null ? List.of() : group.orderedChildren());
    }
}
