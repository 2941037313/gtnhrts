package com.gtnhrts.rts.ui.kit.layout;

import com.gtnhrts.rts.api.ui.Rect;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure deterministic ROW/COLUMN/STACK/GRID layout over virtual UI coordinates. */
public final class LayoutEngine {
    private static boolean finite(double v) { return Double.isFinite(v); }
    private static boolean validAvailable(Rect r) { return r != null && finite(r.x()) && finite(r.y()) && finite(r.w()) && finite(r.h()) && r.w() > 0.0d && r.h() > 0.0d; }
    private static boolean outside(Rect child, Rect parent) {
        double e = 1e-6;
        return child.x() < parent.x() - e || child.y() < parent.y() - e
                || child.x() + child.w() > parent.x() + parent.w() + e
                || child.y() + child.h() > parent.y() + parent.h() + e;
    }
    public LayoutResult layout(LayoutSpec root, Rect available) {
        boolean valid = true; Rect area = available;
        if (!validAvailable(available)) { valid = false; area = new Rect(0, 0, 480, 270); }
        if (root == null) return new LayoutResult(Map.of(), List.of(), false, LayoutResult.INVALID_CODE, 0, 0);
        Map<String, Rect> boxes = new LinkedHashMap<>(); List<String> overflow = new ArrayList<>();
        double rw = root.width() > 0.0d ? root.width() : area.w();
        double rh = root.height() > 0.0d ? root.height() : area.h();
        Rect rootBox = new Rect(area.x(), area.y(), Math.max(0, rw), Math.max(0, rh));
        boxes.put(root.id(), rootBox);
        if (outside(rootBox, area)) overflow.add(root.id());
        if (root.visible()) children(root, rootBox, boxes, overflow);
        double cw = rootBox.w(), ch = rootBox.h();
        for (Map.Entry<String, Rect> e : boxes.entrySet()) {
            Rect b = e.getValue();
            cw = Math.max(cw, b.x() + b.w() - area.x()); ch = Math.max(ch, b.y() + b.h() - area.y());
        }
        if (!overflow.isEmpty()) valid = false;
        return new LayoutResult(boxes, overflow, valid, valid ? null : LayoutResult.INVALID_CODE,
                finite(cw) && cw > 0.0d ? cw : 0.0d, finite(ch) && ch > 0.0d ? ch : 0.0d);
    }
    private void place(LayoutSpec child, Rect box, Map<String, Rect> boxes, List<String> overflow, Rect parent) {
        if (!child.visible()) return;
        Rect safe = new Rect(box.x(), box.y(), Math.max(0.0d, box.w()), Math.max(0.0d, box.h()));
        boxes.put(child.id(), safe);
        if (outside(safe, parent)) overflow.add(child.id());
        children(child, safe, boxes, overflow);
    }
    private void children(LayoutSpec spec, Rect parent, Map<String, Rect> boxes, List<String> overflow) {
        List<LayoutSpec> all = spec.children(); List<LayoutSpec> kids = new ArrayList<>();
        for (LayoutSpec c : all) if (c.visible()) kids.add(c);
        if (kids.isEmpty()) return;
        Insets p = spec.padding();
        double cx = parent.x() + p.left(), cy = parent.y() + p.top();
        double cw = Math.max(0.0d, parent.w() - p.horizontal()), ch = Math.max(0.0d, parent.h() - p.vertical());
        double gap = spec.gap(); int n = kids.size();
        switch (spec.direction()) {
            case ROW -> {
                double fixed = 0.0d, flexTotal = 0.0d;
                for (LayoutSpec c : kids) { if (c.width() > 0.0d) fixed += c.width(); else if (c.flex() > 0) flexTotal += c.flex(); }
                double remaining = Math.max(0.0d, cw - fixed - gap * Math.max(0, n - 1));
                double x = cx;
                for (LayoutSpec c : kids) {
                    double w = c.width() > 0.0d ? c.width() : (c.flex() > 0 && flexTotal > 0.0d ? remaining * c.flex() / flexTotal : 0.0d);
                    double h = c.height() > 0.0d ? c.height() : ch;
                    place(c, new Rect(x, cy, w, h), boxes, overflow, parent);
                    x += w + gap;
                }
            }
            case COLUMN -> {
                double fixed = 0.0d, flexTotal = 0.0d;
                for (LayoutSpec c : kids) { if (c.height() > 0.0d) fixed += c.height(); else if (c.flex() > 0) flexTotal += c.flex(); }
                double remaining = Math.max(0.0d, ch - fixed - gap * Math.max(0, n - 1));
                double y = cy;
                for (LayoutSpec c : kids) {
                    double h = c.height() > 0.0d ? c.height() : (c.flex() > 0 && flexTotal > 0.0d ? remaining * c.flex() / flexTotal : 0.0d);
                    double w = c.width() > 0.0d ? c.width() : cw;
                    place(c, new Rect(cx, y, w, h), boxes, overflow, parent);
                    y += h + gap;
                }
            }
            case STACK -> {
                for (LayoutSpec c : kids) {
                    double w = c.width() > 0.0d ? c.width() : cw; double h = c.height() > 0.0d ? c.height() : ch;
                    place(c, new Rect(cx, cy, w, h), boxes, overflow, parent);
                }
            }
            case GRID -> {
                int cols = spec.columns() > 0 ? spec.columns() : 1;
                int rows = (n + cols - 1) / cols;
                double cellW = Math.max(0.0d, (cw - gap * (cols - 1)) / cols);
                double[] rowH = new double[rows];
                double defaultH = Math.max(0.0d, (ch - gap * (rows - 1)) / rows);
                for (int i = 0; i < n; i++) { LayoutSpec c = kids.get(i); rowH[i / cols] = Math.max(rowH[i / cols], c.height() > 0.0d ? c.height() : defaultH); }
                for (int i = 0; i < n; i++) {
                    int col = i % cols, row = i / cols;
                    double x = cx + col * (cellW + gap), y = cy;
                    for (int r0 = 0; r0 < row; r0++) y += rowH[r0] + gap;
                    place(kids.get(i), new Rect(x, y, cellW, rowH[row]), boxes, overflow, parent);
                }
            }
        }
    }
}
