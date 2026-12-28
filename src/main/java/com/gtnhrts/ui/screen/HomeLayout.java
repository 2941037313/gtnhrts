package com.gtnhrts.ui.screen;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/** The queue keeps its own column and scroll position while the right column changes. */
record HomeLayout(CommanderBounds recovery, CommanderBounds queue, CommanderBounds side) {
    static final int PAD = 6, HEADER = 28, FRAME = PAD * 2 + HEADER;
    static final int ACTIVE_ORDER = 32, PROGRESS = 26, STATUS = 26;
    static final int TABS = 30, RECENT_FRAME = 2 * PAD + TABS;
    private static final int GAP = 6;
    record Cards(CommanderBounds recent, CommanderBounds shortcuts) {}

    static HomeLayout fit(CommanderBounds body, boolean interrupted) {
        var recovery = body.top(interrupted ? 32 : 0);
        if (interrupted) body = body.below(36);
        int width = body.w() - GAP;
        int left = Math.max(Math.min(240, width / 2), Math.min(460, width * 42 / 100));
        return new HomeLayout(recovery, body.left(left), body.after(left + GAP));
    }

    CommanderBounds tabs() { return side.inset(PAD).top(TABS); }

    static int pendingPitch() { return Math.max(32, UiDensity.current().slot + 2); }
    static int historyPitch(int width) { return width >= 400 ? Math.max(30, UiDensity.current().slot + 2) : 40; }
    static int recentPitch() { return Math.max(24, UiDensity.current().slot - 6); }
    static int quickPitch() { return UiDensity.current().slot + 2; }

    static <T> List<List<T>> recentLines(List<T> items, int width, ToIntFunction<T> measure) {
        var lines = new ArrayList<List<T>>();
        int start = 0, used = 0;
        for (int i = 0; i < items.size(); i++) {
            int item = measure.applyAsInt(items.get(i));
            if (i > start && used + item > width) {
                lines.add(items.subList(start, i));
                start = i;
                used = 0;
            }
            used += item;
        }
        if (start < items.size()) lines.add(items.subList(start, items.size()));
        return lines;
    }

    Cards arrange(int recentRows, int shortcutRows) {
        int recent = RECENT_FRAME + recentRows * recentPitch();
        if (shortcutRows == 0 || side.h() < RECENT_FRAME + GAP + FRAME + quickPitch())
            return new Cards(side.top(recent), side.bottom(0));

        // Keep whole recent rows when both lists overflow. Short lists give the other list their spare room.
        int room = side.h() - RECENT_FRAME - GAP - FRAME;
        int quick = shortcutRows * quickPitch();
        int share = Math.max(1, room * 2 / 5 / recentPitch()) * recentPitch();
        int limit = Math.min(room - quickPitch(), Math.max(share, room - quick));
        recent = Math.min(recent, RECENT_FRAME + limit);
        return new Cards(side.top(recent), side.below(recent + GAP).top(FRAME + quick));
    }
}
