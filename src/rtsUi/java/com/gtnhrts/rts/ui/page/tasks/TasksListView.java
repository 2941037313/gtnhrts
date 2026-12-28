package com.gtnhrts.rts.ui.page.tasks;

import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticReport;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.hit.HitRegion;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;

/** Order board over the actual task snapshot. History is limited to retained terminal tasks. */
public final class TasksListView {
    private TasksListView() {}
    static double rowHeight(ThemeStyle theme) { return Math.max(36, 24 * theme.metric(FONT_SCALE) + 10); }
    static int visibleRows(Rect area, ThemeStyle theme) { return (int) Math.floor(Math.max(0, area.h()) / rowHeight(theme)); }
    static Optional<TaskDiagnosticReport> report(TasksPage.TasksData data, TaskId id) {
        if (data == null || id == null) return Optional.empty();
        for (TaskDiagnosticReport r : data.reports()) if (r.taskId().equals(id)) return Optional.of(r);
        return Optional.empty();
    }
    static boolean history(TasksViewState state) { return "HISTORY".equals(state.filter("status")); }
    private static boolean issue(TaskView t) { return t.state() == TaskState.FAILED || t.state() == TaskState.NEEDS_ATTENTION; }
    static List<TaskView> filtered(TasksPage.TasksData data, TasksViewState state) {
        if (data == null) return List.of();
        List<TaskView> out = new ArrayList<>();
        for (TaskView task : data.tasks()) {
            if (!state.filter("task").isEmpty() && !task.id().canonical().equals(state.filter("task"))) continue;
            boolean matches = switch (state.filter("status")) {
                case "HISTORY" -> task.state().isTerminal();
                case "ISSUES" -> issue(task);
                case "" -> !task.state().isTerminal() || issue(task);
                default -> task.state().name().equalsIgnoreCase(state.filter("status"));
            };
            if (!matches) continue;
            if (!state.filter("reason").isEmpty() || !state.filter("severity").isEmpty()) {
                var reason = report(data, task.id()).map(TaskDiagnosticReport::blockingReason).orElse(null);
                if (reason == null || !state.filter("reason").isEmpty() && !reason.reasonCode().equals(state.filter("reason"))) continue;
                if (!state.filter("severity").isEmpty() && !reason.severity().name().equalsIgnoreCase(state.filter("severity"))) continue;
            }
            if (!state.filter("module").isEmpty() && !task.spec().titleKey().contains(state.filter("module"))) continue;
            out.add(task);
        }
        return List.copyOf(out);
    }
    static void button(Canvas2D c, ThemeStyle t, Rect r, String label, boolean selected) {
        if (r.w() <= 4 || r.h() <= 0) return;
        if (selected) c.fillRoundRect(r, t.argb(BG_PANEL_ALT), 5);
        c.drawText(label, new Rect(r.x() + 2, r.y(), r.w() - 4, r.h()),
                TextStyle.of(t.metric(FONT_SCALE), t.argb(selected ? ACCENT : TEXT_MUTED), false, TextAlign.CENTER));
    }
    static void render(Canvas2D c, Rect area, TasksPage.TasksData data, TasksViewState state, ThemeStyle t, List<HitRegion> out,
            boolean recipeShortcuts) {
        List<TaskView> tasks = filtered(data, state);
        boolean history = history(state), issues = "ISSUES".equals(state.filter("status"));
        String heading = history ? "allHistory" : issues ? "issues" : "queue";
        double filterWidth = !history ? Math.min(108, area.w() * .32) : 0;
        double startWidth = !history && !issues && area.w() >= 310 ? 112 : 0;
        header(c, t, area, history ? "CLOCK" : "LIST", heading, tasks.size(), filterWidth + startWidth);
        if (!history) {
            Rect filter = new Rect(area.x() + area.w() - filterWidth, area.y(), filterWidth, 23);
            button(c, t, filter, issues ? "rts.ui.tasks.all" : "rts.ui.tasks.issues", true);
            out.add(new HitRegion(issues ? "tasks:filter:" : "tasks:filter:ISSUES", filter, area, 2, true));
            if (startWidth > 0) button(c, t, new Rect(filter.x() - startWidth, filter.y(), startWidth, 23), "rts.ui.tasks.startAll", false);
        }
        boolean foot = area.h() >= 140;
        Rect body = new Rect(area.x(), area.y() + 28, area.w(), Math.max(0, area.h() - 28 - (foot ? 28 : 0)));
        if (foot) {
            String[] keys = history ? new String[]{"reorder", "forget"} : new String[]{"quick", "patterns", "clear"};
            for (int i = 0; i < keys.length; i++) {
                double width = area.w() / keys.length;
                Rect cell = new Rect(area.x() + i * width, area.y() + area.h() - 24, width - 3, 23);
                c.fillRoundRect(cell, t.argb(BG_PANEL_ALT), 5);
                boolean linked = recipeShortcuts && !history && i < 2;
                button(c, t, cell, "rts.ui.tasks." + keys[i], linked);
                if (linked) out.add(new HitRegion("tasks:" + keys[i], cell, area, 2, true));
            }
        }
        if (tasks.isEmpty()) {
            empty(c, t, body, history ? "rts.ui.tasks.empty.history" : "rts.ui.tasks.empty.noTasks", !issues && !history,
                    recipeShortcuts ? out : null);
            return;
        }
        int count = visibleRows(body, t), first = Math.min(state.taskScroll(), Math.max(0, tasks.size() - count));
        for (int i = first; i < Math.min(tasks.size(), first + count); i++) {
            TaskView task = tasks.get(i);
            row(c, t, body, i - first, task, task.id().canonical().equals(state.selectedTaskId()), out);
        }
        if (count > 0 && tasks.size() > count) {
            double thumb = Math.max(10, body.h() * count / tasks.size());
            double offset = first * (body.h() - thumb) / (tasks.size() - count);
            c.fillRoundRect(new Rect(body.x() + body.w() - 2, body.y() + offset, 2, thumb), t.argb(TEXT_MUTED), 1);
        }
    }
    static void recent(Canvas2D c, Rect area, TasksPage.TasksData data, ThemeStyle t, List<HitRegion> out) {
        List<TaskView> past = data.tasks().stream().filter(v -> v.state().isTerminal()).toList();
        header(c, t, area, "CLOCK", "recent", past.size(), 100);
        Rect all = new Rect(area.x() + area.w() - 100, area.y(), 100, 23);
        button(c, t, all, "rts.ui.tasks.allHistory", true);
        out.add(new HitRegion("tasks:filter:HISTORY", all, area, 2, true));
        Rect body = new Rect(area.x(), area.y() + 28, area.w(), Math.max(0, area.h() - 28));
        if (past.isEmpty()) empty(c, t, body, "rts.ui.tasks.empty.history", false, null);
        for (int i = 0; i < Math.min(past.size(), visibleRows(body, t)); i++) {
            row(c, t, body, i, past.get(past.size() - i - 1), false, out);
        }
    }
    private static void header(Canvas2D c, ThemeStyle t, Rect a, String icon, String key, int count, double reserved) {
        c.drawIcon(icon, new Rect(a.x() + 3, a.y() + 4, 15, 15), t.argb(ACCENT));
        c.drawText("rts.ui.tasks." + key + "  " + count, new Rect(a.x() + 24, a.y(), a.w() - reserved - 26, 23),
                TextStyle.of(t.metric(FONT_SCALE), t.argb(TEXT), false, TextAlign.LEFT));
    }
    private static void empty(Canvas2D c, ThemeStyle t, Rect r, String label, boolean choose, List<HitRegion> shortcuts) {
        double middle = r.y() + r.h() / 2;
        if (r.h() >= 80) c.drawIcon(choose ? "QUEUE_ADD" : "CLOCK", new Rect(r.x() + r.w() / 2 - 11, middle - 38, 22, 22), t.argb(TEXT_MUTED));
        button(c, t, new Rect(r.x(), middle - 12, r.w(), 22), label, false);
        if (choose && r.h() >= 80) {
            double width = Math.min(150, r.w());
            Rect cell = new Rect(r.x() + (r.w() - width) / 2, middle + 14, width, 23);
            c.fillRoundRect(cell, t.argb(BG_PANEL_ALT), 5);
            button(c, t, cell, "rts.ui.tasks.choose", shortcuts != null);
            if (shortcuts != null) shortcuts.add(new HitRegion("tasks:patterns", cell, r, 2, true));
        }
    }
    private static void row(Canvas2D c, ThemeStyle t, Rect area, int index, TaskView task, boolean selected, List<HitRegion> out) {
        double pitch = rowHeight(t), scale = t.metric(FONT_SCALE);
        Rect r = new Rect(area.x(), area.y() + index * pitch, area.w() - 4, pitch - 2);
        out.add(new HitRegion("tasks:row:" + task.id().canonical(), r, area, 1, true));
        if (selected) c.fillRoundRect(r, t.argb(BG_PANEL_ALT), 5);
        c.fillRect(new Rect(r.x() + 4, r.y() + r.h(), r.w() - 8, 1), t.argb(BORDER));
        String color = issue(task) ? DANGER : switch (task.state()) {
            case WAITING, PAUSED -> WARN;
            case RUNNING -> ACCENT;
            case COMPLETED -> OK;
            default -> TEXT_MUTED;
        };
        String icon = switch (task.state()) {
            case RUNNING -> "PLAY";
            case COMPLETED -> "CHECK";
            case WAITING, PAUSED -> "CLOCK";
            default -> "TASK";
        };
        c.drawIcon(icon, new Rect(r.x() + 5, r.y() + r.h() / 2 - 8, 16, 16), t.argb(color));
        boolean known = task.progress().total() > 0;
        double bar = known ? Math.min(92, r.w() * .24) : 0;
        double w = r.w() - 36 - bar;
        c.drawText(task.spec().titleKey(), new Rect(r.x() + 28, r.y(), w, r.h() / 2), TextStyle.of(scale, t.argb(TEXT), false, TextAlign.LEFT));
        String status = "rts.ui.tasks.status." + task.state() + (task.failure() == null ? "" : "  " + task.failure().code());
        c.drawText(status, new Rect(r.x() + 28, r.y() + r.h() / 2, w, r.h() / 2), TextStyle.of(scale, t.argb(color), false, TextAlign.LEFT));
        if (known) {
            double x = r.x() + r.w() - bar - 4;
            c.drawText(task.progress().done() + "/" + task.progress().total(), new Rect(x, r.y(), bar, r.h() - 8),
                    TextStyle.of(scale, t.argb(TEXT_MUTED), false, TextAlign.CENTER));
            Rect track = new Rect(x, r.y() + r.h() - 8, bar, 4);
            c.fillRoundRect(track, t.argb(BORDER), 2);
            double ratio = Math.min(1, (double) task.progress().done() / task.progress().total());
            if (ratio > 0) c.fillRoundRect(new Rect(x, track.y(), bar * ratio, 4), t.argb(color), 2);
        }
    }
}
