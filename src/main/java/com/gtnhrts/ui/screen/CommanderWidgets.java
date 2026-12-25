package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.ITheme;
import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.viewport.ModularGuiContext;
import com.cleanroommc.modularui.theme.WidgetThemeEntry;
import com.cleanroommc.modularui.widget.Widget;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.cleanroommc.modularui.widgets.FluidDisplayWidget;
import com.cleanroommc.modularui.widgets.ItemDisplayWidget;
import com.cleanroommc.modularui.widgets.ListWidget;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.item.ItemStack;
import org.lwjgl.opengl.GL11;

import java.util.function.IntConsumer;

/** Shared MUI2 controls. All dimensions are measured in the host's logical pixels. */
final class CommanderWidgets {
    interface Paint { void draw(int w, int h, boolean hovered); }
    interface Content { void draw(int x, int y, int w, int h, int mouseX, int mouseY); }
    enum Style { TEXT, OUTLINE, PRIMARY, DANGER, TAB }

    final ModularPanel root;
    final LiquidWidgets ui;
    final RtsTheme.Palette colors;
    final CommanderBounds window;
    final CommanderBounds header, body;
    final int pad;

    CommanderWidgets(ModularPanel panel, LiquidWidgets ui, ITheme theme, CommanderBounds window) {
        this.ui = ui;
        this.root = panel;
        this.window = window;
        this.colors = palette(theme);
        this.pad = window.pad();
        var local = window.local();
        this.header = local.top(window.headerHeight());
        this.body = local.below(header.h()).inset(pad);
        panel.disableThemeBackground(true).disableHoverBackground().background((ctx, x, y, w, h, t) -> {
            rect(0, 0, w, h, 8, colors.border);
            rect(1, 1, w - 2, h - 2, 7, colors.bg);
            rect(1, 1, w - 2, header.h() - 1, 6, colors.nav);
            rect(1, header.h() - 1, w - 2, 1, 0, colors.border);
        });
    }

    private static RtsTheme.Palette palette(ITheme theme) {
        var base = RtsTheme.resolvedPalette();
        if (theme == null || !theme.getId().startsWith("gtnhrts.")) return base;
        var panel = theme.getPanelTheme().getTheme();
        var button = theme.getButtonTheme().getTheme();
        var hover = theme.getButtonTheme().getHoverTheme();
        return new RtsTheme.Palette(panel.getColor(), button.getColor(), hover.getColor(),
                panel.getTextColor(), panel.getIconColor(), button.getIconColor(), hover.getIconColor(),
                theme.getTextFieldTheme().getTheme().getColor(), theme.getToggleButtonTheme().getTheme().getColor(),
                theme.getScrollbarTheme().getTheme().getColor(), base.dark);
    }

    static void rect(int x, int y, int w, int h, int radius, int color) {
        if (w <= 0 || h <= 0) return;
        LiquidGlassRenderer.drawRoundedRect(x, y, w, h, radius, color);
    }

    static void label(String value, int x, int y, int w, int h, float size, int color, boolean bold, int align) {
        if (value == null || value.isEmpty() || w < 1 || h < 1) return;
        var font = bold ? RtsTrueTypeFont.bold(size) : RtsTrueTypeFont.regular(size);
        var trimmed = font.trim(value, w);
        float left = align == 0 ? x + (w - font.width(trimmed)) / 2f
                : align < 0 ? x : x + w - font.width(trimmed);
        font.draw(trimmed, left, y + (h - font.height()) / 2f, color);
    }

    static void text(String value, int x, int y, int w, int h, float size, int color) {
        label(value, x, y, w, h, size, color, false, -1);
    }

    static void strong(String value, int x, int y, int w, int h, float size, int color) {
        label(value, x, y, w, h, size, color, true, -1);
    }

    static void right(String value, int x, int y, int w, int h, float size, int color) {
        label(value, x, y, w, h, size, color, false, 1);
    }

    static void center(String value, int x, int y, int w, int h, float size, int color) {
        label(value, x, y, w, h, size, color, true, 0);
    }

    void paint(CommanderBounds b, Paint painter) {
        if (b.w() <= 0 || b.h() <= 0) return;
        var widget = new Widget<>();
        widget.pos(b.x(), b.y()).size(b.w(), b.h()).invisible()
                .background((ctx, x, y, w, h, t) -> painter.draw(w, h, widget.isHovering()));
        root.child(widget);
    }

