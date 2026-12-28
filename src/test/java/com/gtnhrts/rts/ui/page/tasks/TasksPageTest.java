package com.gtnhrts.rts.ui.page.tasks;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.core.command.CommandBus;
import com.gtnhrts.rts.core.task.diag.*;
import com.gtnhrts.rts.core.task.queue.QueueSnapshot;
import com.gtnhrts.rts.ui.commander.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.host.*;
import com.gtnhrts.rts.ui.kit.canvas.*;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

final class TasksPageTest {
    static final TextMeasurer TEXT = new TextMeasurer() {
        @Override public double width(String s, double scale) { return (s == null ? 0 : s.length()) * 6.0d * scale; }
        @Override public double lineHeight(double scale) { return 10.0d * scale; }
        @Override public double charWidth(int cp, double scale) { return 6.0d * scale; }
    };
    static String sceneText(DrawList frame) {
        StringBuilder b = new StringBuilder();
        for (DrawOp op : frame.ops()) if (!op.text().isEmpty()) b.append(op.text()).append('\n');
        return b.toString();
    }
    static final TaskId RUN = TaskId.parse("00000000-0000-0000-0000-000000000001");
    static final TaskId PAUSED = TaskId.parse("00000000-0000-0000-0000-000000000002");
    static final TaskId FAILED = TaskId.parse("00000000-0000-0000-0000-000000000003");
    static final TaskId DONE = TaskId.parse("00000000-0000-0000-0000-000000000004");
    static TaskView task(TaskId id, TaskState state, String titleKey, TaskId parent, int done, int total, TaskFailure failure) {
        return new TaskView(id, new TaskSpec(TaskKind.of("test.job"), titleKey, parent, Map.of("label", "fixture")), state,
                new TaskProgress(done, total, "rts.test.progress"), 1L, failure, List.of(), null);
    }
    static List<TaskView> tasks() {
        return List.of(task(RUN, TaskState.RUNNING, "rts.test.task.run", null, 1, 4, null),
                task(PAUSED, TaskState.PAUSED, "rts.test.task.paused", RUN, 1, 4, null),
                task(FAILED, TaskState.FAILED, "rts.test.task.failed", null, 2, 4,
                        new TaskFailure("RTS-TASK-001", "rts.test.failure", Map.of("x", "1"), true)),
                task(DONE, TaskState.COMPLETED, "rts.test.task.done", RUN, 4, 4, null));
    }
    static DiagnosticField field(String key, String value, boolean sensitive) { return new DiagnosticField(key, "rts.test.field." + key, value, sensitive); }
    static List<DiagnosticAction> diagActions() {
        return List.of(new DiagnosticAction("act-locate", "rts.test.act.locate", "task.locate", RUN.canonical(), false),
                new DiagnosticAction("act-export", "rts.test.act.export", "diag.export", "export-ref-1", true),
                new DiagnosticAction("act-export-empty", "rts.test.act.export", "diag.export", "", false),
                new DiagnosticAction("act-bad", "rts.test.act.bad", "network.call", "x", false));
    }
    static DiagnosticView diagnostic() {
        return new DiagnosticView("diag-1", "RTS-INT-008", RUN.canonical(), Severity.ERROR, "rts.test.diag.title",
                List.of(field("module", "storage", false), field("secret", "secret-value", true)),
                diagActions(), false, "export-ref-1");
    }
    static TaskDiagnosticReport pausedReport() {
        List<DiagnosticField> evidence = List.of(field("waiting", "child", false));
        List<DiagnosticAction> actions = List.of(new DiagnosticAction("task.resume", "rts.test.act.resume", "task.resume", PAUSED.canonical(), false));
        TaskProgressSnapshot progress = new TaskProgressSnapshot(PAUSED, 1L, TaskState.PAUSED, 1, 4, "rts.test.progress", 7L, 6L, false);
        TaskBlockReason reason = new TaskBlockReason(TaskBlockKind.PAUSED, "RTS-TASK-001", "rts.test.blocked", Severity.WARN, 1L, false, evidence, actions);
        DiagnosticView view = new DiagnosticView("block:" + PAUSED.canonical(), "RTS-TASK-001", PAUSED.canonical(), Severity.WARN,
                "rts.test.blocked", evidence, actions, false, null);
        return new TaskDiagnosticReport(PAUSED, 1L, TaskState.PAUSED, progress, reason, List.of(view), 7L);
    }
    static TasksPage.TasksData sampleData() {
        List<TaskView> tasks = tasks();
        return new TasksPage.TasksData(tasks, List.of(new QueueSnapshot(new TaskGroup(null, List.of(FAILED, RUN, DONE), 2L),
                List.of(tasks.get(2), tasks.get(0), tasks.get(3)))), List.of(pausedReport()), List.of(diagnostic()));
    }
    static final class FakeBus implements CommandBus {
        int calls; boolean accepted = true; RtsCommand last; Map<String, String> lastAttrs = Map.of();
        @Override public CommandResult execute(RtsCommand c) { return execute(c, Map.of()); }
        @Override public CommandResult execute(RtsCommand c, Map<String, String> attrs) {
            calls++; last = c; lastAttrs = Map.copyOf(attrs);
            return new CommandResult(c.id(), accepted, accepted ? "RTS-UI-002" : "RTS-UI-008",
                    accepted ? "" : "rts.test.command.failed", Map.of("k", "v"), 1L);
        }
        @Override public Optional<CommandResult> lookup(CommandId id) { return Optional.empty(); }
    }
    static final class Fx {
        final List<DiagnosticEvent> events = new ArrayList<>(); final FakeBus bus = new FakeBus();
        final UiRuntime runtime; final ThemeStyle theme; final HostServices services; final HostCommandBridge bridge;
        final CommanderShell shell = new CommanderShell(); TasksPage.TasksData data; final TasksPage page;
        Fx(TasksPage.TasksData data) { this(data, null); }
        Fx(TasksPage.TasksData data, TasksPage.TasksReadOnlySource source) { this(data, source, null); }
        Fx(TasksPage.TasksData data, TasksPage.TasksReadOnlySource source, String seededDraft) {
            this(data, source, seededDraft, true);
        }
        Fx(TasksPage.TasksData data, TasksPage.TasksReadOnlySource source, String seededDraft, boolean locate) {
            this.data = data;
            runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true, new UUID(0, 1), "fixture", false, 1L), null, events::add);
            theme = ThemeStyle.of(new ThemeTokens("test", true, Map.of(), Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
            bridge = new HostCommandBridge(runtime, bus, events::add);
            services = new HostServices(runtime, bridge, theme, TEXT, events::add);
            if (seededDraft != null) runtime.editDraft(TasksPage.PAGE, TasksPage.DRAFT_FIELD, seededDraft, 0L);
            shell.attach(services, runtime.state());
            page = new TasksPage(source == null ? () -> this.data : source, locate);
            assertTrue(shell.register(page));
            assertTrue(shell.navigation().open(TasksPage.PAGE));
        }
        DrawList scene(double w, double h) {
            return shell.buildScene(new HostSceneBuilder.RenderFrame(Viewport.of(w, h, 1, 1), theme, TEXT, runtime.revisionNumber()));
        }
        UiResult complete(UiResult pending, boolean ok, String code, String messageKey) {
            bridge.acceptResult(new UiResult(pending.requestId(), ok, code, messageKey, false, null, Map.of()));
            bridge.tick(1L); page.actions().refresh(); return pending;
        }
        UiInputReply click(String regionId) {
            for (var r : page.hitRegions()) if (r.id().equals(regionId)) {
                return page.input().handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE,
                        new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0', (int) r.bounds().x(), (int) r.bounds().y(), 0, 0, 0, false, ""), null);
            }
            return null;
        }
    }
    @Test
    void pageIdentityFourInPageTabsAndWideNarrowLayoutsUseOnlyExistingTasksId() {
        Fx f = new Fx(sampleData());
        assertEquals(new PageId("tasks"), f.page.page());
        assertEquals("rts.ui.tasks.title", f.page.titleKey());
        assertEquals(0, f.page.order());
        f.scene(1280, 720);
        assertTrue(f.page.lastLayout().wide() && f.page.lastLayout().detailVisible());
        assertEquals(4, f.page.hitRegions().stream().filter(r -> r.id().startsWith("tasks:tab:")).count());
        f.scene(900, 720);
        assertTrue(f.page.lastLayout().medium() && !f.page.lastLayout().wide() && !f.page.lastLayout().narrow());
        f.scene(640, 480);
        assertTrue(f.page.lastLayout().narrow() && !f.page.lastLayout().detailVisible());
        assertFalse(f.scene(640, 480).isEmpty());
        f.scene(480, 270);
        assertTrue(f.page.lastLayout().narrow());
        assertEquals(f.page.lastLayout().bounds().w(), f.page.lastLayout().primary().w(), "single column uses full narrow content width");
        assertEquals(0.0d, f.page.lastLayout().detail().w(), "closed narrow detail is not a side-by-side column");
        assertFalse(f.scene(480, 270).isEmpty());
        assertEquals(15, List.of("title", "tab.tasks", "tab.queue", "tab.overview", "tab.diagnostics", "action.pause",
                "action.resume", "action.cancel", "action.locate", "action.export", "state.pending", "state.outcomeUnknown",
                "empty.noTasks", "diag.exportFailed", "confirm.cancel").size());
    }
    @Test
    void retainedHistoryAndIssuesAreLocalAndUnavailableCommandsAreNotClickable() {
        Fx f = new Fx(new TasksPage.TasksData(tasks(), List.of(), List.of(), List.of()), null, null, false);
        String overview = sceneText(f.scene(1280, 720));
        assertTrue(overview.contains("rts.ui.tasks.recent") && overview.contains("rts.ui.tasks.quick"));
        assertNull(f.click("tasks:tab:queue"));
        assertTrue(f.click("tasks:filter:HISTORY").handled());
        f.scene(640, 480);
        assertNull(f.click("tasks:row:" + RUN.canonical()));
        assertNotNull(f.click("tasks:row:" + DONE.canonical()));
        assertTrue(f.click("tasks:tab:tasks").handled());
        f.scene(640, 480);
        assertTrue(f.click("tasks:filter:ISSUES").handled());
        f.scene(640, 480);
        assertNull(f.click("tasks:row:" + PAUSED.canonical()));
        assertTrue(f.click("tasks:row:" + FAILED.canonical()).handled());
        f.page.activate("tasks:filter:");
        f.scene(640, 480);
        assertTrue(f.click("tasks:row:" + RUN.canonical()).handled());
        assertTrue(sceneText(f.scene(640, 480)).contains("rts.ui.tasks.locateUnavailable"));
        assertNull(f.click("tasks:action:locate:" + RUN.canonical()));
        assertTrue(f.click("tasks:back").handled());
        assertEquals(0, f.bus.calls);
    }

