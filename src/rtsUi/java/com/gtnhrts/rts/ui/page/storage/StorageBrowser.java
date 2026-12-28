package com.gtnhrts.rts.ui.page.storage;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.commander.CommanderPage.PageFrame;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.ArrayList;
import java.util.List;

/** Work-area device browser backed solely by the observed catalog. No stock checks or mutations. */
final class StorageBrowser {
    private static final List<String> TABS = List.of("rts.ui.storage.locked.machines", "rts.ui.storage.tab.catalog",
            "rts.ui.storage.locked.lines", "rts.ui.storage.locked.status");
    private static final List<String> ICONS = List.of("CUBE_3D", "STORAGE", "LINES", "TASK");
    private static final List<String> TOOLS = List.of("rts.ui.storage.locked.settings", "rts.ui.storage.locked.blacklist",
            "rts.ui.storage.locked.select");
    private record Tile(Rect rect, String key) { }
    private final StoragePage page;
    private final List<Tile> tiles = new ArrayList<>();
    private Rect field, clear, close, catalog;

    StorageBrowser(StoragePage page) { this.page = page; }

    void reset() {
        tiles.clear();
        field = clear = close = catalog = null;
    }

    private static boolean hit(Rect r, int x, int y) {
        return r != null && x >= r.x() && x < r.x() + r.w() && y >= r.y() && y < r.y() + r.h();
    }

    boolean click(int x, int y) {
        StorageViewState state = page.state();
        if (hit(field, x, y)) return page.input().focusFilter();
        if (hit(clear, x, y)) {
            page.input().blur();
            state.setDraft(StorageViewState.DRAFT_FILTER, "", state.lastTick());
            for (String key : List.of(StorageViewState.FILTER_QUERY, StorageViewState.FILTER_SOURCE,
                    StorageViewState.FILTER_AVAILABILITY, StorageViewState.FILTER_CONFIDENCE))
                state.setFilter(key, "", state.lastTick());
            return true;
        }
        if (hit(close, x, y) || hit(catalog, x, y)) {
            page.input().blur();
            page.popLayer();
            return true;
        }
        for (Tile tile : tiles) {
            if (!hit(tile.rect(), x, y)) continue;
            page.input().blur();
            if (page.catalogView().visible(state).stream().noneMatch(row -> row.key().equals(tile.key()))) return false;
            state.select(StorageViewState.SELECT_CATALOG, tile.key(), state.lastTick());
            state.setScrollAnchor(tile.key());
            return page.activateCurrentSelection();
        }
        return false;
    }

    void render(Canvas2D canvas, PageFrame frame) {
        reset();
        Rect b = frame.bounds();
        if (b.w() < 260 || b.h() < 155) return;
        var p = new Paint(canvas, frame);
        boolean tools = b.w() >= 864;
        double tabWidth = tools ? 478 : Math.min(b.w(), 534);
        for (int i = 0; i < TABS.size(); i++) {
            Rect tab = cell(new Rect(b.x(), b.y(), tabWidth, 27), i, 4);
            if (i == 1) catalog = tab;
            p.button(tab, TABS.get(i), tab.w() > 108 ? ICONS.get(i) : null, i == 1);
        }
        if (tools) tools(p, new Rect(b.x() + b.w() - 372, b.y(), 372, 27));
        var state = page.state();
        var rows = page.catalogView().visible(state);
        var selected = state.detailOpen() ? page.catalogView().find(state.selectedCatalogKey()) : null;
        boolean split = b.w() >= 660;
        double top = b.y() + 33, height = b.h() - 33;
        double width = selected == null || !split ? b.w() : Math.floor(b.w() * 0.57);
        if (selected == null || split) list(p, new Rect(b.x(), top, width, height), rows, tools);
        if (selected != null) {
            double offset = split ? width + 8 : 0;
            detail(p, new Rect(b.x() + offset, top, b.w() - offset, height), selected, split);
        }
    }

    private static Rect cell(Rect bar, int i, int n) {
        double pitch = (bar.w() + 4) / n;
        return new Rect(bar.x() + pitch * i, bar.y(), pitch - 4, bar.h());
    }

    private static void tools(Paint p, Rect bar) {
        for (int i = 0; i < TOOLS.size(); i++) p.button(cell(bar, i, TOOLS.size()), TOOLS.get(i), null, false);
    }

