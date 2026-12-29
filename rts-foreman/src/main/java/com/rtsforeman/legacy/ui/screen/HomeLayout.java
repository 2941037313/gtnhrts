package com.rtsforeman.legacy.ui.screen;

/** Content dimensions in the commander's logical pixels. Narrow shells use a tab strip. */
record HomeLayout(int queueWidth, int sideWidth, int bodyHeight, int patternHeight, int machineHeight,
                  int patternColumns, int patternRows, int machineRows, int queueStep, boolean tabbed, boolean inlineHeader) {
    static final int GAP = 10;

    static HomeLayout of(int width, int height) {
        boolean tabbed = width < 496 || height < 238;
        boolean inline = height < 156;
        int body = Math.max(0, height - (inline ? 32 : tabbed ? 68 : 38));
        int right = tabbed ? width : Math.max(220, width * 41 / 100);
        int left = tabbed ? width : width - GAP - right;
        int top = tabbed ? body : Math.min(164, (body - GAP) * 44 / 100);
        int bottom = tabbed ? body : body - GAP - top;
        return new HomeLayout(left, right, body, top, bottom, right >= 248 ? 2 : 1,
                Math.max(1, Math.min(2, (top - 38) / 40)), Math.max(1, (bottom - 38) / 44),
                body >= 250 ? 74 : 58, tabbed, inline);
    }
}
