package com.gtnhrts.rts.ui.page.tasks;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.core.task.diag.*;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;

/** Read-only task list renderer; visible rows/filter only, never mutates TaskView. */
public final class TasksListView {
    private TasksListView() { }
    static double rowHeight(ThemeStyle theme) { return Math.max(22.0d, 13.0d * theme.metric(ThemeKeys.FONT_SCALE) + 8.0d); }
    static int visibleRows(Rect area, ThemeStyle theme) { return Math.max(1, (int) Math.floor(Math.max(0.0d, area.h()) / rowHeight(theme))); }
    static Optional<TaskDiagnosticReport> report(TasksPage.TasksData data, TaskId id) {
        if (data == null || id == null) return Optional.empty();
        for (TaskDiagnosticReport r : data.reports()) if (r.taskId().equals(id)) return Optional.of(r);
        return Optional.empty();
    }
    static List<TaskView> filtered(TasksPage.TasksData data, TasksViewState state) {
        if (data == null) return List.of();
        List<TaskView> out = new ArrayList<>();
        for (TaskView task : data.tasks()) {
            if (!state.filter("task").isEmpty() && !task.id().canonical().equals(state.filter("task"))) continue;
            if (!state.filter("status").isEmpty() && !task.state().name().equalsIgnoreCase(state.filter("status"))) continue;
            Optional<TaskDiagnosticReport> report = report(data, task.id());
            if (!state.filter("reason").isEmpty() && report.map(r -> r.blockingReason() != null
                    && r.blockingReason().reasonCode().equals(state.filter("reason"))).orElse(false) == false) continue;
            if (!state.filter("severity").isEmpty() && report.map(r -> r.blockingReason() != null
                    && r.blockingReason().severity().name().equalsIgnoreCase(state.filter("severity"))).orElse(false) == false) continue;
            if (!state.filter("module").isEmpty() && !task.spec().titleKey().contains(state.filter("module"))) continue;
            out.add(task);
        }
        return List.copyOf(out);
    }
    static void render(Canvas2D canvas, Rect area, TasksPage.TasksData data, TasksViewState state, ThemeStyle theme, TextMeasurer text) {
        if (canvas == null || area == null || theme == null || text == null) return;
        List<TaskView> tasks = filtered(data, state);
        if (tasks.isEmpty()) {
            canvas.drawText("rts.ui.tasks.empty.noTasks", pad(area, 4), TextStyle.of(theme.metric(ThemeKeys.FONT_SCALE), theme.argb(ThemeKeys.TEXT_MUTED), false, TextAlign.LEFT));
            return;
        }
        double rh = rowHeight(theme), scale = theme.metric(ThemeKeys.FONT_SCALE);
        int first = Math.max(0, state.taskScroll());
        int count = visibleRows(area, theme);
        Rect clip = new Rect(area.x(), area.y(), Math.max(0.0d, area.w()), Math.max(0.0d, area.h()));
        canvas.pushClip(clip);
        try {
            for (int i = first; i < Math.min(tasks.size(), first + count); i++) {
                TaskView task = tasks.get(i);
                Rect row = new Rect(area.x(), area.y() + (i - first) * rh, area.w(), rh - 2.0d);
                boolean selected = task.id().canonical().equals(state.selectedTaskId());
                if (selected) canvas.fillRect(row, theme.argb(ThemeKeys.BG_PANEL_ALT));
                canvas.strokeRect(row, theme.argb(selected ? ThemeKeys.FOCUS : ThemeKeys.BORDER), Math.max(1.0d, theme.metric(ThemeKeys.BORDER_WIDTH)));
                String stateColor = task.state() == TaskState.FAILED || task.state() == TaskState.NEEDS_ATTENTION ? ThemeKeys.DANGER
                        : task.state() == TaskState.PAUSED || task.state() == TaskState.WAITING ? ThemeKeys.WARN
                        : task.state().isTerminal() ? ThemeKeys.TEXT_MUTED : ThemeKeys.ACCENT;
                canvas.fillRect(new Rect(row.x() + 2.0d, row.y() + 4.0d, 3.0d, Math.max(0.0d, row.h() - 8.0d)), theme.argb(stateColor));
                String line = task.spec().titleKey() + "  " + task.state().name();
                if (task.failure() != null) line += "  " + task.failure().code();
                TextLayout.Result layout = TextLayout.layout(text, line, scale, Math.max(0.0d, row.w() - 16.0d), 1, TextAlign.LEFT);
                canvas.pushTranslate(row.x() + 8.0d, row.y() + Math.max(1.0d, (row.h() - layout.height()) / 2.0d));
                canvas.drawText(layout, TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
                canvas.pop();
                if (task.progress().total() > 0) {
                    double fraction = Math.min(1.0d, (double) task.progress().done() / task.progress().total());
                    double barW = Math.max(8.0d, Math.min(80.0d, row.w() * 0.15d));
                    Rect track = new Rect(row.x() + row.w() - barW - 4.0d, row.y() + row.h() / 2.0d - 2.0d, barW, 4.0d);
                    canvas.fillRect(track, theme.argb(ThemeKeys.BG_PANEL));
                    canvas.fillRect(new Rect(track.x(), track.y(), barW * fraction, 4.0d), theme.argb(stateColor));
                }
            }
        } finally { canvas.popClip(); }
    }
    private static Rect pad(Rect r, double p) { return new Rect(r.x() + p, r.y() + p, Math.max(0.0d, r.w() - p * 2.0d), Math.max(10.0d, r.h() - p * 2.0d)); }
}
