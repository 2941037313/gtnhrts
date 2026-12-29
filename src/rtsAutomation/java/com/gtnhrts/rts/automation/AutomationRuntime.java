package com.gtnhrts.rts.automation;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.module.RtsContext;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.autocore.storage.registry.CatalogPolicy;
import com.gtnhrts.rts.autocore.storage.registry.StorageCatalog;
import com.gtnhrts.rts.automation.storage.registry.StorageDiscoveryService;
import com.gtnhrts.rts.automation.step1.Step1Runtime;
import com.gtnhrts.rts.automation.step1.order.OrderQueueResult;
import com.gtnhrts.rts.automation.world.WorldRevisionTracker;
import com.gtnhrts.rts.core.action.AbortCause;
import com.gtnhrts.rts.core.action.InstructionExecutor;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.action.JournalIntentLog;
import com.gtnhrts.rts.core.command.CommandCodes;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.TickListener;
import com.gtnhrts.rts.core.runtime.Ticker;
import com.gtnhrts.rts.core.sched.SchedulerConfig;
import com.gtnhrts.rts.core.sched.SchedulerSnapshot;
import com.gtnhrts.rts.core.sched.TaskRuntimeScheduleAdapter;
import com.gtnhrts.rts.core.sched.TaskScheduler;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.Journal;
import com.gtnhrts.rts.core.task.model.TaskIdSource;
import com.gtnhrts.rts.core.task.store.DataStoreTaskStore;
import com.gtnhrts.rts.core.task.store.TaskKindRegistry;
import com.gtnhrts.rts.core.task.store.TaskServiceImpl;
import com.gtnhrts.rts.core.view.ViewKey;
import com.gtnhrts.rts.core.view.ViewStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Stable main-thread facade. Never expose a player-bound writer across a world switch. */
public final class AutomationRuntime implements TaskService, TickListener {
    public static final ViewKey VIEW = new ViewKey("automation", "runtime");
    public record State(boolean active, List<TaskView> tasks, Optional<WorldSnapshot> survey) {
        public State { tasks = List.copyOf(tasks); }
    }
    private final RtsContext ctx;
    private final ControlStateMachine control;
    private final TaskKindRegistry drivers;
    private final WorldRevisionTracker revisions;
    private final Ticker ticker;
    private final ViewStore views;
    private ScopeId scope;
    private TaskServiceImpl tasks;
    private InstructionExecutor executor;
    private TaskScheduler scheduler;
    private WorldSnapshot latest;
    private StorageCatalog catalog;
    private State published;
    private long viewRevision;
    boolean enabled;
    private Step1Runtime step1;

    AutomationRuntime(RtsContext ctx, ControlStateMachine control, TaskKindRegistry drivers,
            WorldRevisionTracker revisions) {
        this.ctx = ctx;
        this.control = control;
        this.drivers = drivers;
        this.revisions = revisions;
        ticker = ctx.services().require(Ticker.class);
        views = ctx.services().require(ViewStore.class);
    }

    /** W7 attaches the first-step composition after constructing it in AutomationModule.onLoad. */
    void attachStep1(Step1Runtime next) {
        this.step1 = next;
    }

    public void activate(ScopeId playerScope, long worldRevision) {
        if (!enabled) return;
        if (playerScope.kind() != ScopeKind.PLAYER || worldRevision < 0) throw new IllegalArgumentException("player scope");
        if (playerScope.equals(scope) && control.worldRevision() == worldRevision) return;
        deactivate();
        var services = ctx.services();
        var bound = services.require(RtsServices.class);
        var store = new DataStoreTaskStore(services.require(DataStore.class), playerScope);
        var next = new TaskServiceImpl(playerScope, store, ticker, services.require(MainThread.class),
                java.time.Clock.systemUTC(), ctx.diagnostics(), TaskIdSource.random(), drivers, bound);
        var actions = new InstructionExecutor(services.require(InstructionHandlerRegistry.class),
                new JournalIntentLog(services.require(Journal.class), playerScope), bound, ctx.diagnostics());
        control.onWorldRevision(worldRevision, ticker.tick());
        scheduler = new TaskScheduler(SchedulerConfig.standard(), services.require(Clock.class),
                new TaskRuntimeScheduleAdapter(next), control, actions, () -> enabled && tasks == next, ctx.diagnostics());
        tasks = next;
        executor = actions;
        scope = playerScope;
        try {
            if (step1 != null) step1.activate(playerScope, worldRevision);
        } catch (RuntimeException | LinkageError failed) {
            // A step1 session failure must not break the existing read-only R2 runtime.
        }
        publish();
    }

