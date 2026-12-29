package com.rtsforeman.ui.hud;

/**
 * Geometry and copy constants for the cursor-camera HUD.
 *
 * <p>Every number is in GUI-scaled pixels (the space of {@code ScaledResolution}); nothing here
 * assumes a fixed 1920x1080 backbuffer. Narrow screens stack controls beside the inventory.</p>
 */
public final class HudLayout {

    private HudLayout() {}

    static int cell(int w, int h) {
        return w < 350 || h < 270 ? 14 : 18;
    }

    static int inventoryTop(int w, int h) {
        return h - (w < 560 ? 52 : 6) - (20 + 4 * cell(w, h));
    }

    static boolean stacked(int w) {
        return w < 632;
    }

    /** Height of one vanilla font line; used to vertically centre labels inside bars/buttons. */
    public static final int TEXT_HEIGHT = 8;

    // ---- bottom-left circular map stub ---------------------------------------------------------

    /** Gap between the left screen edge and the map's bounding square. */
    public static final int MAP_MARGIN_LEFT = 16;
    /** Gap between the bottom screen edge and the map's bounding square. */
    public static final int MAP_MARGIN_BOTTOM = 32;
    public static final int MAP_RADIUS_MIN = 24;
    public static final int MAP_RADIUS_MAX = 42;
    /** The radius follows the scaled screen height (old placeholder: {@code height / 5}). */
    public static final int MAP_RADIUS_HEIGHT_DIVISOR = 5;
    public static final int MAP_SEGMENTS = 48;
    /** How far the border ring extends outside the disc, in GUI pixels. */
    public static final int MAP_RING_OUTSET = 2;
    /** Inset of the lighter inner disc. */
    public static final int MAP_INNER_INSET = 2;
    /** Inset of the graticule cross ends from the disc edge. */
    public static final int MAP_GRATICULE_INSET = 6;
    public static final int MAP_GRATICULE_COLOR = 0x5571C7D0;
    /** Y offsets of the two centred labels, relative to the disc centre. */
    public static final int MAP_TITLE_Y = -9;
    public static final int MAP_SUBTITLE_Y = 1;
    public static final String MAP_TITLE = "地图";
    public static final String MAP_SUBTITLE = "占位";

    /** Radius of the bottom-left map stub for a scaled screen height. */
    public static int mapRadius(int screenHeight) {
        return Math.min(MAP_RADIUS_MAX, Math.max(MAP_RADIUS_MIN, screenHeight / MAP_RADIUS_HEIGHT_DIVISOR));
    }

    /** Left edge of the map's bounding square. */
    public static int mapLeft() {
        return MAP_MARGIN_LEFT;
    }

    /** Top edge of the map's bounding square. */
    public static int mapTop(int screenHeight, int radius) {
        return screenHeight - MAP_MARGIN_BOTTOM - radius * 2;
    }

    // ---- right-side planner stub ---------------------------------------------------------------

    public static final int PANEL_WIDTH = 112;
    public static final int PANEL_HEIGHT = 116;
    public static final int PANEL_MARGIN_RIGHT = 12;
    public static final int PANEL_MIN_LEFT = 4;
    public static final int PANEL_MIN_TOP = 10;
    public static final int PANEL_BOTTOM_GAP = 70;

    /** Text offsets relative to the panel's top-left corner. */
    public static final int PANEL_TITLE_X = 9;
    public static final int PANEL_TITLE_Y = 8;
    public static final int PANEL_SUBTITLE_X = 9;
    public static final int PANEL_SUBTITLE_Y = 21;
    public static final int PANEL_ROW_X = 10;
    public static final int PANEL_ROW_Y = 40;
    public static final int PANEL_ROW_STEP = 16;
    /** Distance from the panel's right edge to the right edge of the "—" value. */
    public static final int PANEL_DASH_RIGHT_INSET = 18;
    public static final int PANEL_FOOTER_X = 9;
    public static final int PANEL_FOOTER_BOTTOM_INSET = 14;
    /** Old placeholder value for the "—" row values; not part of {@code UiTheme}. */
    public static final int PANEL_DASH_COLOR = 0xFF8FB8BD;

    public static final String PANEL_TITLE = "规划面板";
    public static final String PANEL_SUBTITLE = "占位 · 无逻辑";
    public static final String PANEL_ROW_WORK_ORDER = "工单";
    public static final String PANEL_ROW_STATION = "站点";
    public static final String PANEL_ROW_QUEUE = "队列";
    public static final String PANEL_EMPTY_VALUE = "—";
    public static final String PANEL_FOOTER = "RTS Foreman · UI stub";

    /** Left edge of the right-side panel (old: {@code max(4, width - 112 - 12)}). */
    public static int panelLeft(int screenWidth) {
        return Math.max(PANEL_MIN_LEFT, screenWidth - PANEL_WIDTH - PANEL_MARGIN_RIGHT);
    }

    /**
     * Top edge of the right-side panel (old: vertically centred, clamped between the top margin
     * and a bottom gap of {@link #PANEL_BOTTOM_GAP}).
     */
    public static int panelTop(int screenHeight) {
        return Math.max(
            PANEL_MIN_TOP,
            Math.min(screenHeight - PANEL_HEIGHT - PANEL_BOTTOM_GAP, screenHeight / 2 - PANEL_HEIGHT / 2));
    }

    // ---- bottom-centre hint bar ----------------------------------------------------------------

    public static final int HINT_HEIGHT = 16;
    public static final int HINT_PADDING_X = 10;
    /**
     * Bottom offset; aligned with the map's bottom margin. The vanilla experience bar starts at
     * {@code height - 29} and the hotbar at {@code height - 22}, so this leaves a 3px gap above
     * them and never covers vanilla HUD elements.
     */
    public static final int HINT_BOTTOM_OFFSET = 32;
    public static final int HINT_MIN_WIDTH = 120;
    /** Used only when the font renderer is unavailable (e.g. very early/late lifecycle). */
    public static final int HINT_FALLBACK_TEXT_WIDTH = 160;
    public static final String HINT_TEXT = "中键拖动旋转 · 滚轮缩放 · 右键行走";

    // ---- top-right "UI 预览" button ------------------------------------------------------------

    public static final int CORNER_WIDTH = 54;
    public static final int CORNER_HEIGHT = 16;
    public static final int CORNER_MARGIN_RIGHT = 12;
    public static final int CORNER_MARGIN_TOP = 10;
    public static final String CORNER_LABEL = "UI 预览";

    // ---- cursor marker -------------------------------------------------------------------------

    /** Side length of the square cursor-marker box (ring + centre plus). */
    public static final int CURSOR_SIZE = 9;
    /** Offset from the pointer to the top-left corner of the marker box. */
    public static final int CURSOR_HALF = CURSOR_SIZE / 2;
}
