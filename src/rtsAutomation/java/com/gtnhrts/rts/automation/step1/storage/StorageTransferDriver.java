package com.gtnhrts.rts.automation.step1.storage;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * W3 {@code step1.storage_transfer} driver. It never touches an inventory directly: it validates
 * the request against the latest confirmed stock, issues exactly one bounded P043 instruction
 * ({@code automation.fetch} or {@code automation.deposit} encoded with {@link Step1StorageRequests})
 * and waits for its terminal verdict. Completion is judged from the terminal receipt evidence plus
 * a fresh read of both sides; failures/uncertainty stop with a concrete code, preserve the scene
 * (the transfer run owns close/yield) and never retry or replay the instruction.
 *
 * <p>Stock is updated in the instruction-result callback (when the terminal receipt arrives),
 * including when the task is paused at that moment; task completion/failure is delivered on the
 * next driver tick because the runtime clears the active instruction after the callback.</p>
 */
public final class StorageTransferDriver implements TaskDriver {
    /** Bounded wait for instruction admission (another task may hold the single in-flight slot). */
    public static final long ADMISSION_DEADLINE_TICKS = 200L;
    private static final int PHASE_PREPARE = 0;
    private static final int PHASE_SUBMIT = 1;
    private static final int PHASE_AWAIT = 2;

    private final Supplier<Step1StorageService> sessions;
    private final Map<TaskId, Run> runs = new LinkedHashMap<>();

    public StorageTransferDriver(Supplier<Step1StorageService> sessions) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    @Override
    public TaskKind kind() {
        return Step1StorageService.STORAGE_TRANSFER_KIND;
    }

    private static final class Run {
        final Step1StorageService session;
        final Step1StorageRequests.TransferArgs args;
        final String flowId;
        int phase = PHASE_PREPARE;
        long submitSinceTick;
        Step1StorageService.StockRead before;
        InstructionId inFlightId;
        Step1StorageService.TransferOutcome outcome;
        boolean admissionTimedOut;

        Run(Step1StorageService session, Step1StorageRequests.TransferArgs args, String flowId) {
            this.session = session;
            this.args = args;
            this.flowId = flowId;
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
        Step1StorageRequests.TransferArgs args;
        try {
            args = Step1StorageRequests.decodeParams(c.spec().params());
        } catch (RuntimeException invalid) {
            c.fail(new TaskFailure(Step1StorageCodes.RES_INVALID, Step1StorageCodes.REASON_INVALID_PARAMS,
                    Map.of("reason", "params"), false));
            return;
        }
        try {
            runs.put(c.taskId(), new Run(session, args, Step1StorageRequests.flowId(c.taskId(), args.direction())));
        } catch (RuntimeException invalid) {
            c.fail(new TaskFailure(Step1StorageCodes.RES_INVALID, Step1StorageCodes.REASON_INVALID_PARAMS,
                    Map.of("reason", "flow-id"), false));
        }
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
            case PHASE_SUBMIT -> submit(c, run, tick);
            case PHASE_AWAIT -> {
                if (run.outcome != null) {
                    deliver(c, run);
                } else if (run.admissionTimedOut && tick - run.submitSinceTick > ADMISSION_DEADLINE_TICKS) {
                    fail(c, run, Step1StorageCodes.INT_OPEN, Step1StorageCodes.REASON_TRANSFER_FAILED, tick);
                }
            }
            default -> fail(c, run, Step1StorageCodes.RES_UNCERTAIN, Step1StorageCodes.REASON_TRANSFER_FAILED, tick);
        }
    }

