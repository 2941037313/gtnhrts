package com.gtnhrts.rts.automation.step1.storage;

import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.InteractionSession;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import com.gtnhrts.rts.api.interact.SessionState;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.StorageRef;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * W3 {@code step1.inventory_check} driver. On the main thread it opens every discovered vanilla
 * container through the real W1 {@link com.gtnhrts.rts.automation.interact.window.WindowExecutor},
 * waits for CONFIRMED, reads the server-synced window snapshot, closes the window and finally
 * publishes exact counts. A container that cannot be opened/read, a takeover or a timeout fails the
 * check with a concrete code and leaves stock unknown (never zero, never a partial guess).
 *
 * <p>No instruction is issued and no inventory is written. One state transition happens per tick;
 * cancellation/pause abort only the driver's own open attempt and never replay.</p>
 */
public final class InventoryCheckDriver implements TaskDriver {
    /** Bounded wait for an open to converge (OpenPolicy.standard: 100t open + 40t sync, 3 attempts). */
    public static final long OPEN_DEADLINE_TICKS = 400L;
    private static final int PHASE_PREPARE = 0;
    private static final int PHASE_OPEN = 1;
    private static final int PHASE_AWAIT_OPEN = 2;

    private final Supplier<Step1StorageService> sessions;
    private final Map<TaskId, Run> runs = new LinkedHashMap<>();

    public InventoryCheckDriver(Supplier<Step1StorageService> sessions) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    @Override
    public TaskKind kind() {
        return Step1StorageService.INVENTORY_CHECK_KIND;
    }

    private static final class Run {
        final Step1StorageService session;
        final long startedAtTick;
        int phase = PHASE_PREPARE;
        Step1StorageService.CheckPreparation preparation;
        int index;
        InteractionSession window;
        StorageRef current;
        long deadline;
        final LinkedHashMap<String, Map<ResourceKey, Integer>> containerCounts = new LinkedHashMap<>();

        Run(Step1StorageService session, long startedAtTick) {
            this.session = session;
            this.startedAtTick = startedAtTick;
        }
    }

    @Override
    public void onStart(TaskContext c) {
        Step1StorageService session = resolveSession();
        if (session == null) {
            c.fail(new TaskFailure(Step1StorageCodes.NOT_READY, Step1StorageCodes.MSG_NOT_READY,
                    Map.of("code", Step1StorageCodes.NOT_READY), false));
            return;
        }
        if (c.spec().params() != null && !c.spec().params().isEmpty()) {
            c.fail(new TaskFailure(Step1StorageCodes.RES_INVALID, Step1StorageCodes.REASON_INVALID_PARAMS,
                    Map.of("reason", "params"), false));
            return;
        }
        runs.put(c.taskId(), new Run(session, c.tick()));
    }

    @Override
    public void onTick(TaskContext c) {
        Run run = runs.get(c.taskId());
        if (run == null) {
            c.fail(new TaskFailure(Step1StorageCodes.RES_INVALID, Step1StorageCodes.REASON_INVALID_PARAMS,
                    Map.of("reason", "session-missing"), false));
            return;
        }
        long tick = Math.max(0L, c.tick());
        switch (run.phase) {
            case PHASE_PREPARE -> prepare(c, run, tick);
            case PHASE_OPEN -> open(c, run, tick);
            case PHASE_AWAIT_OPEN -> awaitOpen(c, run, tick);
            default -> fail(c, run, Step1StorageCodes.RES_UNCERTAIN, Step1StorageCodes.REASON_STOCK_UNKNOWN, tick);
        }
    }

    private void prepare(TaskContext c, Run run, long tick) {
        Step1StorageService.CheckPreparation preparation;
        try {
            preparation = run.session.prepareCheck(tick);
        } catch (RuntimeException unavailable) {
            fail(c, run, Step1StorageCodes.RES_UNCERTAIN, Step1StorageCodes.REASON_STOCK_UNKNOWN, tick);
            return;
        }
        if (preparation.failed()) {
            fail(c, run, preparation.failureCode(), preparation.failureMessageKey(), tick);
            return;
        }
        run.preparation = preparation;
        if (preparation.containers().isEmpty()) {
            finish(c, run, tick);
            return;
        }
        run.phase = PHASE_OPEN;
    }

