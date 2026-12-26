package com.gtnhrts.ui.kit.canvas;

import com.gtnhrts.ui.core.geometry.UiRect;
import com.gtnhrts.ui.kit.skin.UiNineSliceLayout;
import com.gtnhrts.ui.kit.theme.UiColor;

/**
 * 浮窗与离屏预览共用的固定九宫格 chrome 渲染器。
 *
 * <p>输入 bounds 沿用现有主线 frame 语义：右/下边框位于 {@code x + width}、
 * {@code y + height}，因此内部会把目标扩展一个像素。无论窗口多大，都只提交九块；
 * 本类不绘制标题、关闭按钮或内容，也不结束平台共享批次。</p>
 */
public final class UiChromeRenderer {
    public static final int SLICE_COUNT = 9;
    public static final int CORNER_TL = 1;
    public static final int CORNER_TR = 2;
    public static final int CORNER_BR = 4;
    public static final int CORNER_BL = 8;
    public static final int CORNERS_DIAG = CORNER_TL | CORNER_BR;
    public static final int CORNERS_ALL = CORNER_TL | CORNER_TR | CORNER_BR | CORNER_BL;

    public enum LedState {
        RUNNING, READY, RESTRICTED, FAULT, UNKNOWN
    }

    public static void chamferFill(UiCanvas2D canvas, double x, double y, double w, double h,
                                   int cut, int corners, UiColor color) {
        if (canvas == null || color == null || w <= 0.0D || h <= 0.0D) return;
        int c = Math.max(0, Math.min(cut, (int) Math.floor(Math.min(w, h) * 0.5D)));
        if (c <= 0 || corners == 0) {
            canvas.fill(x, y, w, h, color);
            return;
        }
        boolean tl = (corners & CORNER_TL) != 0;
        boolean tr = (corners & CORNER_TR) != 0;
        boolean br = (corners & CORNER_BR) != 0;
        boolean bl = (corners & CORNER_BL) != 0;
        for (int i = 0; i < c; i++) {
            int insetL = tl ? (c - i) : 0;
            int insetR = tr ? (c - i) : 0;
            double sw = w - insetL - insetR;
            if (sw > 0.0D) canvas.fill(x + insetL, y + i, sw, 1.0D, color);
        }
        double midH = h - c * 2.0D;
        if (midH > 0.0D) {
            canvas.fill(x, y + c, w, midH, color);
        }
        for (int i = 0; i < c; i++) {
            int insetL = bl ? (i + 1) : 0;
            int insetR = br ? (i + 1) : 0;
            double sw = w - insetL - insetR;
            if (sw > 0.0D) canvas.fill(x + insetL, y + h - c + i, sw, 1.0D, color);
        }
    }

