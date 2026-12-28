package com.gtnhrts.rts.ui.page.tasks;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;

/** Selected DiagnosticView details; sensitive values are replaced by three mask characters. */
public final class DiagnosticsDetailView {
    public record Button(String kind, String key, String labelKey, Rect bounds, boolean enabled) { }
    private DiagnosticsDetailView() { }
    static List<Button> buttons(Rect area, DiagnosticView view, ThemeStyle theme, TasksActions actions) {
        List<Button> out = new ArrayList<>();
        if (view == null || area == null || theme == null) return out;
        double y = area.y() + area.h() - 26.0d, h = 20.0d, w = 82.0d, x = area.x() + 4.0d;
        if (view.exportRef() != null && !view.exportRef().isBlank()) {
            String key = "diag.export:" + view.exportRef();
            boolean enabled = actions == null || !actions.isPending(key);
            out.add(new Button("export", view.id(), "rts.ui.tasks.action.export", new Rect(x, y, w, h), enabled)); x += w + 4.0d;
        }
        for (DiagnosticAction action : view.actions()) {
            String type = action.commandType(), target = action.target() == null ? "" : action.target();
            boolean supported = Set.of("task.pause", "task.resume", "task.cancel", "task.locate").contains(type) && !target.isBlank()
                    || "diag.export".equals(type) && view.exportRef() != null && !view.exportRef().isBlank();
            if (!supported) continue;
            if (x + w > area.x() + area.w()) break;
            String key = "diag.export".equals(type) ? "diag.export:" + view.exportRef() : type + ":" + target;
            boolean enabled = actions == null || !(actions.isPending(key) || actions.hasPendingConfirmation(key));
            out.add(new Button("action", action.id(), action.labelKey(), new Rect(x, y, w, h), enabled)); x += w + 4.0d;
        }
        return out;
    }
    static void render(Canvas2D canvas, Rect area, TasksPage.TasksData data, TasksViewState state, ThemeStyle theme, TextMeasurer text, TasksActions actions) {
        Optional<DiagnosticView> selected = DiagnosticsCenterView.selected(data, state);
        if (selected.isEmpty()) {
            canvas.drawText("rts.ui.tasks.empty.noTasks", new Rect(area.x() + 4.0d, area.y() + 4.0d, Math.max(0.0d, area.w() - 8.0d), 18.0d),
                    TextStyle.of(theme.metric(ThemeKeys.FONT_SCALE), theme.argb(ThemeKeys.TEXT_MUTED), false, TextAlign.LEFT));
            return;
        }
        DiagnosticView view = selected.get();
        double scale = theme.metric(ThemeKeys.FONT_SCALE), y = area.y() + 6.0d, w = Math.max(0.0d, area.w() - 12.0d), lineH = 12.0d * scale + 4.0d;
        List<String> lines = new ArrayList<>();
        lines.add(view.titleKey() + "  " + view.severity().name());
        lines.add(view.reasonCode());
        if (view.taskId() != null) lines.add(view.taskId());
        for (DiagnosticField field : view.fields()) {
            String value = (view.sensitiveHidden() || field.sensitive()) ? "***" : field.value();
            lines.add(field.labelKey() + "  " + value);
        }
        if (view.exportRef() != null && !view.exportRef().isBlank()) lines.add(view.exportRef());
        if (actions != null && !actions.failureMessageKey().isEmpty()) lines.add(actions.failureMessageKey());
        for (String line : lines) {
            if (y + lineH > area.y() + area.h() - 30.0d) break;
            canvas.drawText(line, new Rect(area.x() + 6, y, w, lineH), TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
            y += lineH;
        }
        if (view.exportRef() == null && view.actions().isEmpty() && area.h() > 26)
            TasksListView.button(canvas, theme, new Rect(area.x(), area.y() + area.h() - 26, area.w(), 22), "rts.ui.tasks.exportUnavailable", false);
        for (Button b : buttons(area, view, theme, actions)) {
            TasksListView.button(canvas, theme, b.bounds(), b.labelKey(), b.enabled());
        }
    }
}
