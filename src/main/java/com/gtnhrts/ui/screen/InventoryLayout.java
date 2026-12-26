package com.gtnhrts.ui.screen;

/** Geometry of the storage and player grids in the terminal. */
record InventoryLayout(CommanderBounds search, CommanderBounds filters, CommanderBounds grid, CommanderBounds bag,
                       int columns, int rowPitch, int bagPitch) {
    static final int SCROLLBAR = 7;
    static final int MIN_PITCH = 20; // smallest manually resized backpack cell
    static final int MIN_GRID_PITCH = 20;
    static final int PREFERRED_PITCH = UiDensity.DEFAULT.slot;
    static final int ONE_ROW_WIDTH = 640;
    static final int MAX_PITCH = 54;
    static final int BAG_HEADER = 20;
    static final int HOTBAR_GAP = 5;

    static int slotPitch(int viewportWidth, int guiWidth) {
        return UiDensity.slotPitch(viewportWidth, guiWidth, com.gtnhrts.RtsConfig.uiShowNeiSidebars, UiDensity.current());
    }

    // ItemDisplayWidget leaves a 1px border of its own. The fluid renderer uses the matching inset.
    static int iconInset(int pitch) { return Math.max(0, Math.round(pitch / 18f) - 1); }

    static InventoryLayout fit(CommanderBounds area) { return fit(area, PREFERRED_PITCH, false); }

    static InventoryLayout fit(CommanderBounds area, int preferredPitch, boolean folded) {
        return fitWithBag(area, preferredPitch, folded, 0);
    }

    static InventoryLayout fitWithBag(CommanderBounds area, int preferredPitch, boolean folded, int requested) {
        boolean wide = area.w() >= ONE_ROW_WIDTH;
        int gap = CommanderBounds.TOOL_GAP;
        int height = area.h() < 180 ? 20 : wide ? 28 : 26;
        // The mode selector and queue shortcut must never shrink a one-line search below 180.
        int searchWidth = Math.min(352, 180 + (height + gap) * 2 + Math.max(0, area.w() - ONE_ROW_WIDTH) / 3);
        var search = wide ? area.top(height).left(searchWidth) : area.top(height);
        var filters = wide ? area.top(height).after(search.w() + gap) : area.below(height + gap).top(height);
        var content = area.below((height + gap) * (wide ? 1 : 2));
        var cells = TerminalCatalog.Grid.fit(content.w(), content.h(), preferredPitch);
        int pitch = cells.pitch();
        int width = cells.columns() * pitch;
        int margin = Math.max(0, (content.w() - width - SCROLLBAR) / 2);
        int ceiling = maxBagPitch(content.h(), content.w(), pitch);
        int slot = Math.min(ceiling, requested > 0 ? Math.max(MIN_PITCH, requested) : pitch);
        if (folded || slot < MIN_PITCH) slot = 0;
        int bagHeight = BAG_HEADER + (slot == 0 ? 0 : slot * 4 + HOTBAR_GAP);
        int room = Math.max(0, content.h() - bagHeight - CommanderBounds.GAP);
        int lines = room / pitch;
        var aligned = content.after(margin);
        var grid = aligned.left(width + SCROLLBAR).top(lines > 0 ? lines * pitch : room);
        // Keep all nine backpack columns square even on a full-width standalone terminal.
        int bagWidth = slot == 0 ? width : slot * 9;
        var bag = content.after(Math.min(margin, content.w() - bagWidth)).left(bagWidth).bottom(bagHeight);
        return new InventoryLayout(search, filters, grid, bag, cells.columns(), pitch, slot);
    }

    CommanderBounds besideBag() {
        int left = bag.right() + 14;
        return new CommanderBounds(left, bag.y(), filters.right() - left, bag.h());
    }

    // Keep both feedback cards and their click targets clear of all four inventory rows.
    CommanderBounds noticeArea(boolean freeBesideBag) {
        if (bagPitch == 0) return null;
        var side = besideBag().below(BAG_HEADER);
        if (freeBesideBag && side.w() >= 172) return side.before(26);
        return new CommanderBounds(search.x(), bag.y() - CommanderBounds.GAP - 68,
                filters.right() - search.x(), 68);
    }

    int firstVisible(int offset, int size) {
        if (size <= 0) return 0;
        return Math.min(size, 1 + Math.max(0, Math.min(offset, scrollLimit(size))) / rowPitch * columns);
    }

    int lastVisible(int offset, int size) {
        int end = Math.max(0, Math.min(offset, scrollLimit(size))) + grid.h();
        return Math.min(size, (end + rowPitch - 1) / rowPitch * columns);
    }

    private static int maxBagPitch(int height, int width, int pitch) {
        int space = height - BAG_HEADER - HOTBAR_GAP - CommanderBounds.GAP - pitch;
        return Math.min(Math.min(64, width / 9), space / 4);
    }

    int maxBagPitch() { return maxBagPitch(bag.bottom() - grid.y(), filters.right() - search.x(), rowPitch); }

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
