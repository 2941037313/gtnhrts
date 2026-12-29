package com.gtnhrts.rts.ui.page.tasks;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.core.task.queue.QueueSnapshot;
import com.gtnhrts.rts.ui.commander.CommanderShell;
import com.gtnhrts.rts.ui.core.runtime.UiRuntime;
import com.gtnhrts.rts.ui.core.runtime.UiRuntimeConfig;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.host.HostCommandBridge;
import com.gtnhrts.rts.ui.host.HostSceneBuilder;
import com.gtnhrts.rts.ui.host.HostServices;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * W6 order queue on the existing tasks page: active/waiting/paused/resume-requested/RECOVERING are
 * distinct, RECOVERING only offers cancel/abandon (no pause/continue), and command feedback is the
 * real command result, never optimistic completion.
 */
final class Step1OrderQueueTest {
    private static final String TITLE = "rts.automation.step1.order.title";
    private static final TaskId RUN = TaskId.parse("10000000-0000-0000-0000-000000000001");
    private static final TaskId PAUSED = TaskId.parse("10000000-0000-0000-0000-000000000002");
    private static final TaskId RESUME_WAIT = TaskId.parse("10000000-0000-0000-0000-000000000003");
    private static final TaskId RECOVERING = TaskId.parse("10000000-0000-0000-0000-000000000004");
    private static final TaskId WAITING = TaskId.parse("10000000-0000-0000-0000-000000000005");
    private static final Set<String> SYNC = Set.of("task.pause", "task.resume", "task.cancel");

    private static TaskView order(TaskId id, TaskState state, int done, TaskFailure failure) {
        return new TaskView(id, new TaskSpec(TaskKind.of("step1.craft_order"), TITLE, null,
                Map.of("recipeId", "minecraft:furnace", "goalKey", "minecraft:furnace@0", "quantity", "1")),
                state, new TaskProgress(done, 1, "rts.automation.step1.progress.place"), 3L, failure,
                List.of(), null);
    }

    private static Step1OrderQueue.Entry entry(TaskId id, String state, int done, boolean active,
            boolean resumePending, boolean recovering) {
        boolean terminal = "COMPLETED".equals(state) || "FAILED".equals(state) || "CANCELLED".equals(state);
        return new Step1OrderQueue.Entry(id.canonical(), "minecraft:furnace", "minecraft:furnace@0", 1, done,
                state, 3L, "DRAFT".equals(state) && active, active, resumePending, false, false, false, "",
                active ? "PLACE" : "INIT", "", "", "plan-1", active, "PAUSED".equals(state) && !recovering,
                !terminal, "NEEDS_ATTENTION".equals(state), recovering);
    }

    private static TasksPage.TasksData data(List<TaskView> tasks, List<Step1OrderQueue.Entry> entries,
            boolean recovering, boolean blocked, String blockReason) {
        List<TaskId> ids = new ArrayList<>();
        for (TaskView task : tasks) ids.add(task.id());
        QueueSnapshot queue = new QueueSnapshot(new TaskGroup(null, ids, 4L), tasks);
        Step1OrderQueue orders = new Step1OrderQueue(9L, RUN.canonical(), entries, recovering, blocked,
                blockReason, recovering ? RECOVERING.canonical() : "");
        return new TasksPage.TasksData(tasks, List.of(queue), List.of(), List.of(), orders);
    }

    private static TasksPage.TasksData sample() {
        return data(
                List.of(order(RUN, TaskState.RUNNING, 1, null),
                        order(RESUME_WAIT, TaskState.PAUSED, 1, null),
                        order(PAUSED, TaskState.PAUSED, 1, null),
                        order(RECOVERING, TaskState.RECOVERING, 1, null),
                        order(WAITING, TaskState.DRAFT, 0, null)),
                List.of(entry(RUN, "RUNNING", 1, true, false, false),
                        entry(RESUME_WAIT, "PAUSED", 1, false, true, false),
                        entry(PAUSED, "PAUSED", 1, false, false, false),
                        entry(RECOVERING, "RECOVERING", 1, false, false, true),
                        entry(WAITING, "DRAFT", 0, false, false, false)),
                true, true, "recovering");
    }