    public static void chamferFrame(UiCanvas2D canvas, double x, double y, double w, double h,
                                    int cut, int corners, UiColor outer, UiColor bevelHi, UiColor bevelLo,
                                    boolean raised) {
        if (canvas == null || w < 3.0D || h < 3.0D) return;
        int c = Math.max(0, Math.min(cut, (int) Math.floor(Math.min(w, h) * 0.5D)));
        boolean tl = (corners & CORNER_TL) != 0;
        boolean tr = (corners & CORNER_TR) != 0;
        boolean br = (corners & CORNER_BR) != 0;
        boolean bl = (corners & CORNER_BL) != 0;
        int tlC = tl ? c : 0;
        int trC = tr ? c : 0;
        int brC = br ? c : 0;
        int blC = bl ? c : 0;
        if (outer != null) {
            canvas.fill(x + tlC, y, w - tlC - trC, 1.0D, outer);
            canvas.fill(x + blC, y + h - 1.0D, w - blC - brC, 1.0D, outer);
            canvas.fill(x, y + tlC, 1.0D, h - tlC - blC, outer);
            canvas.fill(x + w - 1.0D, y + trC, 1.0D, h - trC - brC, outer);
            for (int i = 0; i < tlC; i++) canvas.fill(x + tlC - 1 - i, y + i, 1.0D, 1.0D, outer);
            for (int i = 0; i < trC; i++) canvas.fill(x + w - trC + i, y + i, 1.0D, 1.0D, outer);
            for (int i = 0; i < brC; i++) canvas.fill(x + w - 1 - i, y + h - brC + i, 1.0D, 1.0D, outer);
            for (int i = 0; i < blC; i++) canvas.fill(x + i, y + h - blC + i, 1.0D, 1.0D, outer);
        }
        UiColor hi = raised ? bevelHi : bevelLo;
        UiColor lo = raised ? bevelLo : bevelHi;
        if (w >= 5.0D && h >= 5.0D) {
            int iTl = Math.max(0, tlC - 1);
            int iTr = Math.max(0, trC - 1);
            int iBr = Math.max(0, brC - 1);
            int iBl = Math.max(0, blC - 1);
            if (hi != null) {
                canvas.fill(x + 1.0D + iTl, y + 1.0D, w - 2.0D - iTl - iTr, 1.0D, hi);
                canvas.fill(x + 1.0D, y + 1.0D + iTl, 1.0D, h - 2.0D - iTl - iBl, hi);
                for (int i = 0; i < iTl; i++) canvas.fill(x + 1.0D + iTl - 1 - i, y + 1.0D + i, 1.0D, 1.0D, hi);
            }
            if (lo != null) {
                canvas.fill(x + 1.0D + iBl, y + h - 2.0D, w - 2.0D - iBl - iBr, 1.0D, lo);
                canvas.fill(x + w - 2.0D, y + 1.0D + iTr, 1.0D, h - 2.0D - iTr - iBr, lo);
                for (int i = 0; i < iBr; i++) canvas.fill(x + w - 2.0D - i, y + h - 1.0D - iBr + i, 1.0D, 1.0D, lo);
            }
        }
    }

    public static void cornerBrackets(UiCanvas2D canvas, double x, double y, double w, double h,
                                      double arm, double thickness, int cut, int corners, UiColor color) {
        if (canvas == null || color == null || w < 4.0D || h < 4.0D) return;
        double a = Math.max(3.0D, Math.min(arm, Math.min(w, h) * 0.5D));
        double t = Math.max(1.0D, thickness);
        int c = Math.max(0, Math.min(cut, (int) Math.floor(Math.min(w, h) * 0.5D)));
        boolean tl = (corners & CORNER_TL) != 0;
        boolean tr = (corners & CORNER_TR) != 0;
        boolean br = (corners & CORNER_BR) != 0;
        boolean bl = (corners & CORNER_BL) != 0;
        // TL
        if (tl && c > 0) {
            for (int i = 0; i < c; i++) canvas.fill(x + c - i, y + i, t, t, color);
            canvas.fill(x + c, y, Math.max(1.0D, a - c + t), t, color);
            canvas.fill(x, y + c, t, Math.max(1.0D, a - c + t), color);
        } else {
            canvas.fill(x, y, a, t, color);
            canvas.fill(x, y, t, a, color);
        }
        // TR
        if (tr && c > 0) {
            for (int i = 0; i < c; i++) canvas.fill(x + w - c - t + i, y + i, t, t, color);
            canvas.fill(x + w - c - Math.max(1.0D, a - c + t), y, Math.max(1.0D, a - c + t), t, color);
            canvas.fill(x + w - t, y + c, t, Math.max(1.0D, a - c + t), color);
        } else {
            canvas.fill(x + w - a, y, a, t, color);
            canvas.fill(x + w - t, y, t, a, color);
        }
        // BR
        if (br && c > 0) {
            for (int i = 0; i < c; i++) canvas.fill(x + w - t - i, y + h - c - t + i, t, t, color);
            canvas.fill(x + w - c - Math.max(1.0D, a - c + t), y + h - t, Math.max(1.0D, a - c + t), t, color);
            canvas.fill(x + w - t, y + h - c - Math.max(1.0D, a - c + t), t, Math.max(1.0D, a - c + t), color);
        } else {
            canvas.fill(x + w - a, y + h - t, a, t, color);
            canvas.fill(x + w - t, y + h - a, t, a, color);
        }
        // BL
        if (bl && c > 0) {
            for (int i = 0; i < c; i++) canvas.fill(x + i, y + h - c - t + i, t, t, color);
            canvas.fill(x + c, y + h - t, Math.max(1.0D, a - c + t), t, color);
            canvas.fill(x, y + h - c - Math.max(1.0D, a - c + t), t, Math.max(1.0D, a - c + t), color);
        } else {
            canvas.fill(x, y + h - t, a, t, color);
            canvas.fill(x, y + h - a, t, a, color);
        }
    }

