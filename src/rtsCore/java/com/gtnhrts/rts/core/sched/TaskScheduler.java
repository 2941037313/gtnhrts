package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.core.action.AbortCause;
import com.gtnhrts.rts.core.action.InFlightView;
import com.gtnhrts.rts.core.action.InstructionExecutor;
import com.gtnhrts.rts.core.action.IntentLogException;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Deterministic single-threaded scheduler over P018/P019/P020 seams. */
public final class TaskScheduler {
    private final SchedulerConfig config;
    private final Clock clock;
    private final TaskSchedulePort port;
    private final ControlStateMachine control;
    private final InstructionExecutor executor;
    private final AutoRunGate autoGate;
    private final DiagnosticSink diagnostics;
    private final SingleInstructionGate gate;
    private long lastTick = -1L;
    private boolean ticking;
    private TaskId turnCursor;
    private TaskId deferredCursor;
    private TaskId lastActiveTaskId;
    private final Set<TaskId> pausedByScheduler = new LinkedHashSet<>();
    private final Set<TaskId> startNotified = new LinkedHashSet<>();
    private final Set<TaskId> startFailed = new LinkedHashSet<>();
    private final Set<TaskId> cancelNotified = new LinkedHashSet<>();
    private final Set<TaskId> resumedPending = new LinkedHashSet<>();
    private final Map<TaskId, TaskState> observedStates = new LinkedHashMap<>();
    private SchedulerSnapshot snapshot = new SchedulerSnapshot(0L, 0L, ControlOwner.PLAYER, null,
            null, false, null, List.of(), List.of());

    public TaskScheduler(SchedulerConfig config, Clock clock, TaskSchedulePort port,
            ControlStateMachine control, InstructionExecutor executor, AutoRunGate autoGate,
            DiagnosticSink diagnostics) {
        this.config = Objects.requireNonNull(config, "config");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.port = Objects.requireNonNull(port, "port");
        this.control = Objects.requireNonNull(control, "control");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.autoGate = Objects.requireNonNull(autoGate, "autoGate");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.gate = new SingleInstructionGate(port, control, executor, autoGate, diagnostics);
        this.snapshot = new SchedulerSnapshot(0L, control.worldRevision(), control.owner(),
                leaseId(), null, executor.isBusy(), executor.inFlight().map(InFlightView::id).orElse(null),
                List.of(), List.of());
        initializeLifecycle();
    }

    public SingleInstructionGate gate() { return gate; }
    public SchedulerSnapshot snapshot() { return snapshot; }

    public SchedulerTickResult tick(long tick, long worldRevision) {
        if (tick < 0L || worldRevision < 0L) throw new IllegalArgumentException("tick/worldRevision must be >= 0");
        if (tick == lastTick) {
            return new SchedulerTickResult(tick, List.of(), List.of(), List.of(), List.of(), false, List.of());
        }
        if (tick < lastTick) throw new IllegalArgumentException("tick must be strictly increasing");
        if (ticking) throw new IllegalStateException("scheduler tick is not reentrant");
        ticking = true;
        try {
            SchedulerTickResult result = runTick(tick, worldRevision);
            lastTick = tick;
            return result;
        } finally {
            ticking = false;
        }
    }