    /** Real shell + host bridge with the task commands synchronous (W7 must add them to the set). */
    private static final class Fx {
        final List<Object> events = new ArrayList<>();
        final TasksPageTest.FakeBus bus = new TasksPageTest.FakeBus();
        final UiRuntime runtime;
        final ThemeStyle theme;
        final HostServices services;
        final HostCommandBridge bridge;
        final CommanderShell shell = new CommanderShell();
        TasksPage.TasksData data;
        final TasksPage page;

        Fx(TasksPage.TasksData data) {
            this.data = data;
            runtime = new UiRuntime(UiRuntimeConfig.standard(), new SessionView("world", 0, true,
                    new UUID(0, 1), "fixture", false, 1L), null, events::add);
            theme = ThemeStyle.of(new ThemeTokens("test", true, Map.of(),
                    Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
            bridge = new HostCommandBridge(runtime, bus, events::add, SYNC);
            services = new HostServices(runtime, bridge, theme, TasksPageTest.TEXT, events::add);
            shell.attach(services, runtime.state());
            page = new TasksPage(() -> this.data, true);
            assertTrue(shell.register(page));
            assertTrue(shell.navigation().open(TasksPage.PAGE));
        }

        DrawList scene(double w, double h) {
            return shell.buildScene(new HostSceneBuilder.RenderFrame(Viewport.of(w, h, 1, 1), theme,
                    TasksPageTest.TEXT, runtime.revisionNumber()));
        }

        UiInputReply click(String regionId) {
            for (var r : page.hitRegions()) if (r.id().equals(regionId)) {
                return page.input().handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0',
                        (int) r.bounds().x(), (int) r.bounds().y(), 0, 0, 0, false, ""), null);
            }
            return null;
        }
    }

    private static String queueText(Fx fx) {
        fx.page.activate("tasks:tab:queue");
        return TasksPageTest.sceneText(fx.scene(1280, 720));
    }

    private static String detailText(Fx fx, TaskId id) {
        fx.page.activate("tasks:tab:queue");
        fx.page.activate("tasks:queue-row:" + id.canonical());
        return TasksPageTest.sceneText(fx.scene(1280, 720));
    }

    private static boolean hasRegion(Fx fx, String region) {
        return fx.page.hitRegions().stream().anyMatch(r -> r.id().equals(region));
    }

    @Test
    void queueShowsActiveWaitingPausedResumeRequestedAndRecoveringDistinctly() {
        Fx fx = new Fx(sample());
        String text = queueText(fx);
        assertTrue(text.contains("rts.ui.step1.order.block.recovering"), text);
        assertTrue(text.contains("rts.ui.step1.order.state.active minecraft:furnace ×1"), text);
        assertTrue(text.contains("rts.ui.step1.order.state.paused minecraft:furnace ×1"), text);
        assertTrue(text.contains("rts.ui.step1.order.state.resume_requested minecraft:furnace ×1"), text);
        assertTrue(text.contains("rts.ui.step1.order.state.recovering minecraft:furnace ×1"), text);
        assertTrue(text.contains("rts.ui.step1.order.state.queued minecraft:furnace ×1"), text);
        assertTrue(text.contains(TITLE), "order title is drawn as its own translatable label");
        // Queue rows map to the real task rows in the same order (banner row shifts regions by one).
        List<String> queueRegions = fx.page.hitRegions().stream().map(r -> r.id())
                .filter(id -> id.startsWith("tasks:queue-row:")).toList();
        assertEquals(List.of("tasks:queue-row:" + RUN.canonical(), "tasks:queue-row:" + RESUME_WAIT.canonical(),
                "tasks:queue-row:" + PAUSED.canonical(), "tasks:queue-row:" + RECOVERING.canonical(),
                "tasks:queue-row:" + WAITING.canonical()), queueRegions);
        assertNotNull(fx.click("tasks:queue-row:" + PAUSED.canonical()));
        assertEquals(PAUSED.canonical(), fx.page.viewState().selectedTaskId());
        assertEquals(0, fx.bus.calls);
    }

