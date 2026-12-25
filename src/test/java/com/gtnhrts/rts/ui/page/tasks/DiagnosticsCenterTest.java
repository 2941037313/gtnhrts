package com.gtnhrts.rts.ui.page.tasks;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.canvas.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class DiagnosticsCenterTest {
    private static String text(DrawList frame) {
        StringBuilder b = new StringBuilder();
        for (DrawOp op : frame.ops()) if (!op.text().isEmpty()) b.append(op.text()).append('\n');
        return b.toString();
    }
    @Test
    void filtersComposeOnSeverityReasonTaskAndModuleFieldWithoutChangingViews() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        TasksViewState s = f.page.viewState();
        DiagnosticsCenterView.filtered(f.data, s);
        assertEquals(1, DiagnosticsCenterView.filtered(f.data, s).size());
        f.page.applyFilter("severity", "WARN"); assertTrue(DiagnosticsCenterView.filtered(f.data, s).isEmpty());
        f.page.applyFilter("severity", "error"); assertEquals(1, DiagnosticsCenterView.filtered(f.data, s).size());
        f.page.applyFilter("reason", "RTS-INT-999"); assertTrue(DiagnosticsCenterView.filtered(f.data, s).isEmpty());
        f.page.applyFilter("reason", "RTS-INT-008"); assertEquals(1, DiagnosticsCenterView.filtered(f.data, s).size());
        f.page.applyFilter("task", "other-task"); assertTrue(DiagnosticsCenterView.filtered(f.data, s).isEmpty());
        f.page.applyFilter("task", TasksPageTest.RUN.canonical()); assertEquals(1, DiagnosticsCenterView.filtered(f.data, s).size());
        f.page.applyFilter("module", "storage"); assertEquals(1, DiagnosticsCenterView.filtered(f.data, s).size());
        f.page.applyFilter("module", "absent"); assertTrue(DiagnosticsCenterView.filtered(f.data, s).isEmpty());
        f.page.applyFilter("module", ""); assertEquals(1, DiagnosticsCenterView.filtered(f.data, s).size());
        assertEquals(1, f.data.diagnostics().size());
        assertEquals("diag-1", f.data.diagnostics().get(0).id());
    }
    @Test
    void sensitiveFieldsAreMaskedInRenderedListAndDetailAndNeverReachOps() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        f.page.activate("tasks:tab:diagnostics");
        f.scene(1280, 720);
        assertTrue(f.click("tasks:diag-row:diag-1").handled());
        DrawList frame = f.scene(1280, 720);
        String text = text(frame);
        assertTrue(text.contains("rts.test.diag.title"), text);
        assertTrue(text.contains("***"), text);
        assertFalse(text.contains("secret-value"), text);
        assertTrue(text.contains("export-ref-1"), "the approved view exportRef is a display/retry reference, not a file path");
        Canvas2D canvas = new Canvas2D(800, 400);
        DiagnosticView hidden = new DiagnosticView("hidden", "RTS-INT-008", TasksPageTest.RUN.canonical(), Severity.WARN,
                "rts.test.hidden", List.of(TasksPageTest.field("normal", "hidden-value", false)), List.of(), true, null);
        DiagnosticsDetailView.render(canvas, new Rect(0, 0, 800, 400),
                new TasksPage.TasksData(List.of(), List.of(), List.of(), List.of(hidden)),
                new TasksViewState(), f.theme, TasksPageTest.TEXT, null);
        DrawList hiddenFrame = canvas.finish();
        assertTrue(canvas.invalidOps().isEmpty());
        assertFalse(text(hiddenFrame).contains("hidden-value"));
        assertTrue(text(hiddenFrame).contains("***"));
    }
    @Test
    void diagnosticActionsOnlySubmitOrRequestConfirmAndUnknownOrExportlessFailLocally() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        f.page.activate("tasks:tab:diagnostics");
        f.scene(1280, 720);
        assertTrue(f.click("tasks:diag-row:diag-1").handled());
        f.scene(1280, 720);
        Set<String> ids = new HashSet<>(f.page.hitRegions().stream().map(r -> r.id()).toList());
        assertTrue(ids.contains("tasks:diag-button:export:diag-1"));
        assertTrue(ids.contains("tasks:diag-button:action:act-locate"));
        assertTrue(ids.contains("tasks:diag-button:action:act-export"));
        assertFalse(ids.contains("tasks:diag-button:action:act-bad"));
        assertTrue(f.click("tasks:diag-button:export:diag-1").handled());
        assertEquals(1, f.bus.calls);
        assertEquals("diag.export", f.bus.last.name());
        assertEquals(Map.of("exportRef", "export-ref-1"), f.bus.last.args());
        assertFalse(f.bus.lastAttrs.containsKey("confirmToken"));
        f.complete(f.page.actions().lastResult(), true, "", "");
        assertEquals(0, f.page.actions().pendingCount(), "direct export settled before the diagnostic action");
        assertTrue(f.click("tasks:diag-button:action:act-locate").handled());
        assertEquals("task.locate", f.bus.last.name());
        assertEquals(Map.of("taskId", TasksPageTest.RUN.canonical()), f.bus.last.args());
        int callsBefore = f.bus.calls;
        assertTrue(f.click("tasks:diag-button:action:act-export").handled());
        String dialog = f.page.lastConfirmationId();
        assertEquals("", f.page.actions().failureMessageKey(), "requesting export confirmation must not fail pending dedupe");
        assertFalse(dialog.isBlank());
        assertEquals(callsBefore, f.bus.calls, "requiresConfirm must not submit before confirm");
        assertTrue(f.shell.dialogs().confirm(dialog));
        assertNotNull(f.page.actions().confirm(dialog));
        assertEquals(callsBefore + 1, f.bus.calls);
        assertEquals("diag.export", f.bus.last.name());
        assertEquals(dialog, f.bus.lastAttrs.get("confirmToken"));
        assertFalse(f.page.actions().lastResult().ok() == false && f.page.actions().lastResult().pending() == false);
        assertNull(f.page.actions().diagnosticAction(DiagnosticViewTestFixtures.noExport(), TasksPageTest.diagActions().get(1)));
        assertEquals("rts.ui.tasks.diag.exportFailed", f.page.actions().failureMessageKey());
        assertEquals("RTS-UI-009", f.page.actions().failureCode());
        assertTrue(DiagnosticsDetailView.buttons(new Rect(0, 0, 500, 300), DiagnosticViewTestFixtures.noExport(), f.theme, f.page.actions()).isEmpty(),
                "a view without exportRef never offers export or export diagnostic actions");
    }
    private static final class DiagnosticViewTestFixtures {
        static DiagnosticView noExport() {
            return new DiagnosticView("noexport", "RTS-INT-008", TasksPageTest.RUN.canonical(), Severity.WARN,
                    "rts.test.diag", List.of(), List.of(), false, null);
        }
    }
}
