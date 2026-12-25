package com.gtnhrts.ui.screen;

/** Geometry of the storage and player grids in the terminal. */
record InventoryLayout(CommanderBounds search, CommanderBounds filters, CommanderBounds grid, CommanderBounds bag,
                       int columns, int rowPitch, int bagPitch) {
    static final int SCROLLBAR = 7;
    static final int MIN_PITCH = 20;
    static final int PREFERRED_PITCH = 22;
    static final int ONE_ROW_WIDTH = 680;
    static final int MAX_PITCH = 24;
    static final int BAG_HEADER = 20;
    static final int HOTBAR_GAP = 5;

    static InventoryLayout fit(CommanderBounds area) { return fit(area, PREFERRED_PITCH, false); }

    static InventoryLayout fit(CommanderBounds area, int preferredPitch, boolean folded) {
        return fitWithBag(area, preferredPitch, folded, 0);
    }

    static InventoryLayout fitWithBag(CommanderBounds area, int preferredPitch, boolean folded, int requested) {
        boolean wide = area.w() >= ONE_ROW_WIDTH;
        int gap = CommanderBounds.TOOL_GAP;
        int height = area.h() < 180 ? 20 : wide ? 28 : 26;
        // The two square controls live next to the field. Keep the field itself 230–250 wide.
        int searchWidth = Math.min(250, 230 + (area.w() - ONE_ROW_WIDTH) / 4) + (height + gap) * 2;
        var search = wide ? area.top(height).left(searchWidth) : area.top(height);
        var filters = wide ? area.top(height).after(search.w() + gap) : area.below(height + gap).top(height);
        var content = area.below((height + gap) * (wide ? 1 : 2));
        int available = content.h() - BAG_HEADER - HOTBAR_GAP - CommanderBounds.GAP;
        int target = Math.min(preferredPitch, available / (available >= 6 * MIN_PITCH ? 6 : 5));
        var cells = TerminalCatalog.Grid.fit(content.w(), content.h(), target);
        int pitch = cells.pitch();
        int width = cells.columns() * pitch;
        int margin = Math.max(0, (content.w() - width - SCROLLBAR) / 2);
        int normal = Math.min(42, Math.round(width / 9f));
        int ceiling = maxBagPitch(content.h(), width, pitch);
        int slot = Math.min(ceiling, requested > 0 ? Math.max(MIN_PITCH, requested) : normal);
        if (folded || width < 9 * MIN_PITCH || slot < MIN_PITCH) slot = 0;
        int bagHeight = BAG_HEADER + (slot == 0 ? 0 : slot * 4 + HOTBAR_GAP);
        int room = Math.max(0, content.h() - bagHeight - CommanderBounds.GAP);
        int lines = room / pitch;
        var aligned = content.after(margin);
        var grid = aligned.left(width + SCROLLBAR).top(lines > 0 ? lines * pitch : room);
        // Both grids end at the last item column, excluding the storage scrollbar.
        var bag = aligned.left(width).bottom(bagHeight);
        return new InventoryLayout(search, filters, grid, bag, cells.columns(), pitch, slot);
    }

    private static int maxBagPitch(int height, int width, int pitch) {
        int space = height - BAG_HEADER - HOTBAR_GAP - CommanderBounds.GAP - pitch;
        return Math.min(Math.min(64, width / 6), space / 4);
    }

    int maxBagPitch() { return maxBagPitch(bag.bottom() - grid.y(), bag.w(), rowPitch); }

    CommanderBounds divider() {
        return new CommanderBounds(search.x(), bag.y() - CommanderBounds.GAP, filters.right() - search.x(), CommanderBounds.GAP);
    }

    TerminalInventoryGrid backpack(int offsetX, int offsetY) {
        return new TerminalInventoryGrid(offsetX + bag.x(), offsetY + bag.y() + BAG_HEADER, bagPitch, bag.w());
    }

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
