package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.widget.Widget;
import com.cleanroommc.modularui.widget.scroll.VerticalScrollData;
import com.cleanroommc.modularui.widgets.layout.Grid;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.IntFunction;

/** MUI clips and scrolls the grid. Only visible rows and a single spare row have widgets. */
class VirtualGrid<T> extends Grid {
    static final class Position {
        private int first, inset;

        void startAt(int index) { first = Math.max(0, index); inset = 0; }
        int offset(int columns, int pitch) { return first / columns * pitch + Math.min(pitch - 1, inset); }
        void reveal(int index, int columns, int pitch, int viewport) {
            if (index < 0 || viewport <= 0) return;
            int row = index / columns * pitch;
            int top = offset(columns, pitch);
            if (row < top) remember(row, columns, pitch);
            else if (row + pitch > top + viewport)
                remember(Math.max(0, row + pitch - viewport), columns, pitch);
        }

        void remember(int offset, int columns, int pitch) {
            first = offset / pitch * columns;
            inset = offset % pitch;
        }
    }

    private final VerticalScrollData scroll = new VerticalScrollData(false, 5).cancelScrollEdge(true);
    private final List<T> entries;
    private final Position position;
    private final int columns, height, totalRows, poolRows;

    static int columns(CommanderBounds area, int pitch) {
        return Math.max(1, (area.w() - InventoryLayout.SCROLLBAR) / pitch);
    }

    VirtualGrid(CommanderBounds box, List<T> entries, Position position, int cellWidth, int cellHeight) {
        this.entries = entries;
        this.position = position;
        columns = columns(box, cellWidth);
        height = cellHeight;
        totalRows = (entries.size() + columns - 1) / columns;
        poolRows = Math.min(totalRows, (box.h() + height - 1) / height + 1);
        int width = columns * cellWidth + InventoryLayout.SCROLLBAR;
        pos(box.x() + (box.w() - width) / 2, box.y()).size(width, box.h());
        scroll.setScrollSpeed(height);
        scrollable(scroll);
        showScrollShadows(false);
    }

    final void populate(IntFunction<IWidget> create) {
        for (int r = 0; r < poolRows; r++) {
            var row = new IWidget[columns];
            for (int c = 0; c < columns; c++) row[c] = create.apply(r * columns + c);
            row(row);
        }
    }

    @Override public int getScrollY() { return super.getScrollY() % height; }

    @Override public boolean layoutWidgets() {
        if (!super.layoutWidgets()) return false;
        scroll.setScrollSize(totalRows * height);
        scroll.scrollTo(getScrollArea(), position.offset(columns, height));
        return true;
    }

    @Override public void onUpdate() {
        super.onUpdate();
        // ModularPanel ticks children before the first layout has restored the scroll offset.
        if (getArea().height > 0) remember();
    }

    final void remember() { position.remember(offset(), columns, height); }
    final int offset() { return scroll.getScroll(); }

    final T at(int cell) {
        int index = offset() / height * columns + cell;
        return index >= 0 && index < entries.size() ? entries.get(index) : null;
    }

    interface Paint<T> { void draw(T value, int width, int height, boolean hover); }

    /** Bind item/fluid icons when the recycled cell changes, never by re-parsing keys each frame. */
    static <T> VirtualGrid<T> items(CommanderWidgets k, CommanderBounds box, List<T> entries, Position position,
                                    int width, int height, int iconSize, int x, int y,
                                    BiConsumer<InventoryGrid.CellIcon, T> bind, Paint<T> paint,
                                    BiConsumer<T, Integer> press) {
        return items(k, box, entries, position, width, height, iconSize, x, y, bind, paint, null, press);
    }

    static <T> VirtualGrid<T> items(CommanderWidgets k, CommanderBounds box, List<T> entries, Position position,
                                    int width, int height, int iconSize, int x, int y,
                                    BiConsumer<InventoryGrid.CellIcon, T> bind, Paint<T> paint, Paint<T> foreground,
                                    BiConsumer<T, Integer> press) {
        var grid = new VirtualGrid<>(box, entries, position, width, height);
        grid.populate(cell -> {
            class Tile {
                final InventoryGrid.CellIcon icon = new InventoryGrid.CellIcon(iconSize);
                T painted;
                int offset = -1;

                void draw(int w, int h, boolean hover) {
                    T next = grid.at(cell);
                    if (next != painted) {
                        painted = next;
                        icon.showDevice(null);
                        if (next != null) bind.accept(icon, next);
                    }
                    offset = grid.offset();
                    if (hover && next != null) icon.hover(k.ui);
                    if (next != null) paint.draw(next, w, h, hover);
                }

                void click(int mouse) {
                    if (painted == null || offset != grid.offset() || painted != grid.at(cell)) return;
                    grid.remember();
                    press.accept(painted, mouse);
                }
            }
            var tile = new Tile();
            var button = k.action(width, height, tile::draw, tile::click).child(tile.icon.pos(x, y));
            // ButtonWidget 只容纳一个子控件。角标和物品都挂在同一个 CellIcon 上，后画角标。
            if (foreground != null) tile.icon.child(new Widget<>().size(iconSize).invisible()
                    .overlay((ctx, left, top, w, h, theme) -> {
                        if (tile.painted != null) foreground.draw(tile.painted, w, h, button.isHovering());
                    }));
            return button;
        });
        return grid;
    }
}
