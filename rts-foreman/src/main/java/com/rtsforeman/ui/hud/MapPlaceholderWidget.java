package com.rtsforeman.ui.hud;

import com.rtsforeman.ui.core.UiAnchor;
import com.rtsforeman.ui.core.UiDraw;
import com.rtsforeman.ui.core.UiMetrics;
import com.rtsforeman.ui.core.UiRect;
import com.rtsforeman.ui.core.UiWidget;
import com.rtsforeman.ui.theme.UiTheme;

/**
 * Circular bottom-left map stub migrated from the old {@code CameraOverlayHandler} placeholder:
 * cyan ring, deep-teal disc, lighter inner disc, a graticule cross and the centred labels
 * "地图" / "占位". Purely decorative; the disc scales with the GUI-scaled screen height.
 */
public final class MapPlaceholderWidget extends UiWidget {

    public MapPlaceholderWidget() {
        super(
            UiAnchor.BOTTOM_LEFT,
            HudLayout.MAP_MARGIN_LEFT,
            HudLayout.MAP_MARGIN_BOTTOM,
            HudLayout.MAP_RADIUS_MAX * 2,
            HudLayout.MAP_RADIUS_MAX * 2);
    }

    @Override
    public void layout(UiMetrics metrics) {
        int radius = HudLayout.mapRadius(metrics.height);
        this.width = radius * 2;
        this.height = radius * 2;
        setBounds(new UiRect(HudLayout.mapLeft(), HudLayout.mapTop(metrics.height, radius), width, height));
    }

    @Override
    public void render(UiDraw draw) {
        UiRect b = bounds();
        if (b.w <= 0 || b.h <= 0) return;
        int radius = b.w / 2;
        int cx = b.x + radius;
        int cy = b.y + radius;
        int size = radius * 2;
        int ring = HudLayout.MAP_RING_OUTSET;
        int inset = HudLayout.MAP_INNER_INSET;

        draw.circle(cx - radius - ring, cy - radius - ring, size + ring * 2, UiTheme.BORDER, HudLayout.MAP_SEGMENTS);
        draw.circle(cx - radius, cy - radius, size, UiTheme.BG, HudLayout.MAP_SEGMENTS);
        draw.circle(
            cx - radius + inset,
            cy - radius + inset,
            size - inset * 2,
            UiTheme.BG_SOFT,
            HudLayout.MAP_SEGMENTS);

        // A few map-like graticule lines, just so the round stub reads as a map placeholder.
        int inner = radius - HudLayout.MAP_GRATICULE_INSET;
        if (inner > 0) {
            draw.rect(cx - inner, cy - 1, inner * 2, 1, HudLayout.MAP_GRATICULE_COLOR);
            draw.rect(cx - 1, cy - inner, 1, inner * 2, HudLayout.MAP_GRATICULE_COLOR);
        }

        draw.textCentered(HudLayout.MAP_TITLE, cx, cy + HudLayout.MAP_TITLE_Y, UiTheme.TEXT);
        draw.textCentered(HudLayout.MAP_SUBTITLE, cx, cy + HudLayout.MAP_SUBTITLE_Y, UiTheme.TEXT_DIM);
    }
}
