package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.theme.RtsTheme;

import java.util.EnumMap;

import static com.gtnhrts.ui.screen.CommanderWidgets.rect;

/** Capture the grip that was painted, including its original pointer offset, across MUI remounts. */
final class TerminalDividers {
    enum Axis { COLUMNS, BACKPACK, ORDERS }

    record Grip(Axis axis, CommanderBounds screen, int original, int maximum) {
        int position(int x, int y) { return axis == Axis.COLUMNS ? x : y; }

        int value(int delta) {
            return switch (axis) {
                case COLUMNS -> {
                    int width = Math.max(CraftingLayout.MIN_INVENTORY, Math.min(original + delta, maximum - CraftingLayout.MIN_RECIPES));
                    yield Math.round(1000f * width / maximum);
                }
                case BACKPACK -> Math.max(InventoryLayout.MIN_PITCH, Math.min(maximum, original - Math.round(delta / 4f)));
                case ORDERS -> Math.max(1, Math.min(maximum, original + Math.round((float) delta / OrderBoard.TILE_HEIGHT)));
            };
        }

        int preference() {
            return switch (axis) {
                case COLUMNS -> RtsConfig.uiTerminalSplit;
                case BACKPACK -> RtsConfig.uiBackpackPitch;
                case ORDERS -> RtsConfig.uiQueueRows;
            };
        }

        void apply(int value) {
            switch (axis) {
                case COLUMNS -> RtsConfig.uiTerminalSplit = value;
                case BACKPACK -> RtsConfig.uiBackpackPitch = value;
                case ORDERS -> RtsConfig.uiQueueRows = value;
            }
        }
    }

    private final EnumMap<Axis, Grip> visible = new EnumMap<>(Axis.class);
    private Grip captured;
    private Axis lastClick;
    private long lastClickAt;
    private int origin, previous;
    private boolean resetting;

    void begin() { visible.clear(); }
    boolean dragging() { return captured != null; }

    void columns(CommanderWidgets k, CraftingLayout view) {
        int width = view.inventory().w() + view.recipes().w();
        if (width > CraftingLayout.MIN_INVENTORY + CraftingLayout.MIN_RECIPES)
            register(k, Axis.COLUMNS, view.divider(), view.inventory().w(), width);
    }

    void backpack(CommanderWidgets k, InventoryLayout view) {
        var gap = view.divider();
        var left = new CommanderBounds(gap.x(), view.search().y(), gap.w(), gap.y() - view.search().y());
        k.section(left);
        k.section(new CommanderBounds(gap.x(), view.bag().y(), gap.w(), view.bag().h()));
        if (view.bagPitch() > 0 && view.maxBagPitch() > InventoryLayout.MIN_PITCH)
            register(k, Axis.BACKPACK, gap, view.bagPitch(), view.maxBagPitch());
    }

    int orders(CommanderWidgets k, CommanderBounds area, int count) {
        int height = CraftingLayout.orderHeight(area, count, RtsConfig.uiQueueRows);
        var top = area.top(height - CommanderBounds.GAP);
        k.section(top);
        int limit = CraftingLayout.maxOrderRows(area, count);
        if (limit > 1)
            register(k, Axis.ORDERS, area.below(top.h()).top(CommanderBounds.GAP),
                    (top.h() - CraftingLayout.SEPARATION) / OrderBoard.TILE_HEIGHT, limit);
        return height;
    }

    private void register(CommanderWidgets k, Axis axis, CommanderBounds gap, int original, int maximum) {
        var grip = new Grip(axis, gap.move(k.window.x(), k.window.y()), original, maximum);
        visible.put(axis, grip);
        k.paint(gap, (w, h, over) -> {
            if (RtsConfig.uiLayoutLocked) return;
            boolean moving = captured != null && captured.axis == axis;
            boolean hot = moving || over && !dragging() && !k.ui.isPopupOpen();
            int ink = hot ? k.colors.accent : RtsTheme.withAlpha(k.colors.muted, .76f);
            boolean vertical = axis == Axis.COLUMNS;
            int length = Math.min(hot ? 48 : 30, (vertical ? h : w) - 2);
            if (vertical) rect((w - 4) / 2, (h - length) / 2, 4, length, 2, ink);
            else rect((w - length) / 2, (h - 4) / 2, length, 4, 2, ink);
            for (int i = -1; i <= 1; ++i)
                rect(w / 2 - 1 + (vertical ? 0 : i * 5), h / 2 - 1 + (vertical ? i * 5 : 0), 2, 2, 1, k.colors.bg);
        });
    }

    boolean press(int x, int y, long now) {
        if (RtsConfig.uiLayoutLocked || dragging()) return false;
        for (var grip : visible.values()) {
            if (!grip.screen.contains(x, y)) continue;
            captured = grip;
            origin = grip.position(x, y);
            previous = grip.preference();
            resetting = grip.axis == lastClick && now - lastClickAt <= 320;
            lastClick = resetting ? null : grip.axis;
            lastClickAt = now;
            if (resetting) grip.apply(grip.axis == Axis.COLUMNS ? 500 : 0);
            return true;
        }
        lastClick = null;
        return false;
    }

    void drag(int x, int y) {
        if (!dragging() || resetting || RtsConfig.uiLayoutLocked) return;
        int delta = captured.position(x, y) - origin;
        if (lastClick != null && Math.abs(delta) < 3) return;
        lastClick = null;
        // Returning to the start restores auto sizing as well as the original dimensions.
        captured.apply(captured.value(delta) == captured.value(0) ? previous : captured.value(delta));
    }

    boolean finish() {
        if (!dragging()) return false;
        boolean changed = previous != captured.preference();
        captured = null;
        if (changed) RtsConfig.save();
        return true;
    }
}
