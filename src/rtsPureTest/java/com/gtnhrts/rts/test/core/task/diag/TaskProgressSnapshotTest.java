package com.gtnhrts.rts.test.core.task.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.core.task.diag.TaskBlockKind;
import com.gtnhrts.rts.core.task.diag.TaskBlockReason;
import com.gtnhrts.rts.core.task.diag.TaskDiagPolicy;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticAssembler;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticFacts;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticReport;
import com.gtnhrts.rts.core.task.diag.TaskProgressSnapshot;
import java.util.List;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

final class TaskProgressSnapshotTest {

    private static final TaskDiagnosticAssembler ASSEMBLER = new TaskDiagnosticAssembler();
    private static final TaskDiagPolicy POLICY = new TaskDiagPolicy(100);

    private static TaskProgressSnapshot snapshot(int done, int total) {
        return new TaskProgressSnapshot(TaskBlockReasonMappingTest.ID, 2L, TaskState.RUNNING, done, total,
                "rts.test.detail", 50L, 40L, false);
    }

    private static TaskView running(TaskProgress progress) {
        TaskView base = TaskBlockReasonMappingTest.view(TaskState.RUNNING);
        return new TaskView(base.id(), base.spec(), TaskState.RUNNING, progress, 4L, null, List.of(), null);
    }

    private static TaskDiagnosticFacts facts(long observed, long lastProgress, ControlOwner owner,
            boolean gateBusy) {
        return new TaskDiagnosticFacts(observed, 1L, lastProgress, owner, 0, gateBusy, null, "", "",
                List.of(), null, 0L, null, List.of());
    }

    @Test
    void unknownTotalKeepsDoneButNeverFabricatesPercentage() {
        TaskProgressSnapshot unknown = snapshot(5, -1);
        assertFalse(unknown.totalKnown());
        assertEquals(OptionalDouble.empty(), unknown.fraction());
        assertEquals(5, unknown.done());
        assertEquals(-1, unknown.total());
        TaskProgressSnapshot veryUnknown = snapshot(7, -99);
        assertFalse(veryUnknown.totalKnown());
        assertEquals(OptionalDouble.empty(), veryUnknown.fraction());
        assertEquals(7, veryUnknown.done());
    }

    @Test
    void zeroTotalIsKnownButHasNoFractionAndKnownTotalClampsByValidation() {
        TaskProgressSnapshot empty = snapshot(0, 0);
        assertTrue(empty.totalKnown());
        assertEquals(OptionalDouble.empty(), empty.fraction());
        TaskProgressSnapshot partial = snapshot(4, 10);
        assertTrue(partial.totalKnown());
        assertEquals(0.4d, partial.fraction().orElseThrow());
        TaskProgressSnapshot complete = snapshot(10, 10);
        assertEquals(1.0d, complete.fraction().orElseThrow());
        TaskProgressSnapshot none = snapshot(0, 10);
        assertEquals(0.0d, none.fraction().orElseThrow());
    }

    @Test
    void snapshotRejectsInvalidProgressAndTickRelations() {
        assertThrows(IllegalArgumentException.class, () -> snapshot(-1, 10));
        assertThrows(IllegalArgumentException.class, () -> snapshot(11, 10));
        assertThrows(IllegalArgumentException.class,
                () -> new TaskProgressSnapshot(TaskBlockReasonMappingTest.ID, 2L, TaskState.RUNNING, 1, 10,
                        "k", 10L, 11L, false));
        assertThrows(IllegalArgumentException.class,
                () -> new TaskProgressSnapshot(TaskBlockReasonMappingTest.ID, -1L, TaskState.RUNNING, 0, 0,
                        "", 0L, 0L, false));
        assertThrows(NullPointerException.class,
                () -> new TaskProgressSnapshot(null, 1L, TaskState.RUNNING, 0, 0, "", 0L, 0L, false));
        assertThrows(NullPointerException.class,
                () -> new TaskProgressSnapshot(TaskBlockReasonMappingTest.ID, 1L, null, 0, 0, "", 0L, 0L, false));
    }

