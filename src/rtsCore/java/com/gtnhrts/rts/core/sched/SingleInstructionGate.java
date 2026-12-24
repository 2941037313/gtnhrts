package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.core.action.InstructionExecutor;
import com.gtnhrts.rts.core.action.IntentLogException;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Global single-instruction admission gate with a fixed precedence order. */
public final class SingleInstructionGate implements InstructionAdmission {
    private final TaskSchedulePort port;
    private final ControlStateMachine control;
    private final InstructionExecutor executor;
    private final AutoRunGate autoGate;
    private final DiagnosticSink diagnostics;
    private final Set<TaskId> requestedThisTick = new LinkedHashSet<>();
    private final Set<InstructionId> admittedIds = new LinkedHashSet<>();
    private final List<String> codes = new ArrayList<>();
    private final Map<InstructionId, Boolean> cancelOnYield = new LinkedHashMap<>();
    private long tick;
    private long worldRevision;
    private boolean admittedThisTick;
    private InstructionId activeInstructionId;
    private InstructionResult immediateResult;
    private TaskId lastAdmitted;

    public SingleInstructionGate(TaskSchedulePort port, ControlStateMachine control,
            InstructionExecutor executor, AutoRunGate autoGate, DiagnosticSink diagnostics) {
        this.port = Objects.requireNonNull(port, "port");
        this.control = Objects.requireNonNull(control, "control");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.autoGate = Objects.requireNonNull(autoGate, "autoGate");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    public void beginTick(long tick, long worldRevision) {
        if (tick < 0L || worldRevision < 0L) throw new IllegalArgumentException("negative tick/worldRevision");
        this.tick = tick;
        this.worldRevision = worldRevision;
        admittedThisTick = false;
        activeInstructionId = null;
        immediateResult = null;
        requestedThisTick.clear();
        admittedIds.clear();
        codes.clear();
    }

    @Override
    public AdmissionResult request(TaskId taskId, long taskRevision, Instruction instruction, long requestTick) {
        Objects.requireNonNull(taskId, "taskId");
        TaskView view = port.find(taskId).orElse(null);
        if (view == null || view.state() != TaskState.RUNNING || view.revision() != taskRevision) {
            return reject(taskId, instruction, requestTick, SchedCodes.INSTRUCTION_PENDING,
                    "rts.core.sched.instructionPending");
        }
        if (requestedThisTick.contains(taskId)) {
            return reject(taskId, instruction, requestTick, SchedCodes.INSTRUCTION_PENDING,
                    "rts.core.sched.instructionPending");
        }
        if (control.owner() != ControlOwner.AUTO || !autoGate.allowsAutoRun()) {
            return reject(taskId, instruction, requestTick, SchedCodes.NOT_AUTO, "rts.core.sched.noLease");
        }
        ControlLease lease = control.currentLease();
        if (lease == null || !taskId.equals(lease.taskId())) {
            return reject(taskId, instruction, requestTick, SchedCodes.NOT_AUTO, "rts.core.sched.noLease");
        }
        if (executor.isBusy()) {
            return reject(taskId, instruction, requestTick, SchedCodes.INSTRUCTION_PENDING,
                    "rts.core.sched.instructionPending");
        }
        if (admittedThisTick) {
            return reject(taskId, instruction, requestTick, SchedCodes.INSTRUCTION_PENDING,
                    "rts.core.sched.instructionPending");
        }
        if (instruction == null || !taskId.equals(instruction.taskId())) {
            return reject(taskId, instruction, requestTick, SchedCodes.RESULT_MISMATCH,
                    "rts.core.sched.instructionMismatch");
        }
        String preflight;
        try {
            preflight = executor.precheck(instruction);
        } catch (IntentLogException failure) {
            return reject(taskId, instruction, requestTick, SchedCodes.INTENT_LOG,
                    "rts.core.sched.intentLog");
        } catch (RuntimeException failure) {
            return reject(taskId, instruction, requestTick, SchedCodes.RECOVERY_OR_DRIVER,
                    "rts.core.sched.precheckFailed");
        }
        if (preflight != null && !preflight.isEmpty()) {
            String code = preflight;
            if (!SchedCodes.HANDLER_REGISTRATION.equals(code) && !SchedCodes.DUPLICATE_INSTRUCTION.equals(code)
                    && !SchedCodes.INSTRUCTION_PENDING.equals(code)) {
                code = SchedCodes.INTENT_LOG;
            }
            return reject(taskId, instruction, requestTick, code, messageKey(code));
        }
        requestedThisTick.add(taskId);
        InstructionResult result;
        try {
            result = executor.begin(instruction, taskRevision, requestTick);
        } catch (IntentLogException failure) {
            return reject(taskId, instruction, requestTick, SchedCodes.INTENT_LOG,
                    "rts.core.sched.intentLog");
        } catch (RuntimeException failure) {
            return reject(taskId, instruction, requestTick, SchedCodes.RECOVERY_OR_DRIVER,
                    "rts.core.sched.beginFailed");
        }
        if (result == null) {
            return reject(taskId, instruction, requestTick, SchedCodes.RECOVERY_OR_DRIVER,
                    "rts.core.sched.invalidResult");
        }
        admittedThisTick = true;
        activeInstructionId = instruction.id();
        lastAdmitted = taskId;
        admittedIds.add(instruction.id());
        cancelOnYield.put(instruction.id(), instruction.policy().cancelOnYield());
        if (result.status().isTerminal()) immediateResult = result;
        return AdmissionResult.accepted(result);
    }

    public InstructionResult takeImmediateResult() {
        InstructionResult result = immediateResult;
        immediateResult = null;
        return result;
    }

    public boolean admittedThisTick() { return admittedThisTick; }
    public Optional<TaskId> lastAdmitted() { return Optional.ofNullable(lastAdmitted); }
    public Optional<InstructionId> activeInstructionId() { return Optional.ofNullable(activeInstructionId); }
    public List<String> codesThisTick() { return List.copyOf(codes); }
    public List<InstructionId> admittedIdsThisTick() { return List.copyOf(admittedIds); }
    public boolean shouldCancelOnYield(InstructionId id) { return cancelOnYield.getOrDefault(id, true); }

    /** Ends the active turn; executor/in-flight facts are retained. */
    public void onTurnEnd() {
        admittedThisTick = false;
        activeInstructionId = null;
    }

    private AdmissionResult reject(TaskId taskId, Instruction instruction, long requestTick,
            String code, String messageKey) {
        codes.add(code);
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("taskId", taskId.canonical());
        fields.put("tick", Long.toString(requestTick));
        fields.put("code", code);
        if (instruction != null) fields.put("instructionId", instruction.id().canonical());
        try {
            diagnostics.emit(new DiagnosticEvent(0L, 0L, "core.sched", code,
                    SchedCodes.INSTRUCTION_PENDING.equals(code) || SchedCodes.NOT_AUTO.equals(code)
                            ? Severity.INFO : Severity.WARN,
                    taskId.canonical(), "sched", fields, null, null));
        } catch (RuntimeException ignored) {
            // diagnostics never alter admission
        }
        return AdmissionResult.rejected(code, messageKey);
    }

    private static String messageKey(String code) {
        if (SchedCodes.HANDLER_REGISTRATION.equals(code)) return "rts.core.sched.handlerUnregistered";
        if (SchedCodes.DUPLICATE_INSTRUCTION.equals(code)) return "rts.core.sched.instructionDuplicate";
        return "rts.core.sched.instructionPending";
    }
}
