package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.SearchItem;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.ui.commander.CommanderPage.PageFrame;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.List;
import org.lwjgl.input.Keyboard;

/** Registry search is the only live source on the Forge crafting desk. Never infer stock or recipes. */
final class RecipeTerminal {
    private static final List<String> KINDS = List.of("", "item", "fluid");
    private static final List<String> LABELS = List.of("rts.ui.recipe.search.all", "rts.ui.recipe.search.item",
            "rts.ui.recipe.search.fluid", "rts.ui.recipe.locked.patterns");
    private static final List<String> ICONS = List.of("CRAFTING", "ITEM", "STORAGE", "PATTERN");
    private static final int PITCH = 31;
    private Rect field, clear, submit, filters, grid;
    private int kind, first, selected = -1, capacity;
    private List<SearchItem> source = List.of(), rows = List.of();

    void reset() {
        field = null;
        kind = 0;
        source = rows = List.of();
        first = 0;
        selected = -1;
    }

    private void filter(List<SearchItem> items, int index) {
        source = items;
        kind = index;
        rows = kind == 0 ? items : items.stream().filter(i -> i.kind().equals(KINDS.get(kind))).toList();
        first = 0;
        selected = -1;
    }

    private static boolean hit(Rect r, UiInputEvent e) {
        return e.mouseX() >= r.x() && e.mouseX() < r.x() + r.w() && e.mouseY() >= r.y() && e.mouseY() < r.y() + r.h();
    }

    boolean handle(UiInputEvent e, RecipeSearchView view, RecipeViewState state, long now) {
        if (field == null) return false;
        if (source != view.items()) filter(view.items(), kind);
        if (e.kind() == UiInputKind.KEY_DOWN && !rows.isEmpty()
                && (e.keyCode() == Keyboard.KEY_UP || e.keyCode() == Keyboard.KEY_DOWN)) {
            selected = Math.max(0, Math.min(rows.size() - 1, selected + (e.keyCode() == Keyboard.KEY_UP ? -1 : 1)));
            first = Math.max(selected - capacity + 1, Math.min(selected, first));
            return true;
        }
        if (e.kind() == UiInputKind.WHEEL && hit(grid, e) && !rows.isEmpty()) {
            first = Math.max(0, Math.min(rows.size() - capacity, first - Integer.signum(e.wheel())));
            return true;
        }
        if (e.kind() != UiInputKind.MOUSE_DOWN || e.button() != 0) return false;
        if (hit(field, e)) {
            view.focus(now);
        } else if (hit(submit, e)) {
            view.focus(now);
            view.submitNow(now, state);
        } else if (hit(clear, e)) {
            view.resetForLeave();
            view.focus(now);
            view.applyDraft("", now, state);
            filter(List.of(), 0);
        } else if (hit(filters, e)) {
            for (int i = 0; i < KINDS.size(); i++) {
                if (hit(chip(filters, i), e)) {
                    filter(view.items(), i);
                    return true;
                }
            }
            return false;
        } else if (hit(grid, e)) {
            int index = (int) ((e.mouseY() - grid.y()) / PITCH);
            if (index >= capacity || first + index >= rows.size()) return false;
            selected = first + index;
        } else return false;
        return true;
    }

    private static Rect chip(Rect bar, int i) {
        double unit = (bar.w() + 4) / 5;
        return new Rect(bar.x() + i * unit, bar.y(), unit * (i == 3 ? 2 : 1) - 4, bar.h());
    }

