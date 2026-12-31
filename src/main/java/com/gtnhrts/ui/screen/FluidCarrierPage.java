package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.recipe.FluidCarrierChoice;
import com.gtnhrts.production.recipe.FluidCarrierOrder;
import com.gtnhrts.ui.core.settings.SettingsId;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import net.minecraft.client.Minecraft;
import org.lwjgl.input.Mouse;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

final class FluidCarrierPage {
    private static final int PITCH = 36;
    private final Map<String, FluidCarrierCatalog.Model> catalog = new FluidCarrierCatalog().read();
    private FluidCarrierOrder order;
    private List<String> rows;
    private int active, from = -1, target = -1;
    private long nextScroll;
    private float[] shifts;

    FluidCarrierPage() { reload(); }

    private void reload() {
        var keys = catalog.values().stream().sorted(Comparator
                .comparingInt((FluidCarrierCatalog.Model m) -> FluidCarrierChoice.priority(m.icon())).reversed()
                .thenComparing(FluidCarrierCatalog.Model::key)).map(FluidCarrierCatalog.Model::key).toList();
        order = RtsConfig.fluidCarrierOrder.including(keys);
        rows = order.models().stream().filter(catalog::containsKey)
                .sorted(Comparator.comparing(id -> !order.enabled(id))).toList();
        active = (int) rows.stream().filter(order::enabled).count();
        from = target = -1;
        shifts = new float[rows.size()];
    }

    static void reset() {
        RtsConfig.preferredFluidContainer = "AUTO";
        RtsConfig.fluidCarrierOrder = new FluidCarrierOrder();
        RtsConfig.save();
    }

    private void save(CommanderSettings owner, FluidCarrierOrder next) {
        RtsConfig.fluidCarrierOrder = next;
        RtsConfig.preferredFluidContainer = "AUTO";
        RtsConfig.save();
        reload();
        owner.changed();
    }

    void build(CommanderSettings owner, CommanderWidgets k, Runnable back) {
        var head = k.header.inset(k.pad, 0);
        k.icon(head.left(28), Icon.BACK, zhEn("返回设置", "Back to settings"), back);
        k.title(head.after(34).before(110), SettingsRows.title(SettingsId.PREFERRED_FLUID_CONTAINER));
        k.paint(head.right(110), (w,h,o) -> right(active + " / " + rows.size() + zhEn(" 已启用", " enabled"),
                0, 0, w, h, 12, k.colors.accent));
        var foot = k.body.bottom(32);
        String reset = zhEn("恢复默认", "Reset");
        k.button(foot.right(108), reset, Icon.REFRESH, Style.TEXT, null, () ->
                owner.confirm(reset, zhEn("恢复推荐顺序并启用所有容器？", "Restore the default order and enable all containers?"),
                        reset, () -> { reset(); reload(); owner.changed(); }));
        k.paint(foot.before(112), (w,h,o) -> text(zhEn("左键拖动排序 · 右键禁用或恢复",
                "Drag to reorder · Right-click to disable or restore"), 4,0,w - 4,h,12,k.colors.muted));
        var area = k.body.above(37);
        if (rows.isEmpty()) {
            k.paint(area, (w,h,o) -> center(zhEn("没有找到可用的装液容器", "No compatible containers found"),
                    0,0,w,h,13,k.colors.muted));
            return;
        }
        var list = new VirtualRows(k.ui, "fluid_carrier_order", rows.size(), PITCH);
        list.pos(area.x(), area.y()).size(area.w(), area.h());
        int width = area.w() - VIRTUAL_GUTTER;
        for (int n = 0; n < Math.min(rows.size(), 1 + (area.h() + PITCH - 1) / PITCH); n++) {
            int cell = n;
            int[] painted = {-1};
            list.child(k.action(width, PITCH, (w,h,over) -> {
                int row = painted[0] = list.index(cell);
                if (row < rows.size()) drawRow(k, row, w, over);
            }, button -> {
                int row = list.index(cell);
                if (row >= rows.size() || painted[0] != row || from >= 0) return;
                if (button == 1) save(owner, order.toggle(rows.get(row)));
                else if (button == 0 && row < active) from = target = row;
            }));
        }
        k.root.child(list);
        // Read release even when the pointer has left the row or the original cell has scrolled away.
        k.content(area, (x,y,w,h,mx,my) -> {
            if (from < 0) return;
            int dy = my - y;
            boolean inside = mx >= x && mx < x + width && dy >= 0 && dy < h;
            boolean pressed = Mouse.isButtonDown(0);
            if (pressed && inside && (dy < 16 || dy > h - 16) && System.currentTimeMillis() >= nextScroll) {
                list.scrollBy(dy < 16 ? -12 : 12);
                nextScroll = System.currentTimeMillis() + 32;
            }
            target = inside ? Math.min(active - 1, (dy + list.scrollPosition()) / PITCH) : from;
            if (!pressed) {
                int origin = from;
                from = -1;
                if (origin != target) save(owner, order.move(rows.get(origin), rows.get(target)));
                return;
            }
            if (!inside) return;
            int top = y + Math.max(0, Math.min(h - PITCH, dy - PITCH / 2));
            rect(x, top, width, PITCH - 2, 6, k.colors.trmSurface() | 0xff000000);
            CommanderSkin.selected(k.colors, x, top, width, PITCH - 2, true, false);
            drawModel(k, catalog.get(rows.get(from)), target, x, top, width);
        });
    }

    private void drawRow(CommanderWidgets k, int row, int w, boolean over) {
        var p = k.colors;
        var model = catalog.get(rows.get(row));
        if (from == row) return;
        int direction = from < 0 ? 0 : shift(row, from, target);
        shifts[row] += (direction * PITCH - shifts[row]) * .45f;
        int y = Math.round(shifts[row]);
        if (row == active) rect(0,y,w,1,0,p.trmHairline());
        if (over && from < 0) {
            rect(0, y + 1, w, PITCH - 2, 5, CommanderSkin.hover(p));
            k.tooltip(model.name() + "\n" + model.key() + "\n" + (row < active
                    ? zhEn("拖动排序 · 右键禁用", "Drag to reorder · Right-click to disable")
                    : zhEn("右键恢复", "Right-click to restore")));
        }
        drawModel(k, model, row + direction, 0, y, w);
    }

    static int shift(int row, int from, int target) {
        if (row > from && row <= target) return -1;
        if (row < from && row >= target) return 1;
        return 0;
    }

    private void drawModel(CommanderWidgets k, FluidCarrierCatalog.Model model, int row, int x, int y, int w) {
        var p = k.colors;
        boolean on = row < active;
        if (on) for (int line = 0; line < 3; line++) rect(x + 7, y + 13 + line * 4, 10, 1, 0, p.muted);
        center(on ? String.valueOf(row + 1) : "–", x + 18, y, 29, PITCH, 12, on ? p.accent : p.muted);
        var mc = Minecraft.getMinecraft();
        LiquidWidgets.drawItemStack(mc, mc.fontRenderer, model.icon(), x + 49, y + 6, 24);
        int reserve = Math.min(138, w / 3);
        text(model.name(), x + 81, y, w - 90 - reserve, PITCH, 13, on ? p.ink : p.muted);
        String detail = on ? String.format(Locale.ROOT, "%,d L", model.capacity()) : zhEn("已禁用", "Disabled");
        right(detail, x + w - reserve, y, reserve - 9, PITCH, 12, p.muted);
    }
}