    @Test
    void recoveringOnlyOffersCancelAndNeverContinueOrPause() {
        Fx fx = new Fx(sample());
        String text = detailText(fx, RECOVERING);
        assertTrue(text.contains("rts.ui.step1.order.state.recovering"), text);
        assertTrue(text.contains("rts.ui.step1.order.recovering.hint"), text);
        assertTrue(text.contains("rts.ui.tasks.action.cancel"), text);
        assertFalse(text.contains("rts.ui.tasks.action.resume"), text);
        assertFalse(text.contains("rts.ui.tasks.action.pause"), text);
        assertFalse(hasRegion(fx, "tasks:action:resume:" + RECOVERING.canonical()), "no continue button");
        assertFalse(hasRegion(fx, "tasks:action:pause:" + RECOVERING.canonical()), "no pause button");
        assertTrue(hasRegion(fx, "tasks:action:cancel:" + RECOVERING.canonical()), "cancel/abandon is allowed");

        // Direct action calls are also refused: RECOVERING is never resumed or paused from the UI.
        fx.page.actions().resume(RECOVERING);
        assertEquals(0, fx.bus.calls, "recovering order never emits resume");
        assertEquals(OrderQueueLabels.RECOVERING_HINT, fx.page.actions().failureMessageKey());
        assertEquals("RTS-UI-003", fx.page.actions().failureCode());
        fx.page.actions().pause(RECOVERING);
        assertEquals(0, fx.bus.calls, "recovering order never emits pause");
        assertEquals("rts.ui.step1.order.actionUnavailable", fx.page.actions().failureMessageKey());

        // Cancel works for RECOVERING through the real P108 confirmation and token.
        fx.scene(1280, 720);
        fx.page.activate("tasks:action:cancel:" + RECOVERING.canonical());
        assertEquals(0, fx.bus.calls, "requesting confirmation sends nothing");
        String dialog = fx.page.lastConfirmationId();
        assertFalse(dialog.isBlank());
        assertTrue(fx.shell.dialogs().isOpen(dialog));
        assertTrue(fx.shell.dialogs().confirm(dialog));
        assertTrue(fx.shell.tick(11L));
        assertEquals(1, fx.bus.calls);
        assertEquals("task.cancel", fx.bus.last.name());
        assertEquals(Map.of("taskId", RECOVERING.canonical()), fx.bus.last.args());
        assertEquals(dialog, fx.bus.lastAttrs.get("confirmToken"));
        String after = TasksPageTest.sceneText(fx.scene(1280, 720));
        assertTrue(after.contains("rts.ui.step1.tasks.accepted " + fx.page.actions().lastAcceptedRequestId()), after);
        assertFalse(after.contains("rts.ui.step1.order.state.completed"), "accepted cancel is not completion");
    }

    @Test
    void resumePendingPausedOrderShowsRequestedStateAndDoesNotResubmit() {
        Fx fx = new Fx(sample());
        String text = detailText(fx, RESUME_WAIT);
        assertTrue(text.contains("rts.ui.step1.order.state.resume_requested"), text);
        assertTrue(text.contains("rts.ui.step1.order.resume_pending.hint"), text);
        assertFalse(hasRegion(fx, "tasks:action:resume:" + RESUME_WAIT.canonical()),
                "a pending resume request is not clickable again");
        assertFalse(hasRegion(fx, "tasks:action:pause:" + RESUME_WAIT.canonical()));
        assertTrue(hasRegion(fx, "tasks:action:cancel:" + RESUME_WAIT.canonical()));
        fx.page.actions().resume(RESUME_WAIT);
        assertEquals(0, fx.bus.calls, "resumePending order is not resubmitted");
        assertEquals(OrderQueueLabels.RESUME_PENDING_HINT, fx.page.actions().failureMessageKey());
    }