    private void open(TaskContext c, Run run, long tick) {
        if (run.session.windows().activeSession().isPresent()) {
            // Another window-owning task (crafting order or a queued storage task) currently holds
            // the single WindowExecutor; wait for it to release instead of opening over it.
            return;
        }
        StorageRef ref = run.preparation.containers().get(run.index);
        InteractionSession session;
        try {
            session = run.session.windows().openStorage(ref, OpenPolicy.standard());
        } catch (RuntimeException unavailable) {
            session = null;
        }
        if (session == null) {
            fail(c, run, Step1StorageCodes.INT_TARGET, Step1StorageCodes.REASON_OPEN_FAILED, tick);
            return;
        }
        run.current = ref;
        run.window = session;
        run.deadline = tick + OPEN_DEADLINE_TICKS;
        handleWindowState(c, run, tick, true);
    }

    private void awaitOpen(TaskContext c, Run run, long tick) {
        if (run.window == null) {
            fail(c, run, Step1StorageCodes.INT_WINDOW, Step1StorageCodes.REASON_WINDOW_LOST, tick);
            return;
        }
        try {
            run.session.windows().poll(tick);
        } catch (RuntimeException unavailable) {
            fail(c, run, Step1StorageCodes.RES_UNCERTAIN, Step1StorageCodes.REASON_WINDOW_UNREADABLE, tick);
            return;
        }
        handleWindowState(c, run, tick, false);
    }

    /** One state check; CONFIRMED reads+closes, terminal non-confirmed fails, OPENING waits. */
    private void handleWindowState(TaskContext c, Run run, long tick, boolean justOpened) {
        SessionState state;
        try {
            state = run.window.state();
        } catch (RuntimeException unavailable) {
            fail(c, run, Step1StorageCodes.INT_WINDOW, Step1StorageCodes.REASON_WINDOW_LOST, tick);
            return;
        }
        if (state == SessionState.CONFIRMED) {
            readAndClose(c, run, tick);
            return;
        }
        if (state == SessionState.OPENING) {
            if (tick >= run.deadline) {
                abort(run);
                fail(c, run, Step1StorageCodes.INT_OPEN, Step1StorageCodes.REASON_OPEN_TIMEOUT, tick);
                return;
            }
            run.phase = PHASE_AWAIT_OPEN;
            return;
        }
        String code = switch (state) {
            case YIELDED -> Step1StorageCodes.INT_TAKEOVER;
            case CLOSED -> Step1StorageCodes.INT_WINDOW;
            default -> justOpened ? Step1StorageCodes.INT_TARGET : Step1StorageCodes.INT_OPEN;
        };
        String messageKey = switch (state) {
            case YIELDED -> Step1StorageCodes.REASON_TAKEOVER;
            case CLOSED -> Step1StorageCodes.REASON_WINDOW_LOST;
            default -> justOpened ? Step1StorageCodes.REASON_OPEN_FAILED : Step1StorageCodes.REASON_OPEN_TIMEOUT;
        };
        abort(run);
        fail(c, run, code, messageKey, tick);
    }

