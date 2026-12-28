package com.gtnhrts.rts.automation.tinkers;

import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.InteractionSession;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.plan.ToolJobState;
import com.gtnhrts.rts.api.plan.ToolOperation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * P075 workshop driver implementing the generic C01 {@link TaskDriver} contract with kind
 * {@code tinkers.workshop}. It is deliberately standalone: C05/P073 currently expose no ToolJob
 * dispatch port, so a host calls this driver directly (see handoff NEED_SHARED_CHANGE).
 *
 * <p>The only success path is: plan READY -> open station -> synced window -> one ClickOp ->
 * ACCEPTED (process evidence) -> VERIFY_OUTPUT read-back of the actual tool/part/durability/
 * upgrade change -> CONFIRMED receipt. Failed, partial, unknown or timed-out actions never retry;
 * a pending operation is never replayed after pause/reload.</p>
 */
public final class TinkersWorkshopDriver implements TaskDriver {
    public static final TaskKind KIND = TaskKind.of("tinkers.workshop");
    public static final String TITLE_KEY = "rts.automation.tinkers.task.title";

    private final TinkersWorkshopPorts ports;
    private final TinkersActions actions;
    private TinkersJobRequest request;
    private TinkersPlan plan;
    private TinkersWorkshopPorts.TinkersJobRecord record;
    private TinkersToolState startTool;
    private final Set<String> startToolIds = new HashSet<>();
    private InteractionSession session;
    private WindowSnapshot window;
    private boolean paused;
    private int opSequence;

    public TinkersWorkshopDriver(TinkersWorkshopPorts ports) {
        this.ports = Objects.requireNonNull(ports, "ports");
        this.actions = new TinkersActions(Objects.requireNonNull(ports.interaction(), "interaction"));
    }

    public TinkersWorkshopPorts.TinkersJobRecord record() {
        return record;
    }

    public TinkersPlan plan() {
        return plan;
    }

    public boolean paused() {
        return paused;
    }

    /** Starts one fresh job from an already built request; no instruction is submitted by this call. */
    public TinkersWorkshopPorts.TinkersJobRecord begin(String jobId, TinkersJobRequest request, long tick) {
        Objects.requireNonNull(jobId, "jobId");
        this.request = Objects.requireNonNull(request, "request");
        this.plan = null;
        this.session = null;
        this.window = null;
        this.paused = false;
        this.opSequence = 0;
        this.startToolIds.clear();
        TinkersWorkshopPorts.TinkersObservation obs = observeSafely();
        if (obs == null) {
            return failedNew(jobId, "RTS-EXEC-004", "rts.automation.tinkers.reason.unavailable", tick);
        }
        for (TinkersToolState tool : obs.tools()) startToolIds.add(tool.toolId());
        this.startTool = findTool(obs.tools(), request.toolId());
        this.plan = TinkersPlanner.plan(request, context(obs));
        if (plan.status() == TinkersPlan.Status.UNCHANGED) {
            this.record = new TinkersWorkshopPorts.TinkersJobRecord(jobId, request.toolId(), request.toolClass(),
                    request.operation(), request.targetSlot(), request.targetMaterial(), request.upgradeId(),
                    request.newBuildConfirmed(), ToolJobState.DONE, 0, "", "", "", List.of(), tick);
            save();
            return record;
        }
        if (!plan.ready()) {
            return failedNew(jobId, codeFor(plan), plan.reasonKey(), tick);
        }
        this.record = new TinkersWorkshopPorts.TinkersJobRecord(jobId, request.toolId(), request.toolClass(),
                request.operation(), request.targetSlot(), request.targetMaterial(), request.upgradeId(),
                request.newBuildConfirmed(), ToolJobState.PLANNED, 0, "", "", "", List.of(), tick);
        save();
        return record;
    }