    void surface(CommanderBounds bounds) {
        paint(bounds, (w, h, hover) -> {
            rect(0, 0, w, h, 6, colors.border);
            rect(1, 1, w - 2, h - 2, 5, colors.surface);
        });
    }

    void title(CommanderBounds b, String value) {
        paint(b, (w, h, hovered) -> strong(value, 0, 0, w, h, 16, colors.ink));
    }

    /** The existing IME fields and recipe/world canvases work in absolute host coordinates. */
    void content(CommanderBounds b, Content draw) {
        if (b.w() <= 0 || b.h() <= 0) return;
        root.child(new Canvas(draw).pos(b.x(), b.y()).size(b.w(), b.h()));
    }

    private static final class Canvas extends Widget<Canvas> {
        private final Content painter;
        Canvas(Content painter) {
            this.painter = painter;
            invisible();
        }

        @Override
        public void draw(ModularGuiContext ctx, WidgetThemeEntry<?> theme) {
            var a = getArea();
            GL11.glPushMatrix();
            try {
                GL11.glTranslatef(-a.x, -a.y, 0);
                painter.draw(a.x, a.y, a.width, a.height, ctx.getAbsMouseX(), ctx.getAbsMouseY());
            } finally {
                GL11.glPopMatrix();
            }
        }
    }

    ButtonWidget<?> action(int width, int height, Paint painter, IntConsumer pressed) {
        var button = new ButtonWidget<>();
        button.size(width, height).invisible()
                .background((ctx, x, y, w, h, t) -> painter.draw(w, h, button.isBelowMouse() && !ui.isPopupOpen()));
        if (pressed != null) button.onMousePressed(mouse -> {
            if (mouse < 0 || mouse > 2) return false;
            pressed.accept(mouse);
            return true;
        });
        return button;
    }

    void hit(CommanderBounds b, Paint painter, IntConsumer pressed) {
        if (b.w() < 1 || b.h() < 1) return;
        root.child(action(b.w(), b.h(), painter, pressed).pos(b.x(), b.y()));
    }

    void button(CommanderBounds b, String label, Style style, Runnable click) {
        button(b, label, null, style, null, click);
    }

    void icon(CommanderBounds b, RtsIcons.Icon icon, String tip, Runnable click) {
        button(b, "", icon, Style.TEXT, tip, click);
    }

    void button(CommanderBounds b, String title, RtsIcons.Icon icon, Style style, String tip, Runnable click) {
        hit(b, (w, h, hovered) -> {
            boolean active = click != null;
            boolean primary = style == Style.PRIMARY && active;
            int ink = !active ? colors.muted : primary ? colors.onAccent()
                    : style == Style.DANGER ? colors.trmDanger() : colors.ink;
            if (primary) rect(0, 0, w, h, 5, hovered ? colors.accentHover : colors.accent);
            else if (style == Style.OUTLINE) {
                rect(0, 0, w, h, 5, hovered ? colors.accent : colors.border);
                rect(1, 1, w - 2, h - 2, 4, hovered ? colors.hover : colors.surface);
            } else if (hovered && active) rect(0, 0, w, h, 5, colors.hover);
            boolean named = title != null && !title.isBlank();
            int size = Math.max(10, Math.min(19, h - 10));
            int dx = named && icon != null && w >= 94 ? size + 5 : 0;
            if (icon != null && (!named || dx != 0))
                RtsIcons.draw(icon, named ? 10 + size / 2.0 : w / 2.0, h / 2.0, size, ink);
            if (named) center(title, dx + 3, 0, w - dx - 6, h, h >= 34 ? 14 : 12, ink);
            if (hovered && tip != null) tooltip(tip);
        }, click == null ? null : mouse -> { if (mouse == 0) click.run(); });
    }

    void tooltip(String tip) {
        var ctx = root.getContext();
        ui.deferTooltip(tip, ctx.getAbsMouseX(), ctx.getAbsMouseY());
    }

