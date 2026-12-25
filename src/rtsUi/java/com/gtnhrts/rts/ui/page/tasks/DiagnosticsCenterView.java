package com.gtnhrts.rts.ui.page.tasks;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;

/** Diagnostic center list: filtered by, at most, severity/reason/task/module-field; masks sensitive text. */
public final class DiagnosticsCenterView {
    private DiagnosticsCenterView() { }
    static List<DiagnosticView> filtered(TasksPage.TasksData data, TasksViewState state) {
        if (data == null) return List.of();
        List<DiagnosticView> out = new ArrayList<>();
        for (DiagnosticView view : data.diagnostics()) {
            if (!state.filter("severity").isEmpty() && !view.severity().name().equalsIgnoreCase(state.filter("severity"))) continue;
            if (!state.filter("reason").isEmpty() && !view.reasonCode().equals(state.filter("reason"))) continue;
            if (!state.filter("task").isEmpty() && (view.taskId() == null || !view.taskId().equals(state.filter("task")))) continue;
            if (!state.filter("module").isEmpty()) {
                boolean found = false;
                for (DiagnosticField field : view.fields()) if (field.key().contains("module") && field.value().contains(state.filter("module"))) { found = true; break; }
                if (!found) continue;
            }
            out.add(view);
        }
        return List.copyOf(out);
    }
    static Optional<DiagnosticView> selected(TasksPage.TasksData data, TasksViewState state) {
        List<DiagnosticView> views = filtered(data, state);
        for (DiagnosticView v : views) if (v.id().equals(state.selectedDiagnosticId())) return Optional.of(v);
        return views.isEmpty() ? Optional.empty() : Optional.of(views.get(0));
    }
    static void render(Canvas2D canvas, Rect area, TasksPage.TasksData data, TasksViewState state, ThemeStyle theme, TextMeasurer text) {
        List<DiagnosticView> views = filtered(data, state);
        double rh = Math.max(24.0d, 13.0d * theme.metric(ThemeKeys.FONT_SCALE) + 9.0d), scale = theme.metric(ThemeKeys.FONT_SCALE);
        if (views.isEmpty()) {
            canvas.drawText("rts.ui.tasks.empty.noTasks", new Rect(area.x() + 4.0d, area.y() + 4.0d, Math.max(0.0d, area.w() - 8.0d), 18.0d),
                    TextStyle.of(scale, theme.argb(ThemeKeys.TEXT_MUTED), false, TextAlign.LEFT));
            return;
        }
        int cap = Math.max(1, (int) Math.floor(Math.max(0.0d, area.h()) / rh));
        int first = Math.max(0, Math.min(state.diagnosticScroll(), Math.max(0, views.size() - 1)));
        canvas.pushClip(area);
        try {
            for (int i = first; i < Math.min(views.size(), first + cap); i++) {
                DiagnosticView v = views.get(i);
                Rect row = new Rect(area.x(), area.y() + (i - first) * rh, area.w(), rh - 1.0d);
                boolean selected = v.id().equals(state.selectedDiagnosticId());
                canvas.fillRect(row, theme.argb(selected ? ThemeKeys.BG_PANEL_ALT : ThemeKeys.BG_PANEL));
                int color = v.severity() == Severity.ERROR ? theme.argb(ThemeKeys.DANGER)
                        : v.severity() == Severity.WARN ? theme.argb(ThemeKeys.WARN) : theme.argb(ThemeKeys.ACCENT);
                canvas.fillRect(new Rect(row.x() + 2.0d, row.y() + 4.0d, 3.0d, Math.max(0.0d, row.h() - 8.0d)), color);
                String line = v.severity().name() + " " + v.titleKey()
                        + (v.exportRef() == null ? "" : " [export]");
                TextLayout.Result layout = TextLayout.layout(text, line, scale, Math.max(0.0d, row.w() - 14.0d), 1, TextAlign.LEFT);
                canvas.pushTranslate(row.x() + 8.0d, row.y() + Math.max(1.0d, (row.h() - layout.height()) / 2.0d));
                canvas.drawText(layout, TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
                canvas.pop();
            }
        } finally { canvas.popClip(); }
    }
}