    /** Advances at most one state transition per call; callers tick on the main thread. */
    public TinkersWorkshopPorts.TinkersJobRecord advance(long tick) {
        if (record == null) throw new IllegalStateException("no workshop job started");
        if (paused || !record.active()) return record;
        TinkersWorkshopPorts.TinkersObservation obs = observeSafely();
        if (obs == null || obs.status() != TinkersStatus.AVAILABLE) {
            return fatal("RTS-EXEC-004", "rts.automation.tinkers.reason.unavailable", tick);
        }
        if (plan == null) {
            plan = TinkersPlanner.plan(request, context(obs));
            if (!plan.ready()) return fatal(codeFor(plan), plan.reasonKey(), tick);
        }
        if (plan.steps().isEmpty()) {
            return transition(ToolJobState.DONE, 0, "", "", "", record.receipts(), tick);
        }
        if (record.stepIndex() >= plan.steps().size()) {
            return transition(ToolJobState.DONE, record.stepIndex(), "", "", "", record.receipts(), tick);
        }
        TinkersStep step = plan.steps().get(record.stepIndex());
        return switch (record.state()) {
            case PLANNED -> openStation(step, obs, tick);
            case AT_STATION -> execute(step, tick);
            case EXECUTING -> transition(ToolJobState.VERIFY_OUTPUT, record.stepIndex(), record.pendingOpId(),
                    record.failureCode(), record.failureKey(), record.receipts(), tick);
            case VERIFY_OUTPUT -> verify(step, tick);
            default -> record;
        };
    }

    private TinkersWorkshopPorts.TinkersJobRecord openStation(TinkersStep step,
            TinkersWorkshopPorts.TinkersObservation obs, long tick) {
        TinkersStation station = null;
        for (TinkersStation candidate : obs.stations()) {
            if (candidate.type() == step.stationType() && candidate.usable()) { station = candidate; break; }
        }
        if (station == null) return fatal("RTS-EXEC-004", "rts.automation.tinkers.reason.stationMissing", tick);
        session = actions.open(station);
        if (session == null) return fatal("RTS-EXEC-005", "rts.automation.tinkers.reason.stationUnavailable", tick);
        window = actions.readSynced(session);
        if (window == null) return yieldAndReset(tick);
        return transition(ToolJobState.AT_STATION, record.stepIndex(), "", "", "", record.receipts(), tick);
    }

    private TinkersWorkshopPorts.TinkersJobRecord execute(TinkersStep step, long tick) {
        if (session == null) return yieldAndReset(tick);
        WindowSnapshot fresh = actions.readSynced(session);
        if (fresh == null) return yieldAndReset(tick);
        window = fresh;
        boolean reserved;
        try {
            reserved = ports.reservations().reserveStep(record.jobId(), record.stepIndex(), step);
        } catch (RuntimeException failure) {
            reserved = false;
        }
        if (!reserved) return fatal("RTS-EXEC-005", "rts.automation.tinkers.reason.reservationFailed", tick);
        String opId = record.jobId() + ":s" + record.stepIndex() + ":" + (++opSequence);
        ClickReceipt receipt = actions.click(session, window, opId, step.windowSlot(), step.clickKind(),
                step.button(), step.expectedCount());
        if (receipt == null) {
            actions.abortPending(session, "rts.automation.tinkers.reason.clickUnknown");
            return fatal("RTS-EXEC-008", "rts.automation.tinkers.reason.clickUnknown", tick, opId);
        }
        if (!opId.equals(receipt.opId()) || !window.identity().equals(receipt.window())) {
            actions.abortPending(session, "rts.automation.tinkers.reason.clickUnknown");
            return fatal("RTS-EXEC-008", "rts.automation.tinkers.reason.clickUnknown", tick, opId);
        }
        return switch (receipt.status()) {
            case ACCEPTED -> transition(ToolJobState.EXECUTING, record.stepIndex(), opId, "", "",
                    record.receipts(), tick);
            case REJECTED, NOT_SENT -> {
                actions.abortPending(session, "rts.automation.tinkers.reason.clickRejected");
                releaseStepQuietly("rts.automation.tinkers.reason.clickRejected");
                yield fatal("RTS-EXEC-008", "rts.automation.tinkers.reason.clickRejected", tick, opId);
            }
            case PARTIAL -> {
                actions.abortPending(session, "rts.automation.tinkers.reason.clickPartial");
                yield fatal("RTS-EXEC-009", "rts.automation.tinkers.reason.clickPartial", tick, opId);
            }
            case TIMEOUT, UNKNOWN -> {
                actions.abortPending(session, "rts.automation.tinkers.reason.clickUnknown");
                yield fatal("RTS-EXEC-008", "rts.automation.tinkers.reason.clickUnknown", tick, opId);
            }
        };
    }