    private SchedulerTickResult runTick(long tick, long worldRevision) {
        gate.beginTick(tick, worldRevision);
        List<String> codes = new ArrayList<>();
        List<TaskId> serviced = new ArrayList<>();
        List<TaskId> deferred = new ArrayList<>();
        List<InstructionResult> delivered = new ArrayList<>();
        Set<TaskId> resultReadyOwners = new LinkedHashSet<>();
        boolean budgetExhausted = false;
        TaskId active = null;
        try {
            control.onWorldRevision(worldRevision, tick);
        } catch (RuntimeException failure) {
            code(codes, SchedCodes.RECOVERY_OR_DRIVER, null, tick);
        }
        List<TaskView> views = port.snapshots();
        observeLifecycle(views, tick, codes);
        ControlOwner owner = control.owner();
        boolean anyRecovering = false;
        for (TaskView v : views) if (v.state() == TaskState.RECOVERING) anyRecovering = true;
        boolean gateOpen = autoGate.allowsAutoRun();
        boolean autoPath = owner == ControlOwner.AUTO && gateOpen && !anyRecovering;

        if (owner == ControlOwner.PLAYER || owner == ControlOwner.WAITING_PLAYER) {
            releaseLease(tick);
            InFlightView inf = executor.inFlight().orElse(null);
            if (inf != null && gate.shouldCancelOnYield(inf.id())) executor.requestCancel(AbortCause.PLAYER_YIELD);
        } else if (owner == ControlOwner.PAUSED) {
            TaskId current = currentTaskForPause();
            if (current != null) {
                TaskView cv = port.find(current).orElse(null);
                if (cv != null && pausableLive(cv.state())
                        && port.markPaused(current, cv.revision())) {
                    pausedByScheduler.add(current);
                    TaskView pausedView = port.find(current).orElse(cv);
                    if (ensureStarted(current, pausedView, tick, codes)) {
                        notifyDriver(pausedView, tick, "pause", null, codes, null);
                    }
                }
            }
            releaseLease(tick);
            if (executor.isBusy()) executor.requestCancel(AbortCause.PAUSE);
        } else if (owner == ControlOwner.STOPPED) {
            releaseLease(tick);
            for (TaskView v : views) {
                if (pausableLive(v.state()) && port.markPaused(v.id(), v.revision())) {
                    pausedByScheduler.add(v.id());
                    TaskView pausedView = port.find(v.id()).orElse(v);
                    if (ensureStarted(v.id(), pausedView, tick, codes)) {
                        notifyDriver(pausedView, tick, "pause", null, codes, null);
                    }
                }
            }
            if (executor.isBusy()) executor.requestCancel(AbortCause.EMERGENCY_STOP);
        } else if (owner == ControlOwner.AUTO && !autoPath) {
            releaseLease(tick);
        }

        InFlightView beforeTick = executor.inFlight().orElse(null);
        if (beforeTick != null) {
            TaskView iv = port.find(beforeTick.taskId()).orElse(null);
            if (iv != null) {
                if (iv.state().isTerminal()) executor.requestCancel(AbortCause.TASK_CANCEL);
                else if (iv.state() == TaskState.PAUSED || iv.state() == TaskState.NEEDS_ATTENTION) {
                    executor.requestCancel(AbortCause.PAUSE);
                }
            }
        }
        if (executor.isBusy()) {
            InFlightView inflight = executor.inFlight().orElse(null);
            try {
                InstructionResult result = executor.tick(tick);
                if (inflight != null && result != null && result.status().isTerminal()) {
                    handleTerminal(inflight.taskId(), inflight.id(), result, tick, codes, delivered,
                            resultReadyOwners);
                }
            } catch (IntentLogException failure) {
                code(codes, failure.code(), inflight == null ? null : inflight.taskId(), tick);
            } catch (RuntimeException failure) {
                code(codes, SchedCodes.RECOVERY_OR_DRIVER, inflight == null ? null : inflight.taskId(), tick);
            }
        }

        if (autoPath) {
            InFlightView still = executor.inFlight().orElse(null);
            if (still != null) {
                active = still.taskId();
                ensureLease(active, tick);
                lastActiveTaskId = active;
            } else {
                views = port.snapshots();
                WakeupSet wakeups = WakeupSet.evaluate(port, views, tick, resultReadyOwners);
                active = selectActive(views, wakeups, tick, codes);
            }
        }
        if (autoPath && active != null) {
            views = port.snapshots();
            TaskView activeView = findView(views, active);
            if (activeView != null && activeView.state() == TaskState.RUNNING) {
                TickBudget budget = new TickBudget(config, clock, tick);
                budget.tryService();
                tickDriver(activeView, tick, codes, serviced, delivered, resultReadyOwners);
                List<TaskId> order = TurnOrder.flatten(port, port.snapshots());
                int start = order.indexOf(active) + 1;
                if (deferredCursor != null) {
                    int dc = order.indexOf(deferredCursor);
                    if (dc >= 0) start = dc;
                }
                for (int offset = 0; offset < order.size(); offset++) {
                    TaskId id = order.get((start + offset) % order.size());
                    if (id.equals(active)) continue;
                    TaskView v = findView(views, id);
                    if (v == null || v.state() != TaskState.RUNNING) continue;
                    if (!budget.tryService()) {
                        deferred.add(id);
                        continue;
                    }
                    tickDriver(v, tick, codes, serviced, delivered, resultReadyOwners);
                }
                budgetExhausted = budget.exhausted();
            }
            drainImmediate(tick, active, codes, delivered, resultReadyOwners);
            if (!deferred.isEmpty()) {
                deferredCursor = deferred.get(0);
                turnCursor = deferred.get(0);
            } else {
                deferredCursor = null;
                if (active != null) {
                    List<TaskId> order = TurnOrder.flatten(port, port.snapshots());
                    int idx = order.indexOf(active);
                    if (idx >= 0 && !order.isEmpty()) turnCursor = order.get((idx + 1) % order.size());
                }
            }
        }

        TaskId activeFinal = active;
        boolean keepLease = autoPath && activeFinal != null && executor.isBusy()
                && executor.inFlight().map(i -> activeFinal.equals(i.taskId())).orElse(false);
        if (!keepLease) releaseLease(tick);
        gate.onTurnEnd();

        List<String> allCodes = new ArrayList<>(gate.codesThisTick());
        allCodes.addAll(codes);
        List<TaskView> finalViews = updateObservedStates();
        List<TaskId> order = TurnOrder.flatten(port, finalViews);
        SchedulerTickResult result = new SchedulerTickResult(tick, serviced, deferred,
                gate.admittedIdsThisTick(), delivered, budgetExhausted, allCodes);
        snapshot = new SchedulerSnapshot(tick, worldRevision, control.owner(), leaseId(), active,
                executor.isBusy(), executor.inFlight().map(InFlightView::id).orElse(null),
                order, allCodes);
        return result;
    }

