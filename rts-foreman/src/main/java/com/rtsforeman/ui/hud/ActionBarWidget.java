package com.rtsforeman.ui.hud;

import com.rtsforeman.input.CursorTracker;
import com.rtsforeman.ui.core.*;
import com.rtsforeman.ui.theme.UiTheme;

/** Visual modes only. Nothing here changes the active world interaction. */
final class ActionBarWidget extends UiWidget {
    private static final String[] LABELS = {"放置", "使用", "破坏", "蓝图", "制造", "区划布置"};
    private int columns, stride;
    private int selected = -1;
    private int hovered = -1;

    ActionBarWidget() {
        super(UiAnchor.BOTTOM_CENTER, 0, 52, 0, 0);
    }

    @Override public void layout(UiMetrics m) {
        boolean stacked = HudLayout.stacked(m.width);
        columns = stacked ? 3 : 6;
        int available = m.width - (9 * HudLayout.cell(m.width, m.height) + 26);
        stride = stacked ? Math.min(56, available / columns) : Math.min(60, (m.width - 364) / columns);
        width = columns * stride;
        height = 22 * (6 / columns);
        setBounds(new UiRect(stacked ? m.width - width - 6 : (m.width - width) / 2,
                m.height - height - 52, width, height));
    }

    private int hit(int x, int y) {
        if (!bounds.contains(x, y)) return -1;
        int dx = x - bounds.x, dy = y - bounds.y;
        return dx % stride < stride - 2 && dy % 22 < 20 ? dy / 22 * columns + dx / stride : -1;
    }

    @Override public boolean onPointerDown(int x, int y, int button) {
        int index = hit(x, y);
        if (button == 0 && index >= 0) selected = selected == index ? -1 : index;
        return true;
    }

    String preview() {
        int i = hovered >= 0 ? hovered : selected;
        return i < 0 ? "" : LABELS[i];
    }

    @Override public void render(UiDraw d) {
        hovered = CursorTracker.hasPosition() ? hit(CursorTracker.guiX(d.mc), CursorTracker.guiY(d.mc)) : -1;
        for (int i = 0; i < LABELS.length; i++) {
            int x = bounds.x + i % columns * stride;
            int y = bounds.y + i / columns * 22;
            boolean active = i == selected || i == hovered;
            int color = i == selected ? UiTheme.ACCENT : active ? UiTheme.BORDER : UiTheme.TEXT_FAINT;
            d.nineSlice(x, y, stride - 2, 20, active ? UiTheme.HOVER_BG : UiTheme.BG, color);
            d.textCentered(LABELS[i], x + (stride - 2) / 2, y + 6, active ? UiTheme.TEXT : UiTheme.TEXT_DIM);
            if (i == selected) d.rect(x + 3, y + 17, stride - 8, 2, color);
        }
    }
}
