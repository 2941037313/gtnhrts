package com.gtnhrts.rts.ui.kit.widget;

import com.gtnhrts.rts.ui.core.runtime.ScrollState;
import java.util.List;
import java.util.Objects;

/** Immutable list presentation data; only a bounded visible slice is ever generated. */
public record ListModel(List<Item> items, String selectedId, String hoveredId, double rowHeight, int overscan) {
    public record Item(String id, String label, boolean enabled) {
        public Item {
            Objects.requireNonNull(id, "id");
            if (id.isEmpty()) throw new IllegalArgumentException("item id");
            label = label == null ? "" : label;
        }
    }
    public record VisibleRange(int startIndex, int endExclusive) {
        public int count() { return Math.max(0, endExclusive - startIndex); }
        public boolean isEmpty() { return endExclusive <= startIndex; }
        public boolean contains(int index) { return index >= startIndex && index < endExclusive; }
    }
    public ListModel {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        selectedId = selectedId == null ? "" : selectedId; hoveredId = hoveredId == null ? "" : hoveredId;
        rowHeight = Double.isFinite(rowHeight) && rowHeight > 0.0d ? rowHeight : 24.0d;
        overscan = Math.max(0, overscan);
    }
    public VisibleRange visibleRange(ScrollState scroll, double viewportH) {
        if (scroll == null || items.isEmpty() || !Double.isFinite(viewportH) || viewportH <= 0.0d) return new VisibleRange(0, 0);
        int start = (int) Math.floor(scroll.offset() / rowHeight) - overscan;
        int end = (int) Math.ceil((scroll.offset() + viewportH) / rowHeight) + overscan;
        start = Math.max(0, Math.min(items.size(), start)); end = Math.max(start, Math.min(items.size(), end));
        return new VisibleRange(start, end);
    }
    public List<Item> visibleItems(ScrollState scroll, double viewportH) {
        VisibleRange r = visibleRange(scroll, viewportH);
        return r.isEmpty() ? List.of() : List.copyOf(items.subList(r.startIndex(), r.endExclusive()));
    }
    public ListModel withSelected(String id) { return new ListModel(items, id, hoveredId, rowHeight, overscan); }
    public ListModel withHovered(String id) { return new ListModel(items, selectedId, id, rowHeight, overscan); }
}