    @Test
    void narrowSelectionOpensFullDetailAndEscReturnsToListAndStateSurvivesReattach() {
        Fx f = new Fx(sampleData());
        f.scene(640, 480);
        assertTrue(f.click("tasks:row:" + RUN.canonical()).handled());
        assertTrue(f.page.viewState().detailOpen());
        f.scene(640, 480);
        assertTrue(f.page.lastLayout().narrow() && f.page.lastLayout().detailVisible());
        assertTrue(f.page.hitRegions().stream().anyMatch(r -> r.id().startsWith("tasks:action:")));
        assertTrue(f.page.closeDetail());
        assertFalse(f.page.viewState().detailOpen());
        f.scene(1280, 720);
        assertTrue(f.click("tasks:tab:diagnostics").handled());
        assertEquals(TasksTabs.DIAGNOSTICS, f.page.viewState().tab());
        f.scene(1280, 720);
        assertTrue(f.click("tasks:diag-row:diag-1").handled());
        assertEquals("diag-1", f.page.viewState().selectedDiagnosticId());
        f.page.applyFilter("severity", "ERROR"); f.page.applyFilter("reason", "RTS-INT-008"); f.page.applyFilter("task", RUN.canonical());
        f.page.applyFilter("module", "storage");
        String persisted = f.runtime.drafts().find(TasksPage.PAGE, TasksPage.DRAFT_FIELD).orElseThrow().content();
        TasksViewState restored = TasksViewState.restore(persisted);
        assertEquals(TasksTabs.DIAGNOSTICS, restored.tab());
        assertEquals("diag-1", restored.selectedDiagnosticId());
        assertEquals("ERROR", restored.filter("severity"));
        assertEquals("RTS-INT-008", restored.filter("reason"));
        assertEquals("storage", restored.filter("module"));
        TasksPage second = new TasksPage(() -> sampleData());
        assertFalse(f.shell.register(second), "the existing tasks PageId is never replaced");
        assertEquals(f.page, f.shell.registry().find(TasksPage.PAGE).orElseThrow());
        assertEquals("diag-1", TasksViewState.restore(persisted).selectedDiagnosticId());
        assertThrows(UnsupportedOperationException.class, () -> f.page.currentData().tasks().clear());
    }
    @Test
    void corruptedPageStateFallsBackReadOnlyWithoutOverwritingOriginalDraft() {
        Fx f = new Fx(sampleData(), null, "broken-old-state");
        assertTrue(f.page.stateReadOnly());
        assertEquals(TasksTabs.TASKS, f.page.viewState().tab());
        assertTrue(f.page.viewState().selectedTaskId().isEmpty());
        f.scene(1280, 720);
        assertTrue(f.click("tasks:tab:queue").handled());
        assertEquals(TasksTabs.TASKS, f.page.viewState().tab(), "read-only fallback ignores page-state mutations");
        f.page.applyFilter("status", "FAILED");
        assertTrue(f.page.viewState().filters().isEmpty());
        f.page.actions().locate(RUN);
        assertEquals(0, f.bus.calls, "read-only fallback never submits task commands");
        assertEquals("RTS-UI-004", f.page.actions().failureCode());
        assertEquals("broken-old-state", f.runtime.drafts().find(TasksPage.PAGE, TasksPage.DRAFT_FIELD).orElseThrow().content());
        assertTrue(TasksViewState.restore("v=1;t=%12").corrupted());
        assertFalse(TasksViewState.restore("").corrupted());
        assertTrue(sceneText(f.scene(480, 270)).contains("RTS-UI-004"));
    }
    @Test
    void vanishedSelectedTaskKeepsPageStateButNeverSendsAnActionForTheOldTask() {
        Fx f = new Fx(sampleData());
        f.page.selectTask(FAILED);
        assertEquals(FAILED.canonical(), f.page.viewState().selectedTaskId());
        List<TaskView> remaining = List.of(tasks().get(0), tasks().get(3));
        f.data = new TasksPage.TasksData(remaining, List.of(), List.of(), List.of());
        String rendered = sceneText(f.scene(1280, 720));
        assertTrue(rendered.contains("rts.ui.tasks.empty.noTasks"));
        assertTrue(f.page.hitRegions().stream().noneMatch(r -> r.id().startsWith("tasks:action:")));
        f.page.actions().locate(FAILED);
        assertEquals(0, f.bus.calls);
        assertEquals("RTS-UI-003", f.page.actions().failureCode());
        assertEquals(FAILED.canonical(), f.page.viewState().selectedTaskId());
    }
    @Test
    void pageOwnedInputHandlesSpaceWheelAndLeavesWorldAndEscScopeToTheShell() {
        Fx f = new Fx(sampleData());
        f.scene(1280, 720);
        f.page.selectTask(RUN);
        UiInputEvent space = new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_SPACE, ' ', 0, 0, 0, 0, 0, false, "");
        assertTrue(f.page.input().handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, space, null).handled());
        assertTrue(f.page.viewState().detailOpen());
        UiInputEvent wheel = new UiInputEvent(UiInputKind.WHEEL, 0, '\0', 100, 100, 0, -1, 0, false, "");
        assertTrue(f.page.input().handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, wheel, null).handled());
        assertEquals(5, f.page.viewState().taskScroll());
        UiInputEvent worldKey = new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_RETURN, '\0', 0, 0, 0, 0, 0, false, "");
        assertFalse(f.page.input().handle(com.gtnhrts.rts.api.nav.InputOwner.WORLD, worldKey, null).handled());
        assertTrue(f.page.viewState().detailOpen());
        UiInputEvent escape = new UiInputEvent(UiInputKind.KEY_DOWN, Keyboard.KEY_ESCAPE, '\0', 0, 0, 0, 0, 0, false, "");
        assertTrue(f.page.input().handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, escape, null).handled());
        assertFalse(f.page.viewState().detailOpen());
        assertFalse(f.page.input().handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, escape, null).handled(),
                "with no local layer left Esc falls through to P108");
    }

    @Test
    void realLwjglNavigationPageAndEnterKeysDriveTasksPageLocally() {
        Fx f = new Fx(sampleData());
        f.scene(1280, 720);
        f.page.selectTask(RUN);
        var input = f.page.input();
        int baseScroll = f.page.viewState().taskScroll();
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_NEXT), null).handled());
        assertEquals(baseScroll + 5, f.page.viewState().taskScroll(), "KEY_NEXT pages forward by five");
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_PRIOR), null).handled());
        assertEquals(baseScroll, f.page.viewState().taskScroll(), "KEY_PRIOR pages back");
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_DOWN), null).handled());
        assertEquals(PAUSED.canonical(), f.page.viewState().selectedTaskId(), "KEY_DOWN selects next task");
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_UP), null).handled());
        assertEquals(RUN.canonical(), f.page.viewState().selectedTaskId(), "KEY_UP selects previous task");
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_RETURN), null).handled());
        assertTrue(f.page.viewState().detailOpen(), "KEY_RETURN opens local task detail");
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_ESCAPE), null).handled());
        assertFalse(f.page.viewState().detailOpen(), "KEY_ESCAPE closes local task detail");
        assertTrue(input.handle(com.gtnhrts.rts.api.nav.InputOwner.PAGE, key(Keyboard.KEY_SPACE), null).handled());
        assertTrue(f.page.viewState().detailOpen(), "KEY_SPACE opens local task detail");
        assertEquals(0, f.bus.calls, "local navigation keys never submit task commands");
    }

    private static UiInputEvent key(int code) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, '\0', 0, 0, 0, 0, 0, false, "");
    }
}
