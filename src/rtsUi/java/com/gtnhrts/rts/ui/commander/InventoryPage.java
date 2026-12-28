package com.gtnhrts.rts.ui.commander;

import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.api.ui.UiInputReply;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.widget.TextInputModel;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

/** Read-only player inventory. Keep separate stacks separate, even when their display names coincide. */
public final class InventoryPage extends ShelfPage {
    public static final PageId PAGE = new PageId("rts.ui.inventory");
    private static final String KEY = "rts.ui.storage.inventory.";
    public record Row(int slot, String name, String itemKey, int count) { }
    public record Snapshot(int capacity, List<Row> rows) {
        public Snapshot { rows = List.copyOf(rows); }
        public static Snapshot unavailable() { return new Snapshot(0, List.of()); }
        int free() { return capacity - rows.size(); }
        long total() { return rows.stream().mapToLong(Row::count).sum(); }
    }

    private final Supplier<Snapshot> source;
    private final TextInputModel query = new TextInputModel(80, false, KEY + "search");
    private Snapshot snapshot;
    private List<Row> visible = List.of();
    private boolean focused, byCount;
    private int index, pageSize = 1;
    private long generation = -1;
    private Rect grid;

    public InventoryPage(Supplier<Snapshot> source) { this.source = Objects.requireNonNull(source); }
    @Override public PageId page() { return PAGE; }
    @Override public String titleKey() { return KEY + "title"; }
    @Override public int order() { return 0; }

    private long session() { return context() == null ? 0 : context().snapshot().session().sessionGeneration(); }

    @Override public boolean tick(long now) {
        long current = session();
        if (generation != current) {
            generation = current;
            snapshot = null;
            query.setText("");
            focused = false;
            index = 0;
        }
        Snapshot next;
        try { next = Objects.requireNonNull(source.get()); }
        catch (RuntimeException | LinkageError unavailable) { next = Snapshot.unavailable(); }
        if (next.equals(snapshot)) return false;
        snapshot = next;
        filter();
        return true;
    }

    private void filter() {
        String match = query.text().strip().toLowerCase(Locale.ROOT);
        var rows = snapshot.rows().stream();
        if (!match.isEmpty()) rows = rows.filter(r -> r.name().toLowerCase(Locale.ROOT).contains(match)
                || r.itemKey().toLowerCase(Locale.ROOT).contains(match));
        if (byCount) rows = rows.sorted(Comparator.comparingInt(Row::count).reversed());
        visible = rows.toList();
        index = Math.min(index, lastPage());
    }

    private int lastPage() { return Math.max(0, visible.size() - 1) / pageSize; }

    @Override public boolean activate(String region) {
        if (snapshot == null || snapshot.capacity() == 0) return false;
        switch (region) {
            case "inventory:search" -> { focused = true; return true; }
            case "inventory:clear" -> { query.setText(""); index = 0; filter(); }
            case "inventory:sort" -> { byCount = !byCount; index = 0; filter(); }
            case "inventory:prev" -> { if (index == 0) return false; index--; }
            case "inventory:next" -> { if (index >= lastPage()) return false; index++; }
            default -> { return false; }
        }
        focused = false;
        return true;
    }

    @Override public InputConsumer input() {
        return (owner, event, context) -> {
            boolean handled = handle(event);
            return new UiInputReply(handled, owner, handled, true, false, false, false);
        };
    }

    private boolean handle(UiInputEvent e) {
        if (e.kind() == UiInputKind.WHEEL && e.wheel() != 0 && grid != null
                && e.mouseX() >= grid.x() && e.mouseX() < grid.x() + grid.w()
                && e.mouseY() >= grid.y() && e.mouseY() < grid.y() + grid.h())
            return activate(e.wheel() < 0 ? "inventory:next" : "inventory:prev");
        if (!focused) return false;
        if (e.kind() == UiInputKind.FOCUS_LOST || e.kind() == UiInputKind.MOUSE_DOWN) {
            focused = false;
            return false;
        }
        if (e.composing()) return true;
        if (e.kind() != UiInputKind.KEY_DOWN && e.kind() != UiInputKind.CHAR && e.kind() != UiInputKind.TEXT) return false;
        if (e.keyCode() == 1 || e.keyCode() == 28) { focused = false; return true; }
        String input = e.text().isEmpty() ? String.valueOf(e.ch()) : e.text();
        boolean changed = e.keyCode() == 14 ? query.backspace()
                : (e.modifiers() & 14) == 0 && input.codePoints().noneMatch(Character::isISOControl) && query.insert(input);
        if (changed) { index = 0; filter(); }
        return true;
    }

