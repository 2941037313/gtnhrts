package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.screen.LiquidWidgets.HitZone;
import com.gtnhrts.ui.screen.LiquidWidgets.MenuOption;
import net.minecraft.item.ItemStack;

import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Indexed recipes are already partitioned by station availability. Only visible tiles resolve machine art. */
final class RecipeChoiceGrid {
    private static final int HEADER = 23;
    private final List<MenuOption> options;
    private final Map<RecipeMenuRow, ItemStack> machines = new IdentityHashMap<>();
    private final int matched;
    private final int maxInputs;
    private int inspected;
    private int page;
    private Layout layout;

    record Layout(int width, int columns, int pitch, int rowPitch, int availableHeight, int missingHeight, int rows, int detail) {
        int height() { return availableHeight + missingHeight; }
    }

    record Hint(String title, String details) {}

    // 同一可用性下，先少用料再快完工。完全相同时保留原顺序，选择和回调跟着原做法走。
    static List<MenuOption> ordered(List<MenuOption> options) {
        return options.stream().sorted(Comparator
                .comparing((MenuOption o) -> o.recipe.equipment() == RecipeMenuRow.Equipment.MISSING)
                .thenComparing(o -> o.recipe.bill() == null ? RecipeStock.Supply.NONE : o.recipe.bill().supply())
                .thenComparingLong(o -> o.recipe.bill() == null ? Long.MAX_VALUE : o.recipe.bill().consumption())
                .thenComparingLong(o -> o.recipe.ticks()))
                .toList();
    }

    RecipeChoiceGrid(List<MenuOption> options) {
        this.options = options;
        int supported = 0, inputs = 0;
        for (int i = 0; i < options.size(); i++) {
            var option = options.get(i);
            if (option.selected) inspected = i;
            if (option.recipe.equipment() != RecipeMenuRow.Equipment.MISSING) supported++;
            inputs = Math.max(inputs, option.recipe.inputs().size());
        }
        matched = supported;
        maxInputs = inputs;
    }

    static Layout fit(int width, int height, int pitch, int slot, int matched, int missing, int maxInputs) {
        int columns = Math.max(1, width / pitch);
        int rowPitch = pitch + RecipeMenuRow.QUANTITY_HEIGHT + RecipeMenuRow.TIME_HEIGHT;
        int inputPitch = RecipeMenuRow.detailPitch(slot);
        int available = groupHeight(matched, columns, rowPitch);
        int absent = groupHeight(missing, columns, rowPitch);
        int itemsPerRow = RecipeMenuRow.columns(width, slot);
        int desired = Math.max(1, (maxInputs + itemsPerRow - 1) / itemsPerRow);
        // Footprint is stable while hovering. Leave space for at least one visible machine.
        int rows = Math.min(Math.min(3, desired), Math.max(0, (height - rowPitch - HEADER - 26) / inputPitch));
        int detail = rows > 0 ? 26 + rows * inputPitch : 0;
        return new Layout(width, columns, pitch, rowPitch, available, absent, rows, detail);
    }

    private static int groupHeight(int count, int columns, int pitch) {
        return count == 0 ? 0 : HEADER + (1 + (count - 1) / columns) * pitch;
    }

    Layout measure(int width, int height) {
        var density = UiDensity.current();
        layout = fit(width, height, density.station + 8, density.slot, matched, options.size() - matched, maxInputs);
        return layout;
    }

    int detailHeight() { return layout.detail; }

    private ItemStack machine(RecipeMenuRow row) {
        if (!machines.containsKey(row)) machines.put(row, RecipeStations.icon(row.recipe(), row.matched()));
        return machines.get(row);
    }

    Hint tiles(int x, int y, int height, int scroll, int mx, int my, Function<ItemKey, ItemStack> icons,
               List<HitZone> hits) {
        int matchedHover = drawGroup(false, 0, matched, x, y - scroll, y, height, mx, my, icons, hits);
        int missingHover = drawGroup(true, matched, options.size(), x, y - scroll + layout.availableHeight,
                y, height, mx, my, icons, hits);
        int hover = Math.max(matchedHover, missingHover);
        if (hover < 0) return null;
        if (inspected != hover) {
            inspected = hover;
            page = 0;
        }
        var row = options.get(inspected).recipe;
        return hint(row);
    }

    static Hint hint(RecipeMenuRow row) {
        return new Hint(row.details(), row.inputSummary());
    }

