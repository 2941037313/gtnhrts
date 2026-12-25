package com.gtnhrts.ui.screen;

/** The home page shares one card on narrow screens and hides the shortcut row before either card gets clipped. */
record HomeLayout(boolean tabbed, CommanderBounds tabs, CommanderBounds recovery, CommanderBounds queue,
                  CommanderBounds machines, CommanderBounds shortcuts) {
    static final int QUEUE_HEADER = 36, ORDER_ROW = 32;
    static final int ACTIVE_ORDER = 46, PROGRESS = 37, STATUS = 64;
    static final int MACHINE_HEADER = 56, MACHINE_ROW = 26;

    static HomeLayout fit(CommanderBounds body, boolean interrupted, int recipes) {
        int gap = CommanderBounds.GAP;
        boolean tabbed = body.w() < 588 || body.h() < 325;
        var recovery = body.top(interrupted ? 32 : 0);
        if (interrupted) body = body.below(36);
        // Keep repeated orders at a fixed distance from the top. Sparse cards can then end at
        // the last real row without stranding the add button at the opposite end of the window.
        int tabHeight = tabbed ? 34 : 0;
        int shelf = recipes <= 0 ? 32 : body.w() < 600 ? 56 : 60;
        if (body.h() < tabHeight + 120 + gap + shelf) shelf = 0;
        var shortcuts = body.top(shelf);
        if (shelf > 0) body = body.below(shelf + gap);
        var tabs = body.top(tabbed ? 30 : 0);
        var cards = body.below(tabHeight);
        var left = tabbed ? cards : cards.left((cards.w() - gap) / 2);
        var right = tabbed ? cards : cards.after(left.w() + gap);
        return new HomeLayout(tabbed, tabs, recovery, left, right, shortcuts);
    }

    // Trim only the frames. A running order must not move the shortcuts under the pointer.
    CommanderBounds queueCard(int pending, boolean active, boolean progress) {
        int rows = pending * ORDER_ROW;
        if (active) rows += ACTIVE_ORDER + (progress ? PROGRESS : 0) + STATUS + CommanderBounds.TOOL_GAP;
        else if (pending == 0) rows = 136; // Illustration, empty message and action.
        return queue.top(2 * CommanderBounds.GAP + QUEUE_HEADER + rows);
    }

    CommanderBounds machineCard(int count) {
        int content = count == 0 ? 68 : MACHINE_HEADER + count * MACHINE_ROW;
        return machines.top(2 * CommanderBounds.GAP + content);
    }

    int shortcutCount(int recipes) {
        return shortcuts.h() == 0 ? 0 : Math.min(recipes, Math.max(1, Math.min(6, (shortcuts.w() - 92) / 72)));
    }
}
