package com.gtnhrts.ui.screen;

/** Inventory and patterns use the entire page separately or share the same resizable desk. */
record CraftingLayout(CommanderBounds inventory, CommanderBounds recipes, CommanderBounds switcher) {
    static final int MIN_INVENTORY = 218;
    static final int MIN_RECIPES = 264;
    static final int HEADER = 28;
    static final int SEPARATION = HEADER + CommanderBounds.TOOL_GAP;

    static CraftingLayout page(CommanderBounds body, boolean combined, int share, boolean showInventory) {
        if (combined) return fit(body, share, showInventory);
        return showInventory ? new CraftingLayout(body, null, null) : new CraftingLayout(null, body, null);
    }

    boolean sideBySide() { return inventory != null && recipes != null; }

    static CraftingLayout fit(CommanderBounds body) { return fit(body, 500, false); }

    static CraftingLayout fit(CommanderBounds body, int share, boolean showInventory) {
        int width = body.w() - CommanderBounds.GAP;
        if (width < MIN_INVENTORY + MIN_RECIPES) {
            var content = body.below(SEPARATION);
            return new CraftingLayout(showInventory ? content : null, showInventory ? null : content, body.top(HEADER));
        }
        int left = Math.max(MIN_INVENTORY, Math.min(width - MIN_RECIPES, Math.round(width * share / 1000f)));
        return new CraftingLayout(body.left(left), body.after(left + CommanderBounds.GAP), null);
    }

    CommanderBounds divider() {
        return sideBySide() ? recipes.move(-CommanderBounds.GAP, 0).left(CommanderBounds.GAP) : null;
    }

    CommanderBounds orderPanel() {
        return sideBySide() && recipes.h() >= 394 ? recipes : null;
    }

    static int orderHeight(CommanderBounds area, int count) { return orderHeight(area, count, 0); }

    static int maxOrderRows(CommanderBounds area, int count) {
        if (count == 0) return 0;
        int columns = VirtualGrid.columns(area, OrderBoard.TILE_WIDTH);
        int rows = 1 + (count - 1) / columns;
        // Leave room for selecting and editing a task and for the recipe search below it.
        int limit = (area.h() - SEPARATION - CommanderBounds.GAP - 214) / OrderBoard.TILE_HEIGHT;
        return Math.min(rows, Math.max(1, limit));
    }

    static int orderHeight(CommanderBounds area, int count, int requestedRows) {
        if (count == 0) return 0;
        int normal = Math.max(1, area.h() * 2 / 5 / OrderBoard.TILE_HEIGHT);
        int rows = Math.min(maxOrderRows(area, count), requestedRows > 0 ? requestedRows : normal);
        return SEPARATION + rows * OrderBoard.TILE_HEIGHT + CommanderBounds.GAP;
    }

    static int savedHeight(CommanderBounds grid, int count, int pitch) {
        return savedHeight(grid, count, pitch, pitch);
    }

    static int savedHeight(CommanderBounds grid, int count, int width, int pitch) {
        if (count == 0) return 0;
        int columns = VirtualGrid.columns(grid, width);
        int rows = 1 + (count - 1) / columns;
        return Math.min(grid.h(), rows * pitch);
    }
}
