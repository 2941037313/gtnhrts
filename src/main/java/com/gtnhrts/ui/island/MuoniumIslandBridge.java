package com.gtnhrts.ui.island;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ai.AiAgentController;
import com.gtnhrts.api.ui.AiUiApi;
import com.gtnhrts.api.ui.BeesUiApi;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.CropsUiApi;
import com.gtnhrts.api.ui.DemolitionUiApi;
import com.gtnhrts.api.ui.OreSimUiApi;
import com.gtnhrts.api.ui.ProjectionUiApi;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.features.lootgames.PuzzleController;
import com.gtnhrts.production.execution.ProductionHud;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.ui.glass.UiScaleFrame;
import cpw.mods.fml.common.Loader;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** RTS 任务和通知只归任务浮窗。MuoniumPlayer 自行管理音乐和状态，仅读取其位置避让。 */
public final class MuoniumIslandBridge {

    public enum RotationPage {
        STATUS,
        NOW_PLAYING,
        RTS_QUEUE
    }

    /** 由 {@link #resolveSlotOrder} 解析出的逻辑轮播槽位类型。 */
    public enum SlotKind {
        TASK,
        NOW_PLAYING,
        STATUS
    }

    private static final long STATUS_MS = 4500L;
    private static final long NOW_PLAYING_MS = 5500L;
    private static final long RTS_QUEUE_MS = 5000L;

    private static volatile Boolean muoniumLoadedCache;
    private static volatile long lastPlayerFrameNs;
    private static volatile RotationPage lockedPage; // null 表示自动轮播
    private static volatile String lastPublishedTone = "info";
    private static volatile long lastPublishedAtMs = 0L;

    // 指向 MuoniumPlayer 的缓存反射句柄（仅在加载了 MuoniumPlayer 时初始化）
    private static volatile boolean reflectionInit;
    private static Field fCurrentlyPlaying;
    private static Method mMusicGetName;
    private static Method mMusicGetArtists;
    private static Method mIslandBeginTransition;
    private static Method mIslandPrepareAbsorb;
    private static Method mIslandAbsorbImpact;
    private static Method mIslandCancelTransition;
    private static Method mIslandLiveBounds;
    private static Method mRenderSystemLayoutWidth;
    private static Method mRenderSystemLayoutHeight;

    private MuoniumIslandBridge() {}

    public static boolean isMuoniumLoaded() {
        Boolean cached = muoniumLoadedCache;
        if (cached != null) return cached;
        boolean loaded;
        try {
            loaded = Loader.isModLoaded("muonium");
        } catch (Throwable ignored) {
            loaded = false;
        }
        muoniumLoadedCache = loaded;
        return loaded;
    }

    /** The player can be disabled without unloading the mod. Don't suppress idle status indefinitely. */
    public static boolean isMuoniumIslandActive() {
        long last = lastPlayerFrameNs;
        return last != 0 && System.nanoTime() - last < 2_000_000_000L;
    }

    public static void observePlayerIsland() {
        lastPlayerFrameNs = System.nanoTime();
    }

    public static RotationPage getLockedPage() {
        return lockedPage;
    }

    public static void setLockedPage(RotationPage page) {
        lockedPage = page;
    }

    public static String getLastPublishedTone() {
        return lastPublishedTone;
    }

    public static long getLastPublishedAtMs() {
        return lastPublishedAtMs;
    }

    public static void resetNoticeTrackingForTest() {
        lastPublishedTone = "info";
        lastPublishedAtMs = 0L;
    }

    /**
     * 解析当前生效的灵动岛槽位顺序：
     * 只要有任意 RTS 任务正在运行或已暂停，就将 {@link SlotKind#TASK} 持续置顶固定显示，
     * 避免任务进度有一半时间被隐藏在 FPS/时钟页面后面！
     */
    public static List<SlotKind> resolveSlotOrder(boolean taskRunningOrPaused, boolean musicAvailable) {
        return resolveSlotOrder(taskRunningOrPaused, musicAvailable, RtsConfig.uiIslandRotate);
    }

