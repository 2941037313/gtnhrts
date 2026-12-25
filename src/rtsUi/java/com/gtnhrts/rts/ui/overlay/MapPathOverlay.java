package com.gtnhrts.rts.ui.overlay;

import com.gtnhrts.rts.api.ui.Overlay;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;

/** Projected route polyline with deterministic point budget; no pathfinding or world read. */
public final class MapPathOverlay {
    private MapPathOverlay() { }
    public static void paint(Canvas2D canvas, Overlay overlay, MapProjectionAdapter projection, ThemeStyle theme,
            OverlayFrameBudget budget) {
        if (canvas == null || overlay == null || projection == null || theme == null || budget == null) return;
        List<double[]> points = points(overlay, budget);
        if (points.size() < 2) return;
        int color = theme.argb(ThemeKeys.MAP_PATH);
        double width = Math.max(1.0d, theme.metric(ThemeKeys.BORDER_WIDTH));
        double[] previous = null;
        for (double[] world : points) {
            double[] screen = projection.worldToScreen(world[0], world[1], world[2]);
            if (!finite(screen)) return;
            if (previous != null) canvas.drawLine(previous[0], previous[1], screen[0], screen[1], color, width);
            previous = screen;
        }
    }
    static List<double[]> points(Overlay overlay, OverlayFrameBudget budget) {
        List<double[]> result = new ArrayList<>();
        Object raw = overlay.data().get("points");
        if (!(raw instanceof Collection<?> points)) return result;
        for (Object item : points) {
            if (!budget.acceptPathPoint()) { budget.markTruncated(); break; }
            if (item instanceof Map<?, ?> map) {
                double x = num(map.get("x")), y = num(map.get("y")), z = num(map.get("z"));
                if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) result.add(new double[]{x, y, z});
            } else if (item instanceof double[] a && a.length == 3 && finite(a)) {
                result.add(a);
            }
        }
        return result;
    }
    private static double num(Object value) { return value instanceof Number n ? n.doubleValue() : Double.NaN; }
    static boolean finite(double[] value) {
        return value != null && value.length >= 2 && Double.isFinite(value[0]) && Double.isFinite(value[1]);
    }
}
