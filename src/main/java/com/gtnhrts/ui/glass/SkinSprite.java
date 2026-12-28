package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.kit.theme.ClassicColors;
import com.gtnhrts.ui.kit.theme.CozyColors;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.ui.theme.RtsTheme.Palette;
import com.gtnhrts.ui.theme.RtsTheme.UiStyle;

import java.util.Map;

import static com.gtnhrts.ui.glass.StonebornPack.Sheet.*;

/**
 * 所有主题在 128×128 图集上使用同样的 32×32 图块。外部坐标只用于取材质，
 * 控件尺寸、方角、铆钉、凹边和选中角标均来自下方的共用模板。
 */
enum SkinSprite {
    WINDOW(DEMO, 0, 0, 248, 166, 12, 12, CozyTextures.WINDOW),
    BUTTON(WIDGETS, 0, 66, 200, 20, 4, 4, CozyTextures.BUTTON),
    BUTTON_ACTIVE(WIDGETS, 0, 86, 200, 20, 30, 6, CozyTextures.HIGHLIGHT),
    BUTTON_DISABLED(WIDGETS, 0, 46, 200, 20, 30, 6, CozyTextures.DISABLED),
    SELECTOR(WIDGETS, 2, 24, 20, 20, 8, 8, null),
    SLOT(INVENTORY, 7, 83, 18, 18, 1, 1, CozyTextures.SLOT),
    FIELD(INVENTORY, 0, 166, 120, 32, 4, 4, CozyTextures.INPUT),
    PLATE(BEACON, 0, 219, 22, 22, 1, 1, CozyTextures.WINDOW),
    TRACK(BEACON, 44, 219, 22, 22, 1, 1, CozyTextures.SCROLL_TRACK),
    ACCENT(BEACON, 66, 219, 22, 22, 1, 1, CozyTextures.SCROLL_THUMB),
    CHECK(BEACON, 90, 220, 18, 18, 0, 0, null),
    TAB(WIDGETS, 0, 66, 200, 20, 4, 4, CozyTextures.TAB),
    TAB_ACTIVE(WIDGETS, 0, 86, 200, 20, 30, 6, CozyTextures.TAB_ACTIVE);

    static final int ATLAS_SIZE = 128;
    private static final int TILE = 32;
    final StonebornPack.Sheet sheet;
    final Region external, local;
    final CozyTextures cozy;

    SkinSprite(StonebornPack.Sheet sheet, int x, int y, int w, int h, int side, int cap, CozyTextures cozy) {
        this.cozy = cozy;
        this.sheet = sheet;
        external = new Region(256, x, y, w, h, side, cap);
        int edge = side == 0 ? 0 : sheet == DEMO ? 7 : side == 1 ? 3 : 6;
        local = new Region(ATLAS_SIZE, ordinal() % 4 * TILE, ordinal() / 4 * TILE, TILE, TILE, edge, edge);
    }

    /** 九宫格只拉伸中段。空间很小时等量缩减边宽，保留正面的一个像素。 */
    record Region(int size, int x, int y, int w, int h, int side, int cap) {
        int parts() { return side == 0 ? 1 : 3; }

        double at(int edge, double span, double border) {
            int last = parts();
            if (edge == 0) return 0;
            if (edge == last) return span;
            double b = Math.floor(Math.min(border, Math.max(0, (span - 1) / 2)));
            return edge == 1 ? b : span - b;
        }

        double u(int edge) { return (x + at(edge, w, side)) / size; }
        double v(int edge) { return (y + at(edge, h, cap)) / size; }

        // GL_NEAREST 下只需避开公共边界。保留整格的边框宽度，避免缩放后采到相邻的蓝色选中角标。
        private static final double INSET = 1d / 16;
        double minU() { return (x + INSET) / size; }
        double maxU() { return (x + w - INSET) / size; }
        double minV() { return (y + INSET) / size; }
        double maxV() { return (y + h - INSET) / size; }
    }

    void draw(double x, double y, double w, double h) { draw(x, y, w, h, 0xFFFFFFFF); }

    void draw(double x, double y, double w, double h, int tint) {
        LiquidGlassRenderer.drawSkin(this, x, y, w, h, tint);
    }

    static int buttonInk(UiStyle style, boolean enabled) {
        return switch (style) {
            case CLASSIC -> enabled ? ClassicColors.TEXT : ClassicColors.DISABLED_TEXT;
            case STONEBORN -> enabled ? ForgePalette.BUTTON_INK : ForgePalette.DISABLED_TEXT;
            case COZY -> enabled ? CozyColors.BUTTON_INK : CozyColors.DISABLED_TEXT;
            case CLEAR -> enabled ? 0xFF1B2736 : 0xFF748397;
        };
    }

