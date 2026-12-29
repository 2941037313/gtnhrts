package com.rtsforeman.legacy.ui.screen;

/**
 * 指挥台与 3D 建造视口的布局计算。
 *
 * <p>严格与原生 GTNH NEI 的居中对称布局算法对齐：
 * <ul>
 *   <li>水平方向始终对称居中（{@code guiLeft = (mcW - xSize) / 2}），让左侧书签栏与右侧物品面板按
 *       {@code (width - xSize) / 2 - 4} 同步自适应缩放，窗口变宽时 NEI 自动收窄，窗口变窄时 NEI 自动展开；</li>
 *   <li>垂直方向为 NEI 原生顶栏（物品分类下拉、左上角工具/存档按钮）与底栏（搜索框、选项、书签按钮、数量栏）
 *       预留上下各 24 MC GUI 像素（保证 {@code mcH - ySize > 40}，绝不触发 NEI 自动隐藏居中搜索框或发生遮挡）。</li>
 * </ul></p>
 */
public record CommanderLayout(int x, int y, int width, int height, int rail) {
    static final int HEADER = 46;
    static final int FOOTER = 48;
    static final int COMPACT_RAIL = 56;

    public static final int DEFAULT_WIDTH_PERCENT = 66;
    public static final int MIN_WIDTH_PERCENT = 44;
    public static final int MAX_WIDTH_PERCENT = 86;
    public static final int NEI_TOP_CLEARANCE_MC = 24;
    public static final int NEI_BOTTOM_CLEARANCE_MC = 24;
    public static final int NEI_MIN_SIDE_MC = 44;

    public record ShellBounds(
            int shellX, int shellY, int shellW, int shellH,
            int guiLeft, int guiTop, int xSize, int ySize) {}

    public static int clampWidthPercent(int percent) {
        return Math.max(MIN_WIDTH_PERCENT, Math.min(MAX_WIDTH_PERCENT, percent));
    }

    public static int widthPercentFromEdgeDrag(int vw, int pointerCssX) {
        int safeVw = Math.max(320, vw);
        double halfW = Math.abs(pointerCssX - safeVw * 0.5);
        int pct = (int) Math.round((halfW * 2.0 / safeVw) * 100.0);
        return clampWidthPercent(pct);
    }

    public static boolean rectIntersects(int ax, int ay, int aw, int ah, int bx, int by, int bw, int bh) {
        if (aw <= 0 || ah <= 0 || bw <= 0 || bh <= 0) return false;
        return ax < bx + bw && ax + aw > bx && ay < by + bh && ay + ah > by;
    }