    private int drawGroup(boolean missing, int start, int limit, int x, int y, int top, int height, int mx, int my,
                          Function<ItemKey, ItemStack> icons, List<HitZone> hits) {
        if (limit == start) return -1;
        var p = CommanderSkin.palette();
        int bottom = top + height;
        if (y + HEADER > top && y < bottom) {
            int color = missing ? p.trmWarn() : p.trmOk();
            RtsIcons.draw(missing ? RtsIcons.Icon.WARNING : RtsIcons.Icon.CHECK, x + 10, y + 11, 13, color);
            var title = missing ? zhEn("缺少设备", "Missing machine") : zhEn("设备匹配", "Equipment available");
            var font = RtsTrueTypeFont.bold(11);
            String hint = zhEn("现有 / 需要 · 预计耗时", "Have / Need · Est. time");
            int legend = layout.width > 200 ? (int) Math.ceil(font.width(hint)) + 6 : 0;
            double labelY = y + (HEADER - font.height()) / 2;
            font.draw(font.trim(title + " · " + (limit - start), layout.width - 23 - legend), x + 22, labelY, color);
            if (legend > 0) font.draw(hint, x + layout.width - legend, labelY, p.muted);
        }
        int pitch = layout.pitch, side = pitch - 4;
        int originY = y + HEADER;
        int first = Math.max(0, (top - originY) / layout.rowPitch);
        int last = Math.max(0, (bottom - originY + layout.rowPitch - 1) / layout.rowPitch);
        int hover = -1;
        for (int i = start + first * layout.columns; i < Math.min(limit, start + last * layout.columns); i++) {
            int tx = x + (i - start) % layout.columns * pitch + 2;
            int ty = originY + (i - start) / layout.columns * layout.rowPitch + 2;
            int clipTop = Math.max(ty, top), clipBottom = Math.min(ty + layout.rowPitch - 4, bottom);
            if (clipTop >= clipBottom) continue;
            var option = options.get(i);
            boolean over = mx >= tx && mx < tx + side && my >= clipTop && my < clipBottom;
            if (over) hover = i;
            option.recipe.drawMachine(tx, ty, side, machine(option.recipe), over, option.selected, icons);
            if (hits != null) hits.add(new HitZone(tx, clipTop, side, clipBottom - clipTop, option.onSelect, null));
        }
        return hover;
    }

    Hint details(int x, int y, int mx, int my, Function<ItemKey, ItemStack> icons, List<HitZone> hits) {
        if (layout.detail == 0) return null;
        var p = CommanderSkin.palette();
        var row = options.get(inspected).recipe;
        int perPage = RecipeMenuRow.columns(layout.width, UiDensity.current().slot) * layout.rows;
        int pages = Math.max(1, (row.inputs().size() + perPage - 1) / perPage);
        page = Math.min(page, pages - 1);
        String title = row.station();
        CommanderWidgets.rect(x, y, layout.width, 1, 0, p.trmHairline());
        int titleWidth = layout.width - (pages > 1 ? 70 : 4);
        var font = RtsTrueTypeFont.bold(11.5f);
        String time = zhEn("预计 ", "Est. ") + row.duration();
        int timeWidth = (int) Math.ceil(font.width(time));
        double labelY = y + (24 - font.height()) / 2;
        font.draw(font.trim(title, Math.max(0, titleWidth - timeWidth - 10)), x + 2, labelY, p.ink);
        font.draw(time, x + titleWidth - timeWidth, labelY, p.accent);
        if (pages > 1) {
            int left = x + layout.width - 66;
            RtsTrueTypeFont.regular(11).drawCentered((page + 1) + "/" + pages, left + 33, y + 5, p.muted);
            for (int delta : new int[]{-1, 1}) {
                int start = delta < 0 ? left : left + 46;
                RtsIcons.draw(delta < 0 ? RtsIcons.Icon.CHEVRON_LEFT : RtsIcons.Icon.CHEVRON_RIGHT,
                        start + 10, y + 12, 14, p.accent);
                if (hits != null) hits.add(new HitZone(start, y, 20, 24,
                        () -> page = Math.floorMod(page + delta, pages), null));
            }
        }
        String cell = row.draw(x, y + 24, layout.width, layout.rows, page, mx, my, icons);
        if (cell != null) return new Hint(cell, row.details());
        if (mx >= x && mx < x + titleWidth && my >= y && my < y + 24) return hint(row);
        return null;
    }
}