    @Test
    void pauseResumeAndCancelEmitRealTaskCommandsWithConfirmationAndFeedback() {
        Fx fx = new Fx(sample());
        fx.page.activate("tasks:tab:queue");
        fx.page.activate("tasks:queue-row:" + RUN.canonical());
        fx.scene(1280, 720);
        assertTrue(hasRegion(fx, "tasks:action:pause:" + RUN.canonical()));
        assertTrue(hasRegion(fx, "tasks:action:cancel:" + RUN.canonical()));
        assertFalse(hasRegion(fx, "tasks:action:resume:" + RUN.canonical()), "active order has no resume");
        assertNotNull(fx.click("tasks:action:pause:" + RUN.canonical()));
        assertEquals(1, fx.bus.calls);
        assertEquals("task.pause", fx.bus.last.name());
        assertEquals(Map.of("taskId", RUN.canonical()), fx.bus.last.args());
        assertFalse(fx.bus.lastAttrs.containsKey("confirmToken"));
        assertEquals(0, fx.page.actions().pendingCount(), "synchronous terminal acknowledgement is not pending");
        String pausedText = TasksPageTest.sceneText(fx.scene(1280, 720));
        assertTrue(pausedText.contains("rts.ui.step1.tasks.accepted " + fx.page.actions().lastAcceptedRequestId()),
                pausedText);
        assertTrue(pausedText.contains("rts.ui.step1.order.state.active minecraft:furnace ×1"),
                "UI never optimistically rewrites the active order state to paused");

        // A paused order without a resume request can be explicitly resumed.
        fx.page.activate("tasks:queue-row:" + PAUSED.canonical());
        fx.scene(1280, 720);
        assertTrue(hasRegion(fx, "tasks:action:resume:" + PAUSED.canonical()));
        assertTrue(hasRegion(fx, "tasks:action:cancel:" + PAUSED.canonical()));
        assertFalse(hasRegion(fx, "tasks:action:pause:" + PAUSED.canonical()));
        assertNotNull(fx.click("tasks:action:resume:" + PAUSED.canonical()));
        assertEquals(2, fx.bus.calls);
        assertEquals("task.resume", fx.bus.last.name());
        assertEquals(Map.of("taskId", PAUSED.canonical()), fx.bus.last.args());

        // Cancel still requires the P108 confirmation token and sends nothing before it.
        fx.scene(1280, 720);
        fx.page.activate("tasks:action:cancel:" + PAUSED.canonical());
        assertEquals(2, fx.bus.calls, "requesting cancel confirmation sends nothing");
        String dialog = fx.page.lastConfirmationId();
        assertFalse(dialog.isBlank());
        assertTrue(fx.shell.dialogs().isOpen(dialog));
        assertTrue(fx.shell.dialogs().confirm(dialog));
        assertTrue(fx.shell.tick(12L));
        assertEquals(3, fx.bus.calls);
        assertEquals("task.cancel", fx.bus.last.name());
        assertEquals(Map.of("taskId", PAUSED.canonical()), fx.bus.last.args());
        assertEquals(dialog, fx.bus.lastAttrs.get("confirmToken"));
        String cancelled = TasksPageTest.sceneText(fx.scene(1280, 720));
        assertTrue(cancelled.contains("rts.ui.step1.tasks.accepted " + fx.page.actions().lastAcceptedRequestId()),
                "accepted cancel feedback is visible");
        assertFalse(cancelled.contains("rts.ui.step1.order.state.cancelled"), "UI never invents CANCELLED");
    }

    @Test
    void failedOrderDetailShowsFailureReasonAndCodeButTerminalOrderOffersNoActions() {
        TaskFailure failure = new TaskFailure("RTS-STEP1-008", "rts.automation.step1.order.insufficient_materials",
                Map.of(), false);
        TaskView failed = order(WAITING, TaskState.FAILED, 0, failure);
        Step1OrderQueue.Entry failedEntry = new Step1OrderQueue.Entry(WAITING.canonical(), "minecraft:furnace",
                "minecraft:furnace@0", 1, 0, "FAILED", 3L, false, false, false, false, false, false, "",
                "INIT", "RTS-STEP1-008", "rts.automation.step1.order.insufficient_materials", "plan-1",
                false, false, false, false, false);
        TasksPage.TasksData data = new TasksPage.TasksData(List.of(failed),
                List.of(new QueueSnapshot(new TaskGroup(null, List.of(WAITING), 4L), List.of(failed))),
                List.of(), List.of(), new Step1OrderQueue(9L, "", List.of(failedEntry), false, false, "", ""));
        Fx fx = new Fx(data);
        String text = detailText(fx, WAITING);
        assertTrue(text.contains("rts.ui.step1.order.state.failed"), text);
        assertTrue(text.contains("rts.automation.step1.order.insufficient_materials  RTS-STEP1-008"), text);
        assertFalse(hasRegion(fx, "tasks:action:resume:" + WAITING.canonical()));
        assertFalse(hasRegion(fx, "tasks:action:pause:" + WAITING.canonical()), "terminal order has no pause");
        assertFalse(hasRegion(fx, "tasks:action:cancel:" + WAITING.canonical()), "terminal order has no cancel");
        assertFalse(text.contains("rts.ui.step1.order.state.completed"));
        assertEquals(0, fx.bus.calls);
    }
}
