package com.rtsforeman.ui.hud;

import com.rtsforeman.ui.core.UiAnchor;
import com.rtsforeman.ui.core.UiDraw;
import com.rtsforeman.ui.core.UiMetrics;
import com.rtsforeman.ui.core.UiRect;
import com.rtsforeman.ui.core.UiWidget;
import com.rtsforeman.ui.theme.UiTheme;

/**
 * Right-side 112x116 planner window stub migrated from the old {@code CameraOverlayHandler}
 * placeholder: deep-teal panel with a thin cyan border, title/subtitle, three empty rows
 * (工单 / 站点 / 队列) and the footer "RTS Foreman · UI stub". No data and no interaction.
 *
 * <p>Position mirrors the old formula: right-aligned with a 12px margin, vertically centred but
 * clamped between a 10px top margin and a 70px bottom gap.</p>
 */
public final class PlannerPlaceholderWidget extends UiWidget {

    public PlannerPlaceholderWidget() {
        super(UiAnchor.TOP_RIGHT, 0, 0, HudLayout.PANEL_WIDTH, HudLayout.PANEL_HEIGHT);
    }

    @Override
    public void layout(UiMetrics metrics) {
        int left = HudLayout.panelLeft(metrics.width);
        int top = HudLayout.panelTop(metrics.height);
        this.width = HudLayout.PANEL_WIDTH;
        this.height = HudLayout.PANEL_HEIGHT;
        setBounds(new UiRect(left, top, width, height));
    }

    @Override
    public void render(UiDraw draw) {
        UiRect b = bounds();
        if (b.w <= 0 || b.h <= 0) return;
        int left = b.x;
        int top = b.y;
        int right = b.right();
        int bottom = b.bottom();

        draw.nineSlice(left, top, b.w, b.h, UiTheme.BG, UiTheme.BORDER);

        draw.text(HudLayout.PANEL_TITLE, left + HudLayout.PANEL_TITLE_X, top + HudLayout.PANEL_TITLE_Y, UiTheme.ACCENT);
        draw.text(
            HudLayout.PANEL_SUBTITLE,
            left + HudLayout.PANEL_SUBTITLE_X,
            top + HudLayout.PANEL_SUBTITLE_Y,
            UiTheme.TEXT_MUTED);

        int rowY = top + HudLayout.PANEL_ROW_Y;
        drawRow(draw, HudLayout.PANEL_ROW_WORK_ORDER, left, right, rowY);
        drawRow(draw, HudLayout.PANEL_ROW_STATION, left, right, rowY + HudLayout.PANEL_ROW_STEP);
        drawRow(draw, HudLayout.PANEL_ROW_QUEUE, left, right, rowY + HudLayout.PANEL_ROW_STEP * 2);

        draw.text(
            HudLayout.PANEL_FOOTER,
            left + HudLayout.PANEL_FOOTER_X,
            bottom - HudLayout.PANEL_FOOTER_BOTTOM_INSET,
            UiTheme.TEXT_FAINT);
    }

    private static void drawRow(UiDraw draw, String label, int left, int right, int y) {
        draw.text(label, left + HudLayout.PANEL_ROW_X, y, UiTheme.TEXT);
        draw.textRight(HudLayout.PANEL_EMPTY_VALUE, right - HudLayout.PANEL_DASH_RIGHT_INSET, y, HudLayout.PANEL_DASH_COLOR);
    }
}
