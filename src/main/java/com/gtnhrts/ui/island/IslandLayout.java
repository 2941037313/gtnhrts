package com.gtnhrts.ui.island;

/** All coordinates here are in UiScaleFrame units. A slot extends down to the next obstruction. */
public final class IslandLayout {
    private static final double GAP = 10;
    public record Rect(double left, double top, double right, double bottom) {}
    public record Slot(double x, double y, double width, double availableHeight) {}
    enum Surface { HIDDEN, PILL, TASK }

    private IslandLayout() {}

    static Surface surface(boolean report, boolean notice, boolean player, boolean idleStatus) {
        if (report) return Surface.TASK;
        if (player && idleStatus && !notice) return Surface.HIDDEN;
        return Surface.PILL;
    }

    // JourneyMap 5.2.24 reports framebuffer edges, including the location, biome and time labels.
    static Rect minimap(boolean enabled, int[] edges, double sw, double sh, double dpr) {
        if (!enabled) return null;
        if (edges == null || edges.length < 4 || edges[0] < 0 || edges[1] < 0
                || edges[2] <= edges[0] || edges[3] <= edges[1]
                || edges[2] > sw * dpr + 1 || edges[3] > sh * dpr + 1) {
            // Older JourneyMap without the bounds API, or still changing resolution.
            return new Rect(Math.max(0, sw - sh / 3), 0, sw, sh / 3);
        }
        return new Rect(edges[0] / dpr, edges[1] / dpr, edges[2] / dpr, edges[3] / dpr);
    }

    static Rect tooltip(int x, int y, int width, int height, double scale) {
        if (width <= 0 || height <= 0 || !Double.isFinite(scale) || scale <= 0) return null;
        return new Rect(x * scale, y * scale, (x + width) * scale, (y + height) * scale);
    }

    static double bottom(double sh, double guiScale) {
        return sh - Math.min(sh / 4, 48 * guiScale) - GAP;
    }

    public static Slot place(double sw, double sh, double guiScale, double desiredWidth, double minHeight,
                             Rect map, Rect waila, Rect player) {
        return place(sw, sh, guiScale, desiredWidth, minHeight, map, waila, player, null);
    }

    static Slot place(double sw, double sh, double guiScale, double desiredWidth, double minHeight,
                      Rect map, Rect waila, Rect player, Rect achievement) {
        double width = Math.max(0, Math.min(desiredWidth, Math.min(sw - 2 * GAP, Math.max(210, sw / 2 - 36))));
        // Keep the hotbar and lower action/hotkey hints clear, even on a short window.
        double bottom = bottom(sh, guiScale);
        Rect aim = new Rect(sw / 2 - 14, sh / 2 - 14, sw / 2 + 14, sh / 2 + 14);
        Rect[] occupied = {map, waila, player, achievement, aim};
        Slot best = new Slot(sw - GAP - width, GAP, width, 0);
        for (int side = 0; side < 2; side++) {
            double x = side == 0 ? sw - GAP - width : GAP;
            double top = GAP;
            while (top < bottom) {
                double end = bottom;
                double next = bottom;
                for (Rect r : occupied) {
                    if (r == null || r.right + GAP <= x || r.left - GAP >= x + width || r.bottom + GAP <= top) continue;
                    if (r.top - GAP < end) {
                        end = r.top - GAP;
                        next = r.bottom + GAP;
                    }
                }
                if (end - top >= minHeight) return new Slot(x, top, width, end - top);
                if (end - top > best.availableHeight) best = new Slot(x, top, width, end - top);
                top = next;
            }
        }
        return best;
    }
}
