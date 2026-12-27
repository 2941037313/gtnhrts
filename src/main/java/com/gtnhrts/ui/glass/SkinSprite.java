package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.kit.theme.ForgePalette;

import static com.gtnhrts.ui.glass.StonebornPack.Sheet.*;

/**
 * 1.7.10 原版资源坐标。这里只记录取样区域，运行时由游戏加载玩家启用的资源包。
 * 本地绘制的备用图在另一张图集，拥有独立的边宽和角饰。
 */
enum SkinSprite {
    WINDOW(DEMO, 0, 0, 248, 166, 12, 12),
    BUTTON(WIDGETS, 0, 66, 200, 20, 4, 4),
    BUTTON_ACTIVE(WIDGETS, 0, 86, 200, 20, 30, 6),
    BUTTON_DISABLED(WIDGETS, 0, 46, 200, 20, 30, 6),
    SELECTOR(WIDGETS, 2, 24, 20, 20, 8, 8),
    SLOT(INVENTORY, 7, 83, 18, 18, 1, 1),
    FIELD(INVENTORY, 0, 166, 120, 32, 4, 4),
    PLATE(BEACON, 0, 219, 22, 22, 1, 1),
    WELL(BEACON, 22, 219, 22, 22, 1, 1),
    TRACK(BEACON, 44, 219, 22, 22, 1, 1),
    GOLD(BEACON, 66, 219, 22, 22, 1, 1),
    CHECK(BEACON, 90, 220, 18, 18, 0, 0);

    static final int ATLAS_SIZE = 128;
    private static final int TILE = 32;
    final StonebornPack.Sheet sheet;
    final Region external, local;

    SkinSprite(StonebornPack.Sheet sheet, int x, int y, int w, int h, int side, int cap) {
        this.sheet = sheet;
        external = new Region(256, x, y, w, h, side, cap, sheet == DEMO);
        int edge = side == 0 ? 0 : sheet == DEMO ? 7 : side == 1 ? 3 : 6;
        local = new Region(ATLAS_SIZE, ordinal() % 4 * TILE, ordinal() / 4 * TILE, TILE, TILE, edge, edge, false);
    }

    /** 带四边中段雕花的窗框只拉伸空白段。普通九宫格使用同一组源点与目标点。 */
    record Region(int size, int x, int y, int w, int h, int side, int cap, boolean medallion) {
        int parts() { return side == 0 ? 1 : medallion ? 5 : 3; }

        double at(int edge, double span, double border) {
            int last = parts();
            if (edge == 0) return 0;
            if (edge == last) return span;
            double b = Math.floor(Math.min(border, Math.max(0, (span - 1) / (last - 1))));
            if (edge == 1) return b;
            if (edge == last - 1) return span - b;
            return Math.floor(span / 2) + (edge == 2 ? -b : b);
        }

        double u(int edge) { return (x + at(edge, w, side)) / size; }
        double v(int edge) { return (y + at(edge, h, cap)) / size; }
    }

    void draw(double x, double y, double w, double h) { draw(x, y, w, h, 0xFFFFFFFF); }

    void draw(double x, double y, double w, double h, int tint) {
        LiquidGlassRenderer.drawSkin(this, x, y, w, h, tint);
    }

    /** 独立绘制的铁板、铜条与铆钉。只写本模组的内存图集，未启用资源包也能正常使用。 */
    static int[] fallbackAtlas() {
        int[] pixels = new int[ATLAS_SIZE * ATLAS_SIZE];
        for (var sprite : values()) sprite.paint(pixels);
        return pixels;
    }

    private void paint(int[] dst) {
        var r = local;
        if (this == CHECK) {
            for (int i = 0; i < 19; i++) {
                int y = i < 6 ? 15 + i : 21 - (i - 6);
                box(dst, 5 + i, y + 1, 3, 5, ForgePalette.SHADOW);
                box(dst, 5 + i, y, 3, 4, ForgePalette.GOLD_HOVER);
            }
            return;
        }
        if (this == SELECTOR) {
            for (int x : new int[]{0, TILE - 1}) {
                for (int y : new int[]{0, TILE - 1}) {
                    int left = x == 0 ? 0 : TILE - 6;
                    int top = y == 0 ? 0 : TILE - 6;
                    box(dst, left, y == 0 ? 0 : TILE - 2, 6, 2, ForgePalette.GOLD);
                    box(dst, x == 0 ? 0 : TILE - 2, top, 2, 6, ForgePalette.GOLD);
                }
            }
            return;
        }
        boolean inset = this == FIELD || this == WELL || this == SLOT || this == TRACK;
        boolean lit = this == BUTTON_ACTIVE || this == GOLD;
        int face = switch (this) {
            case WINDOW -> ForgePalette.BACKGROUND;
            case PLATE -> ForgePalette.RAISED;
            case BUTTON -> ForgePalette.BUTTON;
            case BUTTON_DISABLED -> ForgePalette.BUTTON_DISABLED;
            case BUTTON_ACTIVE -> ForgePalette.BUTTON_HOVER;
            case GOLD -> ForgePalette.BRASS;
            case SLOT -> ForgePalette.SLOT;
            case FIELD -> ForgePalette.INPUT;
            default -> ForgePalette.WELL;
        };
        int rim = lit ? ForgePalette.GOLD_EDGE : inset ? ForgePalette.BORDER : ForgePalette.EDGE;
        box(dst, 0, 0, r.w, r.h, ForgePalette.SHADOW);
        box(dst, 1, 1, TILE - 2, TILE - 2, inset ? rim : ForgePalette.TITLE);
        box(dst, 1, 1, TILE - 3, TILE - 3, inset ? ForgePalette.SHADOW : rim);
        box(dst, 2, 2, TILE - 4, TILE - 4, face);
        if (this == WINDOW || this == BUTTON_ACTIVE) {
            box(dst, 3, 3, TILE - 6, 1, ForgePalette.BRONZE);
            box(dst, 3, TILE - 4, TILE - 6, 1, ForgePalette.BRONZE);
            for (int x : new int[]{3, TILE - 6}) {
                for (int y : new int[]{3, TILE - 6}) {
                    box(dst, x, y, 3, 3, ForgePalette.SHADOW);
                    box(dst, x, y, 2, 2, rim);
                    box(dst, x, y, 1, 1, ForgePalette.GOLD_HOVER);
                }
            }
        }
    }

    private void box(int[] dst, int x, int y, int w, int h, int argb) {
        for (int j = 0; j < h; j++) {
            int offset = (local.y + y + j) * ATLAS_SIZE + local.x + x;
            java.util.Arrays.fill(dst, offset, offset + w, argb);
        }
    }
}
