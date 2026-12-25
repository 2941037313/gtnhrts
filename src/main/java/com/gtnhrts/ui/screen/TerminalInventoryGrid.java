package com.gtnhrts.ui.screen;

/** 前三行是主背包，第四行是快捷栏。格子之间的缝隙不能触发放置。 */
record TerminalInventoryGrid(int left, int top, int pitch) {
    int index(int cell) { return (cell + 9) % 36; }
    int slotSize() { return pitch - 2; }
    int x(int cell) { return left + cell % 9 * pitch; }
    int y(int cell) { return top + cell / 9 * pitch + (cell >= 27 ? InventoryLayout.HOTBAR_GAP : 0); }

    int at(int mx, int my) {
        for (int cell = 0; cell < 36; cell++) {
            int dx = mx - x(cell), dy = my - y(cell);
            if (dx >= 0 && dy >= 0 && dx < slotSize() && dy < slotSize()) return index(cell);
        }
        return -1;
    }
}