    @Test
    void thresholdIsStrictAndStalledRunningAutoTaskGetsWarnReasonAndStalledProgress() {
        TaskView view = running(new TaskProgress(4, 10, "rts.test.detail"));
        TaskDiagnosticReport equal = ASSEMBLER.assemble(view, facts(1000L, 900L, ControlOwner.AUTO, false), POLICY);
        assertTrue(equal.blockingReasonOptional().isEmpty());
        assertEquals(List.of(), equal.diagnosticViews());
        assertFalse(equal.progress().stalled());
        TaskDiagnosticReport stalled = ASSEMBLER.assemble(view,
                facts(1000L, 899L, ControlOwner.AUTO, false), POLICY);
        TaskBlockReason reason = stalled.blockingReason();
        assertEquals(TaskBlockKind.STALLED, reason.kind());
        assertEquals("RTS-TASK-012", reason.reasonCode());
        assertEquals("rts.core.taskdiag.reason.stalled", reason.messageKey());
        assertEquals(Severity.WARN, reason.severity());
        assertTrue(reason.requiresPlayerAction());
        assertEquals(List.of("task.pause", "task.cancel"),
                reason.suggestedActions().stream().map(action -> action.commandType()).toList());
        assertTrue(stalled.progress().stalled());
        assertEquals(4, stalled.progress().done());
        assertEquals(10, stalled.progress().total());
        assertEquals(1000L, stalled.progress().observedAtTick());
        assertEquals(899L, stalled.progress().lastProgressTick());
        assertEquals("899", value(reason, "progress.lastTick"));
        assertEquals(1, stalled.diagnosticViews().size());
        assertEquals(Severity.WARN, stalled.diagnosticViews().get(0).severity());
    }

    @Test
    void gateBusyOutranksStalledAndKeepsProgressNotStalled() {
        TaskView view = running(new TaskProgress(4, 10, "rts.test.detail"));
        TaskDiagnosticReport report = ASSEMBLER.assemble(view,
                facts(1000L, 0L, ControlOwner.AUTO, true), POLICY);
        assertEquals(TaskBlockKind.WAITING_TURN, report.blockingReason().kind());
        assertEquals("RTS-TASK-003", report.blockingReason().reasonCode());
        assertEquals(Severity.INFO, report.blockingReason().severity());
        assertFalse(report.progress().stalled());
        assertEquals(4, report.progress().done());
        assertEquals(List.of("task.pause", "task.cancel"),
                report.blockingReason().suggestedActions().stream().map(action -> action.commandType()).toList());
    }

    @Test
    void unknownOrNonAutoControlNeverProducesStalledOrWaitingPlayer() {
        TaskView view = running(new TaskProgress(4, 10, "rts.test.detail"));
        TaskDiagnosticReport unknownOwner = ASSEMBLER.assemble(view,
                facts(1000L, 0L, null, false), POLICY);
        assertTrue(unknownOwner.blockingReasonOptional().isEmpty());
        assertFalse(unknownOwner.progress().stalled());
        TaskDiagnosticReport player = ASSEMBLER.assemble(view,
                facts(1000L, 0L, ControlOwner.PLAYER, false), POLICY);
        assertEquals(TaskBlockKind.WAITING_PLAYER, player.blockingReason().kind());
        assertFalse(player.progress().stalled());
        TaskDiagnosticReport waitingPlayer = ASSEMBLER.assemble(view,
                facts(1000L, 0L, ControlOwner.WAITING_PLAYER, false), POLICY);
        assertEquals(TaskBlockKind.WAITING_PLAYER, waitingPlayer.blockingReason().kind());
        assertFalse(waitingPlayer.progress().stalled());
        TaskDiagnosticReport paused = ASSEMBLER.assemble(view,
                facts(1000L, 0L, ControlOwner.PAUSED, false), POLICY);
        assertEquals(TaskBlockKind.PAUSED, paused.blockingReason().kind());
        assertFalse(paused.progress().stalled());
    }

    @Test
    void progressPolicyDefaultsAreStableAndRequirePositiveThreshold() {
        assertEquals(new TaskDiagPolicy(1200), TaskDiagPolicy.defaults());
        assertEquals(1200, TaskDiagPolicy.defaults().stallAfterTicks());
        assertThrows(IllegalArgumentException.class, () -> new TaskDiagPolicy(0));
        assertThrows(IllegalArgumentException.class, () -> new TaskDiagPolicy(-1));
    }

    private static String value(TaskBlockReason reason, String key) {
        return reason.evidence().stream().filter(field -> field.key().equals(key))
                .map(field -> field.value()).findFirst().orElse(null);
    }
}