    public void deactivate() {
        if (scope == null) return;
        scope = null;
        tasks = null;
        scheduler = null;
        latest = null;
        catalog = null;
        try {
            if (step1 != null) step1.deactivate();
        } catch (RuntimeException | LinkageError ignored) {
            // Deactivation must still release control below.
        }
        executor.requestCancel(AbortCause.EMERGENCY_STOP);
        executor = null;
        if (control.currentLease() != null) control.releaseAuto(control.currentLease(), ticker.tick());
        revisions.invalidate("world-exit", ticker.tick());
        publish();
    }

    public Optional<SchedulerSnapshot> snapshot() {
        return Optional.ofNullable(scheduler).map(TaskScheduler::snapshot);
    }

    @Override public String name() { return "automation.scheduler"; }
    @Override public void onTick(long tick) {
        if (!enabled || scheduler == null) return;
        try {
            if (step1 != null) step1.beforeSchedulerTick(tick);
        } catch (RuntimeException | LinkageError ignored) {
            // World/order refresh failures are isolated from the existing scheduler.
        }
        scheduler.tick(tick, control.worldRevision());
        try {
            // Settle only when no instruction is in flight: an in-flight cancel/fetch may still
            // change the loaded/uncertain amounts until the executor reaches a terminal result.
            if (step1 != null && !executor.isBusy()) step1.afterSchedulerTick(tick);
        } catch (RuntimeException | LinkageError ignored) {
            // Reservation settlement is retried on the next tick.
        }
        publish();
    }

    public Optional<StorageCatalog> catalog() { return Optional.ofNullable(catalog); }

    void observed(ViewScope area, WorldSnapshot snapshot) {
        latest = snapshot;
        catalog = null;
        catalog = ctx.services().require(StorageDiscoveryService.class)
                .discover(area, CatalogPolicy.standard(), ticker.tick()).catalog();
    }

    private void publish() {
        State state = new State(scope != null, list(TaskFilter.all()), Optional.ofNullable(latest));
        if (!state.equals(published)) {
            var result = views.publish(State.class, VIEW, ++viewRevision, ticker.tick(), state);
            if (result.code().isEmpty()) published = state;
        }
    }

