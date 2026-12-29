package com.gtnhrts.rts.ui.page.recipe;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.SearchItem;
import com.gtnhrts.rts.api.ui.SessionView;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.ui.commander.CommanderPage.PageFrame;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.input.Keyboard;

/** Shared search, selection and read-only details across the three Commander entries. */
final class RecipeTerminal {
    static final PageId PATTERNS = new PageId("rts.recipe.patterns"), TREE = new PageId("rts.recipe.tree");
    private static final List<String> KINDS = List.of("", "item", "fluid");
    private static final List<String> LABELS = List.of("rts.ui.recipe.search.all", "rts.ui.recipe.search.item",
            "rts.ui.recipe.search.fluid");
    private static final List<String> ICONS = List.of("CRAFTING", "ITEM", "STORAGE");
    private static final int PITCH = 31;
    private Rect field, clear, submit, filters, grid;
    private int kind, first, selected = -1, capacity;
    private List<SearchItem> source = List.of(), rows = List.of();
    private final RecipeBrowser browser;
    private SessionView session;
    private PageId entry;
    private boolean tree, compact, detailOpen, checking;
    private RecipeBrowser.Matches matches;
    private List<RecipeBrowser.Line> lines = List.of();
    private Rect patterns, treeButton, back, prev, next, preview, body;
    private Rect quantityField, qtyMinus, qtyPlus, orderButton;
    private int variant, scroll, visible;

    RecipeTerminal(RecipeBrowser browser) { this(browser, null); }

    RecipeTerminal(RecipeBrowser browser, RecipeOrderFlow flow) {
        this.browser = browser;
        this.flow = flow;
    }

    private final RecipeOrderFlow flow;

    void session(SessionView next) {
        if (session != null && (session.sessionGeneration() != next.sessionGeneration()
                || !session.worldKey().equals(next.worldKey()) || session.dimension() != next.dimension()
                || !session.playerId().equals(next.playerId()) || session.inWorld() != next.inWorld())) reset();
        session = next;
    }

    void open(PageId page) {
        if (page.equals(entry)) return;
        entry = page;
        show(TREE.equals(page));
        detailOpen = selected >= 0 && !page.equals(RecipePage.PAGE);
    }

    private void show(boolean asTree) {
        tree = asTree;
        checking = false;
        scroll = 0;
        lines = List.of();
        var pattern = current();
        if (pattern == null) { syncFlowRecipe(); return; }
        try {
            lines = tree ? browser.tree(pattern) : ingredients(pattern);
        } catch (RuntimeException | LinkageError failure) {
            lines = List.of(new RecipeBrowser.Line(0, "rts.ui.recipe.pattern.unavailable"));
        }
        syncFlowRecipe();
    }

    private void syncFlowRecipe() {
        if (flow == null) return;
        RecipeBrowser.Pattern pattern = current();
        flow.selectRecipe(pattern == null ? "" : pattern.recipe().id().canonical());
    }

    private static List<RecipeBrowser.Line> ingredients(RecipeBrowser.Pattern pattern) {
        var result = new ArrayList<RecipeBrowser.Line>();
        int i = 0;
        for (var input : pattern.recipe().inputs()) {
            int slot = pattern.slots().indexOf(i++);
            String position = slot < 0 ? "#" + i : "[" + (1 + slot / pattern.width()) + "," + (1 + slot % pattern.width()) + "]";
            int alt = 0;
            for (var item : input.anyOfItems()) {
                result.add(new RecipeBrowser.Line(0, (alt++ == 0 ? position : "    / ") + " " + RecipeBrowser.itemLabel(item) + " ×" + input.count()));
            }
        }
        if (pattern.recipe().fuel() != null) result.add(new RecipeBrowser.Line(0, "rts.ui.recipe.pattern.fuel "
                + RecipeBrowser.itemLabel(pattern.recipe().fuel().anyOfItems().get(0))));
        return List.copyOf(result);
    }

    private RecipeBrowser.Pattern current() {
        return matches == null || matches.patterns().isEmpty() ? null : matches.patterns().get(variant);
    }

