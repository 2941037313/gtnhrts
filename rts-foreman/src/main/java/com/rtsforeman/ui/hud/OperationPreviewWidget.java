package com.rtsforeman.ui.hud;

import com.rtsforeman.ui.core.*;
import com.rtsforeman.ui.theme.UiTheme;

/** Local feedback only. Live container previews are a separate feature. */
final class OperationPreviewWidget extends UiWidget {
    private final ActionBarWidget actions;

    OperationPreviewWidget(ActionBarWidget actions) {
        super(UiAnchor.BOTTOM_RIGHT, 8, 6, 128, 39);
        this.actions = actions;
    }

    @Override public void layout(UiMetrics m) {
        offsetY = HudLayout.stacked(m.width) ? 101 : 6;
        super.layout(m);
    }

    @Override public void render(UiDraw d) {
        String label = actions.preview();
        boolean active = !label.isEmpty();
        int edge = active ? UiTheme.ACCENT : UiTheme.BORDER;
        int x = bounds.x, y = bounds.y;
        d.nineSlice(x, y, width, height, active ? UiTheme.HOVER_BG : UiTheme.BG, edge);
        d.rect(x + 6, y + 6, 2, height - 12, edge);
        d.text("操作预览", x + 14, y + 8, UiTheme.TEXT_DIM);
        d.text(active ? label + " · 仅预览" : "未选择操作", x + 14, y + 22, active ? edge : UiTheme.TEXT_FAINT);
    }
}