    private TinkersWorkshopPorts.TinkersJobRecord verify(TinkersStep step, long tick) {
        TinkersWorkshopPorts.TinkersObservation obs = observeSafely();
        if (obs == null || obs.status() != TinkersStatus.AVAILABLE) {
            return fatal("RTS-EXEC-004", "rts.automation.tinkers.reason.unavailable", tick);
        }
        if (!verified(step, obs)) {
            actions.abortPending(session, "rts.automation.tinkers.reason.verifyFailed");
            return fatal("RTS-EXEC-008", "rts.automation.tinkers.reason.verifyFailed", tick);
        }
        try {
            ports.reservations().confirmStep(record.jobId(), record.stepIndex(), step);
        } catch (RuntimeException failure) {
            return fatal("RTS-EXEC-008", "rts.automation.tinkers.reason.reservationConfirmFailed", tick);
        }
        closeSession(CloseReason.NORMAL);
        Receipt receipt = new Receipt(record.jobId() + ":receipt:" + record.stepIndex(),
                ReceiptKind.COLLECT, receiptKey(step, obs), 1, 1, ReceiptStatus.CONFIRMED,
                "tinkers:" + step.stationType().name(), tick, "rts.automation.tinkers.receipt.verified");
        List<Receipt> receipts = new ArrayList<>(record.receipts());
        receipts.add(receipt);
        int nextIndex = record.stepIndex() + 1;
        ToolJobState next = nextIndex >= plan.steps().size() ? ToolJobState.DONE : ToolJobState.PLANNED;
        return transition(next, nextIndex, "", "", "", receipts, tick);
    }

    /**
     * VERIFY_OUTPUT evidence: old tool preserved and changed exactly as requested, new tool is
     * actually present (not present before, safe), or upgrade level increased. Nothing is inferred
     * from click acceptance.
     */
    public boolean verified(TinkersStep step, TinkersWorkshopPorts.TinkersObservation obs) {
        if (step == null || obs == null || request == null) return false;
        if (request.operation() == ToolOperation.BUILD_NEW) {
            for (TinkersToolState tool : obs.tools()) {
                if (tool.toolClass().equals(request.toolClass()) && tool.safe()
                        && !startToolIds.contains(tool.toolId())) return true;
            }
            return false;
        }
        TinkersToolState after = findTool(obs.tools(), request.toolId());
        if (after == null || !after.safe()) return false;
        if (!request.upgradeId().isEmpty()) {
            int before = startTool == null ? 0 : startTool.modifierLevel(request.upgradeId());
            return after.modifierLevel(request.upgradeId()) > before;
        }
        TinkersToolState.Part part = after.part(request.targetSlot());
        return part != null && part.materialId().equals(request.targetMaterial());
    }

    public TinkersWorkshopPorts.TinkersJobRecord pause() {
        paused = true;
        return record;
    }

    public TinkersWorkshopPorts.TinkersJobRecord resume() {
        paused = false;
        return record;
    }

    /** Cancels without undoing already sent clicks; unknown operations keep their reservations. */
    public TinkersWorkshopPorts.TinkersJobRecord cancel(long tick) {
        if (record == null) return null;
        if (!record.active()) return record;
        if (record.pendingOpId().isEmpty()) releaseStepQuietly("rts.automation.tinkers.reason.cancelled");
        closeSession(CloseReason.ERROR);
        return transition(ToolJobState.FAILED, record.stepIndex(), record.pendingOpId(), "RTS-EXEC-027",
                "rts.automation.tinkers.reason.cancelled", record.receipts(), tick);
    }

