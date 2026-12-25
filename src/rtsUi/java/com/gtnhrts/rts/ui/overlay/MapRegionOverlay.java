package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.List;
import java.util.Map;

/** Paints read-only projected region outlines; no world/region computation or fill scan. */
public final class MapRegionOverlay {
    private MapRegionOverlay() { }
    public static void paint(Canvas2D canvas, Overlay overlay, MapProjectionAdapter projection, ThemeStyle theme,
            OverlayFrameBudget budget) {
        if (canvas == null || overlay == null || projection == null || theme == null || budget == null) return;
        List<double[]> points = MapPathOverlay.points(overlay, budget);
        if (points.size() < 2) return;
        int color = theme.argb(ThemeKeys.MAP_REGION);
        double width = Math.max(1.0d, theme.metric(ThemeKeys.BORDER_WIDTH));
        double[] previous = null;
        for (double[] world : points) {
            double[] screen = projection.worldToScreen(world[0], world[1], world[2]);
            if (!MapPathOverlay.finite(screen)) return;
            if (previous != null) canvas.drawLine(previous[0], previous[1], screen[0], screen[1], color, width);
            previous = screen;
        }
        if (Boolean.TRUE.equals(overlay.data().get("closed")) && points.size() >= 3) {
            double[] first = projection.worldToScreen(points.get(0)[0], points.get(0)[1], points.get(0)[2]);
            if (MapPathOverlay.finite(first) && previous != null) canvas.drawLine(previous[0], previous[1], first[0], first[1], color, width);
        }
    }
}
