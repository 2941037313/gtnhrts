package com.gtnhrts.rts.ui.page.tasks;

import com.gtnhrts.rts.api.ui.Rect;

/** Brake-point layout on virtual UI bounds: wide two columns, medium detail pane, narrow single column. */
public record TasksLayout(Rect bounds, Rect tabStrip, Rect primary, Rect detail, boolean wide, boolean medium,
        boolean narrow, boolean detailVisible) {
    public static TasksLayout compute(Rect bounds, TasksViewState state, double fontScale) {
        if (bounds == null) throw new IllegalArgumentException("bounds required");
        double fs = Double.isFinite(fontScale) && fontScale > 0.0d ? fontScale : 1.0d;
        double w = Math.max(0.0d, bounds.w()), h = Math.max(0.0d, bounds.h());
        double tabH = Math.min(h, Math.max(28, 16 * fs + 10));
        Rect tabs = new Rect(bounds.x(), bounds.y(), w, tabH);
        double contentY = bounds.y() + tabH + 6, contentH = Math.max(0, h - tabH - 6);
        boolean wide = w >= 1080.0d, narrow = w < 720.0d, medium = !wide && !narrow;
        boolean diagnosticMode = state != null && state.tab() == TasksTabs.DIAGNOSTICS;
        boolean narrowDetail = narrow && (diagnosticMode ? state.diagnosticDetailOpen() : state.detailOpen());
        boolean showDetail = !narrow || narrowDetail;
        if (narrow) {
            Rect primary = new Rect(bounds.x(), contentY, w, contentH);
            return new TasksLayout(bounds, tabs, narrowDetail ? new Rect(bounds.x(), contentY, 0, contentH) : primary,
                    narrowDetail ? primary : new Rect(bounds.x(), contentY, 0, contentH), false, false, true, narrowDetail);
        }
        double split = wide ? 0.58d : 0.52d;
        double pw = Math.max(0.0d, Math.floor(w * split));
        Rect primary = new Rect(bounds.x(), contentY, pw, contentH);
        Rect detail = new Rect(bounds.x() + pw + 8, contentY, Math.max(0, w - pw - 8), contentH);
        return new TasksLayout(bounds, tabs, primary, detail, wide, medium, false, showDetail);
    }
}
