package com.gtnhrts.ui.island;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.ProjectionUiApi;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.ui.glass.AngelicaHudHook;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiPlayerInfo;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.network.NetHandlerPlayClient;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.StringJoiner;

/** 任务浮窗统一渲染任务详情、空闲状态、通知与控制按钮。 */
public final class RtsDynamicIsland {

    public static final int STYLE_PILL = 0;
    public static final int STYLE_COMPACT = 2;
    public static final int STYLE_LIQUID_GLASS = 6;
    public static final int STYLE_BOUNCE = 7;
    public static final int STYLE_MUSIC_CAPSULE = 8;

    // 与 MuoniumPlayer MusicCardLayout 完全一致的 CSS 像素尺寸
    private static final double CARD_W = 348.0;
    private static final double CARD_H = 156.0;
    private static final double CARD_R = 28.0;

    // 与 MuoniumPlayer 完全一致的健康度配色（对应 DownloadDynamicIsland.java 第 3232-3237 行）
    private static final int COL_GOOD = 0xFF99FFBD;
    private static final int COL_NEUTRAL = 0xFFF5F7FF;
    private static final int COL_WARN = 0xFFFFD478;
    private static final int COL_BAD = 0xFFFF878C;
    private static final int COL_MUTED = 0xFF9AA9C4;

    private static final RtsDynamicIsland INSTANCE = new RtsDynamicIsland();
    private static final SimpleDateFormat CLOCK_FMT = new SimpleDateFormat("HH:mm");

    // 与 MuoniumPlayer DownloadDynamicIsland 完全一致的面板过渡吸收常量
    private static final long PLAYER_ABSORB_FEEDBACK_MS = 260L;

    // 平滑临界阻尼视觉边界（以 CSS 虚拟像素为单位）
    private double curW = 248.0;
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
    private final TaskIslandPanel taskPanel = new TaskIslandPanel();
    private TaskHudDetails taskDetails = TaskHudDetails.EMPTY;
    private WeakReference<GuiScreen> drawnGui;
    private double lastScreenW, lastScreenH;
    private int sampledSession = -1;
    private boolean expanded;

    // 完整复刻自 DownloadDynamicIsland 的面板表面交接与吸收回弹冲击状态
    private boolean playerSurfaceTransition;
    private boolean playerAbsorbImpact;
    private long playerAbsorbStartedAt;

    // 250ms 节流的遥测缓存（预先格式化字符串，使渲染通道做到每帧零字符串格式化开销）
    private long lastSampleMs;
    private String lastSampleLang = "";
    private int cachedFps = 60;
    private String cachedFpsStr = "60";
    private int cachedPing = -1;
    private String cachedPingStr = "--";
    private String cachedClock = "12:00";
    private String cachedFootLeft = "";
    private String cachedKeybindFooter = "";
    private ProjectionUiApi.ProjectionStatusSnapshot cachedProjStatus;
    private MuoniumIslandBridge.RtsSummarySnapshot cachedSummary =
            new MuoniumIslandBridge.RtsSummarySnapshot(
                    RtsI18n.zhEn("GTNH-RTS 就绪", "GTNH-RTS Ready"),
                    RtsI18n.zhEn("[G] 建造 · [B] 主面板", "[G] 3D · [B] Console"),
                    RtsI18n.zhEn("GTNH-RTS 就绪", "GTNH-RTS Ready"),
                    RtsI18n.zhEn("[G] 建造 · [B] 主面板", "[G] 3D · [B] Console"),
                    MuoniumIslandBridge.RtsSummarySnapshot.MODE_IDLE, false, 0.0);
    private String[] cachedRts = new String[] {
            RtsI18n.zhEn("GTNH-RTS 就绪", "GTNH-RTS Ready"),
            RtsI18n.zhEn("[G] 建造 · [B] 主面板", "[G] 3D · [B] Console")
    };
    private double cachedProgress = 0.0;
    private boolean cachedRunning = false;
    private boolean cachedPaused = false;

