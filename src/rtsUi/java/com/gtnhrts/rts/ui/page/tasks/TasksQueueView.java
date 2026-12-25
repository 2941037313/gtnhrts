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
                    if (selected) canvas.fillRect(row, theme.argb(ThemeKeys.BG_PANEL_ALT));
                    String prefix = task.spec().parent() != null ? "  - " : "  ";
                    String blocked = TasksListView.report(data, task.id()).map(r -> r.blockingReason()).orElse(null) == null ? ""
                            : " " + TasksListView.report(data, task.id()).orElseThrow().blockingReason().messageKey();
                    String line = prefix + (queue.position(task.id()) + 1) + ". " + task.spec().titleKey() + " [" + task.state().name() + "]" + blocked;
                    TextLayout.Result layout = TextLayout.layout(text, line, scale, Math.max(0.0d, row.w() - 12.0d), 1, TextAlign.LEFT);
                    canvas.pushTranslate(row.x() + 6.0d, row.y() + Math.max(1.0d, (row.h() - layout.height()) / 2.0d));
                    canvas.drawText(layout, TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
                    canvas.pop();
                    shown++;
                }
            }
        } finally { canvas.popClip(); }
    }
}
