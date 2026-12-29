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
        return buttons(area, task, null, actions, locateAvailable);
    }

    /**
     * State-dependent action set. RECOVERING orders only expose cancel/abandon and locate: no pause
     * and no continue button is rendered, so a legacy order can never be resumed from the UI.
     */
    static List<ActionButton> buttons(Rect area, TaskView task, Step1OrderQueue.Entry order,
            TasksActions actions, boolean locateAvailable) {
        List<ActionButton> out = new ArrayList<>();
        if (task == null || area == null || area.h() < 30 || area.w() < 80) return out;
        double y = area.y() + area.h() - 26;
        String id = task.id().canonical();
        boolean recovering = task.state() == TaskState.RECOVERING || (order != null && order.recovering());
        boolean terminal = task.state().isTerminal();
        boolean pause = order != null ? (!recovering && order.canPause())
                : (task.state() == TaskState.RUNNING || task.state() == TaskState.WAITING
                    || task.state() == TaskState.READY);
        pause = pause && !busy(actions, "task.pause:" + id, true);
        boolean resume = order != null ? OrderQueueLabels.canOfferResume(order)
                : task.state() == TaskState.PAUSED;
        resume = resume && !busy(actions, "task.resume:" + id, true);
        boolean cancel = order != null ? OrderQueueLabels.canOfferCancel(order, terminal) : !terminal;
        cancel = cancel && !busy(actions, "task.cancel:" + id, true);
        int slots = (pause ? 1 : 0) + (resume ? 1 : 0) + (cancel ? 1 : 0) + 1;
        double w = Math.floor((area.w() - 20) / Math.max(1, slots));
        double x = area.x() + 4.0d;
        if (pause) {
            out.add(new ActionButton("pause", "rts.ui.tasks.action.pause", new Rect(x, y, w, 22.0d), true));
            x += w + 4.0d;
        }
        if (resume) {
            out.add(new ActionButton("resume", "rts.ui.tasks.action.resume", new Rect(x, y, w, 22.0d), true));
            x += w + 4.0d;
        }
        if (cancel) {
            out.add(new ActionButton("cancel", "rts.ui.tasks.action.cancel", new Rect(x, y, w, 22.0d), true));
            x += w + 4.0d;
        }
        out.add(new ActionButton("locate", locateAvailable ? "rts.ui.tasks.action.locate" : "rts.ui.tasks.locateUnavailable",
                new Rect(x, y, w, 22), locateAvailable && !terminal && !busy(actions, "task.locate:" + id, true)));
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
        Step1OrderQueue.Entry order = data == null ? null
                : data.orders().find(task.id().canonical()).orElse(null);
        if (order != null) {
            lines.add(OrderQueueLabels.detailKey(order));
            String phase = OrderQueueLabels.phaseKey(order);
            if (!phase.isBlank()) lines.add(phase);
            if (!order.failureMessageKey().isBlank()) {
                lines.add(order.failureMessageKey() + (order.failureCode().isBlank() ? "" : "  " + order.failureCode()));
            } else if (!order.failureCode().isBlank()) {
                lines.add("rts.ui.step1.order.failure " + order.failureCode());
            }
            String hint = OrderQueueLabels.hintKey(order);
            if (!hint.isBlank()) lines.add(hint);
        }
        String failure = actions == null ? "" : actions.failureMessageKey();
        if (!failure.isEmpty()) {
            lines.add(failure);
            if (actions.failed()) lines.add("rts.ui.step1.tasks.failureCode " + actions.failureCode());
        } else if (actions != null && actions.lastResult() != null && !actions.lastResult().pending()
                && actions.lastResult().ok()) {
            // Accepted command acknowledgement only; task state comes from the task row, never from ok=true.
            lines.add("rts.ui.step1.tasks.accepted " + actions.lastAcceptedRequestId());
            String message = actions.lastResult().messageKey();
            if (message != null && !message.isBlank()) lines.add(message);
        }
        for (String line : lines) {
            if (y + lineH > area.y() + area.h() - 32.0d) break;
            canvas.drawText(line, new Rect(area.x() + 6, y, width, lineH), TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
            y += lineH;
        }
        for (ActionButton button : buttons(area, task, order, actions, locateAvailable)) {
            canvas.fillRoundRect(button.bounds(), theme.argb(ThemeKeys.BG_PANEL_ALT), 5);
            String color = !button.enabled() ? ThemeKeys.TEXT_MUTED : button.action().equals("cancel") ? ThemeKeys.DANGER : ThemeKeys.ACCENT;
            canvas.drawText(button.labelKey(), button.bounds(), TextStyle.of(scale, theme.argb(color), false, TextAlign.CENTER));
        }
    }
}
