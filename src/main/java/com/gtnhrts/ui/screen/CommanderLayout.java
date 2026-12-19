package com.gtnhrts.ui.screen;

/** 以指挥台内部的虚拟像素计算布局，NEI 的左右边距由外层预留。 */
record CommanderLayout(int x, int y, int width, int height, int rail) {
    static final int HEADER = 46;
    static final int FOOTER = 48;
    static final int COMPACT_RAIL = 56;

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
