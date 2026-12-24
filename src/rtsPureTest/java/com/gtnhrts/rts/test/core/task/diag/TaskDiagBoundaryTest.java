package com.gtnhrts.rts.test.core.task.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.diag.DiagnosticAction;
import com.gtnhrts.rts.api.diag.DiagnosticField;
import com.gtnhrts.rts.api.diag.DiagnosticView;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.core.task.diag.TaskBlockKind;
import com.gtnhrts.rts.core.task.diag.TaskBlockReason;
import com.gtnhrts.rts.core.task.diag.TaskDiagCommands;
import com.gtnhrts.rts.core.task.diag.TaskDiagPolicy;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticAssembler;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticFacts;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticReport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class TaskDiagBoundaryTest {

    private static final TaskDiagnosticAssembler ASSEMBLER = new TaskDiagnosticAssembler();
    private static final TaskDiagPolicy POLICY = TaskDiagPolicy.defaults();
    private static final DiagnosticField PROOF =
            new DiagnosticField("instruction.evidence", "rts.test.field.proof", "stable", false);
    private static final RecoveryReport RECOVERY =
            new RecoveryReport(19L, List.of(), List.of(), List.of(), List.of());

    private static TaskDiagnosticFacts facts(long observed, long since, long last, int queue, long wake,
            InstructionStatus status, String code, String message, List<DiagnosticField> activeEvidence,
            RecoveryReport recovery, List<DiagnosticField> extra) {
        return new TaskDiagnosticFacts(observed, since, last, ControlOwner.AUTO, queue, false, status,
                code, message, activeEvidence, null, wake, recovery, extra);
    }

    private static TaskDiagnosticFacts valid() {
        return facts(20L, 15L, 18L, 0, 0L, null, "", "", List.of(), null, List.of());
    }

    @Test
    void commandsMapOnlyExistingTaskActionsAndEnforceTheConfirmFlag() {
        TaskId id = TaskBlockReasonMappingTest.ID;
        assertEquals("task.start", TaskDiagCommands.START);
        assertEquals("task.pause", TaskDiagCommands.PAUSE);
        assertEquals("task.resume", TaskDiagCommands.RESUME);
        assertEquals("task.cancel", TaskDiagCommands.CANCEL);
        assertEquals("task.acknowledge", TaskDiagCommands.ACKNOWLEDGE);
        for (TaskAction action : List.of(TaskAction.START, TaskAction.PAUSE, TaskAction.RESUME,
                TaskAction.ACKNOWLEDGE)) {
            DiagnosticAction mapped = TaskDiagCommands.action(action, id, false);
            assertEquals(mapped.commandType(), mapped.id());
            assertEquals("task." + action.name().toLowerCase(java.util.Locale.ROOT), mapped.commandType());
            assertEquals("rts.core.taskdiag.action." + action.name().toLowerCase(java.util.Locale.ROOT),
                    mapped.labelKey());
            assertEquals(id.canonical(), mapped.target());
            assertFalse(mapped.requiresConfirm());
            assertThrows(IllegalArgumentException.class, () -> TaskDiagCommands.action(action, id, true));
        }
        DiagnosticAction cancel = TaskDiagCommands.action(TaskAction.CANCEL, id, true);
        assertEquals(TaskDiagCommands.CANCEL, cancel.id());
        assertEquals(TaskDiagCommands.CANCEL, cancel.commandType());
        assertEquals("rts.core.taskdiag.action.cancel", cancel.labelKey());
        assertEquals(id.canonical(), cancel.target());
        assertTrue(cancel.requiresConfirm());
        assertThrows(IllegalArgumentException.class, () -> TaskDiagCommands.action(TaskAction.CANCEL, id, false));
        assertThrows(IllegalArgumentException.class, () -> TaskDiagCommands.action(TaskAction.CREATE, id, false));
        assertThrows(IllegalArgumentException.class, () -> TaskDiagCommands.action(TaskAction.REORDER, id, false));
        assertThrows(NullPointerException.class, () -> TaskDiagCommands.action(null, id, false));
        assertThrows(NullPointerException.class, () -> TaskDiagCommands.action(TaskAction.START, null, false));
    }

    @Test
    void malformedFactsAreRejectedAtTheRecordBoundary() {
        assertThrows(IllegalArgumentException.class, () -> facts(-1L, 0L, 0L, 0, 0L, null, "", "", List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, -1L, 0L, 0, 0L, null, "", "", List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, -1L, 0, 0L, null, "", "", List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 11L, 0L, 0, 0L, null, "", "", List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 11L, 0, 0L, null, "", "", List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, -1, 0L, null, "", "", List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, 0, -1L, null, "", "", List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, 0, 0L, null, "RTS-CORE-006", "", List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, 0, 0L, null, "", "rts.core.action.running", List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, 0, 0L, null, "", "", List.of(PROOF), null, List.of()));
        assertThrows(NullPointerException.class, () -> facts(10L, 0L, 0L, 0, 0L, null, "", "", null, null, List.of()));
        assertThrows(NullPointerException.class, () -> facts(10L, 0L, 0L, 0, 0L, null, "", "", List.of(), null, null));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, 0, 0L, null, "", "", List.of(), null, java.util.Arrays.asList((DiagnosticField) null)));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, 0, 0L, InstructionStatus.RUN, "RTS-CORE-006", "rts.core.action.running", java.util.Arrays.asList((DiagnosticField) null), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, 0, 0L, null, "", "", List.of(), null, List.of(new DiagnosticField("", "rts.test.label", "v", false))));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, 0, 0L, InstructionStatus.RUN, "RTS-CORE-006", "rts.core.action.running", List.of(new DiagnosticField(" ", "rts.test.label", "v", false)), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, 0, 0L, null, "", "", List.of(), new RecoveryReport(11L, List.of(), List.of(), List.of(), List.of()), List.of()));
        assertThrows(IllegalArgumentException.class, () -> facts(10L, 0L, 0L, 0, 0L, null, "", "", List.of(), new RecoveryReport(-1L, List.of(), List.of(), List.of(), List.of()), List.of()));
    }

    @Test
    void assemblerRejectsInstructionFactsThatDisagreeWithTheTaskView() {
        TaskView running = TaskBlockReasonMappingTest.view(TaskState.RUNNING);
        TaskDiagnosticFacts statusButNoViewInstruction = facts(20L, 15L, 18L, 0, 0L, InstructionStatus.RUN,
                "RTS-CORE-006", "rts.core.action.running", List.of(), null, List.of());
        assertThrows(IllegalArgumentException.class, () -> ASSEMBLER.assemble(running, statusButNoViewInstruction, POLICY));
        TaskView active = TaskBlockReasonMappingTest.with(running, TaskState.RUNNING, null, List.of(),
                TaskBlockReasonMappingTest.INSTRUCTION);
        assertThrows(IllegalArgumentException.class, () -> ASSEMBLER.assemble(active, valid(), POLICY));
        assertThrows(NullPointerException.class, () -> ASSEMBLER.assemble(null, valid(), POLICY));
        assertThrows(NullPointerException.class, () -> ASSEMBLER.assemble(running, null, POLICY));
        assertThrows(NullPointerException.class, () -> ASSEMBLER.assemble(running, valid(), null));
        assertThrows(NullPointerException.class, () -> ASSEMBLER.toDiagnosticView(running, null, 20L));
    }

    @Test
    void recordsDefensivelyCopyCollectionsAndExposeNoMutableState() {
        DiagnosticField proof = new DiagnosticField("a.proof", "rts.test.label", "v", false);
        List<DiagnosticField> active = new ArrayList<>(List.of(proof));
        List<DiagnosticField> extra = new ArrayList<>(List.of(new DiagnosticField("b.extra", "rts.test.label", "w", false)));
        TaskDiagnosticFacts facts = facts(20L, 15L, 18L, 0, 0L, InstructionStatus.RUN, "RTS-CORE-006",
                "rts.core.action.running", active, null, extra);
        active.add(proof);
        extra.clear();
        assertEquals(List.of(proof), facts.activeInstructionEvidence());
        assertEquals(1, facts.extraEvidence().size());
        assertThrows(UnsupportedOperationException.class, () -> facts.extraEvidence().clear());
        assertNotSame(active, facts.activeInstructionEvidence());
        List<DiagnosticField> mutableEvidence = new ArrayList<>(List.of(proof));
        List<DiagnosticAction> mutableActions = new ArrayList<>();
        TaskBlockReason reason = new TaskBlockReason(TaskBlockKind.QUEUED, "RTS-TASK-002",
                "rts.core.taskdiag.reason.queued", Severity.INFO, 1L, false, mutableEvidence, mutableActions);
        mutableEvidence.clear();
        DiagnosticAction action = TaskDiagCommands.action(TaskAction.PAUSE, TaskBlockReasonMappingTest.ID, false);
        mutableActions.add(action);
        assertEquals(1, reason.evidence().size());
        assertEquals(List.of(), reason.suggestedActions());
        assertThrows(UnsupportedOperationException.class, () -> reason.evidence().clear());
        assertThrows(UnsupportedOperationException.class, () -> reason.suggestedActions().add(action));
        assertThrows(IllegalArgumentException.class, () -> new TaskBlockReason(TaskBlockKind.QUEUED,
                "RTS-CORE-009", "rts.core.taskdiag.reason.queued", Severity.INFO, 1L, false, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new TaskBlockReason(TaskBlockKind.QUEUED,
                "RTS-TASK-002", "", Severity.INFO, 1L, false, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new TaskBlockReason(TaskBlockKind.QUEUED,
                "RTS-TASK-002", "rts.core.taskdiag.reason.queued", Severity.INFO, -1L, false, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new TaskBlockReason(TaskBlockKind.QUEUED,
                "RTS-TASK-002", "rts.core.taskdiag.reason.queued", Severity.INFO, 1L, false,
                java.util.Arrays.asList((DiagnosticField) null), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new TaskBlockReason(TaskBlockKind.QUEUED,
                "RTS-TASK-002", "rts.core.taskdiag.reason.queued", Severity.INFO, 1L, false,
                List.of(), java.util.Arrays.asList((DiagnosticAction) null)));
    }

    @Test
    void reportRejectsMismatchedViewsAndEmptyNonEmptyInvariantBreaks() {
        TaskView view = TaskBlockReasonMappingTest.view(TaskState.DRAFT);
        TaskDiagnosticReport good = ASSEMBLER.assemble(view, valid(), POLICY);
        assertEquals(Optional.of(good.blockingReason()), good.blockingReasonOptional());
        DiagnosticView diagnostic = good.diagnosticViews().get(0);
        assertTrue(good.blockingReasonOptional().isPresent());
        assertThrows(IllegalArgumentException.class, () -> new TaskDiagnosticReport(good.taskId(), good.revision(),
                good.state(), good.progress(), null, List.of(diagnostic), good.observedAtTick()));
        assertThrows(IllegalArgumentException.class, () -> new TaskDiagnosticReport(good.taskId(), good.revision(),
                good.state(), good.progress(), good.blockingReason(), List.of(), good.observedAtTick()));
        TaskBlockReason different = new TaskBlockReason(TaskBlockKind.QUEUED, "RTS-TASK-002",
                "rts.core.taskdiag.reason.queued", Severity.INFO, good.blockingReason().sinceTick(), false,
                good.blockingReason().evidence(), good.blockingReason().suggestedActions());
        assertThrows(IllegalArgumentException.class, () -> new TaskDiagnosticReport(good.taskId(), good.revision(),
                good.state(), good.progress(), different, List.of(diagnostic), good.observedAtTick()));
        TaskDiagnosticReport terminal = ASSEMBLER.assemble(
                TaskBlockReasonMappingTest.with(view, TaskState.COMPLETED, null, List.of(), null), valid(), POLICY);
        assertTrue(terminal.blockingReasonOptional().isEmpty());
        assertFalse(terminal.blockingReasonOptional().isPresent());
    }

    @Test
    void statelessAssemblerAlternatesInputsDeterministicallyWithoutLeakingState() {
        TaskView draft = TaskBlockReasonMappingTest.view(TaskState.DRAFT);
        TaskView paused = TaskBlockReasonMappingTest.view(TaskState.PAUSED);
        TaskDiagnosticReport firstDraft = ASSEMBLER.assemble(draft, valid(), POLICY);
        TaskDiagnosticReport firstPaused = ASSEMBLER.assemble(paused, valid(), POLICY);
        TaskDiagnosticReport secondDraft = new TaskDiagnosticAssembler().assemble(draft, valid(), TaskDiagPolicy.defaults());
        assertEquals(firstDraft, secondDraft);
        assertEquals(TaskBlockKind.NOT_STARTED, firstDraft.blockingReason().kind());
        assertEquals(TaskBlockKind.PAUSED, firstPaused.blockingReason().kind());
        assertEquals(Severity.INFO, firstDraft.diagnosticViews().get(0).severity());
        assertEquals(TaskState.DRAFT, draft.state());
        assertEquals(TaskState.PAUSED, paused.state());
        assertEquals(7L, draft.revision());
        assertEquals("rts.core.test.detail", firstDraft.progress().detailKey());
    }

}
