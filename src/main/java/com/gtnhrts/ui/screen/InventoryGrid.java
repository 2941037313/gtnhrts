package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.viewport.ModularGuiContext;
import com.cleanroommc.modularui.utils.Alignment;
import com.cleanroommc.modularui.value.ObjectValue;
import com.cleanroommc.modularui.widget.ParentWidget;
import com.cleanroommc.modularui.widget.scroll.ScrollArea;
import com.cleanroommc.modularui.widget.scroll.VerticalScrollData;
import com.cleanroommc.modularui.widgets.FluidDisplayWidget;
import com.cleanroommc.modularui.widgets.ItemDisplayWidget;
import com.cleanroommc.modularui.widgets.layout.Grid;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import org.lwjgl.opengl.GL11;

import java.util.List;
import java.util.function.IntFunction;
import java.util.function.Supplier;

import static com.gtnhrts.ui.screen.CommanderWidgets.*;
import static com.gtnhrts.ui.screen.TerminalCatalog.*;

/** Virtual rows. MUI owns scrolling, hit testing and clipping; the pool only holds visible cells plus one row. */
final class InventoryGrid extends Grid {
    interface Click { void accept(Row row, int mouse); }
    private final Supplier<List<Row>> rows;
    private final InventoryLayout layout;
    private final int columns, pitch;
    private final VerticalScrollData scroll = new VerticalScrollData(false, 5) {
        // Apply each wheel step immediately. A pending tween can move a new search or undo a thumb drag.
        @Override public void animateTo(ScrollArea area, int y) { scrollTo(area, y); }
    };
    private final SlotBadge.Batch counts;
    private final boolean[] pins;
    private int position;

    InventoryGrid(CommanderWidgets k, InventoryLayout layout, Supplier<List<Row>> rows, int offset,
                  java.util.function.Function<ItemKey, ItemStack> items, java.util.function.Consumer<Row> onHover,
                  Click click) {
        this.rows = rows;
        this.layout = layout;
        columns = layout.columns();
        pitch = layout.rowPitch();
        position = offset;
        var box = layout.grid();
        scroll.setScrollSpeed(pitch);
        scrollable(scroll);
        showScrollShadows(false);
        pos(box.x(), box.y()).size(box.w(), box.h());
        int activeRows = layout.poolRows(rows.get().size());
        counts = new SlotBadge.Batch(columns, activeRows, pitch);
        pins = new boolean[columns * activeRows];
        for (int r = 0; r < activeRows; r++) {
            IWidget[] cells = new IWidget[columns];
            for (int col = 0; col < columns; col++) {
                int cell = r * columns + col;
                cells[col] = tile(k, cell, items, onHover, click);
            }
            row(cells);
        }
    }

    private Row at(int cell) {
        int index = (scroll.getScroll() / pitch) * columns + cell;
        var entries = rows.get();
        return index >= 0 && index < entries.size() ? entries.get(index) : null;
    }

    @Override public int getScrollY() { return super.getScrollY() % pitch; }

    @Override public boolean layoutWidgets() {
        if (!super.layoutWidgets()) return false;
        syncPosition(position);
        return true;
    }

    void syncPosition(int pos) {
        int lineCount = (rows.get().size() + columns - 1) / columns;
        scroll.setScrollSize(lineCount * pitch);
        scroll.scrollTo(getScrollArea(), Math.max(0, pos));
        position = scroll.getScroll();
    }

    int offset() { return scroll.getScroll(); }

    @Override public void onUpdate() {
        // ModularPanel.onOpen ticks children before the first layout has restored the offset.
        if (getArea().height > 0) position = scroll.getScroll();
        super.onUpdate();
    }

    private IWidget tile(CommanderWidgets k, int cell, java.util.function.Function<ItemKey, ItemStack> items,
                         java.util.function.Consumer<Row> hover, Click click) {
        var icon = new CellIcon(pitch, InventoryLayout.iconInset(pitch));
        var button = k.action(pitch, pitch, (w, h, over) -> {
            var entry = at(cell);
            if (entry != icon.painted) {
                icon.update(entry, items);
                pins[cell] = entry != null && entry.pattern();
                counts.update(cell, icon.count);
            }
            icon.paintedOffset = offset();
            if (entry == null) return;
            if (over) {
                icon.hover(k.ui);
                CommanderSkin.inventoryHover(1, 1, w - 2, h - 2);
                hover.accept(entry);
            }
        }, null);
        button.onMousePressed(mouse -> {
            // Even a sub-row scroll can put the pointer over a different icon between frames.
            var live = at(cell);
            if (mouse < 0 || mouse > 2 || offset() != icon.paintedOffset || live == null
                    || !live.equals(icon.painted)) return false;
            click.accept(live, mouse);
            return true;
        });
        return button.child(icon);
    }

    static int visibleSlots(InventoryLayout layout, int offset, int entries, int capacity) {
        int first = offset / layout.rowPitch() * layout.columns();
        return Math.max(0, Math.min(capacity, layout.lastVisible(offset, entries) - first));
    }

    // MUI has established the viewport clip here. Match the item pool's partially scrolled first row.
    @Override public void preDraw(ModularGuiContext ctx, boolean transformed) {
        super.preDraw(ctx, transformed);
        if (!transformed) {
            int count = visibleSlots(layout, offset(), rows.get().size(), pins.length);
            CommanderSkin.inventoryGrid(CommanderSkin.palette(), columns, pitch, count, getScrollY());
        }
    }

