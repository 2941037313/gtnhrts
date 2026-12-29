package com.rtsforeman.ui.hud;

import com.rtsforeman.input.CursorTracker;
import com.rtsforeman.ui.core.UiAnchor;
import com.rtsforeman.ui.core.UiDraw;
import com.rtsforeman.ui.core.UiMetrics;
import com.rtsforeman.ui.core.UiRect;
import com.rtsforeman.ui.core.UiWidget;
import com.rtsforeman.ui.theme.UiTheme;
import com.rtsforeman.view.ActionBus;
import com.rtsforeman.view.UiAction;

import net.minecraft.client.Minecraft;

/**
 * Small clickable placeholder badge in the top-right corner ("UI 预览"). Hovers highlight using the
 * tracked GUI cursor position; a left press posts {@link UiAction#OPEN_PREVIEW} on the action bus
 * (the action is drained on the client tick, never handled synchronously inside the overlay pass).
 */
public final class CornerControlWidget extends UiWidget {

    private boolean hovered;

    public CornerControlWidget() {
        super(
            UiAnchor.TOP_RIGHT,
            HudLayout.CORNER_MARGIN_RIGHT,
            HudLayout.CORNER_MARGIN_TOP,
            HudLayout.CORNER_WIDTH,
            HudLayout.CORNER_HEIGHT);
    }

    /** True when the pointer is currently over the button (refreshed before layout/render). */
    public boolean isHovered() {
        return hovered;
    }

    private boolean pointerOver(int guiX, int guiY) {
        UiRect b = bounds();
        return b.w > 0 && b.h > 0 && b.contains(guiX, guiY);
    }

    private void refreshHover(Minecraft mc) {
        hovered = mc != null && CursorTracker.hasPosition() && pointerOver(CursorTracker.guiX(mc), CursorTracker.guiY(mc));
    }

    @Override
    public void layout(UiMetrics metrics) {
        super.layout(metrics);
        refreshHover(Minecraft.getMinecraft());
    }

    @Override
    public void render(UiDraw draw) {
        refreshHover(draw.mc);
        UiRect b = bounds();
        if (b.w <= 0 || b.h <= 0) return;
        draw.nineSlice(
            b.x,
            b.y,
            b.w,
            b.h,
            hovered ? UiTheme.HOVER_BG : UiTheme.BG_SOFT,
            hovered ? UiTheme.ACCENT : UiTheme.BORDER);
        draw.textCentered(
            HudLayout.CORNER_LABEL,
            b.x + b.w / 2,
            b.y + (b.h - HudLayout.TEXT_HEIGHT) / 2,
            hovered ? UiTheme.TEXT : UiTheme.TEXT_DIM);
    }

    @Override
    public boolean onPointerDown(int guiX, int guiY, int button) {
        if (button != 0 || !pointerOver(guiX, guiY)) return false;
        ActionBus.post(UiAction.OPEN_PREVIEW);
        return true;
    }
}
