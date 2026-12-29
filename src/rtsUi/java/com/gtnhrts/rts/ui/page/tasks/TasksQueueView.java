package com.gtnhrts.rts.ui.page.tasks;

import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.core.task.queue.QueueSnapshot;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;

/** Read-only queue order/parent-child display; never reorders or treats terminal members as removed. */
public final class TasksQueueView {
    private TasksQueueView() { }

    /** Leading banner rows before the group/order rows; shared with hit-region mapping. */
    static int bannerRows(TasksPage.TasksData data) {
        return data == null || OrderQueueLabels.blockKey(data.orders()).isEmpty() ? 0 : 1;
    }

    static int rowCount(TasksPage.TasksData data) {
        if (data == null) return 0;
        int rows = bannerRows(data);
        for (QueueSnapshot queue : data.queues()) rows += 1 + queue.members().size();
        return rows;
    }

    static void render(Canvas2D canvas, Rect area, TasksPage.TasksData data, TasksViewState state, ThemeStyle theme, TextMeasurer text) {
        if (data == null || data.queues().isEmpty()) {
            canvas.drawText("rts.ui.tasks.empty.noTasks", new Rect(area.x() + 4.0d, area.y() + 4.0d, Math.max(0.0d, area.w() - 8.0d), 20.0d),
                    TextStyle.of(theme.metric(ThemeKeys.FONT_SCALE), theme.argb(ThemeKeys.TEXT_MUTED), false, TextAlign.LEFT));
            return;
        }
        double rh = TasksListView.rowHeight(theme), scale = theme.metric(ThemeKeys.FONT_SCALE);
        int first = Math.max(0, state.queueScroll()), rowIndex = 0, shown = 0;
        int cap = TasksListView.visibleRows(area, theme);
        canvas.pushClip(area);
        try {
            String banner = OrderQueueLabels.blockKey(data.orders());
            if (!banner.isEmpty()) {
                if (rowIndex++ >= first && shown < cap) {
                    Rect row = new Rect(area.x(), area.y() + shown * rh, area.w(), rh - 1.0d);
                    canvas.fillRect(row, theme.argb(ThemeKeys.BG_PANEL_ALT));
                    canvas.drawText(banner, new Rect(row.x() + 4.0d, row.y() + 2.0d, Math.max(0.0d, row.w() - 8.0d), 16.0d),
                            TextStyle.of(scale, theme.argb(ThemeKeys.WARN), false, TextAlign.LEFT));
                    shown++;
                }
            }
            for (QueueSnapshot queue : data.queues()) {
                String groupId = queue.group().parentId() == null ? "" : queue.group().parentId().canonical();
                if (rowIndex++ < first) { /* scrolled off */ } else if (shown < cap) {
                    Rect row = new Rect(area.x(), area.y() + shown * rh, area.w(), rh - 1.0d);
                    canvas.fillRect(row, theme.argb(ThemeKeys.BG_PANEL));
                    int sumDone = 0, sumTotal = 0; boolean knownTotals = !queue.members().isEmpty();
                    for (TaskView member : queue.members()) {
                        if (member.progress().total() <= 0) { knownTotals = false; break; }
                        sumDone += member.progress().done(); sumTotal += member.progress().total();
                    }
                    String groupLine = (groupId.isEmpty() ? "root" : groupId) + " (" + queue.members().size() + ")"
                            + (knownTotals ? " " + sumDone + "/" + sumTotal : "");
                    canvas.drawText(groupLine, new Rect(row.x() + 4.0d, row.y() + 2.0d, Math.max(0.0d, row.w() - 8.0d), 16.0d),
                            TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
                    shown++;
                }
                for (TaskView task : queue.members()) {
                    if (rowIndex++ < first) continue;
                    if (shown >= cap) break;
                    Rect row = new Rect(area.x(), area.y() + shown * rh, area.w(), rh - 1.0d);
                    boolean selected = task.id().canonical().equals(state.selectedTaskId());
                    if (selected) canvas.fillRoundRect(row, theme.argb(ThemeKeys.BG_PANEL_ALT), 5);
                    String prefix = task.spec().parent() != null ? "  - " : "  ";
                    var order = data.orders().find(task.id().canonical());
                    if (order.isPresent()) {
                        renderOrderRow(canvas, row, prefix, queue.position(task.id()) + 1, task, order.get(), data,
                                theme, text, scale);
                    } else {
                        String blocked = TasksListView.report(data, task.id()).map(r -> r.blockingReason()).orElse(null) == null ? ""
                                : " " + TasksListView.report(data, task.id()).orElseThrow().blockingReason().messageKey();
                        String line = prefix + (queue.position(task.id()) + 1) + ". " + task.spec().titleKey() + " [" + task.state().name() + "]" + blocked;
                        canvas.drawText(line, new Rect(row.x() + 6, row.y(), row.w() - 12, row.h()),
                                TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
                    }
                    shown++;
                }
            }
        } finally { canvas.popClip(); }
    }

    /**
     * Craft-order row: position, translated title, then the live queue state (active/waiting/paused/
     * resume-requested/RECOVERING) plus recipe and stage. The state token leads the label so the
     * renderer translates it; accepted tasks never render as completed unless their state is so.
     */
    private static void renderOrderRow(Canvas2D canvas, Rect row, String prefix, int position, TaskView task,
            Step1OrderQueue.Entry order, TasksPage.TasksData data, ThemeStyle theme, TextMeasurer text, double scale) {
        double x = row.x() + 6.0d;
        String lead = prefix + position + ". ";
        double w = Math.max(0.0d, row.w() - 12.0d);
        double leadW = Math.min(w * 0.24d, text.width(lead, scale) + 2.0d);
        canvas.drawText(lead, new Rect(x, row.y(), leadW, row.h()),
                TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
        String title = task.spec().titleKey();
        double titleW = Math.min(w * 0.34d, text.width(title, scale) + 4.0d);
        canvas.drawText(title, new Rect(x + leadW, row.y(), titleW, row.h()),
                TextStyle.of(scale, theme.argb(ThemeKeys.ACCENT), false, TextAlign.LEFT));
        double detailX = x + leadW + titleW;
        String detail = OrderQueueLabels.detailKey(order);
        double detailW = Math.max(0.0d, w - leadW - titleW);
        canvas.drawText(detail, new Rect(detailX, row.y(), detailW, row.h()),
                TextStyle.of(scale, order.recovering() ? theme.argb(ThemeKeys.WARN) : theme.argb(ThemeKeys.TEXT),
                        false, TextAlign.LEFT));
    }
}
