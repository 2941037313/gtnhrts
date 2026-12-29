package com.rtsforeman.ui.hud;

import com.rtsforeman.input.CursorTracker;
import com.rtsforeman.input.InputMode;
import com.rtsforeman.ui.core.UiAnchor;
import com.rtsforeman.ui.core.UiDraw;
import com.rtsforeman.ui.core.UiMetrics;
import com.rtsforeman.ui.core.UiRect;
import com.rtsforeman.ui.core.UiWidget;
import com.rtsforeman.ui.theme.UiTheme;

import net.minecraft.client.Minecraft;

/**
 * Pointer marker for the cursor camera: a small warm-accent ring with a centre plus, painted on top
 * of the other HUD widgets at the tracked GUI cursor position.
 *
 * <p>The marker is never hit-testable: {@link #isOver(int, int)} always returns {@code false}. It
 * follows the pointer, so if it took part in {@code UiRoot#hitTest} every world click would be
 * swallowed by the HUD layer. Visibility is refreshed by {@link HudRoot} before layout: only a
 * known pointer position in camera-cursor mode shows it.</p>
 */
public final class CursorWidget extends UiWidget {

    public CursorWidget() {
        super(UiAnchor.TOP_LEFT, 0, 0, HudLayout.CURSOR_SIZE, HudLayout.CURSOR_SIZE);
    }

    /**
     * Refresh visibility for the current frame. Package-private: {@link HudRoot} owns the rule
     * "live pointer position + camera cursor mode".
     */
    void updateVisibility(Minecraft mc) {
        this.visible = mc != null && CursorTracker.hasPosition() && InputMode.isCameraCursor(mc);
    }

    @Override
    public void layout(UiMetrics metrics) {
        if (!visible || !CursorTracker.hasPosition()) {
            setBounds(UiRect.EMPTY);
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) {
            setBounds(UiRect.EMPTY);
            return;
        }
        int gx = CursorTracker.guiX(mc);
        int gy = CursorTracker.guiY(mc);
        setBounds(
            new UiRect(
                gx - HudLayout.CURSOR_HALF,
                gy - HudLayout.CURSOR_HALF,
                HudLayout.CURSOR_SIZE,
                HudLayout.CURSOR_SIZE));
    }

    /** Never consumes a click: the pointer is always over its own marker. */
    @Override
    public boolean isOver(int guiX, int guiY) {
        return false;
    }

    @Override
    public void render(UiDraw draw) {
        UiRect b = bounds();
        if (b.w <= 0 || b.h <= 0) return;
        int x = b.x;
        int y = b.y;
        int shadow = UiTheme.CURSOR_SHADOW;
        int accent = UiTheme.CURSOR;
        // Dark halo one pixel outside the accent ring, so the marker reads on bright terrain.
        draw.rect(x + 2, y, 5, 1, shadow);
        draw.rect(x + 2, y + 8, 5, 1, shadow);
        draw.rect(x, y + 2, 1, 5, shadow);
        draw.rect(x + 8, y + 2, 1, 5, shadow);
        draw.rect(x + 1, y + 1, 1, 1, shadow);
        draw.rect(x + 7, y + 1, 1, 1, shadow);
        draw.rect(x + 1, y + 7, 1, 1, shadow);
        draw.rect(x + 7, y + 7, 1, 1, shadow);
        // Dark interior so the centre plus stays readable over any background.
        draw.rect(x + 2, y + 2, 5, 5, shadow);
        // 7x7 rounded accent ring.
        draw.rect(x + 2, y + 1, 5, 1, accent);
        draw.rect(x + 2, y + 7, 5, 1, accent);
        draw.rect(x + 1, y + 2, 1, 5, accent);
        draw.rect(x + 7, y + 2, 1, 5, accent);
        draw.rect(x + 1, y + 1, 1, 1, accent);
        draw.rect(x + 7, y + 1, 1, 1, accent);
        draw.rect(x + 1, y + 7, 1, 1, accent);
        draw.rect(x + 7, y + 7, 1, 1, accent);
        // Centre plus.
        draw.rect(x + 4, y + 3, 1, 3, accent);
        draw.rect(x + 3, y + 4, 3, 1, accent);
    }
}
