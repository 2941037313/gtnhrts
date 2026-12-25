package com.gtnhrts.rts.ui.kit.canvas;

import com.gtnhrts.rts.api.ui.Rect;
import java.util.List;
import java.util.Objects;

/** Immutable, renderer-independent command list with a conservative content bounds union. */
public record DrawList(List<DrawOp> ops) {
    public DrawList { ops = List.copyOf(Objects.requireNonNull(ops, "ops")); }
    public int size() { return ops.size(); }
    public boolean isEmpty() { return ops.isEmpty(); }
    public Rect bounds() {
        boolean first = true; double l = 0, t = 0, r = 0, b = 0;
        for (DrawOp op : ops) {
            if (op.kind() == DrawOp.DrawOpKind.POP_CLIP) continue;
            Rect q = op.rect();
            if (first) { l = q.x(); t = q.y(); r = q.x() + q.w(); b = q.y() + q.h(); first = false; }
            else { l = Math.min(l, q.x()); t = Math.min(t, q.y()); r = Math.max(r, q.x() + q.w()); b = Math.max(b, q.y() + q.h()); }
            if (op.kind() == DrawOp.DrawOpKind.LINE && op.secondary() != null) {
                Rect e = op.secondary(); l = Math.min(l, e.x()); t = Math.min(t, e.y()); r = Math.max(r, e.x()); b = Math.max(b, e.y());
            }
        }
        return first ? new Rect(0, 0, 0, 0) : new Rect(l, t, Math.max(0, r - l), Math.max(0, b - t));
    }
}
