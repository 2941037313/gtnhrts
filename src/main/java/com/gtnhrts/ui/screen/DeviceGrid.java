package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.value.ObjectValue;
import com.cleanroommc.modularui.widget.Widget;
import com.cleanroommc.modularui.widget.scroll.VerticalScrollData;
import com.cleanroommc.modularui.widgets.ItemDisplayWidget;
import com.cleanroommc.modularui.widgets.layout.Grid;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.screen.DeviceCatalog.Group;
import com.gtnhrts.ui.screen.DeviceCatalog.State;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.StorageAccessConfig.Access;
import net.minecraft.item.ItemStack;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static com.gtnhrts.ui.screen.CommanderWidgets.rect;

/** Same pitch and scrolling convention as the inventory. Only visible rows plus one are mounted. */
final class DeviceGrid extends Grid {
    static final class Position {
        private int first, inset;

        void startAt(int index) { first = Math.max(0, index); inset = 0; }
        int offset(int columns, int pitch) { return first / columns * pitch + Math.min(pitch - 1, inset); }
        void remember(int offset, int columns, int pitch) {
            first = offset / pitch * columns;
            inset = offset % pitch;
        }
    }

    private final VerticalScrollData scroll = new VerticalScrollData(false, 5).cancelScrollEdge(true);
    private final List<Group> entries;
    private final Position position;
    private final TerminalCatalog.Grid cells;

    DeviceGrid(CommanderWidgets k, CommanderBounds box, List<Group> entries, Position position, Group selected,
               Consumer<Group> hover, BiConsumer<Group, Integer> press) {
        this.entries = entries;
        this.position = position;
        cells = TerminalCatalog.Grid.fit(box.w(), box.h(), 30);
        int pitch = cells.pitch();
        int width = cells.columns() * pitch + InventoryLayout.SCROLLBAR;
        pos(box.x() + (box.w() - width) / 2, box.y()).size(width, box.h());
        scroll.setScrollSpeed(pitch);
        scrollable(scroll);
        showScrollShadows(false);
        int rows = Math.min(cells.rows(entries.size()), (box.h() + pitch - 1) / pitch + 1);
        for (int r = 0; r < rows; r++) {
            var row = new IWidget[cells.columns()];
            for (int col = 0; col < row.length; col++)
                row[col] = tile(k, r * row.length + col, selected, hover, press);
            row(row);
        }
    }

    @Override public int getScrollY() { return super.getScrollY() % cells.pitch(); }

    @Override public boolean layoutWidgets() {
        if (!super.layoutWidgets()) return false;
        scroll.setScrollSize(cells.rows(entries.size()) * cells.pitch());
        scroll.scrollTo(getScrollArea(), position.offset(cells.columns(), cells.pitch()));
        return true;
    }

    @Override public void onUpdate() {
        super.onUpdate();
        // ModularPanel.onOpen ticks children before their first layout, with scroll still at zero.
        if (getArea().height > 0) remember();
    }

    private void remember() {
        position.remember(scroll.getScroll(), cells.columns(), cells.pitch());
    }

    Group at(int cell) {
        int index = scroll.getScroll() / cells.pitch() * cells.columns() + cell;
        return index >= 0 && index < entries.size() ? entries.get(index) : null;
    }

    private static final class Cell {
        Group painted;
        ItemStack stack;
        State state;

        void bind(Group next) {
            if (painted == next) return;
            painted = next;
            stack = next == null || next.first().reason() == Access.UNKNOWN ? null : DeviceIcons.icon(next.first().station());
            if (next == null) return;
            state = next.first().state();
            for (var member : next.members()) {
                if (member.state() == State.FAULT) { state = State.FAULT; break; }
                if (member.state() == State.RESTRICTED || member.state() == State.RUNNING && state != State.RESTRICTED)
                    state = member.state();
            }
        }
    }

    private IWidget tile(CommanderWidgets k, int cell, Group selected, Consumer<Group> hover,
                         BiConsumer<Group, Integer> press) {
        var current = new Cell();
        int pitch = cells.pitch();
        var p = k.colors;
        var button = k.action(pitch, pitch, (w,h,over) -> {
            current.bind(at(cell));
            var tile = current.painted;
            if (tile == null) return;
            boolean chosen = selected == tile;
            rect(0,0,w - 1,h - 1,3,chosen ? p.accent : over ? p.hover : p.surface);
            if (chosen) rect(1,1,w - 3,h - 3,2,p.hover);
            if (current.stack == null) RtsIcons.draw(tile.first().storage() ? RtsIcons.Icon.STORAGE
                    : RtsIcons.Icon.CUBE_3D, w / 2d, h / 2d, w - 10, p.muted);
            if (over) hover.accept(tile);
        }, mouse -> {
            // Scroll animations can advance between the last draw and the press.
            var live = at(cell);
            if (live == null || live != current.painted) return;
            remember();
            press.accept(live, mouse);
        });
        button.child(new ItemDisplayWidget().item(new ObjectValue.Dynamic<>(ItemStack.class, () -> current.stack, null))
                .displayAmount(false).pos(1,1).size(pitch - 3).invisible());
        // A sibling after ItemDisplayWidget paints above the item, including GT's custom renderer.
        button.child(new Widget<>().size(pitch).invisible().overlay((ctx,x,y,w,h,theme) -> {
            var tile = current.painted;
            if (tile == null) return;
            rect(1,1,7,7,3,p.surface);
            rect(2,2,5,5,2,color(current.state, p));
            if (tile.single()) return;
            String text = Integer.toString(tile.count());
            int width = Math.min(w - 2, text.length() * 7 + 4);
            rect(w - width - 1,h - 13,width,12,2,0xDC10151D);
            CommanderWidgets.center(text,w - width - 1,h - 13,width,12,text.length() > 4 ? 8 : 10,0xFFFFFFFF);
        }));
        return button;
    }

    static int color(State state, RtsTheme.Palette p) {
        return switch (state) {
            case READY -> p.trmOk();
            case RUNNING -> p.accent;
            case FAULT -> p.trmDanger();
            case RESTRICTED -> p.trmWarn();
            case UNKNOWN, REMOVED -> p.muted;
        };
    }
}