    private void choose(int index) {
        selected = index;
        variant = 0;
        matches = null;
        detailOpen = index >= 0;
        if (index >= 0 && browser != null && "item".equals(rows.get(index).kind())) load();
        else show(tree);
    }

    private void load() {
        try { matches = browser.lookup(rows.get(selected).key()); }
        catch (RuntimeException | LinkageError unavailable) { matches = null; }
        show(tree);
        syncFlowRecipe();
    }

    boolean tick() {
        if (matches == null || matches.status() != RecipeBrowser.Status.BUILDING) return false;
        load();
        return true;
    }

    void reset() {
        field = null;
        kind = 0;
        source = rows = List.of();
        first = 0;
        entry = null;
        choose(-1);
        if (browser != null) browser.reset();
    }

    private void filter(List<SearchItem> items, int index) {
        source = items;
        kind = index;
        rows = kind == 0 ? items : items.stream().filter(i -> i.kind().equals(KINDS.get(kind))).toList();
        first = 0;
        choose(-1);
    }

    private static boolean hit(Rect r, UiInputEvent e) {
        return r != null && e.mouseX() >= r.x() && e.mouseX() < r.x() + r.w() && e.mouseY() >= r.y() && e.mouseY() < r.y() + r.h();
    }

    boolean handle(UiInputEvent e, RecipeSearchView view, RecipeViewState state, long now) {
        if (field == null) return false;
        if (source != view.items()) filter(view.items(), kind);
        if (flow != null && flow.quantityFocused()) {
            if (flow.handleQuantityKey(e)) return true;
            if (e.kind() == UiInputKind.MOUSE_DOWN) flow.blurQuantity();
        }
        if (compact && detailOpen && e.kind() == UiInputKind.KEY_DOWN && e.keyCode() == Keyboard.KEY_ESCAPE) {
            detailOpen = false;
            return true;
        }
        if (e.kind() == UiInputKind.WHEEL && hit(body, e)) {
            scroll = Math.max(0, Math.min(lines.size() - visible, scroll - Integer.signum(e.wheel())));
            return true;
        }
        if (e.kind() == UiInputKind.KEY_DOWN && !rows.isEmpty()
                && (e.keyCode() == Keyboard.KEY_UP || e.keyCode() == Keyboard.KEY_DOWN)) {
            choose(Math.max(0, Math.min(rows.size() - 1, selected + (e.keyCode() == Keyboard.KEY_UP ? -1 : 1))));
            first = Math.max(selected - capacity + 1, Math.min(selected, first));
            return true;
        }
        if (e.kind() == UiInputKind.WHEEL && hit(grid, e) && !rows.isEmpty()) {
            first = Math.max(0, Math.min(rows.size() - capacity, first - Integer.signum(e.wheel())));
            return true;
        }
        if (e.kind() != UiInputKind.MOUSE_DOWN || e.button() != 0) return false;
        if (hit(back, e)) {
            detailOpen = false;
        } else if (hit(patterns, e) || hit(treeButton, e)) {
            show(hit(treeButton, e));
            detailOpen = selected >= 0;
        } else if (current() != null && (hit(prev, e) || hit(next, e))) {
            variant = Math.floorMod(variant + (hit(prev, e) ? -1 : 1), matches.patterns().size());
            show(tree);
        } else if (current() != null && hit(preview, e)) {
            scroll = 0;
            if (flow != null) {
                syncFlowRecipe();
                flow.preview();
            } else {
                checking = true;
                try { lines = browser.preview(current()); }
                catch (RuntimeException | LinkageError unavailable) {
                    lines = List.of(new RecipeBrowser.Line(0, "rts.ui.recipe.plan.unavailable"));
                }
            }
        } else if (flow != null && hit(quantityField, e)) {
            view.blur();
            flow.focusQuantity();
            scroll = 0;
        } else if (flow != null && hit(qtyMinus, e)) {
            view.blur();
            flow.adjustQuantity(-1);
            scroll = 0;
        } else if (flow != null && hit(qtyPlus, e)) {
            view.blur();
            flow.adjustQuantity(1);
            scroll = 0;
        } else if (flow != null && hit(orderButton, e)) {
            view.blur();
            flow.order();
            scroll = 0;
        } else if (hit(field, e)) {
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
            choose(first + index);
        } else return false;
        return true;
    }

