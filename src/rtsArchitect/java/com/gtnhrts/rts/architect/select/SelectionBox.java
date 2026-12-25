package com.gtnhrts.rts.architect.select;

import com.gtnhrts.rts.api.blueprint.Bounds;
import com.gtnhrts.rts.api.blueprint.FirstCorner;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/**
 * Two raw corners; first is never silently rewritten by picks/drag. All A/B/size comes from the
 * frozen P006 FirstCorner.normalize() (the only normalization implementation).
 */
public record SelectionBox(FirstCorner corner) {
    public SelectionBox {
        Objects.requireNonNull(corner, "corner");
    }

    public SelectionBox(GridPos first, GridPos second) {
        this(new FirstCorner(first, second));
    }

    public GridPos first() {
        return corner.first();
    }

    public GridPos second() {
        return corner.second();
    }

    /** P006 normalization; minimum Y is retained and never shifted by minY+1. */
    public Bounds normalize() {
        return corner.normalize();
    }

    public GridPos min() {
        return normalize().min();
    }

    public GridPos max() {
        GridPos min = normalize().min();
        GridPos size = normalize().size();
        return new GridPos(min.x() + size.x() - 1, min.y() + size.y() - 1, min.z() + size.z() - 1);
    }

    public SelectionSize size() {
        return SelectionSize.fromBounds(normalize());
    }

    public long cellCount() {
        return size().volume();
    }

    public boolean contains(GridPos pos) {
        Objects.requireNonNull(pos, "pos");
        GridPos min = min();
        GridPos max = max();
        return pos.x() >= min.x() && pos.x() <= max.x() && pos.y() >= min.y() && pos.y() <= max.y()
                && pos.z() >= min.z() && pos.z() <= max.z();
    }

    public SelectionBox withSecond(GridPos nextSecond) {
        return new SelectionBox(first(), Objects.requireNonNull(nextSecond, "nextSecond"));
    }

    public SelectionBox withFirst(GridPos nextFirst) {
        return new SelectionBox(Objects.requireNonNull(nextFirst, "nextFirst"), second());
    }

    public SelectionBox reverse() {
        return new SelectionBox(second(), first());
    }
}
