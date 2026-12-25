package com.gtnhrts.ui.screen;

/** Split only when both halves are usable. The order panel becomes a dialog on narrow screens. */
record InventoryLayout(CommanderBounds search, CommanderBounds filters, CommanderBounds grid, CommanderBounds bag,
                       int columns, int rowPitch, int bagPitch) {
    static final int SCROLLBAR = 7;
    static final int MIN_PITCH = 18;
    static final int MAX_PITCH = 32;
    static final int BAG_HEADER = 25;
    static final int HOTBAR_GAP = 5;

    static CommanderBounds dock(CommanderBounds body) {
        if (body.w() < 686 || body.h() < 394) return null;
        int w = Math.min(470, Math.max(294, body.w() * 39 / 100));
        return body.right(w);
    }

    static InventoryLayout fit(CommanderBounds area) { return fit(area, 28, false); }

    static InventoryLayout fit(CommanderBounds area, int preferredPitch, boolean folded) {
        return fit(area, preferredPitch, folded, Integer.MAX_VALUE);
    }

    static InventoryLayout fit(CommanderBounds area, int preferredPitch, boolean folded, int items) {
        int height = area.h() < 180 ? 20 : Math.min(30, Math.max(24, area.h() / 18));
        var search = area.top(height);
        var filters = area.below(height + 2).top(height);
        var content = area.below(height * 2 + 7);
        // On short screens shrink both grids before giving up the last network row or the hotbar.
        int available = content.h() - BAG_HEADER - HOTBAR_GAP;
        int target = Math.min(preferredPitch, available / (available >= 6 * MIN_PITCH ? 6 : 5));
        var cells = TerminalCatalog.Grid.fit(content.w(), content.h(), target);
        int pitch = cells.pitch();
        int slot = Math.min(pitch, content.w() / 9);
        if (folded || slot < MIN_PITCH || available < 4 * slot + pitch) slot = 0;
        int bagHeight = BAG_HEADER + (slot == 0 ? 0 : slot * 4 + HOTBAR_GAP);
        int room = Math.max(0, content.h() - bagHeight);
        int lines = Math.min(room / pitch, items == 0 ? 2 : cells.rows(items));
        int used = cells.columns() * pitch + SCROLLBAR;
        int margin = Math.max(0, (content.w() - used) / 2);
        var grid = content.after(margin).left(used).top(lines > 0 ? lines * pitch : room);
        // Keep the backpack near the results, even when a search only returns a single item.
        var bag = content.after(Math.min(margin, content.w() - 9 * slot)).below(grid.h());
        return new InventoryLayout(search, filters, grid, bag, cells.columns(), pitch, slot);
    }

    boolean sideRoom() { return bagPitch > 0 && bag.w() - 9 * bagPitch >= 257; }

    /** Keep the same item in the top row across repeated openings of the order panel. */
    static final class Scroll {
        private int item, inset;

        void reset() { item = inset = 0; }

        void save(InventoryLayout view, int offset) {
            int row = offset / view.rowPitch;
            if (item / view.columns != row) item = row * view.columns;
            inset = offset % view.rowPitch;
        }

        int offset(InventoryLayout view) {
            return item / view.columns * view.rowPitch + Math.min(inset, view.rowPitch - 1);
        }
    }

    int visibleRows() { return (grid.h() + rowPitch - 1) / rowPitch; }
    int cellWidth() { return rowPitch; }
    int poolRows(int items) {
        return Math.min(visibleRows() + 1, items <= 0 ? 0 : 1 + (items - 1) / columns);
    }

    int scrollLimit(int items) {
        return Math.max(0, ((items + columns - 1) / columns) * rowPitch - grid.h());
    }
}