    private void readAndClose(TaskContext c, Run run, long tick) {
        StorageRef ref = run.current;
        WindowSnapshot snapshot;
        try {
            snapshot = run.session.windows().read(run.window);
        } catch (RuntimeException unavailable) {
            snapshot = null;
        }
        Map<ResourceKey, Integer> counts;
        try {
            counts = Step1StorageService.containerStock(ref, snapshot);
        } catch (IllegalStateException invalidRead) {
            abort(run);
            String code = stableCode(invalidRead.getMessage(), Step1StorageCodes.INT_WINDOW);
            fail(c, run, code, Step1StorageCodes.REASON_WINDOW_UNREADABLE, tick);
            return;
        }
        CloseReceipt close;
        try {
            close = run.session.windows().close(run.window, CloseReason.NORMAL);
        } catch (RuntimeException unavailable) {
            close = null;
        }
        run.window = null;
        if (close == null || close.status() != CloseStatus.CLOSED) {
            String code = close == null ? Step1StorageCodes.INT_WINDOW
                    : stableCode(close.diagnosticCode(), close.status() == CloseStatus.CURSOR_PENDING
                    ? Step1StorageCodes.INT_CURSOR : Step1StorageCodes.INT_WINDOW);
            fail(c, run, code, Step1StorageCodes.REASON_CLOSE_FAILED, tick);
            return;
        }
        run.containerCounts.put(ref.id().value(), counts);
        run.index++;
        if (run.index >= run.preparation.containers().size()) {
            finish(c, run, tick);
        } else {
            run.phase = PHASE_OPEN;
        }
    }

    private void finish(TaskContext c, Run run, long tick) {
        try {
            run.session.applyCheckResult(run.preparation.playerCounts(), run.containerCounts, tick);
        } catch (RuntimeException unavailable) {
            fail(c, run, Step1StorageCodes.RES_UNCERTAIN, Step1StorageCodes.REASON_STOCK_UNKNOWN, tick);
            return;
        }
        runs.remove(c.taskId());
        c.reportProgress(new TaskProgress(1, 1, Step1StorageCodes.PROGRESS_CHECK));
        c.complete();
    }

    private void fail(TaskContext c, Run run, String code, String messageKey, long tick) {
        String stable = stableCode(code, Step1StorageCodes.RES_UNCERTAIN);
        try {
            run.session.applyCheckUnknown(stable, tick);
        } catch (RuntimeException ignored) {
            // The failure verdict is still reported; stock stays at its previous state on this path.
        }
        runs.remove(c.taskId());
        c.fail(new TaskFailure(stable, messageKey == null || messageKey.isBlank()
                ? Step1StorageCodes.REASON_STOCK_UNKNOWN : messageKey, Map.of("code", stable), false));
    }

    private void abort(Run run) {
        if (run.window == null) return;
        try {
            if (run.window.state() == SessionState.CONFIRMED) {
                CloseReceipt closed = run.session.windows().close(run.window, CloseReason.NORMAL);
                if (closed != null && closed.status() == CloseStatus.CLOSED) {
                    run.window = null;
                    return;
                }
            }
            run.session.windows().abortPending(run.window, "player_takeover");
        } catch (RuntimeException ignored) {
            // best effort; the executor owns final cleanup
        }
        run.window = null;
    }

    @Override
    public void onInstructionResult(TaskContext c, InstructionResult result) {
        // An inventory check never issues instructions; nothing to settle here.
    }

    @Override
    public void onPause(TaskContext c) {
        Run run = runs.remove(c.taskId());
        if (run != null) abort(run);
    }

    @Override
    public void onResume(TaskContext c) {
        Step1StorageService session = resolveSession();
        if (session != null) runs.put(c.taskId(), new Run(session, c.tick()));
    }

    @Override
    public void onCancel(TaskContext c) {
        Run run = runs.remove(c.taskId());
        if (run != null) abort(run);
    }

    @Override
    public void onRecover(TaskContext c, RecoveryReport report) {
        // Never replay an interrupted check. The task stays RECOVERING; W5/W7 only allow cancel.
        Run run = runs.remove(c.taskId());
        if (run != null) abort(run);
    }

    private Step1StorageService resolveSession() {
        try {
            Step1StorageService session = sessions.get();
            return session != null && session.installed() ? session : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static String stableCode(String code, String fallback) {
        return code != null && code.matches("RTS-[A-Z][A-Z0-9]*-[0-9]{3}") ? code : fallback;
    }
}