    private TaskId selectActive(List<TaskView> views, WakeupSet wakeups, long tick, List<String> codes) {
        List<TaskId> order = TurnOrder.flatten(port, views);
        if (order.isEmpty()) return null;
        int start = 0;
        if (turnCursor != null) {
            int idx = order.indexOf(turnCursor);
            if (idx >= 0) start = idx;
        }
        Map<TaskId, TaskView> byId = new LinkedHashMap<>();
        for (TaskView v : views) byId.put(v.id(), v);
        ControlLease old = control.currentLease();
        if (old != null) control.releaseAuto(old, tick);
        for (int offset = 0; offset < order.size(); offset++) {
            TaskId id = order.get((start + offset) % order.size());
            TaskView v = byId.get(id);
            if (v == null) continue;
            TaskState state = v.state();
            boolean waitingReady = state == TaskState.WAITING && wakeups.runnable(id);
            if (state != TaskState.RUNNING && state != TaskState.READY && !waitingReady) continue;
            ControlLease lease = control.currentLease();
            boolean acquired = false;
            if (lease == null || !id.equals(lease.taskId())) {
                lease = control.acquireAuto(id, tick);
                if (lease == null) continue;
                acquired = true;
            }
            if (state == TaskState.READY) {
                if (!port.markRunning(id, v.revision())) {
                    if (acquired) control.releaseAuto(lease, tick);
                    continue;
                }
            } else if (waitingReady) {
                if (!port.markWaitingWoken(id, v.revision())) {
                    if (acquired) control.releaseAuto(lease, tick);
                    continue;
                }
            }
            TaskView afterStart = port.find(id).orElse(null);
            if (afterStart == null || !ensureStarted(id, afterStart, tick, codes)) {
                releaseLease(tick);
                continue;
            }
            afterStart = port.find(id).orElse(null);
            if (afterStart == null || afterStart.state() != TaskState.RUNNING) {
                releaseLease(tick);
                continue;
            }
            if (resumedPending.remove(id) || pausedByScheduler.remove(id)) {
                boolean resumed = notifyDriver(afterStart, tick, "resume", null, codes, null);
                if (!resumed) {
                    releaseLease(tick);
                    continue;
                }
                TaskView afterResume = port.find(id).orElse(null);
                if (afterResume == null || afterResume.state() != TaskState.RUNNING) {
                    releaseLease(tick);
                    continue;
                }
            }
            lastActiveTaskId = id;
            return id;
        }
        return null;
    }

    private void ensureLease(TaskId id, long tick) {
        ControlLease lease = control.currentLease();
        if (lease != null && id.equals(lease.taskId())) return;
        if (lease != null) control.releaseAuto(lease, tick);
        control.acquireAuto(id, tick);
    }

