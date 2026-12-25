package com.gtnhrts.ui.screen;

/** Rectangles are relative to their immediate MUI parent except the top-level window. */
record CommanderBounds(int x, int y, int w, int h) {
    static final int GAP = 8;
    static final int TOOL_GAP = 4;
    static final int ROW_PAD = 6;

    CommanderBounds {
        w = Math.max(0, w);
        h = Math.max(0, h);
    }

    int[] toMcGui(int width, int height) {
        int x1 = com.gtnhrts.ui.glass.UiScaleFrame.toMcGuiX(x, width);
        int y1 = com.gtnhrts.ui.glass.UiScaleFrame.toMcGuiY(y, height);
        int x2 = com.gtnhrts.ui.glass.UiScaleFrame.toMcGuiX(right(), width);
        int y2 = com.gtnhrts.ui.glass.UiScaleFrame.toMcGuiY(bottom(), height);
        return new int[]{x1, y1, Math.max(0, x2 - x1), Math.max(0, y2 - y1)};
    }

    int right() { return x + w; }
    int bottom() { return y + h; }
    int cx() { return x + w / 2; }
    int cy() { return y + h / 2; }
    boolean contains(int mx, int my) { return mx >= x && mx < right() && my >= y && my < bottom(); }
    CommanderBounds local() { return new CommanderBounds(0, 0, w, h); }
    CommanderBounds inset(int gap) { return inset(gap, gap); }
    CommanderBounds inset(int dx, int dy) { return new CommanderBounds(x + dx, y + dy, w - 2 * dx, h - 2 * dy); }
    CommanderBounds top(int n) { return new CommanderBounds(x, y, w, Math.min(h, n)); }
    CommanderBounds left(int n) { return new CommanderBounds(x, y, Math.min(w, n), h); }
    CommanderBounds right(int n) { return new CommanderBounds(right() - Math.min(w, n), y, Math.min(w, n), h); }
    CommanderBounds bottom(int n) { return new CommanderBounds(x, bottom() - Math.min(h, n), w, Math.min(h, n)); }
    CommanderBounds below(int n) { return bottom(h - n); }
    CommanderBounds after(int n) { return right(w - n); }
    CommanderBounds before(int n) { return left(w - n); }
    CommanderBounds above(int n) { return top(h - n); }
    CommanderBounds move(int dx, int dy) { return new CommanderBounds(x + dx, y + dy, w, h); }
    CommanderBounds cell(int column, int total, int gap) {
        int start = column * (w + gap) / total;
        int end = (column + 1) * (w + gap) / total;
        return new CommanderBounds(x + start, y, end - start - gap, h);
    }
    CommanderBounds body() { return local().below(headerHeight()).inset(pad()); }
    int drawerWidth(int min, int max) { return Math.max(min, Math.min(max, Math.round(w * .33f))); }
    int headerHeight() { return Math.max(30, Math.min(38, h / 18)); }
    int pad() { return w <= 620 ? 6 : 8; }
}
