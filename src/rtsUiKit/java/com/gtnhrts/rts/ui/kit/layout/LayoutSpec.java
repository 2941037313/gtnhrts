package com.gtnhrts.rts.ui.kit.layout;

import java.util.List;
import java.util.Objects;

/**
 * Pure layout node. width/height <= 0 means auto (or flex share in ROW/COLUMN).
 * Direction, ButtonVariant and DrawOpKind are nested in their owning public types because P106 §3
 * lists no separate enum files.
 */
public record LayoutSpec(String id, Direction direction, double gap, Insets padding, double width,
        double height, int flex, int columns, List<LayoutSpec> children, boolean visible) {
    public enum Direction { ROW, COLUMN, STACK, GRID }
    public LayoutSpec {
        Objects.requireNonNull(id, "id"); Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(padding, "padding"); children = List.copyOf(Objects.requireNonNull(children, "children"));
        if (id.isEmpty()) throw new IllegalArgumentException("id must not be empty");
        gap = Double.isFinite(gap) && gap > 0.0d ? gap : 0.0d;
        width = Double.isFinite(width) && width > 0.0d ? width : 0.0d;
        height = Double.isFinite(height) && height > 0.0d ? height : 0.0d;
        flex = Math.max(0, flex); columns = Math.max(0, columns);
    }
    public static LayoutSpec leaf(String id, double width, double height) { return new LayoutSpec(id, Direction.STACK, 0, Insets.zero(), width, height, 0, 0, List.of(), true); }
    public static LayoutSpec row(String id, double gap, Insets padding, List<LayoutSpec> children) { return new LayoutSpec(id, Direction.ROW, gap, padding, 0, 0, 0, 0, children, true); }
    public static LayoutSpec column(String id, double gap, Insets padding, List<LayoutSpec> children) { return new LayoutSpec(id, Direction.COLUMN, gap, padding, 0, 0, 0, 0, children, true); }
    public LayoutSpec withVisible(boolean v) { return new LayoutSpec(id, direction, gap, padding, width, height, flex, columns, children, v); }
}
