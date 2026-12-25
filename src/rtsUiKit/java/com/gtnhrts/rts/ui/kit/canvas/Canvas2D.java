package com.gtnhrts.rts.ui.kit.canvas;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.text.TextLayout;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Virtual-pixel command recorder. No GL, textures, font loading or host screen references. */
public final class Canvas2D {
    private final List<DrawOp> ops = new ArrayList<>();
    private final List<String> invalid = new ArrayList<>();
    private final Deque<Rect> clips = new ArrayDeque<>();
    private final Deque<double[]> shifts = new ArrayDeque<>();
    private final double width;
    private final double height;
    public Canvas2D() { this(0.0d, 0.0d); }
    public Canvas2D(double width, double height) {
        this.width = Double.isFinite(width) && width > 0.0d ? width : 0.0d;
        this.height = Double.isFinite(height) && height > 0.0d ? height : 0.0d;
    }
    private static boolean valid(Rect r) { return r != null && Double.isFinite(r.x()) && Double.isFinite(r.y()) && Double.isFinite(r.w()) && Double.isFinite(r.h()) && r.w() > 0.0d && r.h() > 0.0d; }
    private double tx() { return shifts.isEmpty() ? 0.0d : shifts.peek()[0]; }
    private double ty() { return shifts.isEmpty() ? 0.0d : shifts.peek()[1]; }
    private Rect shift(Rect r) { return new Rect(r.x() + tx(), r.y() + ty(), r.w(), r.h()); }
    private void add(DrawOp op) { ops.add(op); }
    private void invalid(String what) { invalid.add(what); }
    public List<String> invalidOps() { return List.copyOf(invalid); }
    public List<DrawOp> ops() { return List.copyOf(ops); }
    public DrawList finish() { return new DrawList(ops); }
    public void clear(int argb) {
        if (width > 0.0d && height > 0.0d) add(new DrawOp(DrawOp.DrawOpKind.FILL_RECT, new Rect(0,0,width,height), argb, 0, 0, "", null, "", null));
        else invalid("clear:size");
    }
    public void fillRect(Rect rect, int argb) { if (!valid(rect)) { invalid("fillRect:rect"); return; } add(new DrawOp(DrawOp.DrawOpKind.FILL_RECT, shift(rect), argb, 0, 0, "", null, "", null)); }
    public void strokeRect(Rect rect, int argb, double strokeWidth) {
        if (!valid(rect)) { invalid("strokeRect:rect"); return; }
        double sw = strokeWidth; if (!Double.isFinite(sw) || sw < 0.0d) { invalid("strokeRect:width"); sw = 0.0d; }
        add(new DrawOp(DrawOp.DrawOpKind.STROKE_RECT, shift(rect), argb, sw, 0, "", null, "", null));
    }
    public void fillRoundRect(Rect rect, int argb, double radius) {
        if (!valid(rect)) { invalid("fillRoundRect:rect"); return; }
        double r = radius; if (!Double.isFinite(r) || r < 0.0d) { invalid("fillRoundRect:radius"); r = 0.0d; }
        add(new DrawOp(DrawOp.DrawOpKind.FILL_ROUND_RECT, shift(rect), argb, 0, r, "", null, "", null));
    }
    public void strokeRoundRect(Rect rect, int argb, double strokeWidth, double radius) {
        if (!valid(rect)) { invalid("strokeRoundRect:rect"); return; }
        double sw = strokeWidth, r = radius;
        if (!Double.isFinite(sw) || sw < 0.0d) { invalid("strokeRoundRect:width"); sw = 0.0d; }
        if (!Double.isFinite(r) || r < 0.0d) { invalid("strokeRoundRect:radius"); r = 0.0d; }
        add(new DrawOp(DrawOp.DrawOpKind.STROKE_ROUND_RECT, shift(rect), argb, sw, r, "", null, "", null));
    }
    public void drawLine(double x1, double y1, double x2, double y2, int argb, double strokeWidth) {
        if (!Double.isFinite(x1) || !Double.isFinite(y1) || !Double.isFinite(x2) || !Double.isFinite(y2)) { invalid("drawLine:coords"); return; }
        double sw = strokeWidth; if (!Double.isFinite(sw) || sw < 0.0d) { invalid("drawLine:width"); sw = 0.0d; }
        double ax = x1 + tx(), ay = y1 + ty(), bx = x2 + tx(), by = y2 + ty();
        Rect bounds = new Rect(Math.min(ax,bx), Math.min(ay,by), Math.abs(bx-ax), Math.abs(by-ay));
        add(new DrawOp(DrawOp.DrawOpKind.LINE, bounds, argb, sw, 0, "", null, "", new Rect(bx,by,0,0)));
    }
    public void drawText(TextLayout.Result layout, TextStyle style) {
        if (layout == null || style == null) { invalid("drawText:layout"); return; }
        for (TextLayout.Line line : layout.lines()) {
            Rect r = shift(new Rect(line.x(), line.y(), Math.max(0.0d, line.width()), 0.0d));
            add(new DrawOp(DrawOp.DrawOpKind.TEXT, r, style.colorArgb(), 0, 0, line.text(), style, "", null));
        }
    }
    public void drawText(String text, Rect box, TextStyle style) {
        if (!valid(box) || style == null) { invalid("drawText:text"); return; }
        add(new DrawOp(DrawOp.DrawOpKind.TEXT, shift(box), style.colorArgb(), 0, 0, text == null ? "" : text, style, "", null));
    }
    public void drawIcon(String iconKey, Rect rect, int tint) {
        if (!valid(rect)) { invalid("drawIcon:rect"); return; }
        add(new DrawOp(DrawOp.DrawOpKind.ICON, shift(rect), tint, 0, 0, "", null, iconKey, null));
    }
    public void pushClip(Rect rect) {
        if (!valid(rect)) { invalid("pushClip:rect"); return; }
        Rect next = shift(rect); Rect current = clips.peek();
        if (current != null) {
            double l = Math.max(next.x(), current.x()), t = Math.max(next.y(), current.y());
            double r = Math.min(next.x()+next.w(), current.x()+current.w()), b = Math.min(next.y()+next.h(), current.y()+current.h());
            next = new Rect(l, t, Math.max(0.0d, r-l), Math.max(0.0d, b-t));
        }
        clips.push(next); add(new DrawOp(DrawOp.DrawOpKind.PUSH_CLIP, next, 0, 0, 0, "", null, "", null));
    }
    public void popClip() {
        if (clips.isEmpty()) { invalid("popClip:empty"); return; }
        clips.pop(); add(new DrawOp(DrawOp.DrawOpKind.POP_CLIP, new Rect(0,0,0,0), 0, 0, 0, "", null, "", null));
    }
    public Optional<Rect> currentClip() { return Optional.ofNullable(clips.peek()); }
    public int clipDepth() { return clips.size(); }
    public void pushTranslate(double dx, double dy) {
        double nx = Double.isFinite(dx) ? tx() + dx : tx(); double ny = Double.isFinite(dy) ? ty() + dy : ty();
        shifts.push(new double[]{nx, ny});
    }
    public void pop() { if (shifts.isEmpty()) { invalid("pop:empty"); return; } shifts.pop(); }
}