    private void prepare(TaskContext c, Run run, long tick) {
        if (run.session.windows().activeSession().isPresent()) {
            // Serialize window-owning work: wait while a crafting order or another storage task
            // holds the single WindowExecutor; nothing has been sent yet.
            return;
        }
        Step1StorageService.ResolvedStorage resolved;
        try {
            resolved = run.session.resolveStorage(run.args.storage().id().value());
        } catch (RuntimeException unavailable) {
            resolved = null;
        }
        if (resolved == null || !resolved.usable()) {
            String code = resolved == null ? Step1StorageCodes.RES_UNKNOWN : resolved.code();
            String key = Step1StorageCodes.RES_UNKNOWN.equals(code)
                    ? Step1StorageCodes.REASON_UNKNOWN_STORAGE : Step1StorageCodes.REASON_UNREACHABLE_STORAGE;
            fail(c, run, code, key, tick);
            return;
        }
        if (!resolved.ref().providerId().equals(run.args.storage().providerId())) {
            fail(c, run, Step1StorageCodes.RES_INVALID, Step1StorageCodes.REASON_INVALID_PARAMS, tick);
            return;
        }
        if (!run.session.automationAllowed()) {
            fail(c, run, Step1StorageCodes.INT_TAKEOVER, Step1StorageCodes.REASON_TAKEOVER, tick);
            return;
        }
        Step1StorageService.StockRead before;
        try {
            before = run.session.readStockFresh(tick);
        } catch (RuntimeException unavailable) {
            before = Step1StorageService.StockRead.unknown(Step1StorageCodes.RES_UNCERTAIN, 0L);
        }
        if (!before.known()) {
            String code = before.reasonCode().isBlank() ? Step1StorageCodes.RES_UNKNOWN : before.reasonCode();
            fail(c, run, code, Step1StorageCodes.REASON_STOCK_UNKNOWN, tick);
            return;
        }
        // From here on the pre-state is a confirmed fresh read; insufficient/capacity refusals keep
        // that confirmed stock (nothing moved). Failures before this point invalidate stock.
        run.before = before;
        long available = run.args.direction() == Step1TransferDirection.FETCH
                ? stockOf(before.storageStock(), run.args.item())
                : stockOf(before.playerStock(), run.args.item());
        if (available < run.args.count()) {
            fail(c, run, Step1StorageCodes.RES_INSUFFICIENT, Step1StorageCodes.REASON_INSUFFICIENT, tick);
            return;
        }
        String capacity = "";
        try {
            capacity = run.session.capacityProblem(resolved.ref(), run.args);
        } catch (RuntimeException unavailable) {
            capacity = "";
        }
        if (capacity != null && !capacity.isEmpty()) {
            fail(c, run, capacity, Step1StorageCodes.REASON_CAPACITY, tick);
            return;
        }
        run.submitSinceTick = tick;
        run.phase = PHASE_SUBMIT;
    }

    private void submit(TaskContext c, Run run, long tick) {
        InstructionId id = c.newInstructionId();
        if (id == null) {
            fail(c, run, Step1StorageCodes.RES_UNCERTAIN, Step1StorageCodes.REASON_TRANSFER_FAILED, tick);
            return;
        }
        final Instruction instruction;
        try {
            instruction = Step1StorageRequests.instruction(id, c.taskId(), run.flowId, run.args);
        } catch (RuntimeException invalid) {
            fail(c, run, Step1StorageCodes.RES_INVALID, Step1StorageCodes.REASON_INVALID_PARAMS, tick);
            return;
        }
        boolean admitted;
        try {
            admitted = c.requestInstruction(instruction);
        } catch (RuntimeException unavailable) {
            admitted = false;
        }
        if (!admitted) {
            // Another task's instruction owns the single in-flight slot (or the gate is closed).
            // Keep the task alive and retry admission on the next tick; nothing was sent yet.
            if (!run.admissionTimedOut) {
                run.admissionTimedOut = true;
                run.submitSinceTick = tick;
            }
            return;
        }
        run.admissionTimedOut = false;
        run.inFlightId = id;
        run.phase = PHASE_AWAIT;
        c.reportProgress(new TaskProgress(0, 1, Step1StorageCodes.PROGRESS_TRANSFER));
    }

