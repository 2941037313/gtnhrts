package com.gtnhrts.rts.ui.page.tasks;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.core.task.diag.*;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;

/** Selected-task read-only detail with progress, failure, blocking reason and local action regions. */
public final class TasksDetailView {
    public record ActionButton(String action, String labelKey, Rect bounds, boolean enabled) { }
    private TasksDetailView() { }
    static List<ActionButton> buttons(Rect area, TaskView task, TasksActions actions, boolean locateAvailable) {
        List<ActionButton> out = new ArrayList<>();
        if (task == null || area == null || area.h() < 30 || area.w() < 80) return out;
        double y = area.y() + area.h() - 26, w = Math.floor((area.w() - 20) / 4);
        double x = area.x() + 4.0d;
        String id = task.id().canonical();
        out.add(new ActionButton("pause", "rts.ui.tasks.action.pause", new Rect(x, y, w, 22.0d),
                (task.state() == TaskState.RUNNING || task.state() == TaskState.WAITING) && !busy(actions, "task.pause:" + id, true)));
        x += w + 4.0d;
        out.add(new ActionButton("resume", "rts.ui.tasks.action.resume", new Rect(x, y, w, 22.0d),
                task.state() == TaskState.PAUSED && !busy(actions, "task.resume:" + id, true)));
        x += w + 4.0d;
        out.add(new ActionButton("cancel", "rts.ui.tasks.action.cancel", new Rect(x, y, w, 22.0d),
                !task.state().isTerminal() && !busy(actions, "task.cancel:" + id, true)));
        x += w + 4.0d;
        out.add(new ActionButton("locate", locateAvailable ? "rts.ui.tasks.action.locate" : "rts.ui.tasks.locateUnavailable",
                new Rect(x, y, w, 22), locateAvailable && !task.state().isTerminal() && !busy(actions, "task.locate:" + id, true)));
        return out;
    }
    private static boolean busy(TasksActions actions, String key, boolean withConfirmation) {
        return actions != null && (actions.isPending(key) || withConfirmation && actions.hasPendingConfirmation(key));
    }
    static void render(Canvas2D canvas, Rect area, TasksPage.TasksData data, TasksViewState state, ThemeStyle theme, TasksActions actions, boolean locateAvailable) {
        TaskView task = null;
        if (data != null) for (TaskView v : data.tasks()) if (v.id().canonical().equals(state.selectedTaskId())) task = v;
        if (task == null) {
            canvas.drawText("rts.ui.tasks.empty.noTasks", new Rect(area.x() + 6.0d, area.y() + 6.0d, Math.max(0.0d, area.w() - 12.0d), 20.0d),
                    TextStyle.of(theme.metric(ThemeKeys.FONT_SCALE), theme.argb(ThemeKeys.TEXT_MUTED), false, TextAlign.LEFT));
            return;
        }
        double scale = theme.metric(ThemeKeys.FONT_SCALE), y = area.y() + 6.0d, width = Math.max(0.0d, area.w() - 12.0d), lineH = 12.0d * scale + 4.0d;
        List<String> lines = new ArrayList<>();
        lines.add(task.spec().titleKey());
        lines.add("rts.ui.tasks.status." + task.state() + "  " + task.id().canonical());
        Optional<TaskDiagnosticReport> report = TasksListView.report(data, task.id());
        lines.add(task.progress().detailKey() + (task.progress().total() > 0 ? "  " + task.progress().done() + "/" + task.progress().total() : ""));
        if (task.failure() != null) lines.add(task.failure().messageKey() + "  " + task.failure().code());
        if (report.isPresent() && report.get().blockingReason() != null) {
            TaskBlockReason reason = report.get().blockingReason();
            lines.add(reason.messageKey() + "  " + reason.reasonCode());
            for (var evidence : reason.evidence()) lines.add(evidence.key() + "=" + (evidence.sensitive() ? "***" : evidence.value()));
        }
        String failure = actions == null ? "" : actions.failureMessageKey();
        if (!failure.isEmpty()) lines.add(failure);
        for (String line : lines) {
            if (y + lineH > area.y() + area.h() - 32.0d) break;
            canvas.drawText(line, new Rect(area.x() + 6, y, width, lineH), TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
            y += lineH;
        }
        for (ActionButton button : buttons(area, task, actions, locateAvailable)) {
            canvas.fillRoundRect(button.bounds(), theme.argb(ThemeKeys.BG_PANEL_ALT), 5);
            String color = !button.enabled() ? ThemeKeys.TEXT_MUTED : button.action().equals("cancel") ? ThemeKeys.DANGER : ThemeKeys.ACCENT;
            canvas.drawText(button.labelKey(), button.bounds(), TextStyle.of(scale, theme.argb(color), false, TextAlign.CENTER));
        }
    }
}