    // 带 140ms 平滑淡入淡出的高优先级通知槽位
    private String noticeTitle = "";
    private String noticeValue = "";
    private String inlineNotice = "";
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

    /** 完整复刻 DownloadDynamicIsland.absorbWave(phase)：sin(pi*p) * (1 - p)。 */
    private static double absorbWave(double phase) {
        double clamped = Math.max(0.0, Math.min(1.0, phase));
        return Math.sin(Math.PI * clamped) * (1.0 - clamped);
    }

    /** 当 LiquidCommanderScreen 开始从灵动岛展开时调用。 */
    public void beginPlayerSurfaceTransition() {
        playerSurfaceTransition = true;
        playerAbsorbImpact = false;
        playerAbsorbStartedAt = 0L;
        expanded = false;
    }

    /** 在 LiquidCommanderScreen 保持打开期间，使 HUD 上的真实灵动岛维持收起隐藏状态。 */
    public void keepPlayerSurfaceHidden() {
        playerSurfaceTransition = true;
        expanded = false;
    }

    /** 展开过渡落定至 OPEN 状态；在指挥台界面打开期间保持真实灵动岛隐藏。 */
    public void finishPlayerSurfaceTransition() {
        playerAbsorbImpact = false;
        playerAbsorbStartedAt = 0L;
        expanded = false;
    }

    /** 当 LiquidCommanderScreen 开始折叠收回紧凑态灵动岛胶囊时调用。 */
    public void preparePlayerAbsorb() {
        playerSurfaceTransition = true;
        playerAbsorbImpact = false;
        playerAbsorbStartedAt = 0L;
        expanded = false;
    }

    /** 在关闭中的窗口精确落回紧凑态灵动岛胶囊的瞬间调用。 */
    public void beginPlayerAbsorbImpact() {
        playerSurfaceTransition = false;
        playerAbsorbImpact = true;
        playerAbsorbStartedAt = System.currentTimeMillis();
        expanded = false;
    }

    /** 当外部界面切换打断过渡且不再执行收回吸收动效时调用。 */
    public void cancelPlayerSurfaceTransition() {
        playerSurfaceTransition = false;
        playerAbsorbImpact = false;
        playerAbsorbStartedAt = 0L;
    }

    /** 返回当前灵动岛（或展开态卡片）在 CSS 虚拟像素下的锚点边界 {@code [x, y, w, h, r]}。 */
    public double[] getLiveAnchorBounds(double screenW) {
        if (hasLiveBounds && lastScreenW == screenW && lastScreenH == UiScaleFrame.height()) {
            return new double[] { lastX, lastY, lastW, lastH, lastR };
        }
        return getCompactAnchorBounds(screenW);
    }

    /** 返回紧凑态任务浮窗在 CSS 虚拟像素下的锚点边界 {@code [x, y, w, h, r]}。 */
    public double[] getCompactAnchorBounds(double screenW) {
        int style = RtsConfig.uiIslandStyle;
        double h = collapsedHeightForStyle(style);
        // A GUI can temporarily hide JourneyMap. Land on the last visible HUD slot in that case.
        if (hasLiveBounds && lastScreenW == screenW && lastScreenH == UiScaleFrame.height()) {
            return new double[] { lastX, lastY, lastW, Math.min(h, lastH), h * .5 };
        }
        double w = clampIslandWidth(computeStableCollapsedWidth(style, false), screenW);
        var slot = IslandObstacles.place(Minecraft.getMinecraft(), w, h);
        return new double[] { slot.x(), slot.y(), slot.width(), Math.min(h, slot.availableHeight()), h * .5 };
    }