    CommandResult taskAction(CommandContext context, RtsCommand command) {
        var action = switch (command.name()) {
            case "task.pause" -> TaskAction.PAUSE;
            case "task.resume" -> TaskAction.RESUME;
            case "task.cancel" -> TaskAction.CANCEL;
            default -> throw new IllegalArgumentException("unknown task action");
        };
        if (command.origin() != CommandOrigin.PLAYER_UI || !enabled || tasks == null
                || context.attributes().containsKey("dryRun") || command.args().size() != 1
                || !command.args().containsKey("taskId") || (action == TaskAction.CANCEL
                && context.attributes().getOrDefault("confirmToken", "").isBlank())) {
            return new CommandResult(command.id(), false, CommandCodes.RTS_CORE_013,
                    CommandCodes.MSG_INVALID_ARGS, Map.of(), 0L);
        }
        TaskId id;
        try { id = TaskId.parse(command.args().get("taskId")); }
        catch (IllegalArgumentException invalid) {
            return new CommandResult(command.id(), false, CommandCodes.RTS_CORE_013,
                    CommandCodes.MSG_INVALID_ARGS, Map.of(), 0L);
        }
        var view = find(id);
        if (view.isEmpty()) return new CommandResult(command.id(), false, CommandCodes.RTS_CMD_002,
                CommandCodes.MSG_NOT_READY, Map.of(), 0L);
        if (step1 != null && step1.isOrderTask(id)) {
            OrderQueueResult result = step1.orderAction(action, id, ticker.tick());
            if (result.accepted()) {
                Map<String, String> data = new LinkedHashMap<>();
                data.put("taskId", result.taskId());
                data.put("state", result.state().name());
                data.put("resumePending", Boolean.toString(result.resumePending()));
                data.put("deferred", Boolean.toString(result.deferred()));
                return new CommandResult(command.id(), true, "", result.messageKey(), data,
                        result.revision());
            }
            return new CommandResult(command.id(), false, result.code(), result.messageKey(), Map.of(),
                    result.revision());
        }
        var result = apply(id, action, view.get().revision());
        return new CommandResult(command.id(), result.accepted(), result.accepted() ? "" : result.failure().code(),
                result.accepted() ? CommandCodes.MSG_OK : CommandCodes.MSG_FAILED, Map.of(), result.revision());
    }

    CommandResult survey(CommandContext context, RtsCommand command) {
        if (!command.args().isEmpty()) return new CommandResult(command.id(), false, CommandCodes.RTS_CORE_013,
                CommandCodes.MSG_INVALID_ARGS, Map.of(), 0L);
        if (!enabled || tasks == null || !control.canAutoRun()
                || list(TaskFilter.all()).stream().anyMatch(task -> task.state() == TaskState.RECOVERING)) {
            return new CommandResult(command.id(), false,
                CommandCodes.RTS_CMD_002, CommandCodes.MSG_NOT_READY, Map.of(), 0L);
        }
        TaskOutcome result = create(new TaskSpec(SurveyDriver.KIND, "rts.automation.survey", null, Map.of()));
        if (result.accepted()) result = apply(result.taskId(), TaskAction.START, result.revision());
        if (!result.accepted()) return new CommandResult(command.id(), false, result.failure().code(),
                CommandCodes.MSG_FAILED, Map.of("code", result.failure().code()), 0L);
        return new CommandResult(command.id(), true, "", CommandCodes.MSG_OK,
                Map.of("taskId", result.taskId().canonical()), result.revision());
    }

    private static TaskOutcome unavailable(TaskId id, TaskAction action) {
        return new TaskOutcome(false, id, action, TaskState.DRAFT, 0L,
                new TaskFailure(CommandCodes.RTS_CMD_002, CommandCodes.MSG_NOT_READY, Map.of(), true));
    }

    @Override public TaskOutcome create(TaskSpec spec) {
        return tasks == null ? unavailable(null, TaskAction.CREATE) : tasks.create(spec);
    }
    @Override public TaskOutcome apply(TaskId id, TaskAction action, long revision) {
        return tasks == null ? unavailable(id, action) : tasks.apply(id, action, revision);
    }
    @Override public TaskOutcome reorder(TaskId parent, List<TaskId> children, long revision) {
        return tasks == null ? unavailable(parent, TaskAction.REORDER) : tasks.reorder(parent, children, revision);
    }
    @Override public Optional<TaskView> find(TaskId id) { return tasks == null ? Optional.empty() : tasks.find(id); }
    @Override public List<TaskView> list(TaskFilter filter) { return tasks == null ? List.of() : tasks.list(filter); }
    @Override public TaskGroup rootGroup() { return tasks == null ? new TaskGroup(null, List.of(), 0) : tasks.rootGroup(); }
    @Override public TaskGroup group(TaskId parent) {
        return tasks == null ? new TaskGroup(parent, List.of(), 0) : tasks.group(parent);
    }
}