    private void list(Paint p, Rect b, List<StorageCatalogView.Entry> rows, boolean toolsAbove) {
        p.box(b, true, false);
        var state = page.state();
        double x = b.x() + 8, y = b.y() + 7, w = b.w() - 16;
        boolean summary = b.h() >= 218;
        if (summary) {
            p.canvas().drawIcon("STORAGE", new Rect(x + 4, y + 3, 22, 22), p.muted());
            p.label(new Rect(x + 34, y, w - 154, 28), "rts.ui.storage.catalog.select", p.text(), TextAlign.LEFT);
            p.label(new Rect(x + w - 116, y, 116, 28), "rts.ui.storage.catalog.detail", p.muted(), TextAlign.RIGHT);
            y += 33;
        }
        field = new Rect(x, y, w - 96, 25);
        clear = new Rect(x + w - 92, y, 92, 25);
        boolean focus = page.input().focused();
        String query = focus ? page.input().draftText() + page.input().preedit() : state.filter(StorageViewState.FILTER_QUERY);
        p.box(field, false, focus);
        p.canvas().drawIcon("SEARCH", new Rect(x + 7, y + 6, 13, 13), p.muted());
        p.label(new Rect(x + 26, y, field.w() - 32, 25), query.isEmpty() ? "rts.ui.storage.catalog.search" : query,
                query.isEmpty() ? p.muted() : p.text(), TextAlign.LEFT);
        p.button(clear, "rts.ui.storage.catalog.clear", null, false);
        double foot = b.y() + b.h() - 31;
        if (!toolsAbove) tools(p, new Rect(x, foot, w, 24));
        else p.button(new Rect(x + w - 148, foot, 148, 24), "rts.ui.storage.locked.scan", "SCAN_STORAGE", false);
        double caption = toolsAbove ? foot : foot - 20;
        double captionWidth = toolsAbove ? w - 156 : w;
        p.label(new Rect(x, caption, captionWidth - 95, 20), "rts.ui.storage.catalog.readOnly", p.muted(), TextAlign.LEFT);
        y += 31;
        double height = caption - y - 4;
        if (rows.isEmpty()) {
            String key = page.catalogView().placeholderKey();
            if (height > 90) p.canvas().drawIcon("STORAGE", new Rect(x + w / 2 - 13, y + height / 2 - 30, 26, 26), p.muted());
            p.label(new Rect(x, y + (height > 90 ? 14 : 0), w, height), key.isBlank() ? "rts.ui.storage.catalog.noMatch" : key,
                    p.muted(), TextAlign.CENTER);
            return;
        }
        int columns = Math.max(1, (int) (w / 172));
        int capacity = Math.max(1, (int) (height / 48)) * columns;
        int current = 0;
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).key().equals(state.selectedCatalogKey())) current = i;
        int first = current / capacity * capacity;
        int end = Math.min(rows.size(), first + capacity);
        p.label(new Rect(x + captionWidth - 94, caption, 94, 20), (first + 1) + "–" + end + " / " + rows.size(),
                p.muted(), TextAlign.RIGHT);
        for (int i = first; i < end; i++) {
            var row = rows.get(i);
            var tile = cell(new Rect(x, y + (i - first) / columns * 48, w, Math.min(44, height)), (i - first) % columns, columns);
            tiles.add(new Tile(tile, row.key()));
            boolean selected = state.selectedCatalogKey().equals(row.key());
            p.box(tile, false, selected);
            p.canvas().drawIcon("STORAGE", new Rect(tile.x() + 7, tile.y() + (tile.h() - 16) / 2, 16, 16),
                    selected ? p.accent() : p.muted());
            p.label(new Rect(tile.x() + 30, tile.y(), tile.w() - 35, tile.h() / 2), row.key(), p.text(), TextAlign.LEFT);
            p.label(new Rect(tile.x() + 30, tile.y() + tile.h() / 2, tile.w() - 35, tile.h() / 2),
                    availability(row), p.muted(), TextAlign.LEFT);
        }
    }

    private static String availability(StorageCatalogView.Entry entry) {
        String status = StorageCatalogView.availabilityKey(entry);
        return status.isEmpty() ? "rts.ui.storage.catalog.available" : status;
    }

    private void detail(Paint p, Rect b, StorageCatalogView.Entry entry, boolean split) {
        p.box(b, true, false);
        close = new Rect(b.x() + 8, b.y() + 7, 72, 24);
        p.button(close, split ? "rts.ui.storage.catalog.hide" : "rts.ui.storage.catalog.back", "CHEVRON_LEFT", false);
        p.label(new Rect(b.x() + 88, b.y() + 7, b.w() - 96, 24), entry.key(), p.accent(), TextAlign.LEFT);
        double step = Math.min(25, (b.h() - 42) / 5);
        double y = b.y() + 35;
        p.label(new Rect(b.x() + 12, y, b.w() - 24, step), availability(entry), p.text(), TextAlign.LEFT);
        var keys = List.of("rts.ui.storage.catalog.source", "rts.ui.storage.catalog.scope", "rts.ui.storage.catalog.confidence");
        var values = List.of(entry.source(), entry.scope(), entry.confidence());
        for (int i = 0; i < keys.size(); i++) {
            y += step;
            p.label(new Rect(b.x() + 12, y, 78, step), keys.get(i), p.muted(), TextAlign.LEFT);
            p.label(new Rect(b.x() + 94, y, b.w() - 106, step), values.get(i), p.text(), TextAlign.LEFT);
        }
        if (entry.readOnly()) p.label(new Rect(b.x() + 12, y + step, b.w() - 24, step),
                "rts.ui.storage.catalog.readOnlyEntry", p.muted(), TextAlign.LEFT);
    }

    private record Paint(Canvas2D canvas, PageFrame frame) {
        int text() { return frame.theme().argb(ThemeKeys.TEXT); }
        int muted() { return frame.theme().argb(ThemeKeys.TEXT_MUTED); }
        int accent() { return frame.theme().argb(ThemeKeys.ACCENT); }
        void label(Rect rect, String label, int color, TextAlign align) {
            canvas.drawText(label, rect, TextStyle.of(frame.theme().metric(ThemeKeys.FONT_SCALE), color, false, align));
        }
        void box(Rect rect, boolean panel, boolean active) {
            int radius = panel ? 8 : 5;
            canvas.fillRoundRect(rect, frame.theme().argb(panel ? ThemeKeys.BG_PANEL : ThemeKeys.BG_PANEL_ALT), radius);
            canvas.strokeRoundRect(rect, active ? accent() : frame.theme().argb(ThemeKeys.BORDER), 1, radius);
        }
        void button(Rect rect, String label, String icon, boolean active) {
            box(rect, false, active);
            int color = active ? accent() : label.startsWith("rts.ui.storage.locked.") ? muted() : text();
            int pad = icon == null ? 3 : 21;
            if (icon != null) canvas.drawIcon(icon, new Rect(rect.x() + 6, rect.y() + rect.h() / 2 - 6, 12, 12), color);
            label(new Rect(rect.x() + pad, rect.y(), rect.w() - pad - 3, rect.h()), label, color, TextAlign.CENTER);
        }
    }
}