    /**
     * Restart path: loads only the journaled intent, observes reality first and never replays.
     * Unconfirmed in-flight work becomes FAILED/attention; clean PLANNED work may re-read and plan
     * again. Returns null when the journal has no such job.
     */
    public TinkersWorkshopPorts.TinkersJobRecord recover(String jobId, long tick) {
        if (jobId == null || jobId.isEmpty()) return null;
        TinkersWorkshopPorts.TinkersJobRecord old;
        try {
            old = ports.journal().load(jobId).orElse(null);
        } catch (RuntimeException failure) {
            return null;
        }
        if (old == null) return null;
        this.record = old;
        this.session = null;
        this.window = null;
        this.paused = false;
        this.request = new TinkersJobRequest(old.toolId(), old.toolClass(), old.operation(), old.targetSlot(),
                old.targetMaterial(), old.upgradeId(), old.newBuildConfirmed());
        TinkersWorkshopPorts.TinkersObservation obs = observeSafely();
        if (obs == null || obs.status() != TinkersStatus.AVAILABLE) {
            return fatal("RTS-EXEC-004", "rts.automation.tinkers.reason.unavailable", tick);
        }
        if (!old.active()) return old;
        if (!old.pendingOpId().isEmpty() || old.state() == ToolJobState.EXECUTING
                || old.state() == ToolJobState.VERIFY_OUTPUT) {
            return fatal("RTS-EXEC-025", "rts.automation.tinkers.reason.recoveryAttention", tick);
        }
        for (TinkersToolState tool : obs.tools()) startToolIds.add(tool.toolId());
        this.startTool = findTool(obs.tools(), request.toolId());
        this.plan = TinkersPlanner.plan(request, context(obs));
        if (!plan.ready()) return fatal(codeFor(plan), plan.reasonKey(), tick);
        return transition(ToolJobState.PLANNED, record.stepIndex(), "", "", "", record.receipts(), tick);
    }

    private TinkersWorkshopPorts.TinkersJobRecord yieldAndReset(long tick) {
        closeSession(CloseReason.YIELD);
        return transition(ToolJobState.PLANNED, record.stepIndex(), "", "", "rts.automation.tinkers.reason.windowNotReady",
                record.receipts(), tick);
    }

    private TinkersWorkshopPorts.TinkersJobRecord transition(ToolJobState state, int stepIndex, String pendingOpId,
            String failureCode, String failureKey, List<Receipt> receipts, long tick) {
        record = new TinkersWorkshopPorts.TinkersJobRecord(record.jobId(), record.toolId(), record.toolClass(),
                record.operation(), record.targetSlot(), record.targetMaterial(), record.upgradeId(),
                record.newBuildConfirmed(), state, stepIndex, pendingOpId, failureCode, failureKey, receipts, tick);
        save();
        return record;
    }

    private TinkersWorkshopPorts.TinkersJobRecord fatal(String code, String key, long tick) {
        return fatal(code, key, tick, record.pendingOpId());
    }

    private TinkersWorkshopPorts.TinkersJobRecord fatal(String code, String key, long tick, String pendingOpId) {
        closeSession(CloseReason.ERROR);
        return transition(ToolJobState.FAILED, record.stepIndex(), pendingOpId, code, key, record.receipts(), tick);
    }

    private TinkersWorkshopPorts.TinkersJobRecord failedNew(String jobId, String code, String key, long tick) {
        this.record = new TinkersWorkshopPorts.TinkersJobRecord(jobId, request.toolId(), request.toolClass(),
                request.operation(), request.targetSlot(), request.targetMaterial(), request.upgradeId(),
                request.newBuildConfirmed(), ToolJobState.FAILED, 0, "", code, key, List.of(), tick);
        save();
        return record;
    }

    private void closeSession(CloseReason reason) {
        if (session != null) actions.close(session, reason);
        session = null;
        window = null;
    }

    private void releaseStepQuietly(String reasonKey) {
        try {
            ports.reservations().releaseStep(record.jobId(), record.stepIndex(), reasonKey);
        } catch (RuntimeException ignored) {
            // Reservations remain held/audited; the job still stops and never replays.
        }
    }

