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
import com.gtnhrts.ui.glass.CommanderSkin;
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
        this.colors = CommanderSkin.palette(theme);
        this.pad = window.pad();
        var local = window.local();
        this.header = local.top(window.headerHeight());
        this.body = window.body();
        panel.disableThemeBackground(true).disableHoverBackground().background(
                (ctx, x, y, w, h, t) -> CommanderSkin.window(colors, 0, 0, w, h, header.h()));
    }

    static void rect(int x, int y, int w, int h, int radius, int color) {
        if (w <= 0 || h <= 0) return;
        LiquidGlassRenderer.drawRoundedRect(x, y, w, h, radius, color);
    }

    static void label(String value, int x, int y, int w, int h, float size, int color, boolean bold, int align) {
        if (value == null || value.isEmpty() || w < 1 || h < 1) return;
        var font = bold ? RtsTrueTypeFont.bold(size) : RtsTrueTypeFont.regular(size);
        var trimmed = font.trimLabel(value, w);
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

    /** Put the rim in the gap, outside the hit area of the first and last cell. */
    void section(CommanderBounds area) {
        if (area.w() < 12 || area.h() < 12) return;
        paint(area.inset(-2), (w, h, hover) -> CommanderSkin.section(colors, 0, 0, w, h));
    }

    /** Keep the item slot's inset and rim separate from the sprite and quantity. */
    static void inventorySlot(RtsTheme.Palette p, int x, int y, int w, int h, boolean over, boolean selected) {
        int fill = RtsTheme.blendColor(p.surface, p.ink, p.dark ? .085f : .135f);
        if (over || selected) fill = RtsTheme.blendColor(fill, p.accent, over ? .32f : .18f);
        int high = RtsTheme.blendColor(fill, 0xFFFFFFFF, p.dark ? .19f : .65f);
        int low = RtsTheme.blendColor(fill, 0xFF000000, p.dark ? .64f : .26f);
        rect(x, y, w, h, 0, over || selected ? p.accent : high);
        if (!over && !selected) rect(x, y, w - 1, h - 1, 0, low);
        rect(x + 1, y + 1, w - 2, h - 2, 0, fill);
    }

    static void tileBackground(RtsTheme.Palette p, int x, int y, int w, int h, boolean over, boolean selected) {
        CommanderSkin.tile(p, x, y, w, h, over, selected);
    }

    void surface(CommanderBounds bounds) {
        paint(bounds, (w, h, hover) -> CommanderSkin.surface(colors, 0, 0, w, h, false));
        section(bounds);
    }

    /** Use spare space only. An empty illustration never displaces text or actions. */
    void illustration(CommanderBounds space, com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon icon) {
        int height = Math.min(64, Math.min(space.h(), space.w() * 2 / 3));
        if (height < 36) return;
        paint(space.bottom(height), (w, h, over) -> com.gtnhrts.ui.glass.RtsPixelIcons.draw(
                icon, w / 2d, h / 2d, h * 1.5, h, 0xE6FFFFFF));
    }

    void title(CommanderBounds b, String value, RtsIcons.Icon icon) {
        paint(b, (w, h, hovered) -> {
            RtsIcons.draw(icon, 9, h / 2d, 16, colors.accent);
            strong(value, 22, 0, w - 22, h, 13, colors.ink);
        });
    }

    void title(CommanderBounds b, String value) {
        paint(b, (w, h, hovered) -> strong(value, 0, 0, w, h, 14, colors.ink));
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
            if (primary) CommanderSkin.primary(colors, 0, 0, w, h, hovered);
            else if (style == Style.OUTLINE) CommanderSkin.outline(colors, 0, 0, w, h, hovered);
            else if (hovered && active) rect(0, 0, w, h, 5, colors.hover);
            boolean hidden = caption(title, icon, w, h, 12, ink);
            if (hovered && (tip != null || hidden)) tooltip(tip == null ? title : tip);
        }, click == null ? null : mouse -> { if (mouse == 0) click.run(); });
    }

    /** Center icon and label together. Use just the symbol if there isn't room for the name. */
    private static boolean caption(String name, RtsIcons.Icon icon, int w, int h, int font, int ink) {
        if (icon == null) {
            center(name, 3, 0, w - 6, h, font, ink);
            return false;
        }
        boolean named = name != null && !name.isBlank();
        int textWidth = named ? (int) Math.ceil(RtsTrueTypeFont.bold(font).width(name)) : 0;
        int gap = 5;
        int size = Math.max(12, Math.min(Math.min(18, h - 10), w - textWidth - gap - 6));
        if (!named || textWidth + gap + size + 6 > w) {
            RtsIcons.draw(icon, w / 2d, h / 2d, Math.min(18, Math.min(w, h) - 7), ink);
            return named;
        }
        int x = (w - size - gap - textWidth) / 2;
        RtsIcons.draw(icon, x + size / 2d, h / 2d, size, ink);
        strong(name, x + size + gap, 0, textWidth + 1, h, font, ink);
        return false;
    }

    void tooltip(String tip) {
        var ctx = root.getContext();
        ui.deferTooltip(tip, ctx.getAbsMouseX(), ctx.getAbsMouseY());
    }

    void tabs(CommanderBounds b, String[] labels, int selected, IntConsumer onSelect) {
        tabs(b, labels, null, selected, onSelect);
    }

    // Don't mix labelled and unlabelled tabs when just one of the translated names is wider.
    private static int tabFont(int width, int height, String[] labels, boolean icons) {
        int preferred = height >= 32 && width >= 90 ? 13 : 12;
        if (!icons) return preferred;
        for (int font = preferred; font >= 11; font--) {
            boolean fits = true;
            for (String label : labels) {
                if (RtsTrueTypeFont.bold(font).width(label) + 23 > width) {
                    fits = false;
                    break;
                }
            }
            if (fits) return font;
        }
        return 0;
    }

    void tabs(CommanderBounds b, String[] labels, RtsIcons.Icon[] icons, int selected, IntConsumer onSelect) {
        int width = Math.max(1, b.w() / labels.length);
        int font = tabFont(width, b.h(), labels, icons != null);
        Flow row = Flow.row().pos(b.x(), b.y()).size(b.w(), b.h()).childPadding(0);
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            row.child(action(width, b.h(), (w, h, hovered) -> {
                if (hovered || selected == index && icons != null)
                    rect(1, 2, w - 2, h - 4, 4, hovered ? colors.hover : colors.trmAccentSoft());
                int ink = selected == index ? colors.accent : colors.ink;
                if (font == 0) {
                    caption("", icons[index], w, h, 12, ink);
                    if (hovered) tooltip(labels[index]);
                } else caption(labels[index], icons == null ? null : icons[index], w, h, font, ink);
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
        int scrollPosition() { return super.getScrollY(); }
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
        virtualList(id, bounds, total, pitch, pitch - 7, material, null, paint, press);
    }

    void virtualList(String id, CommanderBounds bounds, int total, int pitch, int art,
                     java.util.function.IntFunction<ItemKey> material, java.util.function.IntFunction<ItemStack> stack,
                     RowPainter paint, java.util.function.BiConsumer<Integer, Integer> press) {
        if (total == 0 || bounds.h() <= 0) return;
        var list = new VirtualRows(ui, id, total, pitch);
        list.pos(bounds.x(), bounds.y()).size(bounds.w(), bounds.h());
        int count = Math.min(total, 1 + (bounds.h() + pitch - 1) / pitch);
        for (int cell = 0; cell < count; cell++) {
            int n = cell;
            int[] painted = {-1, -1};
            var icon = material == null && stack == null ? null : new InventoryGrid.CellIcon(art);
            var row = action(bounds.w() - 9, pitch, (w,h,over) -> {
                int index = list.index(n);
                if (icon != null && painted[0] != index) {
                    if (material == null) icon.showDevice(index < total ? stack.apply(index) : null);
                    else icon.show(index < total ? material.apply(index) : null,
                            stack == null ? ItemKeyAdapter::toStack : key -> stack.apply(index));
                }
                painted[0] = index;
                painted[1] = list.scrollPosition();
                if (index < total) paint.draw(index,w,h,over);
            }, mouse -> {
                int index = list.index(n);
                if (press != null && index < total && index == painted[0] && list.scrollPosition() == painted[1])
                    press.accept(index,mouse);
            });
            if (icon != null) {
                icon.background((ctx, x, y, w, h, theme) -> {
                    if (icon.hasContent()) tileBackground(colors, 0, 0, w, h, false, false);
                });
                row.child(icon.pos(stack == null ? 0 : CommanderBounds.ROW_PAD, (pitch - art) / 2));
            }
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