    void render(Canvas2D canvas, PageFrame frame, RecipeSearchView view) {
        var b = frame.bounds();
        if (b.w() < 180 || b.h() < 150) { field = null; return; }
        var p = new Paint(canvas, frame);
        boolean split = b.w() >= 660;
        double w = split ? Math.floor(b.w() * 0.54) : b.w();
        double y = b.y(), x = b.x();
        field = new Rect(x, y, w - 126, 28);
        submit = new Rect(x + w - 122, y, 62, 28);
        clear = new Rect(x + w - 56, y, 56, 28);
        var input = view.input();
        String query = input.text() + input.model().preedit();
        p.box(field, input.focused(), false);
        canvas.drawIcon("SEARCH", new Rect(x + 8, y + 7, 14, 14), p.muted());
        p.label(new Rect(x + 28, y, field.w() - 34, 28), query.isEmpty() ? RecipeSearchInput.PLACEHOLDER_KEY : query,
                query.isEmpty() ? p.muted() : p.text(), TextAlign.LEFT);
        p.button(submit, "rts.ui.recipe.tab.search", true, null);
        p.button(clear, "rts.ui.recipe.search.clear", false, null);
        boolean stock = w >= 460;
        filters = new Rect(x, y + 33, w - (stock ? 135 : 0), 24);
        if (stock) p.button(new Rect(x + w - 131, y + 33, 131, 24), "rts.ui.recipe.locked.stock", false, null);
        for (int i = 0; i < LABELS.size(); i++) {
            var rect = chip(filters, i);
            p.button(rect, LABELS.get(i), kind == i, rect.w() >= 86 ? ICONS.get(i) : null);
        }
        double bottom = y + b.h();
        var list = new Rect(x, y + 63, w, b.h() - (split ? 63 : 91));
        p.box(list, false, true);
        grid = new Rect(x + 6, list.y() + 5, w - 12, list.h() - 27);
        if (source != view.items()) filter(view.items(), kind);
        capacity = Math.max(1, (int) (grid.h() / PITCH));
        first = Math.max(0, Math.min(first, rows.size() - capacity));
        int end = Math.min(rows.size(), first + capacity);
        for (int i = first; i < end; i++) {
            SearchItem item = rows.get(i);
            double top = grid.y() + (i - first) * PITCH;
            Rect row = new Rect(grid.x(), top, grid.w(), PITCH - 2);
            if (i == selected || i % 2 == 0) p.box(row, i == selected, false);
            canvas.drawIcon(icon(item), new Rect(row.x() + 7, top + 7, 15, 15), i == selected ? p.accent() : p.muted());
            p.label(new Rect(row.x() + 30, top, row.w() - 36, 15), name(item), p.text(), TextAlign.LEFT);
            p.label(new Rect(row.x() + 30, top + 14, row.w() - 36, 14), item.key(), p.muted(), TextAlign.LEFT);
        }
        String status = switch (view.status()) {
            case IDLE -> "rts.ui.recipe.search.idle";
            case EMPTY -> "rts.ui.recipe.empty.noMatch";
            case FAILED, UNAVAILABLE -> "rts.ui.recipe.search.unavailable";
            case BUILDING -> "rts.ui.recipe.search.building";
            case READY -> view.truncated() ? "rts.ui.recipe.search.truncated"
                    : rows.isEmpty() ? "rts.ui.recipe.search.filterEmpty" : "";
        };
        if (rows.isEmpty()) {
            if (grid.h() > 80) canvas.drawIcon("SEARCH", new Rect(x + w / 2 - 12, grid.y() + grid.h() / 2 - 29, 24, 24), p.muted());
            p.label(new Rect(grid.x(), grid.y() + (grid.h() > 80 ? 13 : 0), grid.w(), grid.h()), status, p.muted(), TextAlign.CENTER);
        } else {
            double foot = list.y() + list.h() - 21;
            p.label(new Rect(x + 10, foot, w - 117, 18), status, p.muted(), TextAlign.LEFT);
            p.label(new Rect(x + w - 104, foot, 94, 18), view.showingPreviousResults()
                    ? "rts.ui.recipe.search.previous" : (first + 1) + "–" + end + " / " + rows.size(), p.muted(), TextAlign.RIGHT);
        }
        if (split) {
            var detail = new Rect(x + w + 8, y, b.w() - w - 8, b.h());
            renderDetail(p, detail);
        } else {
            p.button(new Rect(x, bottom - 23, w / 3 - 3, 23), "rts.ui.recipe.locked.tree", false, null);
            p.button(new Rect(x + w / 3, bottom - 23, w / 3 - 3, 23), "rts.ui.recipe.locked.favorites", false, null);
            p.button(new Rect(x + 2 * w / 3, bottom - 23, w / 3, 23), "rts.ui.recipe.locked.start", false, null);
        }
    }