    public static void hazardStrip(UiCanvas2D canvas, double x, double y, double w, double h,
                                   UiColor hazardA, UiColor hazardB) {
        if (canvas == null || hazardA == null || hazardB == null || w <= 0.0D || h <= 0.0D) return;
        int rows = Math.max(1, (int) Math.round(h));
        int cols = Math.max(1, (int) Math.round(w));
        for (int ry = 0; ry < rows; ry++) {
            int cx = 0;
            while (cx < cols) {
                int phase = (cx + ry) & 7;
                boolean isA = phase < 4;
                int run = Math.min(cols - cx, isA ? (4 - phase) : (8 - phase));
                canvas.fill(x + cx, y + ry, run, 1.0D, isA ? hazardA : hazardB);
                cx += run;
            }
        }
    }

    public static void led(UiCanvas2D canvas, double x, double y, int size, LedState state,
                           UiColor outer, UiColor fill) {
        if (canvas == null || size < 3) return;
        int s = Math.max(4, size);
        if (outer != null) {
            canvas.fill(x - 1.0D, y - 1.0D, s + 2.0D, s + 2.0D, outer);
        }
        if (fill == null) return;
        switch (state) {
            case RESTRICTED:
                canvas.fill(x, y, s, s, fill);
                break;
            case FAULT:
                for (int row = 0; row < s; row++) {
                    double frac = (row + 1.0D) / s;
                    double rw = Math.max(1.0D, Math.round(s * frac));
                    canvas.fill(x + (s - rw) * 0.5D, y + row, rw, 1.0D, fill);
                }
                break;
            case UNKNOWN:
                canvas.fill(x + 1.0D, y, s - 2.0D, 1.0D, fill);
                canvas.fill(x + 1.0D, y + s - 1.0D, s - 2.0D, 1.0D, fill);
                canvas.fill(x, y + 1.0D, 1.0D, s - 2.0D, fill);
                canvas.fill(x + s - 1.0D, y + 1.0D, 1.0D, s - 2.0D, fill);
                break;
            case RUNNING:
            case READY:
            default:
                canvas.fill(x + 1.0D, y, s - 2.0D, s, fill);
                canvas.fill(x, y + 1.0D, s, s - 2.0D, fill);
                break;
        }
    }

    public static int frame(UiCanvas2D canvas, UiRect bounds, double border,
                            UiColor center, UiColor light, UiColor dark) {
        if (canvas == null || bounds == null || center == null || light == null || dark == null) {
            throw new IllegalArgumentException("canvas, bounds and colors must not be null");
        }
        double safeBorder = Math.max(1.0D, border);
        UiRect legacyTarget = new UiRect(bounds.getX(), bounds.getY(),
                bounds.getWidth() + 1.0D, bounds.getHeight() + 1.0D);
        UiNineSliceLayout.visitTargets(legacyTarget, safeBorder, safeBorder, safeBorder, safeBorder,
                new UiNineSliceLayout.TargetVisitor() {
                    @Override
                    public void visit(UiNineSliceLayout.Part part, double x, double y,
                                      double width, double height) {
                        canvas.fill(x, y, width, height, color(part, center, light, dark));
                    }
                });
        return SLICE_COUNT;
    }

    private static UiColor color(UiNineSliceLayout.Part part, UiColor center,
                                 UiColor light, UiColor dark) {
        switch (part) {
            case TOP_LEFT:
            case TOP:
            case LEFT:
                return light;
            case CENTER:
                return center;
            default:
                return dark;
        }
    }

    private UiChromeRenderer() {
    }
}
