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
    static List<ActionButton> buttons(Rect area, TaskView task, ThemeStyle theme, TasksActions actions) {
        List<ActionButton> out = new ArrayList<>();
        if (task == null || area == null || theme == null) return out;
        double y = area.y() + Math.max(0.0d, area.h() - 30.0d), w = Math.min(84.0d, Math.max(40.0d, (area.w() - 12.0d) / 5.0d));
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
        out.add(new ActionButton("locate", "rts.ui.tasks.action.locate", new Rect(x, y, w, 22.0d),
                !task.state().isTerminal() && !busy(actions, "task.locate:" + id, true)));
        return out;
    }
    private static boolean busy(TasksActions actions, String key, boolean withConfirmation) {
        return actions != null && (actions.isPending(key) || withConfirmation && actions.hasPendingConfirmation(key));
    }
    static void render(Canvas2D canvas, Rect area, TasksPage.TasksData data, TasksViewState state, ThemeStyle theme, TextMeasurer text, TasksActions actions) {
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
        lines.add(task.id().canonical() + "  " + task.state().name());
        Optional<TaskDiagnosticReport> report = TasksListView.report(data, task.id());
        if (task.progress().total() > 0) lines.add("progress " + task.progress().done() + "/" + task.progress().total() + " " + task.progress().detailKey());
        else lines.add("progress " + task.progress().detailKey());
        if (task.failure() != null) lines.add(task.failure().code() + " " + task.failure().messageKey() + " retryable=" + task.failure().retryable());
        if (report.isPresent() && report.get().blockingReason() != null) {
            TaskBlockReason reason = report.get().blockingReason();
            lines.add(reason.reasonCode() + " " + reason.messageKey());
            for (var evidence : reason.evidence()) lines.add(evidence.key() + "=" + (evidence.sensitive() ? "***" : evidence.value()));
        }
        String failure = actions == null ? "" : actions.failureMessageKey();
        if (!failure.isEmpty()) lines.add(failure);
        for (String line : lines) {
            if (y + lineH > area.y() + area.h() - 32.0d) break;
            TextLayout.Result layout = TextLayout.layout(text, line, scale, width, 1, TextAlign.LEFT);
            canvas.pushTranslate(area.x() + 6.0d, y);
            canvas.drawText(layout, TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
            canvas.pop(); y += lineH;
        }
        for (ActionButton button : buttons(area, task, theme, actions)) {
            canvas.fillRoundRect(button.bounds(), theme.argb(button.enabled() ? ThemeKeys.BG_PANEL_ALT : ThemeKeys.BG_PANEL), theme.metric(ThemeKeys.RADIUS_SM));
            canvas.strokeRoundRect(button.bounds(), theme.argb(button.enabled() ? ThemeKeys.BORDER : ThemeKeys.TEXT_MUTED), Math.max(1.0d, theme.metric(ThemeKeys.BORDER_WIDTH)), theme.metric(ThemeKeys.RADIUS_SM));
            canvas.drawText(button.labelKey(), new Rect(button.bounds().x() + 3.0d, button.bounds().y() + 3.0d, Math.max(0.0d, button.bounds().w() - 6.0d), 16.0d),
                    TextStyle.of(scale, theme.argb(button.enabled() ? ThemeKeys.TEXT : ThemeKeys.TEXT_MUTED), false, TextAlign.LEFT));
        }
    }
}
