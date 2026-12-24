package com.gtnhrts.rts.core.task.diag;

import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.diag.DiagnosticAction;
import com.gtnhrts.rts.api.diag.DiagnosticField;
import com.gtnhrts.rts.api.diag.DiagnosticView;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.ControlOwner;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Stateless P023 assembler. It reads only the supplied immutable TaskView/facts/policy and never
 * mutates tasks, emits diagnostics, writes storage, reads clocks, creates threads or caches state.
 */
public final class TaskDiagnosticAssembler {

    public static final int MAX_FIELDS = 32;
    private static final String FIELD_PREFIX = "rts.core.taskdiag.field.";
    private static final String REASON_PREFIX = "rts.core.taskdiag.reason.";

    public TaskDiagnosticReport assemble(TaskView view, TaskDiagnosticFacts facts, TaskDiagPolicy policy) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(facts, "facts");
        Objects.requireNonNull(policy, "policy");
        validateViewAgainstFacts(view, facts);
        TaskBlockKind kind = classify(view, facts, policy);
        boolean stalled = kind == TaskBlockKind.STALLED;
        TaskProgressSnapshot progress = new TaskProgressSnapshot(view.id(), view.revision(), view.state(),
                view.progress().done(), view.progress().total(), view.progress().detailKey(),
                facts.observedAtTick(), facts.lastProgressTick(), stalled);
        if (kind == null) {
            return new TaskDiagnosticReport(view.id(), view.revision(), view.state(), progress,
                    null, List.of(), facts.observedAtTick());
        }
        List<DiagnosticField> evidence = assembleEvidence(view, facts);
        TaskBlockReason reason = new TaskBlockReason(kind, code(kind), messageKey(kind, view, facts),
                severity(kind), facts.stateSinceTick(), requiresPlayerAction(kind), evidence, actions(kind, view));
        DiagnosticView diagnostic = toDiagnosticView(view, reason, facts.observedAtTick());
        return new TaskDiagnosticReport(view.id(), view.revision(), view.state(), progress, reason,
                List.of(diagnostic), facts.observedAtTick());
    }

    /**
     * Maps a reason (whose evidence is already in final display order) to the single read-only
     * DiagnosticView shape. P010/P026 remain responsible for masking, sequencing and export.
     */
    public DiagnosticView toDiagnosticView(TaskView view, TaskBlockReason reason, long observedAtTick) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(reason, "reason");
        if (observedAtTick < 0L) {
            throw new IllegalArgumentException("observedAtTick must be >= 0");
        }
        List<DiagnosticField> fields = reason.evidence();
        if (fields.size() > MAX_FIELDS) {
            fields = List.copyOf(fields.subList(0, MAX_FIELDS));
        }
        boolean sensitive = false;
        for (DiagnosticField field : fields) {
            sensitive |= field.sensitive();
        }
        return new DiagnosticView("taskdiag:" + view.id().canonical() + ":" + reason.reasonCode(),
                reason.reasonCode(), view.id().canonical(), reason.severity(), reason.messageKey(),
                fields, reason.suggestedActions(), sensitive, null);
    }

    private static void validateViewAgainstFacts(TaskView view, TaskDiagnosticFacts facts) {
        boolean taskHasActive = view.activeInstruction() != null;
        boolean factsHasStatus = facts.activeInstructionStatus() != null;
        if (factsHasStatus && !taskHasActive) {
            throw new IllegalArgumentException("activeInstructionStatus present without view.activeInstruction");
        }
        if (!factsHasStatus && taskHasActive) {
            throw new IllegalArgumentException("view.activeInstruction present without activeInstructionStatus");
        }
    }

    /** Ordered first-match classification from P023 §5; terminal tasks always return null. */
    private static TaskBlockKind classify(TaskView view, TaskDiagnosticFacts facts, TaskDiagPolicy policy) {
        TaskState state = view.state();
        if (state.isTerminal()) {
            return null;
        }
        ControlOwner owner = facts.controlOwner();
        if (state == TaskState.RECOVERING) {
            return TaskBlockKind.RECOVERING;
        }
        if (state == TaskState.NEEDS_ATTENTION) {
            return TaskBlockKind.NEEDS_ATTENTION;
        }
        if (state == TaskState.DRAFT) {
            return TaskBlockKind.NOT_STARTED;
        }
        if (owner == ControlOwner.STOPPED) {
            return TaskBlockKind.EMERGENCY_STOPPED;
        }
        if (state == TaskState.PAUSED || owner == ControlOwner.PAUSED) {
            return TaskBlockKind.PAUSED;
        }
        if (owner == ControlOwner.PLAYER || owner == ControlOwner.WAITING_PLAYER) {
            return TaskBlockKind.WAITING_PLAYER;
        }
        if (state == TaskState.WAITING) {
            // P018 exposes only child ids in TaskView.children(); non-empty means a child task is
            // still in the task's group. See handoff NEED_SHARED_CHANGE for terminal-only groups.
            if (!view.children().isEmpty()) {
                return TaskBlockKind.WAITING_CHILD;
            }
            if (facts.awaitWakeAtTick() > 0L) {
                return TaskBlockKind.WAITING_TIMED;
            }
            return TaskBlockKind.WAITING_EXTERNAL;
        }
        if (state == TaskState.READY) {
            if (facts.queueAhead() > 0) {
                return TaskBlockKind.QUEUED;
            }
            if (facts.singleActionGateBusy()) {
                return TaskBlockKind.WAITING_TURN;
            }
            return TaskBlockKind.QUEUED;
        }
        if (state == TaskState.RUNNING) {
            if (view.activeInstruction() != null) {
                return null;
            }
            if (facts.singleActionGateBusy()) {
                return TaskBlockKind.WAITING_TURN;
            }
            boolean noWait = facts.awaitWakeAtTick() == 0L
                    && (facts.awaitReasonKey() == null || facts.awaitReasonKey().trim().isEmpty());
            if (owner == ControlOwner.AUTO && noWait
                    && facts.observedAtTick() - facts.lastProgressTick() > policy.stallAfterTicks()) {
                return TaskBlockKind.STALLED;
            }
            return null;
        }
        return null;
    }

    private static String code(TaskBlockKind kind) {
        return String.format(Locale.ROOT, "RTS-TASK-%03d", kind.ordinal() + 1);
    }

    private static String messageKey(TaskBlockKind kind, TaskView view, TaskDiagnosticFacts facts) {
        String fallback = REASON_PREFIX + kind.name().toLowerCase(Locale.ROOT);
        if (kind == TaskBlockKind.WAITING_TIMED || kind == TaskBlockKind.WAITING_EXTERNAL
                || kind == TaskBlockKind.WAITING_CHILD) {
            if (facts.awaitReasonKey() != null && !facts.awaitReasonKey().trim().isEmpty()) {
                return facts.awaitReasonKey();
            }
        }
        if (kind == TaskBlockKind.NEEDS_ATTENTION) {
            if (!facts.activeInstructionMessageKey().trim().isEmpty()) {
                return facts.activeInstructionMessageKey();
            }
            TaskFailure failure = view.failure();
            if (failure != null && !failure.messageKey().trim().isEmpty()) {
                return failure.messageKey();
            }
        }
        return fallback;
    }

    private static Severity severity(TaskBlockKind kind) {
        return switch (kind) {
            case NEEDS_ATTENTION -> Severity.ERROR;
            case WAITING_PLAYER, EMERGENCY_STOPPED, RECOVERING, STALLED -> Severity.WARN;
            default -> Severity.INFO;
        };
    }

    private static boolean requiresPlayerAction(TaskBlockKind kind) {
        return switch (kind) {
            case NOT_STARTED, WAITING_PLAYER, PAUSED, EMERGENCY_STOPPED, NEEDS_ATTENTION, STALLED -> true;
            default -> false;
        };
    }

    private static List<DiagnosticAction> actions(TaskBlockKind kind, TaskView view) {
        List<TaskAction> choices = switch (kind) {
            case NOT_STARTED -> List.of(TaskAction.START, TaskAction.CANCEL);
            case QUEUED, WAITING_TURN, WAITING_TIMED, WAITING_EXTERNAL, WAITING_CHILD,
                    WAITING_PLAYER, STALLED -> List.of(TaskAction.PAUSE, TaskAction.CANCEL);
            case PAUSED -> List.of(TaskAction.RESUME, TaskAction.CANCEL);
            case EMERGENCY_STOPPED -> List.of(TaskAction.CANCEL);
            case NEEDS_ATTENTION -> List.of(TaskAction.ACKNOWLEDGE, TaskAction.CANCEL);
            case RECOVERING -> List.of();
        };
        List<DiagnosticAction> result = new ArrayList<>(choices.size());
        for (TaskAction action : choices) {
            result.add(TaskDiagCommands.action(action, view.id(), action == TaskAction.CANCEL));
        }
        return List.copyOf(result);
    }

    private static List<DiagnosticField> assembleEvidence(TaskView view, TaskDiagnosticFacts facts) {
        Map<String, DiagnosticField> byKey = new LinkedHashMap<>();
        addBuiltin(byKey, "task.state", view.state().name());
        addBuiltin(byKey, "task.kind", view.spec().kind().id());
        addBuiltin(byKey, "task.sinceTick", Long.toString(facts.stateSinceTick()));
        addBuiltin(byKey, "progress.done", Integer.toString(view.progress().done()));
        addBuiltin(byKey, "progress.total", Integer.toString(view.progress().total()));
        addBuiltin(byKey, "progress.lastTick", Long.toString(facts.lastProgressTick()));
        if (!view.progress().detailKey().isEmpty()) {
            addBuiltin(byKey, "progress.detail", view.progress().detailKey());
        }
        if (facts.queueAhead() > 0) {
            addBuiltin(byKey, "task.queueAhead", Integer.toString(facts.queueAhead()));
        }
        if (facts.controlOwner() != null) {
            addBuiltin(byKey, "control.owner", facts.controlOwner().name());
        }
        if (facts.activeInstructionStatus() != null) {
            addBuiltin(byKey, "instruction.status", facts.activeInstructionStatus().name());
            if (!facts.activeInstructionCode().isEmpty()) {
                addBuiltin(byKey, "instruction.code", facts.activeInstructionCode());
            }
        }
        if (facts.awaitReasonKey() != null && !facts.awaitReasonKey().trim().isEmpty()) {
            addBuiltin(byKey, "await.reason", facts.awaitReasonKey());
        }
        if (facts.awaitWakeAtTick() > 0L) {
            addBuiltin(byKey, "await.wakeAtTick", Long.toString(facts.awaitWakeAtTick()));
        }
        if (facts.recovery() != null) {
            addBuiltin(byKey, "recovery.unconfirmed",
                    Integer.toString(facts.recovery().unconfirmedInstructions().size()));
        }
        if (view.failure() != null) {
            addBuiltin(byKey, "failure.code", view.failure().code());
        }
        append(byKey, facts.activeInstructionEvidence());
        append(byKey, facts.extraEvidence());
        return List.copyOf(byKey.values());
    }

    private static void addBuiltin(Map<String, DiagnosticField> fields, String key, String value) {
        if (fields.size() >= MAX_FIELDS || fields.containsKey(key)) {
            return;
        }
        fields.put(key, new DiagnosticField(key, FIELD_PREFIX + key, value, false));
    }

    private static void append(Map<String, DiagnosticField> fields, List<DiagnosticField> extras) {
        for (DiagnosticField field : extras) {
            if (fields.size() >= MAX_FIELDS) {
                return;
            }
            if (!fields.containsKey(field.key())) {
                fields.put(field.key(), field);
            }
        }
    }
}
