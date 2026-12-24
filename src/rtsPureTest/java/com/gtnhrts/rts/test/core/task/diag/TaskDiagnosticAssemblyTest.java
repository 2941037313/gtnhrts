package com.gtnhrts.rts.test.core.task.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.diag.DiagnosticAction;
import com.gtnhrts.rts.api.diag.DiagnosticField;
import com.gtnhrts.rts.api.diag.DiagnosticView;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.core.task.diag.TaskBlockKind;
import com.gtnhrts.rts.core.task.diag.TaskBlockReason;
import com.gtnhrts.rts.core.task.diag.TaskDiagPolicy;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticAssembler;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticFacts;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticReport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class TaskDiagnosticAssemblyTest {

    private static final TaskDiagnosticAssembler ASSEMBLER = new TaskDiagnosticAssembler();
    private static final TaskDiagPolicy POLICY = new TaskDiagPolicy(100);

    private static DiagnosticField field(String key, String value, boolean sensitive) {
        return new DiagnosticField(key, "rts.test.field." + key.replace('.', '_'), value, sensitive);
    }

    private static List<String> keys(TaskBlockReason reason) {
        return reason.evidence().stream().map(DiagnosticField::key).toList();
    }

    private static String value(TaskBlockReason reason, String key) {
        return reason.evidence().stream().filter(field -> field.key().equals(key))
                .map(DiagnosticField::value).findFirst().orElse(null);
    }

    @Test
    void needsAttentionViewAssemblesBuiltinsThenActiveAndExtraEvidenceInFixedOrder() {
        TaskFailure failure = new TaskFailure("RTS-TEST-010", "rts.test.failure.attention", Map.of(), false);
        TaskView view = new TaskView(TaskBlockReasonMappingTest.ID,
                new TaskSpecFixture().spec(), TaskState.NEEDS_ATTENTION,
                new TaskProgress(4, 9, "rts.test.detail.attention"), 11, failure,
                List.of(TaskBlockReasonMappingTest.CHILD), TaskBlockReasonMappingTest.INSTRUCTION);
        RecoveryReport recovery = new RecoveryReport(49L, List.of(), List.of(),
                List.of(TaskBlockReasonMappingTest.INSTRUCTION,
                        com.gtnhrts.rts.api.core.InstructionId.parse("00000000-0000-0000-0000-000000000234")), List.of());
        TaskDiagnosticFacts facts = new TaskDiagnosticFacts(50L, 41L, 32L, ControlOwner.PLAYER, 2, false,
                InstructionStatus.UNCERTAIN, "RTS-CORE-009", "rts.core.action.uncertain.timeout",
                List.of(field("task.state", "forged", true),
                        field("instruction.evidence", "stable-proof", true)),
                "rts.test.awaitingHuman", 80L, recovery,
                List.of(field("failure.code", "RTS-FORGED-999", false),
                        field("extra.first", "one", false),
                        field("extra.first", "duplicate-ignored", true),
                        field("extra.second", "two", false)));
        String snapshot = view.toString() + facts;
        TaskDiagnosticReport report = ASSEMBLER.assemble(view, facts, POLICY);
        TaskBlockReason reason = report.blockingReason();
        assertEquals(TaskBlockKind.NEEDS_ATTENTION, reason.kind());
        assertEquals("rts.core.action.uncertain.timeout", reason.messageKey());
        assertEquals(List.of("task.state", "task.kind", "task.sinceTick", "progress.done",
                "progress.total", "progress.lastTick", "progress.detail", "task.queueAhead",
                "control.owner", "instruction.status", "instruction.code", "await.reason",
                "await.wakeAtTick", "recovery.unconfirmed", "failure.code", "instruction.evidence",
                "extra.first", "extra.second"), keys(reason));
        assertEquals("NEEDS_ATTENTION", value(reason, "task.state"));
        assertEquals("core.test", value(reason, "task.kind"));
        assertEquals("41", value(reason, "task.sinceTick"));
        assertEquals("4", value(reason, "progress.done"));
        assertEquals("9", value(reason, "progress.total"));
        assertEquals("32", value(reason, "progress.lastTick"));
        assertEquals("rts.test.detail.attention", value(reason, "progress.detail"));
        assertEquals("2", value(reason, "task.queueAhead"));
        assertEquals("PLAYER", value(reason, "control.owner"));
        assertEquals("UNCERTAIN", value(reason, "instruction.status"));
        assertEquals("RTS-CORE-009", value(reason, "instruction.code"));
        assertEquals("rts.test.awaitingHuman", value(reason, "await.reason"));
        assertEquals("80", value(reason, "await.wakeAtTick"));
        assertEquals("2", value(reason, "recovery.unconfirmed"));
        assertEquals("RTS-TEST-010", value(reason, "failure.code"));
        assertEquals("stable-proof", value(reason, "instruction.evidence"));
        assertEquals("one", value(reason, "extra.first"));
        assertEquals("two", value(reason, "extra.second"));
        DiagnosticField builtin = reason.evidence().get(0);
        assertEquals("rts.core.taskdiag.field.task.state", builtin.labelKey());
        assertFalse(builtin.sensitive());
        DiagnosticField active = reason.evidence().get(15);
        assertEquals("rts.test.field.instruction_evidence", active.labelKey());
        assertTrue(active.sensitive());
        DiagnosticField extra = reason.evidence().get(16);
        assertEquals("rts.test.field.extra_first", extra.labelKey());
        assertFalse(extra.sensitive());
        assertEquals(List.of("task.acknowledge", "task.cancel"),
                reason.suggestedActions().stream().map(DiagnosticAction::commandType).toList());
        assertEquals("task.acknowledge", reason.suggestedActions().get(0).id());
        assertEquals("rts.core.taskdiag.action.acknowledge", reason.suggestedActions().get(0).labelKey());
        assertEquals(TaskBlockReasonMappingTest.ID.canonical(), reason.suggestedActions().get(0).target());
        DiagnosticView diagnostic = report.diagnosticViews().get(0);
        assertEquals("taskdiag:" + TaskBlockReasonMappingTest.ID.canonical() + ":RTS-TASK-010", diagnostic.id());
        assertEquals("RTS-TASK-010", diagnostic.reasonCode());
        assertEquals(TaskBlockReasonMappingTest.ID.canonical(), diagnostic.taskId());
        assertEquals(Severity.ERROR, diagnostic.severity());
        assertEquals("rts.core.action.uncertain.timeout", diagnostic.titleKey());
        assertEquals(reason.evidence(), diagnostic.fields());
        assertEquals(reason.suggestedActions(), diagnostic.actions());
        assertTrue(diagnostic.sensitiveHidden());
        assertNull(diagnostic.exportRef());
        assertEquals(snapshot, view.toString() + facts);
        assertEquals(report, ASSEMBLER.assemble(view, facts, POLICY));
        assertEquals(report.hashCode(), ASSEMBLER.assemble(view, facts, POLICY).hashCode());
    }

    @Test
    void duplicateBuiltinKeysKeepTheFirstBuiltinAndNeverAdoptSensitiveFlag() {
        TaskView view = TaskBlockReasonMappingTest.view(TaskState.READY);
        TaskDiagnosticFacts facts = new TaskDiagnosticFacts(20L, 15L, 18L, ControlOwner.AUTO, 0, false,
                null, "", "", List.of(), null, 0L, null,
                List.of(field("task.state", "fake", true), field("progress.done", "999", true),
                        field("x.extra", "kept", false)));
        TaskDiagnosticReport report = ASSEMBLER.assemble(view, facts, POLICY);
        TaskBlockReason reason = report.blockingReason();
        assertEquals(TaskBlockKind.QUEUED, reason.kind());
        assertEquals("READY", value(reason, "task.state"));
        assertEquals("2", value(reason, "progress.done"));
        assertEquals("kept", value(reason, "x.extra"));
        assertEquals(1, keys(reason).stream().filter("task.state"::equals).count());
        assertFalse(reasonableField(reason, "task.state").sensitive());
        assertFalse(report.diagnosticViews().get(0).sensitiveHidden());
        assertEquals(List.of(), new ArrayList<>(report.blockingReason().evidence()).subList(0, 0));
    }

    @Test
    void moreThan32EvidenceFieldsAreTruncatedInOrderWithoutThrowing() {
        TaskView view = TaskBlockReasonMappingTest.view(TaskState.RUNNING);
        List<DiagnosticField> extras = new ArrayList<>();
        extras.add(field("task.kind", "forged", false));
        for (int i = 0; i < 40; i++) {
            extras.add(field("x." + i, "v" + i, i == 30));
        }
        TaskDiagnosticFacts facts = new TaskDiagnosticFacts(20L, 15L, 18L, ControlOwner.AUTO, 0, true,
                null, "", "", List.of(), null, 0L, null, extras);
        TaskDiagnosticReport report = ASSEMBLER.assemble(view, facts, POLICY);
        TaskBlockReason reason = report.blockingReason();
        assertEquals(TaskBlockKind.WAITING_TURN, reason.kind());
        assertEquals(32, reason.evidence().size());
        assertEquals(32, report.diagnosticViews().get(0).fields().size());
        assertEquals("task.state", reason.evidence().get(0).key());
        assertEquals("control.owner", reason.evidence().get(7).key());
        assertEquals("x.0", reason.evidence().get(8).key());
        assertEquals("x.23", reason.evidence().get(31).key());
        assertTrue(keys(reason).stream().noneMatch("x.24"::equals));
        assertTrue(keys(reason).stream().noneMatch("x.30"::equals));
        assertTrue(keys(reason).stream().noneMatch("x.39"::equals));
        assertEquals("core.test", value(reason, "task.kind"));
        assertFalse(report.diagnosticViews().get(0).sensitiveHidden());
    }

    @Test
    void retainedSensitiveEvidenceIsMarkedHiddenAndStillPresentInReadModel() {
        TaskView view = TaskBlockReasonMappingTest.view(TaskState.RUNNING);
        TaskDiagnosticFacts facts = new TaskDiagnosticFacts(20L, 15L, 18L, ControlOwner.AUTO, 0, true,
                null, "", "", List.of(), null, 0L, null,
                List.of(field("x.private", "do-not-render", true), field("x.public", "visible", false)));
        TaskDiagnosticReport report = ASSEMBLER.assemble(view, facts, POLICY);
        DiagnosticView diagnostic = report.diagnosticViews().get(0);
        assertEquals("do-not-render", value(report.blockingReason(), "x.private"));
        assertTrue(report.blockingReason().evidence().stream()
                .filter(field -> field.key().equals("x.private")).findFirst().orElseThrow().sensitive());
        assertTrue(diagnostic.sensitiveHidden());
        assertEquals("rts.core.taskdiag.field.task.state",
                diagnostic.fields().stream().filter(field -> field.key().equals("task.state"))
                        .findFirst().orElseThrow().labelKey());
    }

    @Test
    void terminalTaskHasProgressButNeverABlockingReasonOrView() {
        TaskView view = TaskBlockReasonMappingTest.with(TaskBlockReasonMappingTest.view(TaskState.COMPLETED),
                TaskState.COMPLETED, null, List.of(), null);
        TaskDiagnosticFacts facts = TaskBlockReasonMappingTest.facts(20L, ControlOwner.STOPPED, 5, true,
                null, List.of(), "rts.test.ignored", 99L, null, List.of());
        TaskDiagnosticReport report = ASSEMBLER.assemble(view, facts, POLICY);
        assertTrue(report.blockingReasonOptional().isEmpty());
        assertEquals(List.of(), report.diagnosticViews());
        assertEquals(TaskState.COMPLETED, report.progress().state());
        assertEquals(2, report.progress().done());
        assertEquals(10, report.progress().total());
        assertFalse(report.progress().stalled());
    }

    @Test
    void standaloneViewMapperUsesReasonEvidenceActionsSeverityAndIdentity() {
        TaskBlockReasonMappingTest.view(TaskState.PAUSED);
        TaskView view = TaskBlockReasonMappingTest.view(TaskState.PAUSED);
        TaskBlockReason reason = ASSEMBLER.assemble(view, TaskBlockReasonMappingTest.facts(20L), POLICY)
                .blockingReason();
        DiagnosticView mapped = ASSEMBLER.toDiagnosticView(view, reason, 20L);
        assertEquals("taskdiag:" + TaskBlockReasonMappingTest.ID.canonical() + ":RTS-TASK-008", mapped.id());
        assertEquals("RTS-TASK-008", mapped.reasonCode());
        assertEquals(TaskBlockReasonMappingTest.ID.canonical(), mapped.taskId());
        assertEquals(Severity.INFO, mapped.severity());
        assertEquals(reason.messageKey(), mapped.titleKey());
        assertEquals(reason.evidence(), mapped.fields());
        assertEquals(reason.suggestedActions(), mapped.actions());
        assertEquals(false, mapped.sensitiveHidden());
        assertNull(mapped.exportRef());
        assertNotEquals("taskdiag:other:RTS-TASK-008", mapped.id());
    }

    private static DiagnosticField reasonableField(TaskBlockReason reason, String key) {
        return reason.evidence().stream().filter(field -> field.key().equals(key)).findFirst().orElseThrow();
    }

    /** Same baseline TaskSpec shape as the other P023 fixtures, without duplicating their tests. */
    private static final class TaskSpecFixture {
        private com.gtnhrts.rts.api.core.TaskSpec spec() {
            return new com.gtnhrts.rts.api.core.TaskSpec(com.gtnhrts.rts.api.core.TaskKind.of("core.test"),
                    "rts.core.test.title", null, Map.of());
        }
    }
}