    @Override void render(CommanderWidgets k, PageFrame frame) {
        Rect b = frame.bounds();
        grid = null;
        k.panel(b);
        if (snapshot == null || session() != generation || snapshot.capacity() == 0) {
            k.label(KEY + (snapshot == null || session() != generation ? "loading" : "unavailable"),
                    b, TEXT_MUTED, 1, TextAlign.CENTER);
            return;
        }
        double x = b.x() + 8, y = b.y() + 5, w = b.w() - 16;
        k.icon("STORAGE", new Rect(x, y, 22, 24), 17, ACCENT);
        k.label(KEY + "source", new Rect(x + 26, y, w * .46 - 26, 24), TEXT, 1, TextAlign.LEFT);
        k.label(KEY + "total " + snapshot.total(), new Rect(x + w * .46, y, w * .26, 24), TEXT, 1, TextAlign.RIGHT);
        k.label(KEY + "free " + snapshot.free() + "/" + snapshot.capacity(),
                new Rect(x + w * .72, y, w * .28, 24), ACCENT, 1, TextAlign.RIGHT);
        y += 28;
        var field = new Rect(x, y, w - 154, 24);
        boolean over = k.target("inventory:search", field, query.placeholder());
        k.canvas.fillRoundRect(field, k.ink(BG_SCREEN), 5);
        k.canvas.strokeRoundRect(field, k.ink(focused || over ? ACCENT : BORDER), 1, 5);
        k.icon("SEARCH", new Rect(x + 3, y, 22, 24), 14, TEXT_MUTED);
        String value = query.text() + (focused ? "|" : "");
        k.label(value.isEmpty() ? query.placeholder() : value, new Rect(x + 27, y, field.w() - 32, 24),
                value.isEmpty() ? TEXT_MUTED : TEXT, 1, TextAlign.LEFT);
        k.button(query.text().isEmpty() ? null : "inventory:clear", KEY + "clear", new Rect(x + w - 149, y, 56, 24), false);
        k.button("inventory:sort", KEY + "sort", new Rect(x + w - 88, y, 88, 24), byCount);

        double bottom = b.y() + b.h() - 30;
        grid = new Rect(x, y + 30, w, bottom - y - 32);
        int columns = Math.max(1, (int) (w / 275));
        pageSize = columns * Math.max(1, (int) (grid.h() / 39));
        index = Math.min(index, lastPage());
        int first = index * pageSize, end = Math.min(first + pageSize, visible.size());
        if (visible.isEmpty()) {
            k.label(KEY + (snapshot.rows().isEmpty() ? "empty" : "noMatch"), grid, TEXT_MUTED, 1, TextAlign.CENTER);
        }
        double pitch = (w + 4) / columns;
        for (int i = first; i < end; i++) {
            int pos = i - first;
            Rect tile = new Rect(x + pos % columns * pitch, grid.y() + pos / columns * 39, pitch - 4, 35);
            drawStack(k, tile, visible.get(i));
        }
        k.label(KEY + "matches " + visible.size(), new Rect(x, bottom, w - 210, 24), TEXT_MUTED, 1, TextAlign.LEFT);
        k.button(index > 0 ? "inventory:prev" : null, KEY + "prev", new Rect(x + w - 206, bottom, 70, 24), false);
        k.label((index + 1) + " / " + (lastPage() + 1), new Rect(x + w - 136, bottom, 66, 24), TEXT, 1, TextAlign.CENTER);
        k.button(index < lastPage() ? "inventory:next" : null, KEY + "next", new Rect(x + w - 70, bottom, 70, 24), false);
    }

    private static void drawStack(CommanderWidgets k, Rect r, Row row) {
        k.target(null, r, row.name() + "  ·  " + row.itemKey() + "  ×" + row.count());
        k.canvas.fillRoundRect(r, k.ink(BG_PANEL_ALT), 5);
        k.label("#" + (row.slot() + 1), new Rect(r.x(), r.y(), 36, r.h()), TEXT_MUTED, .9, TextAlign.CENTER);
        k.label(row.name(), new Rect(r.x() + 38, r.y() + 1, r.w() - 100, 17), TEXT, 1, TextAlign.LEFT);
        k.label(row.itemKey(), new Rect(r.x() + 38, r.y() + 18, r.w() - 48, 15), TEXT_MUTED, .85, TextAlign.LEFT);
        k.label("×" + row.count(), new Rect(r.x() + r.w() - 62, r.y() + 1, 54, 17), ACCENT, 1, TextAlign.RIGHT);
    }
}