    void tabs(CommanderBounds b, String[] labels, int selected, IntConsumer onSelect) {
        int width = Math.max(1, b.w() / labels.length);
        Flow row = Flow.row().pos(b.x(), b.y()).size(b.w(), b.h()).childPadding(0);
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            row.child(action(width, b.h(), (w, h, hovered) -> {
                if (hovered) rect(1, 2, w - 2, h - 4, 4, colors.hover);
                int ink = selected == index ? colors.accent : colors.ink;
                center(labels[index], 2, 0, w - 4, h, Math.min(h >= 37 ? 16 : 13, Math.max(11, w / 4)), ink);
                if (selected == index) rect(3, h - 3, w - 6, 3, 1, ink);
            }, mouse -> { if (mouse == 0) onSelect.accept(index); }));
        }
        root.child(row);
    }

    private static final class Rows extends ListWidget<IWidget, Rows> {
        private final LiquidWidgets ui;
        private final String key;
        private int scroll;

        Rows(LiquidWidgets ui, String key) {
            this.ui = ui;
            this.key = key;
            scroll = key == null ? 0 : ui.getScrollOffset(key);
            showScrollShadows(false);
        }

        @Override public boolean layoutWidgets() {
            if (!super.layoutWidgets()) return false;
            getScrollData().scrollTo(getScrollArea(), scroll);
            return true;
        }

        @Override public void onUpdate() {
            super.onUpdate();
            if (getScrollData() != null && getArea().height > 0) {
                scroll = getScrollY();
                if (key != null) ui.setScrollOffset(key, scroll);
            }
        }
    }

    void list(CommanderBounds bounds, int count, java.util.function.IntFunction<IWidget> row) {
        list(null, bounds, count, row);
    }

    void list(String key, CommanderBounds bounds, int count, java.util.function.IntFunction<IWidget> row) {
        if (count == 0 || bounds.h() <= 0) return;
        var list = new Rows(ui, key);
        list.pos(bounds.x(), bounds.y()).size(bounds.w(), bounds.h());
        for (int i = 0; i < count; i++) list.child(row.apply(i));
        root.child(list);
    }

    /** Large stock and material pickers bind a fixed number of row views to a scrolling window. */
    static final class VirtualRows extends ListWidget<IWidget, VirtualRows> {
        private final LiquidWidgets ui;
        private final String id;
        private final int total;
        private final int pitch;
        private int offset;
        VirtualRows(LiquidWidgets ui, String id, int total, int pitch) {
            this.ui = ui;
            this.id = id;
            this.total = total;
            this.pitch = pitch;
            this.offset = ui.getScrollOffset(id);
            showScrollShadows(false);
        }
        int index(int cell) { return super.getScrollY() / pitch + cell; }
        @Override public int getScrollY() { return super.getScrollY() % pitch; }
        @Override public boolean layoutWidgets() {
            if (!super.layoutWidgets()) return false;
            getScrollData().setScrollSize(total * pitch);
            getScrollData().setScrollSpeed(pitch);
            getScrollData().scrollTo(getScrollArea(), offset);
            return true;
        }
        @Override public void onUpdate() {
            super.onUpdate();
            if (getArea().height > 0) {
                offset = super.getScrollY();
                ui.setScrollOffset(id, offset);
            }
        }
    }

    interface RowPainter { void draw(int index, int width, int height, boolean over); }

    void virtualList(String id, CommanderBounds bounds, int total, int pitch, java.util.function.IntFunction<ItemKey> material,
                     RowPainter paint,
                     java.util.function.BiConsumer<Integer, Integer> press) {
        if (total == 0 || bounds.h() <= 0) return;
        var list = new VirtualRows(ui, id, total, pitch);
        list.pos(bounds.x(), bounds.y()).size(bounds.w(), bounds.h());
        int count = Math.min(total, 1 + (bounds.h() + pitch - 1) / pitch);
        for (int cell = 0; cell < count; cell++) {
            int n = cell;
            int[] painted = {-1};
            var icon = material == null ? null : new InventoryGrid.CellIcon(pitch - 7);
            var row = action(bounds.w() - 9, pitch, (w,h,over) -> {
                int index = list.index(n);
                painted[0] = index;
                if (icon != null) icon.show(index < total ? material.apply(index) : null, ItemKeyAdapter::toStack);
                if (index < total) paint.draw(index,w,h,over);
            }, mouse -> {
                int index = list.index(n);
                if (press != null && index < total && index == painted[0]) press.accept(index,mouse);
            });
            if (icon != null) row.child(icon.pos(0, 3));
            list.child(row);
        }
        root.child(list);
    }

    static Widget<?> display(ItemKey key, ItemStack icon, int size) {
        if (key != null && key.isFluid()) {
            var fluid = ItemKeyAdapter.toFluidStack(key, 1000);
            if (fluid != null) return new FluidDisplayWidget().value(fluid).displayAmount(false)
                    .contentPadding(2).size(size).invisible();
        }
        return new ItemDisplayWidget().item(icon).displayAmount(false).size(size).invisible();
    }
}
