package com.gtnhrts.ui.screen;

/** 总览仅在窄窗口中交替显示队列和机器。 */
record HomeLayout(boolean tabbed, CommanderBounds tabs, CommanderBounds recovery, CommanderBounds queue,
                  CommanderBounds machines) {
    static final int QUEUE_HEADER = 36;
    static final int ACTIVE_ORDER = 46, PROGRESS = 37, STATUS = 64;
    static final int MACHINE_HEADER = 60;

    static HomeLayout fit(CommanderBounds body, boolean interrupted) {
        int gap = CommanderBounds.GAP;
        boolean tabbed = body.w() < 588 || body.h() < 325;
        var recovery = body.top(interrupted ? 32 : 0);
        if (interrupted) body = body.below(36);
        int tabHeight = tabbed ? 34 : 0;
        var tabs = body.top(tabbed ? 30 : 0);
        var cards = body.below(tabHeight);
        var left = tabbed ? cards : cards.left((cards.w() - gap) / 2);
        var right = tabbed ? cards : cards.after(left.w() + gap);
        return new HomeLayout(tabbed, tabs, recovery, left, right);
    }

    CommanderBounds queueCard(int pending, boolean active, boolean progress) {
        int rows = pending * UiDensity.current().order;
        if (active) rows += ACTIVE_ORDER + (progress ? PROGRESS : 0) + STATUS + CommanderBounds.TOOL_GAP;
        else if (pending == 0) rows = 136; // Illustration, empty message and action.
        return queue.top(2 * CommanderBounds.GAP + QUEUE_HEADER + rows);
    }

    CommanderBounds machineCard(int count) {
        int content = count == 0 ? 68 : MACHINE_HEADER + count * UiDensity.current().line;
        return machines.top(2 * CommanderBounds.GAP + content);
    }
}
