package com.gtnhrts.ui.island;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.ui.glass.AngelicaHudHook;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiPlayerInfo;
import net.minecraft.client.network.NetHandlerPlayClient;

import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * Pixel-faithful standalone MuoniumPlayer v2.7.1-gtnh.3 Dynamic Island rendered in Hi-DPI CSS pixels
 * ({@link UiScaleFrame}) with {@link RtsTrueTypeFont}, {@link RtsIcons}, and verbatim optical Liquid Glass.
 *
 * <p>Active automatically when MuoniumPlayer is NOT installed; yields completely when
 * {@link MuoniumIslandBridge#isMuoniumIslandActive()} is true so there are never duplicate islands.</p>
 */
public final class RtsDynamicIsland {

    public static final int STYLE_PILL = 0;
    public static final int STYLE_COMPACT = 2;
    public static final int STYLE_LIQUID_GLASS = 6;
    public static final int STYLE_BOUNCE = 7;
    public static final int STYLE_MUSIC_CAPSULE = 8;

    // Exact MuoniumPlayer MusicCardLayout dimensions in CSS px
    private static final double CARD_W = 348.0;
    private static final double CARD_H = 156.0;
    private static final double CARD_R = 28.0;
    private static final double TOP_MARGIN = 10.0;

    // Exact MuoniumPlayer health colors (DownloadDynamicIsland.java lines 3232-3237)
    private static final int COL_GOOD = 0xFF99FFBD;
    private static final int COL_NEUTRAL = 0xFFF5F7FF;
    private static final int COL_WARN = 0xFFFFD478;
    private static final int COL_BAD = 0xFFFF878C;
    private static final int COL_MUTED = 0xFF9AA9C4;

    private static final RtsDynamicIsland INSTANCE = new RtsDynamicIsland();
    private static final SimpleDateFormat CLOCK_FMT = new SimpleDateFormat("HH:mm");

    // Exact MuoniumPlayer DownloadDynamicIsland player-transition absorb constants
    private static final long PLAYER_ABSORB_FEEDBACK_MS = 260L;

    // Smooth critically-damped visual bounds (in CSS virtual pixels)
    private double curW = 248.0;
    private double curH = 38.0;
    private boolean boundsInitialized;
    private long lastFrameNs;
    private int lastModeSignature = Integer.MIN_VALUE;
    private double latchedTaskWidth;
    private double lastX;
    private double lastY;
    private double lastW;
    private double lastH;
    private double lastR = 19.0;
    private boolean hasLiveBounds;
    private boolean expanded;

    // Verbatim DownloadDynamicIsland player surface handoff + absorb impact state
    private boolean playerSurfaceTransition;
    private boolean playerAbsorbImpact;
    private long playerAbsorbStartedAt;

    // 250ms throttled telemetry cache (pre-formatted strings so render passes do zero per-frame formatting)
    private long lastSampleMs;
    private String lastSampleLang = "";
    private int cachedFps = 60;
    private String cachedFpsStr = "60";
    private int cachedPing = -1;
    private String cachedPingStr = "--";
    private String cachedClock = "12:00";
    private String cachedFootLeft = "60 FPS · -- ms · 12:00";
    private String cachedKeybindFooter = "";
    private com.gtnhrts.api.ui.ProjectionUiApi.ProjectionStatusSnapshot cachedProjStatus;
    private MuoniumIslandBridge.RtsSummarySnapshot cachedSummary =
            new MuoniumIslandBridge.RtsSummarySnapshot(
                    RtsI18n.zhEn("GTNH-RTS 就绪", "GTNH-RTS Ready"),
                    RtsI18n.zhEn("[G] 3D · [B] 控制台", "[G] 3D · [B] Console"),
                    RtsI18n.zhEn("GTNH-RTS 就绪", "GTNH-RTS Ready"),
                    RtsI18n.zhEn("[G] 3D · [B] 控制台", "[G] 3D · [B] Console"),
                    MuoniumIslandBridge.RtsSummarySnapshot.MODE_IDLE, false, 0.0);
    private String[] cachedRts = new String[] {
            RtsI18n.zhEn("GTNH-RTS 就绪", "GTNH-RTS Ready"),
            RtsI18n.zhEn("[G] 3D · [B] 控制台", "[G] 3D · [B] Console")
    };
    private double cachedProgress = 0.0;
    private boolean cachedRunning = false;
    private boolean cachedPaused = false;

    // Priority notice slot with smooth 140ms fade-in/out
    private String noticeTitle = "";
    private String noticeValue = "";
    private String noticeTone = "info";
    private long noticeStartedAt;
    private long noticeExpiresAt;

    private static Field debugFpsField;
    private static boolean debugFpsSearched;
    public static volatile long lastDrawNs = 0L;

    private RtsDynamicIsland() {}

    public static RtsDynamicIsland get() {
        return INSTANCE;
    }

    public static String styleName(int styleId) {
        return MuoniumIslandBridge.styleName(styleId);
    }

    public boolean isExpanded() {
        return expanded;
    }

    public void setExpanded(boolean exp) {
        this.expanded = exp;
    }

    /** Verbatim DownloadDynamicIsland.absorbWave(phase): sin(pi*p) * (1 - p). */
    private static double absorbWave(double phase) {
        double clamped = Math.max(0.0, Math.min(1.0, phase));
        return Math.sin(Math.PI * clamped) * (1.0 - clamped);
    }

    /** Called when LiquidCommanderScreen begins unfolding from the Dynamic Island. */
    public void beginPlayerSurfaceTransition() {
        playerSurfaceTransition = true;
        playerAbsorbImpact = false;
        playerAbsorbStartedAt = 0L;
        expanded = false;
    }

    /** Keeps the real HUD Dynamic Island retracted while LiquidCommanderScreen remains open. */
    public void keepPlayerSurfaceHidden() {
        playerSurfaceTransition = true;
        expanded = false;
    }

    /** Opening transition settled into OPEN; real island stays hidden while Commander screen is open. */
    public void finishPlayerSurfaceTransition() {
        playerAbsorbImpact = false;
        playerAbsorbStartedAt = 0L;
        expanded = false;
    }

    /** Called when LiquidCommanderScreen starts folding back into the compact Dynamic Island capsule. */
    public void preparePlayerAbsorb() {
        playerSurfaceTransition = true;
        playerAbsorbImpact = false;
        playerAbsorbStartedAt = 0L;
        expanded = false;
    }

    /** Called on the exact edge the closing window lands on the compact Dynamic Island capsule. */
    public void beginPlayerAbsorbImpact() {
        playerSurfaceTransition = false;
        playerAbsorbImpact = true;
        playerAbsorbStartedAt = System.currentTimeMillis();
        expanded = false;
    }

    /** Called when an external screen switch interrupts the transition without absorbing back. */
    public void cancelPlayerSurfaceTransition() {
        playerSurfaceTransition = false;
        playerAbsorbImpact = false;
        playerAbsorbStartedAt = 0L;
    }

    /** Returns live island (or expanded card) anchor bounds {@code [x, y, w, h, r]} in CSS virtual px. */
    public double[] getLiveAnchorBounds(double screenW) {
        if (hasLiveBounds && lastW > 16.0 && lastH > 12.0) {
            return new double[] { lastX, lastY, lastW, lastH, lastR };
        }
        return getCompactAnchorBounds(screenW);
    }

    /** Returns compact top-center Dynamic Island anchor bounds {@code [x, y, w, h, r]} in CSS virtual px. */
    public double[] getCompactAnchorBounds(double screenW) {
        int style = RtsConfig.uiIslandStyle;
        double h = collapsedHeightForStyle(style);
        double rawW = (hasLiveBounds && !expanded) ? lastW : computeStableCollapsedWidth(style, false);
        double w = clampIslandWidth(rawW, screenW);
        double r = h * 0.5;
        double x = Math.max(8.0, (screenW - w) * 0.5);
        return new double[] { x, TOP_MARGIN, w, h, r };
    }

    public void publishNotice(String title, String value, String tone, long durationMs) {
        long now = System.currentTimeMillis();
        this.noticeTitle = title != null ? title : "";
        this.noticeValue = value != null ? value : "";
        this.noticeTone = tone != null ? tone : "info";
        this.noticeStartedAt = now;
        this.noticeExpiresAt = now + Math.max(800L, durationMs);
    }

    public String getNoticeTone() {
        return noticeTone;
    }

    public boolean hasActiveNotice(long nowMs) {
        return noticeExpiresAt > nowMs && !noticeTitle.isEmpty();
    }

    public void renderHud(Minecraft mc, boolean inGuiScreen) {
        if (mc == null || mc.thePlayer == null || !RtsConfig.showHud) {
            lastDrawNs = 0L;
            return;
        }
        if (mc.gameSettings.showDebugInfo) return;
        // Retract/hide Dynamic Island while main console or 3D Builder owns the surface (zero top-bar overlap!)
        if (playerSurfaceTransition
                || mc.currentScreen instanceof com.gtnhrts.ui.screen.LiquidCommanderScreen
                || mc.currentScreen instanceof com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen) {
            lastDrawNs = 0L;
            return;
        }
        if (MuoniumIslandBridge.isMuoniumIslandActive()) {
            lastDrawNs = 0L;
            return;
        }

        long t0 = System.nanoTime();
        double dtSec = lastFrameNs == 0L ? (1.0 / 60.0) : Math.max(0.0005, (t0 - lastFrameNs) / 1_000_000_000.0);
        lastFrameNs = t0;
        double lerpFactor = Layout.computeLerpFactor(dtSec);

        boolean ownFrame = !UiScaleFrame.isActive();
        if (ownFrame) {
            UiScaleFrame.begin(mc);
        }
        try {
            double sw = UiScaleFrame.width();
            long now = System.currentTimeMillis();
            String activeLang = RtsI18n.activeLanguageCode();
            if (now - lastSampleMs >= 250L || !activeLang.equals(lastSampleLang)) {
                lastSampleLang = activeLang;
                sampleTelemetry(mc, now);
                lastSampleMs = now;
            }
            boolean hasNotice = noticeExpiresAt > now && !noticeTitle.isEmpty();
            float noticeAlpha = hasNotice ? Layout.computeNoticeAlpha(now, noticeStartedAt, noticeExpiresAt) : 0.0f;
            if (!hasNotice && noticeExpiresAt > 0L) {
                noticeExpiresAt = 0L;
                noticeStartedAt = 0L;
            }

            // CRITICAL: Only capture live 3D world when rendering directly on HUD!
            // Inside LiquidCommanderScreen (inGuiScreen == true), the screen already captured the pure 3D world
            // BEFORE drawing its glass shell — recapturing here would sample the dark shell into rawFbo!
            if (!inGuiScreen) {
                LiquidGlassRenderer.captureBackdropIfNeeded(mc, true);
            }

            int style = RtsConfig.uiIslandStyle;
            boolean taskPinned = cachedSummary.taskActive || MuoniumIslandBridge.isTaskRunningOrPaused();
            MuoniumIslandBridge.RotationPage page = MuoniumIslandBridge.currentActivePage(now, false, taskPinned);

            double targetW;
            double targetH;
            double targetR;
            if (expanded) {
                targetW = clampIslandWidth(CARD_W, sw);
                targetH = CARD_H;
                targetR = CARD_R;
            } else {
                targetH = collapsedHeightForStyle(style);
                targetR = targetH * 0.5;
                targetW = clampIslandWidth(computeStableCollapsedWidth(style, hasNotice), sw);
            }

            if (!boundsInitialized) {
                curW = targetW;
                curH = targetH;
                boundsInitialized = true;
            } else {
                curW += (targetW - curW) * lerpFactor;
                curH += (targetH - curH) * lerpFactor;
                if (Math.abs(targetW - curW) < 0.35) curW = targetW;
                if (Math.abs(targetH - curH) < 0.35) curH = targetH;
            }

            double drawW = clampIslandWidth(curW, sw);
            double drawH = curH;
            double drawR = expanded ? Math.min(targetR, Math.min(drawW, drawH) * 0.5) : (drawH * 0.5);
            double absorbGlow = 0.0;
            if (playerAbsorbImpact && playerAbsorbStartedAt > 0L) {
                long elapsed = now - playerAbsorbStartedAt;
                if (elapsed >= PLAYER_ABSORB_FEEDBACK_MS) {
                    playerAbsorbImpact = false;
                    playerAbsorbStartedAt = 0L;
                } else {
                    double phase = elapsed / (double) PLAYER_ABSORB_FEEDBACK_MS;
                    double wave = absorbWave(phase);
                    drawW = clampIslandWidth(drawW * (1.0 + 0.28 * wave), sw);
                    drawH *= 1.0 - 0.36 * wave;
                    drawR = Math.min(drawR, Math.min(drawW, drawH) * 0.5);
                    absorbGlow = (1.0 - phase) * (0.28 + 0.72 * Math.min(1.0, Math.abs(wave) * 1.8));
                }
            }

            double x = Math.max(8.0, (sw - drawW) * 0.5);
            double y = TOP_MARGIN;
            lastX = x;
            lastY = y;
            lastW = drawW;
            lastH = drawH;
            lastR = drawR;
            hasLiveBounds = true;

            if (expanded) {
                renderExpandedCard(mc, x, y, drawW, drawH, drawR, hasNotice, noticeAlpha);
            } else {
                renderCollapsedPill(style, page, hasNotice, noticeAlpha, x, y, drawW, drawH, drawR);
                if (absorbGlow > 0.01) {
                    int rimAlpha = Math.max(0, Math.min(255, (int) Math.round(absorbGlow * 96.0)));
                    int rimCol = (rimAlpha << 24) | 0xFFFFFF;
                    LiquidGlassRenderer.drawSdfPanel(x - 0.5, y - 0.5, drawW + 1.0, drawH + 1.0,
                            drawR + 0.5, 0, 0, rimCol, 1.15f, 0f, 0f, 0f, 0f, -1f);
                }
            }
        } finally {
            if (ownFrame) {
                UiScaleFrame.end();
            }
            lastDrawNs = System.nanoTime() - t0;
        }
    }

    /** Pure-Java headless-safe Dynamic Island geometry &amp; stable-width helpers (zero {@code net.minecraft.*} references). */
    public static final class Layout {
        public static final float FONT_BOLD_SIZE = 12.5f;
        public static final float FONT_SUB_SIZE = 11.5f;
        public static final float FONT_UNIT_SIZE = 10.0f;

        public static final double RTS_TITLE_SUB_GAP = 8.0;
        public static final double STATUS_VAL_UNIT_GAP = 3.5;
        public static final double STATUS_SEP_ADVANCE = 17.0;
        public static final double PILL_EXTRA_PAD = 10.0;

        public static final double MIN_COLLAPSED_WIDTH = 188.0;
        public static final double MIN_RTS_WIDTH = 220.0;
        public static final double MAX_STATUS_WIDTH = 420.0;
        public static final double MAX_NOTICE_WIDTH = 460.0;
        public static final double MAX_RTS_WIDTH = 540.0;
        public static final long NOTICE_FADE_MS = 140L;

        private Layout() {}

        /** Frame-rate-independent exponential smoothing factor {@code 1 - exp(-min(0.1, dtSec) * 16.5)}. */
        public static double computeLerpFactor(double dtSec) {
            double clamped = Math.max(0.0, Math.min(0.1, dtSec));
            return 1.0 - Math.exp(-clamped * 16.5);
        }

        /** Smooth 140ms fade-in and fade-out opacity for priority Dynamic Island notices. */
        public static float computeNoticeAlpha(long nowMs, long startedAtMs, long expiresAtMs) {
            if (expiresAtMs <= 0L || nowMs >= expiresAtMs) return 0.0f;
            float fadeIn = startedAtMs <= 0L ? 1.0f : Math.min(1.0f, Math.max(0.0f, (nowMs - startedAtMs) / (float) NOTICE_FADE_MS));
            float fadeOut = Math.min(1.0f, Math.max(0.0f, (expiresAtMs - nowMs) / (float) NOTICE_FADE_MS));
            return Math.min(fadeIn, fadeOut);
        }

        public static double clampIslandWidth(double desiredW, double screenW) {
            double maxAvail = Math.max(150.0, screenW - 24.0);
            return Math.max(150.0, Math.min(desiredW, maxAvail));
        }

        public static double expandedCtrlX(double x, double w, int slotIdx) {
            double[] fracs = { 0.1207, 0.3103, 0.5000, 0.6897, 0.8793 };
            int idx = Math.max(0, Math.min(fracs.length - 1, slotIdx));
            return x + w * fracs[idx];
        }

        public static double collapsedHeightForStyle(int style) {
            switch (style) {
                case STYLE_LIQUID_GLASS: return 38.0;
                case STYLE_PILL: return 34.0;
                case STYLE_COMPACT: return 30.0;
                case STYLE_BOUNCE: return 28.0;
                case STYLE_MUSIC_CAPSULE: return 30.0;
                default: return 38.0;
            }
        }

        public static double pillTextLeftOffset(int style) {
            return pillTextLeftOffset(style, collapsedHeightForStyle(style));
        }

        public static double pillTextLeftOffset(int style, double h) {
            double plateD = style == STYLE_COMPACT ? 20.0 : 24.0;
            return (h - plateD) * 0.5 + 1.0 + plateD + 10.0;
        }

        public static double pillTextRightMargin(int style) {
            return style == STYLE_MUSIC_CAPSULE ? 36.0 : 16.0;
        }

        /** Horizontal text area width inside a collapsed capsule of width {@code pillW} for {@code style}. */
        public static double pillTextAvailableWidth(int style, double pillW) {
            return Math.max(40.0, pillW - pillTextLeftOffset(style) - pillTextRightMargin(style));
        }

        /** Exact horizontal advance width of an RTS_QUEUE title + optional subtitle line. */
        public static double computeRtsContentWidth(String title, String sub) {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(FONT_SUB_SIZE);
            String safeTitle = title != null ? title : "GTNH-RTS";
            String safeSub = sub != null ? sub : "";
            double tw = fBold.width(safeTitle);
            if (!safeSub.isEmpty()) {
                tw += RTS_TITLE_SUB_GAP + fReg.width("· ") + fReg.width(safeSub);
            }
            return tw;
        }

        public static double computeRtsPillWidth(int style, String title, String sub) {
            double h = collapsedHeightForStyle(style);
            double leftOff = pillTextLeftOffset(style, h);
            double rightPad = pillTextRightMargin(style);
            double tw = computeRtsContentWidth(title, sub);
            return Math.max(MIN_RTS_WIDTH, Math.min(MAX_RTS_WIDTH,
                    Math.ceil(leftOff + tw + rightPad + PILL_EXTRA_PAD)));
        }

        private static final String[] TRIPLE_DIGITS = { "000", "111", "222", "333", "444", "555", "666", "777", "888", "999" };
        private static final String[] QUAD_CLOCKS = { "00:00", "11:11", "22:22", "33:33", "44:44", "55:55", "66:66", "77:77", "88:88", "99:99" };

        private static char widestDigitChar(RtsTrueTypeFont font) {
            return font != null ? font.widestDigitChar() : '8';
        }

        private static boolean isAsciiLetter(char c) {
            return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
        }

        private static void appendRepeat(StringBuilder sb, char ch, int count) {
            for (int k = 0; k < count; k++) sb.append(ch);
        }

        /**
         * Replaces live numeric counters in active-task labels (e.g. {@code "8% 1/12"}, {@code "已挖 9"},
         * {@code "投影 5"}) with stable worst-case digit runs so task-mode capsule width never jitters as
         * percentages or counts cross digit boundaries, while leaving hotkey/identifier tokens like
         * {@code "3D"}, {@code "F1"}, {@code "AE2"}, {@code "[1]"} untouched.
         */
        public static String stabilizeTaskDigitsForWidth(String text, char maxDigit) {
            if (text == null || text.isEmpty()) return "";
            StringBuilder sb = new StringBuilder(text.length() + 8);
            int n = text.length();
            int i = 0;
            while (i < n) {
                char c = text.charAt(i);
                if (c >= '0' && c <= '9') {
                    int start = i;
                    while (i < n && text.charAt(i) >= '0' && text.charAt(i) <= '9') i++;
                    int len = i - start;

                    boolean prevAsciiLetter = start > 0 && isAsciiLetter(text.charAt(start - 1));
                    boolean nextAsciiLetter = i < n && isAsciiLetter(text.charAt(i));
                    boolean bracketKey = start > 0 && text.charAt(start - 1) == '[' && i < n && text.charAt(i) == ']';

                    // Fraction pattern "a/b" (e.g. "1/12" -> "88/88")
                    if (!prevAsciiLetter && !bracketKey && i < n && text.charAt(i) == '/'
                            && i + 1 < n && text.charAt(i + 1) >= '0' && text.charAt(i + 1) <= '9') {
                        int dStart = i + 1;
                        int dEnd = dStart;
                        while (dEnd < n && text.charAt(dEnd) >= '0' && text.charAt(dEnd) <= '9') dEnd++;
                        int slotLen = Math.max(2, Math.max(len, dEnd - dStart));
                        appendRepeat(sb, maxDigit, slotLen);
                        sb.append('/');
                        appendRepeat(sb, maxDigit, slotLen);
                        i = dEnd;
                        continue;
                    }

                    // Percentage pattern "8%" -> "888%"
                    if (!prevAsciiLetter && !bracketKey && i < n && text.charAt(i) == '%') {
                        appendRepeat(sb, maxDigit, Math.max(3, len));
                        sb.append('%');
                        i++;
                        continue;
                    }

                    // Keep alphanumeric identifier/hotkey tokens (e.g. "3D", "F1", "AE2", "x64", "[1]") exact
                    if (prevAsciiLetter || nextAsciiLetter || bracketKey) {
                        sb.append(text, start, i);
                        continue;
                    }

                    // Standalone live counter (e.g. "已挖 5", "投影 12", "并行2台", "第1代", "待产 3 项")
                    appendRepeat(sb, maxDigit, Math.max(3, len));
                } else {
                    sb.append(c);
                    i++;
                }
            }
            return sb.toString();
        }

        /** Stabilized RTS pill width substituting live task counters with worst-case digit runs. */
        public static double computeStabilizedRtsPillWidth(int style, String title, String sub) {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(FONT_SUB_SIZE);
            String safeTitle = stabilizeTaskDigitsForWidth(title != null ? title : "GTNH-RTS", widestDigitChar(fBold));
            String safeSub = stabilizeTaskDigitsForWidth(sub != null ? sub : "", widestDigitChar(fReg));
            return computeRtsPillWidth(style, safeTitle, safeSub);
        }

        /** Fixed slot width reserved for live FPS readout ("999" / widest 3 digits). */
        public static double statusFpsValueSlotWidth() {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            char d = widestDigitChar(fBold);
            String max3 = TRIPLE_DIGITS[d - '0'];
            double w = Math.max(fBold.width(max3), Math.max(fBold.width("999"), fBold.width("888")));
            return Math.ceil(w);
        }

        /** Fixed slot width reserved for live Ping readout ("999" / widest 3 digits or "--"). */
        public static double statusPingValueSlotWidth() {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            char d = widestDigitChar(fBold);
            String max3 = TRIPLE_DIGITS[d - '0'];
            double w = Math.max(Math.max(fBold.width(max3), fBold.width("999")), fBold.width("--"));
            return Math.ceil(w);
        }

        /** Fixed slot width reserved for HH:mm clock readout ("23:59" / widest "88:88"). */
        public static double statusClockSlotWidth() {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            char d = widestDigitChar(fBold);
            String maxClk = QUAD_CLOCKS[d - '0'];
            double w = Math.max(fBold.width(maxClk), Math.max(fBold.width("23:59"), fBold.width("00:00")));
            return Math.ceil(w);
        }

        /** Constant horizontal width of the STATUS telemetry strip independent of live FPS / Ping / Clock values. */
        public static double computeStableStatusStripWidth(boolean showFps, boolean showPing, boolean showClock) {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            RtsTrueTypeFont fTiny = RtsTrueTypeFont.regular(FONT_UNIT_SIZE);
            double contentW = 0.0;
            int chips = 0;
            if (showFps) {
                contentW += statusFpsValueSlotWidth() + STATUS_VAL_UNIT_GAP + fTiny.width("FPS");
                chips++;
            }
            if (showPing) {
                contentW += statusPingValueSlotWidth() + STATUS_VAL_UNIT_GAP + fTiny.width("ms");
                chips++;
            }
            if (showClock) {
                contentW += statusClockSlotWidth();
                chips++;
            }
            if (chips == 0) {
                contentW = fBold.width("GTNH-RTS");
            } else if (chips > 1) {
                contentW += (chips - 1) * STATUS_SEP_ADVANCE;
            }
            return Math.ceil(contentW);
        }

        /** Constant collapsed pill width required by the STATUS page for a given style and telemetry toggle set. */
        public static double computeStableStatusPillWidth(int style, boolean showFps, boolean showPing, boolean showClock) {
            double h = collapsedHeightForStyle(style);
            double leftOff = pillTextLeftOffset(style, h);
            double rightPad = pillTextRightMargin(style);
            double stripW = computeStableStatusStripWidth(showFps, showPing, showClock);
            return Math.max(MIN_COLLAPSED_WIDTH, Math.min(MAX_STATUS_WIDTH,
                    Math.ceil(leftOff + stripW + rightPad + PILL_EXTRA_PAD)));
        }

        /** Collapsed pill width required to show a priority notice popup cleanly without truncation. */
        public static double computeNoticePillWidth(int style, String noticeTitle, String noticeValue) {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            RtsTrueTypeFont fTiny = RtsTrueTypeFont.regular(FONT_UNIT_SIZE);
            double h = collapsedHeightForStyle(style);
            double leftOff = pillTextLeftOffset(style, h);
            double rightPad = pillTextRightMargin(style);
            String safeTitle = noticeTitle != null ? noticeTitle : "";
            String safeVal = noticeValue != null ? noticeValue : "";
            double textW;
            if (h <= 30.5) {
                String inline = safeVal.isEmpty() ? safeTitle : (safeTitle + " · " + safeVal);
                textW = fBold.width(inline);
            } else {
                textW = Math.max(fTiny.width(safeTitle), fBold.width(safeVal));
            }
            return Math.max(MIN_COLLAPSED_WIDTH, Math.min(MAX_NOTICE_WIDTH,
                    Math.ceil(leftOff + textW + rightPad + PILL_EXTRA_PAD)));
        }

        /**
         * Unified constant collapsed-capsule target width across ALL enabled carousel pages
         * ({@code STATUS} and {@code RTS_QUEUE}). Strictly independent of the currently displayed page
         * and live FPS / Ping / Clock numeric fluctuations ({@code delta == 0}).
         */
        public static double computeStableCarouselWidth(int style,
                                                        boolean includeStatus,
                                                        boolean includeRts,
                                                        boolean showFps,
                                                        boolean showPing,
                                                        boolean showClock,
                                                        String rtsTitle,
                                                        String rtsSub,
                                                        String idleTitle,
                                                        String idleSub,
                                                        boolean stabilizeTaskDigits) {
            double w = MIN_COLLAPSED_WIDTH;
            if (includeStatus) {
                w = Math.max(w, computeStableStatusPillWidth(style, showFps, showPing, showClock));
            }
            if (includeRts) {
                if (idleTitle != null && !idleTitle.isEmpty()) {
                    w = Math.max(w, computeRtsPillWidth(style, idleTitle, idleSub));
                }
                if (rtsTitle != null && !rtsTitle.isEmpty()) {
                    double rtsW = stabilizeTaskDigits
                            ? computeStabilizedRtsPillWidth(style, rtsTitle, rtsSub)
                            : computeRtsPillWidth(style, rtsTitle, rtsSub);
                    w = Math.max(w, rtsW);
                }
            }
            return w;
        }

        /**
         * Resolves the collapsed-capsule target width for both runtime rendering and headless regression tests.
         * Regular carousel page rotation &amp; live telemetry ticks always produce identical width ({@code delta == 0});
         * priority notices only expand smoothly when wider than the resting carousel width.
         */
        public static double resolveCollapsedTargetWidth(int style,
                                                         boolean rotateEnabled,
                                                         boolean lockedToStatusOnly,
                                                         boolean lockedToRtsOnly,
                                                         boolean showFps,
                                                         boolean showPing,
                                                         boolean showClock,
                                                         String rtsTitle,
                                                         String rtsSub,
                                                         String idleTitle,
                                                         String idleSub,
                                                         boolean stabilizeTaskDigits,
                                                         boolean hasNotice,
                                                         String noticeTitle,
                                                         String noticeValue) {
            boolean includeStatus = rotateEnabled || !lockedToRtsOnly;
            boolean includeRts = rotateEnabled || lockedToRtsOnly;
            if (!rotateEnabled && lockedToStatusOnly) {
                includeStatus = true;
                includeRts = false;
            }
            double carouselW = computeStableCarouselWidth(
                    style, includeStatus, includeRts, showFps, showPing, showClock,
                    rtsTitle, rtsSub, idleTitle, idleSub, stabilizeTaskDigits);
            if (hasNotice) {
                return Math.max(carouselW, computeNoticePillWidth(style, noticeTitle, noticeValue));
            }
            return carouselW;
        }
    }

    /** Clamps any Dynamic Island width cleanly inside the active viewport with safe horizontal margins. */
    public static double clampIslandWidth(double desiredW, double screenW) {
        return Layout.clampIslandWidth(desiredW, screenW);
    }

    /** Symmetric X center for the 5 expanded-card transport buttons (matches exact 348px layout & scales cleanly). */
    public static double expandedCtrlX(double x, double w, int slotIdx) {
        return Layout.expandedCtrlX(x, w, slotIdx);
    }

    private static double collapsedHeightForStyle(int style) {
        return Layout.collapsedHeightForStyle(style);
    }

    public static double pillTextLeftOffset(int style) {
        return Layout.pillTextLeftOffset(style);
    }

    private static double pillTextLeftOffset(int style, double h) {
        return Layout.pillTextLeftOffset(style, h);
    }

    public static double pillTextRightMargin(int style) {
        return Layout.pillTextRightMargin(style);
    }

    /** Exact width needed to display an RTS_QUEUE title + subtitle pill with zero truncation. */
    public static double computeRtsPillWidth(int style, String title, String sub) {
        return Layout.computeRtsPillWidth(style, title, sub);
    }

    private double computeStableCollapsedWidth(int style, boolean hasNotice) {
        MuoniumIslandBridge.RotationPage locked = MuoniumIslandBridge.getLockedPage();
        boolean rotateEnabled = RtsConfig.uiIslandRotate;
        boolean lockedStatus = locked == MuoniumIslandBridge.RotationPage.STATUS;
        boolean lockedRts = locked == MuoniumIslandBridge.RotationPage.RTS_QUEUE;
        boolean showFps = RtsConfig.uiIslandShowFps;
        boolean showPing = RtsConfig.uiIslandShowPing;
        boolean showClock = RtsConfig.uiIslandShowClock;
        MuoniumIslandBridge.RtsSummarySnapshot sum = cachedSummary;
        boolean stabilizeTask = sum.usesTaskStabilization();

        double carouselW = Layout.resolveCollapsedTargetWidth(
                style, rotateEnabled, lockedStatus, lockedRts,
                showFps, showPing, showClock,
                sum.title, sum.sub, sum.idleTitle, sum.idleSub,
                stabilizeTask, false, "", "");

        // Hold a monotonic high-water width within the same active task mode so phase changes never jitter
        int sig = style;
        sig = 31 * sig + (rotateEnabled ? 1 : 0);
        sig = 31 * sig + (lockedStatus ? 1 : 0);
        sig = 31 * sig + (lockedRts ? 1 : 0);
        sig = 31 * sig + (showFps ? 1 : 0);
        sig = 31 * sig + (showPing ? 1 : 0);
        sig = 31 * sig + (showClock ? 1 : 0);
        sig = 31 * sig + sum.modeId;
        sig = 31 * sig + RtsI18n.activeLanguageCode().hashCode();
        if (sig != lastModeSignature) {
            lastModeSignature = sig;
            latchedTaskWidth = stabilizeTask ? carouselW : 0.0;
        } else if (stabilizeTask) {
            latchedTaskWidth = Math.max(latchedTaskWidth, carouselW);
            carouselW = latchedTaskWidth;
        }

        if (hasNotice) {
            return Math.max(carouselW, Layout.computeNoticePillWidth(style, noticeTitle, noticeValue));
        }
        return carouselW;
    }

    private void renderCollapsedPill(int style, MuoniumIslandBridge.RotationPage page, boolean hasNotice, float noticeAlpha,
                                     double x, double y, double w, double h, double r) {
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
        boolean trmFlat = !theme.trueGlass;

        // Background surface: distinct TRM-UI pill visuals for all 5 styles (both Dark & Light, Vulkan/OpenGL identical)
        if (trmFlat) {
            int surf = pal.trmSurface();
            int surfBot = surf;
            int bd = pal.dark ? pal.trmHairline() : pal.trmLine();
            float borderW = 1.0f;
            float shadowA = pal.dark ? 0.48f : 0.22f;
            if (style == STYLE_LIQUID_GLASS) {
                // Translucent frosted glass tint with crisp accent rim
                surf = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.86f : 0.90f);
                surfBot = RtsTheme.withAlpha(pal.trmGroupBg(), pal.dark ? 0.92f : 0.94f);
                bd = RtsTheme.withAlpha(pal.accent, pal.dark ? 0.50f : 0.42f);
                borderW = 1.15f;
            } else if (style == STYLE_BOUNCE) {
                // High-contrast elevated capsule with crisp semantic border & deeper drop shadow
                surf = pal.dark ? pal.trmGroupBg() : pal.trmWorkspaceBg();
                surfBot = pal.trmSurface();
                bd = RtsTheme.withAlpha(pal.ink, pal.dark ? 0.24f : 0.22f);
                borderW = 1.25f;
                shadowA = pal.dark ? 0.58f : 0.30f;
            } else if (style == STYLE_COMPACT) {
                // Ultra-clean slim borderless-feel status pill
                surf = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.92f : 0.96f);
                surfBot = surf;
                bd = pal.dark ? pal.trmHairline() : pal.trmLine();
                borderW = 0.85f;
                shadowA = pal.dark ? 0.34f : 0.16f;
            } else if (style == STYLE_MUSIC_CAPSULE) {
                // Accent-tinted capsule matching live spectrum bar
                surf = pal.dark ? RtsTheme.blendColor(pal.trmSurface(), pal.accent, 0.12f)
                        : RtsTheme.blendColor(pal.trmSurface(), pal.accent, 0.09f);
                surfBot = pal.trmSurface();
                bd = RtsTheme.withAlpha(pal.accent, pal.dark ? 0.46f : 0.38f);
                borderW = 1.1f;
            }
            if (hasNotice && noticeAlpha > 0.05f) {
                float bdAlpha = 0.72f * noticeAlpha;
                if ("ok".equals(noticeTone)) bd = RtsTheme.withAlpha(0xFF2F9E6A, bdAlpha);
                else if ("warn".equals(noticeTone)) bd = RtsTheme.withAlpha(0xFFFF9500, bdAlpha);
                else if ("err".equals(noticeTone)) bd = RtsTheme.withAlpha(0xFFD0533F, bdAlpha);
            }
            LiquidGlassRenderer.drawSdfPanel(x, y, w, h, r, surf, surfBot, bd, borderW,
                    shadowA, 18.0f, 6.0f, 0f, -1f);
            if (style == STYLE_LIQUID_GLASS) {
                // Subtle top specular highlight ribbon distinguishing Liquid Glass style in both Dark & Light modes
                int spec = pal.dark ? 0x2AFFFFFF : RtsTheme.withAlpha(pal.accent, 0.22f);
                LiquidGlassRenderer.drawRoundedRect(x + r * 0.6, y + 1.0, Math.max(0.0, w - r * 1.2), 1.0, 0.5, spec);
            }
        } else if (style == STYLE_LIQUID_GLASS) {
            LiquidGlassRenderer.drawGlassSurface(x, y, w, h, r, 0xFF142238, 0.14f, false, true);
        } else if (style == STYLE_BOUNCE) {
            int bg = 0xF00A1222;
            int bd = 0x26FFFFFF;
            if (hasNotice && noticeAlpha > 0.05f) {
                if ("ok".equals(noticeTone)) { bg = 0xF20C2A1E; bd = 0x6E34D399; }
                else if ("warn".equals(noticeTone)) { bg = 0xF22E1E0A; bd = 0x70FFD478; }
                else if ("err".equals(noticeTone)) { bg = 0xF2300E16; bd = 0x70FF878C; }
            }
            LiquidGlassRenderer.drawSdfPanel(x, y, w, h, r, bg, bg, bd, 1.0f, 0.42f, 16.0f, 6.0f, 0.08f, -1f);
        } else if (style == STYLE_MUSIC_CAPSULE) {
            LiquidGlassRenderer.drawGlassSurface(x, y, w, h, r, 0xFF0A0E18, 0.36f, false, false);
        } else {
            LiquidGlassRenderer.drawSdfPanel(x, y, w, h, r, 0xFA05070B, 0xFC030406, 0x22FFFFFF, 1.0f, 0.46f, 18.0f, 6.0f, 0.10f, -1f);
        }

        // Left circular icon plate
        double plateD = style == STYLE_COMPACT ? 20.0 : 24.0;
        double plateX = x + (h - plateD) * 0.5 + 1.0;
        double plateY = y + (h - plateD) * 0.5;
        boolean accentPlate = (page == MuoniumIslandBridge.RotationPage.RTS_QUEUE || (hasNotice && noticeAlpha > 0.25f));
        int plateCol = accentPlate ? pal.accent : (trmFlat ? pal.trmChipNeutralBg() : 0xCC1E2C42);
        LiquidGlassRenderer.drawRoundedRect(plateX, plateY, plateD, plateD, plateD * 0.5, plateCol);

        RtsIcons.Icon plateIco = (hasNotice && noticeAlpha > 0.25f)
                ? RtsIcons.Icon.AI_SPARK
                : (page == MuoniumIslandBridge.RotationPage.RTS_QUEUE ? RtsIcons.Icon.CUBE_3D : RtsIcons.Icon.ISLAND_DOT);
        int icoCol = accentPlate ? pal.onAccent() : (trmFlat ? pal.ink : 0xFFE6F1FF);
        RtsIcons.draw(plateIco, plateX + plateD * 0.5, plateY + plateD * 0.5, plateD * 0.52, icoCol);

        double tx = plateX + plateD + 10.0;
        double rightMargin = pillTextRightMargin(style);
        double maxTextW = Math.max(40.0, x + w - tx - rightMargin);

        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(Layout.FONT_BOLD_SIZE);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(Layout.FONT_SUB_SIZE);
        RtsTrueTypeFont fTiny = RtsTrueTypeFont.regular(Layout.FONT_UNIT_SIZE);

        int mainInk = trmFlat ? pal.ink : 0xFFFFFFFF;
        int subInk = trmFlat ? pal.muted : 0xFFDCE8FA;
        int sepCol = trmFlat ? (pal.dark ? pal.trmHairline() : pal.trmLine()) : 0x42FFFFFF;

        float baseAlpha = hasNotice ? Math.max(0.0f, 1.0f - noticeAlpha) : 1.0f;
        if (baseAlpha > 0.02f) {
            boolean pushedBase = baseAlpha < 0.99f;
            if (pushedBase) LiquidGlassRenderer.pushAlpha(baseAlpha);
            try {
                drawCollapsedCarouselContent(page, x, y, w, h, tx, rightMargin, maxTextW, trmFlat, pal,
                        fBold, fReg, fTiny, mainInk, subInk, sepCol);
            } finally {
                if (pushedBase) LiquidGlassRenderer.popAlpha();
            }
        }

        if (hasNotice && noticeAlpha > 0.01f) {
            boolean pushedNotice = noticeAlpha < 0.99f;
            if (pushedNotice) LiquidGlassRenderer.pushAlpha(noticeAlpha);
            try {
                int valCol = "ok".equals(noticeTone) ? (trmFlat ? pal.trmOk() : COL_GOOD)
                        : ("warn".equals(noticeTone) ? (trmFlat ? pal.trmWarn() : COL_WARN)
                        : ("err".equals(noticeTone) ? (trmFlat ? pal.trmDanger() : COL_BAD) : mainInk));
                if (h <= 30.5) {
                    // Slim 28-30px pills: single-line centered notice so text never touches rounded top/bottom edges
                    double cyLine = y + (h - fBold.height()) * 0.5;
                    String inline = noticeValue.isEmpty() ? noticeTitle : (noticeTitle + " · " + noticeValue);
                    String trimmed = fBold.trim(inline, (float) maxTextW);
                    double drawX = tx + Math.max(0.0, (maxTextW - fBold.width(trimmed)) * 0.5);
                    if (trmFlat) fBold.draw(trimmed, drawX, cyLine, valCol);
                    else fBold.drawShadow(trimmed, drawX, cyLine, valCol);
                } else {
                    double stackH = fTiny.height() + fBold.height() - 3.0;
                    double sy = y + (h - stackH) * 0.5;
                    String trimTitle = fTiny.trim(noticeTitle, (float) maxTextW);
                    String trimVal = fBold.trim(noticeValue, (float) maxTextW);
                    double blockW = Math.max(fTiny.width(trimTitle), fBold.width(trimVal));
                    double drawX = tx + Math.max(0.0, (maxTextW - blockW) * 0.5);
                    fTiny.draw(trimTitle, drawX, sy, trmFlat ? pal.muted : COL_MUTED);
                    if (trmFlat) fBold.draw(trimVal, drawX, sy + fTiny.height() - 3.0, valCol);
                    else fBold.drawShadow(trimVal, drawX, sy + fTiny.height() - 3.0, valCol);
                }
            } finally {
                if (pushedNotice) LiquidGlassRenderer.popAlpha();
            }
        }

        // Right 6-bar live spectrum (verbatim MusicCapsuleCard, Light & Dark contrast-safe)
        if (style == STYLE_MUSIC_CAPSULE) {
            double eqX = x + w - 26.0;
            double baseY = y + h * 0.5 + 6.0;
            double t = (System.currentTimeMillis() % 4000L) / 180.0;
            int barAlt = trmFlat ? RtsTheme.withAlpha(pal.accent, pal.dark ? 0.55f : 0.48f) : 0xFFCADEFB;
            for (int i = 0; i < 6; i++) {
                double amp = cachedRunning
                        ? (0.35 + 0.65 * Math.abs(Math.sin(t + i * 0.85)))
                        : (0.25 + 0.30 * Math.abs(Math.sin(t * 0.45 + i * 1.1)));
                double bh = Math.max(2.5, 12.0 * amp);
                LiquidGlassRenderer.drawRoundedRect(eqX + i * 3.2, baseY - bh, 2.0, bh, 1.0,
                        i % 2 == 0 ? pal.accent : barAlt);
            }
        }

        // Micro 2px progress bar along bottom edge during active automation (Light & Dark contrast-safe)
        if (cachedRunning && cachedProgress > 0.01) {
            double bw = Math.max(0.0, w - 34.0);
            int trackCol = trmFlat ? pal.trmHairline() : 0x22FFFFFF;
            LiquidGlassRenderer.drawRoundedRect(x + 17.0, y + h - 3.5, bw, 2.0, 1.0, trackCol);
            LiquidGlassRenderer.drawRoundedRect(x + 17.0, y + h - 3.5, bw * cachedProgress, 2.0, 1.0, pal.accent);
        }
    }

    private void drawCollapsedCarouselContent(MuoniumIslandBridge.RotationPage page,
                                              double x, double y, double w, double h,
                                              double tx, double rightMargin, double maxTextW,
                                              boolean trmFlat, RtsTheme.Palette pal,
                                              RtsTrueTypeFont fBold, RtsTrueTypeFont fReg, RtsTrueTypeFont fTiny,
                                              int mainInk, int subInk, int sepCol) {
        if (page == MuoniumIslandBridge.RotationPage.RTS_QUEUE) {
            String title = cachedRts[0] != null ? cachedRts[0] : "GTNH-RTS";
            String sub = cachedRts[1] != null ? cachedRts[1] : "";
            double cy = y + (h - fBold.height()) * 0.5;
            double titleW = fBold.width(title);
            if (sub.isEmpty()) {
                String trimTitle = titleW > maxTextW ? fBold.trim(title, (float) maxTextW) : title;
                double drawX = tx + Math.max(0.0, (maxTextW - fBold.width(trimTitle)) * 0.5);
                if (trmFlat) fBold.draw(trimTitle, drawX, cy, mainInk);
                else fBold.drawShadow(trimTitle, drawX, cy, mainInk);
            } else {
                double dotW = fReg.width("· ");
                double fullLineW = titleW + Layout.RTS_TITLE_SUB_GAP + dotW + fReg.width(sub);
                if (fullLineW <= maxTextW + 0.5) {
                    double drawX = tx + Math.max(0.0, (maxTextW - fullLineW) * 0.5);
                    if (trmFlat) fBold.draw(title, drawX, cy, mainInk);
                    else fBold.drawShadow(title, drawX, cy, mainInk);
                    double sx = drawX + titleW + Layout.RTS_TITLE_SUB_GAP;
                    String subTxt = "· " + sub;
                    if (trmFlat) fReg.draw(subTxt, sx, y + (h - fReg.height()) * 0.5, subInk);
                    else fReg.drawShadow(subTxt, sx, y + (h - fReg.height()) * 0.5, subInk);
                } else {
                    String trimTitle = titleW > maxTextW ? fBold.trim(title, (float) maxTextW) : title;
                    if (trmFlat) fBold.draw(trimTitle, tx, cy, mainInk);
                    else fBold.drawShadow(trimTitle, tx, cy, mainInk);
                    double sx = tx + fBold.width(trimTitle) + Layout.RTS_TITLE_SUB_GAP;
                    double rem = x + w - sx - rightMargin;
                    if (rem > dotW + 14.0) {
                        String subTxt = "· " + fReg.trim(sub, (float) Math.max(12.0, rem - dotW));
                        if (trmFlat) fReg.draw(subTxt, sx, y + (h - fReg.height()) * 0.5, subInk);
                        else fReg.drawShadow(subTxt, sx, y + (h - fReg.height()) * 0.5, subInk);
                    }
                }
            }
        } else {
            boolean showFps = RtsConfig.uiIslandShowFps;
            boolean showPing = RtsConfig.uiIslandShowPing;
            boolean showClock = RtsConfig.uiIslandShowClock;
            double stripW = Layout.computeStableStatusStripWidth(showFps, showPing, showClock);
            double cx = tx + Math.max(0.0, (maxTextW - stripW) * 0.5);
            double cyBold = y + (h - fBold.height()) * 0.5;
            double cyUnit = y + (h - fTiny.height()) * 0.5 + 1.0;
            boolean needSep = false;

            if (showFps) {
                double fpsSlotW = Layout.statusFpsValueSlotWidth();
                double unitW = fTiny.width("FPS");
                double chipW = fpsSlotW + Layout.STATUS_VAL_UNIT_GAP + unitW;
                String val = cachedFpsStr;
                double valW = fBold.width(val);
                double valX = cx + fpsSlotW - valW;
                double unitX = cx + fpsSlotW + Layout.STATUS_VAL_UNIT_GAP;
                if (valX < tx) {
                    valX = tx;
                    unitX = valX + valW + Layout.STATUS_VAL_UNIT_GAP;
                }
                int fc = trmFlat ? (cachedFps >= 55 ? pal.trmOk() : (cachedFps >= 30 ? pal.trmWarn() : pal.trmDanger())) : fpsColor(cachedFps);
                if (trmFlat) { fBold.draw(val, valX, cyBold, fc); } else { fBold.drawShadow(val, valX, cyBold, fc); }
                if (trmFlat) { fTiny.draw("FPS", unitX, cyUnit, subInk); } else { fTiny.drawShadow("FPS", unitX, cyUnit, 0xFFD4E2F7); }
                cx = Math.max(cx + chipW, unitX + unitW);
                needSep = true;
            }
            if (showPing) {
                if (needSep) {
                    LiquidGlassRenderer.drawRoundedRect(cx + 8.0, y + (h - 11.0) * 0.5, 1.0, 11.0, 0.5, sepCol);
                    cx += Layout.STATUS_SEP_ADVANCE;
                }
                double pingSlotW = Layout.statusPingValueSlotWidth();
                double unitW = fTiny.width("ms");
                double chipW = pingSlotW + Layout.STATUS_VAL_UNIT_GAP + unitW;
                String val = cachedPingStr;
                double valW = fBold.width(val);
                double actualChipW = valW + Layout.STATUS_VAL_UNIT_GAP + unitW;
                double chipStart = cx + Math.max(0.0, (chipW - actualChipW) * 0.5);
                double valX = chipStart;
                double unitX = chipStart + valW + Layout.STATUS_VAL_UNIT_GAP;
                int pc = cachedPing >= 0
                        ? (trmFlat ? (cachedPing <= 80 ? pal.trmOk() : (cachedPing <= 180 ? pal.trmWarn() : pal.trmDanger())) : pingColor(cachedPing))
                        : mainInk;
                if (trmFlat) { fBold.draw(val, valX, cyBold, pc); } else { fBold.drawShadow(val, valX, cyBold, pc); }
                if (trmFlat) { fTiny.draw("ms", unitX, cyUnit, subInk); } else { fTiny.drawShadow("ms", unitX, cyUnit, 0xFFD4E2F7); }
                cx += Math.max(chipW, actualChipW);
                needSep = true;
            }
            if (showClock) {
                if (needSep) {
                    LiquidGlassRenderer.drawRoundedRect(cx + 8.0, y + (h - 11.0) * 0.5, 1.0, 11.0, 0.5, sepCol);
                    cx += Layout.STATUS_SEP_ADVANCE;
                }
                double clockSlotW = Layout.statusClockSlotWidth();
                String clk = cachedClock != null ? cachedClock : "00:00";
                double clkW = fBold.width(clk);
                double clkX = cx + Math.max(0.0, (clockSlotW - clkW) * 0.5);
                if (trmFlat) { fBold.draw(clk, clkX, cyBold, mainInk); } else { fBold.drawShadow(clk, clkX, cyBold, COL_NEUTRAL); }
                needSep = true;
            }
            if (!needSep) {
                String fallback = fBold.trim("GTNH-RTS", (float) maxTextW);
                double drawX = tx + Math.max(0.0, (maxTextW - fBold.width(fallback)) * 0.5);
                if (trmFlat) { fBold.draw(fallback, drawX, cyBold, mainInk); } else { fBold.drawShadow(fallback, drawX, cyBold, COL_NEUTRAL); }
            }
        }
    }

    private void renderExpandedCard(Minecraft mc, double x, double y, double w, double h, double r,
                                    boolean hasNotice, float noticeAlpha) {
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);
        boolean trmFlat = !theme.trueGlass;

        if (trmFlat) {
            int surf = pal.trmSurface();
            int cardBorder = pal.dark ? pal.trmHairline() : pal.trmLine();
            LiquidGlassRenderer.drawSdfPanel(x, y, w, h, Math.min(18.0, h * 0.5), surf, surf, cardBorder, 1.0f,
                    pal.dark ? 0.58f : 0.26f, 26.0f, 10.0f, 0f, -1f);
        } else {
            LiquidGlassRenderer.drawMusicCardSurface(x, y, w, h, r, pal.accent, pal.accentHover);
        }

        // Clip interior to animated bounds so controls & footer never overflow or overlap title during expand/collapse!
        boolean clipped = false;
        if (mc != null && h < CARD_H - 1.0) {
            LiquidGlassRenderer.pushClip(mc, x + 1.0, y + 1.0, Math.max(1.0, w - 2.0), Math.max(1.0, h - 2.0));
            clipped = true;
        }
        float detailAlpha = (float) Math.max(0.0, Math.min(1.0, (h - 54.0) / 56.0));
        try {
            // Top 48x48 cover badge
            LiquidGlassRenderer.drawRoundedRect(x + 16, y + 16, 48, 48, 12, pal.accent);
            RtsTrueTypeFont fCover = RtsTrueTypeFont.bold(19f);
            fCover.drawCentered("GT", x + 40, y + 40 - fCover.height() * 0.5, pal.onAccent());

            RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(14.5f);
            RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);
            RtsTrueTypeFont fTiny = RtsTrueTypeFont.regular(10.5f);

            String title = cachedRts[0] != null ? cachedRts[0] : RtsI18n.zhEn("GTNH-RTS 指挥中枢", "GTNH-RTS Command Hub");
            String sub = cachedRts[1] != null ? cachedRts[1] : RtsI18n.zhEn("生产队列待机", "Production Queue Idle");
            int titleCol = trmFlat ? pal.ink : 0xFFFFFFFF;
            int subCol = trmFlat ? pal.muted : 0xE6F2FFFF;
            float headMaxW = (float) Math.max(48.0, w - 128.0);
            if (trmFlat) {
                fTitle.draw(fTitle.trim(title, headMaxW), x + 76, y + 20, titleCol);
            } else {
                fTitle.drawShadow(fTitle.trim(title, headMaxW), x + 76, y + 20, titleCol);
            }

            if (hasNotice && noticeAlpha > 0.01f) {
                float baseSubAlpha = Math.max(0.0f, 1.0f - noticeAlpha);
                if (baseSubAlpha > 0.02f) {
                    LiquidGlassRenderer.pushAlpha(baseSubAlpha);
                    try {
                        if (trmFlat) fSub.draw(fSub.trim(sub, headMaxW), x + 76, y + 41, subCol);
                        else fSub.drawShadow(fSub.trim(sub, headMaxW), x + 76, y + 41, subCol);
                    } finally {
                        LiquidGlassRenderer.popAlpha();
                    }
                }
                boolean pushedNotice = noticeAlpha < 0.99f;
                if (pushedNotice) LiquidGlassRenderer.pushAlpha(noticeAlpha);
                try {
                    int nBg = "ok".equals(noticeTone) ? pal.trmOkSoft()
                            : ("warn".equals(noticeTone) ? pal.trmWarnSoft()
                            : ("err".equals(noticeTone) ? pal.trmDangerSoft() : pal.trmAccentSoft()));
                    int nFg = "ok".equals(noticeTone) ? (trmFlat ? pal.trmOk() : COL_GOOD)
                            : ("warn".equals(noticeTone) ? (trmFlat ? pal.trmWarn() : COL_WARN)
                            : ("err".equals(noticeTone) ? (trmFlat ? pal.trmDanger() : COL_BAD) : (trmFlat ? pal.trmAccentText() : 0xFFFFFFFF)));
                    String inline = noticeValue.isEmpty() ? noticeTitle : (noticeTitle + " · " + noticeValue);
                    String trimNotice = fSub.trim(inline, Math.max(36.0f, headMaxW - 14.0f));
                    double pillW = Math.min(headMaxW, fSub.width(trimNotice) + 14.0);
                    LiquidGlassRenderer.drawRoundedRect(x + 74, y + 39, pillW, 20.0, 6.0, nBg);
                    fSub.draw(trimNotice, x + 81, y + 39 + (20.0 - fSub.height()) * 0.5, nFg);
                } finally {
                    if (pushedNotice) LiquidGlassRenderer.popAlpha();
                }
            } else {
                if (trmFlat) fSub.draw(fSub.trim(sub, headMaxW), x + 76, y + 41, subCol);
                else fSub.drawShadow(fSub.trim(sub, headMaxW), x + 76, y + 41, subCol);
            }

            // Top-right button to open main console
            if (trmFlat) {
                int homeFill = pal.dark ? pal.trmInkHover() : pal.trmChipNeutralBg();
                LiquidGlassRenderer.drawSdfPanel(x + w - 44, y + 18, 28, 28, 8,
                        homeFill, homeFill, pal.trmLine(), 0.9f, 0f, 0f, 0f, 0f, -1f);
            } else {
                LiquidGlassRenderer.drawSdfPanel(x + w - 44, y + 18, 28, 28, 9,
                        0x460D1628, 0x3A080F1E, 0x50FFFFFF, 1.0f, 0f, 0f, 0f, 0.10f, -1f);
            }
            RtsIcons.draw(RtsIcons.Icon.HOME, x + w - 30, y + 32, 14, trmFlat ? pal.ink : 0xFFF2F8FF);

            if (detailAlpha > 0.02f) {
                boolean pushedAlpha = detailAlpha < 0.99f;
                if (pushedAlpha) LiquidGlassRenderer.pushAlpha(detailAlpha);
                try {
                    // Progress scrubber
                    double sy = y + 76;
                    LiquidGlassRenderer.drawRoundedRect(x + 16, sy, Math.max(0.0, w - 32), 4.0, 2.0, trmFlat ? pal.trmLine() : 0x36FFFFFF);
                    if (cachedProgress > 0.01) {
                        LiquidGlassRenderer.drawRoundedRect(x + 16, sy, Math.max(0.0, w - 32) * cachedProgress, 4.0, 2.0, trmFlat ? pal.accent : 0xFFFFFFFF);
                    }

                    // 5 transport controls (symmetric across any clamped width, crisp Light Mode contrast!)
                    double cy = y + 110;
                    boolean autoOn = cachedProjStatus != null && cachedProjStatus.autoBuildEnabled;
                    boolean activelyRunning = cachedRunning && !cachedPaused;
                    drawCardCtrl(expandedCtrlX(x, w, 0), cy, 32, false, false, trmFlat, pal, RtsIcons.Icon.RESUME, trmFlat ? pal.ink : 0xFFF2F8FF);
                    drawCardCtrl(expandedCtrlX(x, w, 1), cy, 32, false, autoOn, trmFlat, pal, RtsIcons.Icon.BOLT,
                            autoOn ? pal.trmAccentText() : (trmFlat ? pal.ink : 0xFFF2F8FF));
                    drawCardCtrl(expandedCtrlX(x, w, 2), cy, 42, true, false, trmFlat, pal,
                            activelyRunning ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY, trmFlat ? pal.onAccent() : 0xFF0B101A);
                    drawCardCtrl(expandedCtrlX(x, w, 3), cy, 32, false, false, trmFlat, pal, RtsIcons.Icon.STOP, trmFlat ? pal.trmDanger() : 0xFFFF8899);
                    drawCardCtrl(expandedCtrlX(x, w, 4), cy, 32, false, false, trmFlat, pal, RtsIcons.Icon.CLOSE, trmFlat ? pal.ink : 0xFFE2EEFF);

                    // Bottom telemetry & live keybind line (pre-formatted at 250ms, trimmed cleanly)
                    double footDivY = y + CARD_H - 25.0;
                    double footTxtY = y + CARD_H - 20.0;
                    LiquidGlassRenderer.drawRoundedRect(x + 22, footDivY, Math.max(0.0, w - 44), 1.0, 0.5, trmFlat ? pal.trmHairline() : 0x30FFFFFF);
                    String footLeft = cachedFootLeft;
                    String footRightRaw = cachedKeybindFooter.isEmpty() ? AngelicaHudHook.getBackendName() : cachedKeybindFooter;
                    float maxRightW = (float) Math.max(48.0, (w - 48.0) * 0.48);
                    String footRight = fTiny.trim(footRightRaw, maxRightW);
                    double rightW = fTiny.width(footRight);
                    float maxLeftW = (float) Math.max(48.0, (w - 48.0) - rightW - 10.0);
                    String trimLeft = fTiny.trim(footLeft, maxLeftW);
                    if (trmFlat) {
                        fTiny.draw(trimLeft, x + 24, footTxtY, pal.muted);
                        fTiny.draw(footRight, x + w - 24 - rightW, footTxtY, pal.muted);
                    } else {
                        fTiny.drawShadow(trimLeft, x + 24, footTxtY, 0xFFE8F3FF);
                        fTiny.drawShadow(footRight, x + w - 24 - rightW, footTxtY, 0xFFE8F3FF);
                    }
                } finally {
                    if (pushedAlpha) LiquidGlassRenderer.popAlpha();
                }
            }
        } finally {
            if (clipped) {
                LiquidGlassRenderer.popClip();
            }
        }
    }

    private void drawCardCtrl(double cx, double cy, double diameter, boolean primaryDisc, boolean activeTint, boolean trmFlat,
                              RtsTheme.Palette pal, RtsIcons.Icon icon, int iconCol) {
        if (primaryDisc) {
            int fill = trmFlat ? pal.accent : 0xFFFFFFFF;
            int fillBot = trmFlat ? pal.accent : 0xFFE8EEF8;
            LiquidGlassRenderer.drawSdfPanel(cx - diameter * 0.5, cy - diameter * 0.5, diameter, diameter, diameter * 0.5,
                    fill, fillBot, trmFlat ? 0 : 0x44FFFFFF, trmFlat ? 0f : 1.0f, 0.28f, 10.0f, 3.0f, 0f, -1f);
        } else if (trmFlat) {
            int bg = activeTint ? pal.trmAccentSoft() : (pal.dark ? pal.trmInkHover() : pal.trmChipNeutralBg());
            int bd = activeTint ? RtsTheme.withAlpha(pal.accent, 0.56f) : (pal.dark ? pal.trmHairline() : pal.trmLine());
            LiquidGlassRenderer.drawSdfPanel(cx - diameter * 0.5, cy - diameter * 0.5, diameter, diameter, diameter * 0.5,
                    bg, bg, bd, activeTint ? 1.1f : 0.9f, 0f, 0f, 0f, 0f, -1f);
        } else {
            LiquidGlassRenderer.drawSdfPanel(cx - diameter * 0.5, cy - diameter * 0.5, diameter, diameter, diameter * 0.5,
                    0x440D1628, 0x36080F1E, 0x4CFFFFFF, 0.9f, 0f, 0f, 0f, 0.08f, -1f);
        }
        RtsIcons.draw(icon, cx, cy, diameter * 0.44, iconCol);
    }

    /** Handles clicks using Minecraft GUI-scaled coordinates (auto-converts to Hi-DPI CSS pixels!). */
    public boolean handleMouseClick(int mcMouseX, int mcMouseY, int button) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.currentScreen == null) return false;
        UiScaleFrame.update(mc);
        int vx = UiScaleFrame.fromMcGuiX(mcMouseX, mc.currentScreen.width);
        int vy = UiScaleFrame.fromMcGuiY(mcMouseY, mc.currentScreen.height);
        return handleVirtualMouseClick(vx, vy, button);
    }

    /** Handles clicks directly in Hi-DPI virtual CSS pixel coordinates. */
    public boolean handleVirtualMouseClick(int mouseX, int mouseY, int button) {
        if (!RtsConfig.showHud || MuoniumIslandBridge.isMuoniumIslandActive()) return false;
        if (mouseX < lastX || mouseX > lastX + lastW || mouseY < lastY || mouseY > lastY + lastH) {
            if (expanded) {
                expanded = false;
            }
            return false;
        }
        if (!expanded) {
            if (button == 0) {
                expanded = true;
            } else if (button == 1) {
                MuoniumIslandBridge.RotationPage locked = MuoniumIslandBridge.getLockedPage();
                if (locked == null) MuoniumIslandBridge.setLockedPage(MuoniumIslandBridge.RotationPage.RTS_QUEUE);
                else if (locked == MuoniumIslandBridge.RotationPage.RTS_QUEUE) MuoniumIslandBridge.setLockedPage(MuoniumIslandBridge.RotationPage.STATUS);
                else MuoniumIslandBridge.setLockedPage(null);
            }
            return true;
        }

        double cy = lastY + 110.0;
        if (Math.hypot(mouseX - (lastX + lastW - 30), mouseY - (lastY + 32)) <= 16.0) {
            expanded = false;
            Minecraft.getMinecraft().displayGuiScreen(new com.gtnhrts.ui.screen.LiquidCommanderScreen());
            return true;
        }
        if (Math.hypot(mouseX - expandedCtrlX(lastX, lastW, 0), mouseY - cy) <= 18.0) {
            com.gtnhrts.api.ui.UiActionResult res = RtsUiApi.get().resumeInterruptedJob();
            publishNotice(RtsI18n.zhEn("断点续做", "Resume Job"), res.message, res.ok ? "ok" : "warn", 2200L);
            lastSampleMs = 0L;
            return true;
        }
        if (Math.hypot(mouseX - expandedCtrlX(lastX, lastW, 1), mouseY - cy) <= 18.0) {
            boolean on = RtsUiApi.projection().toggleAutoBuild();
            publishNotice(RtsI18n.zhEn("自动建造", "Auto-Build"),
                    on ? RtsI18n.zhEn("已开启", "Enabled") : RtsI18n.zhEn("已暂停", "Paused"), "info", 1800L);
            lastSampleMs = 0L;
            return true;
        }
        if (Math.hypot(mouseX - expandedCtrlX(lastX, lastW, 2), mouseY - cy) <= 22.0) {
            String msg = com.gtnhrts.execution.TaskManager.get().togglePauseOrStopFromHotkey();
            if (msg == null || msg.isEmpty()) {
                com.gtnhrts.api.ui.UiActionResult res = RtsUiApi.crafting().startQueueAll();
                publishNotice(RtsI18n.zhEn("队列启动", "Start Queue"), res.message, res.ok ? "ok" : "warn", 2000L);
            }
            lastSampleMs = 0L;
            return true;
        }
        if (Math.hypot(mouseX - expandedCtrlX(lastX, lastW, 3), mouseY - cy) <= 18.0) {
            RtsUiApi.get().stopAll(true);
            publishNotice(RtsI18n.zhEn("一键急停", "Emergency Stop"),
                    RtsI18n.zhEn("全部任务与寻路已终止", "All tasks and pathing stopped"), "err", 2200L);
            lastSampleMs = 0L;
            return true;
        }
        if (Math.hypot(mouseX - expandedCtrlX(lastX, lastW, 4), mouseY - cy) <= 18.0) {
            expanded = false;
            return true;
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private void sampleTelemetry(Minecraft mc, long now) {
        cachedClock = CLOCK_FMT.format(new Date(now));
        cachedFps = readDebugFps();
        cachedFpsStr = String.valueOf(cachedFps);
        cachedPing = -1;
        try {
            if (mc.thePlayer != null && mc.getNetHandler() != null) {
                NetHandlerPlayClient net = mc.getNetHandler();
                String self = mc.thePlayer.getCommandSenderName();
                List<GuiPlayerInfo> infos = net.playerInfoList;
                if (infos != null && self != null) {
                    for (GuiPlayerInfo info : infos) {
                        if (info != null && self.equals(info.name)) {
                            cachedPing = info.responseTime;
                            break;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        cachedPingStr = cachedPing >= 0 ? String.valueOf(cachedPing) : "--";
        cachedFootLeft = cachedFpsStr + " FPS · " + (cachedPing >= 0 ? (cachedPingStr + " ms") : "-- ms") + " · " + cachedClock;
        try {
            cachedProjStatus = RtsUiApi.projection().getStatus();
        } catch (Throwable ignored) {
            cachedProjStatus = null;
        }
        try {
            cachedKeybindFooter = "[" + com.gtnhrts.client.RtsKeyHandler.openRtsKeyLabel() + "] "
                    + RtsI18n.zhEn("控制台", "Console") + " · ["
                    + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "] · " + AngelicaHudHook.getBackendName();
        } catch (Throwable ignored) {
            cachedKeybindFooter = AngelicaHudHook.getBackendName();
        }
        cachedSummary = MuoniumIslandBridge.captureLiveRtsSummary();
        cachedRts = new String[] { cachedSummary.title, cachedSummary.sub };
        cachedRunning = cachedSummary.taskActive;
        cachedPaused = cachedSummary.taskPaused;
        cachedProgress = cachedSummary.progress;
    }

    private static int readDebugFps() {
        if (!debugFpsSearched) {
            debugFpsSearched = true;
            String[] names = { "debugFPS", "field_71470_ab" };
            for (String n : names) {
                try {
                    Field f = Minecraft.class.getDeclaredField(n);
                    f.setAccessible(true);
                    debugFpsField = f;
                    break;
                } catch (Throwable ignored) {}
            }
        }
        if (debugFpsField != null) {
            try { return Math.max(0, debugFpsField.getInt(null)); } catch (Throwable ignored) {}
        }
        return 60;
    }

    private static int fpsColor(int fps) {
        if (fps >= 90) return COL_GOOD;
        if (fps >= 45) return COL_NEUTRAL;
        if (fps >= 25) return COL_WARN;
        return COL_BAD;
    }

    private static int pingColor(int ping) {
        if (ping <= 60) return COL_GOOD;
        if (ping <= 120) return COL_NEUTRAL;
        if (ping <= 250) return COL_WARN;
        return COL_BAD;
    }
}