    private void renderDetail(Paint p, Rect b) {
        double w = b.w() / 2 - 2, right = b.x() + w + 4;
        p.button(new Rect(b.x(), b.y(), w, 28), "rts.ui.recipe.locked.tree", false, "TREE");
        p.button(new Rect(right, b.y(), w, 28), "rts.ui.recipe.locked.favorites", false, "PIN");
        var area = new Rect(b.x(), b.y() + 33, b.w(), b.h() - 66);
        p.box(area, false, true);
        double mid = area.y() + area.h() / 2;
        if (selected >= 0) {
            var item = rows.get(selected);
            p.label(new Rect(b.x() + 12, mid - 35, b.w() - 24, 24), name(item), p.accent(), TextAlign.LEFT);
            p.label(new Rect(b.x() + 12, mid - 8, 68, 18), "rts.ui.recipe.search.id", p.muted(), TextAlign.LEFT);
            p.label(new Rect(b.x() + 82, mid - 8, b.w() - 94, 18), item.key(), p.text(), TextAlign.LEFT);
            p.label(new Rect(b.x() + 12, mid + 12, 68, 18), "rts.ui.recipe.search.mod", p.muted(), TextAlign.LEFT);
            p.label(new Rect(b.x() + 82, mid + 12, b.w() - 94, 18), item.modId(), p.text(), TextAlign.LEFT);
        } else {
            p.canvas().drawIcon("TREE", new Rect(b.x() + b.w() / 2 - 15, mid - 31, 30, 30), p.muted());
            p.label(new Rect(b.x() + 8, mid + 5, b.w() - 16, 22), "rts.ui.recipe.search.detail", p.muted(), TextAlign.CENTER);
        }
        double foot = b.y() + b.h() - 28;
        p.button(new Rect(b.x(), foot, w, 28), "rts.ui.recipe.locked.save", false, "PATTERN");
        p.button(new Rect(right, foot, w, 28), "rts.ui.recipe.locked.start", false, "PLAY");
    }

    private static String name(SearchItem item) { return item.names().get(0).isBlank() ? item.key() : item.names().get(0); }
    private static String icon(SearchItem item) { return "fluid".equals(item.kind()) ? "STORAGE" : "ITEM"; }

    private record Paint(Canvas2D canvas, PageFrame frame) {
        int text() { return frame.theme().argb(ThemeKeys.TEXT); }
        int muted() { return frame.theme().argb(ThemeKeys.TEXT_MUTED); }
        int accent() { return frame.theme().argb(ThemeKeys.ACCENT); }
        void label(Rect rect, String label, int color, TextAlign align) {
            if (!label.isEmpty()) canvas.drawText(label, rect, TextStyle.of(frame.theme().metric(ThemeKeys.FONT_SCALE), color, false, align));
        }
        void box(Rect rect, boolean active, boolean panel) {
            int radius = panel ? 8 : 5;
            canvas.fillRoundRect(rect, frame.theme().argb(panel ? ThemeKeys.BG_PANEL : ThemeKeys.BG_PANEL_ALT), radius);
            canvas.strokeRoundRect(rect, active ? accent() : frame.theme().argb(ThemeKeys.BORDER), 1, radius);
        }
        void button(Rect rect, String label, boolean active, String icon) {
            box(rect, active, false);
            int color = active ? accent() : label.startsWith("rts.ui.recipe.locked.") ? muted() : text();
            int pad = icon == null ? 4 : 22;
            if (icon != null) canvas.drawIcon(icon, new Rect(rect.x() + 6, rect.y() + rect.h() / 2 - 6, 12, 12), color);
            label(new Rect(rect.x() + pad, rect.y(), rect.w() - pad - 4, rect.h()), label, color, TextAlign.CENTER);
        }
    }
}
