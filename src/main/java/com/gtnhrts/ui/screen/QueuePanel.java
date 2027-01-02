package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;

import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Resolve commands against live IDs. An expired snapshot never acts on the next row. */
public final class QueuePanel {
    static final int PITCH = 44;
    static final String SCROLL = "queue_panel";

    enum Command { TOP, UP, DOWN, REMOVE }

    public static int startWidth(int width) {
        return width >= 364 ? 84 : width >= 286 ? 64 : Math.min(32, width / 6);
    }

    public static int arrowWidth(int width) { return width >= 240 ? 26 : 21; }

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

    static String kitSuffix(boolean kit) {
        return kit ? zhEn(" · 多方块套装", " · Multiblock kit") : "";
    }

    static String kitDetail(Map<ItemKey, Integer> targets, int sets) {
        if (targets.isEmpty()) return "";
        long total = targets.values().stream().mapToLong(n -> n).sum() * sets;
        var text = new StringBuilder("\n").append(targets.size()).append(zhEn(" 种部件 · 共 ", " parts · "))
                .append(total).append(zhEn(" 件", " items"));
        targets.forEach((key, n) -> text.append("\n").append(key.displayName).append(" ×").append((long) n * sets));
        return text.toString();
    }

    private QueuePanel() {}
}
