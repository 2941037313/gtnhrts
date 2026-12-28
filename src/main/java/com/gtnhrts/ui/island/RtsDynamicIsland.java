package com.gtnhrts.ui.island;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.ProjectionUiApi;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.ui.glass.CommanderSkin;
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

    private static final double CARD_W = 348;
    private static final double CARD_H = 132;
    private static final double CARD_R = 8;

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
    private double lastR = CARD_R;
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
                    RtsI18n.zhEn("就绪", "Ready"),
                    RtsI18n.zhEn("[G] 建造 · [B] 主面板", "[G] 3D · [B] Console"),
                    RtsI18n.zhEn("就绪", "Ready"),
                    RtsI18n.zhEn("[G] 建造 · [B] 主面板", "[G] 3D · [B] Console"),
                    MuoniumIslandBridge.RtsSummarySnapshot.MODE_IDLE, false, 0.0);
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
            return new double[] { lastX, lastY, lastW, Math.min(h, lastH), Layout.radius(style) };
        }
        double w = clampIslandWidth(computeStableCollapsedWidth(style, false), screenW);
        var slot = IslandObstacles.place(Minecraft.getMinecraft(), w, h);
        return new double[] { slot.x(), slot.y(), slot.width(), Math.min(h, slot.availableHeight()), Layout.radius(style) };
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
            boolean showInventory = taskCard && (cachedSummary.modeId == MuoniumIslandBridge.RtsSummarySnapshot.MODE_CRAFTING
                    || TaskManager.get().hasActiveWorkspaceOperation());
            if (showInventory && style != STYLE_COMPACT) minHeight += TaskInventory.MIN_HEIGHT + 17;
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
                String chatKey = com.gtnhrts.client.RtsKeyHandler.keyLabel(mc.gameSettings.keyBindChat, "T");
                drawH = taskPanel.prepare(cachedSummary, taskDetails, slot, hasNotice ? inlineNotice : "", noticeTone,
                        showInventory, chatKey);
                drawR = CARD_R;
            } else {
                drawH = collapsedHeightForStyle(style);
                drawR = Layout.radius(style);
            }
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
                renderExpandedCard(x, y, drawW, hasNotice, noticeAlpha);
            } else if (taskCard) {
                LiquidGlassRenderer.pushClip(mc, x, y, drawW, drawH);
                try {
                    taskPanel.draw(cachedSummary);
                } finally {
                    LiquidGlassRenderer.popClip();
                }
            } else {
                renderCollapsedPill(style, page, hasNotice, noticeAlpha, x, y, drawW, drawH);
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

        static final double HEADER = 54;
        static final double CONTROLS_Y = 80;
        private static final double CONTROL_GAP = 66.0 / CARD_W;

        public static double expandedCtrlX(double x, double w, int slotIdx) {
            return x + w * (.5 + (Math.max(0, Math.min(4, slotIdx)) - 2) * CONTROL_GAP);
        }

        static double homeX(double x, double w) { return x + w - 24; }

        static double controlSize(double width, int index) {
            return Math.min(index == 2 ? 38 : 32, Math.floor(width * CONTROL_GAP) - 4);
        }

        static int controlAt(double x, double y, double w, int mx, int my) {
            for (int i = 0; i < 5; i++) {
                double half = controlSize(w, i) / 2 + 1;
                if (Math.abs(mx - expandedCtrlX(x, w, i)) <= half && Math.abs(my - y - CONTROLS_Y) <= half) return i;
            }
            return -1;
        }

        static double radius(int style) { return style == STYLE_LIQUID_GLASS ? CARD_R : 5; }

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

    private RtsIcons.Icon statusIcon() {
        if (cachedSummary.report != null) return TaskIslandPanel.statusIcon(cachedSummary.report);
        if (cachedPaused) return RtsIcons.Icon.PAUSE;
        if (cachedRunning) return RtsIcons.Icon.TASK;
        return RtsIcons.Icon.TASK;
    }

    private LiquidGlassRenderer.LedState currentLedState(boolean showingNotice) {
        if (showingNotice) {
            return switch (noticeTone) {
                case "err" -> LiquidGlassRenderer.LedState.FAULT;
                case "warn" -> LiquidGlassRenderer.LedState.RESTRICTED;
                case "ok" -> LiquidGlassRenderer.LedState.READY;
                default -> LiquidGlassRenderer.LedState.RUNNING;
            };
        }
        if (cachedSummary.report != null) return TaskIslandPanel.ledState(cachedSummary.report);
        if (cachedPaused) return LiquidGlassRenderer.LedState.RESTRICTED;
        if (cachedRunning) return LiquidGlassRenderer.LedState.RUNNING;
        return LiquidGlassRenderer.LedState.READY;
    }

    private RtsIcons.Icon noticeIcon() {
        return switch (noticeTone) {
            case "warn", "err" -> RtsIcons.Icon.WARNING;
            case "ok" -> RtsIcons.Icon.CHECK;
            default -> RtsIcons.Icon.INFO;
        };
    }

    static int toneColor(String tone, RtsTheme.Palette p) {
        return switch (tone) {
            case "warn" -> p.trmWarn();
            case "err" -> p.trmDanger();
            case "ok" -> p.trmOk();
            default -> p.trmAccentText();
        };
    }

    private void renderCollapsedPill(int style, MuoniumIslandBridge.RotationPage page, boolean hasNotice,
                                     float noticeAlpha, double x, double y, double w, double h) {
        var p = CommanderSkin.palette();
        boolean showingNotice = hasNotice && noticeAlpha > .25f;
        boolean status = page == MuoniumIslandBridge.RotationPage.STATUS;
        boolean alert = showingNotice && ("warn".equals(noticeTone) || "err".equals(noticeTone));
        int accent = showingNotice ? toneColor(noticeTone, p) : p.trmAccentText();
        CommanderSkin.island(p, x, y, w, h, 0, accent, alert, style == STYLE_LIQUID_GLASS);
        double d = Math.min(h - 6, style == STYLE_COMPACT ? 20 : 24);
        double cy = y + h * .5;
        double tx = x + Layout.pillTextLeftOffset(style, h);
        double cx = tx - 10 - d / 2;
        double available = Math.max(1, x + w - tx - pillTextRightMargin(style));
        RtsIcons.Icon icon = showingNotice ? noticeIcon() : status ? (RtsConfig.uiIslandShowFps ? RtsIcons.Icon.FPS : RtsConfig.uiIslandShowPing ? RtsIcons.Icon.PING : RtsIcons.Icon.CLOCK) : statusIcon();
        CommanderSkin.badge(p, cx - d / 2, cy - d / 2, d, d, RtsTheme.withAlpha(accent, .14f));
        if (d >= 22) {
            CommanderSkin.led(p, x + 7, cy - 3, 6, currentLedState(showingNotice));
            RtsIcons.draw(icon, cx + 3, cy, d * .56, accent);
        } else {
            CommanderSkin.led(p, cx - 3, cy - 3, 6, currentLedState(showingNotice));
        }

        var bold = RtsTrueTypeFont.bold(Layout.FONT_BOLD_SIZE);
        var body = RtsTrueTypeFont.regular(Layout.FONT_SUB_SIZE);
        var small = RtsTrueTypeFont.regular(Layout.FONT_UNIT_SIZE);
        if (noticeAlpha < .99f) {
            LiquidGlassRenderer.pushAlpha(1 - noticeAlpha);
            try {
                if (status) drawStatus(tx, cy, available, p, bold, body, small);
                else drawSummary(tx, cy, available, p, bold, body);
            } finally {
                LiquidGlassRenderer.popAlpha();
            }
        }
        if (hasNotice && noticeAlpha > .01f) {
            LiquidGlassRenderer.pushAlpha(noticeAlpha);
            try {
                boolean stacked = h > 30.5 && !noticeValue.isBlank() && !"GTNH-RTS".equals(noticeTitle);
                String value = bold.trimLabel(stacked ? noticeValue : inlineNotice, (float) available);
                if (stacked) {
                    String title = small.trim(noticeTitle, (float) available);
                    double start = tx + (available - Math.max(small.width(title), bold.width(value))) / 2;
                    double sy = cy - (small.height() + bold.height() - 2) / 2;
                    small.draw(title, start, sy, p.muted);
                    bold.draw(value, start, sy + small.height() - 2, toneColor(noticeTone, p));
                } else {
                    bold.drawCentered(value, tx + available / 2, cy - bold.height() / 2, toneColor(noticeTone, p));
                }
            } finally {
                LiquidGlassRenderer.popAlpha();
            }
        }

        if (style == STYLE_MUSIC_CAPSULE) {
            double t = (System.currentTimeMillis() % 4000L) / 180.0;
            int alt = RtsTheme.withAlpha(p.accent, p.dark ? .55f : .48f);
            for (int i = 0; i < 6; i++) {
                double amp = cachedRunning ? .35 + .65 * Math.abs(Math.sin(t + i * .85))
                        : .25 + .30 * Math.abs(Math.sin(t * .45 + i * 1.1));
                double bar = Math.max(2.5, 12 * amp);
                LiquidGlassRenderer.drawRoundedRect(x + w - 26 + i * 3.2, cy + 6 - bar, 2, bar, 1,
                        i % 2 == 0 ? p.accent : alt);
            }
        }
        if (cachedRunning && cachedProgress > .01) progress(p, x + 17, y + h - 4, w - 34);
    }

    private void drawSummary(double x, double cy, double width, RtsTheme.Palette p,
                             RtsTrueTypeFont bold, RtsTrueTypeFont body) {
        String title = bold.trimLabel(cachedSummary.title, (float) width);
        double gap = Layout.RTS_TITLE_SUB_GAP;
        double remaining = width - bold.width(title) - gap - body.width("· ");
        String sub = remaining > 14 ? body.trim(cachedSummary.sub, (float) remaining) : "";
        if (sub.isEmpty()) {
            bold.drawCentered(title, x + width / 2, cy - bold.height() / 2, p.ink);
            return;
        }
        String tail = "· " + sub;
        double start = x + (width - bold.width(title) - gap - body.width(tail)) / 2;
        bold.draw(title, start, cy - bold.height() / 2, p.ink);
        body.draw(tail, start + bold.width(title) + gap, cy - body.height() / 2, p.muted);
    }

    private void drawStatus(double x, double cy, double width, RtsTheme.Palette p,
                            RtsTrueTypeFont bold, RtsTrueTypeFont body, RtsTrueTypeFont small) {
        boolean fps = RtsConfig.uiIslandShowFps, ping = RtsConfig.uiIslandShowPing, clock = RtsConfig.uiIslandShowClock;
        double strip = Layout.computeStableStatusStripWidth(fps, ping, clock);
        if (strip > width) {
            body.drawCentered(body.trim(cachedFootLeft, (float) width), x + width / 2, cy - body.height() / 2, p.ink);
            return;
        }
        double left = x + (width - strip) / 2;
        if (fps) {
            int color = cachedFps >= 55 ? p.trmOk() : cachedFps >= 30 ? p.trmWarn() : p.trmDanger();
            left = drawMetric(left, cy, Layout.statusFpsValueSlotWidth(), cachedFpsStr, "FPS", color, p, bold, small);
        }
        if (ping) {
            if (fps) left = separator(left, cy, p);
            int color = cachedPing < 0 ? p.ink : cachedPing <= 80 ? p.trmOk() : cachedPing <= 180 ? p.trmWarn() : p.trmDanger();
            left = drawMetric(left, cy, Layout.statusPingValueSlotWidth(), cachedPingStr, "ms", color, p, bold, small);
        }
        if (clock) {
            if (fps || ping) left = separator(left, cy, p);
            bold.drawCentered(cachedClock, left + Layout.statusClockSlotWidth() / 2, cy - bold.height() / 2, p.ink);
        }
    }

    private static double drawMetric(double x, double cy, double slot, String value, String unit, int color,
                                     RtsTheme.Palette p, RtsTrueTypeFont bold, RtsTrueTypeFont small) {
        String number = bold.trim(value, (float) slot);
        bold.draw(number, x + slot - bold.width(number), cy - bold.height() / 2, color);
        double unitX = x + slot + Layout.STATUS_VAL_UNIT_GAP;
        small.draw(unit, unitX, cy + 1 - small.height() / 2, p.muted);
        return unitX + small.width(unit);
    }

    private static double separator(double x, double cy, RtsTheme.Palette p) {
        LiquidGlassRenderer.drawRoundedRect(x + 8, cy - 5.5, 1, 11, 0, p.border);
        return x + Layout.STATUS_SEP_ADVANCE;
    }

    private void progress(RtsTheme.Palette p, double x, double y, double w) {
        CommanderSkin.progressBar(p, x, y, w, 4, Math.min(1, cachedProgress), p.accent, cachedRunning && !cachedPaused);
    }

    private void renderExpandedCard(double x, double y, double w, boolean hasNotice, float noticeAlpha) {
        var p = CommanderSkin.palette();
        var title = RtsTrueTypeFont.bold(13);
        var body = RtsTrueTypeFont.regular(11.5f);
        var small = RtsTrueTypeFont.regular(10.5f);
        boolean alert = hasNotice && noticeAlpha > .25f && ("warn".equals(noticeTone) || "err".equals(noticeTone));
        CommanderSkin.island(p, x, y, w, CARD_H, Layout.HEADER,
                alert ? toneColor(noticeTone, p) : 0, alert, RtsConfig.uiIslandStyle == STYLE_LIQUID_GLASS);
        boolean narrow = w < 235;
        boolean active = cachedRunning && !cachedPaused;
        double start = x + (narrow ? 10 : 54);
        if (!narrow) {
            CommanderSkin.tile(p, x + 10, y + 10, 34, 34, false, false);
            var icon = hasNotice && noticeAlpha > .25f ? noticeIcon() : statusIcon();
            RtsIcons.draw(icon, x + 27, y + 27, 19, hasNotice ? toneColor(noticeTone, p) : p.trmAccentText());
        }
        double home = Layout.homeX(x, w);
        CommanderSkin.outline(p, home - 14, y + 13, 28, 28, false);
        RtsIcons.draw(RtsIcons.Icon.HOME, home, y + Layout.HEADER / 2, 16, CommanderSkin.buttonInk(true));
        float room = (float) (home - 22 - start);
        String text = title.trimLabel(cachedSummary.title, room);
        title.draw(text, start, y + 18 - title.height() / 2, p.ink);
        double subY = y + 36 - body.height() / 2;
        if (noticeAlpha < .99f)
            body.draw(body.trim(cachedSummary.sub, room), start, subY, RtsTheme.withAlpha(p.muted, 1 - noticeAlpha));
        if (hasNotice && noticeAlpha > .01f)
            body.draw(body.trim(inlineNotice, room), start, subY, RtsTheme.withAlpha(toneColor(noticeTone, p), noticeAlpha));
        if (cachedProgress > 0) progress(p, x + 9, y + Layout.HEADER - 2, w - 18);

        boolean autoOn = cachedProjStatus != null && cachedProjStatus.autoBuildEnabled;
        drawControl(p, x, y, w, 0, RtsIcons.Icon.RESUME, false);
        drawControl(p, x, y, w, 1, RtsIcons.Icon.BOLT, autoOn);
        drawControl(p, x, y, w, 2, active ? RtsIcons.Icon.PAUSE : RtsIcons.Icon.PLAY, false);
        drawControl(p, x, y, w, 3, RtsIcons.Icon.STOP, false);
        drawControl(p, x, y, w, 4, RtsIcons.Icon.CLOSE, false);

        double footY = y + CARD_H - 14 - small.height() / 2;
        String keys = taskDetails.action().isEmpty() ? cachedKeybindFooter : taskDetails.action();
        if (!hasNotice && cachedSummary.sub.contains(keys) && body.width(cachedSummary.sub) <= room) keys = "";
        if (keys.isEmpty() && cachedFootLeft.isEmpty()) return;
        LiquidGlassRenderer.drawRoundedRect(x + 10, y + CARD_H - 26, w - 20, 1, 0, p.border);
        String right = small.trim(keys, (float) w - 22);
        float leftRoom = (float) w - 22 - small.width(right) - (right.isEmpty() ? 0 : 10);
        String left = small.trim(cachedFootLeft, leftRoom);
        if (right.isEmpty()) {
            small.drawCentered(left, x + w / 2, footY, p.muted);
        } else if (leftRoom < 44 || left.isEmpty()) {
            small.drawCentered(right, x + w / 2, footY, p.ink);
        } else {
            small.draw(left, x + 11, footY, p.muted);
            small.draw(right, x + w - 11 - small.width(right), footY, p.ink);
        }
    }

    private static void drawControl(RtsTheme.Palette p, double x, double y, double w, int index,
                                    RtsIcons.Icon icon, boolean selected) {
        double cx = expandedCtrlX(x, w, index), cy = y + Layout.CONTROLS_Y;
        double size = Layout.controlSize(w, index);
        if (index == 2) CommanderSkin.primary(p, cx - size / 2, cy - size / 2, size, size, false);
        else CommanderSkin.tile(p, cx - size / 2, cy - size / 2, size, size, false, selected);
        int ink = index == 2 ? CommanderSkin.primaryInk(p, true) : index == 3 ? p.trmDanger() : selected ? p.trmAccentText() : p.ink;
        RtsIcons.draw(icon, cx, cy, Math.min(18, size * .57), ink);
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

        int control = Layout.controlAt(lastX, lastY, lastW, mouseX, mouseY);
        if (Math.abs(mouseX - Layout.homeX(lastX, lastW)) <= 15 && Math.abs(mouseY - lastY - Layout.HEADER / 2) <= 15) {
            expanded = false;
            Minecraft.getMinecraft().displayGuiScreen(new LiquidCommanderScreen());
            return true;
        }
        if (control == 0) {
            UiActionResult res = RtsUiApi.get().resumeInterruptedJob();
            publishNotice(RtsI18n.zhEn("断点续做", "Resume Job"), res.message, res.ok ? "ok" : "warn", 2200L);
            lastSampleMs = 0L;
            return true;
        }
        if (control == 1) {
            boolean on = RtsUiApi.projection().toggleAutoBuild();
            publishNotice(RtsI18n.zhEn("自动建造", "Auto-Build"),
                    on ? RtsI18n.zhEn("已开启", "Enabled") : RtsI18n.zhEn("已暂停", "Paused"), "info", 1800L);
            lastSampleMs = 0L;
            return true;
        }
        if (control == 2) {
            String msg = TaskManager.get().togglePauseOrStopFromHotkey();
            if (msg == null || msg.isEmpty()) {
                UiActionResult res = RtsUiApi.crafting().startQueueAll();
                publishNotice(RtsI18n.zhEn("队列启动", "Start Queue"), res.message, res.ok ? "ok" : "warn", 2000L);
            }
            lastSampleMs = 0L;
            return true;
        }
        if (control == 3) {
            RtsUiApi.get().stopAll(true);
            publishNotice(RtsI18n.zhEn("一键急停", "Emergency Stop"),
                    RtsI18n.zhEn("全部任务与寻路已终止", "All tasks and pathing stopped"), "err", 2200L);
            lastSampleMs = 0L;
            return true;
        }
        if (control == 4) {
            expanded = false;
            return true;
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private void sampleIdleMetrics(Minecraft mc, long now) {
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
    }

    static boolean showIdleMetrics(MuoniumIslandBridge.RtsSummarySnapshot summary, boolean rotate) {
        return rotate && summary.modeId == MuoniumIslandBridge.RtsSummarySnapshot.MODE_IDLE
                && !summary.taskActive && !summary.taskPaused && summary.report == null;
    }

    private void sampleTelemetry(Minecraft mc, long now) {
        try {
            cachedProjStatus = RtsUiApi.projection().getStatus();
        } catch (Throwable ignored) {
            cachedProjStatus = null;
        }
        try {
            cachedKeybindFooter = "[" + com.gtnhrts.client.RtsKeyHandler.openRtsKeyLabel() + "] "
                    + RtsI18n.zhEn("主面板", "Main panel");
        } catch (Throwable ignored) {
            cachedKeybindFooter = "";
        }
        cachedSummary = MuoniumIslandBridge.captureLiveRtsSummary();
        if (!hasActiveNotice(now) && showIdleMetrics(cachedSummary, RtsConfig.uiIslandRotate)) sampleIdleMetrics(mc, now);
        else cachedFootLeft = "";
        taskDetails = TaskHudDetails.capture(mc, cachedSummary, cachedProjStatus);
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
}
