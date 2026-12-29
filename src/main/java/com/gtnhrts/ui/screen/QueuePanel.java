package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ProductionQueue;

/** Resolve commands against live IDs. An expired snapshot never acts on the next row. */
final class QueuePanel {
    static final int PITCH = 44;
    static final String SCROLL = "queue_panel";

    enum Command { TOP, UP, DOWN, REMOVE }

    static CommanderBounds bounds(CommanderBounds anchor, int width, int height, int rows) {
        int right = Math.min(width - 4, anchor.right());
        int bottom = Math.min(height - 4, anchor.y() - 4);
        int w = Math.min(406, Math.max(0, right - 4));
        int h = Math.min(Math.max(0, bottom - 4), 42 + PITCH * Math.max(1, Math.min(6, rows)));
        return new CommanderBounds(right - w, bottom - h, w, h);
    }

    static int destination(ProductionQueue queue, String id, Command action) {
        int from = queue.indexOfEntryId(id);
        if (from < 0 || queue.isEntryProtected(from)) return -1;
        if (action == Command.REMOVE) return from;
        int to = action == Command.TOP ? queue.pendingEdge(from, true) : from + (action == Command.UP ? -1 : 1);
        return queue.canMoveEntry(from, to) ? to : -1;
    }

    static int reveal(int index, int offset, int visible) {
        int top = index * PITCH;
        return Math.max(0, Math.min(top, Math.max(offset, top + PITCH - visible)));
    }

    private QueuePanel() {}
}
