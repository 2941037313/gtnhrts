package com.gtnhrts.ui.screen;

/** Keep the crosshair and the vanilla health/food rows clear in the space between NEI sidebars. */
record BuilderHudLayout(int left, int right, int top, int dock, int actions, boolean compact, int coordinates,
                        boolean inlineCoordinates, boolean actionsAtTop) {
    static BuilderHudLayout fit(int left, int right, int height, int top, int bottom) {
        int width = right - left;
        int y = height - bottom - 74;
        int aim = height / 2;
        boolean actionTop = y - 44 < aim + 60;
        int actions = actionTop ? Math.max(top + 40, aim - 100) : y - 44;
        boolean compact = width < 748;
        int detail = Math.min(178, width - (compact ? 476 : 578));
        boolean inline = detail < 118;
        return new BuilderHudLayout(left, right, top, y, actions, compact,
                inline ? Math.min(164, width / 3) : detail, inline, actionTop);
    }

    int titleWidth(int desired) { return Math.min(desired, Math.max(40, right - left - 336)); }
    int hintLeft() { return left + 10; }
    int hintRight() { return right - 10 - (inlineCoordinates ? coordinates + 6 : 0); }
    int hintMid() { return (hintLeft() + hintRight()) / 2; }
    int controlHeightLimit() { return actionsAtTop ? dock : actions; }
}
