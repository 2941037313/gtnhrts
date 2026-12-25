package com.gtnhrts.rts.ui.page.tasks;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TasksActionsTest {
    private static UiResult result(String requestId) { return new UiResult(requestId, true, "", "", true, null, Map.of()); }
    @Test
    void pauseResumeLocateOnlySubmitWhitelistedCommandsAndNeverMutateTaskData() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        TasksActions actions = f.page.actions();
        actions.pause(TasksPageTest.RUN);
        assertEquals(1, f.bus.calls);
        assertEquals("task.pause", f.bus.last.name());
        assertEquals(CommandOrigin.PLAYER_UI, f.bus.last.origin());
        assertEquals(Map.of("taskId", TasksPageTest.RUN.canonical()), f.bus.last.args());
        assertFalse(f.bus.lastAttrs.containsKey("confirmToken"));
        assertEquals(1, actions.pendingCount());
        String firstRequest = actions.pendingRequestId("task.pause:" + TasksPageTest.RUN.canonical());
        assertNotNull(firstRequest);
        actions.pause(TasksPageTest.RUN);
        assertEquals(1, f.bus.calls, "pending action key must not be resubmitted");
        assertEquals("RTS-UI-003", actions.failureCode());
        assertEquals("rts.ui.tasks.state.pending", actions.failureMessageKey());
        assertEquals("rts.ui.tasks.state.pending", actions.failureMessageKey());
        f.complete(result(firstRequest), true, "", "");
        assertEquals(0, actions.pendingCount());
        assertEquals(firstRequest, actions.lastAcceptedRequestId());
        actions.resume(TasksPageTest.PAUSED);
        assertEquals("task.resume", f.bus.last.name());
        actions.locate(TasksPageTest.RUN);
        assertEquals("task.locate", f.bus.last.name());
        assertEquals(3, f.bus.calls);
        assertEquals(Map.of("taskId", TasksPageTest.RUN.canonical()), Collections.unmodifiableMap(f.bus.last.args()));
        actions.pause(TasksPageTest.DONE);
        actions.resume(TasksPageTest.RUN);
        actions.locate(TaskId.parse("00000000-0000-0000-0000-000000000099"));
        assertEquals(3, f.bus.calls);
        assertEquals("RTS-UI-003", actions.failureCode());
        assertEquals(TaskState.RUNNING, f.data.tasks().get(0).state(), "UI never changes task state");
        assertEquals(1, f.data.tasks().get(0).progress().done());
        for (int i = 0; i < f.bus.calls; i++) assertTrue(List.of("task.pause", "task.resume", "task.locate").contains(
                i == 0 ? "task.pause" : i == 1 ? "task.resume" : "task.locate"));
    }
    @Test
    void rejectionUnknownOutcomeAndTimeoutRemainFailuresNotSuccess() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        TasksActions actions = f.page.actions();
        f.bus.accepted = false;
        actions.locate(TasksPageTest.RUN);
        assertEquals(1, f.bus.calls);
        assertEquals("RTS-UI-008", actions.failureCode());
        assertEquals("rts.ui.tasks.state.outcomeUnknown", actions.failureMessageKey());
        assertEquals("", actions.lastAcceptedRequestId());
        assertEquals(0, actions.pendingCount());
        f.bus.accepted = true;
        actions.locate(TasksPageTest.RUN);
        String request = actions.pendingRequestId("task.locate:" + TasksPageTest.RUN.canonical());
        f.complete(result(request), false, "RTS-UI-008", "");
        assertEquals(0, actions.pendingCount());
        assertEquals("RTS-UI-008", actions.failureCode());
        assertEquals("rts.ui.tasks.state.outcomeUnknown", actions.failureMessageKey());
        assertEquals("", actions.lastAcceptedRequestId());
        actions.locate(TasksPageTest.RUN);
        String timeoutRequest = actions.pendingRequestId("task.locate:" + TasksPageTest.RUN.canonical());
        f.bridge.tick(201L); actions.refresh();
        assertEquals("RTS-UI-008", actions.failureCode());
        assertEquals("rts.ui.tasks.state.outcomeUnknown", actions.failureMessageKey());
        assertEquals(0, actions.pendingCount());
        assertEquals("", actions.lastAcceptedRequestId());
        assertEquals(timeoutRequest, f.runtime.commands().find(timeoutRequest).orElseThrow().requestId());
        assertEquals(3, f.bus.calls, "timeout never resends");
    }
    @Test
    void cancelNeedsFreshConfirmationConsumesReceiptOnceAndUsesItOnlyAsToken() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        TasksActions actions = f.page.actions();
        assertNull(actions.requestCancel(TasksPageTest.DONE));
        assertEquals(0, f.bus.calls);
        String dialog = actions.requestCancel(TasksPageTest.RUN);
        assertNotNull(dialog);
        assertEquals(0, f.bus.calls, "requesting confirmation must not submit cancel");
        assertTrue(actions.pendingConfirmationCount() == 1);
        assertTrue(f.runtime.layers().overlays().stream().anyMatch(o -> o.id().equals("confirm:" + dialog)));
        assertTrue(f.shell.dialogs().confirm(dialog));
        UiResult submitted = actions.confirm(dialog);
        assertNotNull(submitted);
        assertEquals(1, f.bus.calls);
        assertEquals("task.cancel", f.bus.last.name());
        assertEquals(Map.of("taskId", TasksPageTest.RUN.canonical()), f.bus.last.args());
        assertEquals(dialog, f.bus.lastAttrs.get("confirmToken"));
        assertNull(actions.confirm(dialog));
        assertEquals(1, f.bus.calls, "second takeConfirmed/submit is impossible");
        assertEquals("RTS-UI-003", actions.failureCode());
        assertEquals("rts.ui.tasks.state.outcomeUnknown", actions.failureMessageKey());
        assertEquals(Collections.unmodifiableMap(Map.of("taskId", TasksPageTest.RUN.canonical())), actions.lastResult() == null ? null
                : Collections.unmodifiableMap(f.bus.last.args()));
    }
    @Test
    void diagnosticActionsPreserveTypeAndTargetButOnlyWhitelistedArgumentsReachCommands() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        TasksActions actions = f.page.actions();
        DiagnosticView view = f.data.diagnostics().get(0);
        DiagnosticAction locate = view.actions().get(0), export = view.actions().get(1), bad = view.actions().get(3);
        assertNull(actions.diagnosticAction(view, locate));
        assertEquals(1, f.bus.calls);
        assertEquals("task.locate", f.bus.last.name());
        assertEquals(Map.of("taskId", TasksPageTest.RUN.canonical()), f.bus.last.args());
        String dialog = actions.diagnosticAction(view, export);
        assertNotNull(dialog);
        assertEquals(1, f.bus.calls, "requiresConfirm defers submission");
        assertTrue(f.shell.dialogs().confirm(dialog));
        assertNotNull(actions.confirm(dialog));
        assertEquals(2, f.bus.calls);
        assertEquals("diag.export", f.bus.last.name());
        assertEquals(Map.of("exportRef", "export-ref-1"), f.bus.last.args());
        assertEquals(dialog, f.bus.lastAttrs.get("confirmToken"));
        assertNull(actions.confirm(dialog));
        assertEquals(2, f.bus.calls);
        actions.diagnosticAction(view, bad);
        assertEquals(2, f.bus.calls);
        assertEquals("RTS-UI-003", actions.failureCode());
        DiagnosticView noExport = new DiagnosticView("no-export", "RTS-INT-008", TasksPageTest.RUN.canonical(), Severity.WARN,
                "rts.test.diag.title", List.of(), List.of(), false, null);
        actions.exportDiagnostics(noExport);
        assertEquals(2, f.bus.calls);
        assertEquals("rts.ui.tasks.diag.exportFailed", actions.failureMessageKey());
        assertFalse(f.bus.last.args().containsKey("token"));
    }
    @Test
    void pendingDisablesOnlyThatActionAndPendingAcknowledgementIsNotSuccess() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        TasksActions actions = f.page.actions();
        f.page.selectTask(TasksPageTest.RUN);
        f.scene(1280, 720);
        assertTrue(f.page.hitRegions().stream().anyMatch(r -> r.id().equals("tasks:action:pause:" + TasksPageTest.RUN.canonical())));
        actions.pause(TasksPageTest.RUN);
        String key = "task.pause:" + TasksPageTest.RUN.canonical(), requestId = actions.pendingRequestId(key);
        assertNotNull(requestId);
        assertEquals(1, actions.pendingCount());
        assertEquals("", actions.lastAcceptedRequestId(), "ok+pending acknowledgement is not completion");
        f.scene(1280, 720);
        assertFalse(f.page.hitRegions().stream().anyMatch(r -> r.id().equals("tasks:action:pause:" + TasksPageTest.RUN.canonical())));
        assertTrue(f.page.hitRegions().stream().anyMatch(r -> r.id().equals("tasks:action:locate:" + TasksPageTest.RUN.canonical())));
        f.bridge.acceptResult(new UiResult(requestId, true, "", "", true, null, Map.of()));
        f.bridge.tick(2L); actions.refresh();
        assertEquals(1, actions.pendingCount(), "second pending acknowledgement keeps the command in flight");
        assertEquals("", actions.lastAcceptedRequestId());
        assertEquals(1, f.bus.calls);
        f.complete(actions.lastResult(), true, "", "");
        assertEquals(0, actions.pendingCount());
        assertEquals(requestId, actions.lastAcceptedRequestId());
        f.scene(1280, 720);
        assertTrue(f.page.hitRegions().stream().anyMatch(r -> r.id().equals("tasks:action:pause:" + TasksPageTest.RUN.canonical())));
    }
    @Test
    void cancelledOrExpiredConfirmationNeverSubmitsAndLateOldResultNeverAffectsNewPending() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        TasksActions actions = f.page.actions();
        String dialog = actions.requestCancel(TasksPageTest.RUN);
        assertNotNull(dialog);
        assertTrue(f.shell.dialogs().isOpen(dialog));
        assertTrue(f.shell.dialogs().cancel(dialog));
        assertNull(actions.confirm(dialog));
        assertEquals(0, f.bus.calls);
        assertEquals("RTS-UI-003", actions.failureCode());
        assertEquals(0, actions.pendingCount());
        assertEquals(0, actions.pendingConfirmationCount());
        actions.locate(TasksPageTest.RUN);
        String oldRequest = actions.pendingRequestId("task.locate:" + TasksPageTest.RUN.canonical());
        f.complete(actions.lastResult(), true, "", "");
        assertEquals(oldRequest, actions.lastAcceptedRequestId());
        actions.resume(TasksPageTest.PAUSED);
        String currentRequest = actions.pendingRequestId("task.resume:" + TasksPageTest.PAUSED.canonical());
        assertEquals(2, f.bus.calls);
        f.bridge.acceptResult(new UiResult(oldRequest, false, "RTS-UI-003", "rts.test.late", false, null, null));
        f.bridge.tick(3L); actions.refresh();
        assertEquals(1, actions.pendingCount(), "an old late result cannot settle the new request");
        assertTrue(actions.isPending("task.resume:" + TasksPageTest.PAUSED.canonical()));
        assertNotNull(currentRequest);
        assertEquals("", actions.failureCode());
        assertEquals(oldRequest, actions.lastAcceptedRequestId());
        assertEquals(2, f.bus.calls, "late outcomes never trigger automatic retry");
    }
}
