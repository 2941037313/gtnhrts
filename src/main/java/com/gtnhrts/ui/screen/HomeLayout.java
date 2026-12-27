package com.gtnhrts.ui.screen;

/** 宽屏队列旁显示最近记录，切到记录页时列表占满内容区。 */
record HomeLayout(boolean tabbed, CommanderBounds tabs, CommanderBounds recovery, CommanderBounds queue,
                  CommanderBounds history) {
    static final int QUEUE_HEADER = 36;
    static final int ACTIVE_ORDER = 46, PROGRESS = 37, STATUS = 64;
    static final int HISTORY_HEADER = 32;
    static final int QUICK_ROW = 44, QUICK_HEADER = 34;

    static HomeLayout fit(CommanderBounds body, boolean interrupted) {
        int gap = CommanderBounds.GAP;
        boolean tabbed = body.w() < 636 || body.h() < 260;
        var recovery = body.top(interrupted ? 32 : 0);
        if (interrupted) body = body.below(36);
        var tabs = body.top(30);
        var cards = body.below(34);
        var left = tabbed ? cards : cards.left((cards.w() - gap) * 55 / 100);
        var right = tabbed ? cards : cards.after(left.w() + gap);
        return new HomeLayout(tabbed, tabs, recovery, left, right);
    }

    CommanderBounds queueCard(int pending, boolean active, boolean progress) {
        int rows = pending * UiDensity.current().order;
        if (active) rows += ACTIVE_ORDER + (progress ? PROGRESS : 0) + STATUS + CommanderBounds.TOOL_GAP;
        else if (pending == 0) rows = 136; // Illustration, empty message and action.
        return queue.top(2 * CommanderBounds.GAP + QUEUE_HEADER + rows);
    }

    CommanderBounds historyCard(int count, boolean full) {
        if (full) return new CommanderBounds(queue.x(), queue.y(), history.right() - queue.x(), queue.h());
        int content = count == 0 ? 136 : UiDensity.current().order * count;
        return history.top(2 * CommanderBounds.GAP + HISTORY_HEADER + content);
    }

    // Keep a row of shortcuts visible under a long queue, but leave room for the active order and a pending row.
    int cardHeight(int pending, boolean active, boolean progress, int recent, int shortcutRows) {
        if (shortcutRows == 0) return queue.h();
        int desired = queueCard(pending, active, progress).h();
        if (!tabbed) desired = Math.max(desired, historyCard(recent, false).h());
        int space = queue.h() - 3 * CommanderBounds.GAP - QUICK_HEADER;
        int maxHeight = space - QUICK_ROW;
        if (maxHeight < Math.min(desired, queueCard(1, active, progress).h())) return queue.h();
        // Give long queues the first claim on space. Share any spare height across the two sections.
        int extra = space - desired - shortcutRows * QUICK_ROW;
        if (extra > 0) desired += Math.max(extra * 3 / 5, extra - 14 * shortcutRows);
        return Math.min(maxHeight, desired);
    }

    CommanderBounds shortcuts(int used, int rows) {
        var area = new CommanderBounds(queue.x(), queue.y(), history.right() - queue.x(), queue.h())
                .below(used + CommanderBounds.GAP);
        int header = QUICK_HEADER + 2 * CommanderBounds.GAP;
        if (rows == 0 || area.h() < header + QUICK_ROW) return area.top(0);
        return area;
    }

    static int rowHeight(int available, int rows, int nominal) {
        return rows < 1 ? nominal : Math.max(nominal, Math.min(nominal + 16, available / rows));
    }
}