    private void tickDriver(TaskView view, long tick, List<String> codes, List<TaskId> serviced,
            List<InstructionResult> delivered, Set<TaskId> resultReadyOwners) {
        serviced.add(view.id());
        TaskDriver driver = port.driverFor(view.spec().kind());
        if (driver == null) {
            code(codes, SchedCodes.HANDLER_REGISTRATION, view.id(), tick);
            return;
        }
        try {
            TaskContext context = port.bindContext(view.id(), tick, gate);
            driver.onTick(context);
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            code(codes, SchedCodes.RECOVERY_OR_DRIVER, view.id(), tick);
            markAttention(view.id(), newFailure(SchedCodes.RECOVERY_OR_DRIVER), tick);
        }
    }

    private void drainImmediate(long tick, TaskId active, List<String> codes,
            List<InstructionResult> delivered, Set<TaskId> resultReadyOwners) {
        InstructionResult immediate;
        while ((immediate = gate.takeImmediateResult()) != null) {
            TaskId owner = gate.lastAdmitted().orElse(active);
            if (owner == null) continue;
            handleTerminal(owner, immediate.instructionId(), immediate, tick, codes, delivered,
                    resultReadyOwners);
        }
    }

    private void handleTerminal(TaskId owner, InstructionId instructionId, InstructionResult result,
            long tick, List<String> codes, List<InstructionResult> delivered,
            Set<TaskId> resultReadyOwners) {
        TaskView view = port.find(owner).orElse(null);
        if (view == null || view.state().isTerminal()) {
            code(codes, SchedCodes.RESULT_MISMATCH, owner, tick);
            clearActiveSafely(owner, instructionId, tick, codes);
            return;
        }
        if (result.status() == InstructionStatus.UNCERTAIN) {
            code(codes, SchedCodes.UNCERTAIN, owner, tick);
            markAttention(owner, newFailure(SchedCodes.UNCERTAIN), tick);
            view = port.find(owner).orElse(view);
        }
        TaskDriver driver = port.driverFor(view.spec().kind());
        if (driver == null) {
            code(codes, SchedCodes.HANDLER_REGISTRATION, owner, tick);
        } else {
            try {
                TaskContext context = port.bindContext(owner, tick, gate);
                driver.onInstructionResult(context, result);
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath td) throw td;
                code(codes, SchedCodes.RECOVERY_OR_DRIVER, owner, tick);
                markAttention(owner, newFailure(SchedCodes.RECOVERY_OR_DRIVER), tick);
            }
            delivered.add(result);
        }
        clearActiveSafely(owner, instructionId, tick, codes);
        if (result.status().isConfirmed()) resultReadyOwners.add(owner);
    }

    private void markAttention(TaskId id, TaskFailure failure, long tick) {
        for (int attempt = 0; attempt < 2; attempt++) {
            TaskView v = port.find(id).orElse(null);
            if (v == null || v.state().isTerminal()) return;
            if (port.markNeedsAttention(id, v.revision(), failure)) return;
        }
    }

    private void initializeLifecycle() {
        try {
            for (TaskView view : port.snapshots()) {
                observedStates.put(view.id(), view.state());
                if (view.state() == TaskState.PAUSED) pausedByScheduler.add(view.id());
                if (view.state().isTerminal() || view.state() == TaskState.RECOVERING
                        || view.state() == TaskState.NEEDS_ATTENTION) startNotified.add(view.id());
                if (view.state() == TaskState.CANCELLED) cancelNotified.add(view.id());
            }
        } catch (RuntimeException ignored) {
            // Snapshot failure at construction is surfaced by the first tick's normal snapshot read.
        }
    }

    private void observeLifecycle(List<TaskView> views, long tick, List<String> codes) {
        Map<TaskId, TaskView> byId = new LinkedHashMap<>();
        for (TaskView view : views) byId.put(view.id(), view);
        for (TaskId id : TurnOrder.flatten(port, views)) {
            TaskView view = byId.get(id);
            if (view == null) continue;
            TaskState previous = observedStates.put(id, view.state());
            if (view.state() == TaskState.CANCELLED && !cancelNotified.contains(id)) {
                cancelNotified.add(id);
                startNotified.add(id);
                pausedByScheduler.remove(id);
                resumedPending.remove(id);
                notifyDriver(view, tick, "cancel", null, codes, null);
            }
            if (previous == TaskState.PAUSED && (view.state() == TaskState.READY
                    || view.state() == TaskState.RUNNING || view.state() == TaskState.WAITING)) {
                resumedPending.add(id);
            }
            if (view.state() == TaskState.PAUSED) pausedByScheduler.add(id);
            if (view.state().isTerminal() || view.state() == TaskState.RECOVERING
                    || view.state() == TaskState.NEEDS_ATTENTION) startNotified.add(id);
        }
    }

    private List<TaskView> updateObservedStates() {
        List<TaskView> views = port.snapshots();
        for (TaskView view : views) {
            observedStates.put(view.id(), view.state());
            if (view.state() == TaskState.PAUSED) pausedByScheduler.add(view.id());
            if (view.state().isTerminal() || view.state() == TaskState.RECOVERING
                    || view.state() == TaskState.NEEDS_ATTENTION) startNotified.add(view.id());
        }
        return views;
    }

    private boolean ensureStarted(TaskId id, TaskView view, long tick, List<String> codes) {
        if (startFailed.contains(id)) return false;
        if (startNotified.contains(id)) return true;
        startNotified.add(id);
        boolean started = notifyDriver(view, tick, "start", null, codes, null);
        if (!started) {
            startFailed.add(id);
            resumedPending.remove(id);
        }
        return started;
    }

    private void clearActiveSafely(TaskId owner, InstructionId instructionId, long tick,
            List<String> codes) {
        try {
            port.onInstructionTerminal(owner, instructionId);
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            code(codes, SchedCodes.RECOVERY_OR_DRIVER, owner, tick);
            markAttention(owner, newFailure(SchedCodes.RECOVERY_OR_DRIVER), tick);
        }
    }

    private boolean notifyDriver(TaskView view, long tick, String callback, RecoveryReport report,
            List<String> codes, Object ignored) {
        TaskDriver driver = port.driverFor(view.spec().kind());
        if (driver == null) {
            code(codes, SchedCodes.HANDLER_REGISTRATION, view.id(), tick);
            return false;
        }
        try {
            TaskContext context = port.bindContext(view.id(), tick, gate);
            switch (callback) {
                case "start" -> driver.onStart(context);
                case "cancel" -> driver.onCancel(context);
                case "pause" -> driver.onPause(context);
                case "resume" -> driver.onResume(context);
                case "recover" -> driver.onRecover(context, report);
                default -> { }
            }
            return true;
        } catch (Throwable failure) {
            if (failure instanceof ThreadDeath td) throw td;
            code(codes, SchedCodes.RECOVERY_OR_DRIVER, view.id(), tick);
            markAttention(view.id(), newFailure(SchedCodes.RECOVERY_OR_DRIVER), tick);
            return false;
        }
    }

    private TaskId currentTaskForPause() {
        InFlightView inflight = executor.inFlight().orElse(null);
        if (inflight != null) return inflight.taskId();
        ControlLease lease = control.currentLease();
        if (lease != null) return lease.taskId();
        return lastActiveTaskId;
    }

    private static boolean pausableLive(TaskState state) {
        return state == TaskState.READY || state == TaskState.RUNNING
                || state == TaskState.WAITING || state == TaskState.PAUSED;
    }

    private void releaseLease(long tick) {
        ControlLease lease = control.currentLease();
        if (lease != null) control.releaseAuto(lease, tick);
    }

    private TaskId leaseId() {
        ControlLease lease = control.currentLease();
        return lease == null ? null : lease.taskId();
    }

    private static TaskView findView(List<TaskView> views, TaskId id) {
        for (TaskView v : views) if (id.equals(v.id())) return v;
        return null;
    }

    private static TaskFailure newFailure(String code) {
        String key = SchedCodes.UNCERTAIN.equals(code) ? "rts.core.sched.instructionUncertain"
                : "rts.core.sched.driverFailure";
        return new TaskFailure(code, key, Map.of(), false);
    }

    private void code(List<String> codes, String code, TaskId taskId, long tick) {
        codes.add(code);
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("code", code);
        fields.put("tick", Long.toString(tick));
        if (taskId != null) fields.put("taskId", taskId.canonical());
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "core.sched", code,
                    SchedCodes.RECOVERY_OR_DRIVER.equals(code) || SchedCodes.INTENT_LOG.equals(code)
                            ? Severity.ERROR : Severity.WARN,
                    taskId == null ? null : taskId.canonical(), "sched", fields, null, null));
        } catch (RuntimeException ignored) { }
    }
}
