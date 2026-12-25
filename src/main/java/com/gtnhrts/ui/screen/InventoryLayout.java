package com.gtnhrts.ui.screen;

/** Split only when both halves are usable. The order panel becomes a dialog on narrow screens. */
record InventoryLayout(CommanderBounds search, CommanderBounds filters, CommanderBounds grid, CommanderBounds bag,
                       int columns, int rowPitch, int bagPitch) {
    static final int SCROLLBAR = 7;
    static final int BAG_HEADER = 25;
    static final int HOTBAR_GAP = 5;

    static CommanderBounds dock(CommanderBounds body) {
        if (body.w() < 686 || body.h() < 394) return null;
        int w = Math.min(470, Math.max(294, body.w() * 39 / 100));
        return body.right(w);
    }

    static InventoryLayout fit(CommanderBounds area) { return fit(area, 28, false); }

    static InventoryLayout fit(CommanderBounds area, int preferredPitch, boolean folded) {
        int height = Math.min(30, Math.max(24, area.h() / 18));
        var search = area.top(height);
        var filters = area.below(height + 2).top(height);
        var content = area.below(height * 2 + 7);
        var cells = TerminalCatalog.Grid.fit(content.w(), content.h(), preferredPitch);
        // Keep the player's 9×3 + hotbar layout. Only the network inventory changes column count.
        int slot = Math.min(cells.pitch(), Math.min(content.w() / 9,
                (content.h() - BAG_HEADER - HOTBAR_GAP - cells.pitch() * 2) / 4));
        if (slot < 19 || folded) slot = 0;
        int bagHeight = slot == 0 ? 0 : slot * 4 + HOTBAR_GAP;
        var bag = content.bottom(bagHeight + BAG_HEADER);
        var grid = content.above(bag.h());
        int used = cells.columns() * cells.pitch() + SCROLLBAR;
        grid = grid.move((grid.w() - used) / 2, 0).left(used);
        return new InventoryLayout(search, filters, grid, bag, cells.columns(), cells.pitch(), slot);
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
