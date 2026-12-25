package com.gtnhrts.rts.ui.page.tasks;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.core.task.queue.QueueSnapshot;
import com.gtnhrts.rts.ui.kit.canvas.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TasksQueueTest {
    private static String text(DrawList frame) {
        StringBuilder b = new StringBuilder();
        for (DrawOp op : frame.ops()) if (!op.text().isEmpty()) b.append(op.text()).append('\n');
        return b.toString();
    }
    @Test
    void queueKeepsGroupOrderAndTerminalMembersAndSelectionNeverReorders() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        List<TaskId> before = f.data.queues().get(0).orderedIds();
        assertEquals(List.of(TasksPageTest.FAILED, TasksPageTest.RUN, TasksPageTest.DONE), before);
        f.page.activate("tasks:tab:queue");
        f.scene(1280, 720);
        assertEquals(TasksTabs.QUEUE, f.page.viewState().tab());
        List<String> regionIds = f.page.hitRegions().stream().map(r -> r.id()).filter(id -> id.startsWith("tasks:queue-row:")).toList();
        assertEquals(List.of("tasks:queue-row:" + TasksPageTest.FAILED.canonical(), "tasks:queue-row:" + TasksPageTest.RUN.canonical(),
                "tasks:queue-row:" + TasksPageTest.DONE.canonical()), regionIds);
        assertTrue(f.click("tasks:queue-row:" + TasksPageTest.DONE.canonical()).handled());
        assertEquals(TasksPageTest.DONE.canonical(), f.page.viewState().selectedTaskId());
        assertEquals(before, f.data.queues().get(0).orderedIds());
        assertEquals(List.of(TasksPageTest.FAILED, TasksPageTest.RUN, TasksPageTest.DONE), f.data.queues().get(0).orderedIds());
        assertEquals(0, f.bus.calls);
    }
    @Test
    void parentChildIndentComesFromParentWhilePositionsStayOpaqueOrder() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        List<TaskView> sample = TasksPageTest.tasks();
        TasksPage.TasksData data = new TasksPage.TasksData(sample,
                List.of(new QueueSnapshot(new TaskGroup(null, List.of(TasksPageTest.RUN, TasksPageTest.PAUSED), 3L),
                        List.of(sample.get(0), sample.get(1)))), f.data.reports(), f.data.diagnostics());
        Canvas2D canvas = new Canvas2D(1000, 500);
        TasksQueueView.render(canvas, new Rect(0, 0, 1000, 500), data, f.page.viewState(), f.theme, TasksPageTest.TEXT);
        DrawList list = canvas.finish();
        String out = text(list);
        assertTrue(out.contains("1. rts.test.task.run"), out);
        assertTrue(out.contains("2. rts.test.task.paused"), out);
        assertTrue(out.contains("- 2. rts.test.task.paused"), out);
        assertTrue(out.contains("root (2) 2/8"), out);
        assertTrue(out.contains("rts.test.blocked"), out);
        assertTrue(canvas.invalidOps().isEmpty());
    }
    @Test
    void overviewOnlyAggregatesReadOnlyTasksAndRanksBlockedReasons() {
        TasksPageTest.Fx f = new TasksPageTest.Fx(TasksPageTest.sampleData());
        TasksOverviewView.Overview overview = TasksOverviewView.compute(f.data);
        assertEquals(4, overview.totalTasks());
        assertEquals(1, overview.running());
        assertEquals(1, overview.pending());
        assertEquals(1, overview.failed());
        assertEquals(1, overview.blocked());
        assertEquals(1, overview.diagnostics());
        assertEquals(Map.of(TaskState.RUNNING, 1, TaskState.PAUSED, 1, TaskState.FAILED, 1, TaskState.COMPLETED, 1), overview.states());
        assertEquals(List.of(new TasksOverviewView.BlockCount("rts.test.blocked", 1)), overview.topBlocked());
        f.page.activate("tasks:tab:overview");
        String out = TasksPageTest.sceneText(f.scene(1280, 720));
        assertTrue(out.contains("total=4"), out);
        assertTrue(out.contains("rts.test.blocked"), out);
        assertTrue(out.contains("RUNNING=1"), out);
        assertThrows(UnsupportedOperationException.class, () -> overview.states().clear());
        assertThrows(UnsupportedOperationException.class, () -> overview.topBlocked().clear());
        assertEquals(TasksOverviewView.compute(null).totalTasks(), 0);
        assertEquals(0, TasksOverviewView.compute(TasksPage.TasksData.empty()).states().size());
    }
    @Test
    void emptyQueueShowsReadOnlyEmptyKeyAndScrollingOnlyAffectsWindowNotData() {
        TasksPage.TasksData empty = new TasksPage.TasksData(TasksPageTest.tasks(), List.of(), List.of(), List.of());
        TasksPageTest.Fx f = new TasksPageTest.Fx(empty);
        f.page.activate("tasks:tab:queue");
        DrawList frame = f.scene(1000, 500);
        assertTrue(text(frame).contains("rts.ui.tasks.empty.noTasks"));
        f.page.scrollBy(1);
        assertEquals(5, f.page.viewState().queueScroll());
        assertEquals(empty.queues(), f.data.queues());
        assertThrows(UnsupportedOperationException.class, () -> empty.queues().add(null));
    }
}
