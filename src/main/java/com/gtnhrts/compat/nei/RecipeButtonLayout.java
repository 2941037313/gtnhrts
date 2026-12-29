package com.gtnhrts.compat.nei;

import java.util.List;

/** Card-local coordinates. Keep both controls below the separator, even on short cards. */
final class RecipeButtonLayout {
    static final int SIZE = 12, STEP = SIZE + 1;
    record Point(int x, int y) {}
    record Rect(int x, int y, int width, int height) {
        boolean overlaps(Point p) {
            return p.x < x + width && p.x + SIZE > x && p.y < y + height && p.y + SIZE > y;
        }
    }

    private RecipeButtonLayout() {}

    static List<Point> place(int width, int height, List<Rect> buttons, List<Rect> slots, boolean single) {
        if (height < SIZE || width <= SIZE) return List.of();
        int bottom = Math.max(0, height - SIZE - 6);
        int right = Math.min(166, width) - SIZE;
        int anchor = -1;
        for (var b : buttons) {
            // In 2.8.178 the native buttons have no coordinates until Post returns.
            if (b.x == 0 && b.y == 0) anchor = Math.max(anchor, width - SIZE);
            else if (b.x >= width / 2 && b.y + b.height > bottom - STEP) anchor = Math.max(anchor, b.x);
        }
        if (anchor >= 0) right = Math.min(width - SIZE, anchor - STEP);
        // Avoid moving into the ingredient area on densely populated machine cards.
        int left = Math.max(1, right - 3 * STEP);
        for (int x = right; x >= left; x--) {
            var plus = new Point(x, bottom);
            if (!free(plus, buttons, slots)) continue;
            if (single) return List.of(plus);
            var star = bottom >= STEP ? new Point(x, bottom - STEP) : new Point(x - STEP, bottom);
            if (star.x >= left && free(star, buttons, slots)) return List.of(plus, star);
        }
        return List.of();
    }

    private static boolean free(Point p, List<Rect> buttons, List<Rect> slots) {
        for (var b : buttons) if (b.overlaps(p)) return false;
        for (var slot : slots) if (slot.overlaps(p)) return false;
        return true;
    }
}