    public void publishNotice(String title, String value, String tone, long durationMs) {
        long now = System.currentTimeMillis();
        this.noticeTitle = title != null ? title : "";
        this.noticeValue = value != null ? value : "";
        this.inlineNotice = noticeValue.isBlank() ? noticeTitle
                : "GTNH-RTS".equals(noticeTitle) ? noticeValue : noticeTitle + " · " + noticeValue;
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
        // 当主控制台或 3D 建造器接管界面时收起并隐藏灵动岛（杜绝顶部栏重叠！）
        if (playerSurfaceTransition
                || mc.currentScreen instanceof LiquidCommanderScreen
                || mc.currentScreen instanceof com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen) {
            lastDrawNs = 0L;
            return;
        }
        if (!inGuiScreen && drawnGui != null) {
            expanded = false;
            drawnGui = null;
        }
        taskPanel.hide();
        int session = com.gtnhrts.client.lifecycle.ClientWarmupManager.currentSessionGeneration();
        if (sampledSession != session) {
            sampledSession = session;
            boundsInitialized = false;
            hasLiveBounds = false;
            lastSampleMs = 0;
            expanded = false;
            taskPanel.reset();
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
            var report = cachedSummary.report;
            if (report == null) taskPanel.reset();
            boolean hasNotice = hasActiveNotice(now);
            int style = RtsConfig.uiIslandStyle;
            boolean taskPinned = report != null || cachedSummary.taskActive;
            var page = MuoniumIslandBridge.currentActivePage(now, false, taskPinned);
            if (cachedFootLeft.isEmpty()) page = MuoniumIslandBridge.RotationPage.RTS_QUEUE;
            var surface = IslandLayout.surface(expanded, report != null, hasNotice,
                    MuoniumIslandBridge.isMuoniumIslandActive(),
                    cachedSummary.modeId == MuoniumIslandBridge.RtsSummarySnapshot.MODE_IDLE
                            || page == MuoniumIslandBridge.RotationPage.STATUS);
            if (surface == IslandLayout.Surface.HIDDEN) {
                hasLiveBounds = false;
                return;
            }
            float noticeAlpha = hasNotice ? Layout.computeNoticeAlpha(now, noticeStartedAt, noticeExpiresAt) : 0;
            boolean taskCard = surface == IslandLayout.Surface.TASK;
            double targetW = expanded ? CARD_W : taskCard ? (report.alert() ? 426 : 374)
                    : computeStableCollapsedWidth(style, hasNotice);
            targetW = clampIslandWidth(targetW, sw);
            double minHeight = expanded ? CARD_H : taskCard ? TaskIslandPanel.MIN_HEIGHT : collapsedHeightForStyle(style);
            var slot = IslandObstacles.place(mc, targetW, minHeight);
            if (expanded && slot.availableHeight() < CARD_H) {
                expanded = false;
                taskCard = report != null;
            }
            if (slot.availableHeight() < (taskCard ? 38 : collapsedHeightForStyle(style)) || slot.width() < 150) {
                hasLiveBounds = false;
                return;
            }

            // Size text and hit boxes from the same free area. Never ease through a map or tooltip.
            if (!boundsInitialized || expanded || taskCard || curW > slot.width()) {
                curW = slot.width();
                boundsInitialized = true;
            } else {
                curW += (slot.width() - curW) * lerpFactor;
                if (Math.abs(slot.width() - curW) < .35) curW = slot.width();
            }
            double drawW = curW;
            double drawH;
            double drawR;
            if (expanded) {
                drawH = CARD_H;
                drawR = CARD_R;
            } else if (taskCard) {
                drawH = taskPanel.prepare(cachedSummary, taskDetails, slot, hasNotice ? inlineNotice : "", noticeTone);
                drawR = 14;
            } else {
                drawH = collapsedHeightForStyle(style);
                drawR = drawH / 2;
            }
            if (!inGuiScreen && !taskCard) LiquidGlassRenderer.captureBackdropIfNeeded(mc, true);
            double absorbGlow = 0.0;
            if (!taskCard && !expanded && playerAbsorbImpact && playerAbsorbStartedAt > 0L) {
                long elapsed = now - playerAbsorbStartedAt;
                if (elapsed >= PLAYER_ABSORB_FEEDBACK_MS) {
                    playerAbsorbImpact = false;
                    playerAbsorbStartedAt = 0L;
                } else {
                    double phase = elapsed / (double) PLAYER_ABSORB_FEEDBACK_MS;
                    double wave = absorbWave(phase);
                    drawW = Math.min(slot.width(), drawW * (1.0 + 0.28 * wave));
                    drawH *= 1.0 - 0.36 * wave;
                    drawR = Math.min(drawR, Math.min(drawW, drawH) * 0.5);
                    absorbGlow = (1.0 - phase) * (0.28 + 0.72 * Math.min(1.0, Math.abs(wave) * 1.8));
                }
            }

            double x = slot.x() + slot.width() - drawW;
            double y = slot.y();
            if (inGuiScreen && (drawnGui == null || drawnGui.get() != mc.currentScreen))
                drawnGui = new WeakReference<>(mc.currentScreen);
            lastScreenW = sw;
            lastScreenH = UiScaleFrame.height();
            lastX = x;
            lastY = y;
            lastW = drawW;
            lastH = drawH;
            lastR = drawR;
            hasLiveBounds = true;

            if (expanded) {
                renderExpandedCard(mc, x, y, drawW, drawH, drawR, hasNotice, noticeAlpha);
            } else if (taskCard) {
                LiquidGlassRenderer.pushClip(mc, x, y, drawW, drawH);
                try {
                    taskPanel.draw(cachedSummary);
                } finally {
                    LiquidGlassRenderer.popClip();
                }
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

    /** 纯 Java 无头安全的灵动岛几何布局与定宽稳定计算辅助类（零 {@code net.minecraft.*} 引用）。 */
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

        /** 与帧率无关的指数平滑系数 {@code 1 - exp(-min(0.1, dtSec) * 16.5)}。 */
        public static double computeLerpFactor(double dtSec) {
            double clamped = Math.max(0.0, Math.min(0.1, dtSec));
            return 1.0 - Math.exp(-clamped * 16.5);
        }

        /** 高优先级灵动岛通知的 140ms 平滑淡入与淡出不透明度计算。 */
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

        /** 计算给定样式 {@code style} 下宽度为 {@code pillW} 的收起态胶囊内部水平文本可用宽度。 */
        public static double pillTextAvailableWidth(int style, double pillW) {
            return Math.max(40.0, pillW - pillTextLeftOffset(style) - pillTextRightMargin(style));
        }

        /** 计算 RTS_QUEUE 标题 + 可选副标题行的精确水平步进总宽度。 */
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
         * 将活跃任务文案中的实时数字计数器（如 {@code "8% 1/12"}、{@code "已挖 9"}、{@code "投影 5"}）
         * 替换为稳定的最坏情况等长宽数字串，使任务模式下的胶囊宽度在百分比或计数跨越位数边界时绝不抖动，
         * 同时原样保留 {@code "3D"}、{@code "F1"}、{@code "AE2"}、{@code "[1]"} 等快捷键与标识符词元。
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

                    // 分数模式 "a/b"（例如 "1/12" -> "88/88"）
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

                    // 百分比模式 "8%" -> "888%"
                    if (!prevAsciiLetter && !bracketKey && i < n && text.charAt(i) == '%') {
                        appendRepeat(sb, maxDigit, Math.max(3, len));
                        sb.append('%');
                        i++;
                        continue;
                    }

                    // 原样保留字母数字混合的标识符与快捷键词元（如 "3D"、"F1"、"AE2"、"x64"、"[1]"）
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

        /** 将实时任务计数器替换为最宽占位数字串后计算出的稳定态 RTS 胶囊宽度。 */
        public static double computeStabilizedRtsPillWidth(int style, String title, String sub) {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(FONT_SUB_SIZE);
            String safeTitle = stabilizeTaskDigitsForWidth(title != null ? title : "GTNH-RTS", widestDigitChar(fBold));
            String safeSub = stabilizeTaskDigitsForWidth(sub != null ? sub : "", widestDigitChar(fReg));
            return computeRtsPillWidth(style, safeTitle, safeSub);
        }

        /** 为实时 FPS 读数预留的固定槽位宽度（按 "999" / 最宽 3 位数字计）。 */
        public static double statusFpsValueSlotWidth() {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            char d = widestDigitChar(fBold);
            String max3 = TRIPLE_DIGITS[d - '0'];
            double w = Math.max(fBold.width(max3), Math.max(fBold.width("999"), fBold.width("888")));
            return Math.ceil(w);
        }

        /** 为实时延迟 Ping 读数预留的固定槽位宽度（按 "999" / 最宽 3 位数字或 "--" 计）。 */
        public static double statusPingValueSlotWidth() {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            char d = widestDigitChar(fBold);
            String max3 = TRIPLE_DIGITS[d - '0'];
            double w = Math.max(Math.max(fBold.width(max3), fBold.width("999")), fBold.width("--"));
            return Math.ceil(w);
        }

        /** 为 HH:mm 时钟读数预留的固定槽位宽度（按 "23:59" / 最宽 "88:88" 计）。 */
        public static double statusClockSlotWidth() {
            RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(FONT_BOLD_SIZE);
            char d = widestDigitChar(fBold);
            String maxClk = QUAD_CLOCKS[d - '0'];
            double w = Math.max(fBold.width(maxClk), Math.max(fBold.width("23:59"), fBold.width("00:00")));
            return Math.ceil(w);
        }

        /** 不随实时 FPS / Ping / 时钟数值波动而变化的 STATUS 遥测条恒定水平宽度。 */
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

        static String statusLine(boolean showFps, boolean showPing, boolean showClock,
                                 String fps, String ping, String clock) {
            var telemetry = new StringJoiner(" · ");
            if (showFps) telemetry.add(fps + " FPS");
            if (showPing) telemetry.add(ping + " ms");
            if (showClock) telemetry.add(clock);
            return telemetry.toString();
        }

        /** 给定样式与遥测开关组合下 STATUS 页面所需的恒定收起态胶囊宽度。 */
        public static double computeStableStatusPillWidth(int style, boolean showFps, boolean showPing, boolean showClock) {
            double h = collapsedHeightForStyle(style);
            double leftOff = pillTextLeftOffset(style, h);
            double rightPad = pillTextRightMargin(style);
            double stripW = computeStableStatusStripWidth(showFps, showPing, showClock);
            return Math.max(MIN_COLLAPSED_WIDTH, Math.min(MAX_STATUS_WIDTH,
                    Math.ceil(leftOff + stripW + rightPad + PILL_EXTRA_PAD)));
        }

        /** 完整无截断展示高优先级通知弹窗所需的收起态胶囊宽度。 */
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
         * 横跨所有已启用轮播页（{@code STATUS} 与 {@code RTS_QUEUE}）的统一恒定收起态胶囊目标宽度。
         * 严格独立于当前显示的轮播页以及实时 FPS / Ping / 时钟的数值跳动（{@code delta == 0}）。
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
         * 为运行时渲染与无头回归测试统一解析收起态胶囊的目标宽度。
         * 常规轮播翻页与实时遥测刷新始终产出完全相同的宽度（{@code delta == 0}）；
         * 仅当高优先级通知比常驻轮播宽度更宽时才平滑撑开。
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

    /** 在保留安全水平边距的前提下，将任意灵动岛宽度钳制在当前活动视口范围内。 */
    public static double clampIslandWidth(double desiredW, double screenW) {
        return Layout.clampIslandWidth(desiredW, screenW);
    }

    /** 展开卡片上 5 个播控按钮的对称 X 中心坐标（精确对齐 348px 基准布局并支持自适应缩放）。 */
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

    /** 无截断完整显示 RTS_QUEUE 标题 + 副标题胶囊所需的精确宽度。 */
    public static double computeRtsPillWidth(int style, String title, String sub) {
        return Layout.computeRtsPillWidth(style, title, sub);
    }

    private double computeStableCollapsedWidth(int style, boolean hasNotice) {
        MuoniumIslandBridge.RotationPage locked = MuoniumIslandBridge.getLockedPage();
        boolean rotateEnabled = RtsConfig.uiIslandRotate;
        boolean lockedStatus = locked == MuoniumIslandBridge.RotationPage.STATUS && !cachedFootLeft.isEmpty();
        boolean lockedRts = locked == MuoniumIslandBridge.RotationPage.RTS_QUEUE || cachedFootLeft.isEmpty();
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

        // 在同一活跃任务模式内保持单调高水位宽度，避免子阶段切换时胶囊反复伸缩抖动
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

        // 背景表面：为全部 5 种样式提供区分鲜明的 TRM-UI 胶囊视觉效果（深浅色兼顾，Vulkan/OpenGL 完全一致）
        if (trmFlat) {
            int surf = pal.trmSurface();
            int surfBot = surf;
            int bd = pal.dark ? pal.trmHairline() : pal.trmLine();
            float borderW = 1.0f;
            float shadowA = pal.dark ? 0.48f : 0.22f;
            if (style == STYLE_LIQUID_GLASS) {
                // 带清晰强调色细边框的半透明磨砂玻璃着色
                surf = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.86f : 0.90f);
                surfBot = RtsTheme.withAlpha(pal.trmGroupBg(), pal.dark ? 0.92f : 0.94f);
                bd = RtsTheme.withAlpha(pal.accent, pal.dark ? 0.50f : 0.42f);
                borderW = 1.15f;
            } else if (style == STYLE_BOUNCE) {
                // 带清晰语义边框与更深投影的高对比度悬浮胶囊
                surf = pal.dark ? pal.trmGroupBg() : pal.trmWorkspaceBg();
                surfBot = pal.trmSurface();
                bd = RtsTheme.withAlpha(pal.ink, pal.dark ? 0.24f : 0.22f);
                borderW = 1.25f;
                shadowA = pal.dark ? 0.58f : 0.30f;
            } else if (style == STYLE_COMPACT) {
                // 极简无边框质感的纤薄状态胶囊
                surf = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.92f : 0.96f);
                surfBot = surf;
                bd = pal.dark ? pal.trmHairline() : pal.trmLine();
                borderW = 0.85f;
                shadowA = pal.dark ? 0.34f : 0.16f;
            } else if (style == STYLE_MUSIC_CAPSULE) {
                // 与实时频谱条相呼应的强调色微染胶囊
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
                // 顶部柔和镜面高光细条，在深色与浅色模式下凸显液态玻璃样式层次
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

        // 左侧圆形图标底盘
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
                    // 28-30px 纤薄胶囊：单行垂直居中显示通知，防止文字贴碰上下圆角边缘
                    double cyLine = y + (h - fBold.height()) * 0.5;
                    String trimmed = fBold.trim(inlineNotice, (float) maxTextW);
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

        // 右侧 6 柱实时律动频谱（复刻 MusicCapsuleCard，兼顾深浅色模式对比度）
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

        // 自动化运行期间沿底边绘制的 2px 微型进度条（兼顾深浅色模式对比度）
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
            if (stripW > maxTextW) {
                String text = fReg.trim(cachedFootLeft, (float) maxTextW);
                double sx = tx + Math.max(0, (maxTextW - fReg.width(text)) / 2);
                double sy = y + (h - fReg.height()) / 2;
                if (trmFlat) fReg.draw(text, sx, sy, mainInk);
                else fReg.drawShadow(text, sx, sy, mainInk);
                return;
            }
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

        // 将内部内容裁剪至当前动画边界内，防止展开/收起过程中按钮与底栏溢出或与标题重叠！
        boolean clipped = false;
        if (mc != null && h < CARD_H - 1.0) {
            LiquidGlassRenderer.pushClip(mc, x + 1.0, y + 1.0, Math.max(1.0, w - 2.0), Math.max(1.0, h - 2.0));
            clipped = true;
        }
        float detailAlpha = (float) Math.max(0.0, Math.min(1.0, (h - 54.0) / 56.0));
        try {
            // 左上角 48x48 封面徽章
            LiquidGlassRenderer.drawRoundedRect(x + 16, y + 16, 48, 48, 12, pal.accent);
            RtsTrueTypeFont fCover = RtsTrueTypeFont.bold(19f);
            fCover.drawCentered("GT", x + 40, y + 40 - fCover.height() * 0.5, pal.onAccent());

            RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(14.5f);
            RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(11.5f);
            RtsTrueTypeFont fTiny = RtsTrueTypeFont.regular(10.5f);

            String title = cachedRts[0] != null ? cachedRts[0] : RtsI18n.zhEn("GTNH-RTS 指挥中枢", "GTNH-RTS Command Hub");
            String sub = cachedRts[1] != null ? cachedRts[1] : RtsI18n.zhEn("等待合成", "Production Queue Idle");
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
                    String trimNotice = fSub.trim(inlineNotice, Math.max(36.0f, headMaxW - 14.0f));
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

            // 右上角打开主控制台按钮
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
                    // 进度拖动条
                    double sy = y + 76;
                    LiquidGlassRenderer.drawRoundedRect(x + 16, sy, Math.max(0.0, w - 32), 4.0, 2.0, trmFlat ? pal.trmLine() : 0x36FFFFFF);
                    if (cachedProgress > 0.01) {
                        LiquidGlassRenderer.drawRoundedRect(x + 16, sy, Math.max(0.0, w - 32) * cachedProgress, 4.0, 2.0, trmFlat ? pal.accent : 0xFFFFFFFF);
                    }

                    // 5 个运行控制按钮（在任意受限宽度下保持对称分布，且保证浅色模式高对比度！）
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

                    // 底部遥测与实时快捷键提示行（按 250ms 预格式化并自动裁切防溢出）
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

    /** 处理基于 Minecraft GUI 缩放坐标系的鼠标点击（内部自动换算为 Hi-DPI CSS 像素！）。 */
    public boolean handleMouseClick(int mcMouseX, int mcMouseY, int button) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.currentScreen == null || drawnGui == null || mc.currentScreen != drawnGui.get()) return false;
        UiScaleFrame.update(mc);
        if (UiScaleFrame.width() != lastScreenW || UiScaleFrame.height() != lastScreenH) return false;
        int vx = UiScaleFrame.fromMcGuiX(mcMouseX, mc.currentScreen.width);
        int vy = UiScaleFrame.fromMcGuiY(mcMouseY, mc.currentScreen.height);
        return handleVirtualMouseClick(vx, vy, button);
    }

    /** 直接在 Hi-DPI 虚拟 CSS 像素坐标系下处理鼠标点击。 */
    public boolean handleVirtualMouseClick(int mouseX, int mouseY, int button) {
        if (!RtsConfig.showHud || !hasLiveBounds || playerSurfaceTransition) return false;
        if (taskPanel.click(mouseX, mouseY, button)) return true;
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
            Minecraft.getMinecraft().displayGuiScreen(new LiquidCommanderScreen());
            return true;
        }
        if (Math.hypot(mouseX - expandedCtrlX(lastX, lastW, 0), mouseY - cy) <= 18.0) {
            UiActionResult res = RtsUiApi.get().resumeInterruptedJob();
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
            String msg = TaskManager.get().togglePauseOrStopFromHotkey();
            if (msg == null || msg.isEmpty()) {
                UiActionResult res = RtsUiApi.crafting().startQueueAll();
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
        cachedFootLeft = Layout.statusLine(RtsConfig.uiIslandShowFps, RtsConfig.uiIslandShowPing,
                RtsConfig.uiIslandShowClock, cachedFpsStr, cachedPingStr, cachedClock);
        try {
            cachedProjStatus = RtsUiApi.projection().getStatus();
        } catch (Throwable ignored) {
            cachedProjStatus = null;
        }
        try {
            cachedKeybindFooter = "[" + com.gtnhrts.client.RtsKeyHandler.openRtsKeyLabel() + "] "
                    + RtsI18n.zhEn("主面板", "Main panel") + " · ["
                    + com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel() + "] · " + AngelicaHudHook.getBackendName();
        } catch (Throwable ignored) {
            cachedKeybindFooter = AngelicaHudHook.getBackendName();
        }
        cachedSummary = MuoniumIslandBridge.captureLiveRtsSummary();
        taskDetails = TaskHudDetails.capture(mc, cachedSummary, cachedProjStatus);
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