    @Override
    public void onInstructionResult(TaskContext c, InstructionResult result) {
        Run run = runs.get(c.taskId());
        if (run == null || result == null || run.inFlightId == null
                || !run.inFlightId.equals(result.instructionId()) || !result.status().isTerminal()) {
            return;
        }
        run.inFlightId = null;
        long tick = Math.max(0L, c.tick());
        Step1StorageService.TransferOutcome outcome;
        try {
            outcome = run.session.finishTransfer(c.taskId(), run.args, result, run.before, tick);
        } catch (RuntimeException failure) {
            try {
                run.session.applyTransferUnknown(Step1StorageCodes.RES_UNCERTAIN, tick);
            } catch (RuntimeException ignored) {
                // stock stays unknown/stale; the failure verdict below is never a fake success
            }
            outcome = new Step1StorageService.TransferOutcome(false, Step1StorageCodes.RES_UNCERTAIN,
                    Step1StorageCodes.REASON_VERIFY_FAILED, result.evidence());
        }
        run.outcome = outcome;
        // UNCERTAIN makes the scheduler mark the task NEEDS_ATTENTION before this callback and it
        // will not tick again; the stock verdict above is already recorded. Confirmed terminals are
        // delivered on the next tick (the runtime clears the active instruction after this call).
    }

    private void deliver(TaskContext c, Run run) {
        Step1StorageService.TransferOutcome outcome = run.outcome;
        runs.remove(c.taskId());
        if (outcome.success()) {
            c.reportProgress(new TaskProgress(1, 1, Step1StorageCodes.PROGRESS_TRANSFER));
            c.complete();
            return;
        }
        String code = stableCode(outcome.code(), Step1StorageCodes.RES_UNCERTAIN);
        String key = outcome.messageKey() == null || outcome.messageKey().isBlank()
                ? Step1StorageCodes.REASON_TRANSFER_FAILED : outcome.messageKey();
        c.fail(new TaskFailure(code, key, Map.of("code", code), false));
    }

    private void fail(TaskContext c, Run run, String code, String messageKey, long tick) {
        String stable = stableCode(code, Step1StorageCodes.RES_UNCERTAIN);
        // No instruction in flight: nothing moved, so a pre-state fresh read stays confirmed
        // (insufficient/capacity/admission-timeout). Otherwise invalidate: never keep stale stock.
        boolean invalidate = run.outcome == null && (run.before == null || run.inFlightId != null);
        if (invalidate) {
            try {
                run.session.applyTransferUnknown(stable, tick);
            } catch (RuntimeException ignored) {
                // verdict below still reported; never a fake success
            }
        }
        runs.remove(c.taskId());
        c.fail(new TaskFailure(stable, messageKey == null || messageKey.isBlank()
                ? Step1StorageCodes.REASON_TRANSFER_FAILED : messageKey, Map.of("code", stable), false));
    }

    @Override
    public void onPause(TaskContext c) {
        // Keep the run: the scheduler cancels an in-flight instruction; its terminal verdict still
        // reaches onInstructionResult and settles stock. Completion is delivered after resume.
    }

    @Override
    public void onResume(TaskContext c) {
        // Nothing to rebuild: a pending confirmed terminal is delivered by the next onTick.
    }

    @Override
    public void onCancel(TaskContext c) {
        Run run = runs.remove(c.taskId());
        if (run == null) return;
        if (run.inFlightId != null && run.outcome == null) {
            // The in-flight transfer is cancelled by the runtime/flow; any partial movement is
            // unconfirmed from our side, so stock becomes explicitly unknown (never stale).
            try {
                run.session.applyTransferUnknown("RTS-INT-017", Math.max(0L, c.tick()));
            } catch (RuntimeException ignored) {
                // stock stays unknown/stale
            }
        }
    }

    @Override
    public void onRecover(TaskContext c, RecoveryReport report) {
        // Never replay a transfer after restart; the task stays RECOVERING for explicit cancel.
        runs.remove(c.taskId());
    }

    private Step1StorageService resolveSession() {
        try {
            Step1StorageService session = sessions.get();
            return session != null && session.installed() ? session : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static long stockOf(Map<ResourceKey, Integer> stock, ResourceKey key) {
        Integer value = stock == null ? null : stock.get(key);
        return value == null ? 0L : value;
    }

    private static String stableCode(String code, String fallback) {
        return code != null && code.matches("RTS-[A-Z][A-Z0-9]*-[0-9]{3}") ? code : fallback;
    }
}