    private void save() {
        try {
            ports.journal().save(record);
        } catch (RuntimeException ignored) {
            // Journal failures leave the in-memory job stopped at its current (never optimistic) state.
        }
    }

    private TinkersWorkshopPorts.TinkersObservation observeSafely() {
        try {
            return ports.observe();
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static TinkersPlanner.Context context(TinkersWorkshopPorts.TinkersObservation obs) {
        return new TinkersPlanner.Context(obs.status(), obs.tools(), obs.stations(), obs.stock(), obs.recipes(),
                obs.revision());
    }

    private static TinkersToolState findTool(List<TinkersToolState> tools, String toolId) {
        if (toolId == null || toolId.isEmpty()) return null;
        for (TinkersToolState tool : tools) if (tool.toolId().equals(toolId)) return tool;
        return null;
    }

    private static String receiptKey(TinkersStep step, TinkersWorkshopPorts.TinkersObservation obs) {
        return "tinkers:" + step.stepId() + ":" + step.stationType().name();
    }

    private static String codeFor(TinkersPlan plan) {
        return switch (plan.status()) {
            case MISSING_MATERIALS -> "RTS-EXEC-003";
            case MISSING_STATION, UNAVAILABLE -> "RTS-EXEC-004";
            default -> "RTS-EXEC-029";
        };
    }

    @Override public TaskKind kind() {
        return KIND;
    }

    @Override public void onStart(TaskContext c) {
        Objects.requireNonNull(c, "context");
        TinkersJobRequest parsed;
        try {
            parsed = TinkersJobRequest.parseParams(c.spec().params());
        } catch (RuntimeException invalid) {
            c.fail(new TaskFailure("RTS-EXEC-029", "rts.automation.tinkers.reason.invalidParams", java.util.Map.of(), false));
            return;
        }
        TinkersWorkshopPorts.TinkersJobRecord result = begin(c.taskId().canonical(), parsed, c.tick());
        report(c, result);
    }

    @Override public void onTick(TaskContext c) {
        if (record == null) return;
        report(c, advance(c.tick()));
    }

    @Override public void onInstructionResult(TaskContext c, InstructionResult r) {
        // This driver submits no core instructions: Tinkers interaction is through TinkersActions.
    }

    @Override public void onPause(TaskContext c) {
        pause();
    }

    @Override public void onResume(TaskContext c) {
        resume();
        if (c != null && record != null && record.active()) c.wake();
    }

    @Override public void onCancel(TaskContext c) {
        cancel(c == null ? 0L : c.tick());
    }

    @Override public void onRecover(TaskContext c, RecoveryReport report) {
        if (c == null) return;
        String id = c.taskId().canonical();
        TinkersWorkshopPorts.TinkersJobRecord recovered = recover(id, c.tick());
        if (recovered == null) return;
        if (recovered.state() == ToolJobState.FAILED) {
            report(c, recovered);
        } else if (recovered.state() == ToolJobState.DONE) {
            report(c, recovered);
        } else {
            report(c, recovered);
            c.await("rts.automation.tinkers.reason.recovery", c.tick() + 1L);
        }
    }

    private void report(TaskContext c, TinkersWorkshopPorts.TinkersJobRecord r) {
        if (r == null) return;
        if (r.state() == ToolJobState.DONE) {
            int total = Math.max(1, r.receipts().size());
            c.reportProgress(new TaskProgress(total, total, "rts.automation.tinkers.progress.done"));
            c.complete();
            return;
        }
        if (r.state() == ToolJobState.FAILED) {
            String code = r.failureCode().isBlank() ? "RTS-EXEC-030" : r.failureCode();
            String key = r.failureKey().isBlank() ? "rts.automation.tinkers.reason.failed" : r.failureKey();
            c.fail(new TaskFailure(code, key, java.util.Map.of(), false));
            return;
        }
        int total = plan == null ? Math.max(1, r.stepIndex() + 1) : Math.max(1, plan.steps().size());
        c.reportProgress(new TaskProgress(Math.min(r.stepIndex(), total), total, "rts.automation.tinkers.progress.step"));
    }
}
