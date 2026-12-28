package com.gtnhrts.ui.screen;

/** Keep the queue, recent history and the pattern grid on the same page where space permits. */
record HomeLayout(CommanderBounds tabs, CommanderBounds recovery, CommanderBounds content) {
    static final int PAD = 6, HEADER = 28, FRAME = PAD * 2 + HEADER;
    static final int ACTIVE_ORDER = 34, PROGRESS = 26, STATUS = 30;
    private static final int GAP = 6;
    record Cards(CommanderBounds queue, CommanderBounds history, CommanderBounds shortcuts) {}

    static HomeLayout fit(CommanderBounds body, boolean interrupted) {
        var recovery = body.top(interrupted ? 32 : 0);
        if (interrupted) body = body.below(36);
        return new HomeLayout(body.top(30), recovery, body.below(34));
    }

    static int pendingPitch() { return Math.max(36, UiDensity.current().order - 4); }
    static int historyPitch(int width) { return width >= 400 ? Math.max(30, UiDensity.current().slot + 2) : 40; }
    static int recentPitch() { return Math.max(28, UiDensity.current().slot); }

    static int recentCellWidth(CommanderBounds area) {
        int columns = VirtualGrid.columns(area, 190);
        return Math.max(1, (area.w() - InventoryLayout.SCROLLBAR) / columns);
    }

    static int quickPitch() { return UiDensity.current().slot + 2; }

    Cards arrange(int pending, boolean active, boolean progress, int recent, int shortcutRows) {
        int row = pendingPitch();
        int current = active ? ACTIVE_ORDER + (progress ? PROGRESS : 0) + STATUS + 3 : 0;
        int minQueue = FRAME + current + (pending > 0 ? row : active ? 0 : 42);
        int minHistory = FRAME + recentPitch();
        boolean beside = content.w() >= 820 || content.w() >= 620 && content.h() < minQueue + minHistory + 100;
        boolean stack = !beside && content.h() >= minQueue + GAP + minHistory;
        int minTop = minQueue + (stack ? GAP + minHistory : 0);
        int quick = 0;
        if (shortcutRows > 0) {
            int pitch = quickPitch();
            int room = content.h() - minTop - GAP - FRAME;
            int lines = Math.min(shortcutRows, Math.min(room / pitch, Math.max(1, content.h() / 3 / pitch)));
            if (lines > 0) quick = FRAME + pitch * lines;
        }
        var upper = content.above(quick == 0 ? 0 : quick + GAP);
        var shortcuts = content.bottom(quick);
        if (beside) {
            int left = (upper.w() - GAP) * 54 / 100;
            return new Cards(upper.left(left), upper.after(left + GAP), shortcuts);
        }
        if (!stack) return new Cards(upper, upper.bottom(0), shortcuts);
        int space = upper.h() - GAP;
        int wanted = minQueue + Math.max(0, pending - 1) * row;
        var area = content.inset(PAD);
        int columns = VirtualGrid.columns(area, recentCellWidth(area));
        int recentHeight = FRAME + Math.max(1, (recent + columns - 1) / columns) * recentPitch();
        int queue = Math.max(minQueue, Math.min(wanted, space * 55 / 100));
        if (space - queue > recentHeight) {
            int spare = space - queue - recentHeight;
            queue += wanted > queue ? spare : spare / 2;
        }
        queue = Math.min(queue, space - minHistory);
        return new Cards(upper.top(queue), upper.below(queue + GAP), shortcuts);
    }
}
