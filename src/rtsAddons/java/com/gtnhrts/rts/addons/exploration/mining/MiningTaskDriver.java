package com.gtnhrts.rts.addons.exploration.mining;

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
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * C01 mining driver for measured veins only. Default-off module activation is enforced by
 * MiningModule; an instance keeps only per-task session state (main-thread callbacks, no threads,
 * timers, persistence, seed access, world writes or instruction replay).
 */
public final class MiningTaskDriver implements TaskDriver {
    public static final TaskKind TASK_KIND = TaskKind.of("exploration.mining.mine");
    public static final String KIND_ID = "exploration.mining.mine";

    public record Status(MiningProgress progress, Optional<MiningStopReason> stopReason, boolean inFlight,
            boolean needsAttention, boolean completed, boolean stopped, boolean cancelled, int rechecks,
            boolean finalPhase) {
        public Status {
            Objects.requireNonNull(progress, "progress");
            Objects.requireNonNull(stopReason, "stopReason");
        }
    }

    private static final class InFlight {
        final InstructionId id;
        final MiningPorts.ActionType type;
        final OreFaceSelector.OreFace face;
        final String toolId;

        InFlight(InstructionId id, MiningPorts.ActionType type, OreFaceSelector.OreFace face, String toolId) {
            this.id = id;
            this.type = type;
            this.face = face;
            this.toolId = toolId;
        }
    }

    private static final class Session {
        final MiningTaskRequest request;
        final MiningPolicy policy;
        final long startedTick;
        MiningProgress progress = MiningProgress.initial();
        NoProgressGuard.State noProgress;
        BlockPos lastPosition;
        InFlight inFlight;
        OreFaceSelector.OreFace candidate;
        String lastFaceSignature;
        int rechecks;
        boolean paused;
        boolean controlLost;
        boolean cancelled;
        boolean needsAttention;
        boolean stopped;
        boolean completed;
        boolean finalPhase;
        boolean recoveryOnly;
        boolean awaiting;
        MiningStopReason stopReason;

        Session(MiningTaskRequest request, long startedTick) {
            this.request = request;
            this.policy = request.policy();
            this.startedTick = startedTick;
            this.noProgress = NoProgressGuard.start(startedTick);
        }
    }

    private final MiningPorts ports;
    private final MiningPolicy policy;
    private final OreFaceSelector selector = new OreFaceSelector();
    private final LinkedHashMap<TaskId, Session> sessions = new LinkedHashMap<>();
    private boolean moduleEnabled = true;

    public MiningTaskDriver(MiningPorts ports) {
        this(ports, MiningPolicy.standard());
    }