    /**
     * 计算液态玻璃主指挥台外壳在 Hi-DPI CSS 坐标系与 Minecraft 原生 GUI 坐标系下的同步边界。
     */
    public static ShellBounds computeShellBounds(int vw, int vh, int mcW, int mcH,
                                                 boolean neiActive, int widthPercent, double blend) {
        int safeVw = Math.max(320, vw);
        int safeVh = Math.max(240, vh);
        int safeMcW = Math.max(160, mcW);
        int safeMcH = Math.max(120, mcH);

        // 1. 原生 NEI 停靠几何（blend = 1）：严格对称居中 + 预留上下原生 NEI 顶栏/底栏安全边距
        int topClearMc = safeMcH >= 160 ? NEI_TOP_CLEARANCE_MC : Math.max(14, safeMcH / 7);
        int botClearMc = safeMcH >= 160 ? NEI_BOTTOM_CLEARANCE_MC : Math.max(14, safeMcH / 7);
        if (safeMcH >= 140 && topClearMc + botClearMc < 44) {
            topClearMc = 22;
            botClearMc = 22;
        }
        int dockedMcH = Math.max(80, safeMcH - topClearMc - botClearMc);
        int dockedMcY = (safeMcH - dockedMcH) / 2;

        int minSideMc = safeMcW >= 320 ? NEI_MIN_SIDE_MC : Math.max(22, safeMcW / 8);
        int minSideCss = toCss(minSideMc, safeVw, safeMcW);
        int maxDockedCssW = Math.min(1140, Math.max(320, safeVw - minSideCss * 2));
        int minDockedCssW = Math.min(maxDockedCssW, 560);
        int pct = clampWidthPercent(widthPercent);
        int desiredCssW = (int) Math.round(safeVw * (pct / 100.0));
        int clampedCssW = Math.max(minDockedCssW, Math.min(maxDockedCssW, desiredCssW));

        int maxDockedMcW = Math.max(120, safeMcW - minSideMc * 2);
        int dockedMcW = Math.max(120, Math.min(maxDockedMcW, toMc(clampedCssW, safeMcW, safeVw)));
        if (((safeMcW - dockedMcW) & 1) != 0 && dockedMcW > 120) {
            dockedMcW--;
        }
        int dockedMcX = (safeMcW - dockedMcW) / 2;

        int dockedX = toCss(dockedMcX, safeVw, safeMcW);
        int dockedW = Math.max(240, toCss(dockedMcX + dockedMcW, safeVw, safeMcW) - dockedX);
        int dockedY = toCss(dockedMcY, safeVh, safeMcH);
        int dockedH = Math.max(240, toCss(dockedMcY + dockedMcH, safeVh, safeMcH) - dockedY);

        // 2. NEI 隐藏时的居中全幅工作室几何（blend = 0）
        int spacing = 16;
        int fullW = Math.min(1180, Math.max(560, safeVw - spacing * 2));
        int fullH = Math.max(440, safeVh - spacing * 2);
        int fullX = Math.max(spacing, (safeVw - fullW) / 2);
        int fullY = Math.max(spacing, (safeVh - fullH) / 2);
        int fullMcW = Math.max(120, Math.min(safeMcW - 8, toMc(fullW, safeMcW, safeVw)));
        int fullMcH = Math.max(80, Math.min(safeMcH - 8, toMc(fullH, safeMcH, safeVh)));
        int fullMcX = (safeMcW - fullMcW) / 2;
        int fullMcY = (safeMcH - fullMcH) / 2;

        // 3. 在全幅与停靠态间平滑过渡渲染坐标，同时立即将目标 GuiContainer 边界同步给 NEI
        double b = Math.max(0.0, Math.min(1.0, blend));
        int shellX = (int) Math.round(fullX + (dockedX - fullX) * b);
        int shellY = (int) Math.round(fullY + (dockedY - fullY) * b);
        int shellW = (int) Math.round(fullW + (dockedW - fullW) * b);
        int shellH = (int) Math.round(fullH + (dockedH - fullH) * b);

        int guiLeft = neiActive ? dockedMcX : fullMcX;
        int guiTop = neiActive ? dockedMcY : fullMcY;
        int xSize = neiActive ? dockedMcW : fullMcW;
        int ySize = neiActive ? dockedMcH : fullMcH;
        return new ShellBounds(shellX, shellY, shellW, shellH, guiLeft, guiTop, xSize, ySize);
    }

    /**
     * 计算 3D 俯视建造视口与原生 NEI 对齐后的 {@code GuiContainer} 边界。
     */
    public static ShellBounds computeBuilderViewport(int vw, int vh, int mcW, int mcH,
                                                     boolean neiActive, int widthPercent) {
        int safeVw = Math.max(320, vw);
        int safeVh = Math.max(240, vh);
        int safeMcW = Math.max(160, mcW);
        int safeMcH = Math.max(120, mcH);
        if (!neiActive) {
            int guiLeft = 4;
            int guiTop = 4;
            int xSize = Math.max(120, safeMcW - 8);
            int ySize = Math.max(80, safeMcH - 8);
            return new ShellBounds(
                    toCss(guiLeft, safeVw, safeMcW),
                    toCss(guiTop, safeVh, safeMcH),
                    Math.max(240, toCss(guiLeft + xSize, safeVw, safeMcW) - toCss(guiLeft, safeVw, safeMcW)),
                    Math.max(240, toCss(guiTop + ySize, safeVh, safeMcH) - toCss(guiTop, safeVh, safeMcH)),
                    guiLeft, guiTop, xSize, ySize);
        }
        return computeShellBounds(safeVw, safeVh, safeMcW, safeMcH, true, widthPercent, 1.0);
    }

    private static int toCss(int mcVal, int cssTotal, int mcTotal) {
        return (int) Math.round(mcVal * ((double) cssTotal / Math.max(1, mcTotal)));
    }

    private static int toMc(int cssVal, int mcTotal, int cssTotal) {
        return (int) Math.round(cssVal * ((double) mcTotal / Math.max(1, cssTotal)));
    }

    static int railWidth(int width, boolean collapsed) {
        return collapsed || width < 736 ? COMPACT_RAIL : Math.min(164, width - 580);
    }

    int footerY() { return y + height - FOOTER; }
    int bodyHeight() { return height - HEADER - FOOTER; }
    int pageX() { return x + rail + inset(); }
    int pageY() { return y + HEADER + 12; }
    int pageWidth() { return width - rail - 7 - inset() * 2; }
    int pageHeight() { return bodyHeight() - 22; }
    private int inset() { return width - rail < 720 ? 12 : 18; }

    static int navStep(int height, int count) {
        return Math.min(44, (height - HEADER - FOOTER - 22) / count);
    }
}