    private static Rect chip(Rect bar, int i) {
        double unit = (bar.w() + 4) / 3;
        return new Rect(bar.x() + i * unit, bar.y(), unit - 4, bar.h());
    }

    void render(Canvas2D canvas, PageFrame frame, RecipeSearchView view) {
        var b = frame.bounds();
        if (b.w() < 180 || b.h() < 150) { field = null; return; }
        var p = new Paint(canvas, frame);
        boolean split = b.w() >= 660;
        compact = !split;
        patterns = treeButton = back = prev = next = preview = body = grid = filters = null;
        quantityField = qtyMinus = qtyPlus = orderButton = null;
        if (source != view.items()) filter(view.items(), kind);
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
        if (compact && detailOpen) {
            renderDetail(p, new Rect(x, y + 33, w, b.h() - 33));
            return;
        }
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
            tabs(p, new Rect(x, bottom - 23, w, 23), false);
        }
    }

    private void tabs(Paint p, Rect bar, boolean withBack) {
        double w = (bar.w() + 4) / (withBack ? 3 : 2);
        patterns = new Rect(bar.x(), bar.y(), w - 4, bar.h());
        treeButton = new Rect(bar.x() + w, bar.y(), w - 4, bar.h());
        p.button(patterns, "rts.ui.recipe.tab.patterns", !checking && !tree, w > 96 ? "PATTERN" : null);
        p.button(treeButton, "rts.ui.recipe.tab.tree", !checking && tree, w > 96 ? "TREE" : null);
        if (withBack) {
            back = new Rect(bar.x() + 2*w, bar.y(), w - 4, bar.h());
            p.button(back, "rts.ui.recipe.pattern.back", false, null);
        }
    }

    private void renderDetail(Paint p, Rect b) {
        double x = b.x(), y = b.y(), w = b.w();
        tabs(p, new Rect(x, y, w, 23), compact);
        var area = new Rect(x, y + 27, w, b.h() - 27);
        p.box(area, false, true);
        quantityField = qtyMinus = qtyPlus = orderButton = null;
        if (selected < 0) {
            p.label(area, "rts.ui.recipe.search.detail", p.muted(), TextAlign.CENTER);
            return;
        }
        var item = rows.get(selected);
        var pattern = current();
        if (pattern == null) {
            p.label(new Rect(x + 6, y + 31, w - 12, 17), name(item), p.accent(), TextAlign.LEFT);
            p.label(new Rect(x + 6, y + 48, w - 12, 17), item.key(), p.text(), TextAlign.LEFT);
            String key = !"item".equals(item.kind()) ? "rts.ui.recipe.pattern.unsupported"
                    : matches == null || matches.status() == RecipeBrowser.Status.UNAVAILABLE ? "rts.ui.recipe.pattern.unavailable"
                    : matches.status() == RecipeBrowser.Status.BUILDING ? "rts.ui.recipe.pattern.building"
                    : matches.limited() ? "rts.ui.recipe.pattern.limited" : "rts.ui.recipe.pattern.none";
            p.label(new Rect(x + 6, y + 68, w - 12, 18), key, p.muted(), TextAlign.LEFT);
            return;
        }
        var out = pattern.recipe().outputs().get(0);
        p.label(new Rect(x + 6, y + 30, w - 12, 16), RecipeBrowser.itemLabel(out.item()) + " ×" + out.count(), p.accent(), TextAlign.LEFT);
        boolean pending = flow != null ? flow.phase() == RecipeOrderFlow.Phase.PREVIEW_PENDING : checking;
        String kind = pending ? "rts.ui.recipe.plan.snapshot" : tree ? "rts.ui.recipe.pattern.branch" : pattern.recipe().fuel() != null ? "rts.ui.recipe.pattern.smelting"
                : pattern.width() == 0 ? "rts.ui.recipe.pattern.shapeless" : "rts.ui.recipe.pattern.shaped " + pattern.width() + "×" + pattern.slots().size()/pattern.width();
        p.label(new Rect(x + 6, y + 46, w - 67, 15), kind, p.muted(), TextAlign.LEFT);
        double listTop = y + 62;
        if (flow != null) {
            double barY = y + 63;
            quantityField = new Rect(x + 6, barY, 46, 20);
            qtyMinus = new Rect(x + 54, barY, 18, 20);
            qtyPlus = new Rect(x + 74, barY, 18, 20);
            preview = new Rect(x + 98, barY, Math.max(56, w - 104), 20);
            p.box(quantityField, flow.quantityFocused(), false);
            p.label(quantityField, flow.quantityKey(), flow.quantityFocused() ? p.accent() : p.text(), TextAlign.CENTER);
            p.button(qtyMinus, "-", false, null);
            p.button(qtyPlus, "+", false, null);
            p.button(preview, flow.previewActionKey(), pending, null);
            listTop = barY + 26;
        }
        body = new Rect(x + 6, listTop, w - 12, Math.max(20, (y + b.h() - 32) - listTop));
        List<RecipeBrowser.Line> shown = lines;
        if (flow != null) {
            List<String> flowLines = flow.lines();
            if (!flowLines.isEmpty()) {
                var mapped = new ArrayList<RecipeBrowser.Line>();
                for (String text : flowLines) mapped.add(new RecipeBrowser.Line(0, text));
                shown = List.copyOf(mapped);
            }
        }
        visible = Math.max(1, (int) (body.h() / 15));
        scroll = Math.max(0, Math.min(scroll, Math.max(0, shown.size() - visible)));
        if (visible < shown.size()) p.label(new Rect(x + w - 61, y + 46, 55, 15), (scroll + 1) + "/" + shown.size(), p.muted(), TextAlign.RIGHT);
        for (int i = 0; i < visible && i + scroll < shown.size(); i++) {
            var line = shown.get(i + scroll);
            int indent = line.depth() * 9;
            p.label(new Rect(body.x() + indent, body.y() + i * 15, body.w() - indent, 15), line.text(), p.text(), TextAlign.LEFT);
        }
        double foot = y + b.h() - 26;
        if (matches.patterns().size() > 1) {
            prev = new Rect(x + 4, foot, 22, 22);
            next = new Rect(x + 82, foot, 22, 22);
            p.button(prev, "<", false, null);
            p.button(next, ">", false, null);
        }
        p.label(new Rect(x + 26, foot, 56, 22), (variant + 1) + "/" + matches.patterns().size() + (matches.limited() ? "+" : ""), p.text(), TextAlign.CENTER);
        if (flow != null) {
            double ow = Math.min(148, Math.max(72, w * 0.36)), ox = x + w - ow - 4;
            orderButton = new Rect(ox, foot, ow, 22);
            p.button(orderButton, flow.orderActionKey(), flow.canOrder(), null, flow.canOrder()
                    || flow.phase() == RecipeOrderFlow.Phase.AWAITING_CONFIRM
                    || flow.phase() == RecipeOrderFlow.Phase.ACCEPTED);
        } else {
            preview = new Rect(x + 108, foot, w - 112, 22);
            p.button(preview, "rts.ui.recipe.plan.check", checking, null);
        }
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
            button(rect, label, active, icon, true);
        }
        void button(Rect rect, String label, boolean active, String icon, boolean enabled) {
            box(rect, active, false);
            int color = !enabled ? muted() : active ? accent() : label.startsWith("rts.ui.recipe.locked.") ? muted() : text();
            int pad = icon == null ? 4 : 22;
            if (icon != null) canvas.drawIcon(icon, new Rect(rect.x() + 6, rect.y() + rect.h() / 2 - 6, 12, 12), color);
            label(new Rect(rect.x() + pad, rect.y(), rect.w() - pad - 4, rect.h()), label, color, TextAlign.CENTER);
        }
    }
}