    public MiningTaskDriver(MiningPorts ports, MiningPolicy policy) {
        this.ports = Objects.requireNonNull(ports, "ports");
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    @Override
    public TaskKind kind() {
        return TASK_KIND;
    }

    /** MiningModule calls this false while default-off/disabled; no new actions are admitted. */
    public synchronized void setModuleEnabled(boolean enabled) {
        this.moduleEnabled = enabled;
        if (!enabled) {
            for (Session session : sessions.values()) {
                if (!session.completed && session.stopReason == null) session.stopReason = MiningStopReason.CONTROL_LOST;
            }
        }
    }

    public synchronized boolean moduleEnabled() {
        return moduleEnabled;
    }

    public synchronized Optional<Status> status(TaskId id) {
        Session s = id == null ? null : sessions.get(id);
        if (s == null) return Optional.empty();
        return Optional.of(new Status(s.progress, Optional.ofNullable(s.stopReason), s.inFlight != null,
                s.needsAttention, s.completed, s.stopped, s.cancelled, s.rechecks, s.finalPhase));
    }

    @Override
    public synchronized void onStart(TaskContext c) {
        Objects.requireNonNull(c, "context");
        if (sessions.containsKey(c.taskId())) {
            c.fail(failure("invalid-task-params", Map.of("reason", "duplicate-session")));
            return;
        }
        if (!moduleEnabled) {
            c.fail(failure("module-disabled", Map.of("reason", "module-disabled")));
            return;
        }
        MiningTaskRequest request;
        try {
            TaskSpec spec = c.spec();
            if (spec == null || !KIND_ID.equals(spec.kind().id())) {
                throw new IllegalArgumentException("task kind mismatch");
            }
            request = MiningTaskRequest.decode(spec, policy);
        } catch (RuntimeException invalid) {
            c.fail(failure("invalid-task-params", Map.of("reason", "invalid-task-params")));
            return;
        }
        Session session = new Session(request, c.tick());
        sessions.put(c.taskId(), session);
        report(c, session);
    }

    @Override
    public synchronized void onTick(TaskContext c) {
        Objects.requireNonNull(c, "context");
        Session s = sessions.get(c.taskId());
        if (s == null || s.completed || s.stopped || s.needsAttention || s.cancelled || s.recoveryOnly) return;
        if (s.paused || !moduleEnabled) return;
        if (s.controlLost) return;
        if (!controlValid(c)) {
            suspendForControl(c, s);
            return;
        }
        if (c.tick() - s.startedTick >= s.policy.maxTicks()) {
            fail(c, s, MiningStopReason.NO_PROGRESS, s.progress.confirmedBroken(), s.policy.maxTicks());
            return;
        }
        WorldSnapshot snapshot;
        try {
            snapshot = ports.world().freshSnapshot();
        } catch (RuntimeException unavailable) {
            snapshot = null;
        }
        if (snapshot == null || snapshot.dimension() != s.request.dimension()) {
            fail(c, s, MiningStopReason.DEPOSIT_STALE, 0, 1);
            return;
        }
        boolean positionChanged = false;
        BlockPos position = snapshot.player().feet().pos();
        if (s.lastPosition != null && !s.lastPosition.equals(position)
                && manhattan(s.lastPosition, position) >= 1) {
            s.progress = s.progress.position(1);
            positionChanged = true;
            report(c, s);
        }
        s.lastPosition = position;
        NoProgressGuard.Result progress = NoProgressGuard.observe(s.noProgress, c.tick(), positionChanged,
                s.inFlight != null, s.policy);
        s.noProgress = progress.state();
        if (progress.stopped()) {
            fail(c, s, MiningStopReason.NO_PROGRESS, s.noProgress.noProgressWindows(),
                    s.policy.maxNoProgressWindows());
            return;
        }
        if (progress.recheckRequested()) s.lastFaceSignature = null;
        if (s.inFlight != null) return;
        if (s.finalPhase) {
            if (s.progress.confirmedCollected() >= s.progress.confirmedBroken()) {
                s.completed = true;
                c.complete();
            } else {
                sendReturn(c, s, position, snapshot);
            }
            return;
        }
        MiningPorts.InventoryView inventory;
        try {
            inventory = ports.inventory().read();
        } catch (RuntimeException unavailable) {
            inventory = null;
        }
        if (inventory == null) {
            fail(c, s, MiningStopReason.STORAGE_BLOCKED, 0, 1);
            return;
        }
        InventoryGuard.Decision inv = InventoryGuard.evaluate(inventory.freeSlots(), inventory.totalSlots(), s.policy,
                false);
        if (inv.returnRequired()) {
            sendReturn(c, s, position, snapshot);
            return;
        }
        if (!inv.canBreak()) {
            fail(c, s, MiningStopReason.INVENTORY_FULL, inventory.freeSlots(), s.policy.minFreeSlots());
            return;
        }
        SurveySnapshot survey;
        try {
            survey = ports.survey().snapshot(s.request.dimension());
        } catch (RuntimeException unavailable) {
            survey = null;
        }
        if (survey == null) {
            fail(c, s, MiningStopReason.DEPOSIT_UNCONFIRMED, 0, 1);
            return;
        }
        OreFaceSelector.Selection selection = selector.select(s.request, snapshot, survey, s.policy);
        if (selection.face().isEmpty()) {
            fail(c, s, selection.stopReason(), 0, s.request.maxOreBlocks());
            return;
        }
        OreFaceSelector.OreFace face = selection.face().get();
        String signature = face.pos() + ":" + face.face() + ":" + face.accessPos();
        if (s.lastFaceSignature != null && !s.lastFaceSignature.equals(signature)) {
            s.rechecks++;
            if (s.rechecks > s.policy.maxRechecks()) {
                fail(c, s, MiningStopReason.NO_PROGRESS, s.rechecks, s.policy.maxRechecks());
                return;
            }
        }
        s.lastFaceSignature = signature;
        s.candidate = face;
        List<BlockPos> safePositions;
        try {
            safePositions = ports.world().safePositions(s.request.returnStorage(), position, snapshot);
        } catch (RuntimeException unavailable) {
            safePositions = List.of();
        }
        RetreatPlanner.Route route = RetreatPlanner.plan(snapshot, position, safePositions, s.policy);
        boolean externalDanger;
        try {
            externalDanger = ports.world().externalHazard(position, snapshot);
        } catch (RuntimeException unavailable) {
            externalDanger = true;
        }
        MiningSafetyGuard.Decision safety = MiningSafetyGuard.evaluate(snapshot, face, position, route,
                externalDanger, s.policy);
        if (!safety.safe()) {
            fail(c, s, safety.reason(), 0, s.policy.retreatTimeoutTicks());
            return;
        }
        String toolClass;
        try {
            toolClass = ports.action().requiredToolClass(face);
        } catch (RuntimeException unavailable) {
            toolClass = null;
        }
        ToolGuard.Choice tool = ToolGuard.choose(inventory.tools(), s.policy, toolClass);
        if (!tool.usable()) {
            fail(c, s, tool.reason(), 0, s.policy.toolDurabilityReserve());
            return;
        }
        String breakKind = ports.action().breakKind();
        if (breakKind == null || !ports.action().registered(breakKind)) {
            failBlocked(c, "action-kind-unregistered");
            return;
        }
        InstructionId id = c.newInstructionId();
        if (id == null) {
            failBlocked(c, "instruction-id-unavailable");
            return;
        }
        Instruction instruction;
        try {
            instruction = ports.action().breakInstruction(c.taskId(), id, face, tool, s.policy);
        } catch (RuntimeException unavailable) {
            instruction = null;
        }
        if (instruction == null || !breakKind.equals(instruction.kind()) || !id.equals(instruction.id())) {
            failBlocked(c, "break-instruction-invalid");
            return;
        }
        if (!c.requestInstruction(instruction)) {
            suspendForControl(c, s);
            return;
        }
        s.inFlight = new InFlight(id, MiningPorts.ActionType.BREAK, face, tool.itemId());
        report(c, s);
    }

    private void sendReturn(TaskContext c, Session s, BlockPos position, WorldSnapshot snapshot) {
        int pending = Math.max(0, s.progress.confirmedBroken() - s.progress.confirmedCollected());
        if (pending <= 0 && !s.finalPhase) {
            fail(c, s, MiningStopReason.STORAGE_BLOCKED, s.progress.confirmedBroken(),
                    s.progress.confirmedCollected());
            return;
        }
        if (!ports.returns().available() || !ports.returns().registered()
                || !ports.returns().storageReady(s.request.returnStorage(), c.taskId())) {
            fail(c, s, MiningStopReason.STORAGE_BLOCKED, 0, 1);
            return;
        }
        String returnKind = ports.returns().returnKind();
        if (returnKind == null || returnKind.isBlank()) {
            failBlocked(c, "return-kind-unavailable");
            return;
        }
        Map<String, Integer> counts = Map.of("ore", Math.max(1, pending));
        InstructionId id = c.newInstructionId();
        if (id == null) {
            failBlocked(c, "instruction-id-unavailable");
            return;
        }
        Instruction instruction;
        try {
            instruction = ports.returns().returnInstruction(c.taskId(), id, s.request.returnStorage(), counts, s.policy);
        } catch (RuntimeException unavailable) {
            instruction = null;
        }
        if (instruction == null || !returnKind.equals(instruction.kind()) || !id.equals(instruction.id())) {
            failBlocked(c, "return-instruction-invalid");
            return;
        }
        if (!c.requestInstruction(instruction)) {
            suspendForControl(c, s);
            return;
        }
        s.inFlight = new InFlight(id, MiningPorts.ActionType.RETURN, null, null);
        report(c, s);
    }

    @Override
    public synchronized void onInstructionResult(TaskContext c, InstructionResult result) {
        Objects.requireNonNull(c, "context");
        Objects.requireNonNull(result, "result");
        Session s = sessions.get(c.taskId());
        if (s == null || s.recoveryOnly || s.inFlight == null || !s.inFlight.id.equals(result.instructionId())) return;
        if (!result.status().isTerminal()) return;
        InFlight inflight = s.inFlight;
        MiningPorts.ActionReceipt receipt;
        try {
            receipt = inflight.type == MiningPorts.ActionType.BREAK ? ports.action().receipt(result)
                    : ports.returns().receipt(result);
        } catch (RuntimeException unavailable) {
            receipt = null;
        }
        if (result.status() == InstructionStatus.UNCERTAIN || receipt == null
                || receipt.status() == ReceiptStatus.UNCONFIRMED) {
            s.inFlight = null;
            s.needsAttention = true;
            s.stopReason = MiningStopReason.DEPOSIT_UNCONFIRMED;
            if (result.status() != InstructionStatus.UNCERTAIN) {
                fail(c, s, MiningStopReason.DEPOSIT_UNCONFIRMED, 0, 1);
            }
            return;
        }
        if (receipt.action() != inflight.type) {
            s.inFlight = null;
            fail(c, s, MiningStopReason.DEPOSIT_UNCONFIRMED, 0, 1);
            return;
        }
        if (receipt.status() == ReceiptStatus.STALE) {
            s.inFlight = null;
            fail(c, s, MiningStopReason.DEPOSIT_STALE, 0, 1);
            return;
        }
        if (receipt.status() == ReceiptStatus.FAILED) {
            s.inFlight = null;
            fail(c, s, MiningStopReason.DEPOSIT_UNCONFIRMED, receipt.observed(), 1);
            return;
        }
        if (!receipt.counted()) {
            s.inFlight = null;
            fail(c, s, MiningStopReason.DEPOSIT_UNCONFIRMED, receipt.observed(), 1);
            return;
        }
        s.inFlight = null;
        if (inflight.type == MiningPorts.ActionType.BREAK) {
            if (receipt.observed() > 0) {
                s.progress = s.progress.broken(receipt.observed());
                s.noProgress = NoProgressGuard.start(c.tick());
                boolean reported;
                try {
                    reported = ports.survey().recordBroken(s.request.depositId(), inflight.face, c.tick(),
                            s.progress.confirmedBroken());
                } catch (RuntimeException unavailable) {
                    reported = false;
                }
                if (!reported) {
                    fail(c, s, MiningStopReason.DEPOSIT_UNCONFIRMED, s.progress.confirmedBroken(),
                            s.request.maxOreBlocks());
                    return;
                }
                if (s.progress.confirmedBroken() >= s.request.maxOreBlocks()) s.finalPhase = true;
                report(c, s);
            }
        } else {
            if (receipt.observed() > 0) {
                s.progress = s.progress.collected(receipt.observed(), 1);
                s.noProgress = NoProgressGuard.start(c.tick());
                report(c, s);
            }
            if (!s.cancelled && s.finalPhase && s.progress.confirmedCollected() >= s.progress.confirmedBroken()) {
                s.completed = true;
                c.complete();
            }
        }
    }

    @Override
    public synchronized void onPause(TaskContext c) {
        Objects.requireNonNull(c, "context");
        Session s = sessions.get(c.taskId());
        if (s != null) {
            s.paused = true;
        }
    }

    @Override
    public synchronized void onResume(TaskContext c) {
        Objects.requireNonNull(c, "context");
        Session s = sessions.get(c.taskId());
        if (s == null || s.stopped || s.needsAttention || s.cancelled || s.completed) return;
        s.paused = false;
        s.controlLost = false;
        s.awaiting = false;
        if (s.stopReason == MiningStopReason.CONTROL_LOST || s.stopReason == MiningStopReason.CANCELLED) {
            s.stopReason = null;
        }
    }

    @Override
    public synchronized void onCancel(TaskContext c) {
        Objects.requireNonNull(c, "context");
        Session s = sessions.get(c.taskId());
        if (s == null || s.completed) return;
        s.cancelled = true;
        s.paused = false;
        s.stopReason = MiningStopReason.CANCELLED;
    }

    @Override
    public synchronized void onRecover(TaskContext c, RecoveryReport report) {
        Objects.requireNonNull(c, "context");
        Objects.requireNonNull(report, "report");
        Session s = sessions.get(c.taskId());
        if (s == null) {
            MiningTaskRequest request;
            try {
                request = MiningTaskRequest.decode(c.spec(), policy);
            } catch (RuntimeException invalid) {
                return;
            }
            s = new Session(request, c.tick());
            sessions.put(c.taskId(), s);
        }
        s.recoveryOnly = true;
        boolean unconfirmed = report.tasksNeedingAttention().contains(c.taskId())
                || (s.inFlight != null && report.unconfirmedInstructions().contains(s.inFlight.id));
        if (unconfirmed) {
            s.needsAttention = true;
            s.stopReason = MiningStopReason.DEPOSIT_UNCONFIRMED;
            s.inFlight = null;
        }
    }

    private boolean controlValid(TaskContext c) {
        try {
            if (!ports.control().canAutoRun()) return false;
            Optional<ControlLease> lease = ports.control().activeLease(c.taskId());
            return lease.isPresent() && lease.get().taskId().equals(c.taskId());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void suspendForControl(TaskContext c, Session s) {
        s.controlLost = true;
        s.stopReason = MiningStopReason.CONTROL_LOST;
        if (!s.awaiting) {
            s.awaiting = true;
            c.await(MiningDiagnostics.messageKey(MiningStopReason.CONTROL_LOST),
                    c.tick() + Math.max(1, s.policy.noProgressTicks()));
        }
    }

    private void fail(TaskContext c, Session s, MiningStopReason reason, int count, int limit) {
        s.stopped = true;
        s.stopReason = reason;
        MiningDiagnostics.Diagnostic diagnostic = MiningDiagnostics.of(reason, s.request.dimension(), count, limit);
        c.fail(new TaskFailure("RTS-CORE-001", diagnostic.messageKey(), diagnostic.args(), false));
    }

    private void report(TaskContext c, Session s) {
        int done = Math.min(s.request.maxOreBlocks(), Math.max(s.progress.confirmedBroken(),
                s.progress.confirmedCollected()));
        c.reportProgress(new TaskProgress(done, s.request.maxOreBlocks(), "rts.exploration.mining.progress"));
    }

    private static TaskFailure failure(String messageSuffix, Map<String, String> args) {
        return new TaskFailure("RTS-CORE-001", "rts.exploration.mining." + messageSuffix, args, false);
    }

    private static void failBlocked(TaskContext c, String reason) {
        c.fail(failure("blocked", Map.of("reason", reason)));
    }

    private static long manhattan(BlockPos a, BlockPos b) {
        return Math.abs((long) a.x() - b.x()) + Math.abs((long) a.y() - b.y()) + Math.abs((long) a.z() - b.z());
    }
}
