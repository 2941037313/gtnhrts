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

    private CommanderWidgets(CommanderWidgets parent, CommanderFrame frame) {
        ui = parent.ui;
        root = parent.root;
        window = parent.window;
        colors = parent.colors;
        pad = parent.pad;
        header = frame.header();
        body = frame.body();
        background();
    }

    CommanderWidgets inFrame(CommanderFrame frame) {
        return new CommanderWidgets(this, frame);
    }

    CommanderWidgets(ModularPanel panel, LiquidWidgets ui, ITheme theme, CommanderBounds window) {
        this.ui = ui;
        this.root = panel;
        this.window = window;
        this.colors = CommanderSkin.palette(theme);
        this.pad = window.pad();
        var local = window.local();
        this.header = local.top(window.headerHeight());
        this.body = window.body();
        background();
    }

    private void background() {
        root.disableThemeBackground(true).disableHoverBackground().background(
                (ctx, x, y, w, h, t) -> CommanderSkin.window(colors, 0, 0, w, h, header.h()));
    }

    static void rect(int x, int y, int w, int h, int radius, int color) {
        if (w <= 0 || h <= 0) return;
        var pal = CommanderSkin.palette();
        if (radius > 0 && pal.isChamfer()) {
            int cut = Math.min(radius, radius >= 5 ? CommanderSkin.CARD_CUT : radius >= 3 ? CommanderSkin.BUTTON_CUT : CommanderSkin.SLOT_CUT);
            LiquidGlassRenderer.chamferFill(x, y, w, h, cut, LiquidGlassRenderer.CORNERS_DIAG, color);
        } else {
            LiquidGlassRenderer.drawRoundedRect(x, y, w, h, radius, color);
        }
    }

    static void chamferFill(double x, double y, double w, double h, double cut, int corners, int argb) {
        LiquidGlassRenderer.chamferFill(x, y, w, h, cut, corners, argb);
    }

    static void chamferFrame(double x, double y, double w, double h, double cut, int corners,
                             int outer, int bevelHi, int bevelLo, boolean raised) {
        LiquidGlassRenderer.chamferFrame(x, y, w, h, cut, corners, outer, bevelHi, bevelLo, raised);
    }

    static void cornerBrackets(double x, double y, double w, double h, double arm, double thickness, double cut, int argb) {
        LiquidGlassRenderer.cornerBrackets(x, y, w, h, arm, thickness, cut, argb);
    }

    static void hazardStrip(RtsTheme.Palette p, double x, double y, double w, double h) {
        CommanderSkin.hazardStrip(p, x, y, w, h);
    }

    static void led(RtsTheme.Palette p, double x, double y, double size, LiquidGlassRenderer.LedState state) {
        CommanderSkin.led(p, x, y, size, state);
    }

    static void divider(RtsTheme.Palette p, double x, double y, double length, boolean horizontal) {
        CommanderSkin.divider(p, x, y, length, horizontal);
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

    static void inventorySlot(RtsTheme.Palette p, int x, int y, int w, int h, boolean over, boolean selected) {
        CommanderSkin.inventorySlot(p, x, y, w, h, over, selected, false);
    }

    static void backpackSlot(RtsTheme.Palette p, int x, int y, int w, int h, boolean over, boolean selected, boolean dropTarget) {
        CommanderSkin.backpackSlot(p, x, y, w, h, over, selected, dropTarget);
    }

    static void tileBackground(RtsTheme.Palette p, int x, int y, int w, int h, boolean over, boolean selected) {
        CommanderSkin.tile(p, x, y, w, h, over, selected);
    }

    void surface(CommanderBounds bounds) {
        paint(bounds, (w, h, hover) -> CommanderSkin.surface(colors, 0, 0, w, h, false));
        section(bounds);
    }

    void dialog(boolean danger) {
        root.background((ctx, x, y, w, h, t) -> CommanderSkin.dialog(colors, 0, 0, w, h, header.h(), danger));
    }

    /** Use spare space only. An empty illustration never displaces text or actions. */
    void illustration(CommanderBounds space, com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon icon) {
        var badge = com.gtnhrts.ui.glass.RtsBadges.fromPixelIcon(icon);
        if (badge != null) {
            illustration(space, badge);
            return;
        }
        int height = Math.min(64, Math.min(space.h(), space.w() * 2 / 3));
        if (height < 36) return;
        paint(space.bottom(height), (w, h, over) -> com.gtnhrts.ui.glass.RtsPixelIcons.draw(
                icon, w / 2d, h / 2d, h * 1.5, h, 0xE6FFFFFF));
    }

    void illustration(CommanderBounds space, com.gtnhrts.ui.glass.RtsBadges.Badge badge) {
        if (badge == null) return;
        int height = Math.min(64, Math.min(space.h(), space.w() * 2 / 3));
        if (height < 32) return;
        paint(space.bottom(height), (w, h, over) -> com.gtnhrts.ui.glass.RtsBadges.drawFit(
                badge, w / 2d, h / 2d, w, h, 0xE6FFFFFF, colors.muted));
    }

    void title(CommanderBounds b, String value, RtsIcons.Icon icon) {
        paint(b, (w, h, hovered) -> {
            RtsIcons.draw(icon, 9, h / 2d, 16, colors.accent);
            strong(value, 22, 0, w - 22, h, 13, colors.ink);
        });
    }

    void title(CommanderBounds b, String value) {
        paint(b, (w, h, hovered) -> strong(value, 0, 0, w, h, 15, colors.ink));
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
        mouseButton(b, title, icon, style, tip, click == null ? null : mouse -> { if (mouse == 0) click.run(); });
    }

    void mouseButton(CommanderBounds b, String title, RtsIcons.Icon icon, Style style, String tip, IntConsumer click) {
        hit(b, (w, h, hovered) -> {
            boolean active = click != null;
            boolean raised = style == Style.PRIMARY || style == Style.OUTLINE;
            int ink = style == Style.PRIMARY ? CommanderSkin.primaryInk(colors, active)
                    : raised ? CommanderSkin.buttonInk(active)
                    : !active ? RtsTheme.withAlpha(colors.muted, .58f)
                    : style == Style.DANGER ? colors.trmDanger() : colors.ink;
            if (style == Style.PRIMARY) CommanderSkin.primary(colors, 0, 0, w, h, hovered, active, false);
            else if (style == Style.OUTLINE) CommanderSkin.outline(colors, 0, 0, w, h, hovered, active, false);
            else if (style == Style.DANGER) CommanderSkin.danger(colors, 0, 0, w, h, hovered, active);
            else CommanderSkin.textButton(colors, 0, 0, w, h, hovered, active);
            boolean hidden = caption(title, icon, w, h, 13, ink,
                    active && style == Style.TEXT ? colors.trmAccentText() : ink);
            if (hovered && (tip != null || hidden)) tooltip(tip == null ? title : tip);
        }, click);
    }

    /** Center icon and label together. Use just the symbol if there isn't room for the name. */
    private static boolean caption(String name, RtsIcons.Icon icon, int w, int h, int font, int ink, int accent) {
        if (icon == null) {
            boolean shrink = RtsTrueTypeFont.bold(font).width(name) > w - 6;
            center(name, 3, 0, w - 6, h, shrink ? 11 : font, ink);
            return shrink && RtsTrueTypeFont.bold(11).width(name) > w - 6;
        }
        boolean named = name != null && !name.isBlank();
        int textWidth = named ? (int) Math.ceil(RtsTrueTypeFont.bold(font).width(name)) : 0;
        int gap = 5;
        int size = Math.max(12, Math.min(Math.min(18, h - 10), w - textWidth - gap - 6));
        if (!named || textWidth + gap + size + 6 > w) {
            if (named && (font > 11 && RtsTrueTypeFont.bold(11).width(name) + 6 <= w)) {
                center(name,3,0,w - 6,h,11,ink);
                return false;
            }
            RtsIcons.drawDual(icon, w / 2d, h / 2d, Math.min(18, Math.min(w, h) - 7), ink, accent);
            return named;
        }
        int x = (w - size - gap - textWidth) / 2;
        RtsIcons.drawDual(icon, x + size / 2d, h / 2d, size, ink, accent);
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

    /** Reserve a readable name for the current destination before collapsing the other labels. */
    void tabs(CommanderBounds b, String[] labels, RtsIcons.Icon[] icons, int selected, IntConsumer onSelect) {
        if (labels.length == 0 || b.w() <= 0) return;
        int width = b.w() / labels.length;
        var font = RtsTrueTypeFont.bold(13);
        int[] minimum = new int[labels.length];
        int total = 0, widest = 0;
        for (int i = 0; i < labels.length; i++) {
            int required = (int)Math.ceil(font.width(labels[i])) + (icons == null ? 6 : 26);
            minimum[i] = required;
            total += required;
            widest = Math.max(widest, required);
        }
        // A longer label can use the spare width of its neighbors.
        boolean distribute = total <= b.w() && widest > width;
        boolean compact = icons != null && total > b.w();
        int current = compact && selected >= 0 && selected < labels.length
                ? Math.max(width, Math.min(b.w() - Math.min(24, width) * (labels.length - 1),
                        minimum[selected])) : width;
        int other = labels.length < 2 ? 0 : (b.w() - current) / (labels.length - 1);
        Flow row = Flow.row().pos(b.x(), b.y()).size(b.w(), b.h()).childPadding(0);
        int left = b.w();
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            boolean active = selected == index;
            int cell = i + 1 == labels.length ? left
                    : distribute ? minimum[i] + (b.w() - total) / labels.length
                    : active ? current : other;
            left -= cell;
            row.child(action(cell, b.h(), (w, h, hovered) -> {
                CommanderSkin.tab(colors, 1, 1, w - 2, h - 2, hovered, active);
                int ink = active ? colors.trmAccentText() : (hovered ? colors.ink : colors.muted);
                boolean iconOnly = compact && !active;
                var icon = icons == null || active && font.width(labels[index]) + 24 > w ? null : icons[index];
                boolean hidden = caption(iconOnly ? "" : labels[index], icon, w, h, 13, ink,
                        active ? colors.ink : colors.trmAccentText());
                if (hovered && (iconOnly || hidden)) tooltip(labels[index]);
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
        void scrollBy(int delta) {
            getScrollData().scrollTo(getScrollArea(), Math.max(0, scrollPosition() + delta));
        }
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
    static final int VIRTUAL_GUTTER = 9;

    void virtualList(String id, CommanderBounds bounds, int total, int pitch, java.util.function.IntFunction<ItemKey> material,
                     RowPainter paint,
                     java.util.function.BiConsumer<Integer, Integer> press) {
        virtualList(id, bounds, total, pitch, pitch - 7, material, null, paint, press);
    }

    void virtualList(String id, CommanderBounds bounds, int total, int pitch, int art,
                     java.util.function.IntFunction<ItemKey> material, java.util.function.IntFunction<ItemStack> stack,
                     RowPainter paint, java.util.function.BiConsumer<Integer, Integer> press) {
        virtualList(id, bounds, total, pitch, art, stack == null ? 0 : CommanderBounds.ROW_PAD,
                material, stack, paint, press);
    }

    void virtualList(String id, CommanderBounds bounds, int total, int pitch, int art, int iconX,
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
            var row = action(bounds.w() - VIRTUAL_GUTTER, pitch, (w,h,over) -> {
                int index = list.index(n);
                if (icon != null && painted[0] != index) {
                    if (material == null) icon.showDevice(index < total ? stack.apply(index) : null);
                    else icon.show(index < total ? material.apply(index) : null,
                            stack == null ? ItemKeyAdapter::toStack : key -> stack.apply(index));
                }
                painted[0] = index;
                painted[1] = list.scrollPosition();
                if (over && index < total && icon != null) icon.hover(ui);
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
                row.child(icon.pos(iconX, (pitch - art) / 2));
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