    public static List<SlotKind> resolveSlotOrder(boolean taskRunningOrPaused,
                                                  boolean musicAvailable,
                                                  boolean rotateEnabled) {
        if (taskRunningOrPaused) {
            return Collections.singletonList(SlotKind.TASK);
        }
        if (!rotateEnabled) {
            return Collections.singletonList(SlotKind.STATUS);
        }
        if (musicAvailable) {
            return Arrays.asList(SlotKind.STATUS, SlotKind.NOW_PLAYING, SlotKind.TASK);
        }
        return Arrays.asList(SlotKind.STATUS, SlotKind.TASK);
    }

    /** 无头安全的判定方法：检查当前是否有 RTS 作业/任务正在运行或处于暂停挂起状态。 */
    public static boolean isTaskRunningOrPaused() {
        try {
            TaskManager tm = TaskManager.get();
            if (tm.getActiveJob() != null || tm.hasPausedOrSuspendedJob() || tm.isAutoControlActive()) {
                return true;
            }
            return AiAgentController.get().isBusy();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static RotationPage currentActivePage(long nowMs, boolean musicAvailable) {
        return currentActivePage(nowMs, musicAvailable, isTaskRunningOrPaused());
    }

    public static RotationPage currentActivePage(long nowMs, boolean musicAvailable, boolean taskRunningOrPaused) {
        if (taskRunningOrPaused) return RotationPage.RTS_QUEUE;
        if (lockedPage != null) {
            if (lockedPage == RotationPage.NOW_PLAYING && !musicAvailable) {
                return RotationPage.RTS_QUEUE;
            }
            return lockedPage;
        }
        List<SlotKind> slots = resolveSlotOrder(taskRunningOrPaused, musicAvailable, RtsConfig.uiIslandRotate);
        if (slots.size() == 1) {
            SlotKind only = slots.get(0);
            if (only == SlotKind.TASK) return RotationPage.RTS_QUEUE;
            if (only == SlotKind.NOW_PLAYING) return RotationPage.NOW_PLAYING;
            return RotationPage.STATUS;
        }
        long total = STATUS_MS + (musicAvailable ? NOW_PLAYING_MS : 0L) + RTS_QUEUE_MS;
        long phase = Math.floorMod(nowMs, total);
        if (phase < STATUS_MS) return RotationPage.STATUS;
        if (musicAvailable && phase < STATUS_MS + NOW_PLAYING_MS) return RotationPage.NOW_PLAYING;
        return RotationPage.RTS_QUEUE;
    }

    /** 任务进行时，通知在同一张卡片内显示，不转发到音乐播放器。 */
    public static void publishNotice(String title, String value, String tone) {
        String safeTone = (tone != null && !tone.isEmpty()) ? tone : "info";
        lastPublishedTone = safeTone;
        lastPublishedAtMs = System.currentTimeMillis();
        try {
            RtsDynamicIsland.get().publishNotice(title, value, safeTone, 2400L);
        } catch (Throwable ignored) {
            // 兼容无头测试与专用服务端环境（类路径无 LWJGL/GuiScreen 时安全跳过）
        }
    }

    public static String styleName(int styleId) {
        return styleId == RtsConfig.ISLAND_COMPACT ? RtsI18n.zhEn("紧凑", "Compact")
                : RtsI18n.zhEn("标准", "Standard");
    }

    public static void setIslandStyle(int styleId) {
        RtsConfig.uiIslandStyle = RtsConfig.normalizeIslandStyle(styleId);
        RtsConfig.save();
    }

    /** 在 LiquidCommanderScreen 接管界面期间隐藏 MuoniumPlayer 的原生灵动岛。 */
    public static void notifyPlayerSurfaceBegin() {
        if (!isMuoniumLoaded()) return;
        ensureMuoniumHandles();
        invokeStaticVoid(mIslandBeginTransition);
    }

    /** 在 LiquidCommanderScreen 开始关闭时，通知 MuoniumPlayer 原生灵动岛准备吸收回弹过渡。 */
    public static void notifyPlayerPrepareAbsorb() {
        if (!isMuoniumLoaded()) return;
        ensureMuoniumHandles();
        invokeStaticVoid(mIslandPrepareAbsorb);
    }

    /** 当 LiquidCommanderScreen 完成关闭落入胶囊时，触发 MuoniumPlayer 原生灵动岛 260ms 接住回弹动效。 */
    public static void notifyPlayerAbsorbImpact() {
        if (!isMuoniumLoaded()) return;
        ensureMuoniumHandles();
        invokeStaticVoid(mIslandAbsorbImpact);
    }

    /** 若外部界面中途打断关闭过渡，立即恢复显示 MuoniumPlayer 的原生灵动岛。 */
    public static void notifyPlayerSurfaceCancel() {
        if (!isMuoniumLoaded()) return;
        ensureMuoniumHandles();
        invokeStaticVoid(mIslandCancelTransition);
    }

    /** 查询 MuoniumPlayer 当前灵动岛边界并换算为 UiScaleFrame CSS 像素坐标；不可用时返回 null。 */
    public static double[] getLiveIslandBounds() {
        if (!isMuoniumIslandActive()) return null;
        ensureMuoniumHandles();
        Method getter = mIslandLiveBounds;
        if (getter == null) return null;
        try {
            Object raw = getter.invoke(null);
            if (!(raw instanceof double[])) return null;
            double[] b = (double[]) raw;
            if (b.length < 5 || b[2] <= 1.0 || b[3] <= 1.0) return null;
            double sx = 1.0;
            double sy = 1.0;
            if (mRenderSystemLayoutWidth != null && mRenderSystemLayoutHeight != null) {
                double mw = ((Number) mRenderSystemLayoutWidth.invoke(null)).doubleValue();
                double mh = ((Number) mRenderSystemLayoutHeight.invoke(null)).doubleValue();
                double vw = UiScaleFrame.width();
                double vh = UiScaleFrame.height();
                if (mw > 1.0 && mh > 1.0 && vw > 1.0 && vh > 1.0) {
                    sx = vw / mw;
                    sy = vh / mh;
                }
            }
            return new double[] { b[0] * sx, b[1] * sy, b[2] * sx, b[3] * sy, b[4] * Math.min(sx, sy) };
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void invokeStaticVoid(Method m) {
        if (m == null) return;
        try {
            m.invoke(null);
        } catch (Throwable ignored) {
        }
    }

    public static boolean hasCurrentMusicTrack() {
        if (!isMuoniumLoaded()) return false;
        ensureMuoniumHandles();
        if (fCurrentlyPlaying == null) return false;
        try {
            return fCurrentlyPlaying.get(null) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getCurrentMusicTitle() {
        if (!isMuoniumLoaded()) return "";
        ensureMuoniumHandles();
        if (fCurrentlyPlaying == null || mMusicGetName == null) return "";
        try {
            Object track = fCurrentlyPlaying.get(null);
            if (track == null) return "";
            Object name = mMusicGetName.invoke(track);
            return name != null ? String.valueOf(name) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String getCurrentMusicArtist() {
        if (!isMuoniumLoaded()) return "";
        ensureMuoniumHandles();
        if (fCurrentlyPlaying == null || mMusicGetArtists == null) return "";
        try {
            Object track = fCurrentlyPlaying.get(null);
            if (track == null) return "";
            Object art = mMusicGetArtists.invoke(track);
            return art != null ? String.valueOf(art) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 供 {@link RtsDynamicIsland} 实现模式稳定胶囊定宽的结构化实时 RTS 状态快照。 */
    public static final class RtsSummarySnapshot {
        public static final int MODE_IDLE = 0;
        public static final int MODE_CRAFTING = 1;
        public static final int MODE_AI = 2;
        public static final int MODE_PROJECTION = 3;
        public static final int MODE_MINING = 4;
        public static final int MODE_CROPS = 5;
        public static final int MODE_BEES = 6;
        public static final int MODE_QUEUE = 7;
        public static final int MODE_RECENT_NOTICE = 8;
        public static final int MODE_PUZZLE = 9;

        public final String title;
        public final String sub;
        public final String idleTitle;
        public final String idleSub;
        public final int modeId;
        public final boolean taskActive;
        public final boolean taskPaused;
        public final TaskReport report;
        final ProductionCard production;
        public final String stages;
        public final double progress;

        public RtsSummarySnapshot(String title, String sub, String idleTitle, String idleSub,
                                  int modeId, boolean taskActive, double progress) {
            this(title, sub, idleTitle, idleSub, modeId, taskActive, false, progress);
        }

        public RtsSummarySnapshot(String title, String sub, String idleTitle, String idleSub,
                                  int modeId, boolean taskActive, boolean taskPaused, double progress) {
            this(title, sub, idleTitle, idleSub, modeId, taskActive, taskPaused, progress,
                    taskActive ? new TaskReport(taskPaused ? TaskReport.State.PAUSED : TaskReport.State.WORKING,
                            title, sub, "", "", "") : null, "");
        }

        private RtsSummarySnapshot(String title, String sub, String idleTitle, String idleSub,
                                   int modeId, boolean taskActive, boolean taskPaused, double progress,
                                   TaskReport report, String stages) {
            this(title, sub, idleTitle, idleSub, modeId, taskActive, taskPaused, progress, report, stages, null);
        }

        static RtsSummarySnapshot production(ProductionHud hud, String[] idle) {
            var card = ProductionCard.of(hud);
            var report = new TaskReport(hud.state(), card.title(), card.subtitle(), "", "", "");
            return new RtsSummarySnapshot(report.task(), report.step(), idle[0], idle[1], MODE_CRAFTING,
                    !report.stopped(), report.alert(), hud.goal() > 0 ? (double) hud.received() / hud.goal() : 0,
                    report, "", card);
        }

        private RtsSummarySnapshot(String title, String sub, String idleTitle, String idleSub,
                                   int modeId, boolean taskActive, boolean taskPaused, double progress,
                                   TaskReport report, String stages, ProductionCard card) {
            production = card;
            this.report = report;
            this.stages = stages;
            this.title = title != null ? title : "GTNH-RTS";
            this.sub = sub != null ? sub : "";
            this.idleTitle = idleTitle != null ? idleTitle : RtsI18n.zhEn("就绪", "Ready");
            this.idleSub = idleSub != null ? idleSub : "";
            this.modeId = modeId;
            this.taskActive = taskActive;
            this.taskPaused = taskPaused;
            this.progress = Math.max(0.0, Math.min(1.0, progress));
        }

        public boolean usesTaskStabilization() {
            return taskActive || modeId == MODE_QUEUE;
        }
    }

    /** 使用当前绑定的快捷键构建确定性的空闲摘要二元组 {@code [title, subtitle]}。 */
    public static String[] buildIdleRtsSummary() {
        String readyTitle = RtsI18n.zhEn("就绪", "Ready");
        try {
            String builderKey = RtsKeyHandler.builderKeyLabel();
            String openKey = RtsKeyHandler.openRtsKeyLabel();
            return new String[] {
                    readyTitle,
                    "[" + builderKey + "] " + RtsI18n.zhEn("建造", "Build") + " · [" + openKey + "] " + RtsI18n.zhEn("主面板", "Main panel")
            };
        } catch (Throwable ignored) {
            return new String[] { readyTitle, RtsI18n.zhEn("[G] 建造 · [B] 主面板", "[G] 3D · [B] Console") };
        }
    }

    /** 单趟采集实时 RTS 状态、运行模式、进度与空闲基线文案。 */
    public static RtsSummarySnapshot captureLiveRtsSummary() {
        String[] idle = buildIdleRtsSummary();
        try {
            var tasks = TaskManager.get();
            var hud = tasks.productionHud();
            if (hud != null) return RtsSummarySnapshot.production(hud, idle);
            TaskReport report = tasks.taskReport();
            CraftingUiApi.ActiveJobSnapshot job = RtsUiApi.crafting().getActiveJob();
            var puzzle = PuzzleController.get();
            if (puzzle.running() && (job == null || !job.active) && (report == null || !report.alert())) {
                return new RtsSummarySnapshot(RtsI18n.zhEn("自动解谜", "Puzzle assist"), puzzle.status(),
                        idle[0], idle[1], RtsSummarySnapshot.MODE_PUZZLE, true, 0);
            }
            hud = tasks.orderHud(report);
            if (hud != null) return RtsSummarySnapshot.production(hud, idle);
            if (report != null) {
                boolean crafting = job != null && job.active;
                if (crafting && job.furnaceSuspended && !report.alert()) {
                    report = new TaskReport(TaskReport.State.PAUSED, report.task(), report.step(),
                            job.currentStepText, report.advice(), report.detail());
                }
                boolean paused = report.stopped() || report.state() == TaskReport.State.PAUSED
                        || (crafting && job.isPausedOrSuspended());
                double progress = crafting && job.totalStages > 0 ? (double) job.completedStages / job.totalStages : 0;
                String stages = crafting ? job.completedStages + "/" + job.totalStages : "";
                return new RtsSummarySnapshot(report.heading(), report.subtitle(), idle[0], idle[1],
                        crafting ? RtsSummarySnapshot.MODE_CRAFTING : RtsSummarySnapshot.MODE_RECENT_NOTICE,
                        !report.stopped(), paused, progress, report, stages);
            }

            AiUiApi.AiStateSnapshot ai = RtsUiApi.ai().getState();
            if (ai != null && ai.busy) {
                return new RtsSummarySnapshot(RtsI18n.zhEn("AI 任务", "AI task"), ai.activePhase,
                        idle[0], idle[1], RtsSummarySnapshot.MODE_AI, true, 0.0);
            }

            ProjectionUiApi.ProjectionStatusSnapshot ps = RtsUiApi.projection().getStatus();
            DemolitionUiApi.DemolitionStatusSnapshot ds = RtsUiApi.demolition().getStatus();
            if (ps.pendingOrActiveCount > 0 || ds.queueSize > 0 || ps.activeTargetPos != null) {
                String title = RtsI18n.zhEn(
                        "投影 " + ps.pendingOrActiveCount + " · 拆除 " + ds.queueSize,
                        "Build " + ps.pendingOrActiveCount + " · Break " + ds.queueSize);
                boolean active = (ps.autoBuildEnabled && ps.pendingOrActiveCount > 0)
                        || (ds.autoDemolishEnabled && ds.queueSize > 0);
                String sub = ps.pendingOrActiveCount == 0 && ds.queueSize > 0
                        ? (ds.autoDemolishEnabled ? RtsI18n.zhEn("自动拆除已开启", "Auto-break on")
                        : RtsI18n.zhEn("自动拆除已关闭", "Auto-break off"))
                        : (ps.autoBuildEnabled ? RtsI18n.zhEn("自动建造已开启", "Auto-build on")
                        : RtsI18n.zhEn("自动建造已关闭", "Auto-build off"))
                        + (ps.useAe2DirectPickBlock ? RtsI18n.zhEn(" · 从 AE2 取料", " · AE2 Direct") : "");
                return new RtsSummarySnapshot(title, sub, idle[0], idle[1],
                        RtsSummarySnapshot.MODE_PROJECTION, true, !active, 0.0);
            }

            OreSimUiApi.OreSimStatusSnapshot ore = RtsUiApi.oresim().getStatus();
            if (ore.minerActive) {
                return new RtsSummarySnapshot(
                        RtsI18n.zhEn("已挖 " + ore.minedCount + " 块矿石", "Mined " + ore.minedCount + " ores"),
                        ore.minerStatus,
                        idle[0], idle[1], RtsSummarySnapshot.MODE_MINING, true, 0.0);
            }

            CropsUiApi.CropsStatusSnapshot crops = RtsUiApi.crops().getStatus();
            if (crops.active) {
                return new RtsSummarySnapshot(
                        RtsI18n.zhEn("作物杂交", "Crop breeding"),
                        crops.stageLabel.isEmpty() ? crops.statusText : crops.stageLabel,
                        idle[0], idle[1], RtsSummarySnapshot.MODE_CROPS, true, 0.0);
            }

            BeesUiApi.BeesStatusSnapshot bees = RtsUiApi.bees().getStatus();
            if (bees.active) {
                return new RtsSummarySnapshot(
                        RtsI18n.zhEn("养蜂 · 第" + bees.generationsCompleted + "代", "Bees · Gen " + bees.generationsCompleted),
                        bees.statusText,
                        idle[0], idle[1], RtsSummarySnapshot.MODE_BEES, true, 0.0);
            }

            int qCount = RtsUiApi.crafting().getQueueEntries().size();
            String lastNotice = TaskManager.get().getLastNotice();
            if (qCount > 0) {
                String openKey = RtsKeyHandler.openRtsKeyLabel();
                return new RtsSummarySnapshot(
                        RtsI18n.zhEn("队列中有 " + qCount + " 项", qCount + " queued"),
                        "[" + openKey + "] " + RtsI18n.zhEn("主面板", "Main panel"),
                        idle[0], idle[1], RtsSummarySnapshot.MODE_QUEUE, false, 0.0);
            }
            if (lastNotice != null && !lastNotice.isEmpty()
                    && (System.currentTimeMillis() - TaskManager.get().getLastNoticeTimeMs()) < 10_000L) {
                return new RtsSummarySnapshot(RtsI18n.zhEn("提示", "Notice"), trim(lastNotice, 24),
                        idle[0], idle[1], RtsSummarySnapshot.MODE_RECENT_NOTICE, false, 0.0);
            }
            return new RtsSummarySnapshot(idle[0], idle[1], idle[0], idle[1],
                    RtsSummarySnapshot.MODE_IDLE, false, 0.0);
        } catch (Throwable ignored) {
            return new RtsSummarySnapshot(idle[0], idle[1], idle[0], idle[1],
                    RtsSummarySnapshot.MODE_IDLE, false, 0.0);
        }
    }

    /**
     * 从真实的 {@link RtsUiApi} 构建精炼的两段式实时状态文案 {@code [title, subtitle]}。
     */
    public static String[] buildLiveRtsSummary() {
        RtsSummarySnapshot snap = captureLiveRtsSummary();
        return new String[] { snap.title, snap.sub };
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, Math.max(1, max - 1)) + "…";
    }

    private static void ensureMuoniumHandles() {
        if (reflectionInit) return;
        synchronized (MuoniumIslandBridge.class) {
            if (reflectionInit) return;
            reflectionInit = true;
            try {
                Class<?> cmCls = Class.forName("com.muoniumplayer.core.ncm.music.CloudMusic");
                fCurrentlyPlaying = cmCls.getField("currentlyPlaying");
                Class<?> musicCls = Class.forName("com.muoniumplayer.core.ncm.music.dto.Music");
                mMusicGetName = musicCls.getMethod("getName");
                mMusicGetArtists = musicCls.getMethod("getArtistsName");
            } catch (Throwable ignored) {
            }
            try {
                Class<?> islandCls = Class.forName("com.muoniumplayer.core.rendering.DownloadDynamicIsland");
                mIslandBeginTransition = islandCls.getDeclaredMethod("beginPlayerSurfaceTransition");
                mIslandBeginTransition.setAccessible(true);
                mIslandPrepareAbsorb = islandCls.getDeclaredMethod("preparePlayerAbsorb");
                mIslandPrepareAbsorb.setAccessible(true);
                mIslandAbsorbImpact = islandCls.getDeclaredMethod("beginPlayerAbsorbImpact");
                mIslandAbsorbImpact.setAccessible(true);
                mIslandCancelTransition = islandCls.getDeclaredMethod("cancelPlayerSurfaceTransition");
                mIslandCancelTransition.setAccessible(true);
                mIslandLiveBounds = islandCls.getDeclaredMethod("getLiveAnchorBounds");
                mIslandLiveBounds.setAccessible(true);
                Class<?> rsCls = Class.forName("com.muoniumplayer.core.rendering.rendersystem.RenderSystem");
                mRenderSystemLayoutWidth = rsCls.getMethod("getLayoutWidth");
                mRenderSystemLayoutHeight = rsCls.getMethod("getLayoutHeight");
            } catch (Throwable ignored) {
            }
        }
    }
}
