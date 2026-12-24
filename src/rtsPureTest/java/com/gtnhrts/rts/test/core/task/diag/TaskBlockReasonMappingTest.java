package com.gtnhrts.rts.test.core.task.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.diag.DiagnosticField;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.core.task.diag.TaskBlockKind;
import com.gtnhrts.rts.core.task.diag.TaskBlockReason;
import com.gtnhrts.rts.core.task.diag.TaskDiagPolicy;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticAssembler;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticFacts;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticReport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class TaskBlockReasonMappingTest {

    static final TaskId ID = TaskId.parse("00000000-0000-0000-0000-000000000231");
    static final TaskId CHILD = TaskId.parse("00000000-0000-0000-0000-000000000232");
    static final InstructionId INSTRUCTION = InstructionId.parse("00000000-0000-0000-0000-000000000233");
    static final TaskDiagPolicy POLICY = new TaskDiagPolicy(100);
    static final TaskDiagnosticAssembler ASSEMBLER = new TaskDiagnosticAssembler();

    static TaskView view(TaskState state) {
        return new TaskView(ID, new TaskSpec(TaskKind.of("core.test"), "rts.core.test.title", null, Map.of()),
                state, new TaskProgress(2, 10, "rts.core.test.detail"), 7, null, List.of(), null);
    }

    static TaskDiagnosticFacts facts(long tick) {
        return facts(tick, ControlOwner.AUTO, 0, false, null, List.of(), null, 0L, null, List.of());
    }

    static TaskDiagnosticFacts facts(long tick, ControlOwner owner, int queueAhead, boolean gateBusy,
            InstructionStatus status, List<DiagnosticField> activeEvidence, String awaitReason,
            long wakeAt, RecoveryReport recovery, List<DiagnosticField> extra) {
        return new TaskDiagnosticFacts(tick, Math.max(0L, tick - 5L), Math.max(0L, tick - 2L), owner,
                queueAhead, gateBusy, status, status == null ? "" : "RTS-CORE-009",
                status == null ? "" : "rts.core.action.uncertain", activeEvidence, awaitReason, wakeAt,
                recovery, extra);
    }

    static TaskView with(TaskView base, TaskState state, TaskFailure failure, List<TaskId> children,
            InstructionId active) {
        return new TaskView(base.id(), base.spec(), state, base.progress(), base.revision(), failure,
                children, active);
    }

    private static TaskDiagnosticReport assemble(TaskView view, TaskDiagnosticFacts facts) {
        TaskDiagnosticReport report = ASSEMBLER.assemble(view, facts, POLICY);
        assertEquals(view.id(), report.taskId());
        assertEquals(view.revision(), report.revision());
        assertEquals(view.state(), report.state());
        assertEquals(facts.observedAtTick(), report.observedAtTick());
        return report;
    }

    @Test
    void draftYieldsNotStartedWithStartAndCancelWithoutMutatingInputs() {
        TaskView view = view(TaskState.DRAFT);
        TaskDiagnosticFacts facts = facts(20L);
        String before = view.toString() + facts;
        TaskDiagnosticReport report = assemble(view, facts);
        TaskBlockReason reason = report.blockingReason();
        assertEquals(TaskBlockKind.NOT_STARTED, reason.kind());
        assertEquals("RTS-TASK-001", reason.reasonCode());
        assertEquals("rts.core.taskdiag.reason.not_started", reason.messageKey());
        assertEquals(Severity.INFO, reason.severity());
        assertEquals(15L, reason.sinceTick());
        assertTrue(reason.requiresPlayerAction());
        assertEquals(List.of("task.start", "task.cancel"),
                reason.suggestedActions().stream().map(action -> action.commandType()).toList());
        assertFalse(reason.suggestedActions().get(0).requiresConfirm());
        assertTrue(reason.suggestedActions().get(1).requiresConfirm());
        assertEquals(1, report.diagnosticViews().size());
        assertEquals("taskdiag:" + ID.canonical() + ":RTS-TASK-001", report.diagnosticViews().get(0).id());
        assertEquals(before, view.toString() + facts);
        assertEquals(TaskState.DRAFT, view.state());
        assertEquals(7L, view.revision());
    }

    @Test
    void queueAheadProducesQueuedInfoAndQueueEvidence() {
        TaskView view = view(TaskState.READY);
        TaskDiagnosticReport report = assemble(view, facts(20L, ControlOwner.AUTO, 3, false, null,
                List.of(), null, 0L, null, List.of()));
        TaskBlockReason reason = report.blockingReason();
        assertEquals(TaskBlockKind.QUEUED, reason.kind());
        assertEquals("RTS-TASK-002", reason.reasonCode());
        assertEquals(Severity.INFO, reason.severity());
        assertFalse(reason.requiresPlayerAction());
        assertEquals(List.of("task.pause", "task.cancel"),
                reason.suggestedActions().stream().map(action -> action.commandType()).toList());
        assertEquals("3", fieldValue(reason, "task.queueAhead"));
        assertNull(fieldValue(reason, "task.somethingElse"));
        assertEquals(18L, report.progress().lastProgressTick());
    }

    @Test
    void runningWithRunInstructionHasNoBlockingReasonEvenPastStallThreshold() {
        TaskView base = view(TaskState.RUNNING);
        TaskView view = with(base, TaskState.RUNNING, null, List.of(), INSTRUCTION);
        TaskDiagnosticFacts facts = new TaskDiagnosticFacts(1000L, 1L, 0L, ControlOwner.AUTO, 0,
                false, InstructionStatus.RUN, "RTS-CORE-006", "rts.core.action.running",
                List.of(new DiagnosticField("instruction.evidence", "rts.test.evidence", "proof", false)),
                null, 0L, null, List.of());
        TaskDiagnosticReport report = assemble(view, facts);
        assertTrue(report.blockingReasonOptional().isEmpty());
        assertNull(report.blockingReason());
        assertEquals(List.of(), report.diagnosticViews());
        assertEquals(2, report.progress().done());
        assertEquals(10, report.progress().total());
        assertEquals(0L, report.progress().lastProgressTick());
        assertFalse(report.progress().stalled());
    }

    @Test
    void waitingTimedPrefersAwaitReasonKeyAndShowsWakeTickEvidence() {
        TaskView view = view(TaskState.WAITING);
        TaskDiagnosticFacts facts = facts(30L, ControlOwner.AUTO, 0, false, null, List.of(),
                "rts.test.awaitWeather", 80L, null, List.of());
        TaskBlockReason reason = assemble(view, facts).blockingReason();
        assertEquals(TaskBlockKind.WAITING_TIMED, reason.kind());
        assertEquals("RTS-TASK-004", reason.reasonCode());
        assertEquals("rts.test.awaitWeather", reason.messageKey());
        assertEquals(Severity.INFO, reason.severity());
        assertFalse(reason.requiresPlayerAction());
        assertEquals("rts.test.awaitWeather", fieldValue(reason, "await.reason"));
        assertEquals("80", fieldValue(reason, "await.wakeAtTick"));
        assertEquals(List.of("task.pause", "task.cancel"),
                reason.suggestedActions().stream().map(action -> action.commandType()).toList());
    }

    @Test
    void waitingWithoutTimedWakeOrChildrenIsExternal() {
        TaskBlockReason reason = assemble(view(TaskState.WAITING), facts(30L)).blockingReason();
        assertEquals(TaskBlockKind.WAITING_EXTERNAL, reason.kind());
        assertEquals("RTS-TASK-005", reason.reasonCode());
        assertEquals("rts.core.taskdiag.reason.waiting_external", reason.messageKey());
        assertNull(fieldValue(reason, "await.wakeAtTick"));
    }

    @Test
    void waitingParentWithChildTasksIsWaitingChild() {
        TaskView view = with(view(TaskState.WAITING), TaskState.WAITING, null, List.of(CHILD), null);
        TaskDiagnosticFacts facts = facts(30L, ControlOwner.AUTO, 0, false, null, List.of(),
                null, 0L, null, List.of());
        TaskBlockReason reason = assemble(view, facts).blockingReason();
        assertEquals(TaskBlockKind.WAITING_CHILD, reason.kind());
        assertEquals("RTS-TASK-006", reason.reasonCode());
        assertEquals("rts.core.taskdiag.reason.waiting_child", reason.messageKey());
        assertEquals(List.of(CHILD), view.children());
        assertNull(fieldValue(reason, "await.wakeAtTick"));
    }

    @Test
    void playerOwnershipOnRunningTaskIsWaitingPlayerWarnInsteadOfStalled() {
        TaskView view = view(TaskState.RUNNING);
        TaskDiagnosticFacts facts = new TaskDiagnosticFacts(1000L, 1L, 0L, ControlOwner.PLAYER, 0,
                false, null, "", "", List.of(), null, 0L, null, List.of());
        TaskBlockReason reason = assemble(view, facts).blockingReason();
        assertEquals(TaskBlockKind.WAITING_PLAYER, reason.kind());
        assertEquals("RTS-TASK-007", reason.reasonCode());
        assertEquals(Severity.WARN, reason.severity());
        assertTrue(reason.requiresPlayerAction());
        assertEquals("PLAYER", fieldValue(reason, "control.owner"));
        assertEquals("rts.core.taskdiag.reason.waiting_player", reason.messageKey());
    }

    @Test
    void emergencyStopOutranksPausedAndOnlyOffersCancel() {
        TaskView paused = with(view(TaskState.PAUSED), TaskState.PAUSED, null, List.of(), null);
        TaskDiagnosticFacts facts = new TaskDiagnosticFacts(20L, 15L, 18L, ControlOwner.STOPPED, 0,
                false, null, "", "", List.of(), null, 0L, null, List.of());
        TaskBlockReason reason = assemble(paused, facts).blockingReason();
        assertEquals(TaskBlockKind.EMERGENCY_STOPPED, reason.kind());
        assertEquals("RTS-TASK-009", reason.reasonCode());
        assertEquals(Severity.WARN, reason.severity());
        assertTrue(reason.requiresPlayerAction());
        assertEquals(1, reason.suggestedActions().size());
        assertEquals("task.cancel", reason.suggestedActions().get(0).commandType());
        assertTrue(reason.suggestedActions().get(0).requiresConfirm());
    }

    @Test
    void explicitPauseOutranksPlayerOwnershipAndOffersResume() {
        TaskView view = view(TaskState.PAUSED);
        TaskDiagnosticFacts facts = new TaskDiagnosticFacts(20L, 15L, 18L, ControlOwner.PLAYER, 0,
                false, null, "", "", List.of(), null, 0L, null, List.of());
        TaskBlockReason reason = assemble(view, facts).blockingReason();
        assertEquals(TaskBlockKind.PAUSED, reason.kind());
        assertEquals("RTS-TASK-008", reason.reasonCode());
        assertEquals(Severity.INFO, reason.severity());
        assertTrue(reason.requiresPlayerAction());
        assertEquals(List.of("task.resume", "task.cancel"),
                reason.suggestedActions().stream().map(action -> action.commandType()).toList());
    }

    @Test
    void uncertainInstructionNeedsAttentionAndPrefersInstructionMessageKey() {
        TaskFailure failure = new TaskFailure("RTS-TEST-012", "rts.test.needsAttention", Map.of(), false);
        TaskView view = with(view(TaskState.NEEDS_ATTENTION), TaskState.NEEDS_ATTENTION, failure,
                List.of(CHILD), INSTRUCTION);
        TaskDiagnosticFacts facts = new TaskDiagnosticFacts(20L, 16L, 17L, ControlOwner.STOPPED, 0,
                false, InstructionStatus.UNCERTAIN, "RTS-CORE-009", "rts.core.action.uncertain.timeout",
                List.of(new DiagnosticField("instruction.evidence", "rts.test.evidence", "stable-proof", false)),
                null, 0L, null, List.of());
        TaskBlockReason reason = assemble(view, facts).blockingReason();
        assertEquals(TaskBlockKind.NEEDS_ATTENTION, reason.kind());
        assertEquals("RTS-TASK-010", reason.reasonCode());
        assertEquals(Severity.ERROR, reason.severity());
        assertTrue(reason.requiresPlayerAction());
        assertEquals("rts.core.action.uncertain.timeout", reason.messageKey());
        assertEquals("UNCERTAIN", fieldValue(reason, "instruction.status"));
        assertEquals("RTS-CORE-009", fieldValue(reason, "instruction.code"));
        assertEquals("RTS-TEST-012", fieldValue(reason, "failure.code"));
        assertEquals("stable-proof", fieldValue(reason, "instruction.evidence"));
        assertEquals("STOPPED", fieldValue(reason, "control.owner"));
        assertEquals(List.of("task.acknowledge", "task.cancel"),
                reason.suggestedActions().stream().map(action -> action.commandType()).toList());
    }

    @Test
    void recoveringShowsUnconfirmedCountWithoutSuggestedActions() {
        RecoveryReport recovery = new RecoveryReport(19L, List.of(), List.of(),
                List.of(INSTRUCTION, InstructionId.parse("00000000-0000-0000-0000-000000000234")), List.of());
        TaskView view = with(view(TaskState.RECOVERING), TaskState.RECOVERING, null, List.of(), null);
        TaskDiagnosticFacts facts = facts(20L, ControlOwner.AUTO, 0, false, null, List.of(),
                null, 0L, recovery, List.of());
        TaskBlockReason reason = assemble(view, facts).blockingReason();
        assertEquals(TaskBlockKind.RECOVERING, reason.kind());
        assertEquals("RTS-TASK-011", reason.reasonCode());
        assertEquals("rts.core.taskdiag.reason.recovering", reason.messageKey());
        assertEquals(Severity.WARN, reason.severity());
        assertFalse(reason.requiresPlayerAction());
        assertEquals(List.of(), reason.suggestedActions());
        assertEquals("2", fieldValue(reason, "recovery.unconfirmed"));
    }

    static String fieldValue(TaskBlockReason reason, String key) {
        return reason.evidence().stream().filter(field -> field.key().equals(key))
                .map(DiagnosticField::value).findFirst().orElse(null);
    }
}