    // The children have painted their real item/fluid sprites. Submit their labels as one clipped layer.
    @Override public void postDraw(ModularGuiContext ctx, boolean transformed) {
        if (!transformed) {
            GL11.glPushMatrix();
            try {
                GL11.glTranslatef(0, -getScrollY(), 0);
                var colors = CommanderSkin.palette();
                for (int i = 0; i < pins.length; i++) {
                    if (!pins[i]) continue;
                    int x = i % columns * pitch, y = i / columns * pitch;
                    int mark = Math.max(8, Math.min(12, pitch / 3));
                    rect(x, y, mark, mark, 3, colors.bg);
                    RtsIcons.draw(RtsIcons.Icon.PIN, x + mark * .5, y + mark * .5, mark - 1, colors.trmAccentText());
                }
                counts.draw();
            } finally {
                GL11.glPopMatrix();
            }
        }
        super.postDraw(ctx, transformed);
    }

    static final class CellIcon extends ParentWidget<CellIcon> {
        private final int pitch;
        private Row painted;
        private int paintedOffset = -1;
        private String count;
        private ItemKey key;
        private ItemStack stack;
        private FluidStack liquid;

        CellIcon(int size) { this(size, 0); }

        CellIcon(int size, int inset) {
            pitch = size;
            size(size);
            invisible();
            child(new ItemDisplayWidget().item(new ObjectValue.Dynamic<>(ItemStack.class, () -> stack, null))
                    .displayAmount(false).size(size - 2 * inset).pos(inset, inset).invisible());
            child(new FluidDisplayWidget().value(new ObjectValue.Dynamic<>(FluidStack.class, () -> liquid, null))
                    .contentPadding(1 + inset).displayAmount(false).size(size).invisible());
        }

        void update(Row next, java.util.function.Function<ItemKey, ItemStack> items) {
            if (painted == next) return;
            painted = next;
            count = next == null ? "" : next.count() > 0 ? badge(next.key(), next.count(), pitch)
                    : com.gtnhrts.client.RtsI18n.zhEn("合成", "Craft");
            show(next == null ? null : next.key(), items);
        }

        boolean hasContent() { return stack != null || liquid != null; }

        void hover(LiquidWidgets ui) { ui.hoverItem(key, stack); }

        void showDevice(ItemStack device) {
            key = null;
            liquid = null;
            stack = device;
        }

        void show(ItemKey next, java.util.function.Function<ItemKey, ItemStack> items) {
            if (key == next) return;
            key = next;
            liquid = key != null && key.isFluid() ? ItemKeyAdapter.toFluidStack(key, 1000) : null;
            stack = key != null && liquid == null ? items.apply(key) : null;
        }
    }

    static Grid backpack(CommanderWidgets k, TerminalInventoryGrid grid, int start, int rowCount,
                         IntFunction<ItemStack> source, java.util.function.Consumer<ItemStack> hover,
                         java.util.function.BiConsumer<Integer, Integer> press) {
        int size = grid.pitch();
        var result = new Grid().size(grid.width(), size * rowCount).showScrollShadows(false)
                .minColWidth(1).minRowHeight(size).alignment(Alignment.TopLeft);
        for (int r = 0; r < rowCount; r++) {
            IWidget[] cells = new IWidget[9];
            for (int c = 0; c < cells.length; c++) {
                int index = grid.index(start + r * 9 + c);
                ItemStack[] painted = {null};
                int width = grid.slotWidth(c);
                int art = Math.min(width, size - 2 * InventoryLayout.iconInset(size));
                var button = k.action(width, grid.slotSize(), (w, h, over) -> {
                    var stack = source.apply(index);
                    var player = net.minecraft.client.Minecraft.getMinecraft().thePlayer;
                    var held = player == null ? null : player.inventory.getItemStack();
                    boolean fits = over && held != null && (stack == null || !stack.isItemEqual(held)
                            || !ItemStack.areItemStackTagsEqual(stack, held) || stack.stackSize < stack.getMaxStackSize());
                    boolean currentHotbar = player != null && index == player.inventory.currentItem;
                    backpackSlot(k.colors, 0, 0, w, h, over, currentHotbar, fits);
                    if (!ItemStack.areItemStacksEqual(stack, painted[0]))
                        painted[0] = stack == null ? null : stack.copy();
                    if (over && stack != null) {
                        k.ui.hoverItem(null, stack);
                        hover.accept(stack);
                    }
                }, mouse -> {
                    if (ItemStack.areItemStacksEqual(painted[0], source.apply(index))) press.accept(index, mouse);
                });
                cells[c] = button.marginRight(2).child(new ItemDisplayWidget().item(
                        new ObjectValue.Dynamic<>(ItemStack.class, () -> source.apply(index), null))
                        .displayAmount(false).size(art).pos((width - art) / 2, (grid.slotSize() - art) / 2).invisible().overlay((ctx, x, y, w, h, theme) -> {
                            var stack = source.apply(index);
                            if (stack != null && stack.stackSize > 1)
                                SlotBadge.draw(compact(stack.stackSize), 0, 0, w, 0xFFFFFFFF);
                        }));
            }
            result.row(cells);
        }
        return result;
    }
}