    /** 只定义材质用色。布局与点击区域不进入主题定义。 */
    private record Finish(int shadow, int edge, int trim, int rim, int button, int active, int disabled,
                          int tab, int tabActive, int slot, int handle) {
        static Finish forPalette(UiStyle style, Palette p) {
            return switch (style) {
                case CLASSIC -> new Finish(p.frameOuter(), ClassicColors.EDGE, p.border, p.accent,
                        p.surface, ClassicColors.SELECTED, p.nav, p.surface, ClassicColors.SELECTED, p.input, p.accent);
                case CLEAR -> new Finish(p.border, p.surface, p.border, p.accent, p.surface, p.hover,
                        p.nav, p.bg, p.hover, p.input, p.accent);
                case STONEBORN -> new Finish(p.frameOuter(), ForgePalette.EDGE, p.rivet(), ForgePalette.GOLD_EDGE,
                        ForgePalette.BUTTON, ForgePalette.BUTTON_HOVER, ForgePalette.BUTTON_DISABLED,
                        ForgePalette.BUTTON, ForgePalette.BUTTON_HOVER, ForgePalette.SLOT, ForgePalette.BRASS);
                case COZY -> new Finish(CozyColors.BUTTON_SHADOW, CozyColors.WHITE, CozyColors.LIGHT_BORDER,
                        CozyColors.LAVENDER_EDGE, p.surface, CozyColors.LIGHT_SELECTED, CozyColors.BUTTON_DISABLED,
                        p.nav, CozyColors.LIGHT_SELECTED_HOVER, p.well(), CozyColors.BUTTON_HOVER);
            };
        }
    }

    static int[] atlas(UiStyle style, Palette p, Map<SkinSprite, Surface> textures) {
        int[] pixels = new int[ATLAS_SIZE * ATLAS_SIZE];
        var finish = Finish.forPalette(style, p);
        for (var sprite : values()) sprite.paint(pixels, finish, p, textures.get(sprite));
        return pixels;
    }

    /** 从原图内部取色，去掉原有圆角。纹理仅铺在两像素压边以内，不能改变轮廓或遮盖铆钉。 */
    record Surface(int[] texels, float strength) {
        // 图集只保留每块正面的采样，不常驻原图或重载前的图片。
        static Surface from(int[] argb, int stride, int x, int y, int width, int height, float strength) {
            int side = TILE - 4;
            int[] texels = new int[side * side];
            for (int j = 0; j < side; j++) {
                int v = y + (j * 2 + 1) * height / (2 * side);
                for (int i = 0; i < side; i++) {
                    int u = x + (i * 2 + 1) * width / (2 * side);
                    texels[j * side + i] = argb[v * stride + u];
                }
            }
            return new Surface(texels, strength);
        }

        int sample(int i, int j, int base) {
            int color = texels[j * (TILE - 4) + i];
            return RtsTheme.blendColor(base, color | 0xFF000000, strength * ((color >>> 24) / 255f));
        }
    }

    private void paint(int[] dst, Finish f, Palette p, Surface surface) {
        var r = local;
        if (this == CHECK) {
            for (int i = 0; i < 19; i++) {
                int y = i < 6 ? 15 + i : 21 - (i - 6);
                box(dst, 5 + i, y + 1, 3, 5, f.shadow);
                box(dst, 5 + i, y, 3, 4, p.accentHover);
            }
            return;
        }
        if (this == SELECTOR) {
            for (int x : new int[]{0, TILE - 1}) {
                for (int y : new int[]{0, TILE - 1}) {
                    int left = x == 0 ? 0 : TILE - 6;
                    int top = y == 0 ? 0 : TILE - 6;
                    box(dst, left, y == 0 ? 0 : TILE - 2, 6, 2, p.accent);
                    box(dst, x == 0 ? 0 : TILE - 2, top, 2, 6, p.accent);
                }
            }
            return;
        }
        boolean inset = this == FIELD || this == SLOT || this == TRACK;
        boolean active = this == BUTTON_ACTIVE || this == TAB_ACTIVE;
        int face = switch (this) {
            case WINDOW -> p.bg;
            case PLATE -> p.plateRaised();
            case BUTTON -> f.button;
            case BUTTON_DISABLED -> f.disabled;
            case BUTTON_ACTIVE -> f.active;
            case TAB -> f.tab;
            case TAB_ACTIVE -> f.tabActive;
            case ACCENT -> f.handle;
            case SLOT -> f.slot;
            case FIELD -> p.input;
            default -> p.well();
        };
        int rim = active || this == ACCENT ? f.rim : inset ? p.border : f.edge;
        box(dst, 0, 0, r.w, r.h, f.shadow);
        box(dst, 1, 1, TILE - 2, TILE - 2, inset ? rim : p.nav);
        box(dst, 1, 1, TILE - 3, TILE - 3, inset ? f.shadow : rim);
        if (surface == null) {
            box(dst, 2, 2, TILE - 4, TILE - 4, face);
        } else {
            for (int j = 0; j < TILE - 4; j++) {
                int offset = (local.y + j + 2) * ATLAS_SIZE + local.x + 2;
                for (int i = 0; i < TILE - 4; i++) dst[offset + i] = surface.sample(i, j, face);
            }
        }
        if (this == WINDOW || active) {
            box(dst, 3, 3, TILE - 6, 1, f.trim);
            box(dst, 3, TILE - 4, TILE - 6, 1, f.trim);
            for (int x : new int[]{3, TILE - 6}) {
                for (int y : new int[]{3, TILE - 6}) {
                    box(dst, x, y, 3, 3, f.shadow);
                    box(dst, x, y, 2, 2, rim);
                    box(dst, x, y, 1, 1, p.accentHover);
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
